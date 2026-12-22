# Scala EE WebSocket

WebSocket endpoints (RFC 6455) for Scala 3 on Scala EE Servlet. An endpoint is an annotated class, as in Jakarta
WebSocket, with the annotations' names kept: `@ServerEndpoint`, `@OnOpen`, `@OnMessage`, `@OnClose`, `@OnError`,
`@PathParam`, and `ServerEndpointConfig.Configurator` for the handshake. The same class runs on the JVM, in a GraalVM
native image and on Node.js; it is read through Scala EE Reflection, without reflection at run time.

WebSocket is a member of the [Scala EE family](https://docs.anjunar.com/en/start/family), Jakarta EE's concepts in
Scala 3, where it stands in for Jakarta WebSocket's server endpoints as Undertow's `undertow-websockets-jsr` serves
them.

**Documentation: [docs.anjunar.com/en/guides/websocket](https://docs.anjunar.com/en/guides/websocket)**

The family's entry on GitHub, with a link to every library: [anjunar/scala-ee](https://github.com/anjunar/scala-ee)

## Adding it to a build

```scala
// project/plugins.sbt
addSbtPlugin("com.anjunar" % "sbt-scala-ee-reflection" % "1.1.0")

// build.sbt
lazy val app = project
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    reflectionScope := ReflectionScope.Annotated, // the endpoints, and the configurators they name (@reflect)
    libraryDependencies += "com.anjunar" %% "scala-ee-websocket" % "1.1.0"
  )
```

`scala-ee-websocket` brings the API and Scala EE Servlet. It needs sbt 2.1 and Scala 3.9.0 or later; the family is
built and checked on JDK 25.

1.1.0 is the current release, on Maven Central under `com.anjunar`. The branch `master` builds the next version's
snapshot, which is not published: `sbt publishAllLocal` puts it into the local Ivy repository.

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

## Live models

New in 1.2: a model of properties that the server holds and that pages follow. A property that changes on the server
changes in every page that shows it, and whatever is bound to it with it.

```scala
// shared by the server and the pages
final class Board:
  val title = Property("")
  val cards = ListProperty[Card]()

@Live
trait Boards:
  def board(id: UUID): LiveModel[Board]

object Boards extends LiveContract[Boards]
```

```scala
// the server: a source for each board that somebody looks at
val boards = new LiveSources[UUID, Board](id => LiveSource(load(id), mapper))

@ServerEndpoint("/live")
class BoardsEndpoint extends LiveEndpoint(Boards, mapper):
  def models(session: Session): Boards = new Boards:
    def board(id: UUID): LiveModel[Board] = boards(id)

boards.update(id)(_.title.set("Today"))
```

```scala
// a page, or any other program: the same client runs in browsers, on Node.js and on the JVM
val live      = new LiveClient[Boards]("/live", mapper)
val following = live.follow(_.board(id), board)     // board.title follows the server's from now on
following.close()                                   // when the page is left
```

`_.board(id)` is checked by the compiler: a board that the contract does not have, or an id of another type, does not
compile. What goes over the wire is the difference, as JSON. The client connects again by itself, and then has every
change it missed. A page that wants a change calls the application's API: the models go one way.

A board that is in a database keeps itself up to date with a live query of
[Scala EE ORM](https://github.com/anjunar/scala-ee-orm) 1.2, which runs while somebody looks at the board and again
after each commit that changed something it read. Nothing else in the application has to know of it:

```scala
val board = LiveSource.fed(new Board, mapper): board =>
  db.live:
    val cards = Session.current.query[Card].orderBy(_.id.asc).list
    board.update(_.cards.setAll(cards))
```

`mapper` is a `JsonMapper` of [Scala EE JSON Mapper](https://github.com/anjunar/scala-ee-json-mapper). Architecture,
section 12, has the rest: who may follow what, slow clients, the messages.

## What is left out

Because the application it is built for does not use it: a client for messages of one's own, binary messages in the API,
subprotocols and extensions, encoders and decoders, partial messages, programmatic endpoints. The architecture's
section 1 says what happens instead.

## Modules

| Artifact | Contents |
|---|---|
| `scala-ee-websocket-api` | the annotations, `Session`, `CloseReason`, the handshake hook |
| `scala-ee-websocket` | the protocol and the deployment on Scala EE Servlet |
| `scala-ee-websocket-live` | live models: the contract both sides share, and the client |
| `scala-ee-websocket-live-server` | live models: the sources and their endpoint |

All are built for the JVM and Scala.js.

## Documentation

The family's documentation is one site, [docs.anjunar.com](https://docs.anjunar.com/en). It describes the 1.1 line and
[marks what comes with 1.2](https://github.com/anjunar/scala-ee-docs/blob/master/content/en/start/next.md).

* [WebSocket guide](https://docs.anjunar.com/en/guides/websocket): an endpoint, the handshake, the deployment and its
  limits, testing, recipes.
* Reference: [annotations](https://docs.anjunar.com/en/reference/annotations),
  [diagnostic codes](https://docs.anjunar.com/en/reference/diagnostics),
  [modules](https://docs.anjunar.com/en/reference/modules).

In this repository:

| Document | For |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | the design, the protocol's rules and limits, what is left out and why |
| [`docs/evidence/`](docs/evidence) | the browser check (Chromium, Firefox, WebKit) and Autobahn's fuzzing client on the JVM, in a native image and on Node.js; the live models in Chrome |
| [Changelog](CHANGELOG.md), [release](docs/release.md) | what each release brings; the owner's steps to publish |

## Building from source

sbt 2.1, Scala 3.9.0, JDK 25, Node.js 26 for Scala.js. Scala EE Servlet,
Reflection, CDI and JSON Mapper come from Maven Central.

```text
sbt websocketTests/test websocketTestsJS/test         # unit tests and the container's, on the JVM and Node.js
sbt websocketLiveTests/test websocketLiveTestsJS/test # the live models
sbt websocketCdiTests/test websocketCdiTestsJS/test   # endpoints as CDI beans
sbt reflectionCheck                                   # no published class file uses reflection at run time
sbt apiCheck                                          # MiMa and TASTy-MiMa
sbt websocketTests/testServerClasspath websocketTestsJS/fastLinkJS
pwsh -File websocket-tests/run-e2e.ps1 -Wstest <wstest>   # browsers and Autobahn over sockets
```

The browser check takes Playwright from Scala EE UI's checkout next to this one (or `PLAYWRIGHT_DIR`); Autobahn's
`wstest` needs Python 2.7.

## Licence

MIT ([LICENSE](LICENSE)).
