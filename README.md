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
| [`docs/MANUAL-RULES.md`](docs/MANUAL-RULES.md) | How to add block/allow domains in the app or in the bundled lists |
| [`docs/YOUTUBE-ADS.md`](docs/YOUTUBE-ADS.md) | How YouTube delivers in-video and feed ads, and why a DNS filter cannot remove them |
| [`tools/build_tracker_catalog.py`](tools/build_tracker_catalog.py) | Merges DuckDuckGo + Exodus datasets into a normalized catalog |
| [`data/`](data/) | Generated catalog, 911-domain blocklist, SDK inventory, stats |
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
  Exodus); our merged catalog covers **987 tracker domains**, **911** of which are
  blockable (**68** ignored; major platform/service apexes such as `google.com`/
  `facebook.com` are never whole-domain blocked). Content hosts such as
  `www.facebook.com` and `www.instagram.com` are allowlisted, while tracker
  endpoints such as `connect.facebook.net` remain blocked.
- Android has no system-wide App Tracking Transparency. A local VPN is the only
  no-root way to see and block other apps' traffic.

Read the full story in [`docs/RESEARCH.md`](docs/RESEARCH.md).

---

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

> **Limitations:** DNS only. Apps using DNS-over-HTTPS, hardcoded IPs, QUIC, or a
> private DNS server can bypass it. It cannot remove YouTube in-stream/feed ads
> (see [`docs/YOUTUBE-ADS.md`](docs/YOUTUBE-ADS.md)) and cannot inspect HTTPS
> content. The production design is in [`docs/PLAN.md`](docs/PLAN.md).

Regenerate:

```bash
python3 tools/build_tracker_catalog.py
# offline:
python3 tools/build_tracker_catalog.py --offline
# list developer-curated custom blocks (CUSTOM_BLOCKLIST):
python3 tools/build_tracker_catalog.py --list-custom-blocks
```

Add custom default-blocked sites to `CUSTOM_BLOCKLIST` in
`tools/build_tracker_catalog.py` (see [`docs/MANUAL-RULES.md`](docs/MANUAL-RULES.md)).

Outputs:

- `data/tracker-catalog.json` — full catalog (domains + SDKs + provenance)
- `data/blocklist.txt` — newline-separated blockable domains for the app (specific tracker endpoints; major platform apexes are excluded)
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

## Licensing and attribution

The **code** in this repository is intended to be GPL-3.0 (compatible with
TrackerControl/NetGuard reuse). Generated data carries the licences of its sources:

### Blocklist safety rule

The DNS matcher blocks by suffix (`tracker.example` and its subdomains). To avoid
breaking core services, the catalog generator **never whole-domain blocks major
platform/service apexes** (e.g. `google.com`, `facebook.com`, `apple.com`,
`microsoft.com`, `amazon.com`/`amazonaws.com`, `hicloud.com`, major social/mail/CDN
platforms). Those apexes stay in `tracker-catalog.json` for transparency but are
emitted as ignored, while **specific tracker subdomains remain blocked**
(e.g. `ads.google.com`, `connect.facebook.net`, `doubleclick.net`). See
`NEVER_BLOCK_DOMAINS` in `tools/build_tracker_catalog.py`.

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
