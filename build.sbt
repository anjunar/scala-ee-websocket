// Scala EE WebSocket: root build (docs/ARCHITECTURE.md 4).
//
// Layout
//   websocket-api    scala-ee-websocket-api (5): the endpoint API, after Jakarta WebSocket's annotated endpoints: the
//                    annotations, Session, CloseReason, the handshake's configurator. JVM and Scala.js.
//   websocket        scala-ee-websocket (6, 7): RFC 6455 (frames, masking, fragmentation, ping and pong, the closing
//                    handshake, UTF-8) on Scala EE Servlet's upgrade seam, the handshake as a filter, the endpoints'
//                    model from Scala EE Reflection's descriptors. JVM and Scala.js (Node.js).
//   websocket-tests  the unit tests (MUnit, JVM and Node.js) and the test servers: the echo server Autobahn's fuzzing
//                    client talks to, the browser check's server (8). Not published.
//   websocket-cdi-tests  endpoints and configurators as CDI beans, through Scala EE Servlet's CDI integration (5.5).
//                    Not published.
//   api-check        the API check's tool and its fixtures (project/ApiCheck.scala). Not published.
//
// Checks
//   websocketTests/test, websocketTestsJS/test   the unit tests (8)
//   apiCheck           MiMa and TASTy-MiMa on the published modules (project/ApiCheck.scala, api-check/exclusions.txt);
//                      SCALA_EE_API_BASELINE names the published release to compare with (none before 1.1)
//
// Release (docs/release.md): the version is in version.sbt; `publishAllLocal` publishes the published rows to the local
// Ivy repository, `publishAllSigned` stages them signed for Maven Central, which only the owner runs.

import com.jsuereth.sbtpgp.PgpKeys.gpgCommand
import org.scalajs.linker.interface.ModuleKind

lazy val scalaV = "3.9.0"

ThisBuild / organization         := "com.anjunar"
ThisBuild / organizationName     := "Anjunar"
ThisBuild / organizationHomepage := Some(uri("https://github.com/anjunar"))
// The metadata of the published POMs, as in the siblings: the repository's address on GitHub, its author, and the
// licence of the file LICENSE, MIT, the owner's choice for every member of the family (2026-12-05). No e-mail address is
// published.
ThisBuild / description   := "Scala EE WebSocket: RFC 6455 endpoints for Scala 3 on Scala EE Servlet, on the JVM and on Node.js."
ThisBuild / homepage      := Some(uri("https://github.com/anjunar/scala-ee-websocket"))
ThisBuild / scmInfo       := Some(ScmInfo(uri("https://github.com/anjunar/scala-ee-websocket"), "scm:git:https://github.com/anjunar/scala-ee-websocket.git"))
ThisBuild / developers    := List(Developer("anjunar", "Patrick Bittner", "", uri("https://github.com/anjunar")))
ThisBuild / licenses      := List(License.MIT)
// Maven Central as in the siblings: a release's `publishSigned` stages into target/sona-staging; the owner uploads the
// bundle with scripts/publish-central.ps1. Nothing here runs without the owner.
ThisBuild / pomIncludeRepository := { _ => false }
ThisBuild / publishMavenStyle    := true
ThisBuild / publishTo := {
  if (isSnapshot.value) Some("central-snapshots" at "https://central.sonatype.com/repository/maven-snapshots/")
  else localStaging.value
}
// Signing with the owner's GnuPG: GPG_COMMAND, else the Windows default installation, else gpg on the PATH.
Global / gpgCommand := {
  val windowsDefault = file("C:/Program Files/GnuPG/bin/gpg.exe")
  sys.env.get("GPG_COMMAND")
    .orElse(if (windowsDefault.exists()) Some(windowsDefault.getAbsolutePath) else None)
    .getOrElse("gpg")
}
ThisBuild / versionScheme := Some("early-semver")
ThisBuild / scalaVersion  := scalaV
ThisBuild / scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked")

lazy val notPublished = Seq(publish / skip := true)

// The published modules' JVM rows are compared with the release SCALA_EE_API_BASELINE names (MiMa's plug-in resolves
// it; `apiCheck` runs MiMa and TASTy-MiMa on it), as in the siblings. No release exists before 1.1. Only on the Scala
// version releases are built with: another compiler writes other generic signatures.
ThisBuild / mimaFailOnNoPrevious := false
lazy val apiBaselineSettings = Seq(
  mimaPreviousArtifacts := ApiCheck.releaseFor(scalaVersion.value).map(v => organization.value %% moduleName.value % v).toSet
)

