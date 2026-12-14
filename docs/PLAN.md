# Protect — Product & Engineering Plan

**A local, open-source Android app that blocks third-party trackers in other apps.**

> Companion to [`RESEARCH.md`](RESEARCH.md). This document turns the research into a
> buildable product: scope, architecture, data model, milestones, risks, and the
> first two weeks of work.

---

## 1. Vision

**Make the invisible visible, then make it optional.**

Every day, apps on a user's phone send device identifiers, location, behaviour, and
sometimes contact data to companies the user never chose. `Protect` runs a local VPN
on the device, recognises requests to known tracker companies, blocks the unnecessary
ones, and shows the user exactly what happened — without sending a single byte to a
server.

### One-sentence pitch

> Protect blocks hidden third-party trackers inside your Android apps and shows you
> who was trying to profile you — entirely on your device.

### Principles

| Principle | What it means in practice |
|---|---|
| **Local-only** | No accounts, no telemetry, no remote VPN, no cloud sync. The app works offline after install. |
| **Transparent** | Every block has a domain, an owner, a category, and a reason. No vague "24,000 threats blocked" counters. |
| **Reversible** | Global pause, per-app allowlist, per-domain allowlist, "fix breakage" flow. |
| **Honest** | Document bypasses and false positives. Never claim 100% protection. |
| **Auditable** | GPL-3.0, small codebase, reproducible builds, signed blocklist updates. |
| **Consent-first** | Explain the VPN permission in plain language before the system dialog. |

### Non-goals (v1)

- Not a general-purpose VPN, firewall, or antivirus.
- Not a web browser ad blocker.
- Not a parental-control or enterprise MDM product.
- Not a cloud analytics service.
- Not an iOS app (research later; iOS cannot do system-wide local blocking).

---

## 2. Users and jobs to be done

| Persona | Job | What they need |
|---|---|---|
| **Privacy-conscious user** | "Stop apps profiling me without breaking them." | One-toggle protection, clear evidence, easy allowlists. |
| **Concerned parent** | "What are my kids' apps sending?" | Per-app report, simple language, no technical jargon. |
| **Researcher / journalist** | "Show me the tracker ecosystem on this device." | Exportable evidence, company attribution, raw domain list. |
| **Developer / auditor** | "Is this app trustworthy?" | Open source, reproducible build, no hidden network calls. |

Primary job: **enable protection in under 60 seconds and understand the first
blocked request without reading documentation.**

---

## 3. Product scope

### 3.1 MVP (v0.1) — "DNS-first, useful, shippable"

**Must have**

1. **Onboarding**
   - Plain-language explanation: local VPN, no remote server, what it can/can't block.
   - Prominent disclosure + affirmative consent before the system VPN dialog.
   - Optional: choose "Balanced" (recommended) vs "Aggressive" blocking.
2. **Local VPN DNS blocker**
   - DNS-only split tunnel (`/32` route) — no TCP stack, low battery.
   - Bundled blocklist from the merged catalog (~900 domains).
   - Block by domain suffix; NXDOMAIN or `0.0.0.0` response.
   - Forward allowed queries to a configurable DoH/DoT/UDP upstream.
   - Optional per-app bypass via `addDisallowedApplication`.
3. **Dashboard**
   - Protection on/off, today's blocked count, top companies, last event.
   - "Pause 5 min / 1 hour / until reboot".
4. **Apps**
   - Installed apps list with block counts, last seen, protection toggle.
   - Search and filter (system/user/all).
5. **Activity**
   - Recent blocked/allowed events: time, app, domain, company, category, action.
   - Tap for explanation: "This domain belongs to AppLovin, an ad network."
6. **Settings**
   - Blocklist version, last update, manual update.
   - Upstream resolver choice.
   - Allowlist management (domain / app).
   - Export/import settings and logs (local file).
   - Licences and privacy policy.
7. **Reliability**
   - Foreground service, boot receiver (optional), battery-optimisation guidance.
   - VPN conflict detection (another VPN active).
   - Graceful stop on `onRevoke`.

**Should have**

- Weekly summary notification (local only).
- "New tracker" notification for a newly observed company.
- Per-company breakdown.
- Dark theme, dynamic colour.

