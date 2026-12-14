package migrations

import "context"

func createPairings(ctx context.Context) error {
	return execute(ctx, `CREATE TABLE orlo_pairings (
		id text PRIMARY KEY, desktop_hash bytea NOT NULL, phone_hash bytea NOT NULL,
		expires_at timestamptz NOT NULL,
		account_id text, approved_by text,
        approved_role text CHECK (approved_role IN ('desktop','phone')),
        claim_hash bytea, claimed_at timestamptz,
		FOREIGN KEY (account_id, approved_by) REFERENCES orlo_devices(account_id, id)
	)`, `CREATE INDEX orlo_pairings_expires_at ON orlo_pairings(expires_at)`,
		`CREATE TABLE orlo_pairing_frames (
		pairing_id text NOT NULL REFERENCES orlo_pairings(id) ON DELETE CASCADE,
		sender text NOT NULL CHECK (sender IN ('desktop','phone')),
		sequence int NOT NULL CHECK (sequence BETWEEN 1 AND 12),
		body bytea NOT NULL CHECK (octet_length(body) BETWEEN 16 AND 8192),
		PRIMARY KEY (pairing_id, sender, sequence)
	)`)
}
