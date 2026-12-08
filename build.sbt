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
  .jvmPlatform(scalaVersions = Seq(scalaV))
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
  .jvmPlatform(scalaVersions = Seq(scalaV))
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
    reflectionScope     := ReflectionScope.Annotated,
    libraryDependencies ++= Seq(
      "com.anjunar"   %% "scala-ee-servlet-testkit" % servletV,
      "org.scalameta" %% "munit"                    % munitV % Test
    )
  )
  .jvmPlatform(scalaVersions = Seq(scalaV), settings = Seq(run / fork := true, run / javaOptions += "-Dstdout.encoding=UTF-8"))
  .jsPlatform(scalaVersions = Seq(scalaV), settings = nodeLinking)

// The published artifacts (docs/release.md): the API and the implementation, for the JVM and Scala.js.
lazy val publishedProjects = Seq("websocketApi", "websocketApiJS", "websocket", "websocketJS")

lazy val root = project
  .in(file("."))
  .aggregate((websocketApi.projectRefs ++ websocket.projectRefs ++ websocketTests.projectRefs)*)
  .settings(
    name := "scala-ee-websocket-root",
    notPublished,
    addCommandAlias("publishAllLocal", publishedProjects.map(_ + "/publishLocal").mkString(";", ";", "")),
    addCommandAlias("publishAllSigned", publishedProjects.map(_ + "/publishSigned").mkString(";", ";", ""))
  )
