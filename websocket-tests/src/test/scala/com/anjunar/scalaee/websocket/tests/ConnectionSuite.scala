package com.anjunar.scalaee.websocket.tests

import scala.util.{Failure, Success}

import com.anjunar.scalaee.http.WriteTimeoutException
import com.anjunar.scalaee.websocket.{CloseCode, CloseCodes, CloseReason}
import com.anjunar.scalaee.websocket.internal.*

class ConnectionSuite extends munit.FunSuite:
  private val settings = ConnectionSettings(maxTextMessage = 64, maxBinaryMessage = 64, acceptBinary = false, closeTimeoutMillis = 5000)

  private final class Fixture(s: ConnectionSettings = settings):
    val transport  = new FakeTransport
    val timers     = new ManualTimers
    val handler    = new RecordingHandler
    val connection = new Connection(transport, timers, s)
    connection.start(handler)(())
    def events: Seq[String] = handler.events.toSeq
    def sent: Seq[String] = transport.frames.map { (op, p) =>
      if op == Opcode.Close then
        if p.isEmpty then "close" else s"close ${((p(0) & 0xff) << 8) | (p(1) & 0xff)} ${new String(p.drop(2), "UTF-8")}".trim
      else s"$op ${new String(p, "UTF-8")}"
    }

  test("a text message, whole and in fragments with a ping between them") {
    val f = new Fixture
    f.transport.send(ClientFrames.text("Hello"))
    f.transport.send(ClientFrames.text("Hel", fin = false) ++ ClientFrames.ping("p"))
    f.transport.send(ClientFrames.continuation("lo", fin = false).take(3))
    f.transport.send(ClientFrames.continuation("lo", fin = false).drop(3) ++ ClientFrames.continuation(" again", fin = true))
    assertEquals(f.events, Seq("text Hello", "text Hello again"))
    assertEquals(f.sent, Seq("10 p"))
  }

  test("sending: one frame per message, a future that is complete") {
    val f = new Fixture
    val done = f.connection.sendText("hi")
    assertEquals(done.value, Some(Success(())))
    assertEquals(f.sent, Seq("1 hi"))
  }

  test("the client closes: the code is echoed, the connection closes, @OnClose hears the client's reason") {
    val f = new Fixture
    f.transport.send(ClientFrames.close(1000, "bye"))
    assertEquals(f.sent, Seq("close 1000"))
    assert(f.transport.closed)
    assertEquals(f.events, Seq("close 1000 bye"))
    assert(f.connection.sendText("late").value.exists(_.isFailure))
  }

  test("an empty close frame is answered with an empty one; 1005 for @OnClose") {
    val f = new Fixture
    f.transport.send(ClientFrames.frame(Opcode.Close, Array.emptyByteArray))
    assertEquals(f.sent, Seq("close"))
    assertEquals(f.events, Seq("close 1005 "))
  }

  test("the server closes: the client's answer ends it with the server's reason") {
    val f = new Fixture
    f.connection.close(CloseReason(CloseCodes.ViolatedPolicy, "not-allowed"))
    assertEquals(f.sent, Seq("close 1008 not-allowed"))
    assert(!f.connection.isOpen)
    assert(f.connection.sendText("after").value.exists(_.isFailure))
    assertEquals(f.timers.pending.size, 1)
    f.transport.send(ClientFrames.text("ignored") ++ ClientFrames.close(1008))
    assert(f.transport.closed)
    assertEquals(f.events, Seq("close 1008 not-allowed"))
    assertEquals(f.timers.pending.size, 0, "the close time-out is cancelled")
  }

  test("the server closes and the client never answers: the time-out closes the connection") {
    val f = new Fixture
    f.connection.close(CloseReason(CloseCodes.NormalClosure))
    f.timers.fireAll()
    assert(f.transport.closed)
    assertEquals(f.events, Seq("close 1000 "))
  }

  test("the connection ends without a close frame: 1006") {
    val f = new Fixture
    f.transport.clientEnds()
    assertEquals(f.events, Seq("close 1006 the connection ended without a close frame"))
    assertEquals(f.sent, Nil)
  }

  test("a read error: @OnError, then 1006") {
    val f = new Fixture
    f.transport.fails(new java.io.IOException("reset"))
    assertEquals(f.events, Seq("error reset", "close 1006 reset"))
  }

  test("the idle time-out says goodbye with 1001") {
    val f = new Fixture
    f.transport.fails(new IdleTimeout(1000))
    assertEquals(f.sent, Seq("close 1001 idle"))
    assertEquals(f.events, Seq("close 1001 idle"))
  }

  private val notTaken = "the client did not take the response for 30000 ms"

  test("a send the client does not take: the future fails, @OnError, then 1006, and nothing more is sent") {
    val f = new Fixture
    f.transport.failWrites = new WriteTimeoutException(30000)
    val done = f.connection.sendText("hi")
    assert(done.value.exists(_.failed.toOption.exists(_.isInstanceOf[WriteTimeoutException])))
    assert(f.transport.closed)
    assertEquals(f.events, Seq(s"error $notTaken", s"close 1006 $notTaken"))
    assert(!f.connection.isOpen)
    f.transport.failWrites = null
    assert(f.connection.sendText("late").value.exists(_.isFailure))
    f.connection.close(CloseReason(CloseCodes.NormalClosure))
    assertEquals(f.sent, Nil)
  }

  test("a failed send is reported once, whether reading then ends or fails") {
    for endReading <- Seq[FakeTransport => Unit](_.clientEnds(), _.fails(new java.io.IOException("Socket closed"))) do
      val f = new Fixture
      f.transport.endOnClose = false
      f.transport.failWrites = new WriteTimeoutException(30000)
      assert(f.connection.sendText("hi").value.exists(_.isFailure))
      assertEquals(f.events, Nil)
      endReading(f.transport)
      assertEquals(f.events, Seq(s"error $notTaken", s"close 1006 $notTaken"))
  }

  test("reading fails with the write time-out before the send hears it: reported once") {
    val f = new Fixture
    f.transport.endOnClose = false
    f.transport.fails(new WriteTimeoutException(30000))
    f.transport.failWrites = new WriteTimeoutException(30000)
    assert(f.connection.sendText("hi").value.exists(_.isFailure))
    assertEquals(f.events, Seq(s"error $notTaken", s"close 1006 $notTaken"))
  }

  test("a pong the client does not take ends the connection the same way") {
    val f = new Fixture
    f.transport.failWrites = new WriteTimeoutException(30000)
    f.transport.send(ClientFrames.ping("p"))
    assertEquals(f.events, Seq(s"error $notTaken", s"close 1006 $notTaken"))
  }

  test("the server closes and its close frame is not taken: 1006 instead of the endpoint's reason") {
    val f = new Fixture
    f.transport.failWrites = new WriteTimeoutException(30000)
    f.connection.close(CloseReason(CloseCodes.NormalClosure, "bye"))
    assertEquals(f.events, Seq(s"error $notTaken", s"close 1006 $notTaken"))
  }

  test("the shutdown hook says goodbye with 1001") {
    val f = new Fixture
    f.transport.shutdownHook()
    assertEquals(f.sent, Seq("close 1001 the server is stopping"))
    f.transport.send(ClientFrames.close(1001))
    assertEquals(f.events, Seq("close 1001 the server is stopping"))
  }

  private def failsWith(frames: Array[Byte], expected: String, s: ConnectionSettings = settings): Unit =
    val f = new Fixture(s)
    f.transport.send(frames)
    assertEquals(f.sent.lastOption, Some(s"close $expected"), f.sent)
    assert(f.transport.closed)
    assertEquals(f.events.last, s"close $expected")
    assertEquals(f.events.head, s"error ${expected.dropWhile(_ != ' ').trim}")

  test("invalid UTF-8 fails with 1007, at the bad byte") {
    failsWith(ClientFrames.frame(Opcode.Text, Array(0xce, 0xba, 0xed, 0xa0, 0x80).map(_.toByte), fin = false), "1007 a text message that is not UTF-8")
    failsWith(ClientFrames.frame(Opcode.Text, Array(0xce).map(_.toByte)), "1007 a text message that ends inside a character")
  }

  test("a message beyond the limit fails with 1009, at its first frame that exceeds it") {
    failsWith(ClientFrames.text("x" * 65), "1009 a message longer than 64 bytes")
    failsWith(ClientFrames.text("x" * 40, fin = false) ++ ClientFrames.continuation("y" * 30, fin = true), "1009 a message longer than 64 bytes")
  }

  test("a binary message where none is taken: 1003") {
    failsWith(ClientFrames.frame(Opcode.Binary, Array[Byte](1, 2)), "1003 this endpoint takes no binary messages")
  }

  test("binary where taken") {
    val f = new Fixture(settings.copy(acceptBinary = true))
    f.transport.send(ClientFrames.frame(Opcode.Binary, Array[Byte](1, 2, 3)))
    assertEquals(f.events, Seq("binary 3"))
  }

  test("fragments out of order: 1002") {
    failsWith(ClientFrames.continuation("x", fin = true), "1002 a continuation frame without a message to continue")
    failsWith(ClientFrames.text("a", fin = false) ++ ClientFrames.text("b"), "1002 a new message inside a fragmented one")
  }

  test("close frames that break the protocol") {
    failsWith(ClientFrames.frame(Opcode.Close, Array[Byte](3)), "1002 a close frame with a one-byte payload")
    for code <- Seq(0, 999, 1004, 1005, 1006, 1015, 1016, 2999, 5000, 65535) do
      failsWith(ClientFrames.close(code), s"1002 the close code $code")
    failsWith(ClientFrames.frame(Opcode.Close, Array(0x03, 0xe8, 0xce, 0xba, 0xed, 0xa0, 0x80).map(_.toByte)), "1007 a close reason that is not UTF-8")
  }

  test("valid close codes are echoed") {
    for code <- Seq(1000, 1001, 1002, 1003, 1007, 1008, 1009, 1010, 1011, 3000, 3999, 4000, 4999) do
      val f = new Fixture
      f.transport.send(ClientFrames.close(code))
      assertEquals(f.sent, Seq(s"close $code"))
  }

  test("data after the client's close frame is ignored") {
    val f = new Fixture
    f.transport.send(ClientFrames.close(1000) ++ ClientFrames.text("late") ++ Array[Byte](0x7f, 0x7f))
    assertEquals(f.events, Seq("close 1000 "))
  }

  test("what an endpoint may not send") {
    val f = new Fixture
    intercept[IllegalArgumentException](f.connection.close(CloseReason(CloseCodes.ClosedAbnormally)))
    intercept[IllegalArgumentException](f.connection.close(CloseReason(CloseCode(999))))
    intercept[IllegalArgumentException](f.connection.close(CloseReason(CloseCodes.NormalClosure, "x" * 124)))
    assert(f.connection.isOpen)
    assertEquals(Connection.truncated("é" * 100).getBytes("UTF-8").length, 122)
  }
