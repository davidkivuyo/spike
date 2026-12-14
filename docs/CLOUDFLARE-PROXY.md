# Cloudflare proxy for `spike.larason.space`

The app fetches:

- `https://spike.larason.space/manifest.json`
- `https://spike.larason.space/blocklist.txt`

Those paths must resolve to the **latest** GitHub release assets:

- `https://github.com/davidkivuyo/spike/releases/latest/download/manifest.json`
- `https://github.com/davidkivuyo/spike/releases/latest/download/blocklist.txt`

A plain CNAME to `github.com` does **not** work for release assets. Use a
Cloudflare Worker (true proxy, recommended) or a Redirect Rule (302 to GitHub).

## Option A — Cloudflare Worker (recommended)

Keeps the `spike.larason.space` URL, hides GitHub redirects from the app, and
lets you whitelist paths and control caching.

### 1. Create the Worker

Cloudflare dashboard → **Workers & Pages** → **Create** → **Worker** →
name it `protect-blocklist-proxy` → **Deploy**.

In the dashboard editor, open the default entry file (usually `worker.js`)
and replace its contents with:

```js
const REPO = "davidkivuyo/spike";
const UPSTREAM = `https://github.com/${REPO}/releases/latest/download`;
const FILES = new Set(["/manifest.json", "/blocklist.txt"]);

export default {
  async fetch(request) {
    const { pathname } = new URL(request.url);

    if (!FILES.has(pathname)) {
      return new Response("Not found", { status: 404 });
    }
    if (request.method !== "GET" && request.method !== "HEAD") {
      return new Response("Method not allowed", { status: 405 });
    }

    const upstream = await fetch(UPSTREAM + pathname, {
      method: request.method,
      redirect: "follow",
      cf: { cacheTtl: pathname === "/manifest.json" ? 0 : 300 },
    });

    if (!upstream.ok) {
      return new Response(`Upstream error ${upstream.status}`, { status: 502 });
    }

    const headers = new Headers();
    headers.set(
      "content-type",
      pathname === "/manifest.json"
        ? "application/json; charset=utf-8"
        : "text/plain; charset=utf-8"
    );
    headers.set(
      "cache-control",
      pathname === "/manifest.json"
        ? "no-store"
        : "public, max-age=300"
    );
    headers.set("access-control-allow-origin", "*");
    headers.set("x-content-type-options", "nosniff");

    return new Response(upstream.body, { status: 200, headers });
  },
};
```

Deploy the Worker. (The filename does not matter to Cloudflare's dashboard
editor; `worker.js` is just the default module entry point. With Wrangler, set
`main = "worker.js"` to match.)

### 2. Attach the custom domain

Worker → **Settings** → **Domains & Routes** → **Add** → **Custom domain** →
`spike.larason.space` → **Add domain**.

Cloudflare creates the proxied DNS record automatically. If a DNS record for
`spike` already exists, remove it first (or use a Worker Route instead).

### 3. Test

```sh
curl -sS -D - https://spike.larason.space/manifest.json
curl -sS https://spike.larason.space/blocklist.txt | sha256sum
curl -sS https://spike.larason.space/blocklist.txt | head
```

The SHA-256 must match the manifest's `sha256` field. `manifest.json` must be
served with `cache-control: no-store`.

## Option B — Redirect Rule (simpler, no code)

The app follows 302 redirects, so this also works, but the browser/app ends up
on `github.com`.

1. Add a **proxied** DNS record:
   - Type `A`, name `spike`, content `192.0.2.1`, proxy status **Proxied**.
     (The address is a placeholder; the redirect rule runs before the origin.)

2. **Rules** → **Redirect Rules** → **Create rule**:
   - Name: `protect blocklist latest`
   - When incoming requests match:
     ```
     (http.host eq "spike.larason.space" and http.request.uri.path in {"/manifest.json" "/blocklist.txt"})
     ```
   - Then: **Dynamic redirect**
     - Expression:
       ```
       concat("https://github.com/davidkivuyo/spike/releases/latest/download", http.request.uri.path)
       ```
     - Status code: `302`
     - Preserve query string: enabled

3. Test with the same `curl` commands.

## Important GitHub requirements

- The release must be the repository's **Latest** release (not draft, not
  pre-release). `softprops/action-gh-release` publishes non-draft,
  non-prerelease releases by default, so the newest tag becomes latest.
- Asset names are case-sensitive: `manifest.json`, `blocklist.txt`.
- `releases/latest/download/<asset>` returns a redirect to a signed URL; the
  Worker's `redirect: "follow"` handles it.

## Caching

| Path | Cache |
|---|---|
| `/manifest.json` | `no-store` — must be fresh so the app sees new versions |
| `/blocklist.txt` | 5 minutes — safe; the SHA-256 changes per release |

## Troubleshooting

- `404`: release is not marked **Latest**, asset name mismatch, or Worker path
  whitelist rejects the request.
- `502`: GitHub upstream failed (release/asset missing or GitHub error).
- `526` / SSL errors: set Cloudflare SSL/TLS mode to **Full (strict)**.
- Stale manifest: confirm `cache-control: no-store` and that no Cache Rule
  overrides it.
