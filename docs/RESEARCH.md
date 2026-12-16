# The Android Tracker Landscape

**Research brief for `Protect` — a local, open-source Android tracker blocker**

> Scope: who collects data from Android apps, what they collect, how they collect it
> before consent, how existing blockers work, and what that means for a new app.
>
> Data snapshot: 7 December 2026. Counts come from the live DuckDuckGo and Exodus
> datasets fetched by `tools/build_tracker_catalog.py`; see `data/stats.json`.

---

## 1. Executive summary

- **Third-party tracking is the default, not the exception.** A study of 959,000
  Google Play apps found that **90.4% may share data with Google** and about **40%
  with Facebook** (Binns et al., 2018). A 1,201-app field study found **71.3% of
  apps contacted known tracker hosts within 15 seconds of first launch, but only
  9.9% asked for consent first** (Kollnig et al., 2021).
- **DuckDuckGo's own testing** found hidden third-party trackers in **96% of popular
  free Android apps**, with **87% sending data to Google** and **68% to Facebook**
  (DuckDuckGo, 2021).
- The tracker market is concentrated in a few families — **Google/Alphabet, Meta,
  ad networks/exchanges, attribution companies, analytics/engagement SDKs, and data
  brokers** — but long-tail SDKs are numerous: the Exodus ETIP export currently
  contains **715 tracker entries** (**432** flagged in Exodus), of which **308 publish
  network signatures** covering **745 domain patterns**.
- Most tracking is **not** a shadowy hack. It is ordinary SDK code shipped by the app
  developer, often initialized automatically at process start through
  `ContentProvider`/`Application.onCreate`, before any consent screen is shown.
- **Android has no system-wide equivalent of Apple's App Tracking Transparency.**
  The only no-root way for a third-party app to see and block other apps' traffic is
  `VpnService` — a local VPN that never sends traffic to a remote server.
- A tracker blocker is technically feasible as a small open-source app. The hard
  parts are **blocklist quality, per-app attribution, bypass resistance (DoH/DoT,
  QUIC, hardcoded IPs), Google Play policy, and not breaking apps**.
- **Recommended architecture:** start with a DNS-based split-tunnel blocker
  (`VpnService` + a /32 DNS route), then add full-tunnel packet inspection with a
  userspace TCP/IP stack for SNI/IP blocking. Ship on **F-Droid/GitHub first**;
  treat Google Play as a later, policy-sensitive channel.

---

## 2. What "tracking" actually means on Android

An Android app is a bundle of first-party code plus third-party SDKs. A tracker SDK
typically does four things:

1. **Collects signals** — advertising ID, device model, OS version, locale, IP,
   location, app events, sometimes email/phone if the app passes them in.
2. **Bundles them into events** — install, session start, screen view, purchase,
   ad impression, crash.
3. **Sends them to a collector endpoint** — usually HTTPS to a domain like
   `app.appsflyer.com`, `firebaselogging-pa.googleapis.com`, or
   `graph.facebook.com`.
4. **Joins them to an identity graph** — deterministic IDs (account, email hash) or
   probabilistic signals (IP + device fingerprint) so the same person can be
   recognised across apps and devices.

### First-party vs third-party

A request to the app developer's own domain is *first-party*. A request to a company
that is not the app developer is *third-party*. The distinction matters because:

- First-party analytics can still be invasive, but it is usually within the app's own
  privacy notice.
- Third-party SDKs create a profile that follows the user **across apps**.
- The same domain can be first-party for one app and third-party for another (e.g. a
  Google app talking to Google). A good blocker must compare the **requesting app's
  package owner** with the **tracker domain owner** (DuckDuckGo's blocklist does
  exactly this with its `packageNames` map).

### Why it happens before consent

- SDKs are initialized by manifest providers and `Application.onCreate`, not by the
  consent dialog. Firebase, for example, ships `FirebaseInitProvider`; many ad and
  attribution SDKs start queued event uploads on first launch.
- Consent management platforms (Google UMP, OneTrust, Usercentrics, IAB TCF) usually
  gate **ad personalization** and **sale/share**, not every analytics or crash event.
- SDK documentation often puts the consent obligation on the app developer, while
  providing no technical enforcement.
- Result: the first network burst often happens seconds after install, before the
  user has tapped anything.

This is the gap a blocker addresses: it does not need the app to cooperate.

---

## 3. Who the trackers are

### 3.1 The major families

