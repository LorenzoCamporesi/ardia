package migrations

import (
	"context"

	"go.laravel.com/db"
)

var All = []db.Migration{
	{Name: "2026_12_14_000001_create_orlo_devices", Run: createDevices},
	{Name: "2026_12_14_000002_create_orlo_sync_events", Run: createSyncEvents},
	{Name: "2026_12_14_000003_create_orlo_pairings", Run: createPairings},
	{Name: "2026_12_14_000004_add_orlo_self_registration", Run: addSelfRegistration},
}

func execute(ctx context.Context, statements ...string) error {
	for _, statement := range statements {
		if _, err := db.Exec(ctx, statement); err != nil {
			return err
		}
	}
	return nil
}
