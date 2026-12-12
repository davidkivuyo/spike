# Protect

**Research and a build plan for a local, open-source Android tracker blocker.**

Protect is an Android app concept that blocks hidden third-party trackers inside
other apps — the SDKs that send device identifiers, location, behaviour, and
sometimes contact data to Google, Meta, ad networks, attribution companies and data
brokers. It uses Android's `VpnService` as a **local** filter: no traffic is routed
through a remote server, and no data leaves the device.

This repository currently contains:

| Path | What it is |
|---|---|
| [`docs/RESEARCH.md`](docs/RESEARCH.md) | The tracker landscape, consent evidence, existing blockers, technical deep dive, Play policy, licensing |
| [`docs/PLAN.md`](docs/PLAN.md) | Product scope, UX, architecture, data model, blocklist pipeline, roadmap, risks |
| [`tools/build_tracker_catalog.py`](tools/build_tracker_catalog.py) | Merges DuckDuckGo + Exodus datasets into a normalized catalog |
| [`data/`](data/) | Generated catalog, 922-domain blocklist, SDK inventory, stats |
| [`prototype/`](prototype/) | A small, buildable Android spike that blocks tracker DNS locally |

---

## Why this exists

- **90.4%** of 959,000 analysed Play apps may share data with Google; about **40%**
  with Facebook (Binns et al., 2018).
- **71.3%** of 1,201 tested apps contacted tracker hosts within 15 seconds of first
  launch, but only **9.9%** asked for consent first (Kollnig et al., 2021).
- DuckDuckGo found hidden trackers in **96%** of popular free Android apps, with
  **87%** sending data to Google and **68%** to Facebook.
- The Exodus ETIP export contains **715 tracker entries** today (**432** flagged in
  Exodus); our merged catalog covers **987 tracker domains**, **922** of which are
  blockable.
- Android has no system-wide App Tracking Transparency. A local VPN is the only
  no-root way to see and block other apps' traffic.

Read the full story in [`docs/RESEARCH.md`](docs/RESEARCH.md).

---

## What the prototype does

The spike implements the **DNS-only split-tunnel** design:

```
apps → DNS query → TUN (10.111.222.2/32) → Protect
                                             ├─ blocked → synthetic NXDOMAIN
                                             └─ allowed → upstream DNS via protect()
```

- The VPN routes **only** its own DNS `/32`, so non-DNS traffic never enters the
  tunnel. No TCP/IP stack, no throughput cost.
- The bundled blocklist is loaded from `app/src/main/assets/blocklist.txt`.
- A small allowlist (`app/src/main/assets/allowlist.txt`) overrides the blocklist
  for essential platform endpoints (e.g. FCM `mtalk.google.com`) so push
  notifications are not broken by broad parent-domain rules.
- The UI shows status, blocked/allowed counts, and recent DNS activity.
- The launcher icon, round icon and in-app header logo are generated from
  `prototype/design/applogo.png` by `tools/make_icons.py` (adaptive icon on
  Android 8+, legacy tiles below that).
- It is deliberately tiny: Kotlin, no AndroidX, no third-party runtime libraries.

### Build and run

Requirements: JDK 17, Android SDK (platform 36, build-tools 36), Gradle 9.1+.

```bash
cd prototype
# Point Gradle at your SDK if ANDROID_HOME is not set:
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew assembleDebug
# or use Android Studio: open the prototype/ folder
```

Install the debug APK:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Open the app → **Enable protection** → accept the system VPN dialog → open another
app and watch events appear. To test blocking directly:

```bash
adb shell ping -c 1 doubleclick.net     # may be blocked / unresolved
```

> **Spike limitations:** DNS only. Apps using DNS-over-HTTPS, hardcoded IPs, QUIC, or
> a private DNS server can bypass it. It has no per-app controls, no boot receiver,
> and no blocklist updates. The production design is in [`docs/PLAN.md`](docs/PLAN.md).

### Verified behaviour

Tested on an Android 36 emulator (API 36):

| Query | Result |
|---|---|
| `doubleclick.net` | blocked (unknown host) |
| `appsflyer.com` | blocked |
| `graph.facebook.com` | blocked |
| `example.com` | resolved |
| `wikipedia.org` | resolved |

