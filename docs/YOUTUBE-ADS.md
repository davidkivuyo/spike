# Can Protect block YouTube ads? Research notes

**Short answer: no — not the in-video ads or the feed ads, with a DNS-only
filter.** YouTube deliberately serves ads and organic content from the same
hosts and, increasingly, the same media stream. DNS sees only a hostname, so it
cannot separate an ad request from a video request. Blocking the shared host
breaks YouTube rather than removing the ad.

This document records how the YouTube Android app delivers ads and what Protect
can and cannot do about it.

## What the app actually requests

The official Android app is a closed client. It talks to YouTube over HTTPS
(and QUIC/HTTP3 in some paths), so Protect sees only DNS names, not URLs or
response bodies.

| Host | Role |
|---|---|
| `www.youtube.com`, `m.youtube.com` | Web/app frontend and player page. |
| `youtubei.googleapis.com` | Internal `youtubei/v1/*` API: player, browse/feed, search, next, ad metadata. This is the same host for organic and promoted items. |
| `googlevideo.com` (`*.googlevideo.com`) | Media CDN for video and audio bytes. Also serves ad media. |
| `ytimg.com`, `ggpht.com` | Thumbnails, channel art, static media. |
| `doubleclick.net`, `googleads.g.doubleclick.net`, `pagead2.googlesyndication.com`, `googlesyndication.com`, `googleadservices.com`, `2mdn.net` | Ad decisioning/measurement and third-party ad serving around the player. |

### In-video ads (pre-roll, mid-roll, post-roll)

There are two delivery models, and both defeat DNS filtering:

1. **Client-side ad insertion (CSAI).** The player response includes ad
   placements (`adPlacements`, `playerAds`, `adSlots`,
   `adBreakHeartbeatParams`). The player pauses the content, requests the ad
   media, plays it, then resumes. The ad media is still fetched from the same
   `*.googlevideo.com` CDN as the content, so there is no ad-only hostname to
   block.
2. **Server-side ad insertion (SSAI).** YouTube stitches ad segments into the
   same DASH/HLS manifest and stream on its servers. The phone receives one
   continuous media stream with ad segments and content segments from the same
   CDN. There is no separate request to block at all.

### Feed ads (Home, Search, Related, Shorts)

Feed ads are not separate network requests to an ad domain. The app calls
`youtubei.googleapis.com` (browse/search/next/reel endpoints) and receives a
response containing both organic items and promoted items. The promoted item
is rendered by the same app UI; its thumbnail comes from `ytimg.com`/`ggpht.com`
and its video from `googlevideo.com`. Blocking the API host removes the whole
feed, not just the ad. Blocking the CDN removes all playback.

## What Protect can block safely

The bundled blocklist already includes the separate ad/measurement hosts:

- `doubleclick.net`, `googleads.g.doubleclick.net`
- `pagead2.googlesyndication.com`, `googlesyndication.com`
- `googleadservices.com`, `2mdn.net`

This reduces ad **tracking/attribution** around YouTube and blocks third-party
ads elsewhere. It does **not** stop the ad that plays inside the YouTube player,
because that ad is delivered by YouTube itself.

Protect explicitly allowlists YouTube content hosts (`www.youtube.com`,
`m.youtube.com`, `youtubei.googleapis.com`, `googlevideo.com`, `ytimg.com`) so a
downloaded blocklist cannot accidentally break playback. The same rule applies
to Meta content hosts (`www.facebook.com`, `www.instagram.com`, etc.) while
`connect.facebook.net` remains blocked.

## Why the obvious “fixes” do not work in a DNS-only app

| Idea | Result |
|---|---|
| Block `googlevideo.com` | All YouTube video/audio stops. Ads are not selectively removed. |
| Block `youtubei.googleapis.com` | Player/feed cannot load; the app breaks. |
| Block `youtube.com` | The app/site does not load. |
| Block only `doubleclick.net` etc. | Tracking is reduced; in-player ads still play. |
| Time-based / “second lookup” rules | DNS caches, connection reuse, QUIC, and SSAI make this unreliable; it also breaks legitimate playback. |
| TLS interception / local MITM | Would require installing a CA, break certificate pinning/trust, and is not transparent or safe for a local-only blocker. |
| Accessibility-based “skip ad” automation | Not traffic filtering; fragile, invasive, and out of scope. |

## What actually removes YouTube ads

- **YouTube Premium** — the supported, reliable option.
- **A different client that never requests ads** (for example alternative
  frontends). These are separate apps with their own legal/ToS and maintenance
  considerations; they are not a feature Protect can add to the official app.
- **Browser-based blockers** (uBlock Origin etc.) on the web, because the
  browser controls the page and can strip ad fields or block separate requests.
  That capability does not transfer to the installed Android app.

## Recommendation for Protect

Do not claim YouTube ad blocking. Keep the honest scope:

- block separate ad/tracking domains;
- keep YouTube content/API/CDN hosts allowlisted so playback and feeds work;
- document that in-stream and feed ads are same-origin/same-stream and cannot
  be removed by a DNS-only local VPN.

This is consistent with the project's transparency goal: a blocker that breaks
YouTube to remove ads is worse than one that clearly explains the limit.

## Sources

- AdGuard, “YouTube has found a new way to load ads” (server-side ad insertion),
  2024-07-12: <https://adguard.com/en/blog/youtube-server-side-ad-insertion.html>
- BleepingComputer, “YouTube tests harder-to-block server-side ad injection in
  videos”, 2024-06-13:
  <https://www.bleepingcomputer.com/news/google/youtube-tests-harder-to-block-server-side-ad-injection-in-videos/>
- Dnsium, “Can DNS block YouTube ads? What works”, 2026-08-28:
  <https://www.dnsium.com/blog/block-youtube-ads-with-dns>
- VantageDNS, “Why DNS-based ad blocking does not kill YouTube ads”, 2026-05-15:
  <https://vantagedns.com/blog/youtube-ads-and-dns/>
- Pi-hole community, “YouTube adverts and same domain issue”:
  <https://discourse.pi-hole.net/t/youtube-adverts-and-same-domain-issue/48179>
- Oleksii Holub, “Reverse-Engineering YouTube: Revisited” (player response and
  ad placements), 2023-02-04:
  <https://tyrrrz.me/blog/reverse-engineering-youtube-revisited>
