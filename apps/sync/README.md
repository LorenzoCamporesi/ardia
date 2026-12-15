# Volta Sync

API-only Laravel Go service. PostgreSQL holds device-credential hashes, short-lived relay frames and a log of opaque encrypted changes. No Next.js, Redis, WebSocket, provider integration, or external runtime dependency beyond PostgreSQL.

This is an opt-in, self-hosted alpha. An operator provisions the first device with a Laravel command; there is no public registration, email login, recovery UI, account billing, or deployed service. A device token authenticates a device; it is not a vault key. The server cannot validate that opaque bytes are encrypted: clients must encrypt/authenticate before upload. Native client wiring and the user-facing account flow are not part of this PR.

## Start with Podman

From `apps/sync`, copy `.env.example` to `.env`. Set `APP_KEY=base64:<32 random bytes, base64-encoded>` and a random database password. Set `DATABASE_URL` to `postgres://orlo:<URL-encoded password>@db:5432/orlo?sslmode=disable` for the isolated local Compose network. Do not copy these settings into a public deployment as-is.

```sh
podman compose up --build -d
curl --fail http://127.0.0.1:8090/up
```

Compose runs migrations in a separate one-shot service; it never loads sample data. Provision an account and its first device using a private terminal:

```sh
podman compose exec -T api /orlo-sync orlo:provision --account Personal --device Mac
```

The result contains a bearer token. Transfer it securely to the first client or a local test fixture; don't put it in Git, logs, screenshots, chat or shell arguments. Label and device name are operational metadata visible to the server. Schedule `orlo:prune-pairings` once a minute if running a shared test system; expired frames are inaccessible immediately and are also pruned during the next pairing creation.

For controlled remote use, terminate TLS in a reverse proxy, rate limit public pairing creation and API requests, cap request bodies, never log authorization headers or request/response bodies, and separate migration credentials from runtime grants. Compose binds only to loopback. `/up` is a liveness check, not a proof of database readiness.

## Pairing contract

The desktop creates the relay session and displays its QR. It retains `desktop_token` and puts the pairing ID, `phone_token` and a fresh independent 32-byte random secret in the QR. The QR secret is **never** sent to the server. The phone scans it. On a mutually authenticated session such as Noise NNpsk0, the existing device confirms the peer and sends the vault key plus its epoch to the new device; the existing device can be on either side. Bind the transcript to the protocol version, server origin, pairing ID and roles. Do not approve a peer until the handshake confirms that binding.

Both parties post opaque frames with their role bearer; they only receive frames from the other role. Store the QR secret and transcript only in memory. The new device creates an independent random `claim_secret` and sends it through the encrypted channel to the existing device. After user consent, the existing device submits the SHA-256 digest of the decoded claim secret (base64url without padding), its own role token and its active device bearer to `approve`. The new device redeems the original secret with its role token and a newly generated independent 32-byte `device_token`. Send vault data only after validating the peer and epoch. The server checks the existing device credential and relay capability; only clients can authenticate the Noise transcript. A pairing expires after five minutes, and successful redemption consumes it and clears frames. A client that loses the claim response can check its already-generated bearer with `GET /devices` rather than reuse the claim.

## Sync contract

- Push up to 16 opaque operations with stable 32-byte random event IDs encoded as base64url without padding. Each ciphertext contains the client's authenticated envelope (including nonce as needed). Bind cryptography to account, record ID and key epoch; encrypt URLs, titles, operation type, tombstones and contents. JSON byte fields use standard padded base64.
- A batch is atomic. Retrying an identical event from its original device returns the original cursor; reusing the ID with different bytes, epoch or device yields a conflict. The per-account cursor reflects commit order. Pull in pages; advance the local cursor only after processing a page. Merge record revisions client-side. Cursors are not authorization or an anti-rollback witness.
- Device revocation blocks the token and invalidates pending approved pairings in the same transaction. New writes must use the incremented epoch. Clients must generate a fresh key, distribute it only to remaining trusted devices, and retain old keys only as needed for history. A revoked device may still hold data it already downloaded; changing an integer on the server is not key rotation. This API never sees the key or implements recovery.
- Preview bounds: 16 active devices, 50,000 durable events per account, 64 KiB per event, 1,000 temporary relay sessions, and 12 frames per direction per session. No automatic compaction or public signup. Start with saved links and bookmarks in client integration. Never sync website cookies, browser sessions, private tabs or the QR secret.

See [OpenAPI](openapi.yaml). `go test ./...` runs unit checks; set `ORLO_TEST_DATABASE_URL` to a disposable PostgreSQL database to also exercise migrations and the API over the real Laravel router. CI always provides it.


## Self-registration for the desktop preview

1. Apply the database migrations, then set `ORLO_SELF_REGISTRATION=true` on
   the API service and restart it. Leave it off where signup is not intended.
