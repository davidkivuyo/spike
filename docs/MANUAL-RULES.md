# Manual blocklist and allowlist rules

Protect has two kinds of user rules, stored only on the device:

- **Allow** — let a domain and its subdomains through, even if the bundled
  blocklist blocks it. Use this for false positives / “fix breakage”.
- **Block** — block a domain and its subdomains, even if the bundled blocklist
  or the built-in platform allowlist would allow it. Use this for extra
  domains you want to block (for example, adult sites).

Both lists accept a domain apex such as `example.com`. Matching is by DNS
suffix, so `example.com` also covers `www.example.com`, `m.example.com`, and
`api.example.com`.

## Add a rule in the app (no rebuild)

1. Open **Protect**.
2. Tap **Rules**.
3. Tap **Manage rules**.
4. Choose **Manage blocklist** (or **Manage allowlist**).
5. Tap **Add blocked domain…** (or **Add allowed domain…**).
6. Type the site apex, for example `example.com`, and confirm.

The rule applies to **new DNS lookups**. Apps may cache DNS answers, so fully
close/reopen the app (or wait for the cache TTL) before testing. The VPN does
not need to be restarted for domain rules.

To remove a rule, open the same manager and tap **Remove: example.com**.

### Precedence

Highest priority first:

1. user allow
2. user block
3. built-in allowlist (FCM, sign-in, social/YouTube content hosts, …)
4. bundled blocklist
5. default allow

So a **user block** can override a built-in allowlist entry, while a **user
allow** can override a bundled tracker entry. If you add a block for a domain
that was already in your allowlist, the app removes the allow entry (and vice
versa) so the new intent is unambiguous.

## Example: block adult sites

Add the site apexes you want to block, one at a time. For example:

```text
pornhub.com
xvideos.com
xnxx.com
redtube.com
youporn.com
brazzers.com
```

Because matching is suffix-based, blocking `pornhub.com` also blocks
`www.pornhub.com` and other subdomains. Many adult sites use multiple domains
and CDNs; add every apex you want covered. This is a DNS filter, not a
parental-control system: it cannot inspect HTTPS content, and apps that use
hardcoded IPs, DNS-over-HTTPS, or their own resolver can bypass it.

## Edit the bundled lists (developers, rebuild required)

The app ships generated assets:

- `prototype/app/src/main/assets/blocklist.txt`
- `prototype/app/src/main/assets/allowlist.txt`

The source of truth is generated from `tools/build_tracker_catalog.py`. Add
permanent rules there rather than editing generated files by hand:

- `CUSTOM_BLOCKLIST` — developer-curated extra blocks (domain → reason), for
  example adult sites. These are merged into the generated blocklist as
  `action=block`. Use the site apex (`pornhub.com`); suffix matching covers
  subdomains.
- `ALLOWLIST` — platform/content exceptions with a reason.
- `NEVER_BLOCK_DOMAINS` — major platform/service apexes that must never be
  emitted as suffix block entries.

List the current custom blocked sites without regenerating anything:

```bash
python3 tools/build_tracker_catalog.py --list-custom-blocks
```

To add or remove a custom blocked site, edit `CUSTOM_BLOCKLIST` in
`tools/build_tracker_catalog.py`, then regenerate and copy the assets:

```bash
python3 tools/build_tracker_catalog.py --offline
cp data/blocklist.txt data/allowlist.txt prototype/app/src/main/assets/
cd prototype && ./gradlew assembleDebug
```

Custom entries must not overlap `ALLOWLIST` or `NEVER_BLOCK_DOMAINS`; the
generator exits with an error if they do.

Keep `NEVER_BLOCK_DOMAINS` for whole platform apexes. If you need to unblock a
specific content host without unblocking tracker subdomains, add that exact
host to `ALLOWLIST` (for example `www.facebook.com`), not the apex.

## Import / export

**Rules → Manage rules → Export JSON rules** writes `protect-rules.json` to the
app's external files directory. **Import JSON rules** accepts the same shape:

```json
{
  "allowDomains": ["example.com"],
  "blockDomains": ["pornhub.com", "xvideos.com"],
  "bypassedApps": ["com.example.game"]
}
```

Import replaces the current lists. Export first if you want a backup.
