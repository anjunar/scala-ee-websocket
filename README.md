# Scala EE WebSocket

WebSocket endpoints (RFC 6455) for Scala 3 on Scala EE Servlet, the Scala EE family's successor of Jakarta WebSocket
and Undertow's `undertow-websockets-jsr`. The same annotated endpoint runs on the JVM and on Node.js; it is read through
Scala EE Reflection, without reflection at run time.

```scala
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.websocket.*
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

@ServerEndpoint("/rooms/{room}")
class RoomSocket:
  @OnOpen
  def open(session: Session, @PathParam("room") room: String): Unit = ()

  @OnMessage(maxMessageSize = 16384L)
  def message(text: String, session: Session): Unit =
    session.sendText(s"echo $text")

  @OnClose
  def closed(reason: CloseReason): Unit = ()

  @OnError
  def failed(error: Throwable): Unit = ()

val info = Servlets.deployment.setContextPath("/")
WebSocketDeploymentInfo().addEndpoint(Reflection.of[RoomSocket]).install(info)
```

A handshake hook sees the headers, the HTTP session and the principal, and puts what the endpoint needs into the
connection's user properties:

```scala
import com.anjunar.scalaee.reflection.annotation.reflect

@reflect   // described although only an annotation's argument names it (reflectionScope := Annotated)
class Admission extends ServerEndpointConfig.Configurator:
  override def modifyHandshake(config: ServerEndpointConfig, request: HandshakeRequest, response: HandshakeResponse): Unit =
    request.httpSession.flatMap(_.getAttribute("user")).foreach(user => config.userProperties.update("user", user))

@ServerEndpoint(value = "/play", configurator = classOf[Admission])
class PlaySocket: …
```

With Scala EE Servlet's CDI integration installed, endpoints and configurators are CDI beans.

**Status.** Items A-W1 to A-W3 of the Anjunar stack plan are built (draft 0.2 of the design,
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)): the endpoint API, the protocol (frames, fragments, pings, the closing
handshake, fail-fast UTF-8 validation, limits and time-outs) on Scala EE Servlet 1.1's upgrade seam, the endpoint model
with deployment problems WS101 to WS107, the handshake filter, endpoints as CDI beans. 106 tests pass on the JVM and
Node.js. Over sockets, Chromium, Firefox and WebKit pass the browser check, and Autobahn's fuzzing client finds 242 of
245 cases OK and 3 informational, none failed, on the JVM, in a GraalVM native image without metadata and on Node.js
(`docs/evidence/`). Nothing is published; the first release is the family's 1.1, after Servlet 1.1.

**What it leaves out**, because the application it is built for does not use it: a client, binary messages in the API,
subprotocols and extensions, encoders and decoders, partial messages, programmatic endpoints. The design's section 1
says what happens instead.

## Modules

| Artifact | Platforms | Depends on |
|---|---|---|
| `scala-ee-websocket-api` | JVM, Scala.js | `scala-ee-servlet-api`, Scala EE Reflection's API |
| `scala-ee-websocket` | JVM, Scala.js | the API, `scala-ee-servlet` |

## Building

sbt 2.1, Scala 3.9.0, JDK 25, Node.js 26 for Scala.js. The siblings come from the local Ivy repository until the family
is on Maven Central: Scala EE Reflection 1.0.1, Scala EE Servlet.

```text
sbt websocketTests/test websocketTestsJS/test         # unit tests and the container's, on the JVM and Node.js
sbt websocketCdiTests/test websocketCdiTestsJS/test   # endpoints as CDI beans
sbt apiCheck                                          # MiMa and TASTy-MiMa: the published modules against themselves and SCALA_EE_API_BASELINE
sbt publishAllLocal                                   # the four published artifacts into the local Ivy repository (docs/release.md)
sbt websocketTests/testServerClasspath websocketTestsJS/fastLinkJS
pwsh -File websocket-tests/run-e2e.ps1 -Wstest <wstest>   # browsers and Autobahn over sockets (docs/ARCHITECTURE.md 8)
```

The browser check takes Playwright from Scala EE UI's checkout next to this one (or `PLAYWRIGHT_DIR`); Autobahn's
`wstest` needs Python 2.7 (AutobahnTestSuite has no Python 3 version).

## Licence

MIT, see [LICENSE](LICENSE).
