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

**Status.** Draft 0.1 of the design ([docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)); items A-W1 and A-W2 of the Anjunar
stack plan are written: the endpoint API, the protocol (frames, fragments, pings, the closing handshake, fail-fast
UTF-8 validation, limits and time-outs), the endpoint model with deployment problems WS101 to WS107, and the handshake
filter, with 35 unit tests on the JVM and Node.js. Handshakes need Scala EE Servlet 1.1's upgrade seam (its item A-S5);
until the build uses it, a placeholder refuses them. Then come the end-to-end tests: the container on both engines, a
browser, Autobahn's fuzzing client (A-W3). Nothing is published; the first release is the family's 1.1.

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
sbt websocketTests/test websocketTestsJS/test   # the unit tests on the JVM and Node.js
sbt apiCheck                                    # MiMa and TASTy-MiMa: the published modules against themselves and SCALA_EE_API_BASELINE
sbt publishAllLocal                             # the four published artifacts into the local Ivy repository (docs/release.md)
```

## Licence

MIT, see [LICENSE](LICENSE).
