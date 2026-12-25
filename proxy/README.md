# NoSlop proxy Worker

YouTube and Jamendo sometimes refuse Tor exits. (Since December 2026 YouTube refuses them
all, and the app asks YouTube for nothing while Route Clearnet via Tor is on; YouTube search
then goes through the Worker only with Tor off, where it hides your IP address from YouTube's
search.) The official builds don't use a
proxy; they go to those sites directly. If direct requests fail often for you, run this
Cloudflare Worker and enter its address and secret in the app's Settings (Custom API Proxy
URL and Custom API Proxy Secret). The app then sends two kinds of request through it,
and falls back to a direct request when the Worker refuses or fails:

| Route | Method | What the app asks for |
|---|---|---|
| `/youtubei/v1/search` | POST | YouTube search, through the InnerTube interface |
| `/jamendo/v3.0/tracks/` | GET | Jamendo track search |

Nothing else is forwarded. Video and audio bytes never go through the Worker; the app
streams them from the source. YouTube's `/player` call is not forwarded either (removed in
December 2026; the app never sent it): the stream addresses it returns work only for the address
that asked, so the app asks over the same route it then streams from. Update a deployed Worker.

The Reddit route (`/reddit/...`) was removed in December 2026: Reddit closed its RSS feeds
and answers its `.json` listings only to signed-in users, so there was nothing left to fetch.
Update a deployed Worker to drop it.

## What the Worker can see

The search terms in these requests, which come from your interests.
Over Tor (the app's default) it does not see your IP address. It strips Set-Cookie and
never forwards the client's own headers upstream. Cloudflare, which runs the Worker,
can see the same requests.

## Protection

* **HMAC signature.** Every request carries `X-Proxy-Timestamp` and `X-Proxy-Signature`,
  HMAC-SHA256 of `<timestamp>:<payload>` (the URL for GET, the body for POST). Requests
  more than 10 minutes old are refused. If you build the key into an APK
  (`NOSLOP_PROXY_SECRET`), anyone with the APK can extract it, so the limits below are what
  stop abuse. A key entered only in Settings stays on the phone.
* **Allow list.** Any other path or method is 404 or 405, so a leaked key can't use the
  Worker as a general proxy.
* **Rate limits.** `CLIENT_LIMITER` per client address and route, `ROUTE_LIMITER` per
  route (see `wrangler.toml`). Limits are approximate and per Cloudflare location. Over a
  limit the Worker answers 429, and the app falls back to a direct request.
* **Body size.** POST bodies over 16 KB are refused.

## Run your own

```bash
cd proxy
npx wrangler@latest deploy                 # needs Wrangler 4.36.0 or later
npx wrangler secret put PROXY_SECRET       # the key your app build uses
```

Build the app with `NOSLOP_PROXY_URL` and `NOSLOP_PROXY_SECRET` set (see `docs/BUILD.md`),
or set the URL and secret in the app under Settings.

To change the key without breaking installed builds, set the new one as `PROXY_SECRET`
and the old one as `PROXY_SECRET_PREVIOUS`, ship a build with the new key, and remove
`PROXY_SECRET_PREVIOUS` once users have updated.

On the Workers Free plan an account has 100,000 requests a day. Each install refreshes
its feed many times a day, so a few hundred active installs can use that up. The app
keeps working when the Worker refuses (it goes direct), but Jamendo over Tor
works less often then.

The Cache API only works when the Worker has a custom domain. On `*.workers.dev`
every response has `X-Proxy-Cache: MISS`.

## Test

```bash
node proxy/test_worker.mjs
```

Runs the Worker against stubbed `fetch`, cache and limiters (Node 18 or later) and
exits non-zero if any check fails.
