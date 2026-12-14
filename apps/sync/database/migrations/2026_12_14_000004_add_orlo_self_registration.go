package migrations

import "context"

func addSelfRegistration(ctx context.Context) error {
	return execute(ctx,
		`ALTER TABLE orlo_devices ADD COLUMN self_registered boolean NOT NULL DEFAULT false`,
		`CREATE INDEX orlo_devices_self_registration_created ON orlo_devices (created_at) WHERE self_registered`,
	)
}
