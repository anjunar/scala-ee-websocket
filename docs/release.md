# Releasing Scala EE WebSocket

For the owner: the steps that publish a release to Maven Central. They follow Scala EE Servlet's (`docs/release.md`
there), which follow JSON Mapper's, Reflection's and the owner's other repositories under `com.anjunar`. Nothing in the
build publishes by itself, and nothing here runs without the owner's credentials and key. No session signs, uploads,
tags or pushes.

This repository is new for the family's 1.1 (the owner's decision of 2026-12-08, `ANJUNAR-STACK-PLAN.md` Q-AS2): its
first release is `1.1.0`, published together with the siblings' 1.1 and after Scala EE Servlet 1.1, whose upgrade
seam it needs.

## 1. What the releases contain

**1.2** adds the live models (`docs/ARCHITECTURE.md` 12): two artifacts, `scala-ee-websocket-live` and
`scala-ee-websocket-live-server`, on the JSON Mapper and Property 1.1. Nothing changed in the two of 1.1. **1.1:**

Items A-W1 to A-W3 of the Anjunar stack plan (`docs/ARCHITECTURE.md`): the endpoint API, RFC 6455 on Scala EE
Servlet's upgrade seam for the JVM and Node.js, the endpoint model with deployment problems WS101 to WS107, the
handshake filter, and the tests: unit tests on both platforms, the container end to end, a browser, and Autobahn's
fuzzing client for text frames and closing.

## 2. What the build has

| Item | Where |
|---|---|
| One version for every published artifact: a snapshot between releases; a release commit sets the release version and is tagged `v<version>`, the commit after it the next snapshot | `version.sbt` |
| The published artifacts, each for the JVM and Scala.js: `scala-ee-websocket-api`, `scala-ee-websocket`, and since 1.2 `scala-ee-websocket-live` and `scala-ee-websocket-live-server`, which have no release to compare with until then (`newModuleSettings`). The tests and test servers and the API check's tool are not published | `publishedProjects` in `build.sbt` |
| One command for all of them | `publishAllLocal` (into the local Ivy repository) and `publishAllSigned` (signed, into `target/sona-staging`) |
| POM metadata: description, home page, SCM (`https://github.com/anjunar/scala-ee-websocket`), developer (`anjunar`, no e-mail address), licence MIT, `versionScheme := "early-semver"`, no repositories | `build.sbt`, `ThisBuild / ...` |
| The licence: MIT, the owner's choice for every member of the family (2026-12-05). No code of Undertow or of a Jakarta WebSocket implementation is in the published modules: the API follows Jakarta WebSocket's concepts and names, not its sources | `LICENSE`, `ThisBuild / licenses` |
| Signing: `sbt-pgp` 2.4.0 with the GnuPG of `GPG_COMMAND`, else `C:/Program Files/GnuPG/bin/gpg.exe`, else `gpg` | `project/plugins.sbt`, `build.sbt` |
| Staging: `publishTo` is sbt's `localStaging` (`target/sona-staging`) for releases, Central's snapshot repository for snapshots | `build.sbt` |
| The upload: zips `target/sona-staging`, uploads it to the Central Portal API, waits for its state; refuses snapshots and a checkout other than the clean tag `v<version>` | `scripts/publish-central.ps1`, Servlet's |
| The API check against a release: `SCALA_EE_API_BASELINE=<release>` makes `apiCheck` compare the JVM rows of the modules that it has with it | `project/ApiCheck.scala`, `api-check/exclusions.txt` |

What the owner already has for the siblings serves here as well: the verified namespace `com.anjunar` in the Central
Portal, the Portal user token (`SONATYPE_CENTRAL_USERNAME` and `SONATYPE_CENTRAL_PASSWORD`, or
`~/.sbt/sonatype_central_credentials`; never committed, the repository is public) and the GPG key. The repository on
GitHub, `anjunar/scala-ee-websocket`, exists since 2026-12-08 (public, `master`).

## 3. Before the release

1. Scala EE Reflection 1.0.1 and Scala EE Servlet 1.1.0 on Maven Central; `servletV` in `build.sbt` set to `1.1.0`
   instead of the snapshot, the Reflection plug-in in `project/plugins.sbt` on `1.0.1`.
2. The checks green: `websocketTests/test`, `websocketTestsJS/test`, `websocketLiveTests/test`, `websocketLiveTestsJS/test`, `websocketCdiTests/test`,
   `websocketCdiTestsJS/test`, `reflectionCheck`, `apiCheck`, and `websocket-tests/run-e2e.ps1` with the three engines (the browsers and
   Autobahn; `docs/ARCHITECTURE.md` 8).

## 4. Releasing 1.1.0

**The release commit**, on `master`, when the owner asks for it:

1. `version.sbt`: `ThisBuild / version := "1.1.0"`; `CHANGELOG.md`'s heading `1.1.0` with the date.
2. Commit as "Release 1.1.0" and tag that commit `v1.1.0` (annotated).
3. The next commit sets `version.sbt` to the next snapshot (`1.1.1-SNAPSHOT` or `1.2.0-SNAPSHOT`); from then on
   `apiCheck` runs with `SCALA_EE_API_BASELINE=1.1.0`.

**Publishing** (the owner), from PowerShell and a clean checkout of the tag:

```powershell
git checkout v1.1.0
```

```powershell
sbt --server -batch "clean; publishAllSigned"
```

Inspect `target/sona-staging` (every artifact with `.jar`, `-sources.jar`, `-javadoc.jar`, `.pom` and an `.asc` per
file; the POM with licence, SCM and developer; four artifacts, two modules for two platforms), then

```powershell
pwsh -File scripts/publish-central.ps1 -SkipPublishSigned -PublishingType USER_MANAGED
```

and publish the deployment in the Portal's web interface. Central may stay in PUBLISHING longer than the script polls;
a timeout is not a failed release, so check the deployment's state and never upload twice.

## 1.1.0, released on 2026-12-13

The twelve members of the family were published together, on the owner's word: in a release clone the branch `1.1.x`,
the release commit and the tag `v1.1.0`, the signed bundle from that tag, the upload as `USER_MANAGED`, and the Portal's
release of each member after the ones it depends on. Every sibling and plug-in is named at 1.1.0. `1.1.x` goes on as
1.1.1-SNAPSHOT and `master` as 1.2.0-SNAPSHOT, both on the siblings' releases from Maven Central; the API is compared with 1.1.0 from here on.