| Family | Representative SDKs / services | Typical endpoints | What they usually receive |
|---|---|---|---|
| **Google / Alphabet** | Firebase Analytics, Crashlytics, AdMob, Google Analytics, Tag Manager, Play Services, Maps, ML Kit | `firebase.com`, `firebaselogging-pa.googleapis.com`, `crashlytics.com`, `google-analytics.com`, `googletagmanager.com`, `pagead2.googlesyndication.com`, `googleads.g.doubleclick.net`, `maps.googleapis.com` | Advertising ID (AAID), app events, device model/OS/locale, IP, coarse location, crash traces, installation IDs |
| **Meta / Facebook** | Facebook Login, Share, Analytics, Ads, Audience Network, AccountKit | `facebook.com`, `graph.facebook.com`, `connect.facebook.net` | FB app-scoped ID, AAID, install/attribution events, device data, hashed email/phone if supplied |
| **Ad networks / exchanges** | AppLovin (MAX), ironSource/LevelPlay, Unity Ads, Vungle/Liftoff, Mintegral, Pangle (ByteDance), InMobi, Chartboost, AdColony, Fyber, Amazon Ads, Taboola, Outbrain, Criteo, PubMatic, Magnite, Index Exchange, The Trade Desk, OpenX, Smaato, Start.io, Tapjoy, Moloco | `applovin.com`, `ironsrc.mobi`, `supersonicads.com`, `unityads.unity3d.com`, `vungle.com`, `mintegral.com`, `pangleglobal.com`, `inmobi.com`, `chartboost.com`, `adcolony.com`, `fyber.com`, `amazon-adsystem.com`, `taboola.com`, `criteo.com`, `pubmatic.com`, `casalemedia.com` | AAID, IP, device data, ad impressions/clicks, location, installs, in-app events, bidstream data |
| **Attribution / MMPs** | AppsFlyer, Adjust, Branch, Kochava, Singular, Tenjin, Airbridge | `appsflyer.com`, `adjust.com`, `adj.st`, `branch.io`, `kochava.com`, `singular.net` | Install attribution, deep-link data, AAID, IP, device fingerprint, campaign data, revenue events |
| **Analytics / engagement** | Mixpanel, Amplitude, Segment, Braze, OneSignal, Iterable, CleverTap, MoEngage, Leanplum, Airship, Salesforce Marketing Cloud/Krux, Adobe/Omniture, New Relic, Sentry, Datadog | `mixpanel.com`, `amplitude.com`, `segment.io`, `braze.com`, `onesignal.com`, `iterable.com`, `clevertap.com`, `moengage.com`, `leanplum.com`, `airship.com`, `krxd.net`, `omtrdc.net`, `newrelic.com`, `sentry.io` | Events, user IDs, device data, push tokens, session data, sometimes email/phone |
| **Data brokers / identity** | LiveRamp, Neustar, Oracle BlueKai/AddThis, Acxiom, Lotame, Eyeota, Zeotap, The Trade Desk, Criteo | `liveramp.com`, `agkn.com`, `bluekai.com`, `addthis.com`, `demdex.net`, `crwdcntrl.net`, `adsrvr.org` | Identity graphs, household/IP matching, behavioural segments, cross-device IDs |
| **Chinese / regional** | Umeng/Alibaba, Tencent/Bugly/GDT, Baidu, Huawei HMS, Xiaomi, Samsung, Yandex/AppMetrica, Kakao, Naver, LINE | `umeng.com`, `tencent.com`, `bugly.qq.com`, `baidu.com`, `huawei.com`, `yandex.ru`, `appmetrica.yandex.com`, `kakao.com`, `naver.com` | Similar device/event data, often with regional ad and analytics stacks |
| **Consent / CMP** | Google UMP, OneTrust, TrustArc, Usercentrics, Sourcepoint, IAB TCF | `fundingchoicesmessages.google.com`, `onetrust.com`, `trustarc.com`, `usercentrics.eu`, `sourcepoint.com` | Consent state, sometimes identifiers and page context |

### 3.2 Prevalence (grounded numbers)

**Exodus Privacy scan corpus** (top trackers by number of apps; percentage is of the
scanned sample on that page, not of all Play apps):

| # | Tracker | Apps | % |
|---|---|---:|---:|
| 1 | Google Firebase Analytics | 183,749 | 59% |
| 2 | Google AdMob | 135,022 | 43% |
| 3 | Google Crashlytics | 114,097 | 36% |
| 4 | Facebook Login | 60,177 | 19% |
| 5 | Facebook Share | 54,849 | 17% |
| 6 | Facebook Analytics | 51,049 | 16% |
| 7 | Facebook Ads | 50,722 | 16% |
| 8 | IAB Open Measurement | 42,651 | 13% |
| 9 | Unity Ads | 39,897 | 12% |
| 10 | AppLovin (MAX/SparkLabs) | 38,671 | 12% |
| 11 | Amazon Advertisement | 32,225 | 10% |
| 12 | Google Analytics | 31,747 | 10% |
| 13 | ironSource | 28,994 | 9% |
| 14 | Google Tag Manager | 26,420 | 8% |
| 15 | AppsFlyer | 25,340 | 8% |
| 16 | Mintegral | 24,304 | 7% |
| 17 | Pangle | 24,099 | 7% |
| 18 | InMobi | 23,893 | 7% |
| 19 | Fyber | 19,378 | 6% |
| 20 | Sentry | 17,334 | 5% |
| 21 | Huawei HMS Core | 16,810 | 5% |

**Our merged dataset** (DuckDuckGo app blocklist + Exodus ETIP, 7 Dec 2026):