2. Connect Volta desktop to your HTTPS origin under Settings → General → Sync.
   Save the origin, then select **Register This Device** to create a new Volta
   account and register its first device. Existing CLI-provisioned accounts
   and other devices are not replaced.
3. No per-user server command, email login or existing account is required.
   The device token and an independent vault key are created locally and
   stored in the OS credential store. The backend keeps only a hash of the
   device token. A retry or interrupted response does not create an extra
   account. This is initial enrollment only; desktop data sync, QR pairing
   and recovery are not part of this flow.

Only expose registration on a TLS endpoint you intend to use for signup.
Keep the gateway's own rate limit in place for public deployments. The
endpoint has a request-level throttle and an hourly creation budget shared
by all API replicas. Registration does not grant access to existing
accounts, other people's devices or stored events.

## Open Mac tabs on Android

Update **both** clients before turning on this category. Enable **Open Tabs on
This Mac** on macOS and **Open tabs from Mac** on Android under
**Settings → Sync → Browser Data Sync** (on macOS, Sync is in General).
On Android select the linked profile to see titles and sites from the Mac.
The list is read-only and does not restore or automatically open anything.
Android does not upload open tabs. No server update is required, but a client
from before this category was introduced cannot replay the new record kind.

Only current HTTP(S) tabs in linked normal desktop windows are published.
Incognito, internal pages, URLs with embedded credentials and unopened pinned
shortcuts are excluded. Each Mac and profile has its own encrypted snapshot,
up to 100 tabs (fewer with long titles or addresses). Closing a tab removes
it from the next snapshot; use **Sync Now** or let the foreground schedule run.
Unchanged snapshots are renewed periodically while the Mac is active and
stop being shown 24 hours after the last update. Turning off sharing attempts
to clear earlier snapshots immediately without uploading pending tabs; if the
Mac is offline the last visible snapshot expires. This clears the current
view, not historical encrypted events in the server journal.

## Synced Links on macOS and Android

After registration and QR pairing, use **Settings → Sync → Synced Links** on both devices. On desktop, Sync is in General. Add a link there, then choose **Sync Now** on the other device. Android also lets you explicitly copy an item from the existing local Saved Links list. That copy does not enroll the local collection in sync. Editing or removing an item in Synced Links propagates to the other device. Open tabs, passwords and private sessions are not uploaded. The saved-links collection does not enroll your history or bookmarks automatically.

Clients derive a separate AES-256-GCM event key from the paired vault key, account and epoch. The server sees a device credential and opaque journal data; not URLs, titles, tags or descriptions. Clients persist pending encrypted changes before sending. If the reply is lost, the same event ID and ciphertext are sent again. The replay cursor is saved atomically with the applied collection. A changed epoch stops the current session until a new authorized key is available; this preview does not rotate or recover keys automatically.

### Browser history and bookmarks

Enable each category on each paired device under **Settings → Sync → Browser Data Sync**. The default profile is linked automatically. For another normal desktop profile or Android section, generate a sync profile code on **one device only** and paste it into the corresponding profile or section on the other already paired device. Do not generate a second code: a device cannot silently reassign a linked profile. A profile code is not an account credential and cannot pair a device. Names are never used to guess the mapping.

Enabled categories sync automatically for linked normal profiles. While Volta is in use, the device runs one sync pass at a time. It checks at startup and when returning to the foreground, groups nearby local changes with a five-second debounce, and schedules a foreground check about every 30 seconds. On Android a network reconnect can wake it immediately; the system may also run a periodic job in the background when network and battery conditions permit, with no delivery-time guarantee. Each profile still has its own queue and replay cursor. Offline changes stay local and network retries back off. **Sync Now** still checks the selected profile explicitly. No server update is required for automatic scheduling.

Incognito is never eligible for sync. Browser data only accepts HTTP(S) addresses without embedded credentials. On Android, older rows with no reliable section attribution stay local rather than being sent as if they were from the default section. Bookmark transfer preserves folders and ordering and checks for local edits before applying a remote tree. History deletions apply to the synced view; timestamped deletion records keep older offline visits from reappearing, without rewriting the other device’s local history.

The four kinds of events share one account journal on the server. Received records must authenticate before being handed to a category. Each category advances only its own replay cursor; other kinds and other profile slots are ignored after authentication. Update both apps to the same build before enabling the additional categories. Earlier saved-links-only preview builds do not understand these new event kinds.

With a disposable local API, PostgreSQL and self-registration enabled, exercise the same client code without either UI:

```sh
ORLO_TEST_LINKS_ORIGIN=http://127.0.0.1:8080 cargo test --locked -p orlo-sync-client \
  --features live-test saved_links_exchange_with_laravel_and_postgresql
```

That fixture permits cleartext only over loopback and uses synthetic accounts. Application clients require HTTPS and reject redirects.
