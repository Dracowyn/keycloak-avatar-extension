# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A **Keycloak SPI extension** (not a standalone app) that adds user-avatar upload/serve/delete, multi-size output, and OIDC `picture` / `picture_set` claim mapping. It is packaged as a single JAR that is dropped into a Keycloak server's `providers/` directory and runs *inside* Keycloak (Quarkus). Java 21, Keycloak 26.x. Base package: `cn.isekai.keycloak.avatar`.

## Build & deploy

```bash
mvn clean package                                   # → target/avatar-extension-<version>.jar
cp target/avatar-extension-*.jar $KEYCLOAK_HOME/providers/
# then restart Keycloak
```

- All `org.keycloak.*` dependencies are `provided` scope — they come from the host Keycloak runtime, never bundle them.
- The build uses `<proc>none</proc>` (annotation processing off) and a `maven-clean-plugin` execution bound to the `package` phase that deletes `target/classes`, `generated-sources`, etc., leaving **only the JAR** among the *main-code* build outputs in `target/`. Don't expect compiled main classes to survive a `package` run. (The clean-plugin fileset was not extended to cover test outputs, so `target/test-classes` and `target/surefire-reports` from the `test` phase still persist alongside the JAR.)
- Unit tests exist under `src/test/java` using JUnit 5 (`org.junit.jupiter:junit-jupiter`, wired via `maven-surefire-plugin`). Run them with `mvn test`. Coverage is limited to pure-logic classes that don't need a live `KeycloakSession` (`FSAvatarStorageConfig`, `AvatarCropParams`, `ImageUtils`, `ConfigService#toExternalUrl`'s session-independent branches, `AvatarResource#isValidAvatarId`) — `Config.Scope` is stubbed with a hand-written map-backed implementation (`cn.isekai.keycloak.avatar.testutil.MapConfigScope`) rather than Mockito, since it's a plain interface. There is still no integration/E2E suite exercising a running Keycloak server.
- Lombok was removed (commit 6bd3e18); the `lombok.version` property in `pom.xml` is vestigial. Do not reintroduce Lombok — write plain getters/setters to match the existing style.

## Architecture: everything is a Keycloak SPI

The extension registers providers through `src/main/resources/META-INF/services/`. To understand how a request is wired, start from the service files — each names the factory Keycloak loads. There are two **custom** SPIs defined by this plugin plus three **standard** Keycloak extension points implemented:

**Custom SPIs** (declared in `META-INF/services/org.keycloak.provider.Spi`):

- **`avatar-provider`** → `ConfigService` (in `spi/`). A **singleton config holder**. `ConfigServiceProviderFactoryImpl` (id `config`) builds one `ConfigService` from `Config.Scope` at `init()` and returns that same instance from every `create()`. Fetch it anywhere with `session.getProvider(ConfigService.class)`. It also resolves the active storage backend by name and owns `toExternalUrl()` (see below).
- **`avatar-storage`** (internal) → `AvatarStorageProvider` (in `storage/`). The pluggable storage backend. Only implementation today is `FSAvatarStorageProviderFactory` (id `file`, filesystem). This is the primary extension point.

**Standard Keycloak SPIs implemented:**

- `AvatarResourceProviderFactory` — a `RealmResourceProvider` (id `avatar`) that mounts the REST API under `/realms/{realm}/avatar`. Its `getResource()` returns `AvatarResource`, the JAX-RS resource class holding all endpoints.
- `UserAvatarJpaEntityProviderFactory` — a `JpaEntityProvider` that registers `UserAvatarEntity` (table `USER_AVATAR`) and points Keycloak at the Liquibase changelog `META-INF/changelog/user-avatar-changelog.xml` for schema creation. Schema changes go through new Liquibase changesets, not manual DDL.
- `AvatarMapper` — an OIDC `ProtocolMapper` (`oidc-avatar-mapper`) that writes `picture` and `picture_set` claims into tokens.

### Configuration model

Config is passed by Keycloak as SPI scopes, keyed by `spi-<spi-name>-<provider-id>-<key>`:

- `spi-avatar-provider-config-*` → `ConfigService` (e.g. `defaultSize`, `alwaysRedirect`, `publicBaseUrl`, `maxAge`, `storageService`)
- `spi-avatar-storage-file-*` → `FSAvatarStorageConfig` (e.g. `root`, `route`, `baseurl`, `default-avatar`)