- **987 unique tracker domains** after normalisation (911 marked block, 68 marked
  ignore for breakage).
- **715 tracker entries** (**432** flagged in Exodus), **308 with network
  signatures**, **745 signature patterns**.
- Categories across SDKs: **Analytics 293, Advertisement 219, Location 93,
  Profiling 86, Identification 43, Crash reporting 28**.
- Top parent companies by number of blocklisted domains (after mapping SDK/product
  names to their owner): **Google 55, Alibaba/Umeng 37, ironSource/Supersonic 26,
  Fyber 23, InMobi 21, Vungle/Liftoff 18, Microsoft 17, Mintegral 16, Adobe 14,
  Amazon 12, Unity 12, AppLovin 11**.
- DuckDuckGo's own entity view is narrower (it lists 128 companies): Google 35,
  ironSource 13, Microsoft 11, Taboola 9, PubMatic 9, AppLovin 8, Twitter 8,
  Amazon 7, Verizon Media 7, AppsFlyer 7.
- Domain coverage: **337 domains from DuckDuckGo**, **689 domains extracted from
  Exodus** (overlap is deduplicated).

> The long tail matters. A blocklist built only from the top 20 SDKs misses hundreds
> of smaller ad networks, regional analytics SDKs, and white-label trackers.

### 3.3 The merged dataset in this repo

Running `tools/build_tracker_catalog.py` merges the live DuckDuckGo and Exodus
exports into a normalised catalogue (see `data/stats.json`):

- **DuckDuckGo**: 337 tracker domains, 128 entities, 311 package-name mappings.
- **Exodus ETIP**: 715 tracker entries, 432 marked "in Exodus", 308 with network
  signatures.
- **Merged**: **987 unique domains** (**911** blockable, **68** ignored/default-allow,
  **29** platform allowlist exceptions, **54** never-block platform apexes),
  **715 SDK entries**.
- **By category** (Exodus): 293 Analytics, 219 Advertisement, 93 Location, 86
  Profiling, 43 Identification, 28 Crash reporting.

**Safety rule:** major platform/service apexes (e.g. `google.com`, `facebook.com`,
`apple.com`, `microsoft.com`, `amazon.com`/`amazonaws.com`, Huawei cloud domains)
are never emitted as whole-domain block entries because the app uses suffix
matching. Specific tracker subdomains remain blocked (e.g. `ads.google.com`,
`connect.facebook.net`, `doubleclick.net`). This follows DDG host-level behavior
and DNS-blocklist false-positive guidance (OISD/Hagezi/Dnsium/NextDNS ecosystem):
do not whole-block major platforms; block narrow tracker hostnames.

### 3.4 What data is collected

DuckDuckGo's app blocklist tags each tracker entity with the **signals** it has
observed. Across the 128 entities in the current list, the most common signals are:

| Signal | Entities | Why it matters |
|---|---:|---|
| `device_model` | 128 | Fingerprinting / targeting |
| `os_version` | 128 | Fingerprinting |
| `platform` | 128 | Fingerprinting |
| `os_build_version` | 127 | High-entropy fingerprint |
| `app_name` | 127 | Behavioural context |
| `device_make` | 124 | Fingerprinting |
| `device_language` | 121 | Targeting |
| `unique_identifier` | 118 | Cross-app linkage |
| `country` | 118 | Targeting |
| `app_version` | 111 | Fingerprinting |
| `cookies` | 93 | Web/app identity bridging |
| `AAID` | 76 | Android Advertising ID |
| `device_resolution` | 61 | Fingerprinting |
| `city` | 46 | Location targeting |
| `device_connectivity` | 42 | Context |
| `gps_coordinates` | 33 | Precise location |
| `timezone` | 30 | Location inference |
| `postal_code` | 26 | Location |
| `network_carrier` | 24 | Identity/geo |
| `email_address` | 12 | Deterministic identity |
| `phone_number` | 5 | Deterministic identity |
| `password` | 3 | Credential-adjacent data (should never be sent) |

The presence of `email_address`, `phone_number`, and `password` in a tracking
taxonomy is a useful reminder: SDKs sometimes receive far more than "device model"
because the host app passes it in. A blocker can only see the network destination,
not the payload — which is why **destination-level blocking** is the right privacy
boundary.

### 3.4 Identifiers cheat sheet

| Identifier | Scope | Notes |
|---|---|---|
| **AAID / GAID** | Device, resettable | Android Advertising ID; zeroed when user deletes it / opts out on modern Android |
| **Android ID (SSAID)** | App-signing-key + user | Not resettable; can survive reinstall for same signer |
| **Firebase Installation ID** | App install | Rotates on reinstall/clear data |
| **App Set ID** | App set / developer | Android 12+; for analytics across a developer's apps |
| **IMEI / MEID** | Device | Restricted to privileged/system apps since Android 10 |
| **MAC address** | Interface | Randomised per network since Android 6/10 |
| **Account / email / phone** | Person | Passed by app; often hashed but still linkable |
| **IP address** | Network | Coarse geolocation; household-level identity |
| **Advertising ID + fingerprint** | Device | Fingerprint can re-link after AAID reset |

