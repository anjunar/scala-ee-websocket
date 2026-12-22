package com.anjunar.scalaee.websocket.live.tests

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.concurrent.duration.*

import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.websocket.*
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo
import com.anjunar.scalaee.websocket.live.*
import com.anjunar.scalaee.websocket.live.spi.LiveEngine

/** The endpoint of the sockets: made by the container, for each connection. */
@ServerEndpoint("/live")
class SharedBoardsEndpoint extends LiveEndpoint(Boards, SharedBoardsEndpoint.world.mapper):
  protected def models(session: Session): Boards = SharedBoardsEndpoint.world.contract

object SharedBoardsEndpoint:
  val world: World = new World

/** A server and a client over the platform's sockets: the JDK's, and Node.js' `WebSocket`, which is a browser's
  * (docs/ARCHITECTURE.md 12.4).
  */
class SocketSuite extends munit.FunSuite:
  override val munitTimeout: Duration              = 60.seconds
  override def munitExecutionContext: ExecutionContext = ExecutionContext.global
  private given ExecutionContext                   = ExecutionContext.global
  private val world                                = SharedBoardsEndpoint.world

  private def start(port: Int): Future[(HttpServer, Int)] =
    val info = Servlets.deployment
    WebSocketDeploymentInfo().addEndpoints(Reflection.of[SharedBoardsEndpoint]).install(info)
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    val server = HttpServer.builder.addHttpListener(port, "127.0.0.1").setHandler(manager.start()).build()
    server.start().map(listeners => (server, listeners.head.address.port))

  private def until(what: String)(condition: => Boolean): Future[Unit] =
    val done                   = Promise[Unit]()
    def look(times: Int): Unit =
      if condition then done.success(())
      else if times == 0 then done.failure(new AssertionError(s"never: $what"))
      else
        val _ = LiveEngine.default.schedule(20, () => look(times - 1))
    look(1000)
    done.future

  test("a property of the server's drives the client's over a socket, also after the server was away"):
    for
      (server, port) <- start(0)
      client          = new LiveClient[Boards](s"ws://127.0.0.1:$port/live", JsonMapper.permitAll)
      _               = world.source.update(_.title.set("Plans"))
      f               = client.follow(_.board("plans"), new Board)
      other           = new LiveClient[Boards](s"ws://127.0.0.1:$port/live", JsonMapper.permitAll).follow(_.board("plans"), new Board)
      refused         = client.follow(_.board("secret"), new Board)
      board          <- f.ready
      _              <- other.ready
      why            <- refused.ready.failed
      _               = assertEquals(why.getMessage, "sign in first")
      _               = assertEquals(board.title.get, "Plans")
      _               = (1 to 1000).foreach(n => world.source.update(b => { b.votes.set(n); val _ = b.cards.add(Card(n, s"card $n")) }))
      _              <- until("a thousand changes")(board.votes.get == 1000 && other.model.votes.get == 1000)
      _               = assertEquals((board.cards.size, board.cards(999).text.get, board.heading.get), (1000, "card 1000", "Plans (1000)"))
      // A state of a few megabytes in one message, and one that is not only ASCII.
      _               = world.source.update(_.title.set("ä€😀" * 500_000))
      _              <- until("a large change")(board.title.get.length == 2_000_000)
      _               = world.source.update(_.title.set("small"))
      _              <- until("a small one")(board.title.get == "small")
      _              <- server.stop()
      _              <- until("the loss")(f.state.get == LiveState.Lost)
      _               = world.source.update(_.title.set("while away"))
      _               = assertEquals(board.title.get, "small")
      (again, _)     <- start(port)
      _              <- until("the return")(f.state.get == LiveState.Live && board.title.get == "while away")
      _              <- until("the other's return")(other.state.get == LiveState.Live)
      _               = assertEquals(world.source.followers, 2)
      _               = client.close()
      _              <- until("the end")(world.source.followers == 1)
      _               = other.close()
      _              <- until("the other's end")(world.source.followers == 0)
      _              <- again.stop()
    yield ()