/** Node.js on the JavaScript backend: CommonJS, so that Scala EE Servlet's `@JSImport("node:http")` links. */
lazy val nodeLinking = Seq(scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule)))

// Scala EE Servlet: 1.0.0 from the local Ivy repository until its 1.1 brings the upgrade seam of A-S5 (F-AS10:
// writes that report completion, reads that report errors, an idle time-out, a shutdown hook); then 1.1.0-SNAPSHOT.
lazy val servletV = "1.0.0"
lazy val cdiV     = "1.0.0"
lazy val munitV   = "1.2.0"

/** The endpoint API (5). Its annotation classes carry `@reflect`, so that Reflection describes them and the endpoint
  * classes that carry them (`Annotated` scope).
  */
lazy val websocketApi = projectMatrix
  .in(file("websocket-api"))
  .withId("websocketApi")
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name                := "scala-ee-websocket-api",
    reflectionScope     := ReflectionScope.Annotated,
    libraryDependencies += "com.anjunar" %% "scala-ee-servlet-api" % servletV
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = apiBaselineSettings)
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

/** The protocol and the container integration (6, 7). */
lazy val websocket = projectMatrix
  .in(file("websocket"))
  .withId("websocket")
  .dependsOn(websocketApi)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name                := "scala-ee-websocket",
    reflectionScope     := ReflectionScope.Annotated,
    libraryDependencies += "com.anjunar" %% "scala-ee-servlet" % servletV,
    // The adapter to Servlet's upgrade seam: the real one on 1.1, a placeholder that refuses handshakes on 1.0.
    Compile / unmanagedSourceDirectories += (ThisBuild / baseDirectory).value / "websocket" / "src" / "main" /
      (if (servletV.startsWith("1.0")) "scala-servlet-1.0" else "scala-servlet-1.1")
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = apiBaselineSettings)
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

/** The unit tests and the test servers (8). Its endpoints carry the API's annotations, so it enables Reflection's
  * plug-in as an application does.
  */
lazy val websocketTests = projectMatrix
  .in(file("websocket-tests"))
  .withId("websocketTests")
  .dependsOn(websocket)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name                := "scala-ee-websocket-tests",
    notPublished,
    // The tests through the container need Servlet 1.1's upgrade seam.
    Test / unmanagedSourceDirectories ++= (if (servletV.startsWith("1.0")) Nil
      else Seq((ThisBuild / baseDirectory).value / "websocket-tests" / "src" / "test" / "scala-servlet-1.1")),
    reflectionScope     := ReflectionScope.Annotated,
    libraryDependencies ++= Seq(
      "com.anjunar"   %% "scala-ee-servlet-testkit" % servletV,
      "org.scalameta" %% "munit"                    % munitV % Test
    )
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = Seq(
    run / fork := true,
    run / javaOptions += "-Dstdout.encoding=UTF-8",
    Compile / mainClass := Some("com.anjunar.scalaee.websocket.tests.server.TestServer")
  ))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking ++ Seq(
    // The test server (websocket-tests/.../server/TestServer.scala) as the linked program's main.
    Compile / scalaJSUseMainModuleInitializer := true,
    Compile / mainClass := Some("com.anjunar.scalaee.websocket.tests.server.TestServer")
  ))

/** Endpoints and configurators as CDI beans (5.5): an application of Scala EE CDI's with Scala EE Servlet's CDI
  * integration, tested through the container on the in-memory engine, on the JVM and Node.js. Not published.
  */
lazy val websocketCdiTests = projectMatrix
  .in(file("websocket-cdi-tests"))
  .withId("websocketCdiTests")
  .dependsOn(websocket)
  .enablePlugins(ScalaEeCdiPlugin)
  .settings(
    name            := "scala-ee-websocket-cdi-tests",
    notPublished,
    reflectionScope := ReflectionScope.All,
    cdiApplication  := true,
    libraryDependencies ++= Seq(
      "com.anjunar"   %% "scala-ee-servlet-cdi"     % servletV,
      "com.anjunar"   %% "scala-ee-servlet-testkit" % servletV,
      "org.scalameta" %% "munit"                    % munitV % Test
    ),
    // The container on the compile class path, as Scala EE Servlet's CDI program has it: Scala.js links Compile's.
    libraryDependencies ~= (_.map(m => if (m.name == "scala-ee-cdi-runtime") m.withConfigurations(None) else m)),
    // The tests need Servlet 1.1's upgrade seam.
    Test / unmanagedSourceDirectories ++= (if (servletV.startsWith("1.0")) Nil
      else Seq((ThisBuild / baseDirectory).value / "websocket-cdi-tests" / "src" / "test" / "scala-servlet-1.1"))
  )
  .jvmPlatform(scalaVersions = Seq(scalaV))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