**Won't have in MVP**

- Full-tunnel SNI/IP blocking.
- Per-app firewall (block all traffic).
- WireGuard upstream.
- Play Store release.

### 3.2 v1.0 — "Catch the bypasses"

- Full-tunnel packet capture with userspace TCP/IP stack.
- TLS SNI + HTTP Host extraction; block hardcoded IPs from tracker ranges.
- QUIC handling (parse Initial or block UDP/443 for selected apps).
- Per-app firewall (allow/block Wi-Fi/mobile/background).
- CNAME cloaking detection.
- Connection timeline with allow/block reasons.
- Signed delta blocklist updates.
- F-Droid reproducible build + GitHub Releases.

### 3.3 v2.0 — "Ecosystem"

- Community blocklist submissions and false-positive voting.
- Optional WireGuard upstream (so users can run a real VPN + Protect together).
- Work-profile / multi-user support.
- Local-only "privacy report" export (PDF/JSON).
- Play Store release (if policy allows), with a "device security / firewall"
  declaration.
- Localisation (Crowdin), accessibility audit.

---

## 4. UX flows

### 4.1 First run

```
Welcome
  → "How Protect works" (3 cards: local VPN, sees domains not content, you're in control)
  → Prominent disclosure + checkbox "I understand"
  → System VPN permission dialog
  → "Choose protection level" (Balanced / Aggressive)
  → Dashboard (protection starting…)
  → First event appears: "com.example.news tried to contact applovin.com — blocked"
```

Copy rules:

- Never say "VPN" without "local, on your device".
- Never say "100% protection".
- Explain that HTTPS content is **not** decrypted; only destinations are seen.
- Explain that another VPN will conflict.

### 4.2 Fixing a broken app

```
App misbehaves
  → User opens Protect → Apps → finds app → "Something broken?"
  → Show recently blocked domains for that app
  → Suggest: allow this domain / allow all for this app / disable protection for 5 min
  → User chooses; event log records the override
```

### 4.3 Weekly report

```
"This week Protect blocked 1,284 requests from 23 apps.
Top companies: Google (612), AppLovin (301), Meta (188).
Most active app: com.example.game (402)."
[View details] [Manage apps]
```

All computed on-device; no upload.

---

## 5. Architecture

### 5.1 High-level

```
┌─────────────────────────────────────────────────────────────┐
│                        Compose UI                            │
│  Dashboard · Apps · Activity · Settings · Onboarding        │
└───────────────▲─────────────────────────────▲───────────────┘
                │ StateFlow                   │ intents
┌───────────────┴─────────────────────────────┴───────────────┐
│                     ViewModels / domain                      │
│  ProtectionController · AppInfoRepository · EventRepository  │
│  SettingsRepository · BlocklistRepository · TrackerMatcher    │
└───────────────▲─────────────────────────────▲───────────────┘
                │                             │
┌───────────────┴──────────┐   ┌──────────────┴───────────────┐
│  TrackerVpnService       │   │  Room database               │
│  (VpnService + DNS proxy)│   │  events, apps, rules, meta   │
│  UID resolver            │   │                              │
└───────────────▲──────────┘   └──────────────────────────────┘
                │
┌───────────────┴─────────────────────────────────────────────┐
│  Blocklist engine                                            │
│  bundled SQLite asset · signed JSON updates · suffix trie    │
└─────────────────────────────────────────────────────────────┘
```

### 5.2 Module layout (pragmatic, single-module MVP)

Start with one `:app` module and clean packages; split when it hurts.

```
app/src/main/java/app/protect/
├── ProtectApp.kt
├── MainActivity.kt
├── data/
│   ├── db/                  # Room entities, DAOs, database
│   ├── prefs/               # DataStore settings
│   ├── blocklist/           # asset loader, matcher, updater, signature
│   ├── apps/                # PackageManager, icons, UID map
│   └── events/              # event repository, retention
├── vpn/
│   ├── TrackerVpnService.kt # VpnService, lifecycle, notification
│   ├── DnsProxy.kt          # DNS packet read/parse/respond/forward
│   ├── DnsPacket.kt         # IPv4/UDP/DNS codec (or dnsjava wrapper)
│   ├── UidResolver.kt       # getConnectionOwnerUid + package mapping
│   └── VpnState.kt
├── domain/
│   ├── TrackerMatcher.kt
│   ├── ProtectionController.kt
│   └── model/
└── ui/
    ├── theme/
    ├── onboarding/
    ├── dashboard/
    ├── apps/
    ├── activity/
    └── settings/
```

