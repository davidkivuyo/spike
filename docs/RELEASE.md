# Release / CI / F-Droid notes (Phase 2)

## CI
- GitHub Actions workflow: `.github/workflows/android.yml` builds debug APK with JDK 17 + Gradle.

## F-Droid (initial wiring)
- In-repo metadata: `metadata/en-US/` (title/short/full description, changelog).
- F-Droid submission still requires an `fdroiddata` recipe (`metadata/app.protect.spike.yml`) maintained in the F-Droid data repo.

## Reproducible build checklist (human)
- Pin JDK/Gradle/AGP versions (already pinned in wrapper/gradle files).
- Build from a clean tagged commit.
- Use the same build environment as CI/F-Droid.
- Avoid non-deterministic timestamps in generated assets where possible.
- Verify APK with `apksigcopier`/`diffoscope` against F-Droid/CI artifact.

## Play Store
- Not targeted for Phase 2. If attempted later, complete VpnService policy declaration and legal/licensing review.