// The program that runs MiMa and TASTy-MiMa for `apiCheck` (project/ApiCheck.scala), in its own JVM, copied from Scala
// EE Servlet. TASTy-MiMa reads the TASTy of Scala 3.9 and 3.10 only with tasty-query 1.10.0, whose own TASTy needs Scala
// 3.10 to compile against, so the tool is built with 3.10.1. Not aggregated.
lazy val apiCheckTool = project
  .in(file("api-check/tool"))
  .settings(
    name         := "scala-ee-websocket-api-check",
    scalaVersion := "3.10.1",
    notPublished,
    libraryDependencies ++= Seq(
      "com.typesafe"  %% "mima-core"   % "1.2.1",
      "ch.epfl.scala" %% "tasty-mima"  % "1.4.1",
      "ch.epfl.scala" %% "tasty-query" % "1.10.0"
    )
  )

// The API check's self-test: two versions of one fixture, incompatible in both the class files and the TASTy.
lazy val apiFixtureV1 = project.in(file("api-check/fixtures/v1")).settings(name := "api-fixture-v1", notPublished)
lazy val apiFixtureV2 = project.in(file("api-check/fixtures/v2")).settings(name := "api-fixture-v2", notPublished)

// The published artifacts (docs/release.md): the API and the implementation, for the JVM and Scala.js.
lazy val publishedProjects = Seq("websocketApi", "websocketApiJS", "websocket", "websocketJS")

lazy val root = project
  .in(file("."))
  .aggregate((websocketApi.projectRefs ++ websocket.projectRefs ++ websocketTests.projectRefs ++ websocketCdiTests.projectRefs)*)
  .settings(
    name := "scala-ee-websocket-root",
    notPublished,
    addCommandAlias("publishAllLocal", publishedProjects.map(_ + "/publishLocal").mkString(";", ";", "")),
    addCommandAlias("publishAllSigned", publishedProjects.map(_ + "/publishSigned").mkString(";", ";", "")),
    // MiMa and TASTy-MiMa: the self-test, each published module against itself, against SCALA_EE_API_BASELINE.
    ApiCheck.apiCheck := Def.uncached {
      val conv = fileConverter.value
      val log  = streams.value.log
      def files(cp: Classpath): Seq[File] = cp.map(e => conv.toPath(e.data).toFile)
      val tool = files((apiCheckTool / Runtime / fullClasspath).value)
      val _    = (apiFixtureV1 / Compile / compile).value
      val __   = (apiFixtureV2 / Compile / compile).value
      val out  = (ThisBuild / baseDirectory).value / "target" / "api"
      // What is not API (the internal package, private[websocket] and the like): api-check/exclusions.txt. The fixture
      // is compared without it, so that the self-test sees every difference.
      val notApi   = ApiCheck.exclusions((ThisBuild / baseDirectory).value / "api-check" / "exclusions.txt")
      val selfTest = ApiCheck.compare(tool, "fixture", (apiFixtureV1 / Compile / classDirectory).value,
        (apiFixtureV2 / Compile / classDirectory).value, files((apiFixtureV1 / Compile / dependencyClasspath).value), Nil, out, log)
      val modules = Seq(
        ("websocket-api", (websocketApi.jvm(scalaV) / Compile / compile).value, (websocketApi.jvm(scalaV) / Compile / classDirectory).value,
          files((websocketApi.jvm(scalaV) / Compile / dependencyClasspath).value), (websocketApi.jvm(scalaV) / mimaPreviousClassfiles).value.values.toSeq),
        ("websocket", (websocket.jvm(scalaV) / Compile / compile).value, (websocket.jvm(scalaV) / Compile / classDirectory).value,
          files((websocket.jvm(scalaV) / Compile / dependencyClasspath).value), (websocket.jvm(scalaV) / mimaPreviousClassfiles).value.values.toSeq)
      )
      val same     = modules.map { case (n, _, dir, cp, _) => ApiCheck.compare(tool, s"$n-itself", dir, dir, cp, notApi, out, log) }
      // A released JAR without what Reflection's plug-in generates (ApiCheck.withoutGenerated).
      val released = modules.flatMap { case (n, _, dir, cp, prev) =>
        prev.map(f => ApiCheck.compare(tool, s"$n-release", ApiCheck.withoutGenerated(f, out / "baseline" / n), dir, cp, notApi, out, log))
      }
      ApiCheck.report(selfTest, same, released, notApi, scalaVersion.value, out, log)
    }
  )
