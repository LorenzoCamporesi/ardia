package services

import (
	"context"
	"database/sql"
	"errors"

	"github.com/LorenzoCamporesi/ardia/apps/sync/models"
	"go.laravel.com/db"
)

// Protect the public signup budget across all API replicas. This lock only
// serializes registrations, not device operations or sync.
const registrationLock = int64(0x4f524c4f52454701)
const maxRegistrationsPerHour = 120

// Register takes a client-generated token persisted before the HTTP call.
// An interrupted response can be retried without creating a second vault.
func Register(ctx context.Context, token, deviceName string) (models.Credential, error) {
	hash, validToken := hashSecret(token)
	if !validToken {
		return models.Credential{}, ErrUnauthorized
	}
	name, validName := label(deviceName)
	if !validName {
		return models.Credential{}, ErrInvalid
	}
	return db.TransactionValue(ctx, func(ctx context.Context) (models.Credential, error) {
		if _, err := db.Exec(ctx, "SELECT pg_advisory_xact_lock($1)", registrationLock); err != nil {
			return models.Credential{}, err
		}
		var out models.Credential
		var selfRegistered, active bool
		err := OneRow(ctx, `SELECT d.account_id,d.id,a.key_epoch,d.self_registered,d.revoked_at IS NULL
			FROM orlo_devices d JOIN orlo_accounts a ON a.id=d.account_id WHERE d.token_hash=$1`, hash).
			Scan(&out.AccountID, &out.DeviceID, &out.KeyEpoch, &selfRegistered, &active)
		switch {
		case err == nil && selfRegistered && active:
			return out, nil
		case err == nil:
			return models.Credential{}, ErrConflict
		case !errors.Is(err, sql.ErrNoRows):
			return models.Credential{}, err
		}
		var count int
		if err := OneRow(ctx, `SELECT count(*) FROM (
			SELECT 1 FROM orlo_devices WHERE self_registered AND created_at >= now()-interval '1 hour' LIMIT $1
		) recent`, maxRegistrationsPerHour).Scan(&count); err != nil {
			return models.Credential{}, err
		}
		if count >= maxRegistrationsPerHour {
			return models.Credential{}, ErrLimit
		}
		out = models.Credential{AccountID: secret(), DeviceID: secret(), KeyEpoch: 1}
		if _, err := db.Exec(ctx, "INSERT INTO orlo_accounts (id,label) VALUES ($1,$2)", out.AccountID, "Orlo"); err != nil {
			return models.Credential{}, err
		}
		if _, err := db.Exec(ctx, "INSERT INTO orlo_devices (id,account_id,name,token_hash,self_registered) VALUES ($1,$2,$3,$4,true)", out.DeviceID, out.AccountID, name, hash); err != nil {
			return models.Credential{}, err
		}
		return out, nil
	})
}
