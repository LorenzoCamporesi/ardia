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
	"go.laravel.com/routing"
	"go.laravel.com/web"
)

func Options() laravel.Options {
	var registrationEnabled bool
	return laravel.Options{
		Errors: web.Errors{Render: routes.RenderError},
		Middleware: func(m *laravel.Middleware, _ *config.Config) {
			m.Remove(middleware.SpoofMethods{}, middleware.TrimStrings{}, middleware.ConvertEmptyStrings{})
		},
		Configure: func(cfg *config.Config, env *config.Env) {
			registrationEnabled = env.Bool("ORLO_SELF_REGISTRATION", false)
			for name, disk := range cfg.Filesystems.Disks {
				if local, ok := disk.(config.LocalDisk); ok {
					local.Mount = ""
					cfg.Filesystems.Disks[name] = local
				}
			}
		},
		Routes: laravel.Routes{API: func(router *routing.Router, cfg *config.Config) {
			routes.API(router, cfg, registrationEnabled)
		}, Health: "/up"},
		Drivers:    []db.Driver{postgres.Driver},
		Migrations: migrations.All,
		Commands:   commands.All,
	}
}
