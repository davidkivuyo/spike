# Blocklist update publishing (Phase 2)

Protect supports **signed, manual/opt-in** blocklist updates. No telemetry. No auto-download unless the user enables daily check.

## Manifest format

Host a JSON manifest over HTTPS:

```json
{
  "version": 2,
  "sha256": "<hex sha256 of blocklist.txt bytes>",
  "url": "https://your-host/protect/blocklist.txt",
  "signature": "<base64 signature>"
}
```

The app verifies the signature over this exact UTF-8 string:

```text
{version}\n{sha256}\n{url}
```

## Signing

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

3. Build/sign the manifest after regenerating the blocklist:

```sh
python3 tools/build_tracker_catalog.py
python3 tools/sign_blocklist_manifest.py \
  --version 2 \
  --blocklist-url https://your-host/protect/blocklist.txt \
  --blocklist-file ./data/blocklist.txt \
  --private-key-pem ./release-ed25519-private.pem \
  --out manifest.json
```

4. Upload `blocklist.txt` and `manifest.json` to HTTPS hosting (same origin not required).

## Release process (human)

- Review blocklist diff (`git diff -- data/blocklist.txt`) for false positives / missing critical domains.
- Bump manifest `version` (monotonic integer).
- Sign with the offline private key.
- Publish HTTPS assets.
- In app: Settings/Check blocklist update -> paste manifest URL -> Check & apply.
- Verify status shows new version and protection still works (including FCM allowlist).
- Keep previous blocklist available for rollback.

## Security notes

- HTTPS only.
- Pinned public key; invalid signature is rejected.
- SHA-256 verified before apply.
- Atomic local write + previous backup (`blocklist.prev.txt`).
- No telemetry/upload of user DNS data.