Future split: `:core:model`, `:core:data`, `:core:vpn`, `:feature:*`.

### 5.3 Technology choices

| Area | Choice | Why |
|---|---|---|
| Language | Kotlin 2.x | Modern, concise, first-class Android |
| UI | Jetpack Compose + Material 3 | Fast iteration, dynamic colour, accessible components |
| Async | Coroutines + Flow | Structured concurrency; service + UI |
| Persistence | Room | Events/apps/rules; migrations; paging |
| Prefs | DataStore | Type-safe settings |
| DI | Hilt (or manual for MVP) | Testability; manual is fine for a small app |
| DNS parsing | `dnsjava` (BSD) or a ~300-line codec | Correct parsing; avoid bugs |
| Networking | OkHttp for DoH; `DatagramSocket` for UDP | Mature, small |
| Background | Foreground `VpnService`, `WorkManager` for updates | Required for reliability |
| Updates | GitHub Releases + Ed25519 signature | No server; auditable |
| Build | Gradle 8.x + AGP 8.x | Stable toolchain |
| Min SDK | 26 (Android 8) | FGS + notification channels; covers ~95% |
| Target SDK | 35/36 | Current Play requirements |
| Licence | GPL-3.0 | Compatible with TrackerControl/NetGuard reuse and GPL blocklists |

### 5.4 VPN service design (MVP, DNS-only)

**Establish**

```kotlin
val builder = Builder()
    .setSession("Protect")
    .addAddress("10.111.222.1", 24)
    .addDnsServer("10.111.222.2")
    .addRoute("10.111.222.2", 32)   // only DNS enters the tunnel
    .setMtu(1500)
    .setBlocking(true)

builder.addDisallowedApplication(packageName) // don't capture ourselves
// optional per-app bypass:
// excludedPackages.forEach { builder.addDisallowedApplication(it) }

val tun = builder.establish() ?: return
```

**Packet loop**

```
read IP packet from tun
  → IPv4? parse IHL, protocol
  → UDP? parse src/dst port
  → dst port 53? parse DNS question
      → matcher.shouldBlock(qname, uid)
          → blocked: write NXDOMAIN response
          → allowed: forward query upstream (protect()ed socket)
                     write response back
  → else: ignore (should not happen with /32 route)
```

**Response construction**

- Swap source/destination IPv4 and UDP ports.
- Recompute IPv4 header checksum; UDP checksum may be zero for IPv4.
- Copy DNS ID and question; set `QR=1`, `RA=1`, `RCODE=3` (NXDOMAIN) for blocks.
- For `0.0.0.0` style blocking, return an A record with `0.0.0.0` instead.

**UID attribution**

```kotlin
val uid = connectivityManager.getConnectionOwnerUid(
    IPPROTO_UDP,
    InetSocketAddress(srcIp, srcPort),
    InetSocketAddress(dstIp, dstPort),
)
val packages = packageManager.getPackagesForUid(uid)
```

Cache UID → package; handle `INVALID_UID`.

**Threading**

- One reader thread (or coroutine on `Dispatchers.IO`).
- Bounded executor for upstream queries (e.g. 8 threads) with timeouts.
- Backpressure: drop or SERVFAIL if the queue is full.
- Never block the service main thread.

### 5.5 Full tunnel (v1) design

Replace the /32 route with `0.0.0.0/0` + `::/0`. For each packet:

1. Parse IP + TCP/UDP.
2. Extract hostname: DNS, TLS SNI, HTTP Host, or IP.
3. Match; if blocked, drop (and optionally send TCP RST / ICMP unreachable).
4. If allowed, forward through a userspace stack:
   - **hev-socks5-tunnel** (MIT) + a local SOCKS5 proxy, or
   - **go-tun2socks** (MIT), or
   - **NetGuard native engine** (GPL-3.0) if forking TrackerControl.

