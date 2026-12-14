package services

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"errors"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/LorenzoCamporesi/ardia/apps/sync/models"
	"go.laravel.com/db"
)

var (
	ErrInvalid      = errors.New("invalid_request")
	ErrUnauthorized = errors.New("unauthorized")
	ErrNotFound     = errors.New("not_found")
	ErrConflict     = errors.New("conflict")
	ErrEpoch        = errors.New("key_epoch_mismatch")
	ErrLimit        = errors.New("limit_reached")
)

const maxDevices = 16

type Member struct {
	Account string
	Device  string
	Cursor  int64
	Epoch   int64
}

func secret() string {
	return base64.RawURLEncoding.EncodeToString(randomBytes())
}

func randomBytes() []byte {
	value := make([]byte, 32)
	rand.Read(value)
	return value
}

func decode(value string) ([]byte, bool) {
	if len(value) != 43 {
		return nil, false
	}
	raw, err := base64.RawURLEncoding.Strict().DecodeString(value)
	return raw, err == nil && len(raw) == 32 && base64.RawURLEncoding.EncodeToString(raw) == value
}

func Identifier(value string) bool {
	_, ok := decode(value)
	return ok
}

func hashSecret(value string) ([]byte, bool) {
	raw, ok := decode(value)
	if !ok {
		return nil, false
	}
	digest := sha256.Sum256(raw)
	return digest[:], true
}

func label(value string) (string, bool) {
	value = strings.TrimSpace(value)
	return value, len(value) > 0 && len(value) <= 100 && utf8.ValidString(value) && !strings.ContainsFunc(value, unicode.IsControl)
}

func OneRow(ctx context.Context, query string, args ...any) *sql.Row {
	return db.From(ctx).QueryRowContext(ctx, query, args...)
}

func newDevice(ctx context.Context, account, name string, epoch int64) (models.Credential, error) {
	return storeDevice(ctx, account, name, epoch, secret())
}

func storeDevice(ctx context.Context, account, name string, epoch int64, token string) (models.Credential, error) {
	out := models.Credential{AccountID: account, DeviceID: secret(), Token: token, KeyEpoch: epoch}
	hash, _ := hashSecret(out.Token)
	_, err := db.Exec(ctx, "INSERT INTO orlo_devices (id, account_id, name, token_hash) VALUES ($1,$2,$3,$4)", out.DeviceID, account, name, hash)
	if err != nil {
		return models.Credential{}, err
	}
	return out, nil
}

func Provision(ctx context.Context, accountLabel, deviceName string) (models.Credential, error) {
	name, valid := label(deviceName)
	accountLabel, validAccount := label(accountLabel)
	if !valid || !validAccount {
		return models.Credential{}, ErrInvalid
	}
	return db.TransactionValue(ctx, func(ctx context.Context) (models.Credential, error) {
		account := secret()
		if _, err := db.Exec(ctx, "INSERT INTO orlo_accounts (id,label) VALUES ($1,$2)", account, accountLabel); err != nil {
			return models.Credential{}, err
		}
		return newDevice(ctx, account, name, 1)
	})
}

func lockAccount(ctx context.Context, account string) (Member, error) {
	m := Member{Account: account}
	err := OneRow(ctx, "SELECT cursor,key_epoch FROM orlo_accounts WHERE id=$1 FOR UPDATE", account).Scan(&m.Cursor, &m.Epoch)
	return m, err
}

func withMember[T any](ctx context.Context, token string, work func(context.Context, Member) (T, error)) (T, error) {
	hash, valid := hashSecret(token)
	if !valid {
		var zero T
		return zero, ErrUnauthorized
	}
	return db.TransactionValue(ctx, func(ctx context.Context) (T, error) {
		var zero T
		var account string
		err := OneRow(ctx, "SELECT account_id FROM orlo_devices WHERE token_hash=$1 AND revoked_at IS NULL", hash).Scan(&account)
		if errors.Is(err, sql.ErrNoRows) {
			return zero, ErrUnauthorized
		}
		if err != nil {
			return zero, err
		}
		m, err := lockAccount(ctx, account)
		if err != nil {
			return zero, err
		}
		err = OneRow(ctx, "SELECT id FROM orlo_devices WHERE account_id=$1 AND token_hash=$2 AND revoked_at IS NULL", account, hash).Scan(&m.Device)
		if errors.Is(err, sql.ErrNoRows) {
			return zero, ErrUnauthorized
		}
		if err != nil {
			return zero, err
		}
		return work(ctx, m)
	})
}

func Devices(ctx context.Context, token string) ([]models.Device, error) {
	return withMember(ctx, token, func(ctx context.Context, m Member) ([]models.Device, error) {
		out := []models.Device{}
		rows, err := db.From(ctx).QueryContext(ctx, "SELECT id,name,created_at,revoked_at FROM orlo_devices WHERE account_id=$1 AND revoked_at IS NULL ORDER BY created_at,id", m.Account)
		if err != nil {
			return nil, err
		}
		defer rows.Close()
		for rows.Next() {
			var d models.Device
			if err := rows.Scan(&d.ID, &d.Name, &d.CreatedAt, &d.RevokedAt); err != nil {
				return nil, err
			}
			out = append(out, d)
		}
		return out, rows.Err()
	})
}

func Revoke(ctx context.Context, token, device string) (int64, error) {
	if !Identifier(device) {
		return 0, ErrInvalid
	}
	return withMember(ctx, token, func(ctx context.Context, m Member) (int64, error) {
		if m.Device == device {
			return 0, ErrConflict
		}
		var revoked string
		err := OneRow(ctx, "UPDATE orlo_devices SET revoked_at=now() WHERE account_id=$1 AND id=$2 AND revoked_at IS NULL RETURNING id", m.Account, device).Scan(&revoked)
		if errors.Is(err, sql.ErrNoRows) {
			return 0, ErrNotFound
		}
		if err != nil {
			return 0, err
		}
		if _, err := db.Exec(ctx, "DELETE FROM orlo_pairings WHERE account_id=$1", m.Account); err != nil {
			return 0, err
		}
		var epoch int64
		err = OneRow(ctx, "UPDATE orlo_accounts SET key_epoch=key_epoch+1 WHERE id=$1 RETURNING key_epoch", m.Account).Scan(&epoch)
		return epoch, err
	})
}
