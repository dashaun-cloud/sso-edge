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
- Active realms (REST `realms/active`): `[NexusAuthenticatingRealm,
  rutauth-realm]` (Basic keeps precedence for machine clients; header-only
  requests fall through to Rut Auth). The stored `REALM_CONFIGURATION` row also
  lists `NexusAuthorizingRealm`; `RealmManagerImpl.maybeAddAuthorizingRealm`
  enforces and normalizes that realm, so it never shows in the toggleable list.
- User `dashaun` with role `nx-admin` (local source, active). Its password is
  a random unknown value: Rut Auth never uses it, and `admin` remains the
  break-glass account. Do not set a known password on it.

## Recovering the realm config (H2 surgery)

If the active realms are ever wiped again, Nexus is left with no authenticating
realm and every login 401s — including `admin`. You cannot fix it through the
REST API because you cannot authenticate (chicken-and-egg). The realm list lives
only in the H2 database (`nexus-data/db/nexus.mv.db`), so recovery is direct
database surgery. Do it with the `nexus` container **stopped**.

`REALM_CONFIGURATION.REALM_NAMES` is an H2 **JSON** column. Binding a plain
`String` — even `setObject(..., Types.OTHER)` or `CAST(? AS JSON)` — makes H2
store it as a JSON *string* and double-encode the quotes (`"[\"...\"]"`), which
Nexus then fails to read as a realm array. Build the value with `JSON_ARRAY(...)`
instead, which produces clean JSON. H2 opens the file with no username or
password (Nexus passes none to Hikari), and the image runs as uid 200 = the
`nexus` user, which already owns the DB files, so no permission fiddling is needed.

```bash
# on tetsube, nexus container stopped; back the DB up first
cd ~/nexus
cp -p nexus-data/db/nexus.mv.db db-backup-20261212/nexus.mv.db.pre-realm-restore

# Fix.java: opens jdbc:h2:/db/nexus and runs
#   UPDATE REALM_CONFIGURATION
#      SET REALM_NAMES = JSON_ARRAY('NexusAuthenticatingRealm','rutauth-realm','NexusAuthorizingRealm')
#    WHERE ID = 1
# then reads the value back and asserts it has no backslashes.

docker run --rm --entrypoint sh \
  -v /home/dashaun/nexus/nexus-data/db:/db \
  -v /tmp/h2probe:/probe \
  sonatype/nexus3:latest -c '
    cd /tmp
    jar xf /opt/sonatype/nexus/bin/sonatype-nexus-repository-*.jar BOOT-INF/lib/h2-*.jar
    javac -cp "/tmp/BOOT-INF/lib/h2-*.jar" -d /tmp /probe/Fix.java
    java  -cp "/tmp/BOOT-INF/lib/h2-*.jar:/tmp" Fix'

docker compose up -d nexus
```

Confirm the boot log shows
`Loaded configuration: ... realmNames=[NexusAuthenticatingRealm, rutauth-realm, NexusAuthorizingRealm]`,
then re-run the verification checklist below. (2026-12-12: this is exactly how
the `-d []` realm wipe was recovered.)

## Rebuild and redeploy the edge image

The verified Compose workflow is configured. The first successful production run
through it still needs confirmation in GitHub Actions. Advisor Promote tags
`main` after verifying it, `release.yml` builds the arm64 image on an arm64 runner and
publishes it to the private GHCR package, and `deploy.yml` calls the central
`compose-deploy-verified.yml`. That workflow verifies the image digest's SLSA
provenance and runs the Dependency-Track review. It then connects to tetsube
over the tailnet with a key that can only run
`~/.local/bin/compose-deploy --only sso-edge`. The script pulls exactly that
digest, sets `SSO_EDGE_IMAGE` in `~/nexus/.env`, recreates only `sso-edge`,
and checks the edge. Nexus must answer through `:8081`, and a spoofed
`X-Forwarded-Preferred-Username` header must still get 403. If the check fails,
the script restores the previous image. Its config is
`~/.config/compose-deploy/sso-edge.conf`, and every deploy is appended to
`~/.config/compose-deploy/history.log`.

To redeploy or roll forward to an existing release:

```bash
gh workflow run deploy --repo dashaun-cloud/sso-edge -f tag=vX.Y.Z
```

`compose.yaml` resolves `${SSO_EDGE_IMAGE:-nexus-sso-edge:0.1.0}`, so removing
`SSO_EDGE_IMAGE` from `.env` falls back to the last hand-built image.

For local experiments only, `build.sh` builds the OCI image with
`mvn spring-boot:build-image` (no Dockerfile) through the tetsube Nexus mirror
via `BP_MAVEN_SETTINGS_PATH` (see `settings.xml`).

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
- Nexus's H2 `REALM_CONFIGURATION.REALM_NAMES` is a JSON column: `setString` /
  `setObject(Types.OTHER)` / `CAST(? AS JSON)` all double-encode it. Write it
  with `JSON_ARRAY('a','b','c')`. See "Recovering the realm config" above.
- Nexus's auth rate limiter (3 failures, 30s base delay up to 900s) answers
  429 and *resets its own timer on every attempt, even with valid
  credentials*. When blocked, stop making requests entirely and wait out the
  cap; probing extends the lockout.
- `tailscale serve` needs root on tetsube:
  `sudo tailscale serve --bg --yes --https=8082 http://127.0.0.1:19091`.
- juice's Maven mirror (`~/.m2/settings.xml` -> `http://tetsube:8081/repository/maven-public/`)
  and juice's `ssh -L 18081:127.0.0.1:8081 yokoten` tunnel keep working
  across the cutover because sso-edge owns tetsube:8081 (loopback included).
