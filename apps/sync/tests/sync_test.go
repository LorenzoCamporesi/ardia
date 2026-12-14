package tests

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"os"
	"strconv"
	"strings"
	"testing"

	"github.com/LorenzoCamporesi/ardia/apps/sync/bootstrap"
	"github.com/LorenzoCamporesi/ardia/apps/sync/database/migrations"
	"github.com/LorenzoCamporesi/ardia/apps/sync/models"
	"github.com/LorenzoCamporesi/ardia/apps/sync/services"
	laravel "go.laravel.com"
	"go.laravel.com/config"
	"go.laravel.com/db"
)

func identifier() string {
	return base64.RawURLEncoding.EncodeToString(randBytes())
}

func randBytes() []byte {
	out := make([]byte, 32)
	rand.Read(out)
	return out
}

func appFor(t *testing.T) (*laravel.App, context.Context) {
	t.Helper()
	return appForRegistration(t, false)
}

func appForRegistration(t *testing.T, registration bool) (*laravel.App, context.Context) {
	t.Helper()
	url := os.Getenv("ORLO_TEST_DATABASE_URL")
	if url == "" {
		t.Skip("ORLO_TEST_DATABASE_URL needs a disposable PostgreSQL database")
	}
	opts := bootstrap.Options()
	opts.Env = config.NewEnv(map[string]string{
		"DATABASE_URL":           url,
		"APP_ENV":                "testing",
		"APP_KEY":                "base64:" + base64.StdEncoding.EncodeToString(randBytes()),
		"LOG_LEVEL":              "error",
		"ORLO_SELF_REGISTRATION": strconv.FormatBool(registration),
	})
	app, err := laravel.New(opts)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = app.Close() })
	ctx := app.Context(t.Context())
	m := db.Migrator{DB: db.From(ctx), Migrations: migrations.All}
	if _, err := m.Migrate(ctx); err != nil {
		t.Fatal(err)
	}
	return app, ctx
}

func request[T any](t *testing.T, app *laravel.App, method, path, token string, body any, status int) T {
	t.Helper()
	var result T
	var encoded []byte
	if body != nil {
		var err error
		encoded, err = json.Marshal(body)
		if err != nil {
			t.Fatal(err)
		}
	}
	req := httptest.NewRequest(method, "/api/v1"+path, bytes.NewReader(encoded))
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Content-Type", "application/json")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	w := httptest.NewRecorder()
	app.ServeHTTP(w, req)
	if w.Code != status {
		t.Fatalf("%s %s: got %d want %d: %s", method, path, w.Code, status, w.Body.String())
	}
	if w.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("missing no-store for %s", path)
	}
	if w.Body.Len() > 0 {
		if err := json.Unmarshal(w.Body.Bytes(), &result); err != nil {
			t.Fatal(err)
		}
	}
	return result
}

func enroll(t *testing.T, app *laravel.App, first models.Credential, approvedByDesktop bool) models.Credential {
	t.Helper()
	p := request[models.Pairing](t, app, "POST", "/pairings", "", nil, 201)
	path := "/pairings/" + p.ID
	d := models.Frame{Sequence: 1, Body: randBytes()}
	ph := models.Frame{Sequence: 1, Body: randBytes()}
	request[any](t, app, "POST", path+"/frames", p.DesktopToken, d, 204)
	request[any](t, app, "POST", path+"/frames", p.DesktopToken, d, 204)
	request[any](t, app, "POST", path+"/frames", p.PhoneToken, models.Frame{Sequence: 2, Body: randBytes()}, 409)
	request[any](t, app, "POST", path+"/frames", p.PhoneToken, ph, 204)
	request[any](t, app, "GET", path+"/frames", identifier(), nil, 404)
	got := request[struct{ Frames []models.Frame }](t, app, "GET", path+"/frames?after=0", p.PhoneToken, nil, 200)
	if len(got.Frames) != 1 || !bytes.Equal(got.Frames[0].Body, d.Body) {
		t.Fatal("relay returned the wrong sender/bytes")
	}
	oldCap, newCap := p.PhoneToken, p.DesktopToken
	if approvedByDesktop {
		oldCap, newCap = p.DesktopToken, p.PhoneToken
	}
	claim := randBytes()
	digest := sha256.Sum256(claim)
	approve := map[string]any{"role_token": oldCap, "claim_digest": base64.RawURLEncoding.EncodeToString(digest[:])}
	request[any](t, app, "POST", path+"/approve", p.DesktopToken, approve, 401)
	request[any](t, app, "POST", path+"/approve", first.Token, approve, 200)
	deviceToken := identifier()
	in := map[string]any{"claim_secret": identifier(), "device_name": "Second device", "device_token": deviceToken}
	request[any](t, app, "POST", path+"/claim", newCap, in, 404)
	in["claim_secret"] = base64.RawURLEncoding.EncodeToString(claim)
	request[any](t, app, "POST", path+"/claim", oldCap, in, 404)
	out := request[models.Credential](t, app, "POST", path+"/claim", newCap, in, 201)
	if out.AccountID != first.AccountID || out.DeviceID == first.DeviceID || out.Token != "" {
		t.Fatal("bad device credential")
	}
	request[any](t, app, "POST", path+"/claim", newCap, in, 404)
	request[any](t, app, "GET", path+"/frames", newCap, nil, 404)
	out.Token = deviceToken
	return out
}

