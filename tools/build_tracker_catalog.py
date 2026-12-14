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
    args = parser.parse_args()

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

    # ---- Normalise + write ---------------------------------------------
    domain_rows = []
    for host in sorted(domains):
        record = domains[host]
        # `default: ignore` in DDG means "do not block" (breakage); keep it in
        # the catalogue for transparency but out of the blocking list.
        domain_rows.append({
            "domain": host,
            "owner": record["owner"],
            "owner_full": record["owner_full"],
            "company": company_for(record["owner"], record["owner_full"], host) or record["owner"],
            "action": record["action"],
            "categories": sorted(record["categories"]),
            "sources": sorted(record["sources"]),
        })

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
