# Deploying the Nexus SSO edge (tetsube)

This repo is the Spring Cloud Gateway edge that puts SSO in front of the
Nexus Repository on tetsube. The live deployment lives in `~/nexus` on
tetsube (compose project `nexus`); this file documents the topology, the
secrets, and the recovery paths.

## Topology

```
machine clients (Maven/Gradle/Docker/pipelines)
    |
    v
http://tetsube:8081  (sso-edge, 0.0.0.0:8081)
    |  strips client-supplied identity headers, then proxies
    |  /repository/**  /v2/**  /service/**  and any request carrying
    |  an Authorization header; everything else gets a 302 to the UI URL
    v
nexus:8081 (compose network only; Rut Auth realm)

browsers
    |
    v
https://tetsube.taild2842.ts.net:8082/  (tailscale serve, tailnet only)
    |
    v
oauth2proxy:9090  (oauth2-proxy, OIDC against inkan, client `nexus`)
    |  sets X-Forwarded-Preferred-Username: <github login>
    v
nexus:8081 (Rut Auth trusts that header)

break-glass (host only)
    |
    v
http://127.0.0.1:18081 on tetsube  -> nexus directly
```

Why the header is `X-Forwarded-Preferred-Username` and not `X-Forwarded-User`:
oauth2-proxy maps `X-Forwarded-User` from the `sub` claim, which for inkan is
the GitHub numeric id. `X-Forwarded-Preferred-Username` carries the GitHub
login (`dashaun`), which is what the Nexus username matches. oauth2-proxy
v7.15.6 sends it whenever pass-user-headers is on (the default).

Why Nexus is not published on 0.0.0.0: Rut Auth trusts the header
unconditionally, so anything that can reach Nexus directly can claim to be
any user. Only sso-edge (which strips identity headers), oauth2-proxy (which
sets them from a verified session), and the host loopback can reach it.

## Files on tetsube (`~/nexus`)

| File | Purpose |
| --- | --- |
| `compose.yaml` | nexus + sso-edge + oauth2proxy (see header comments) |
| `.env` (chmod 600) | `INKAN_NEXUS_SECRET`, `OAUTH2_COOKIE_SECRET`, `OAUTH2PROXY_TAG` |
| `.env.example` | template, no secrets |
| `nexus-data/` | Nexus state (uid 200) |

## Secrets and registration

- `INKAN_NEXUS_SECRET`: secret of the inkan client `nexus`, registered on the
  CF cluster with `cf set-env inkan INKAN_CLIENTS_NEXUS_SECRET <value>` plus
  `INKAN_CLIENTS_NEXUS_REDIRECT_URIS_0=https://tetsube.taild2842.ts.net:8082/oauth2/callback`
  and `INKAN_CLIENTS_NEXUS_SCOPE=openid`, then `cf restart inkan`.
  **A future `cf push` from the iteration02 manifest replaces the whole env
  block, so these three vars must be added to the manifest (or its ops vars)
  or Nexus SSO breaks on the next deploy.**
- `OAUTH2_COOKIE_SECRET`: base64url of 32 random bytes, per-service (the
  cookie name `_nexus_oauth2_proxy` also differs from the SonarQube proxy's
  because cookies ignore ports and both run on the same tailnet hostname).

## Nexus-side configuration (already applied)

- Capability `rutauth` (REST `POST /service/rest/v1/capabilities`),
  `properties.httpHeader = X-Forwarded-Preferred-Username`, enabled. It adds
  `rutauth-realm` to the active realms.
- Active realms: `[NexusAuthenticatingRealm, rutauth-realm]` (Basic keeps
  precedence for machine clients; header-only requests fall through to Rut
  Auth).
- User `dashaun` with role `nx-admin` (local source, active). Its password is
  a random unknown value: Rut Auth never uses it, and `admin` remains the
  break-glass account. Do not set a known password on it.

## Rebuild and redeploy the edge image

On juice (arm64, same platform as tetsube):

```bash
cd ~/fun/dashaun-cloud/sso-edge
TAG=0.1.0 ./build.sh
docker save nexus-sso-edge:0.1.0 | ssh tetsube docker load
ssh tetsube 'cd ~/nexus && docker compose up -d sso-edge'
```

Bump `TAG` (and `<version>` in `pom.xml`) for changes; `compose.yaml`
resolves `nexus-sso-edge:${SSO_EDGE_TAG:-0.1.0}`.

## Verification checklist

After any change, from tetsube:

```bash
# machine path still works (anonymous read)
curl -sf -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8081/repository/maven-public/   # 200

# browser path redirects to the SSO UI
curl -s -o /dev/null -w '%{http_code} %{redirect_url}\n' http://127.0.0.1:8081/
# 302 https://tetsube.taild2842.ts.net:8082/

# spoofed identity headers are stripped at the edge (no admin access)
curl -s -o /dev/null -w '%{http_code}\n' \
  -H 'X-Forwarded-Preferred-Username: dashaun' \
  http://127.0.0.1:8081/service/rest/v1/security/users   # 401/403, never 200

# the header is trusted only from the trusted proxies (break-glass simulates oauth2-proxy)
curl -s -o /dev/null -w '%{http_code}\n' \
  -H 'X-Forwarded-Preferred-Username: dashaun' \
  http://127.0.0.1:18081/service/rest/v1/security/users   # 200
```

Then in a tailnet browser: https://tetsube.taild2842.ts.net:8082/ should land
in the Nexus UI signed in as `dashaun` (no login prompt beyond GitHub).

## Gotchas

- **Do not probe state-changing Nexus REST endpoints with empty bodies.**
  `PUT /service/rest/v1/security/realms/active -d []` wiped the authenticating
  realms and locked everyone out (see the 2026-12-12 incident in the session
  log). Read-only probes only.
- Nexus's auth rate limiter (3 failures, 30s base delay up to 900s) answers
  429 and *resets its own timer on every attempt, even with valid
  credentials*. When blocked, stop making requests entirely and wait out the
  cap; probing extends the lockout.
- `tailscale serve` needs root on tetsube:
  `sudo tailscale serve --bg --yes --https=8082 http://127.0.0.1:19091`.
- juice's Maven mirror (`~/.m2/settings.xml` -> `http://tetsube:8081/repository/maven-public/`)
  and juice's `ssh -L 18081:127.0.0.1:8081 yokoten` tunnel keep working
  across the cutover because sso-edge owns tetsube:8081 (loopback included).