func TestProtectedSyncLifecycle(t *testing.T) {
	app, ctx := appFor(t)
	first, err := services.Provision(ctx, "Fixture A", "Mac")
	if err != nil {
		t.Fatal(err)
	}
	other, err := services.Provision(ctx, "Fixture B", "Other")
	if err != nil {
		t.Fatal(err)
	}
	second := enroll(t, app, first, false)
	third := enroll(t, app, first, true)
	request[any](t, app, "GET", "/devices", identifier(), nil, 401)
	request[any](t, app, "DELETE", "/devices/"+second.DeviceID, other.Token, nil, 404)
	request[any](t, app, "DELETE", "/devices/"+first.DeviceID, first.Token, nil, 409)
	b, err := aes.NewCipher(randBytes())
	if err != nil {
		t.Fatal(err)
	}
	aead, err := cipher.NewGCM(b)
	if err != nil {
		t.Fatal(err)
	}
	nonce := randBytes()[:aead.NonceSize()]
	plain := []byte("https://example.test/a?access=DEMO#intro")
	packet := aead.Seal(nonce, nonce, plain, nil)
	e := models.Event{ID: identifier(), KeyEpoch: 1, Ciphertext: packet}
	batch := func(events ...models.Event) map[string]any { return map[string]any{"events": events} }
	out := request[struct{ Receipts []models.Receipt }](t, app, "POST", "/sync/push", first.Token, batch(e), 200)
	if len(out.Receipts) != 1 || out.Receipts[0].Cursor != 1 {
		t.Fatal(out)
	}
	request[any](t, app, "POST", "/sync/push", first.Token, batch(e), 200)
	request[any](t, app, "POST", "/sync/push", second.Token, batch(e), 409)
	altered := e
	altered.Ciphertext = randBytes()
	pending := models.Event{ID: identifier(), KeyEpoch: 1, Ciphertext: randBytes()}
	request[any](t, app, "POST", "/sync/push", first.Token, batch(pending, altered), 409)
	request[any](t, app, "POST", "/sync/push", first.Token, map[string]any{"events": []any{map[string]any{"id": identifier(), "key_epoch": 1, "ciphertext": randBytes(), "url": string(plain)}}}, 400)
	page := request[models.EventPage](t, app, "GET", "/sync/pull?after=0&limit=1", second.Token, nil, 200)
	if len(page.Events) != 1 || page.Cursor != 1 || page.More || !bytes.Equal(page.Events[0].Ciphertext, packet) {
		t.Fatal(page)
	}
	clear, err := aead.Open(nil, page.Events[0].Ciphertext[:aead.NonceSize()], page.Events[0].Ciphertext[aead.NonceSize():], nil)
	if err != nil || !bytes.Equal(clear, plain) {
		t.Fatal("client could not decrypt the exact link")
	}
	isolated := request[models.EventPage](t, app, "GET", "/sync/pull", other.Token, nil, 200)
	if len(isolated.Events) != 0 {
		t.Fatal("account crossed")
	}
	var stored []byte
	if err := db.From(ctx).QueryRowContext(ctx, "SELECT ciphertext FROM orlo_sync_events WHERE account_id=$1", first.AccountID).Scan(&stored); err != nil || !bytes.Equal(stored, packet) || bytes.Contains(stored, plain) {
		t.Fatal("unexpected durable payload")
	}
	revoke := request[map[string]int64](t, app, "DELETE", "/devices/"+second.DeviceID, first.Token, nil, 200)
	if revoke["key_epoch"] != 2 {
		t.Fatal(revoke)
	}
	request[any](t, app, "GET", "/sync/pull", second.Token, nil, 401)
	request[any](t, app, "POST", "/sync/push", third.Token, batch(pending), 409)
	pending.KeyEpoch = 2
	request[any](t, app, "POST", "/sync/push", third.Token, batch(pending), 200)
	page = request[models.EventPage](t, app, "GET", "/sync/pull?after=0&limit=1", first.Token, nil, 200)
	if len(page.Events) != 1 || page.Cursor != 1 || !page.More || page.KeyEpoch != 2 {
		t.Fatal(page)
	}
	page = request[models.EventPage](t, app, "GET", fmt.Sprintf("/sync/pull?after=%d", page.Cursor), first.Token, nil, 200)
	if len(page.Events) != 1 || page.Cursor != 2 || page.More {
		t.Fatal(page)
	}
}

