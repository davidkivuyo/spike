# Phase 0 Spike Findings

Date: 2026-12-08  
Build under test: `app.protect.spike` `0.1-spike` (versionCode 1), debug APK  
Data snapshot: 922 blocked domains, 14 allowlisted platform exceptions (5 base + 9 alt mtalk hosts)

## Verdict: `mtalk.google.com` block claim

**True (confirmed on-device).**

- `mtalk.google.com` is the Firebase Cloud Messaging (FCM) mobile connection (MCS) endpoint used by Google Play Services for the persistent push socket (TCP 5228, fallback 5229/5230/443 per FCM docs). Blocking it can delay or prevent push notifications.
- In this project, the DNS block was real: `data/blocklist.txt` contained `google.com` (Exodus entry: "Google Ads"). `TrackerMatcher` uses suffix matching, so `*.google.com` resolved as blocked.
- On the physical device, with Protect running, both `mtalk.google.com` and `android.clients.google.com` returned `unknown host`. Tracker domains (`doubleclick.net`, `appsflyer.com`) were also blocked; normal domains (`example.com`, `wikipedia.org`) resolved.
- **Fix applied:** added `data/allowlist.txt` / `assets/allowlist.txt` and made the matcher check the allowlist before the blocklist. Allowlisted FCM endpoints:
  - `mtalk.google.com`, `mtalk4.google.com`, `alt1..8-mtalk.google.com` (MCS)
  - `android.clients.google.com` (legacy MCS fallback)
  - `fcm.googleapis.com`, `fcmregistrations.googleapis.com`, `firebaseinstallations.googleapis.com` (FCM registration/token/installations)
- **Residual risk:** the bare `google.com` block rule is overly broad (it blocks many `*.google.com` subdomains). The allowlist covers known FCM hosts but not every possible Google service subdomain. The data pipeline should replace the apex `google.com` rule with specific ad/measurement hosts, or treat apex Google domains as requiring explicit review.

## Device

| Field | Value |
|---|---|
| Model | Samsung SM-A135F (`a13nnxx`) |
| Android | 12 (SDK 31) |
| Display | 1080x2408, 450dpi (override 420dpi) |
| Network during test | WiFi `fh_fhD6T2` (192.168.1.2), WiFi DNS 8.8.8.8/8.8.4.4 |
| Private DNS | mode=`opportunistic`, specifier=`one.one.one.one` |
| Battery during observation | 56%, 39.1°C, USB powered |
| App install | `app.protect.spike 0.1-spike` (v1), first install 2026-12-08 11:32:49, updated 2026-12-08 12:22:39 |

## What was observed

### Service / VPN
- `ProtectVpnService` was running as a foreground service (notification channel `protect_status`, id 41) before the FCM-fix reinstall.
- Logcat showed `TrackerMatcher: Loaded 922 blocked domains` on service start (old build, before allowlist logging).
- After reinstall/force-stop the service was **not** running; it requires the user to tap **Enable protection** and accept the VPN consent again. The new APK is installed but not active until re-enabled on device.

### DNS blocking behaviour (VPN active, old build)
Observed via `adb shell ping -c 1 -W 3 <host>` while the VPN was active:

| Host | Result | Expected |
|---|---|---|
| `mtalk.google.com` | `unknown host` (blocked) | **should resolve** (FCM) |
| `android.clients.google.com` | `unknown host` (blocked) | **should resolve** (FCM fallback) |
| `firebaseinstallations.googleapis.com` | resolved (172.217.118.4) | resolve |
| `fcm.googleapis.com` | resolved (216.239.36.57) | resolve |
| `doubleclick.net` | `unknown host` (blocked) | blocked |
| `appsflyer.com` | `unknown host` (blocked) | blocked |
| `example.com` | resolved | resolve |
| `wikipedia.org` | resolved | resolve |

This confirms the spike blocks tracker DNS and also confirms the FCM over-block.