Keep the DNS proxy from MVP for logging and fast blocking; use SNI/IP as a second
layer.

### 5.6 Blocklist engine

**Bundled format:** SQLite asset (fast startup, indexed) or a compact binary trie.
For <5k domains, an in-memory `HashSet<String>` is fine; use a trie for 100k+.

**Lookup**

```
fun match(host: String): Match? {
    var candidate = host.lowercase().trimEnd('.')
    while (true) {
        rules[candidate]?.let { return it }
        val dot = candidate.indexOf('.')
        if (dot < 0) return null
        candidate = candidate.substring(dot + 1)
    }
}
```

Then apply precedence:

1. User block (highest)
2. User allow
3. Per-app exception
4. First-party allow (app owner == tracker owner)
5. Blocklist `block`
6. Blocklist `ignore`
7. Default allow

**Update pipeline**

```
GitHub Actions (weekly)
  → fetch DDG + Exodus + optional lists
  → normalise/dedupe/validate
  → build blocklist.json + stats
  → sign with Ed25519 (offline key)
  → publish release asset + manifest
App:
  → WorkManager periodic check
  → download manifest + asset over HTTPS
  → verify signature with pinned public key
  → validate schema/version/size
  → atomic swap (write temp, fsync, rename)
  → keep previous version for rollback
```

**Data quality**

- PSL-aware domain normalisation.
- Drop IPs, wildcards, generic TLDs, and known breakage domains.
- Maintain `ignore` and per-app exceptions.
- False-positive reports → reviewed allowlist.
- Diff every release; alert on large deletions.

### 5.7 Data model

```kotlin
@Entity(tableName = "trackers")
data class TrackerEntity(
    @PrimaryKey val domain: String,
    val owner: String,
    val categories: String,      // CSV or JSON
    val action: String,          // block | ignore
    val sources: String,         // ddg,exodus
)

@Entity(tableName = "apps")
data class AppEntity(
    @PrimaryKey val packageName: String,
    val label: String,
    val uid: Int,
    val isSystem: Boolean,
    val protectionEnabled: Boolean,
    val blockedCount: Long,
    val lastSeenAt: Long?,
)

@Entity(tableName = "events", indices = [Index("timestamp"), Index("packageName")])
data class EventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val packageName: String,
    val domain: String,
    val owner: String?,
    val category: String?,
    val action: String,          // blocked | allowed | overridden
    val source: String,          // dns | sni | ip
)

@Entity(tableName = "rules")
data class RuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String?,    // null = all apps
    val domain: String?,         // null = all domains
    val action: String,          // allow | block
    val createdAt: Long,
    val note: String?,
)
```

Retention: keep 30 days of events by default; aggregate counts forever; user can
export/clear.

### 5.8 Key interfaces

```kotlin
interface TrackerMatcher {
    fun match(host: String, packageName: String?): Match?
}

data class Match(
    val domain: String,
    val owner: String,
    val categories: List<String>,
    val action: Action,
    val reason: Reason,
)

interface VpnController {
    val state: StateFlow<VpnState>
    suspend fun start(): Result<Unit>
    suspend fun stop()
    suspend fun pause(duration: Duration)
    suspend fun setAppEnabled(packageName: String, enabled: Boolean)
}

interface BlocklistRepository {
    suspend fun loadBundled()
    suspend fun checkForUpdates(): UpdateResult
    suspend fun applyUpdate(update: BlocklistUpdate): Result<Unit>
}
```

---

## 6. Blocklist strategy

### 6.1 Sources and licences

| Source | Use | Licence | Commercial |
|---|---|---|---:|
| DuckDuckGo app blocklist | Primary app-specific domains + owners + signals | CC BY-NC-SA 4.0 | No |
| Exodus ETIP | SDK inventory + network signatures | ODbL 1.0 | Yes, with attribution |
| Disconnect.me | Extra tracker domains | CC BY-NC-SA 4.0 | No |
| StevenBlack hosts | Fallback ads/malware domains | MIT | Yes |
| AdGuard DNS filter | Optional aggressive pack | GPL-3.0 | Yes, copyleft |
| HaGeZi | Optional telemetry/malware pack | GPL-3.0 | Yes, copyleft |
| Own crawl | Differentiator; app-specific evidence | Own | Yes |

