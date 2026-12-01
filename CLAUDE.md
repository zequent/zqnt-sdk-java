# zqnt-sdk-java

The Java Edge SDK and Client SDK, one Maven reactor released under one version. Both build on the
public contracts `com.zqnt:zqnt-api` (repo zqnt-api). Consumers: the DJI adapter and core services
(edge), customer applications and core (client). Cross-repo rules (branches, PR titles, contract
order, pins) are in the platform tree's `CLAUDE.md`; this file covers this repo only.

## Modules

- `edge/` → `com.zqnt:zqnt-sdk-java-edge` (`com.zqnt.sdk.edge`): `adapter/` (the
  `EdgeAdapterService` base, capability registry, `CommandSchemas`, gRPC server), `connector/`,
  `livedata/`, `missionautonomy/` (platform clients), `node/` (local Edge Node attach), `auth/`,
  `tls/` (`ZQNT_INTERNAL_TLS`), `conformance/` (checks an adapter's published capabilities)
- `client/` → `com.zqnt:zqnt-sdk-java-client` (`com.zqnt.sdk.client`): `ZequentClient` plus one
  package per platform area (`commands/`, `connector/`, `missionautonomy/`, `livestreams/`,
  `simulation/`, `telemetry/`), `grpc/` (channels, credentials). `client/MIGRATION.md`: 2.x → 3.0.
- `scripts/licence-gate.sh` — dependency licence check against `licences/policy.yaml`, writes
  `THIRD_PARTY.md`.

## Commands

```bash
export JAVA_HOME=~/.sdkman/candidates/java/current   # JDK 25 works for everyday builds (release 21)
mvn -o verify                                        # both modules, 238 tests, ~45 s
mvn -o -pl client test -Dtest=ZequentClientTest      # one class (#method for one test)
mvn -o -pl edge verify                               # one module
JAVA_HOME=~/.sdkman/candidates/java/21.0.2-open mvn -Prelease verify   # as CI: JDK 21 + ProGuard
scripts/licence-gate.sh                              # after a dependency change; commit THIRD_PARTY.md
```

No formatter or linter is configured; match the surrounding style (Lombok is used). Tests are plain
JUnit with in-process gRPC servers, no Docker. The `*IntegrationTest` classes need a running platform
and only run with `-Dintegration.tests.enabled=true` (plus their `-D` asset/mission properties).
A cold `~/.m2` needs a `settings.xml` with a GitHub Packages token (zqnt-api is published there).

## Traps

- **Published jars are ProGuard-processed** (`-Prelease`, enforced JDK 21). ProGuard keeps public
  API names but renames private classes; the Jandex index is built before ProGuard, so every class
  it names must keep its name (rules in `edge/proguard-rules.pro`, `client/proguard-rules.pro`).
  A plain `mvn verify` does not run ProGuard — run `-Prelease` when touching CDI beans, interceptors
  or anything loaded by name, and test consumers against the published preview jar.
- **Public API.** Both artifacts are customer-facing: a removed or renamed public method is a
  breaking change (`feat!:`). Contract types come from zqnt-api; change those there first.
- Omitted coordinates arrive as NaN, not 0; `go_to` altitude is relative to the takeoff point.
- Never `mvn install` from a git worktree: it overwrites the shared `~/.m2` snapshots that local
  core services and adapters resolve.

## CI (`.github/workflows/`)

- `ci.yml` on PRs (Markdown-only changes skip it) and pushes to `main` / `feature/r*-sprint*`:
  `mvn clean verify -Prelease` on JDK 21, licence gate (`licence-gate.sh --check`), gitleaks. A PR
  then publishes preview jars `<version>-PR<n>-<sha>-SNAPSHOT` to GitHub Packages, which consumers
  may pin while the PR is in review.
- `pr-title.yml` enforces the changelog prefix on the PR title.
- `release.yml` publishes `X.Y.Z` on a `vX.Y.Z` tag (cut by the maintainer); `hotfix.yml` for
  hotfix releases.
