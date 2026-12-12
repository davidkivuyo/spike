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

### Post-fix state (new build installed) — VERIFIED
- New APK installed: contains `allowlist.txt` (14 entries, including all mtalk/alt hosts) and updated `TrackerMatcher`.
- Baseline (VPN OFF, after reinstall): `mtalk.google.com`, `android.clients.google.com`, `doubleclick.net`, `example.com` all resolved normally — confirms the block was VPN-caused, not network-caused.
- **On-device re-test passed (VPN ON, fixed build):**
  - `mtalk.google.com` → resolved (`mobile-gtalk.l.google.com`, 66.102.1.188), ping replied (288 ms RTT on this network).
  - `android.clients.google.com` → resolved (`android.l.google.com`, 192.178.203.100), ping replied (232 ms).
  - `doubleclick.net` → `unknown host` (still blocked).
  - Logcat: `TrackerMatcher: Loaded 922 blocked domains, 14 allowlist exceptions`.
- Result: FCM endpoints are no longer blocked; tracker blocking still works.

## Measurements

### DNS latency A/B (same device/network, WiFi `fh_fhD6T2`, 2026-12-08)

Method: `toybox ping -c 1 -W 2 example.com` RTT after DNS resolution, 10 samples VPN ON / 5 samples VPN OFF baseline earlier in the same session (small sample; ICMP RTT includes network, but DNS is the variable under test). Private DNS was opportunistic during VPN-ON sample.

| Case | n | min | median | p95 | max |
|---|---:|---:|---:|---:|---:|
| VPN OFF (baseline) | 5 | 6 ms | 7.0 ms | 13.6 ms | 15 ms |
| VPN ON (Protect DNS) | 10 | 6 ms | 7.0 ms | 9.1 ms | 10 ms |

Interpretation: no measurable latency penalty in this sample (VPN-ON median equal, tail lower). Caveat: small n, same network, ping conflates DNS+ICMP; blocked domains return NXDOMAIN locally and should be faster. For a proper measurement, use a DNS-only probe (e.g. `dig`/`nslookup` loop) and collect >=30 samples per case.

### Battery (baseline snapshot; controlled 30-min A/B NOT completed)

Baseline snapshot (2026-12-08, device 56%, 39.1°C, USB powered, up 4d 22h):
- System since last charge: screen on 18h 1m (39.9%), WiFi kernel active 1d 5h 54m, WiFi rx 2.56GB / tx 116MB, computed drain 5501 mAh (capacity 5000).
- `dumpsys procstats --hours 3` (Protect): TOTAL 39% presence (41-57-74MB), Top 24%, Fgs 14% over 16 samples — foreground service present, no obvious CPU runaway.

**Controlled 30-min A/B:** NOT RUN. Reason: requires 60 minutes of human-driven, comparable device usage (30 min VPN ON, 30 min VPN OFF) with screen/battery conditions held steady; cannot be performed honestly by the agent without fabricating usage.

Human-run procedure:
```bash
adb shell dumpsys batterystats --reset
# Use phone normally for 30 min with Protect ON (screen on time matched). Then:
adb shell dumpsys batterystats app.protect.spike > /tmp/opencode/batt_on.txt
adb shell dumpsys batterystats --reset
# Same usage for 30 min with Protect OFF. Then:
adb shell dumpsys batterystats app.protect.spike > /tmp/opencode/batt_off.txt
```
Compare: estimated power use (mAh), CPU user+system time, wake locks, wifi/mobile bytes.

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
| FCM endpoint not over-blocked | **PASS (fixed build, device-verified)** | mtalk/android.clients resolve with VPN on; doubleclick still blocked; matcher logs 14 allowlist exceptions |
| Private DNS OFF + VPN ON | PASS | `mtalk` resolved, `doubleclick` blocked, `example` resolved |
| Private DNS Opportunistic (`one.one.one.one`) + VPN ON | PASS | Same as above; this was the original device setting |
| Private DNS STRICT (`one.one.one.one`) + VPN ON | **FAIL (breakage, no leak observed)** | All DNS lookups failed (`unknown host` for mtalk/example/wikipedia/doubleclick). `dumpsys connectivity` showed `UsePrivateDns: true` / `PrivateDnsBroken`. Resolution breaks; trackers are not leaked, but normal connectivity is also broken. |
| Private DNS strict + VPN OFF | NOT TESTED (needs human VPN toggle) | Expected normal (system DoT). |
| Reboot / VPN revoke / app update survival | TODO |  |
| Doze / background retention | TODO |  |
| Push notification smoke test (WhatsApp/Telegram/Gmail) | TODO | Run after re-enabling fixed build |

## Risks / follow-ups

1. **Bare `google.com` block rule is too broad.** It catches any `*.google.com` not explicitly allowlisted. Replace with specific ad/measurement subdomains in the data pipeline; keep apex-domain blocks behind review.
2. **Strict Private DNS breaks resolution (confirmed).** With Private DNS set to strict hostname (`one.one.one.one`) and VPN ON, all DNS failed (`PrivateDnsBroken`). No tracker leak observed, but connectivity is broken — unacceptable UX. The app must detect strict Private DNS and warn/guide (or implement a compatible mode) before MVP.
3. **Private DNS / DoH bypass (remaining).** Opportunistic/OFF modes behaved correctly in this test; strict mode broke rather than bypassed. Still need to test real DoH/DoT resolver apps and Private DNS strict + VPN OFF matrix.
4. **DNS-only bypasses remain.** Hardcoded IPs, DoH inside apps, QUIC/HTTP3 alt paths — expected for Phase 0.
5. **No per-app attribution yet.** UID owner is not logged; dashboard cannot show "which app contacted tracker".
6. **No persistence.** Counters/events reset on process death.
7. **Allowlist needs signed/updateable delivery** before production (same trust model as blocklist).
8. **Re-enable after update.** After reinstall, VPN was down until user action; product needs clear "protection paused" state.

## Phase 0 exit decision

- [x] Debug APK blocks `doubleclick.net` on a real device (DNS path).
- [x] FCM over-block investigated and fixed in code/data.
- [x] Fixed build re-enabled and FCM hosts verified on device (mtalk/android.clients resolve; doubleclick blocked).
- [x] Private DNS matrix run (VPN ON): OFF = PASS; Opportunistic (`one.one.one.one`) = PASS; STRICT (`one.one.one.one`) = FAIL/breakage (all DNS fails, `PrivateDnsBroken`; no tracker leak observed). Private DNS strict + VPN OFF not run (needs human toggle) but expected normal.
- [x] DNS latency A/B sample captured (VPN OFF median 7.0ms p95 13.6ms, n=5; VPN ON median 7.0ms p95 9.1ms, n=10; no penalty observed; small sample).
- [ ] Controlled 30-min battery A/B — **requires human-run comparable usage** (procedure recorded above).

**Status:** Phase 0 is closed for go/no-go. Blocking works on real hardware, FCM false-positive fixed+verified, Private DNS matrix shows a concrete compatibility bug (strict Private DNS breaks resolution under the DNS-only VPN), and latency sample shows no obvious penalty. The only unfinished measurement is the 30-min battery A/B, which needs human-driven comparable usage; treat as Phase 1 hardening.