### Post-fix state (new build installed)
- New APK installed: contains `allowlist.txt` (14 entries, including all mtalk/alt hosts) and updated `TrackerMatcher`.
- VPN not re-enabled after reinstall (needs on-device user action).
- **TODO (manual, on device):** tap Enable protection, then re-run the DNS table above. `mtalk.google.com` and `android.clients.google.com` must resolve; tracker domains must remain blocked.

## Measurements (to complete)

### DNS latency
TODO — measure with VPN off vs on (same network):
```bash
# On device / via adb shell, repeat 10x each
adb shell 'for i in 1 2 3 4 5 6 7 8 9 10; do time -p nslookup example.com 2>&1 | grep real; done'
```
Record median/p95. Compare OFF vs ON. Note DoH upstream adds RTT; local NXDOMAIN for blocked domains should be near-zero.

### Battery
TODO — 30-minute controlled run:
```bash
adb shell dumpsys batterystats --reset
# use device normally for 30 min with VPN ON; record screen-on time
adb shell dumpsys batterystats app.protect.spike > /tmp/opencode/batterystats_on.txt
# repeat with VPN OFF
```
Record: estimated power use (mAh), CPU time, mobile/wifi bytes, wake locks. The 3h procstats snapshot showed `app.protect.spike` at 39% process presence (Top 24%, Fgs 14%) over the sample window — this is presence, not a battery-drain measurement; do a proper before/after.

### Memory / stability
TODO:
```bash
adb shell dumpsys meminfo app.protect.spike
adb logcat -d -s ProtectVpnService DnsProxy TrackerMatcher AndroidRuntime
```

## Functional checks

| Check | Result | Notes |
|---|---|---|
| Install debug APK on real device | PASS | SM-A135F, Android 12 |
| VPN consent + foreground service | PASS (previous run) | Service was foreground, notification id 41 |
| Tracker DNS blocked | PASS | `doubleclick.net`, `appsflyer.com` → unknown host |
| Normal DNS resolves | PASS | `example.com`, `wikipedia.org` resolved |
| FCM endpoint not over-blocked | **FAIL (old build) / FIXED in code, PENDING device re-test** | `mtalk.google.com` blocked by `google.com` suffix rule |
| Private DNS off/on behaviour | TODO | Device was `opportunistic` with `one.one.one.one`; test strict Private DNS ON and OFF |
| Reboot / VPN revoke / app update survival | TODO |  |
| Doze / background retention | TODO |  |
| Push notification smoke test (WhatsApp/Telegram/Gmail) | TODO | Run after re-enabling fixed build |

## Risks / follow-ups

1. **Bare `google.com` block rule is too broad.** It catches any `*.google.com` not explicitly allowlisted. Replace with specific ad/measurement subdomains in the data pipeline; keep apex-domain blocks behind review.
2. **Private DNS / DoH bypass.** Device uses opportunistic private DNS (`one.one.one.one`). Strict Private DNS can bypass the local VPN DNS path depending on Android behavior; must be tested and surfaced in UX.
3. **DNS-only bypasses remain.** Hardcoded IPs, DoH inside apps, QUIC/HTTP3 alt paths (not applicable to this DNS spike) — expected for Phase 0.
4. **No per-app attribution yet.** UID owner is not logged; dashboard cannot show "which app contacted tracker".
5. **No persistence.** Counters/events reset on process death.
6. **Allowlist needs signed/updateable delivery** before production (same trust model as blocklist).
7. **Re-enable after update.** After reinstall, VPN was down until user action; product needs clear "protection paused" state.

## Phase 0 exit decision

- [x] Debug APK blocks `doubleclick.net` on a real device (DNS path).
- [x] FCM over-block investigated and fixed in code/data.
- [ ] Fixed build re-enabled and FCM hosts verified on device.
- [ ] Private DNS OFF/strict ON matrix.
- [ ] DNS latency measured.
- [ ] Battery measured (30 min controlled).
- [ ] Phase 1 plan updated from findings.

**Status:** Phase 0 spike is functionally proven for DNS blocking, but **not closed** until the fixed APK is re-enabled on-device and Private DNS/battery/latency checks are recorded.