---

## 4. Consent, law, and the "without consent" problem

### 4.1 What the research shows

- **Kollnig et al. (SOUPS 2021)** installed 1,201 Play apps on a Pixel 4, launched
  each for 15 seconds, and captured traffic. **71.3% contacted known tracker hosts;
  only 9.9% asked for consent before doing so.** Consent, when present, did not
  reliably reduce tracking.
- **Binns et al. (2018)** analysed 959,000 Play apps: **90.4% included Google
  trackers, ~40% Facebook**.
- **DuckDuckGo (2021)** tested popular free apps: **96% contained hidden trackers;
  87% sent data to Google; 68% to Facebook**.
- **AppCensus** and subsequent studies found similar patterns, including trackers
  active in children's apps and before any user interaction.

### 4.2 Legal frameworks

| Framework | Relevant rule | Practical effect |
|---|---|---|
| **GDPR** (EU/UK) | Consent must be freely given, specific, informed, unambiguous (Art. 4(11), 6, 7); ePrivacy Art. 5(3) covers device storage/access | Tracking before consent is a likely violation; "legitimate interest" is contested for advertising |
| **UK GDPR / PECR** | Same model post-Brexit | UK ICO has taken action on adtech |
| **CCPA/CPRA** (California) | Right to opt out of "sale/share"; Global Privacy Control | App must honour opt-out signals; SDK sharing counts |
| **COPPA** (US) | Parental consent for under-13 data | Kids' apps with ad SDKs are a recurring enforcement target |
| **Google Play User Data policy** | Prominent disclosure, consent, Data safety form, Families policy | Store-level enforcement; SDK behaviour is the developer's responsibility |
| **Apple ATT** (contrast) | Per-app opt-in to cross-app tracking | Android has no equivalent system feature |

### 4.3 Why consent dialogs are not enough

- **Initialization order:** SDKs start before the dialog.
- **Consent scope:** "Personalized ads" toggles often leave analytics and attribution
  running.
- **Dark patterns:** pre-ticked boxes, "accept all" prominence, cookie walls.
- **SDK defaults:** many SDKs upload queued events on next launch even if consent is
  later revoked.
- **Enforcement gap:** regulators cannot audit millions of apps; research shows
  widespread non-compliance.

A blocker is a **user-side enforcement mechanism** that does not depend on the app
developer or the regulator.

---

## 5. How existing blockers work

### 5.1 Comparison

| App | Licence | Mechanism | Blocklist | Per-app control | Distribution | Notes |
|---|---|---|---|---|---|---|
| **DuckDuckGo App Tracking Protection** | Apache-2.0 app; blocklist CC BY-NC-SA 4.0 | Local VPN, native packet stack (NetGuard-derived) | 337 domains, 128 entities, 407 package names | Yes, per-app disable + exceptions | Play Store (inside browser) | Best-known mainstream implementation; ATP is a feature of a browser, not a standalone blocker |
| **TrackerControl** | GPL-3.0 | Local VPN, NetGuard fork, DNS + metadata | Disconnect + DuckDuckGo Tracker Radar + X-Ray (from ~2M apps) + hosts | Yes, granular per tracker/company | F-Droid, GitHub | No TLS interception; shows companies/countries/purposes; strong research lineage |
| **RethinkDNS + Firewall** | Apache-2.0 app, MPL-2.0 firestack | Local VPN, Go userspace stack, DNS proxy, WireGuard | User-selected denylists | Yes, firewall rules | Play Store + F-Droid | DNS/DoH/DoT/DNSCrypt, firewall, WireGuard; most feature-complete |
| **AdAway** | GPL-3.0 | Hosts file (root) or local VPN (non-root) | Hosts lists | Limited | F-Droid, GitHub | Simple, mature; not app-aware |
| **Blokada** | MPL-2.0 | Local VPN / DNS | Multiple lists | Some | F-Droid, GitHub, Play (history) | DNS-focused |
| **NetGuard** | GPL-3.0 | Local VPN, native packet engine | None (firewall) | Yes, per-app | F-Droid, GitHub | Foundation for TrackerControl; no tracker intelligence |
| **AdGuard for Android** | Proprietary | Local VPN, filters | Commercial filters | Yes | Play, own site | Polished, paid; closed source |
| **Exodus Privacy** | AGPL-3.0 | Static analysis of installed apps | ETIP database | No blocking | F-Droid | Detection/education, not blocking |
| **personalDNSfilter** | GPL-3.0 | Local DNS proxy/VPN | Hosts/domain lists | Limited | F-Droid | Lightweight DNS filtering |

### 5.2 What DuckDuckGo does (the reference design)

DuckDuckGo's App Tracking Protection:

1. Establishes a **local VPN** — the device sees it as a VPN, but no traffic leaves
   for a DuckDuckGo server.
