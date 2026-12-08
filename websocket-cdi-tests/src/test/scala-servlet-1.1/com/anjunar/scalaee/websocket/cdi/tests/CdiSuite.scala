package com.anjunar.scalaee.websocket.cdi.tests

import scala.collection.mutable

import com.anjunar.scalaee.cdi.se.SeContainerInitializer
import com.anjunar.scalaee.http.testing.TestResponse
import com.anjunar.scalaee.servlet.cdi.ServletCdi
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.testkit.{ServletTestKit, TestServer}
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo
import com.anjunar.scalaee.websocket.internal.*

/** Endpoints and configurators as CDI beans (docs/ARCHITECTURE.md 5.5), through Scala EE Servlet's CDI integration on
  * its in-memory engine. Compiled against Servlet 1.1 only (its upgrade seam, A-S5).
  */
class CdiSuite extends munit.FunSuite:
  private val handshake = Seq(
    "Upgrade"               -> "websocket",
    "Connection"            -> "Upgrade",
    "Sec-WebSocket-Key"     -> "dGhlIHNhbXBsZSBub25jZQ==",
    "Sec-WebSocket-Version" -> "13"
  )

  /** A masked frame, as a client sends it. */
  private def frame(opcode: Int, payload: Array[Byte]): Array[Byte] =
    require(payload.length < 126)
    val key = Array[Byte](1, 2, 3, 4)
    Array((0x80 | opcode).toByte, (0x80 | payload.length).toByte) ++ key ++ payload.indices.map(i => (payload(i) ^ key(i & 3)).toByte)
  private def text(s: String): Array[Byte] = frame(Opcode.Text, s.getBytes("UTF-8"))
  private def close(code: Int): Array[Byte] = frame(Opcode.Close, FrameWriter.closePayload(code, Array.emptyByteArray))

  /** The data frames the server wrote, as text. */
  private def sent(r: TestResponse): Seq[String] =
    val out = mutable.ArrayBuffer.empty[String]
    val buf = new ByteBuffer(16)
    var op  = 0
    new FrameParser(
      new FrameSink:
        def frameStart(fin: Boolean, opcode: Int, length: Long): Unit = { op = opcode; buf.clear() }
        def payload(bytes: Array[Byte], from: Int, until: Int): Unit  = buf.append(bytes, from, until)
        def frameEnd(): Unit = out += (if op == Opcode.Close then "close" else new String(buf.toArray, "UTF-8"))
      ,
      requireMask = false
    ).feed(r.bytes)
    out.toSeq

  /** A deployment with the endpoints of this package; `body` also gets what was logged while it deployed. */
  private def withServer(cdiFirst: Boolean)(body: (TestServer, Seq[String]) => Unit): Unit =
    val _ = Log.take()
    val container = SeContainerInitializer().initialize()
    try
      val cdi  = new ServletCdi(container)
      val info = Servlets.deployment
      val ws   = WebSocketDeploymentInfo().discover("com.anjunar.scalaee.websocket.cdi.tests")
      if cdiFirst then ws.install(cdi.install(info)) else cdi.install(ws.install(info))
      val server = ServletTestKit.deploy(info)
      server.engine.keepUpgradedOpen = true
      body(server, Log.take())
      server.stop()
    finally container.close()

  for cdiFirst <- Seq(true, false) do
    test(s"an endpoint and its configurator through Unmanaged, with injection (CDI installed ${if cdiFirst then "first" else "second"})") {
      withServer(cdiFirst) { (server, deployed) =>
        assertEquals(deployed.count(_ == "configurator created"), 1, deployed)
        val r = server.get("/greet", (handshake :+ ("X-Name" -> "Ada"))*)
        assertEquals(r.status, 101, r.text)
        server.engine.clientSends(r, text("Bob"))
        server.engine.clientSends(r, close(1000))
        assertEquals(sent(r), Seq("Hello, Ada", "Hello, Bob", "close"))
        val second = server.get("/greet", handshake*)
        server.engine.clientSends(second, close(1000))
        assertEquals(sent(second), Seq("Hello, stranger", "close"))
        assertEquals(Log.take(), Seq(
          "greet endpoint created",
          "greet endpoint destroyed",
          "greet endpoint created",
          "greet endpoint destroyed"
        ))
      }
    }

  test("an endpoint that is an application-scoped bean: one instance for every connection") {
    withServer(cdiFirst = true) { (server, deployed) =>
      val a = server.get("/count", handshake*)
      val b = server.get("/count", handshake*)
      server.engine.clientSends(a, text("x"))
      server.engine.clientSends(b, text("x"))
      server.engine.clientSends(a, text("x"))
      assertEquals(sent(a), Seq("1", "3"))
      assertEquals(sent(b), Seq("2"))
      assertEquals((deployed ++ Log.take()).count(_ == "count endpoint created as a bean"), 1)
    }
  }