The service runs as a `specialUse` foreground service, forwards allowed DNS over
HTTPS (Cloudflare, with Google fallback), and falls back to UDP/53 if DoH fails.

---

## Key numbers from the generated catalog

Snapshot: 7 December 2026.

| Metric | Value |
|---|---:|
| Unique tracker domains (DDG + Exodus) | **987** |
| Blockable domains | **922** |
| Domains marked ignore for breakage | **65** |
| Tracker SDKs (Exodus ETIP) | **715** |
| SDKs with network signatures | **308** |
| DuckDuckGo app-tracker domains | **337** |
| DuckDuckGo entities / package names | **128 / 407** |
| SDK categories | Analytics 293, Ads 219, Location 93, Profiling 86, Identification 43, Crash 28 |

Top parent companies by blocklisted domain count across the merged catalog:
**Google (55), Alibaba/Umeng (37), ironSource/Supersonic (26), Fyber (23), InMobi
(21), Vungle/Liftoff (18), Microsoft (17), Mintegral (16), Adobe (14), Amazon (12),
Unity (12), AppLovin (11)**.

Regenerate:

```bash
python3 tools/build_tracker_catalog.py
# offline:
python3 tools/build_tracker_catalog.py --offline
```

Outputs:

- `data/tracker-catalog.json` — full catalog (domains + SDKs + provenance)
- `data/blocklist.txt` — newline-separated domains for the app
- `data/tracker-sdks.csv` — SDK inventory for review
- `data/stats.json` — counts used in the research

### Regenerate the app icon

Replace `prototype/design/applogo.png` (square PNG, ideally ≥1024×1024) and run:

```bash
python3 tools/make_icons.py
```

This rewrites the adaptive/legacy mipmaps and `res/drawable/logo.png`. It needs
Pillow, NumPy and SciPy (`pip install pillow numpy scipy`).

---

## Recommended build path

1. **DNS-first MVP** — local VPN, bundled list, dashboard, per-app toggles,
   signed updates, F-Droid/GitHub release.
2. **Full tunnel** — userspace TCP/IP stack, TLS SNI + IP blocking, QUIC/DoH
   handling, per-app firewall.
3. **Community** — list governance, false-positive reports, translations,
   reproducible builds.
4. **Optional** — WireGuard upstream compatibility, Play Store release.

Detailed scope, architecture and estimates: [`docs/PLAN.md`](docs/PLAN.md).

---

## Licensing and attribution

The **code** in this repository is intended to be GPL-3.0 (compatible with
TrackerControl/NetGuard reuse). Generated data carries the licences of its sources:

| Source | Licence | Commercial use |
|---|---|---|
| DuckDuckGo App Tracker Blocklist | CC BY-NC-SA 4.0 | No (non-commercial) |
| Exodus Privacy ETIP | ODbL 1.0 | Yes, with attribution/share-alike |
| Disconnect.me | CC BY-NC-SA 4.0 | No |
| StevenBlack hosts | MIT | Yes |
| AdGuard / HaGeZi | GPL-3.0 | Yes, copyleft |

Do not ship the bundled blocklist in a paid or ad-supported product without
replacing the CC BY-NC-SA sources. See [`docs/RESEARCH.md`](docs/RESEARCH.md) §8.

This project is **not** affiliated with Google, Meta, DuckDuckGo, TrackerControl,
Exodus Privacy, or any tracker vendor. Company and product names are used
nominatively for identification only.

---

## Status

- [x] Research brief
- [x] Merged tracker catalog + blocklist pipeline
- [x] Buildable DNS-only VPN spike
- [x] Emulator smoke test (Android 36)
- [x] Physical-device smoke test (Samsung SM-A135F, Android 12) — DNS block confirmed; FCM over-block found+fixed; see `docs/SPIKE-FINDINGS.md`
- [ ] Physical-device QA (Pixel/Samsung/Xiaomi)
- [ ] Per-app attribution + Room event log
- [ ] Signed blocklist/allowlist updates
- [ ] Full-tunnel SNI/IP blocking
- [ ] F-Droid release

---

*Research is not legal advice. Tracker datasets and SDK behaviour change frequently;
regenerate the catalog before publishing.*
