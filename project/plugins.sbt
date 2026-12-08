// Scala EE WebSocket (docs/ARCHITECTURE.md 4): projectMatrix rows for the JVM and Scala.js, the versions the siblings
// build with on sbt 2.1.
// Scala EE Reflection's plug-in, the family's 1.0.1: the annotation classes and the endpoints that carry them are
// described (docs/ARCHITECTURE.md 5.1). From the local Ivy repository until the family is on Maven Central.
addSbtPlugin("com.anjunar"  % "sbt-scala-ee-reflection" % "1.0.1")
addSbtPlugin("org.scala-js" % "sbt-scalajs"             % "1.23.0")
// Scala EE CDI's plug-in, for the test program whose endpoints are CDI beans (websocket-cdi-tests) only; no published
// module enables it.
addSbtPlugin("com.anjunar" % "sbt-scala-ee-cdi" % "1.0.0")
// Signing for Maven Central, as in the siblings. The keys stay with the owner; nothing in this build signs or publishes
// on its own.
addSbtPlugin("com.github.sbt" % "sbt-pgp" % "2.4.0")
// MiMa's plug-in resolves the published release the API is compared with (project/ApiCheck.scala).
addSbtPlugin("com.typesafe" % "sbt-mima-plugin" % "1.2.1")
