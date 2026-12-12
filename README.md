# sso-edge

A Spring Cloud Gateway edge that puts inkan-backed SSO in front of the Nexus
Repository on tetsube, for the Community Edition (which has no native OIDC
until Pro/Cloud 3.86).

- Machine traffic (`/repository/**`, `/v2/**`, `/service/**`, and anything
  carrying an `Authorization` header) is proxied to Nexus with all
  client-supplied identity headers stripped, so Maven/Gradle/Docker/pipeline
  clients keep working unchanged at `http://tetsube:8081/...`.
- Everything else on the plain-HTTP port is a browser and gets a 302 to the
  tailnet SSO UI, where oauth2-proxy authenticates against inkan (GitHub
  login) and hands Nexus the username via its Rut Auth realm.

Routes and filters:

| Piece | What it does |
| --- | --- |
| `StripIdentityHeadersGlobalFilter` | Removes `X-Forwarded-User`, `X-Forwarded-Email`, `X-Forwarded-Groups`, `X-Forwarded-Preferred-Username`, and the `X-Auth-Request-*` equivalents, case-insensitively, before anything reaches Nexus |
| `RedirectToUiGatewayFilterFactory` | 302 short-circuit to `NEXUS_UI_REDIRECT_URL` for browser fallback |
| `application.yml` | Routes: `/repository/**` (10), `/v2/**` (20), `/service/**` (30), `Header=Authorization` catch-all (40), browser fallback (100) |

Stack: Spring Boot 4.2.0, Spring Cloud 2026.0.0,
`spring-cloud-starter-gateway-server-webflux` 5.1.0, Java 21.

## Build

```bash
./build.sh              # mvn package + docker build nexus-sso-edge:0.1.0
docker save nexus-sso-edge:0.1.0 | ssh tetsube docker load
```

## Deploy

See [DEPLOY.md](DEPLOY.md) for the live topology on tetsube, the secrets,
the Nexus-side Rut Auth configuration, and the recovery paths.
