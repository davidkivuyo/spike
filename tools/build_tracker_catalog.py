#!/usr/bin/env python3
"""
Build a merged, normalized tracker catalog from public sources.

Sources
-------
1. DuckDuckGo App Tracker Blocklist (android-tds.json)
   - 337 domains, 128 entities, per-app exceptions.
   - Licence: CC BY-NC-SA 4.0 (non-commercial, attribution, share-alike).
2. Exodus Privacy ETIP tracker export
   - ~700 tracker SDKs, code signatures and network signatures.
   - Database licence: ODbL 1.0.

The script writes:
  data/tracker-catalog.json   full merged catalogue (SDKs + domains)
  data/blocklist.txt          newline-separated domains, ready for the app
  data/tracker-sdks.csv       spreadsheet-friendly SDK inventory
  data/stats.json             counts used in the research document

Usage:
  python3 tools/build_tracker_catalog.py
  python3 tools/build_tracker_catalog.py --offline   # use cached raw files
  python3 tools/build_tracker_catalog.py --list-custom-blocks
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import json
import re
import sys
import urllib.request
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RAW = ROOT / "data" / "raw"
OUT = ROOT / "data"

DDG_URL = "https://raw.githubusercontent.com/duckduckgo/tracker-blocklists/main/app/android-tds.json"
EXODUS_URL = "https://etip.exodus-privacy.eu.org/trackers/export"

HOST_RE = re.compile(r"(?<![a-z0-9-])((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,24})(?![a-z0-9-])", re.I)
IPV4_RE = re.compile(r"^\d{1,3}(?:\.\d{1,3}){3}$")

# Domains that must never be blocked. These are not trackers: they are shared
# platform infrastructure, and blocking them breaks unrelated apps. The app
# checks this allowlist *before* the blocklist, and the allowlist also wins over
# a blocked parent domain (for example, `mtalk.google.com` over `google.com`).
#
# IMPORTANT: only put SPECIFIC hostnames here (not major platform apexes like
# google.com/facebook.com). Allowlist wins over the blocklist in the app, so an
# apex allowlist entry would also unblock tracker subdomains (ads.google.com).
# Major platform apexes belong in NEVER_BLOCK_DOMAINS below.
ALLOWLIST: dict[str, str] = {
    "mtalk.google.com": (
        "Firebase Cloud Messaging MCS socket; push notifications use TCP 5228-5230 "
        "to this host"
    ),
    "mtalk4.google.com": "FCM MCS alternate host",
    "alt1-mtalk.google.com": "FCM MCS alternate host",
    "alt2-mtalk.google.com": "FCM MCS alternate host",
    "alt3-mtalk.google.com": "FCM MCS alternate host",
    "alt4-mtalk.google.com": "FCM MCS alternate host",
    "alt5-mtalk.google.com": "FCM MCS alternate host",
    "alt6-mtalk.google.com": "FCM MCS alternate host",
    "alt7-mtalk.google.com": "FCM MCS alternate host",
    "alt8-mtalk.google.com": "FCM MCS alternate host",
    "android.clients.google.com": (
        "Legacy FCM/GCM MCS fallback endpoint used when mtalk is unreachable"
    ),
    "fcmregistrations.googleapis.com": "FCM device registration / token refresh",
    "firebaseinstallations.googleapis.com": "Firebase Installations, used to scope FCM tokens",
    "fcm.googleapis.com": "FCM HTTP v1 API endpoint",
    # Critical auth/platform endpoints that may appear as tracker false positives.
    "login.microsoftonline.com": "Microsoft account/Azure AD sign-in endpoint.",
    "login.live.com": "Microsoft account sign-in endpoint.",
    "accounts.google.com": "Google account sign-in endpoint.",
    "appleid.apple.com": "Apple ID sign-in endpoint.",
    # User-facing social/content hosts. The DuckDuckGo app list marks these as
    # trackers because the same hostnames can carry measurement beacons, but in a
    # DNS-only blocker they are the actual Facebook/Instagram web/app content
    # hosts. Blocking them breaks the product, not just tracking. The dedicated
    # tracker endpoint connect.facebook.net stays blocked.
    "www.facebook.com": "Facebook web/app content host; tracker endpoint connect.facebook.net stays blocked.",
    "web.facebook.com": "Facebook web app content host; not a tracker-only endpoint.",
    "m.facebook.com": "Facebook mobile web content host; not a tracker-only endpoint.",
    "www.instagram.com": "Instagram web/app content host; Meta tracker endpoints are separate hosts.",
    # YouTube content delivery. Google serves video and in-stream ads from the
    # same googlevideo.com CDN and the same youtube.com/youtubei hosts, so a
    # DNS block cannot separate them; blocking these breaks playback entirely.
    "googlevideo.com": "YouTube media CDN (content and in-stream ads share this host); blocking breaks playback.",
    "www.youtube.com": "YouTube web/app content host; blocking breaks the app.",
    "m.youtube.com": "YouTube mobile web content host; blocking breaks the app.",
    "youtubei.googleapis.com": "YouTube player/API host; blocking breaks playback and feeds.",
    "ytimg.com": "YouTube thumbnails/static media; blocking breaks the UI.",
    # Meta content CDNs (images/video), not tracker endpoints.
    "fbcdn.net": "Meta content CDN (photos/video); not a tracker-only domain.",
    "cdninstagram.com": "Instagram content CDN (photos/video); not a tracker-only domain.",
}

# Major user-facing platform/service apexes that must NEVER be whole-domain
# blocked. Blocking these as suffix-matched blocklist entries breaks core
# services (login, sync, push, maps, web, store, media) because TrackerMatcher
# blocks any host that equals or is a subdomain of a blocked domain.
#
# Evidence / rationale (2026-12, web research):
# - DuckDuckGo tracker blocklist does NOT block google.com/facebook.com as apex
#   domains; it blocks specific tracker subdomains (ads.google.com,
#   connect.facebook.net, www.facebook.com) and explicitly ignores
#   platform-critical ones (accounts.google.com, play.google.com,
#   graph.facebook.com, www.google.com). See duckduckgo/tracker-blocklists and
#   duckduckgo/privacy-configuration.
# - DNS blocklist guidance (Hagezi FAQ, OISD FAQ, Dnsium, NextDNS whitelist
#   practice): do not whole-block major platform domains (google.com,
#   facebook.com, microsoft.com, apple.com, amazon.com, ...); block specific
#   tracker/telemetry hostnames and allowlist narrowly when needed.
# - Exodus network signatures like `\.facebook\.com` / `\.google\.com` are
#   intentionally broad for SDK identification, but converting them to apex
#   DNS-suffix block entries causes overblocking in a DNS-only blocker.
#
# These domains are kept in the catalog for transparency but forced to
# action=ignore so they are NOT emitted into blocklist.txt. Specific tracker
# subdomains (e.g. ads.google.com, connect.facebook.net) remain blocked.
NEVER_BLOCK_DOMAINS: dict[str, str] = {
    # Google core services (ad-only properties like doubleclick.net remain blocked)
    "google.com": "Major platform apex; blocking breaks Google sign-in/search/services. Block specific tracker subdomains only.",
    "google.cn": "Google China service apex; broad Exodus Amap signature should not whole-block Google.",
    "youtube.com": "Major platform apex.",
    "gmail.com": "Core mail service.",
    "googleusercontent.com": "Google user content CDN; blocking breaks many apps/sites.",
    "gstatic.com": "Google static assets; blocking breaks Google services/sites.",
    "googleapis.com": "Google APIs; blocking breaks sign-in/maps/Firebase APIs (FCM hosts are also explicitly allowlisted).",
    "ggpht.com": "Google media CDN.",
    "youtu.be": "YouTube short links.",
    # Meta core services
    "facebook.com": "Major platform apex; blocking breaks Facebook login/content. Block specific tracker subdomains only.",
    "fb.com": "Meta short domain.",
    "messenger.com": "Meta messaging service.",
    "instagram.com": "Meta platform.",
    "whatsapp.com": "Meta messaging service.",
    "whatsapp.net": "WhatsApp service infrastructure.",
    "fbcdn.net": "Meta CDN.",
    "cdninstagram.com": "Instagram CDN.",
    # Apple
    "apple.com": "Major platform apex.",
    "icloud.com": "Apple cloud service.",
    "mzstatic.com": "Apple media CDN.",
    # Microsoft
    "microsoft.com": "Major platform apex.",
    "live.com": "Microsoft account/mail services.",
    "outlook.com": "Microsoft mail service.",
    "office.com": "Microsoft Office services.",
    "windows.com": "Microsoft Windows services.",
    "windowsupdate.com": "Windows Update.",
    "msn.com": "Microsoft service.",
    "bing.com": "Microsoft search.",
    "azure.com": "Microsoft cloud platform.",
    "skype.com": "Microsoft communications service.",
    "linkedin.com": "Microsoft-owned professional network (ad tracking uses separate subdomains).",
    # Amazon (retail/AWS core; ad system uses amazon-adsystem.com which remains blocked)
    "amazon.com": "Major platform apex.",
    "amazonaws.com": "AWS infrastructure used by many apps; whole-domain blocking causes widespread breakage.",
    # Huawei (Exodus HMS signature covers whole cloud domains; too broad for DNS suffix block)
    "hicloud.com": "Huawei cloud/services apex; whole-domain block breaks HMS push/updates/account.",
    "dbankcloud.com": "Huawei cloud/services apex.",
    "dbankcloud.cn": "Huawei cloud/services apex.",
    "dbankcloud.ru": "Huawei cloud/services apex.",
    # Other major platforms/services
    "yahoo.com": "Major platform apex.",
    "twitter.com": "Major platform apex (ad API subdomains can be blocked separately).",
    "x.com": "Major platform apex.",
    "tiktok.com": "Major platform apex.",
    "pinterest.com": "Major platform apex.",
    "reddit.com": "Major platform apex.",
    "snapchat.com": "Major platform apex.",
    "netflix.com": "Major platform apex.",
    "spotify.com": "Major platform apex.",
    "github.com": "Developer platform.",
    "cloudflare.com": "Infrastructure/CDN provider.",
    "paypal.com": "Payments platform.",
    "zoom.us": "Communications platform.",
    "wikipedia.org": "Reference platform.",
    # Critical auth/service domains that are sometimes misclassified as trackers.
    "microsoftonline.com": "Microsoft identity/auth platform; blocking breaks sign-in for Microsoft 365/Azure AD.",
    "office365.com": "Microsoft 365 service platform.",
    "live.net": "Microsoft Live services/storage.",
}

# Developer-curated extra blocks. These are merged into the generated
# blocklist with action=block, in addition to the DuckDuckGo + Exodus feeds.
# Use the site apex (e.g. `pornhub.com`); the app matches by DNS suffix, so the
# apex also blocks `www.` and other subdomains.
#
# Keep this list conservative: a custom block replaces the bundled blocklist
# for these domains. Entries that appear in ALLOWLIST or NEVER_BLOCK_DOMAINS
# are rejected by the generator so the precedence stays unambiguous.
CUSTOM_BLOCKLIST: dict[str, str] = {
    # Violence / gore
    "kaotic.com": "Graphic violence; custom block.",
    "4chan.org": "Violence; custom block.",
    "itemfix.com": "Violence; custom block.",
    "bestgore.com": "Violence; custom block.",
    "kiwifarms.net": "Violence/gore; custom block.",
    "8kun.top": "Violence/gore; custom block.",
    "somethingawful.com": "Violence/gore; custom block.",
    "incels.me": "Violence/gore; custom block.",
    "ask.fm": "Violence/gore; custom block.",

    # Dating
    "tinder.com": "Dating app; custom block.",
    "bumble.com": "Dating app; custom block.",
    "badoo.com": "Dating app; custom block.",
    "okcupid.com": "Dating app; custom block.",
    "hinge.co": "Dating app; custom block.",
    "plentyoffish.com": "Dating app; custom block.",
    "zoosk.com": "Dating app; custom block.",
    "match.com": "Dating app; custom block.",
    "eharmony.com": "Dating app; custom block.",
    "seeking.com": "Dating app; custom block.",
    "ashleymadison.com": "Dating app; custom block.",
    "grindr.com": "Dating app; custom block.",
    "yubo.live": "Dating app; custom block.",
    "meetme.com": "Dating app; custom block.",
    "emeraldchat.com": "Dating app; custom block.",
    "monkey.app": "Dating app; custom block.",
    "monkey.cool": "Dating app; custom block.",
    "chatrandom.com": "Dating app; custom block.",
    "y99.in": "Dating app; custom block.",
    "tinychat.com": "Dating app; custom block.",
    "chatib.us": "Dating app; custom block.",
    "wireclub.com": "Dating app; custom block.",
    "strangermeetup.com": "Dating app; custom block.",

    # Gambling / betting
    "bet365.com": "Gambling/betting; custom block.",
    "888casino.com": "Gambling/betting; custom block.",
    "pokerstars.com": "Gambling/betting; custom block.",
    "draftkings.com": "Gambling/betting; custom block.",
    "fanduel.com": "Gambling/betting; custom block.",
    "betmgm.com": "Gambling/betting; custom block.",
    "bovada.lv": "Gambling/betting; custom block.",
    "williamhill.com": "Gambling/betting; custom block.",
    "unibet.com": "Gambling/betting; custom block.",
    "leovegas.com": "Gambling/betting; custom block.",
    "22bet.com": "Gambling/betting; custom block.",
    "betway.com": "Gambling/betting; custom block.",
    "betway.co.tz": "Gambling/betting; custom block.",
    "stake.com": "Gambling/betting; custom block.",
    "roobet.com": "Gambling/betting; custom block.",
    "betonline.ag": "Gambling/betting; custom block.",
    "betpawa.com": "Gambling/betting; custom block.",
    "betpawa.co.tz": "Gambling/betting; custom block.",

    # Adult content
    "pornhub.com": "Adult content; custom block.",
    "xvideos.com": "Adult content; custom block.",
    "xnxx.com": "Adult content; custom block.",
    "redtube.com": "Adult content; custom block.",
    "youporn.com": "Adult content; custom block.",
    "brazzers.com": "Adult content; custom block.",
    "onlyfans.com": "Adult content; custom block.",
    "eporner.com": "Adult content; custom block.",
    "theporndude.com": "Adult content; custom block.",
    "porn.com": "Adult content; custom block.",
    "justporn.com": "Adult content; custom block.",
    "ixxx.com": "Adult content; custom block.",
    "pornhat.com": "Adult content; custom block.",
    "porn300.com": "Adult content; custom block.",
    "pornone.com": "Adult content; custom block.",
    "spankbang.com": "Adult content; custom block.",
    "sexvid.xxx": "Adult content; custom block.",
    "tnaflix.com": "Adult content; custom block.",
    "ok.xxx": "Adult content; custom block.",
    "beeg.com": "Adult content; custom block.",
    "tubegalore.com": "Adult content; custom block.",
    "xgroovy.com": "Adult content; custom block.",
    "superporn.com": "Adult content; custom block.",
    "sxyprn.com": "Adult content; custom block.",
    "tube8.com": "Adult content; custom block.",
    "letsporn.com": "Adult content; custom block.",
    "zbporn.com": "Adult content; custom block.",
    "perfectgirls.xxx": "Adult content; custom block.",
    "pussyspace.com": "Adult content; custom block.",
    "rat.xxx": "Adult content; custom block.",
    "tiava.com": "Adult content; custom block.",
    "3movs.com": "Adult content; custom block.",
    "cumlouder.com": "Adult content; custom block.",
    "porndoe.com": "Adult content; custom block.",
    "xbabe.com": "Adult content; custom block.",
    "alohatube.com": "Adult content; custom block.",
    "maturetube.com": "Adult content; custom block.",
    "vipwank.com": "Adult content; custom block.",
    "tubev.sex": "Adult content; custom block.",
    "qorno.com": "Adult content; custom block.",
    "4tube.com": "Adult content; custom block.",
    "melonstube.com": "Adult content; custom block.",
    "megatube.xxx": "Adult content; custom block.",
    "bigporn.com": "Adult content; custom block.",
    "africa-xxx.com": "Adult content; custom block.",
    "jennymovies.com": "Adult content; custom block.",
    "colliderporn.com": "Adult content; custom block.",
    "dinotube.com": "Adult content; custom block.",
    "hqporn.xxx": "Adult content; custom block.",
    "bustybus.com": "Adult content; custom block.",
    "lobstertube.com": "Adult content; custom block.",
    "pornid.xxx": "Adult content; custom block.",
    "grannytube.net": "Adult content; custom block.",
    "shameless.com": "Adult content; custom block.",
    "hotporntubes.com": "Adult content; custom block.",
    "zzztube.com": "Adult content; custom block.",
    "handjobhub.com": "Adult content; custom block.",
    "xcafe.com": "Adult content; custom block.",
    "xxxbunker.com": "Adult content; custom block.",
    "swavibe.download": "Adult content; custom block.",
    "youjizz.com": "Adult content; custom block.",
    "iporntv.net": "Adult content; custom block.",
    "mopoga.com": "Adult content; custom block.",
    "net9ja.tv": "Adult content; custom block.",
    "naijaprey.tv": "Adult content; custom block.",
    "pornplanner.com": "Adult content; custom block.",
    "mypornbible.com": "Adult content; custom block.",
    "pornmd.com": "Adult content; custom block.",
    "badjojo.com": "Adult content; custom block.",
    "awejmp.com": "Adult content; custom block.",
    "stripchat.com": "Adult content; custom block.",
    "imlive.com": "Adult content; custom block.",
    "jerkroulette.com": "Adult content; custom block.",
    "chaturbate.lat": "Adult content; custom block.",
    "camsoda.com": "Adult content; custom block.",
    "flirt4free.com": "Adult content; custom block.",
    "camhours.com": "Adult content; custom block.",
    "rabbitscams.sex": "Adult content; custom block.",
    "amateur.tv": "Adult content; custom block.",
    "jerkmate.com": "Adult content; custom block.",
    "ichatonline.com": "Adult content; custom block.",
    "camsfinder.com": "Adult content; custom block.",
    "xtease.com": "Adult content; custom block.",
    "royalcamslive.com": "Adult content; custom block.",
    "sweepsex.com": "Adult content; custom block.",
    "dirtyroulette.com": "Adult content; custom block.",
    "vrporn.com": "Adult content; custom block.",
    "vrbangers.com": "Adult content; custom block.",
    "vrsmash.com": "Adult content; custom block.",
    "czechvr.com": "Adult content; custom block.",
    "sexlikereal.com": "Adult content; custom block.",
    "astalavr.com": "Adult content; custom block.",
    "badoinkvr.com": "Adult content; custom block.",
    "wankzvr.com": "Adult content; custom block.",
    "skyprivate.click": "Adult content; custom block.",
    "sexymeet.tv": "Adult content; custom block.",
    "lizalive.com": "Adult content; custom block.",
    "adultrandomchat.com": "Adult content; custom block.",
    "mirami.chat": "Adult content; custom block.",
    "xxxfollow.com": "Adult content; custom block.",
    "freaktok.com": "Adult content; custom block.",
    "tik.porn": "Adult content; custom block.",
    "fyptt.to": "Adult content; custom block.",
    "xxxtik.com": "Adult content; custom block.",
    "gaymaletube.com": "Adult content; custom block.",
    "gayxo.com": "Adult content; custom block.",
    "homo.xxx": "Adult content; custom block.",
    "boyfriendtv.com": "Adult content; custom block.",
    "penispictures.com": "Adult content; custom block.",
    "machotube.tv": "Adult content; custom block.",
    "gay0day.com": "Adult content; custom block.",
    "myporngay.com": "Adult content; custom block.",
    "gptgirlfriend.online": "Adult content; custom block.",
    "spicychat.ai": "Adult content; custom block.",
    "sexy.ai": "Adult content; custom block.",
    "camsoda.ai": "Adult content; custom block.",
    "animatorhub.ai": "Adult content; custom block.",
    "tckcandy.com": "Adult content; custom block.",
    "sugarlab.ai": "Adult content; custom block.",
    "secrets.ai": "Adult content; custom block.",
    "igenfan.com": "Adult content; custom block.",
    "seduced.com": "Adult content; custom block.",
    "made.porn": "Adult content; custom block.",
    "homemadegalore.com": "Adult content; custom block.",
    "homepornking.com": "Adult content; custom block.",
    "lovehomeporn.com": "Adult content; custom block.",
    "abbywinters.com": "Adult content; custom block.",
    "freeones.com": "Adult content; custom block.",
    "babepedia.com": "Adult content; custom block.",
    "tubepornstars.com": "Adult content; custom block.",
    "girlsway.com": "Adult content; custom block.",
    "lesbify.com": "Adult content; custom block.",
    "lesbosland.com": "Adult content; custom block.",
    "twistysnetwork.com": "Adult content; custom block.",
    "milfporn.tv": "Adult content; custom block.",
    "milfmovs.com": "Adult content; custom block.",
    "bangstars.com": "Adult content; custom block.",
    "fling.com": "Adult content; custom block.",
    "flirt.com": "Adult content; custom block.",
    "adultfriendfinder.com": "Adult content; custom block.",
    "findafuckbuddy.net": "Adult content; custom block.",
    "freelocalsex.net": "Adult content; custom block.",
    "highreply.com": "Adult content; custom block.",
    "flingster.com": "Adult content; custom block.",
    "arousr.com": "Adult content; custom block.",
    "forhertube.com": "Adult content; custom block.",
    "bellesa.co": "Adult content; custom block.",
    "frolicme.com": "Adult content; custom block.",
    "staysq.com": "Adult content; custom block.",
    "literotica.com": "Adult content; custom block.",
    "eroticbeauties.net": "Adult content; custom block.",
    "eroticmv.com": "Adult content; custom block.",
    "myspicyvanilla.com": "Adult content; custom block.",
    "lushstories.com": "Adult content; custom block.",
    "avn.com": "Adult content; custom block.",
    "menshealth.com": "Adult content; custom block.",
    "nakednews.com": "Adult content; custom block.",
    "adultdvdtalk.com": "Adult content; custom block.",
    "joylovedolls.com": "Adult content; custom block.",
    "yourdoll.com": "Adult content; custom block.",
    "perfectdoll.de": "Adult content; custom block.",
    "rosetoy.com": "Adult content; custom block.",
    "rosetoy.net": "Adult content; custom block.",
    "rosetoyofficial-us.com": "Adult content; custom block.",
    "toppornsites.com": "Adult content; custom block.",
    "realsexdoll.com": "Adult content; custom block.",
    "americansexdolls.com": "Adult content; custom block.",
    "adameve.com": "Adult content; custom block.",
    "youx.xxx": "Adult content; custom block.",
    "viewgals.com": "Adult content; custom block.",
    "pornpic.com": "Adult content; custom block.",
    "pichunter.com": "Adult content; custom block.",
    "redgifs.com": "Adult content; custom block.",
    "zenra.net": "Adult content; custom block.",
    "vjav.com": "Adult content; custom block.",
    "jav.guru": "Adult content; custom block.",
    "porngameshub.com": "Adult content; custom block.",
    "69games.xxx": "Adult content; custom block.",
    "gamcore.com": "Adult content; custom block.",
    "porngames.tv": "Adult content; custom block.",
    "feelex.fun": "Adult content; custom block.",
    "nutaku.net": "Adult content; custom block.",
    "gamesofdesire.com": "Adult content; custom block.",
    "hotmilfsfuck.com": "Adult content; custom block.",
    "milfy.com": "Adult content; custom block.",
    "bemyhole.com": "Adult content; custom block.",
    "anyshemale.com": "Adult content; custom block.",
    "ashemaletube.com": "Adult content; custom block.",
    "tranny.one": "Adult content; custom block.",
    "futanari.xxx": "Adult content; custom block.",
    "transvideochat.tv": "Adult content; custom block.",
    "besttrannypornsites.com": "Adult content; custom block.",
    "naughtycdn.com": "Adult content; custom block.",
    "naughtyamerica.com": "Adult content; custom block.",
    "adulttime.com": "Adult content; custom block.",
    "rk.com": "Adult content; custom block.",
    "digitalplayground.com": "Adult content; custom block.",
    "mofos.com": "Adult content; custom block.",
    "fhaccess.com": "Adult content; custom block.",
    "flirtify.com": "Adult content; custom block.",
    "faphouselive.com": "Adult content; custom block.",
    "teenmegaworld.net": "Adult content; custom block.",
    "teamskeet.com": "Adult content; custom block.",
    "bang.com": "Adult content; custom block.",
    "dorcelclub.com": "Adult content; custom block.",
    "newsensations.com": "Adult content; custom block.",
    "bangbrosnetwork.com": "Adult content; custom block.",
    "bangbros.com": "Adult content; custom block.",
    "private.com": "Adult content; custom block.",
    "21sextury.com": "Adult content; custom block.",
    "hentaied.com": "Adult content; custom block.",
    "elegantangel.com": "Adult content; custom block.",
    "videosz.com": "Adult content; custom block.",
    "javhd.com": "Adult content; custom block.",
    "pornprosnetwork.com": "Adult content; custom block.",
    "spizoo.com": "Adult content; custom block.",
    "alljapanesepass.com": "Adult content; custom block.",
    "bestpaypornsites.com": "Adult content; custom block.",
    "xmoviesforyou.com": "Adult content; custom block.",
    "porntrex.com": "Adult content; custom block.",
    "porn00.org": "Adult content; custom block.",
    "pornhoarder.st": "Adult content; custom block.",
    "yesporn.vip": "Adult content; custom block.",
    "txxx.com": "Adult content; custom block.",
    "iknowthatgirl.com": "Adult content; custom block.",
    "letsdoeit.com": "Adult content; custom block.",
    "faphouse.com": "Adult content; custom block.",
    "candy.ai": "Adult content; custom block.",
    "cumzone.com": "Adult content; custom block.",
    "puretaboo.com": "Adult content; custom block.",
    "evilangel.com": "Adult content; custom block.",
    "vixen.com": "Adult content; custom block.",
    "pornbox.com": "Adult content; custom block.",
    "adultprime.com": "Adult content; custom block.",
    "xvideos.red": "Adult content; custom block.",
    "mylf.com": "Adult content; custom block.",
    "spicevids.com": "Adult content; custom block.",

    # Illegal / hacking
    "hackforums.net": "Illegal/hacking; custom block.",
    "nulled.to": "Illegal/hacking; custom block.",
    "cracked.io": "Illegal/hacking; custom block.",
    "exploit.in": "Illegal/hacking; custom block.",

    # Harmful ideology
    "stormfront.org": "Harmful ideology; custom block.",
    "dailystormer.su": "Harmful ideology; custom block.",
    "gab.com": "Harmful ideology; custom block.",
    "bitchute.com": "Harmful ideology; custom block.",
    "odysee.com": "Harmful ideology; custom block.",
    "rumble.com": "Harmful ideology; custom block.",
    "parler.com": "Harmful ideology; custom block.",
}

# Conservative parent-company mapping. Tracker names in Exodus are often
# product names ("Google AdMob", "Facebook Login", "Supersonic Ads"); grouping
# them makes the catalogue useful for per-company controls and reports.
COMPANY_PATTERNS = [
    ("Google", r"google|firebase|admob|crashlytics|doubleclick|youtube|googlesyndication|gstatic|android\.gms|2mdn|play services"),
    ("Meta", r"facebook|\bmeta\b|instagram|accountkit|audience network"),
    ("Microsoft", r"microsoft|\bbing\b|linkedin|appcenter|clarity|azure|adnxs|appnexus"),
    ("Amazon", r"amazon|\baws\b|adsystem"),
    ("ByteDance / TikTok", r"bytedance|pangle|tiktok|musical"),
    ("Alibaba / Umeng", r"alibaba|umeng|amap\.|autonavi|taobao|alimama"),
    ("Tencent", r"tencent|bugly|\bgdt\b|wechat|weibo"),
    ("Baidu", r"baidu"),
    ("Huawei", r"huawei|\bhms\b"),
    ("Samsung", r"samsung"),
    ("Yandex", r"yandex|appmetrica"),
    ("ironSource / Supersonic", r"ironsource|supersonic"),
    ("AppLovin", r"applovin|mopub"),
    ("Unity", r"unity"),
    ("Vungle / Liftoff", r"vungle|liftoff"),
    ("Mintegral", r"mintegral"),
    ("InMobi", r"inmobi"),
    ("Chartboost", r"chartboost"),
    ("AdColony", r"adcolony"),
    ("Fyber", r"fyber"),
    ("Criteo", r"criteo"),
    ("Taboola", r"taboola"),
    ("Outbrain", r"outbrain"),
    ("PubMatic", r"pubmatic"),
    ("Magnite / Rubicon", r"magnite|rubicon"),
    ("Index Exchange / Casale", r"index exchange|casalemedia|indexww"),
    ("The Trade Desk", r"trade desk|adsrvr"),
    ("LiveRamp / Neustar", r"liveramp|agkn|neustar"),
    ("Oracle", r"oracle|bluekai|addthis"),
    ("Adobe", r"adobe|omniture|demdex|2o7"),
    ("Salesforce / Krux", r"salesforce|krux|igodigital|marketingcloud"),
    ("Verizon / Yahoo", r"verizon|yahoo|oath|flurry|advertising\.com|nexage"),
    ("Twitter / X", r"twitter"),
    ("AppsFlyer", r"appsflyer"),
    ("Adjust", r"adjust"),
    ("Branch", r"branch"),
    ("Kochava", r"kochava"),
    ("Singular", r"singular"),
    ("Sentry", r"sentry"),
    ("Mixpanel", r"mixpanel"),
    ("Amplitude", r"amplitude"),
    ("Segment", r"segment"),
    ("Braze", r"braze|appboy"),
    ("OneSignal", r"onesignal"),
    ("Airship", r"airship|urbanairship"),
    ("CleverTap", r"clevertap"),
    ("MoEngage", r"moengage"),
    ("Leanplum", r"leanplum"),
    ("Iterable", r"iterable"),
    ("New Relic", r"new relic"),
    ("Pinterest", r"pinterest"),
    ("Snap", r"snapchat|snap inc"),
    ("Spotify", r"spotify"),
    ("Reddit", r"reddit"),
]
COMPANY_REGEXES = [(name, re.compile(pattern, re.I)) for name, pattern in COMPANY_PATTERNS]


def company_for(*values: str) -> str | None:
    haystack = " ".join(value for value in values if value)
    for name, pattern in COMPANY_REGEXES:
        if pattern.search(haystack):
            return name
    return None


def fetch(url: str, dest: Path, offline: bool) -> dict:
    if dest.exists() and offline:
        return json.loads(dest.read_text())
    req = urllib.request.Request(url, headers={"User-Agent": "protect-tracker-catalog/0.1"})
    with urllib.request.urlopen(req, timeout=60) as response:
        payload = response.read()
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes(payload)
    return json.loads(payload)


def clean_host(value: str) -> str | None:
    value = value.strip().lower()
    value = value.removeprefix("http://").removeprefix("https://")
    value = value.split("/", 1)[0].split(":", 1)[0]
    value = value.strip(".")
    if not value or IPV4_RE.match(value) or "." not in value:
        return None
    # Drop regex fragments and placeholders.
    if any(ch in value for ch in "*?[](){}^$\\"):
        return None
    if value.startswith("-") or value.endswith("-"):
        return None
    if len(value) > 253:
        return None
    return value


def domains_from_network_signature(signature: str) -> list[str]:
    """Turn an Exodus regex-ish network signature into concrete hostnames."""
    if not signature:
        return []
    found: set[str] = set()
    for part in signature.split("|"):
        part = part.strip()
        if not part:
            continue
        # Unescape the common regex escapes used by Exodus.
        part = part.replace(r"\.", ".").replace(r"\-", "-")
        part = part.replace("(?:", " ").replace("(", " ").replace(")", " ")
        candidates = HOST_RE.findall(part)
        for candidate in candidates:
            host = clean_host(candidate)
            if not host:
                continue
            # Skip regex residue and generic TLD-only artefacts.
            if host.count(".") < 1 or host.endswith(".js"):
                continue
            found.add(host)
    return sorted(found)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--offline", action="store_true", help="use cached raw JSON")
    parser.add_argument(
        "--list-custom-blocks",
        action="store_true",
        help="print the custom blocked domains (CUSTOM_BLOCKLIST) and exit",
    )
    args = parser.parse_args()

    if args.list_custom_blocks:
        for host in sorted(CUSTOM_BLOCKLIST):
            print(host)
        return 0

    RAW.mkdir(parents=True, exist_ok=True)
    ddg = fetch(DDG_URL, RAW / "ddg-android-tds.json", args.offline)
    exodus = fetch(EXODUS_URL, RAW / "exodus-trackers.json", args.offline)

    # domain -> record
    domains: dict[str, dict] = {}
    # source tracker id -> record
    sdks: list[dict] = []

    # ---- DuckDuckGo -----------------------------------------------------
    ddg_trackers = ddg.get("trackers", {})
    for domain, entry in ddg_trackers.items():
        host = clean_host(domain)
        if not host:
            continue
        owner = entry.get("owner") or {}
        action = "ignore" if entry.get("default") == "ignore" else "block"
        record = domains.setdefault(host, {
            "domain": host,
            "owner": owner.get("displayName") or owner.get("name") or "Unknown",
            "owner_full": owner.get("name") or owner.get("displayName") or "Unknown",
            "action": action,
            "categories": set(),
            "sources": set(),
        })
        # A block decision from any source wins over ignore.
        if action == "block":
            record["action"] = "block"
        record["sources"].add("duckduckgo")
        record["owner"] = record["owner"] if record["owner"] != "Unknown" else (owner.get("displayName") or "Unknown")

    # ---- Exodus ---------------------------------------------------------
    exodus_trackers = exodus.get("trackers", [])
    for tracker in exodus_trackers:
        name = tracker.get("name") or "Unknown"
        categories = sorted(set(tracker.get("category") or []))
        nets = domains_from_network_signature(tracker.get("network_signature") or "")
        sdk = {
            "name": name,
            "company": company_for(name, tracker.get("website") or "", " ".join(nets)) or name,
            "website": tracker.get("website") or "",
            "categories": categories,
            "code_signature": tracker.get("code_signature") or "",
            "network_signature": tracker.get("network_signature") or "",
            "domains": nets,
            "source": "exodus",
        }
        sdks.append(sdk)
        for host in nets:
            record = domains.setdefault(host, {
                "domain": host,
                "owner": name,
                "owner_full": name,
                "action": "block",
                "categories": set(),
                "sources": set(),
            })
            record["sources"].add("exodus")
            record["categories"].update(categories)
            if record["owner"] == "Unknown":
                record["owner"] = name

    # ---- Custom blocklist ------------------------------------------------
    conflicts = sorted(set(CUSTOM_BLOCKLIST) & (set(ALLOWLIST) | set(NEVER_BLOCK_DOMAINS)))
    if conflicts:
        raise SystemExit(
            "custom blocklist conflict: entries also in ALLOWLIST/NEVER_BLOCK_DOMAINS: "
            + ", ".join(conflicts)
        )
    for host in CUSTOM_BLOCKLIST:
        if clean_host(host) != host:
            raise SystemExit(f"invalid custom blocklist domain: {host!r}")
    for host, reason in CUSTOM_BLOCKLIST.items():
        record = domains.setdefault(host, {
            "domain": host,
            "owner": "Custom blocklist",
            "owner_full": "Custom blocklist",
            "action": "block",
            "categories": {"custom"},
            "sources": set(),
        })
        record["action"] = "block"
        record["sources"].add("custom")
        record["categories"].add("custom")
        record["custom_reason"] = reason

    # ---- Normalise + write ---------------------------------------------
    domain_rows = []
    for host in sorted(domains):
        record = domains[host]
        # `default: ignore` in DDG means "do not block" (breakage); keep it in
        # the catalogue for transparency but out of the blocking list.
        row = {
            "domain": host,
            "owner": record["owner"],
            "owner_full": record["owner_full"],
            "company": company_for(record["owner"], record["owner_full"], host) or record["owner"],
            "action": record["action"],
            "categories": sorted(record["categories"]),
            "sources": sorted(record["sources"]),
        }
        if "custom_reason" in record:
            row["custom_reason"] = record["custom_reason"]
        domain_rows.append(row)

    # Platform exceptions win over both source lists and over a blocked parent.
    for row in domain_rows:
        if row["domain"] in ALLOWLIST:
            row["action"] = "allow"
            row["exempt_reason"] = ALLOWLIST[row["domain"]]

    # Never block major platform/service apexes as DNS-suffix entries.
    # They stay in the catalog for transparency but are excluded from the
    # emitted blocklist. Specific tracker subdomains remain blocked.
    for row in domain_rows:
        domain = row["domain"]
        if domain in NEVER_BLOCK_DOMAINS:
            row["action"] = "ignore"
            row["never_block_reason"] = NEVER_BLOCK_DOMAINS[domain]

    blocked = [row["domain"] for row in domain_rows if row["action"] == "block"]
    ignored = [row["domain"] for row in domain_rows if row["action"] == "ignore"]

    # Guardrails: a DNS suffix block on a content host breaks the product, while
    # the dedicated tracker endpoint must stay blocked. These assertions catch
    # accidental changes to ALLOWLIST / NEVER_BLOCK_DOMAINS.
    must_allow = {
        "www.facebook.com", "web.facebook.com", "m.facebook.com",
        "www.instagram.com", "www.youtube.com", "m.youtube.com",
        "youtubei.googleapis.com", "googlevideo.com", "ytimg.com",
        "fbcdn.net", "cdninstagram.com",
    }
    must_block = {"connect.facebook.net", "doubleclick.net", "googleads.g.doubleclick.net"}
    leaked = must_allow & set(blocked)
    lost = must_block - set(blocked)
    if leaked or lost:
        raise SystemExit(
            "blocklist guardrail failed: leaked content hosts="
            f"{sorted(leaked)}; missing tracker blocks={sorted(lost)}"
        )

    category_counter = Counter()
    for sdk in sdks:
        for category in sdk["categories"]:
            category_counter[category] += 1

    owner_counter = Counter(row["owner"] for row in domain_rows)
    company_counter = Counter(row["company"] for row in domain_rows)
    source_counter = Counter()
    for row in domain_rows:
        for source in row["sources"]:
            source_counter[source] += 1

    stats = {
        "generated_at": dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds"),
        "sources": {
            "duckduckgo": {
                "url": DDG_URL,
                "licence": "CC BY-NC-SA 4.0",
                "tracker_domains": len(ddg_trackers),
                "entities": len(ddg.get("entities", {})),
                "package_names": len(ddg.get("packageNames", {})),
            },
            "exodus": {
                "url": EXODUS_URL,
                "licence": "ODbL 1.0 (database)",
                "trackers": len(exodus_trackers),
                "trackers_in_exodus": sum(1 for t in exodus_trackers if t.get("is_in_exodus")),
                "trackers_with_network_signature": sum(
                    1 for t in exodus_trackers if (t.get("network_signature") or "").strip()
                ),
            },
        },
        "merged": {
            "unique_domains": len(domain_rows),
            "blocked_domains": len(blocked),
            "ignored_domains": len(ignored),
            "allowlisted_domains": len(ALLOWLIST),
            "never_block_domains": len(NEVER_BLOCK_DOMAINS),
            "custom_blocked_domains": sum(1 for d in CUSTOM_BLOCKLIST if d in set(blocked)),
            "unique_sdks": len(sdks),
            "domain_sources": dict(source_counter),
            "categories": dict(category_counter.most_common()),
            "top_owners_by_domain": owner_counter.most_common(30),
            "top_companies_by_domain": company_counter.most_common(30),
        },
        "allowlist": [
            {"domain": domain, "reason": reason}
            for domain, reason in sorted(ALLOWLIST.items())
        ],
        "never_block": [
            {"domain": domain, "reason": reason}
            for domain, reason in sorted(NEVER_BLOCK_DOMAINS.items())
        ],
        "custom_blocklist": [
            {"domain": domain, "reason": reason}
            for domain, reason in sorted(CUSTOM_BLOCKLIST.items())
        ],
    }

    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "tracker-catalog.json").write_text(json.dumps({
        "meta": stats,
        "domains": domain_rows,
        "sdks": sorted(sdks, key=lambda item: item["name"].lower()),
    }, indent=2, ensure_ascii=False) + "\n")

    (OUT / "blocklist.txt").write_text(
        "# Generated by tools/build_tracker_catalog.py\n"
        f"# {stats['generated_at']} — {len(blocked)} domains\n"
        + "\n".join(blocked) + "\n"
    )

    allow_lines = [
        "# Generated by tools/build_tracker_catalog.py",
        f"# {stats['generated_at']} — {len(ALLOWLIST)} platform exceptions",
        "# Checked before the blocklist; also overrides a blocked parent domain.",
    ]
    allow_lines += [f"# {domain} — {reason}" for domain, reason in sorted(ALLOWLIST.items())]
    allow_lines += sorted(ALLOWLIST)
    (OUT / "allowlist.txt").write_text("\n".join(allow_lines) + "\n")

    with (OUT / "tracker-sdks.csv").open("w", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=[
            "name", "company", "website", "categories", "domains", "code_signature", "network_signature",
        ])
        writer.writeheader()
        for sdk in sorted(sdks, key=lambda item: item["name"].lower()):
            writer.writerow({
                "name": sdk["name"],
                "company": sdk["company"],
                "website": sdk["website"],
                "categories": ";".join(sdk["categories"]),
                "domains": ";".join(sdk["domains"]),
                "code_signature": sdk["code_signature"],
                "network_signature": sdk["network_signature"],
            })

    (OUT / "stats.json").write_text(json.dumps(stats, indent=2) + "\n")

    print(f"merged domains : {len(domain_rows)}")
    print(f"blocked        : {len(blocked)}")
    print(f"ignored        : {len(ignored)}")
    print(f"SDKs           : {len(sdks)}")
    print(f"top owners     : {owner_counter.most_common(10)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
