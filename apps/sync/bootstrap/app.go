package bootstrap

import (
	"github.com/LorenzoCamporesi/ardia/apps/sync/commands"
	"github.com/LorenzoCamporesi/ardia/apps/sync/database/migrations"
	"github.com/LorenzoCamporesi/ardia/apps/sync/routes"
	laravel "go.laravel.com"
	"go.laravel.com/config"
	"go.laravel.com/db"
	"go.laravel.com/db/postgres"
	"go.laravel.com/middleware"
	"go.laravel.com/web"
)

func Options() laravel.Options {
	return laravel.Options{
		Errors: web.Errors{Render: routes.RenderError},
		Middleware: func(m *laravel.Middleware, _ *config.Config) {
			m.Remove(middleware.SpoofMethods{}, middleware.TrimStrings{}, middleware.ConvertEmptyStrings{})
		},
		Configure: func(cfg *config.Config, _ *config.Env) {
			for name, disk := range cfg.Filesystems.Disks {
				if local, ok := disk.(config.LocalDisk); ok {
					local.Mount = ""
					cfg.Filesystems.Disks[name] = local
				}
			}
		},
		Routes:     laravel.Routes{API: routes.API, Health: "/up"},
		Drivers:    []db.Driver{postgres.Driver},
		Migrations: migrations.All,
		Commands:   commands.All,
	}
}
