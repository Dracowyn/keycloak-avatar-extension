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
- Tests under `src/test/java` use JUnit Jupiter (`org.junit.jupiter:junit-jupiter`, currently 6.x) through Surefire. `mvn test` covers pure image/config logic, real filesystem operations, and real Hibernate/H2 transactions for upload conflicts, rollback, migration and lifecycle cleanup. Host Keycloak session/model boundaries use hand-written adapters; H2 and Jersey response runtime dependencies are test-only. There is no permanent live-Keycloak E2E suite; an isolated Keycloak 26.7.0 upgrade smoke was exercised for the 1.5.0 cutover.
- Do not reintroduce Lombok — write plain getters/setters to match the existing style.

## Architecture: everything is a Keycloak SPI

The extension registers providers through `src/main/resources/META-INF/services/`. To understand how a request is wired, start from the service files — each names the factory Keycloak loads. There are two **custom** SPIs defined by this plugin plus three **standard** Keycloak extension points implemented:

**Custom SPIs** (declared in `META-INF/services/org.keycloak.provider.Spi`):

- **`avatar-provider`** → `ConfigService` (in `spi/`). A singleton validated config holder and JVM-wide upload semaphore. `ConfigServiceProviderFactoryImpl` (id `config`) initializes it once and registers `AvatarLifecycle` provider-event hooks. Fetch it with `session.getProvider(ConfigService.class)`. It resolves the default backend and owns `toExternalUrl()`.
- **`avatar-storage`** (internal) → `AvatarStorageProvider` (in `storage/`). The pluggable storage backend. Only implementation today is `FSAvatarStorageProviderFactory` (id `file`, filesystem). This is the primary extension point.

**Standard Keycloak SPIs implemented:**

- `AvatarResourceProviderFactory` — a `RealmResourceProvider` (id `avatar`) that mounts the REST API under `/realms/{realm}/avatar`. Its `getResource()` returns `AvatarResource`, the JAX-RS resource class holding all endpoints.
- `UserAvatarJpaEntityProviderFactory` — a `JpaEntityProvider` that registers `UserAvatarEntity` (table `USER_AVATAR`) and points Keycloak at the Liquibase changelog `META-INF/changelog/user-avatar-changelog.xml` for schema creation. Schema changes go through new Liquibase changesets, not manual DDL.
- `AvatarMapper` — an OIDC `ProtocolMapper` (`oidc-avatar-mapper`) that writes `picture` and `picture_set` claims into tokens.

### Configuration model

Config is passed by Keycloak as SPI scopes, keyed by `spi-<spi-name>-<provider-id>-<key>`:

- `spi-avatar-provider-config-*` → `ConfigService` (e.g. `defaultSize`, `alwaysRedirect`, `publicBaseUrl`, `maxAge`, `storageService`, `allowedWriteClients`)
- `spi-avatar-storage-file-*` → `FSAvatarStorageConfig` (e.g. `root`, `route`, `baseurl`, `default-avatar`)

Full key/default tables are in [README.md](README.md#配置) — consult it rather than duplicating here.

### Key cross-cutting flows (require reading several files)

- **URL building — `ConfigService.toExternalUrl()`.** Storage providers return *relative* paths or raw URLs; this method is the single choke point that turns them into the absolute URL returned to clients. If `publicBaseUrl` (alias `cdnUrl`) is set it takes precedence; otherwise the current Keycloak request base URI is used. REST JSON, direct-file, and OIDC claim URLs all pass through it — change URL behavior here, not in each caller.
- **Immutable avatar generations — `AvatarService`.** A new UUID avatarId is allocated for each upload. `USER_AVATAR` is authoritative; attributes are projections only. All sizes are written before the managed row is updated/flushed with `@Version`. Rollback removes only the new generation; successful commit retires the previous generation. Never restore stable-path overwrite or blind `merge()` updates.
- **Storage routing & fallback.** REST and OIDC share `AvatarService`, route to the row's recorded provider, and apply `toExternalUrl()` to fallback URLs. Canonical content endpoints query the active realm/avatar record and return 503 rather than recursively redirecting if the provider is missing. OIDC only resolves metadata/URLs, never filesystem existence.
- **Upload pipeline.** `AvatarResource` → `AvatarService` admission/transaction coordination → `AvatarImageProcessor.read` bounded bytes and dimension/pixel checks, decode once → crop once and produce six PNG sizes → atomic no-overwrite storage writes → persist pointer and user attribute projections. The caller owns input streams; HTTP serving closes returned streams.
- **FS layout — `FSAvatarStorageConfig`.** New content lives at `root/.avatar-versions/{realmId}/avatar/{avatarId}/avatar-{size}.png`; public URLs use the current realm name. `route` is migration-only; default assets remain configurable. The reserved namespace prevents legacy realm-name paths aliasing new realm-ID paths. Hard-link publication requires supported, trusted filesystem directories.
- **Migration/lifecycle — `AvatarLifecycle`.** PostMigrationEvent migrates legacy rows/files under a pessimistic row lock, confirming realm ownership with scoped username lookup as well as ID. Copies survive rollback; sources are removed only after commit. User/realm removal schedules postcommit file cleanup. Startup reaps unreferenced versions older than 24 hours for existing realms, skipping backends with unresolved legacy records. No background timer; see README for operational cleanup limits and stop-all-nodes upgrade procedure.

### Auth model (in `AvatarResource`)

- Read by user-id / username / direct file: **public**, no auth.
- `GET /avatar` (current-user read): identity cookie first, then bearer token. All outcomes use private/no-store/no-cache and Vary Cookie, Authorization.
- Current-user upload and admin upload/delete are bearer-token-only. Current-user upload additionally requires the token's `azp` to be in `allowedWriteClients` (default `account-console`); audience/role checks cannot distinguish clients because new full-scope clients also get `aud=account` + `manage-account`. Admin endpoints are not subject to that list. Admin endpoints additionally require `AdminAuth` and `AdminPermissionEvaluator.users().canManage()`; never use ambient cookies for writes.

## Conventions & gotchas

- **`AvatarResource` needs a public no-arg constructor** for RESTEasy/Quarkus discovery. The old `FSAvatarResource` subresource was removed; direct/default content is served through the main resource.
- `beans.xml` excludes the whole `cn.isekai.keycloak.avatar.*` package from CDI scanning — these are Keycloak providers, not CDI beans.
- Response helpers live in `ResUtils` (`responseJson`, `responseNotFound`, `responseBadRequest`, etc.). JSON error bodies carry the **real** HTTP status code (not a fixed 200) plus `error`/`errormsg`. Use these helpers for new endpoints rather than hand-building `Response`.
- Available sizes are the fixed `ConfigService.sizeList` map (`xs`..`xxl`); unknown sizes fall back to `defaultSize`.

## Adding a new storage backend (e.g. S3/MinIO)

This is the intended main extension path (note the commented-out MinIO dependency in `pom.xml`):

1. Implement `AvatarStorageProvider` using the `AvatarLocation` contract: atomic no-overwrite generation writes, caller-owned input streams, pure URL construction, idempotent deletion, migration and orphan cleanup. Image processing and transactions are centralized in `AvatarImageProcessor` / `AvatarService`; there is no storage abstract base or HTTP resource hook.
2. Add a factory implementing `AvatarStorageProviderFactory` with a unique `getId()`.
3. Register the factory in `META-INF/services/cn.isekai.keycloak.avatar.storage.AvatarStorageProviderFactory`.
4. Select it at runtime via `spi-avatar-provider-config-storage-service=<your-id>`.