2. Intercepts requests from other apps.
3. Extracts the **hostname** from DNS, HTTP `Host`, or **TLS SNI**.
4. Walks subdomains until it finds a match in `android-tds.json`.
5. Checks whether the requesting package's owner matches the tracker owner
   (first-party check).
6. Applies per-app/per-tracker exceptions, then blocks or allows.

The blocklist has **337 tracker domains**, **128 entities**, **407 package names**,
and **272 block / 65 ignore** defaults. The `ignore` entries are trackers that cause
breakage (login, payments, CDNs). A separate privacy-config file lists unprotected
apps and app/tracker allowlists.

This is a good blueprint, but its blocklist is **CC BY-NC-SA 4.0** — usable in a free,
non-commercial, share-alike project, not in a paid or ad-supported product.

### 5.3 What TrackerControl adds

- **NetGuard's native packet engine** for full-tunnel capture and forwarding.
- **DNS cloaking protection** (detects trackers hiding behind CNAMEs).
- **Company/country/purpose** attribution from X-Ray + Disconnect.
- **Per-app, per-tracker** blocking and a timeline.
- **No TLS interception** — only metadata, which keeps it usable on unrooted devices
  and avoids certificate-install risk.
- **~2M app analysis** behind the X-Ray database.

This is the closest open-source ancestor for a new app, but it is GPL-3.0 and its
codebase is large. Forking it is the fastest route to a full-featured blocker;
building a smaller DNS-first app is the fastest route to a clean, auditable MVP.

---

## 6. Technical deep dive: how to block on Android

### 6.1 The only no-root interception point: `VpnService`

Android gives a normal app exactly one way to see other apps' traffic: implement
`VpnService`, call `Builder.establish()`, and read IP packets from the returned TUN
file descriptor. The system routes traffic into the TUN interface; the app decides
what to do with each packet.

Key `VpnService.Builder` knobs:

| Method | Effect |
|---|---|
| `addAddress()` | Assign an address to the TUN interface (e.g. `10.111.222.1/24`) |
| `addDnsServer()` | Tell apps to use this DNS server (e.g. `10.111.222.2`) |
| `addRoute()` | Route a prefix into the tunnel (e.g. `10.111.222.2/32` or `0.0.0.0/0`) |
| `addAllowedApplication()` / `addDisallowedApplication()` | Per-app split tunnelling |
| `setBlocking(true)` | Make reads block instead of returning `EAGAIN` |
| `setMtu()` | Tune packet size |
| `setSession()` | Human-readable session name |
| `excludeRoute()` (API 33+) | Exclude prefixes from a full tunnel |

Two viable designs:

### A. DNS-only split tunnel (recommended MVP)

```
Apps ──DNS query──▶ TUN (10.111.222.2/32) ──▶ Protect service
                                                   │
                          blocked? ──yes──▶ synthesise NXDOMAIN
                                   └─no───▶ forward to upstream DNS
                                                   │
                          write DNS response back into TUN
```

- Add **only** a `/32` route for the VPN's DNS address, and set that address as the
  DNS server. Non-DNS traffic never enters the tunnel, so there is **no TCP/IP stack
  to implement** and no throughput cost.
- Read UDP/53 packets, parse the DNS question, look up the domain, and either:
  - return `NXDOMAIN` / `0.0.0.0` for blocked domains, or
  - forward the query to an upstream resolver using a `protect()`-ed socket and write
    the response back.
- Attribute queries to apps with `ConnectivityManager.getConnectionOwnerUid()` (API
  29+) using the UDP 5-tuple; the VPN app is allowed to observe its own tunnel.
- **Pros:** simple, low battery, works on Android 5+, no native code, easy to audit.
- **Cons:** bypassed by DoH/DoT/Private DNS, hardcoded IPs, and some QUIC flows; no
  SNI/IP blocking; less granular logging.

### B. Full tunnel + packet inspection (v1/v2)

```
Apps ──all IP traffic──▶ TUN (0.0.0.0/0, ::/0) ──▶ packet parser
                                                      │
                         DNS / TLS SNI / HTTP Host ◀──┤
                                                      │
                         blocked? ──yes──▶ drop
                                  └─no───▶ userspace TCP/IP stack ──▶ protect() socket ──▶ internet
```

- Route all traffic into the TUN, parse IPv4/IPv6 + TCP/UDP, extract hostnames from
  DNS, TLS ClientHello SNI, HTTP `Host`, and possibly QUIC.
- Drop blocked flows; forward allowed flows through a userspace stack.
- **Pros:** catches hardcoded IPs, DoH endpoints (by SNI/IP), IP-based trackers,
  per-app firewall; connection-level evidence.
- **Cons:** significant engineering, battery/CPU cost, VPN conflicts, QUIC/ECH
  complexity, potential breakage.

### Forwarding options

