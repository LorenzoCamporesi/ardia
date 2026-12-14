package tests

import (
	"bytes"
	"crypto/sha256"
	"encoding/base64"
	"sync"
	"testing"

	"github.com/LorenzoCamporesi/ardia/apps/sync/models"
	"github.com/LorenzoCamporesi/ardia/apps/sync/services"
)

const registrationPath = "/accounts/register"

func TestRegistrationIsOptIn(t *testing.T) {
	app, _ := appFor(t)
	request[any](t, app, "POST", registrationPath, identifier(), map[string]string{"device_name": "Orlo Desktop"}, 404)
}

func TestRegisterFirstDeviceAndRetry(t *testing.T) {
	app, ctx := appForRegistration(t, true)
	body := map[string]string{"device_name": "Orlo Desktop"}
	token := identifier()
	request[any](t, app, "POST", registrationPath, "", body, 401)
	request[any](t, app, "POST", registrationPath, identifier(), map[string]string{"device_name": "Orlo", "vault_key": identifier()}, 400)
	first := request[models.Credential](t, app, "POST", registrationPath, token, body, 201)
	second := request[models.Credential](t, app, "POST", registrationPath, token, body, 201)
	other := request[models.Credential](t, app, "POST", registrationPath, identifier(), body, 201)
	if first.Token != "" || first != second || first.KeyEpoch != 1 || first.AccountID == other.AccountID || first.DeviceID == other.DeviceID || !services.Identifier(first.AccountID) || !services.Identifier(first.DeviceID) {
		t.Fatalf("invalid registration identities or retry")
	}
	got := request[struct{ Devices []models.Device }](t, app, "GET", "/devices", token, nil, 200)
	if len(got.Devices) != 1 || got.Devices[0].ID != first.DeviceID || got.Devices[0].Name != "Orlo Desktop" {
		t.Fatal("account did not enroll exactly the first device")
	}
	var hash []byte
	if err := services.OneRow(ctx, "SELECT token_hash FROM orlo_devices WHERE id=$1", first.DeviceID).Scan(&hash); err != nil {
		t.Fatal(err)
	}
	raw, _ := base64.RawURLEncoding.DecodeString(token)
	expected := sha256.Sum256(raw)
	if !bytes.Equal(hash, expected[:]) {
		t.Fatal("device credential is not hashed")
	}
	manual, err := services.Provision(ctx, "Manual", "CLI")
	if err != nil {
		t.Fatal(err)
	}
	request[any](t, app, "POST", registrationPath, manual.Token, body, 409)
}

func TestConcurrentRegistrationIsIdempotent(t *testing.T) {
	_, ctx := appForRegistration(t, true)
	token := identifier()
	var group sync.WaitGroup
	var got [4]models.Credential
	var errs [4]error
	for i := range got {
		group.Go(func() {
			got[i], errs[i] = services.Register(ctx, token, "Orlo Desktop")
		})
	}
	group.Wait()
	for i := range got {
		if errs[i] != nil || got[i] != got[0] || got[i].AccountID == "" {
			t.Fatalf("concurrent registration %d didn't return the same device: %v", i, errs[i])
		}
	}
}
