package services

import (
	"bytes"
	"context"
	"crypto/subtle"
	"database/sql"
	"errors"

	"github.com/LorenzoCamporesi/ardia/apps/sync/models"
	"go.laravel.com/db"
)

const maxPendingPairings = 1000

type pairingState struct {
	desktop, phone, claim           []byte
	account, approver, approverRole sql.NullString
	used                            bool
}

func CreatePairing(ctx context.Context) (models.Pairing, error) {
	return db.TransactionValue(ctx, func(ctx context.Context) (models.Pairing, error) {
		var out models.Pairing
		if _, err := db.Exec(ctx, "SELECT pg_advisory_xact_lock(71892114)"); err != nil {
			return out, err
		}
		if _, err := db.Exec(ctx, "DELETE FROM orlo_pairings WHERE expires_at <= clock_timestamp()"); err != nil {
			return out, err
		}
		var count int
		if err := OneRow(ctx, "SELECT count(*) FROM orlo_pairings").Scan(&count); err != nil {
			return out, err
		}
		if count >= maxPendingPairings {
			return out, ErrLimit
		}
		out = models.Pairing{ID: secret(), DesktopToken: secret(), PhoneToken: secret()}
		desktop, _ := hashSecret(out.DesktopToken)
		phone, _ := hashSecret(out.PhoneToken)
		err := OneRow(ctx, `INSERT INTO orlo_pairings (id,desktop_hash,phone_hash,expires_at)
			VALUES ($1,$2,$3,clock_timestamp()+interval '5 minutes') RETURNING expires_at`, out.ID, desktop, phone).Scan(&out.ExpiresAt)
		return out, err
	})
}

func PrunePairings(ctx context.Context) (int64, error) {
	result, err := db.Exec(ctx, "DELETE FROM orlo_pairings WHERE expires_at <= clock_timestamp()")
	if err != nil {
		return 0, err
	}
	return result.RowsAffected()
}

func loadPairing(ctx context.Context, id, capability string) (pairingState, string, error) {
	var p pairingState
	hash, valid := hashSecret(capability)
	if !valid || !Identifier(id) {
		return p, "", ErrNotFound
	}
	err := OneRow(ctx, `SELECT desktop_hash,phone_hash,account_id,approved_by,approved_role,claim_hash,claimed_at IS NOT NULL
		FROM orlo_pairings WHERE id=$1 AND expires_at>clock_timestamp() FOR UPDATE`, id).
		Scan(&p.desktop, &p.phone, &p.account, &p.approver, &p.approverRole, &p.claim, &p.used)
	if errors.Is(err, sql.ErrNoRows) {
		return p, "", ErrNotFound
	}
	if err != nil {
		return p, "", err
	}
	if p.used {
		return p, "", ErrNotFound
	}
	switch {
	case subtle.ConstantTimeCompare(hash, p.desktop) == 1:
		return p, "desktop", nil
	case subtle.ConstantTimeCompare(hash, p.phone) == 1:
		return p, "phone", nil
	default:
		return p, "", ErrNotFound
	}
}

func WriteFrame(ctx context.Context, id, capability string, frame models.Frame) error {
	if frame.Sequence < 1 || frame.Sequence > 12 || len(frame.Body) < 16 || len(frame.Body) > 8192 {
		return ErrInvalid
	}
	return db.Transaction(ctx, func(ctx context.Context) error {
		_, role, err := loadPairing(ctx, id, capability)
		if err != nil {
			return err
		}
		var body []byte
		err = OneRow(ctx, "SELECT body FROM orlo_pairing_frames WHERE pairing_id=$1 AND sender=$2 AND sequence=$3", id, role, frame.Sequence).Scan(&body)
		if err == nil {
			if !bytes.Equal(body, frame.Body) {
				return ErrConflict
			}
			return nil
		}
		if !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		var last int
		if err := OneRow(ctx, "SELECT coalesce(max(sequence),0) FROM orlo_pairing_frames WHERE pairing_id=$1 AND sender=$2", id, role).Scan(&last); err != nil {
			return err
		}
		if frame.Sequence != last+1 {
			return ErrConflict
		}
		_, err = db.Exec(ctx, "INSERT INTO orlo_pairing_frames (pairing_id,sender,sequence,body) VALUES ($1,$2,$3,$4)", id, role, frame.Sequence, frame.Body)
		return err
	})
}