| Option | Licence | Notes |
|---|---|---|
| **NetGuard native C engine** | GPL-3.0 | Battle-tested; used by TrackerControl; large JNI surface |
| **hev-socks5-tunnel** | MIT | Lightweight tun2socks; needs a local SOCKS5 proxy |
| **go-tun2socks** | MIT | Go userspace stack; larger binary |
| **gVisor netstack (Tailscale)** | BSD-3-Clause | Robust but heavy; Go |
| **WireGuard-go** | MIT | Only if you want a WireGuard upstream |
| **Custom minimal TCP stack** | — | Do not; use a proven library |

### 6.2 Hostname extraction techniques

| Source | What you get | Limits |
|---|---|---|
| **DNS query** | Full QNAME | DoH/DoT/Private DNS bypass; CNAME cloaking |
| **TLS ClientHello SNI** | Hostname for most HTTPS | ECH hides it; TLS 1.3 still sends SNI unless ECH; QUIC needs parsing |
| **HTTP `Host`** | Hostname for plaintext HTTP | Rare in modern apps |
| **IP header** | Destination IP | CDNs share IPs; brittle; false positives |
| **Reverse DNS** | PTR name | Often missing or generic |
| **QUIC Initial** | SNI inside CRYPTO frame | Requires QUIC parsing; increasingly common |

### 6.3 Per-app attribution

- `ConnectivityManager.getConnectionOwnerUid(protocol, local, remote)` returns the
  UID for a connection belonging to the VPN's tunnel (API 29+).
- Map UID → package(s) with `PackageManager.getPackagesForUid()`.
- For DNS-only mode, the 5-tuple is the UDP query; for full tunnel, use the TCP/UDP
  5-tuple.
- Work profiles / secondary users: UIDs can collide across users; check `UserHandle`
  where possible.
- Some system traffic has no app UID; label it "System".

### 6.4 Blocklist matching algorithm

1. Normalise the hostname (lowercase, strip trailing dot).
2. Walk labels from the full host down to the registrable domain:
   `ads.example.tracker.com` → `example.tracker.com` → `tracker.com`.
3. Look up each suffix in the blocklist (a hash set or trie).
4. If found, check:
   - the tracker's `default` action (`block` / `ignore`);
   - whether the requesting app is the tracker owner (first-party allow);
   - per-app/per-domain exceptions;
   - user overrides (allow/block).
5. Return allow/block + reason + owner/category for the UI.

Use the **Public Suffix List** so `co.uk`, `github.io`, etc. are handled correctly.

### 6.5 Bypasses and limitations

| Bypass | Why it works | Mitigation |
|---|---|---|
| **DoH / DoT / Private DNS** | Encrypted DNS hides the QNAME from the local resolver | Block known DoH/DoT endpoints by IP/SNI; detect and warn; offer to disable Private DNS |
| **Hardcoded IPs** | No DNS lookup to observe | Full-tunnel IP blocklist + SNI; maintain tracker IP ranges |
| **QUIC / HTTP/3** | UDP 443; SNI inside encrypted QUIC | Parse QUIC Initial, or block QUIC for selected apps |
| **ECH (Encrypted Client Hello)** | Hides SNI | IP-based blocking; increasingly hard |
| **CDN sharing** | Tracker and legitimate content share IPs/domains | Domain-level blocking + allowlists; avoid broad IP blocks |
| **CNAME cloaking** | First-party subdomain CNAMEs to tracker | Resolve CNAME chain and match final target |
| **VPN detection** | Apps can detect `TRANSPORT_VPN` | Not much; some apps disable features |
| **Split tunnelling** | Apps excluded from VPN | User choice; document it |
| **Second VPN / Always-on** | Android allows one VPN | Detect and explain; consider WireGuard upstream integration |
| **OEM battery killers** | Service killed | Foreground service, battery optimisation guidance |
| **Tethering / other users** | Traffic may bypass | Document scope |

### 6.6 What not to do

- **Do not MITM TLS.** Installing a user CA and decrypting traffic is a security
  risk, breaks certificate pinning, and is not needed for destination blocking.
- **Do not upload traffic or metadata.** A privacy app that phones home defeats the
  purpose; keep everything on-device.
- **Do not block entire CDNs or cloud providers.** False positives break apps and
  legitimate services.
- **Do not claim 100% blocking.** Trackers evolve; be honest about limits.

---

## 7. Google Play policy and distribution reality

Google Play's **VpnService policy** allows `VpnService` only for apps whose core
function is a VPN, or for permitted exceptions:

- parental control / enterprise management
- app usage tracking
- **device security (anti-virus, MDM, firewall)**
- network-related tools (remote access)
- web browsing
- carrier apps

Apps must:

- submit the **VPN service declaration** in Play Console;
- document VPN use in the store listing;
- show a **prominent in-app disclosure** and obtain affirmative consent;
- encrypt data from the device to the tunnel endpoint;
- not collect personal/sensitive data without disclosure;
- not redirect or manipulate other apps' traffic for monetization or ad fraud.

