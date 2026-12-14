# Release / CI / F-Droid notes (Phase 2)

## CI
- GitHub Actions workflow: `.github/workflows/android.yml`.
- Trigger: tag pushes only (`on.push.tags`). Normal branch pushes and PRs do
  not run this workflow.
- `build` job: JDK 17 + Gradle, builds the debug APK and uploads it as
  `protect-debug-apk`.
- `release` job (after `build`): signs `manifest.json` for the reviewed,
  committed `data/blocklist.txt`, verifies hash/signature/pinned key, and
  publishes a GitHub Release with `blocklist.txt`, `manifest.json`, and
  `app-debug.apk`.

## Blocklist release setup (one-time, human)

1. Generate the Ed25519 signing key offline (see `docs/UPDATE-PUBLISHING.md`).
2. Add the private key PEM as the repository secret `BLOCKLIST_SIGNING_KEY`.
3. Pin the matching public key in
   `prototype/app/src/main/java/app/protect/spike/BlocklistUpdater.kt`
   (`PINNED_PUBLIC_KEY_B64`). The release job fails if these do not match.
4. Optional: set the repository variable `BLOCKLIST_BASE_URL`
   (default `https://spike.larason.space`).
5. Point the `spike.larason.space` proxy at the latest release assets
   (Cloudflare Worker/Redirect Rule steps: [`docs/CLOUDFLARE-PROXY.md`](CLOUDFLARE-PROXY.md)):
   - `https://spike.larason.space/manifest.json`
     -> `https://github.com/davidkivuyo/spike/releases/latest/download/manifest.json`
   - `https://spike.larason.space/blocklist.txt`
     -> `https://github.com/davidkivuyo/spike/releases/latest/download/blocklist.txt`

## Publishing a release

```sh
# 1. Refresh and review the blocklist, then commit it.
python3 tools/build_tracker_catalog.py
git diff -- data/blocklist.txt
git add data/blocklist.txt
git commit -m "data: refresh blocklist"

# 2. Tag the reviewed commit.
git tag v0.1.0
git push origin main
git push origin v0.1.0
```

The tag push runs the `release` job. After it finishes, verify:

- `https://spike.larason.space/manifest.json` returns the new manifest.
- `https://spike.larason.space/blocklist.txt` matches the manifest SHA-256.
- In the app: TUNE -> Check blocklist update -> `https://spike.larason.space/manifest.json`
  -> Check & apply, then restart protection.

## F-Droid (initial wiring)
- In-repo metadata: `metadata/en-US/` (title/short/full description, changelog).
- F-Droid submission still requires an `fdroiddata` recipe (`metadata/app.protect.spike.yml`)
  maintained in the F-Droid data repo.

## Reproducible build checklist (human)
- Pin JDK/Gradle/AGP versions (already pinned in wrapper/gradle files).
- Build from a clean tagged commit.
- Use the same build environment as CI/F-Droid.
- Note: `tools/build_tracker_catalog.py` writes a generation timestamp into
  `blocklist.txt`; compare the domain content, not that comment line.
- Verify APK with `apksigcopier`/`diffoscope` against F-Droid/CI artifacts.

## Play Store
- Not targeted for Phase 2. If attempted later, complete VpnService policy
  declaration and legal/licensing review.