func ReadFrames(ctx context.Context, id, capability string, after int) ([]models.Frame, error) {
	if after < 0 || after > 12 {
		return nil, ErrInvalid
	}
	return db.TransactionValue(ctx, func(ctx context.Context) ([]models.Frame, error) {
		_, role, err := loadPairing(ctx, id, capability)
		if err != nil {
			return nil, err
		}
		out := []models.Frame{}
		rows, err := db.From(ctx).QueryContext(ctx, "SELECT sequence,body FROM orlo_pairing_frames WHERE pairing_id=$1 AND sender<>$2 AND sequence>$3 ORDER BY sequence", id, role, after)
		if err != nil {
			return nil, err
		}
		defer rows.Close()
		for rows.Next() {
			var f models.Frame
			if err := rows.Scan(&f.Sequence, &f.Body); err != nil {
				return nil, err
			}
			out = append(out, f)
		}
		return out, rows.Err()
	})
}

func Approve(ctx context.Context, token, id, capability, claimDigest string) (int64, error) {
	digest, valid := decode(claimDigest)
	if !valid {
		return 0, ErrInvalid
	}
	return withMember(ctx, token, func(ctx context.Context, m Member) (int64, error) {
		p, role, err := loadPairing(ctx, id, capability)
		if err != nil {
			return 0, err
		}
		if p.account.Valid {
			if p.account.String == m.Account && p.approver.String == m.Device && p.approverRole.String == role && subtle.ConstantTimeCompare(p.claim, digest) == 1 {
				return m.Epoch, nil
			}
			return 0, ErrConflict
		}
		var roles int
		if err := OneRow(ctx, "SELECT count(DISTINCT sender) FROM orlo_pairing_frames WHERE pairing_id=$1", id).Scan(&roles); err != nil {
			return 0, err
		}
		if roles != 2 {
			return 0, ErrConflict
		}
		_, err = db.Exec(ctx, "UPDATE orlo_pairings SET account_id=$1,approved_by=$2,approved_role=$3,claim_hash=$4 WHERE id=$5", m.Account, m.Device, role, digest, id)
		return m.Epoch, err
	})
}

func Claim(ctx context.Context, id, capability, claimSecret, deviceName, deviceToken string) (models.Credential, error) {
	name, validName := label(deviceName)
	proof, validProof := hashSecret(claimSecret)
	if !validName || !validProof || !Identifier(deviceToken) || deviceToken == claimSecret || deviceToken == capability || !Identifier(id) {
		return models.Credential{}, ErrInvalid
	}
	return db.TransactionValue(ctx, func(ctx context.Context) (models.Credential, error) {
		var out models.Credential
		var account sql.NullString
		err := OneRow(ctx, "SELECT account_id FROM orlo_pairings WHERE id=$1", id).Scan(&account)
		if errors.Is(err, sql.ErrNoRows) || err == nil && !account.Valid {
			return out, ErrNotFound
		}
		if err != nil {
			return out, err
		}
		m, err := lockAccount(ctx, account.String)
		if err != nil {
			return out, err
		}
		p, role, err := loadPairing(ctx, id, capability)
		if err != nil {
			return out, err
		}
		if p.account.String != m.Account || p.approverRole.String == role || subtle.ConstantTimeCompare(p.claim, proof) != 1 {
			return out, ErrNotFound
		}
		var count int
		if err := OneRow(ctx, "SELECT count(*) FROM orlo_devices WHERE account_id=$1 AND revoked_at IS NULL", m.Account).Scan(&count); err != nil {
			return out, err
		}
		if count >= maxDevices {
			return out, ErrLimit
		}
		out, err = storeDevice(ctx, m.Account, name, m.Epoch, deviceToken)
		if db.IsUniqueViolation(err) {
			return models.Credential{}, ErrConflict
		}
		if err != nil {
			return models.Credential{}, err
		}
		_, err = db.Exec(ctx, "UPDATE orlo_pairings SET claimed_at=now() WHERE id=$1", id)
		if err != nil {
			return models.Credential{}, err
		}
		_, err = db.Exec(ctx, "DELETE FROM orlo_pairing_frames WHERE pairing_id=$1", id)
		out.Token = ""
		return out, err
	})
}
