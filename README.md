# Scala EE WebSocket

WebSocket endpoints (RFC 6455) for Scala 3 on Scala EE Servlet. An endpoint is an annotated class, as in Jakarta
WebSocket, with the annotations' names kept: `@ServerEndpoint`, `@OnOpen`, `@OnMessage`, `@OnClose`, `@OnError`,
`@PathParam`, and `ServerEndpointConfig.Configurator` for the handshake. The same class runs on the JVM, in a GraalVM
native image and on Node.js; it is read through Scala EE Reflection, without reflection at run time.

WebSocket is a member of the [Scala EE family](https://docs.anjunar.com/en/start/family), Jakarta EE's concepts in
Scala 3, where it stands in for Jakarta WebSocket's server endpoints as Undertow's `undertow-websockets-jsr` serves
them.

**Documentation: [docs.anjunar.com/en/guides/websocket](https://docs.anjunar.com/en/guides/websocket)**

## Adding it to a build

```scala
// project/plugins.sbt
addSbtPlugin("com.anjunar" % "sbt-scala-ee-reflection" % "1.0.1")

// build.sbt
lazy val app = project
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    reflectionScope := ReflectionScope.Annotated, // the endpoints, and the configurators they name (@reflect)
    libraryDependencies += "com.anjunar" %% "scala-ee-websocket" % "1.1.0-SNAPSHOT"
  )
```

`scala-ee-websocket` brings the API and Scala EE Servlet. It needs sbt 2.1 and Scala 3.9.0 or later; the family is
built and checked on JDK 25.

WebSocket has no release yet, so nothing of it is on Maven Central; its first release is the family's 1.1, after
Servlet 1.1, whose upgrade seam it runs on. The branch `master` builds 1.1.0-SNAPSHOT: `sbt publishAllLocal` puts it
into the local Ivy repository, here and in Scala EE Servlet's repository.

## A first example

```scala
import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.websocket.*
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

@ServerEndpoint("/rooms/{room}")
class RoomSocket:                                   // one instance per connection
  @OnOpen
  def open(session: Session, @PathParam("room") room: String): Unit =
    session.sendText(s"welcome to $room")

  @OnMessage
  def message(text: String, session: Session): Unit =
    session.sendText(s"echo $text")

  @OnClose
  def closed(reason: CloseReason): Unit = ()

val info = Servlets.deployment.setContextPath("/")
WebSocketDeploymentInfo().addEndpoint(Reflection.of[RoomSocket]).install(info) // every problem of the endpoints at once

val manager = Servlets.newContainer().addDeployment(info)
manager.deploy()
HttpServer.builder.addHttpListener(8080, "127.0.0.1").setHandler(manager.start()).build().start()
```

A client of `ws://127.0.0.1:8080/rooms/kitchen` receives `welcome to kitchen`, and `echo tea?` after it sent `tea?`.
A `ServerEndpointConfig.Configurator` sees each handshake, its headers, its HTTP session and its caller, before the
connection opens. With Scala EE Servlet's CDI integration, endpoints and configurators are CDI beans.

Left out, because the application it is built for does not use it: a client, binary messages in the API,
subprotocols and extensions, encoders and decoders, partial messages, programmatic endpoints. The architecture's
section 1 says what happens instead.

## Modules

| Artifact | Contents |
|---|---|
| `scala-ee-websocket-api` | the annotations, `Session`, `CloseReason`, the handshake hook |
| `scala-ee-websocket` | the protocol and the deployment on Scala EE Servlet |

Both are built for the JVM and Scala.js.

## Documentation

The family's documentation is one site, [docs.anjunar.com](https://docs.anjunar.com/en). It describes the 1.1 line.

* [WebSocket guide](https://docs.anjunar.com/en/guides/websocket): an endpoint, the handshake, the deployment and its
  limits, testing, recipes.
* Reference: [annotations](https://docs.anjunar.com/en/reference/annotations),
  [diagnostic codes](https://docs.anjunar.com/en/reference/diagnostics),
  [modules](https://docs.anjunar.com/en/reference/modules).

In this repository:

| Document | For |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | the design, the protocol's rules and limits, what is left out and why |
| [`docs/evidence/`](docs/evidence) | the browser check (Chromium, Firefox, WebKit) and Autobahn's fuzzing client on the JVM, in a native image and on Node.js |
| [Changelog](CHANGELOG.md), [release](docs/release.md) | what each release brings; the owner's steps to publish |

## Building from source

sbt 2.1, Scala 3.9.0, JDK 25, Node.js 26 for Scala.js. Scala EE Servlet comes as 1.1.0-SNAPSHOT from the local Ivy
repository (`sbt publishAllLocal` in its repository), Reflection and CDI from Maven Central.

```text
sbt websocketTests/test websocketTestsJS/test         # unit tests and the container's, on the JVM and Node.js
sbt websocketCdiTests/test websocketCdiTestsJS/test   # endpoints as CDI beans
sbt apiCheck                                          # MiMa and TASTy-MiMa
sbt websocketTests/testServerClasspath websocketTestsJS/fastLinkJS
pwsh -File websocket-tests/run-e2e.ps1 -Wstest <wstest>   # browsers and Autobahn over sockets
```

The browser check takes Playwright from Scala EE UI's checkout next to this one (or `PLAYWRIGHT_DIR`); Autobahn's
`wstest` needs Python 2.7.

## Licence

MIT ([LICENSE](LICENSE)).