**Licence decision:** ship the app under **GPL-3.0**, keep data packs separately
attributed, no ads/paid tier while using CC BY-NC-SA lists. If a commercial model is
required, build a permissive pack from Exodus (ODbL), StevenBlack (MIT), and own data.

### 6.2 Pack tiers

| Tier | Contents | Default |
|---|---|---|
| **Essential** | DDG app trackers + Exodus app SDK domains + breakage allowlist | On |
| **Ads** | Top ad networks/exchanges | On |
| **Analytics** | Analytics/attribution/crash SDKs (some users may want to keep crash reporting) | On, with per-category toggle |
| **Aggressive** | Hosts lists (StevenBlack/AdGuard), malware/telemetry | Off |
| **Custom** | User-added domains, imported hosts file | Off |

Per-category toggles matter: blocking crash reporting can hurt app quality; blocking
payments/login can break apps. Default to "block ads/tracking, keep crash reporting"
or let the user choose during onboarding.

### 6.3 Quality process

- Automated diff + smoke test against a corpus of top 500 apps.
- Per-release false-positive review.
- "Report a broken app" flow creates a local diagnostic bundle (package, blocked
  domains, timestamps) that the user can choose to share — never automatic.
- Maintain a public `allowlist.json` with reasons.
- **Never whole-domain block major platform/service apexes** (e.g. `google.com`,
  `facebook.com`, `apple.com`, `microsoft.com`, `amazon.com`/`amazonaws.com`,
  Huawei cloud domains, major social/mail/CDN platforms). The DNS matcher is
  suffix-based, so an apex block breaks all subdomains. Keep apexes in the
  catalog as ignored/transparent and block only specific tracker subdomains
  (e.g. `ads.google.com`, `connect.facebook.net`, `doubleclick.net`). The
  generator enforces this via `NEVER_BLOCK_DOMAINS` in
  `tools/build_tracker_catalog.py`.

---

## 7. Security and privacy

### 7.1 The app's own posture

- **No analytics, no crash reporting, no ads, no account, no cloud.**
- Network permission is used only for blocklist updates and DNS forwarding.
- `android:allowBackup="false"` or exclude the database; logs can contain app usage.
- All components `exported=false` except the launcher activity.
- No WebView, no dynamic code loading.
- Update signature pinned; HTTPS; reject downgrades/rollbacks.
- Minimal dependencies; pin versions; reproducible builds.

### 7.2 Threat model

| Threat | Impact | Mitigation |
|---|---|---|
| Malicious blocklist update | Blocks legitimate apps / disables protection | Ed25519 signature, schema validation, rollback, diff limits |
| Another app reads Protect's logs | Privacy leak | App-private storage; no exported providers; optional app lock |
| VPN service killed by OEM | Protection silently stops | Foreground service, persistent notification, watchdog, user guidance |
| DNS leak via Private DNS | Trackers bypass | Detect, warn, offer setup help; block DoT/DoH endpoints in full tunnel |
| User grants VPN to a malicious app | Traffic interception | Not in scope; educate about VPN trust |
| Blocklist false positive | App breakage | Allowlists, easy override, fast data updates |

### 7.3 Permissions

