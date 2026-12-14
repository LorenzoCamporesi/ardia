package main

import (
	"github.com/LorenzoCamporesi/ardia/apps/sync/bootstrap"
	laravel "go.laravel.com"
)

func main() {
	laravel.Run(bootstrap.Options())
}
