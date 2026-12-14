package migrations

import "context"

func createDevices(ctx context.Context) error {
	return execute(ctx, `CREATE TABLE orlo_accounts (
		id text PRIMARY KEY, label text NOT NULL, cursor bigint NOT NULL DEFAULT 0,
		key_epoch bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now()
	)`, `CREATE TABLE orlo_devices (
		id text PRIMARY KEY, account_id text NOT NULL REFERENCES orlo_accounts(id),
		name text NOT NULL, token_hash bytea NOT NULL UNIQUE,
		created_at timestamptz NOT NULL DEFAULT now(), revoked_at timestamptz,
		UNIQUE (account_id, id)
	)`)
}
