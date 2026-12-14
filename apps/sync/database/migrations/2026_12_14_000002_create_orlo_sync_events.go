package migrations

import "context"

func createSyncEvents(ctx context.Context) error {
	return execute(ctx, `CREATE TABLE orlo_sync_events (
		account_id text NOT NULL, device_id text NOT NULL, cursor bigint NOT NULL,
		event_id text NOT NULL, key_epoch bigint NOT NULL,
		ciphertext bytea NOT NULL CHECK (octet_length(ciphertext) BETWEEN 16 AND 65536),
		PRIMARY KEY (account_id, cursor), UNIQUE (account_id, event_id),
		FOREIGN KEY (account_id, device_id) REFERENCES orlo_devices(account_id, id)
	)`)
}
