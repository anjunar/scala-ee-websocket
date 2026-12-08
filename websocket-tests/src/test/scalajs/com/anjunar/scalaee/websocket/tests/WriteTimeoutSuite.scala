package com.anjunar.scalaee.websocket.tests

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.concurrent.duration.*
import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport
import scala.scalajs.js.typedarray.*

import com.anjunar.scalaee.http.{HttpServer, ServerOptions}
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo
import com.anjunar.scalaee.websocket.tests.fixtures.FloodEndpoint

@js.native
@JSImport("node:net", JSImport.Namespace)
private object NodeNet extends js.Object:
  def createConnection(port: Int, host: String): js.Dynamic = js.native

/** Scala EE Servlet's `ServerOptions.WriteTimeout` on Node's engine (XR-W2, Servlet `27e2a3c`): the JVM's suite of the
  * same name, with a `node:net` client that shakes hands and then pauses, so that it takes nothing more
  * (docs/ARCHITECTURE.md 6.4, 8).
  */
class WriteTimeoutSuite extends munit.FunSuite:
  override val munitTimeout: Duration = 60.seconds
  private given ExecutionContext = ExecutionContext.global

  private val notTaken = "the client did not take the response for 1000 ms"

  private def after(millis: Int): Future[Unit] =
    val p = Promise[Unit]()
    js.timers.setTimeout(millis.toDouble)(p.success(()))
    p.future

  private def withServer(body: Int => Future[Unit]): Future[Unit] =
    FloodEndpoint.reset()
    val info = Servlets.deployment
    WebSocketDeploymentInfo().addEndpoint(Reflection.of[FloodEndpoint]).install(info)
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    val server = HttpServer.builder
      .addHttpListener(0, "127.0.0.1")
      .setOption(ServerOptions.WriteTimeout, 1000)
      .setHandler(manager.start())
      .build()
    server.start().flatMap { listeners =>
      body(listeners.head.address.port).transformWith(result => server.stop().transform(_ => result))
    }

  private def bytes(b: Array[Byte]): Uint8Array = new Uint8Array(b.toTypedArray.buffer)

  /** A client that shakes hands, sends `first` (if any), then pauses: it reads nothing more. */
  private def connect(port: Int, first: Array[Byte] = Array.emptyByteArray): Future[js.Dynamic] =
    val p      = Promise[js.Dynamic]()
    val socket = NodeNet.createConnection(port, "127.0.0.1")
    var head   = ""
    socket.on("connect", () =>
      socket.write(bytes(
        ("GET /flood HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
          "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII)
      ))
    )
    socket.on("data", (chunk: js.Dynamic) =>
      if !p.isCompleted then
        head = head + chunk.applyDynamic("toString")("latin1").asInstanceOf[String]
        if head.contains("\r\n\r\n") then
          socket.pause()
          if !head.startsWith("HTTP/1.1 101") then p.failure(new AssertionError(head))
          else
            if first.nonEmpty then socket.write(bytes(first))
            p.success(socket)
    )
    socket.on("error", (e: js.Any) => if !p.isCompleted then p.failure(js.JavaScriptException(e)))
    p.future

  private def awaitEvent(prefix: String, until: Long = System.currentTimeMillis() + 20000): Future[Unit] =
    if FloodEndpoint.seen.exists(_.startsWith(prefix)) then Future.unit
    else if System.currentTimeMillis() > until then Future.failed(new AssertionError(s"no '$prefix' in ${FloodEndpoint.seen}"))
    else after(20).flatMap(_ => awaitEvent(prefix, until))

  private def check(started: Long): Unit =
    val seen = FloodEndpoint.seen
    val took = System.currentTimeMillis() - started
    assertEquals(seen.filter(_.startsWith("send failed")), Seq("send failed WriteTimeoutException"))
    assertEquals(seen.filterNot(_.startsWith("send failed")), Seq("open", s"error $notTaken", s"close 1006 $notTaken"))
    assert(took >= 1000 && took < 15000, s"$took ms")

  test("the endpoint sends from @OnMessage to a client that takes nothing: the time-out ends it with 1006") {
    withServer { port =>
      val started = System.currentTimeMillis()
      connect(port, ClientFrames.text("flood")).flatMap { client =>
        awaitEvent("close").map(_ => check(started)).andThen(_ => client.destroy())
      }
    }
  }

  test("the application sends outside a callback to a client that takes nothing: the same, once") {
    withServer { port =>
      connect(port).flatMap { client =>
        awaitEvent("open").flatMap { _ =>
          val started = System.currentTimeMillis()
          FloodEndpoint.flood(FloodEndpoint.session)
          awaitEvent("close").map(_ => check(started))
        }.andThen(_ => client.destroy())
      }
    }
  }
