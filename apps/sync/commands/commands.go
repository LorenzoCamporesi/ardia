package commands

import (
	"context"
	"encoding/json"
	"flag"

	"github.com/LorenzoCamporesi/ardia/apps/sync/services"
	laravel "go.laravel.com"
	"go.laravel.com/console"
)

var All = []laravel.Command{&provision{}, prune{}}

type provision struct {
	account, device string
}

func (*provision) Name() string { return "orlo:provision" }
func (*provision) Description() string {
	return "Create an account and securely provision its first device"
}
func (p *provision) Flags(f *flag.FlagSet) {
	f.StringVar(&p.account, "account", "", "Account label")
	f.StringVar(&p.device, "device", "", "First device name")
}
func (p *provision) Run(ctx context.Context, c *console.Console) error {
	credential, err := services.Provision(ctx, p.account, p.device)
	if err != nil {
		return err
	}
	return json.NewEncoder(c.Stdout()).Encode(credential)
}

type prune struct{}

func (prune) Name() string        { return "orlo:prune-pairings" }
func (prune) Description() string { return "Delete expired pairing records and frames" }
func (prune) Run(ctx context.Context, c *console.Console) error {
	n, err := services.PrunePairings(ctx)
	if err != nil {
		return err
	}
	c.Linef("Deleted %d expired pairings.", n)
	return nil
}
