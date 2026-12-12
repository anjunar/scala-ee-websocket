package com.anjunar.scalaee.websocket.tests

import java.io.ByteArrayOutputStream
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.US_ASCII

import scala.concurrent.Await
import scala.concurrent.duration.*

import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.http.handlers.PathHandler
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo
import com.anjunar.scalaee.websocket.tests.fixtures.{PushedEndpoint, RoomEndpoint}

/** What a client that sends and does not read can do to the others, over the JVM's sockets (docs/ARCHITECTURE.md 6.5;
  * the security review of 2026-12-12, WS-3 and WS-4): nothing.
  */
class SlowClientSuite extends munit.FunSuite:
  override val munitTimeout: Duration = 90.seconds

  private def withServer(configure: WebSocketDeploymentInfo => WebSocketDeploymentInfo)(body: Int => Unit): Unit =
    val info = Servlets.deployment
    configure(WebSocketDeploymentInfo().addEndpoints(Reflection.of[PushedEndpoint], Reflection.of[RoomEndpoint])).install(info)
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    val root = new PathHandler()
      .addPrefixPath("/", manager.start())
      .addExactPath("/timer", x => { x.dispatch(); val _ = x.scheduler.schedule(50)(() => x.execute(x.responseSender.send("the timer ran"))) })
    val server = HttpServer.builder.addHttpListener(0, "127.0.0.1").setHandler(root).build()
    val port = Await.result(server.start(), 10.seconds).head.address.port
    try body(port)
    finally { val _ = Await.result(server.stop(), 60.seconds) }

  private def connect(port: Int, path: String): Socket =
    val s = new Socket()
    s.setReceiveBufferSize(4096)
    s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
    s.setSoTimeout(5000)
    val out = s.getOutputStream
    out.write(
      (s"GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
        "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(US_ASCII)
    )
    out.flush()
    val head = new ByteArrayOutputStream
    while !head.toString(US_ASCII).endsWith("\r\n\r\n") do
      val b = s.getInputStream.read()
      if b < 0 then fail(s"the server ended the handshake: ${head.toString(US_ASCII)}")
      head.write(b)
    assert(head.toString(US_ASCII).startsWith("HTTP/1.1 101"), head.toString(US_ASCII))
    s

  private def timerRuns(port: Int): String =
    val s = new Socket()
    try
      s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
      s.setSoTimeout(5000)
      s.getOutputStream.write("GET /timer HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".getBytes(US_ASCII))
      s.getOutputStream.flush()
      new String(s.getInputStream.readAllBytes(), US_ASCII).linesIterator.toSeq.lastOption.getOrElse("nothing")
    catch case t: java.io.IOException => t.toString
    finally s.close()

  /** Pings until the server takes no more, on a thread of its own; the client never reads. */
  private def floodWithPings(client: Socket): Thread =
    val pings = Array.fill(500)(ClientFrames.ping("x" * 125)).flatten
    Thread.ofVirtual().start { () =>
      try while true do client.getOutputStream.write(pings)
      catch case _: java.io.IOException => ()
    }

  test("whoever sends to a client that does not read is not held up, and too much for it ends its connection (WS-3)") {
    withServer(_.setMaxUnsentBytes(4 * 1024 * 1024)) { port =>
      val client = connect(port, "/pushed")
      try
        val deadline = System.nanoTime() + 10.seconds.toNanos
        while PushedEndpoint.session == null && System.nanoTime() < deadline do Thread.sleep(10)
        val session = PushedEndpoint.session
        val chunk   = "x" * (64 * 1024)
        val started = System.nanoTime()
        val sent    = Vector.fill(2000)(session.sendText(chunk)) // 125 MiB: more than the sockets' buffers and the limit take
        val took    = (System.nanoTime() - started) / 1000000L
        assert(took < 5000, s"$took ms, where one write waited for the write time-out, 30 s")
        assert(sent.last.value.exists(_.isFailure))
        val until = System.nanoTime() + 10.seconds.toNanos
        while !PushedEndpoint.seen.exists(_.startsWith("close")) && System.nanoTime() < until do Thread.sleep(10)
        val phrase = "the client is too slow: more than 4194304 bytes wait to be sent to it"
        assertEquals(PushedEndpoint.seen, Seq("open", s"error $phrase", s"close 1006 $phrase"))
        assert(sent.forall(_.isCompleted) || { Thread.sleep(2000); sent.forall(_.isCompleted) }, "no send is left waiting")
      finally client.close()
    }
  }

  test("a client that pings a closing connection and never reads does not stop the server's timers (WS-4)") {
    withServer(_.setCloseTimeout(2000)) { port =>
      val client = connect(port, "/rooms/x")
      try
        assertEquals(timerRuns(port), "the timer ran")
        client.getOutputStream.write(ClientFrames.text("close"))
        client.getOutputStream.flush()
        val flood = floodWithPings(client)
        Thread.sleep(4000) // past the close time-out, whose task closes the connection on the server's timer thread
        assertEquals(timerRuns(port), "the timer ran")
        flood.join(20000)
        assert(!flood.isAlive, "the connection is closed")
      finally client.close()
    }
  }
