# Blocklist update publishing (Phase 2)

Protect supports **signed, manual/opt-in** blocklist updates. No telemetry. No auto-download unless the user enables daily check.

## CI release (GitHub Actions)

Tag pushes (for example `v0.1.0`) run the `release` job in
`.github/workflows/android.yml`. It:

1. builds the debug APK,
2. takes the reviewed, committed `data/blocklist.txt`,
3. signs a manifest with an Ed25519 key from the `BLOCKLIST_SIGNING_KEY` secret,
4. verifies the SHA-256, the signature, and that the signing key matches the
   app's pinned `PINNED_PUBLIC_KEY_B64`,
5. publishes a GitHub Release containing `blocklist.txt`, `manifest.json`, and
   `app-debug.apk`.

Regenerate and review the blocklist **before** tagging:

```sh
python3 tools/build_tracker_catalog.py
git diff -- data/blocklist.txt   # review for false positives / missing domains
git add data/blocklist.txt
git commit -m "data: refresh blocklist"
```

CI signs exactly the committed list, so the release is reproducible from the tag.

### Required repository setup (once)

- **Secret** `BLOCKLIST_SIGNING_KEY`: the Ed25519 private key in PEM form
  (multiline). Generate it offline and never commit it:

  ```sh
  openssl genpkey -algorithm ED25519 -out release-ed25519-private.pem
  openssl pkey -in release-ed25519-private.pem -pubout -out release-ed25519-public.pem
  ```

- **Pin the public key** in the app (see below) so the release job can pass its
  key-match check. Until this is done, the release job fails on purpose — a
  manifest signed with an unpinned key would be rejected by the app.

- **Variable** `BLOCKLIST_BASE_URL` (optional): public HTTPS base URL. Defaults
  to `https://spike.larason.space`. The manifest points at
  `${BLOCKLIST_BASE_URL}/blocklist.txt`.

### Custom-domain proxy

The release assets are proxied at `https://spike.larason.space`:

| URL | Serves |
|---|---|
| `https://spike.larason.space/manifest.json` | latest release `manifest.json` |
| `https://spike.larason.space/blocklist.txt` | latest release `blocklist.txt` |

GitHub already exposes stable "latest release" asset URLs:

```text
https://github.com/davidkivuyo/spike/releases/latest/download/manifest.json
https://github.com/davidkivuyo/spike/releases/latest/download/blocklist.txt
```

Configure the `spike.larason.space` proxy/CDN to reverse-proxy or redirect
those paths to these `latest/download` URLs (or to the equivalent release
assets). Keep HTTPS and do not cache `manifest.json` for long.

Step-by-step Cloudflare setup (Worker proxy + Redirect Rule alternative):
[`docs/CLOUDFLARE-PROXY.md`](CLOUDFLARE-PROXY.md).

## Manifest format

The app fetches a JSON manifest over HTTPS:

```json
{
  "version": 42,
  "sha256": "<hex sha256 of blocklist.txt bytes>",
  "url": "https://spike.larason.space/blocklist.txt",
  "signature": "<base64 signature>"
}
```

The app verifies the signature over this exact UTF-8 string:

```text
{version}\n{sha256}\n{url}
```

## Signing / pinning

1. Generate an Ed25519 private key (keep offline):

```sh
openssl genpkey -algorithm ED25519 -out release-ed25519-private.pem
openssl pkey -in release-ed25519-private.pem -pubout -out release-ed25519-public.pem
```

2. Extract the X.509 SubjectPublicKeyInfo public key bytes as Base64 and pin it in:
   `prototype/app/src/main/java/app/protect/spike/BlocklistUpdater.kt` (`PINNED_PUBLIC_KEY_B64`).

```sh
openssl pkey -pubin -in release-ed25519-public.pem -outform DER | base64 -w0
```

3. Store the private key PEM as the `BLOCKLIST_SIGNING_KEY` repository secret.

## Manual publishing (fallback)

```sh
python3 tools/build_tracker_catalog.py   # or --offline with data/raw/ present
python3 tools/sign_blocklist_manifest.py \
  --version 42 \
  --blocklist-url https://spike.larason.space/blocklist.txt \
  --blocklist-file ./data/blocklist.txt \
  --private-key-pem ./release-ed25519-private.pem \
  --out manifest.json
```

Upload `blocklist.txt` and `manifest.json` to the proxy target (normally by
publishing a GitHub Release, or the hosting behind `spike.larason.space`).

## Release process (human)

- Review blocklist diff (`git diff -- data/blocklist.txt`) for false positives / missing critical domains.
- Bump the manifest `version` monotonically. CI uses `github.run_number`.
- Sign with the offline private key.
- Publish the release/assets over HTTPS.
- In app: Settings/Check blocklist update -> manifest URL (`https://spike.larason.space/manifest.json`) -> Check & apply.
- Verify status shows the new version and protection still works (including the FCM allowlist).
- Keep previous blocklists available for rollback.

## Security notes

- HTTPS only.
- Pinned public key; invalid signature is rejected.
- CI refuses to publish if the signing key does not match the pinned key.
- SHA-256 verified before apply.
- Atomic local write + previous backup (`blocklist.prev.txt`).
- No telemetry/upload of user DNS data.
