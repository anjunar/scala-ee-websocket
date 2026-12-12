package com.anjunar.scalaee.websocket.tests

import java.io.ByteArrayOutputStream
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets.US_ASCII

import scala.concurrent.Await
import scala.concurrent.duration.*

import com.anjunar.scalaee.http.{HttpServer, ServerOptions}
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo
import com.anjunar.scalaee.websocket.tests.fixtures.FloodEndpoint

/** Scala EE Servlet's `ServerOptions.WriteTimeout` (A-S2) over the JVM's sockets: a client that takes nothing ends the
  * connection after the time-out, and the endpoint hears it, whichever thread was sending (docs/ARCHITECTURE.md 6.5, 8).
  * Node.js has a suite of the same name with a `node:net` client.
  */
class WriteTimeoutSuite extends munit.FunSuite:
  override val munitTimeout: Duration = 60.seconds

  private val notTaken = "the client did not take the response for 1000 ms"

  private def withServer(body: Int => Unit): Unit =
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
    val port = Await.result(server.start(), 10.seconds).head.address.port
    try body(port)
    finally { val _ = Await.result(server.stop(), 30.seconds) }

  /** A client that shakes hands, then reads nothing more, with a small receive buffer. */
  private def connect(port: Int): Socket =
    val s = new Socket()
    s.setReceiveBufferSize(4096)
    s.connect(new InetSocketAddress("127.0.0.1", port), 5000)
    s.setSoTimeout(5000)
    val out = s.getOutputStream
    out.write(
      ("GET /flood HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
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

  private def awaitEvent(prefix: String): Unit =
    val deadline = System.nanoTime() + 20.seconds.toNanos
    while !FloodEndpoint.seen.exists(_.startsWith(prefix)) && System.nanoTime() < deadline do Thread.sleep(20)
    assert(FloodEndpoint.seen.exists(_.startsWith(prefix)), s"no '$prefix' in ${FloodEndpoint.seen}")

  test("the endpoint sends from @OnMessage to a client that takes nothing: the time-out ends it with 1006") {
    withServer { port =>
      val client = connect(port)
      try
        val started = System.nanoTime()
        client.getOutputStream.write(ClientFrames.text("flood"))
        client.getOutputStream.flush()
        awaitEvent("close")
        val took = (System.nanoTime() - started) / 1000000L
        check()
        assert(took >= 1000 && took < 15000, s"$took ms")
      finally client.close()
    }
  }

  /** The reader and the writer hear the time-out on threads of their own: the send's future may fail before or after
    * the endpoint's methods run.
    */
  private def check(): Unit =
    awaitEvent("send failed")
    val seen = FloodEndpoint.seen
    assertEquals(seen.filter(_.startsWith("send failed")), Seq("send failed WriteTimeoutException"))
    assertEquals(seen.filterNot(_.startsWith("send failed")), Seq("open", s"error $notTaken", s"close 1006 $notTaken"))

  test("another thread sends to a client that takes nothing while the connection reads: the same, once") {
    withServer { port =>
      val client = connect(port)
      try
        awaitEvent("open")
        FloodEndpoint.flood(FloodEndpoint.session)
        awaitEvent("close")
        check()
      finally client.close()
    }
  }