func TestPairingExpiry(t *testing.T) {
	app, ctx := appFor(t)
	p := request[models.Pairing](t, app, "POST", "/pairings", "", nil, 201)
	if _, err := db.Exec(ctx, "UPDATE orlo_pairings SET expires_at=now()-interval '1 second' WHERE id=$1", p.ID); err != nil {
		t.Fatal(err)
	}
	request[any](t, app, "GET", "/pairings/"+p.ID+"/frames", p.PhoneToken, nil, 404)
	if _, err := services.PrunePairings(ctx); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := db.From(ctx).QueryRowContext(ctx, "SELECT count(*) FROM orlo_pairings WHERE id=$1", p.ID).Scan(&count); err != nil || count != 0 {
		t.Fatal("expired pairing survived prune")
	}
}

func TestDecoderRejectsTrailingBodyAndKeepsResponseGeneric(t *testing.T) {
	opts := bootstrap.Options()
	opts.Env = config.NewEnv(map[string]string{"APP_ENV": "testing", "APP_KEY": "base64:" + base64.StdEncoding.EncodeToString(randBytes())})
	app, err := laravel.New(opts)
	if err != nil {
		t.Fatal(err)
	}
	defer app.Close()
	req := httptest.NewRequest("POST", "/api/v1/sync/push", strings.NewReader(`{"events":[]} {}`))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")
	w := httptest.NewRecorder()
	app.ServeHTTP(w, req)
	if w.Code != 400 || !strings.Contains(w.Body.String(), "invalid_request") {
		t.Fatal(w.Code, w.Body.String())
	}
}

func TestConcurrentWritersDoNotLeaveCursorGaps(t *testing.T) {
	_, ctx := appFor(t)
	d, err := services.Provision(ctx, "Concurrent", "Device")
	if err != nil {
		t.Fatal(err)
	}
	const writers = 12
	start := make(chan struct{})
	errs := make(chan error, writers)
	for range writers {
		go func() {
			<-start
			_, err := services.Push(ctx, d.Token, []models.Event{{ID: identifier(), KeyEpoch: 1, Ciphertext: randBytes()}})
			errs <- err
		}()
	}
	close(start)
	for range writers {
		if err := <-errs; err != nil {
			t.Fatal(err)
		}
	}
	page, err := services.Pull(ctx, d.Token, 0, writers)
	if err != nil || len(page.Events) != writers || page.More {
		t.Fatal(page, err)
	}
	for i, e := range page.Events {
		if e.Cursor != int64(i+1) {
			t.Fatalf("expected cursor %d, got %d", i+1, e.Cursor)
		}
	}
}