| Permission | Why |
|---|---|
| `BIND_VPN_SERVICE` (service-level) | Required for `VpnService` |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` | Keep protection alive |
| `POST_NOTIFICATIONS` (33+) | Status + weekly summary |
| `QUERY_ALL_PACKAGES` | Show installed apps and attribute traffic (Play policy: declare core use) |
| `ACCESS_NETWORK_STATE` | Detect connectivity/VPN conflicts |
| `RECEIVE_BOOT_COMPLETED` (optional) | Restart protection after reboot |
| `INTERNET` | DNS forwarding + blocklist updates |

Avoid: location, contacts, SMS, accessibility, device admin. A tracker blocker does
not need them, and requesting them destroys trust.

---

## 8. Testing and QA

### 8.1 Test pyramid

| Layer | What |
|---|---|
| **Unit** | Domain normalisation, suffix matching, PSL edge cases, first-party logic, rule precedence, DNS codec, checksums, update signature verification |
| **Integration** | Room migrations, blocklist load/swap, WorkManager update flow, UID mapping |
| **Instrumented** | VPN start/stop/revoke, DNS block/allow on a device, per-app bypass, notification |
| **End-to-end** | Install top 100 apps, exercise core flows, measure breakage |
| **Performance** | Cold start, memory, battery (24h idle, 1h screen-on), DNS latency |
| **Security** | Exported components, backup, logging, update tampering |

### 8.2 Device matrix

- Android 8, 10, 12, 13, 14, 15, 16.
- Pixel (stock), Samsung (One UI), Xiaomi (MIUI/HyperOS), OnePlus.
- IPv4-only, IPv6-only, dual-stack.
- Private DNS off / automatic / DoT hostname.
- Work profile, secondary user.
- Another VPN installed (conflict), Always-on VPN.

### 8.3 Acceptance criteria for MVP

- Protection starts in <2s and survives 24h idle on Pixel/Samsung.
- Blocked domain returns NXDOMAIN in <50ms p95 on-device.
- Per-app attribution correct for ≥95% of test events.
- No ANRs/crashes in 1h soak test.
- Battery impact <2%/24h idle.
- Blocklist update applies atomically; bad signature rejected.
- Global pause and per-app allowlist work without restarting the VPN.

---

## 9. Delivery roadmap

Assumes **1 Android engineer full-time**, part-time design/QA, and a data/DevOps
helper. Estimates are calendar weeks.

### Phase 0 — Spike (weeks 1–2)

- Build a throwaway `VpnService` that captures DNS via a `/32` route.
- Parse DNS with `dnsjava`, block one domain, forward the rest.
- Verify on a real device with Private DNS off/on.
- Measure battery and DNS latency.
- Finalise blocklist schema and merge script.
- **Exit:** a debug APK that blocks `doubleclick.net` system-wide.

### Phase 1 — MVP core (weeks 3–6)

- Production service lifecycle, foreground notification, boot/revoke handling.
- Bundled blocklist + matcher + first-party/exception logic.
- Room schema + event logging + retention.
- Dashboard, apps list, activity, settings.
- Onboarding + disclosure + VPN consent.
- Per-app toggles and global pause.
- **Exit:** internal alpha on F-Droid/GitHub; 20 testers.

### Phase 2 — MVP hardening (weeks 7–9)

- Blocklist update pipeline + signature verification.
- "Fix breakage" flow + allowlists + export.
- Battery/ANR/perf fixes; device matrix pass.
- Accessibility, dark theme, strings, licences screen.
- F-Droid metadata, reproducible build, CI release.
- **Exit:** public v0.1 on F-Droid + GitHub.

### Phase 3 — Full tunnel (weeks 10–15)

- Integrate `hev-socks5-tunnel` or `go-tun2socks`.
- Full-tunnel packet loop, TCP/UDP forwarding, IPv6.
- TLS SNI + HTTP Host extraction; IP blocklist for top trackers.
- QUIC strategy; DoH/DoT detection; CNAME cloaking.
- Per-app firewall (optional) and connection timeline.
- **Exit:** v0.5 catches hardcoded-IP and DoH trackers in test corpus.

### Phase 4 — Ecosystem (weeks 16–20)

- Community list contributions + false-positive voting.
- Weekly local report, new-tracker alerts.
- Translations, docs, website.
- Optional Play Store submission with legal review.
- **Exit:** v1.0, sustainable maintenance.

### First two weeks — concrete tasks

| Day | Task |
|---|---|
| 1 | Create Android project, minSdk 26, Compose, CI skeleton |
| 2 | Implement `TrackerVpnService` with `/32` DNS route + `ParcelFileDescriptor` loop |
| 3 | DNS codec: parse question, build NXDOMAIN, forward upstream via `protect()` |
| 4 | Load blocklist from assets; suffix matcher; block `doubleclick.net` |
| 5 | UID attribution via `getConnectionOwnerUid`; log events to Room |
| 6 | Minimal Compose dashboard: on/off, count, recent events |
| 7 | Test on Pixel + Samsung; fix Private DNS/VPN conflict |
| 8 | Onboarding + disclosure + consent; foreground notification |
| 9 | Apps list + per-app toggle; global pause |
| 10 | Battery/latency measurement; write spike findings; plan Phase 1 |

---

## 10. Risks and mitigations

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| **Google Play rejection** | High | High | F-Droid/GitHub first; position as privacy firewall; complete declaration; legal review; keep Play build feature-gated |
| **VPN slot conflict** | High | Medium | Detect, explain; optional WireGuard upstream later; document |
| **DoH/DoT/QUIC bypass** | High | Medium | Full tunnel + SNI/IP; detect Private DNS; be honest in UI |
| **False positives break apps** | High | High | Curated lists, first-party logic, per-app allowlists, fast updates, "fix breakage" |
| **Battery drain** | Medium | High | DNS-only MVP; efficient packet loop; benchmarks; batch writes |
| **Blocklist licensing** | Medium | High | Licence audit; separate data packs; GPL app; no ads/paid tier with NC data |
| **Tracker data staleness** | High | Medium | Weekly automated builds; signed updates; diff alerts |
| **OEM service killing** | Medium | High | Foreground service, watchdog, battery guidance, boot receiver |
| **Security vulnerability in VPN** | Low | Critical | Small surface, no TLS MITM, fuzzing, external audit, bug bounty |
| **Copycat / trademark** | Low | Medium | Distinct name/brand; no third-party logos; nominative use only |
| **Scope creep** | High | Medium | MVP non-goals; ship DNS-first; gate full tunnel behind v0.5 |

---

## 11. Metrics (privacy-preserving)

No telemetry by default. Measure with opt-in, local-only, aggregate counters the user
can export:

- **Activation:** % of installs that enable protection; time to enable.
- **Protection:** blocked requests/day; unique companies blocked; apps with ≥1 tracker.
- **Quality:** breakage reports per 1,000 users; allowlist rate; crash-free sessions.
- **Retention:** 7/30-day protection-enabled retention.
- **Performance:** p95 DNS latency; battery %/24h; APK size.

If you ever add remote analytics, make it **opt-in, aggregate, and documented** — or
don't. Trust is the product.

---

## 12. Open questions

1. **Licence/model:** GPL-3.0 + donations, or Apache-2.0 with permissive-only data?
2. **Default blocking tier:** block analytics/crash reporting by default, or only
   ads/tracking?
3. **Full tunnel engine:** `hev-socks5-tunnel` (MIT, small) vs NetGuard fork (GPL,
   proven) vs `go-tun2socks` (MIT, Go binary size)?
4. **Play Store:** attempt at v1.0, or stay F-Droid/GitHub only?
5. **WireGuard compatibility:** integrate upstream at v2, or recommend users choose?
6. **Community governance:** who reviews false-positive reports and list changes?
7. **Naming/brand:** "Protect" is generic; check trademark and domain availability.
8. **Minimum SDK:** 26 vs 29 (UID attribution cleanly available on 29+).

---

## 13. References

- Research brief: [`RESEARCH.md`](RESEARCH.md)
- DuckDuckGo blocklist format and algorithm:
  <https://github.com/duckduckgo/tracker-blocklists/tree/main/app>
- TrackerControl architecture:
  <https://github.com/TrackerControl/tracker-control-android/blob/master/agents/docs/codebase-map.md>
- Android `VpnService`: <https://developer.android.com/reference/android/net/VpnService>
- Google Play VpnService policy:
  <https://support.google.com/googleplay/android-developer/answer/12564964>
- Exodus ETIP API: <https://etip.exodus-privacy.eu.org>
- F-Droid inclusion policy: <https://f-droid.org/en/docs/Inclusion_Policy/>

---

*Plan version 0.1 — 7 December 2026. Update after the Phase 0 spike.*