Full key/default tables are in [README.md](README.md#配置) — consult it rather than duplicating here.

### Key cross-cutting flows (require reading several files)

- **URL building — `ConfigService.toExternalUrl()`.** Storage providers return *relative* paths or raw URLs; this method is the single choke point that turns them into the absolute URL returned to clients. If `publicBaseUrl` (alias `cdnUrl`) is set it takes precedence; otherwise the current Keycloak request base URI is used. REST JSON, direct-file, and OIDC claim URLs all pass through it — change URL behavior here, not in each caller.
- **Deterministic avatar IDs — `AvatarResource.generateAvatarId()`.** `md5(realmId + userId)` formatted as four hyphenated 8-char segments. Same user always maps to the same avatarId, so paths are stable and don't require a DB lookup to construct.
- **Storage routing & fallback.** Each `UserAvatarEntity` row records the `storage` provider id that saved it plus a `fallbackURL`. Reads (`getUserAvatar`, `AvatarMapper`) route to that provider even if the *default* `storageService` has since changed; if the recorded provider is missing they fall back to `fallbackURL`. Keep this routing intact when touching read paths.
- **Upload pipeline.** `AvatarResource.uploadUserAvatar` → re-encode to PNG via `ImageIO` → `AvatarStorageProviderAbstract.saveOriginalAvatarImage` (crop once, then resize to every entry in `ConfigService.sizeList`) → per-size `saveAvatarImage` → persist `UserAvatarEntity` + set user attributes `avatarId` / `avatar` (falls back to the literal `"provided"` if the URL exceeds the 255-char user-attribute limit).
- **FS path vs. URL split — `FSAvatarStorageConfig`.** The `route` template is used for **both** the on-disk path (`root` + route) and the public URL (`baseurl` + route). Disk location and public URL are decoupled only through these two prefixes; editing one template affects both.

### Auth model (in `AvatarResource`)

- Read by user-id / username / direct file: **public**, no auth.
- `GET /avatar` (current-user read): authenticated via `checkUserAuthentication` — identity cookie first, then bearer token.
- `POST /avatar` (current-user upload) and all admin write endpoints (upload/delete by user-id or username): **bearer-token-only** via `checkBearerAuthentication` — deliberately does **not** fall back to the identity cookie, since cookies are sent automatically by browsers and are vulnerable to CSRF on state-changing requests. Admin endpoints additionally require `checkAdminAuthentication` **and** `AdminPermissionEvaluator.users().canManage()`.

## Conventions & gotchas

- **JAX-RS resource classes need a public no-arg constructor** (`AvatarResource`, `FSAvatarResource`) — the comment "to fix Unsatisfied dependency problem on quarkus" is load-bearing; RESTEasy/Quarkus instantiates them. Keep it.
- `beans.xml` excludes the whole `cn.isekai.keycloak.avatar.*` package from CDI scanning — these are Keycloak providers, not CDI beans.
- `md5()` in `ResUtils` is used only for id/ETag derivation, **not** security.
- Response helpers live in `ResUtils` (`responseJson`, `responseNotFound`, `responseBadRequest`, etc.). JSON error bodies carry the **real** HTTP status code (not a fixed 200) plus `error`/`errormsg`. Use these helpers for new endpoints rather than hand-building `Response`.
- Available sizes are the fixed `ConfigService.sizeList` map (`xs`..`xxl`); unknown sizes fall back to `defaultSize`.

## Adding a new storage backend (e.g. S3/MinIO)

This is the intended main extension path (note the commented-out MinIO dependency in `pom.xml`):

1. Implement `AvatarStorageProvider` — extend `AvatarStorageProviderAbstract` to reuse the crop/resize pipeline, and only implement the raw per-size `saveAvatarImage` / `loadAvatarImage` / URL methods.
2. Add a factory implementing `AvatarStorageProviderFactory` with a unique `getId()`.
3. Register the factory in `META-INF/services/cn.isekai.keycloak.avatar.storage.AvatarStorageProviderFactory`.
4. Select it at runtime via `spi-avatar-provider-config-storage-service=<your-id>`.