A local-only tracker blocker can plausibly qualify as a **device security/firewall**
app, but enforcement is inconsistent. Google's **Device and Network Abuse** policy
also prohibits interfering with ads shown by other apps, and the 2022 VPN policy
change explicitly targeted ad-blocking VPNs. There are recent reports of indie
developers being rejected even with a firewall declaration.

**Practical distribution strategy:**

1. **F-Droid + GitHub Releases** — primary; aligned with the open-source/privacy
   audience; no policy gatekeeper.
2. **Play Store later** — only with careful positioning ("privacy firewall / device
   security"), a complete declaration, a privacy policy, and legal review. Do not
   describe it as an "ad blocker" in the listing.
3. **No ads, no paid tier** if using CC BY-NC-SA blocklists. If a commercial model is
   required, replace NC data with permissive sources (StevenBlack MIT, Exodus ODbL
   with attribution, own crawl data) and review every list licence.

---

## 8. Blocklist ecosystem and licensing

| Source | Size / scope | Licence | Commercial use | Notes |
|---|---|---|---:|---|
| **DuckDuckGo app blocklist** | 337 domains, 128 entities, 407 packages | CC BY-NC-SA 4.0 | No (NC) | Best app-specific list; per-app exceptions; signals taxonomy |
| **Exodus ETIP** | 715 SDKs, 308 network signatures, 745 patterns | ODbL 1.0 (DB) | Yes, with attribution/share-alike | SDK/code signatures; excellent for static analysis |
| **Disconnect.me** | Large tracker list used by Firefox | CC BY-NC-SA 4.0 | No (NC) | Used by TrackerControl |
| **DuckDuckGo Tracker Radar** | Web tracker dataset | CC BY-NC-SA 4.0 | No (NC) | Rich metadata; web-focused |
| **StevenBlack hosts** | ~80k domains (ads/malware) | MIT | Yes | Broad, noisy; good fallback |
| **AdGuard DNS filter** | Large | GPL-3.0 | Yes, copyleft | High quality; GPL obligations |
| **EasyList / EasyPrivacy** | Large | GPL-3.0 + CC BY-SA | Yes, copyleft | Web-focused; needs conversion |
| **HaGeZi DNS blocklists** | Large, tiered | GPL-3.0 | Yes, copyleft | Good malware/telemetry coverage |
| **1Hosts** | Large | CC BY-SA 4.0 | Yes, share-alike | Community lists |
| **Peter Lowe's list** | ~3k | Free / public domain-ish | Check | Lightweight ads/trackers |
| **X-Ray (academic)** | ~2M app analysis | Research licence | Check | Used by TrackerControl; ask authors |

**Recommendation:** keep the app code **GPL-3.0** (compatible with GPL lists and
TrackerControl/NetGuard reuse), publish data packs separately with their own
attribution, and avoid ads/paid tiers while using CC BY-NC-SA sources. If you want a
permissive app licence, use only MIT/ODbL/own data and accept a smaller blocklist.

---

## 9. What this means for `Protect`

### 9.1 Product opportunity

- Mainstream users know "VPN" but not "local tracker blocker". DuckDuckGo normalised
  the concept; there is room for a **standalone, transparent, app-aware** tool.
- Existing open-source options are either **full firewalls** (RethinkDNS, NetGuard,
  TrackerControl) or **browser features** (DuckDuckGo). A focused app with a clear
  onboarding, per-app evidence, and a curated app-specific blocklist can differentiate.
- Trust is the product: open source, reproducible builds, no telemetry, no account,
  no remote server, plain-language explanations.

### 9.2 Non-negotiable design principles

1. **Local-only.** No traffic, domains, or app lists leave the device.
2. **Transparent.** Show exactly what was blocked, for which app, and why.
3. **Reversible.** One tap to pause; per-app allowlists; "fix breakage" flow.
4. **Honest.** State limitations (DoH, QUIC, hardcoded IPs, VPN conflicts).
5. **Auditable.** Small codebase, reproducible builds, signed blocklist updates.
6. **Consent-first.** Explain the VPN permission before requesting it; no dark patterns.

### 9.3 Recommended build path

| Phase | Scope | Why |
|---|---|---|
| **0. Spike** | DNS-only `VpnService`, parse/block/forward DNS, per-app UID, simple list | Prove the core on a real device with minimal code |
| **1. MVP** | Onboarding, dashboard, per-app toggles, bundled list, update mechanism, F-Droid | Useful, shippable, low risk |
| **2. Full tunnel** | SNI/IP blocking, userspace stack, per-app firewall, connection log | Match DuckDuckGo/TrackerControl fidelity |
| **3. Community** | List governance, false-positive reporting, translations, reproducible builds | Scale quality and trust |
| **4. Optional** | WireGuard upstream compatibility, Play Store release, iOS research | Reach and convenience |

The detailed product/architecture plan is in [`PLAN.md`](PLAN.md).

---

## 10. How to investigate an app yourself

A practical workflow for validating the claims above on a specific APK. Do this on a
test device you own; do not intercept other people's traffic.

### Static analysis (no execution)

```bash
# Manifest, permissions, providers, services
apkanalyzer manifest print app.apk
apkanalyzer manifest debuggable app.apk

# Look for known SDK packages/signatures
jadx -d out app.apk
grep -R "com.google.firebase\|com.facebook\|com.appsflyer\|com.adjust" out/sources | head

# Exodus report (web UI)
# https://reports.exodus-privacy.eu.org/en/analysis/upload/
```

Check the merged manifest for **auto-initializing providers** — these run before the
first activity and before any consent screen:

- `com.google.firebase.FirebaseInitProvider`
- `com.google.android.gms.measurement.AppMeasurementInstallReferrerReceiver`
- `com.facebook.*` providers/receivers
- attribution SDK install referrers
- crash/analytics initializers

### Dynamic analysis (on-device, no root)

- **PCAPdroid** (local VPN) or **TrackerControl** to capture DNS/SNI and per-app flows.
- Launch the app fresh (clear data), capture for 15–30 seconds, then interact with the
  consent UI and capture again. Compare the first burst with the post-consent burst.
- Export the PCAP and map destination domains to owners with
  `data/tracker-catalog.json`.

### TLS interception (research only)

`mitmproxy` can show payloads, but it requires installing a user CA, breaks
certificate pinning, and is inappropriate for a production blocker. Use it only on a
test device to understand an SDK — not in the app you ship.

### Checklist

| Question | How to answer |
|---|---|
| Does it contact trackers before consent? | Clear data, launch, capture 30s without tapping |
| Which companies receive data? | Map DNS/SNI to catalog owners |
| Is it first-party or third-party? | Compare app developer to domain owner |
| Does consent change behaviour? | Capture before/after the consent action |
| Are identifiers sent? | Look for `AAID`, `android_id`, `firebase_installation_id` in SDK docs/logs |
| Does it use DoH/hardcoded IPs? | Check for `dns.google`, `cloudflare-dns.com`, IP literals in traffic |
| Is the privacy policy accurate? | Compare disclosed categories with observed flows |

---

## 11. Sources

### Datasets (fetched 7 Dec 2026)

- DuckDuckGo App Tracker Blocklist: <https://github.com/duckduckgo/tracker-blocklists>
  (`app/android-tds.json`, CC BY-NC-SA 4.0)
- Exodus Privacy ETIP export: <https://etip.exodus-privacy.eu.org/trackers/export>
  (ODbL 1.0)
- Exodus tracker statistics: <https://reports.exodus-privacy.eu.org/en/trackers/stats/>
- Disconnect tracking protection: <https://github.com/disconnectme/disconnect-tracking-protection>
- StevenBlack hosts: <https://github.com/StevenBlack/hosts>
- HaGeZi DNS blocklists: <https://github.com/hagezi/dns-blocklists>

### Research

- K. Kollnig, R. Binns, P. Dewitte, M. Van Kleek, G. Wang, D. Omeiza, H. Webb,
  N. Shadbolt, "A Fait Accompli? An Empirical Study into the Absence of Consent to
  Third-Party Tracking in Android Apps", SOUPS 2021.
  <https://www.usenix.org/system/files/soups2021-kollnig.pdf>
- R. Binns, U. Lyngs, M. Van Kleek, J. Zhao, T. Libert, N. Shadbolt, "Third Party
  Tracking in the Mobile Ecosystem", 2018. <https://arxiv.org/abs/1804.03603>
- DuckDuckGo, "Introducing App Tracking Protection for Android", 2021.
  <https://spreadprivacy.com/introducing-app-tracking-protection/>
- DuckDuckGo help, "How does App Tracking Protection work?"
  <https://duckduckgo.com/duckduckgo-help-pages/p-app-tracking-protection/how-does-app-tracking-protection-work>
- TrackerControl: <https://github.com/TrackerControl/tracker-control-android>
  and <https://trackercontrol.org>
- RethinkDNS: <https://github.com/celzero/rethink-app> and <https://rethinkdns.com>
- NetGuard: <https://github.com/M66B/NetGuard>
- AdAway: <https://github.com/AdAway/AdAway>
- Blokada: <https://github.com/blokadaorg/blokada>
- Exodus Privacy: <https://exodus-privacy.eu.org>

### Android / policy

- `VpnService` reference: <https://developer.android.com/reference/android/net/VpnService>
- `VpnService.Builder`: <https://developer.android.com/reference/android/net/VpnService.Builder>
- `ConnectivityManager.getConnectionOwnerUid`:
  <https://developer.android.com/reference/android/net/ConnectivityManager#getConnectionOwnerUid(int,%20java.net.InetSocketAddress,%20java.net.InetSocketAddress)>
- Google Play VpnService policy:
  <https://support.google.com/googleplay/android-developer/answer/12564964>
- Google Play User Data policy:
  <https://support.google.com/googleplay/android-developer/answer/10144311>
- Android privacy changes: <https://developer.android.com/about/versions>

---

*This document is research, not legal advice. Blocklist counts and SDK behaviour
change frequently; regenerate the catalog before publishing.*
