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

The image is built with Cloud Native Buildpacks (no Dockerfile), using
`mvn spring-boot:build-image` against a Paketo builder. The builder compiles the
app from source and is pointed at the tetsube Nexus mirror via `BP_MAVEN_SETTINGS_PATH`
(see `settings.xml` and the `spring-boot-maven-plugin` config in `pom.xml`).

```bash
./build.sh              # mvn spring-boot:build-image -> nexus-sso-edge:<version>
```

The release workflow builds candidate production images, and `deploy.yml` is configured to ship them to
tetsube (see [DEPLOY.md](DEPLOY.md)). Do not copy local builds to tetsube.

## Release automation

The canonical, SLSA Build Level 3 release happens in GitHub Actions on a tag
like `v0.1.3`, which Advisor Promote pushes after it verifies `main` (the POM uses `${revision}`, and the release sets it from the tag). See
[`.github/workflows/release.yml`](.github/workflows/release.yml), which delegates
to the central isolated reusable workflow
`dashaun-cloud/.github/.github/workflows/slsa-maven-release.yml@v1.4` on an arm64 runner. It:

- joins the tailnet (`tailscale/github-action`) in an isolated build job
  (`contents: read` only, no shared Maven cache) and runs `mvn clean verify`
  against the private Nexus mirror (URL from the `NEXUS_URL` org secret), generating the
  CycloneDX app SBOM (`sso-edge-<version>.cdx.json`, embedded in the JAR at
  `META-INF/sbom/application.cdx.json`);
- builds the OCI image with Cloud Native Buildpacks and extracts the buildpack
  SBOM (`sso-edge-<version>.buildpack.cdx.json`);
- signs SLSA build provenance and CycloneDX SBOM attestations for the JAR (and
  provenance for the OCI image) in isolated signing jobs that never execute repo
  code;
- publishes the executable JAR privately to `maven-releases` on tetsube Nexus
  (`ai.dashaun:sso-edge:<version>`) and pushes the OCI image to
  `ghcr.io/dashaun-cloud/sso-edge:<version>`;
- publishes only both SBOMs, any VEX files, the Sigstore provenance bundle
  (`.provenance.intoto.jsonl`), and `SHA256SUMS` to the public GitHub Release
  (never the JAR), and uploads the app SBOM to Dependency-Track.

Verify a released JAR from tetsube Nexus with `scripts/verify-provenance.sh v0.1.0`.

Org-level secrets used: `TS_OAUTH_CLIENT_ID`, `TS_OAUTH_SECRET` (Tailscale
OAuth client with `auth_keys` scope and `tag:ci`; ACL allowing `tag:ci` to
reach `tetsube:8081`), `NEXUS_DEPLOY_USERNAME`, `NEXUS_DEPLOY_PASSWORD`, and
`DTRACK_API_KEY`.

Pull the image onto tetsube (needs a PAT with `read:packages`):

```bash
echo "$GHCR_TOKEN" | docker login ghcr.io -u dashaun --password-stdin
docker pull ghcr.io/dashaun-cloud/sso-edge:0.1.0
docker tag  ghcr.io/dashaun-cloud/sso-edge:0.1.0 nexus-sso-edge:0.1.0
ssh tetsube 'cd ~/nexus && docker compose up -d sso-edge'
```

The app listens on two ports, both declared in `application.yml`: `8081` for the
gateway itself and `8091` for the separate actuator/management port. Buildpacks
do not expose ports, so the runtime listens on both regardless of `EXPOSE`.

## Deploy

See [DEPLOY.md](DEPLOY.md) for the live topology on tetsube, the secrets,
the Nexus-side Rut Auth configuration, and the recovery paths.
