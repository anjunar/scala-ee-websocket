package com.anjunar.scalaee.websocket.tests

import scala.collection.mutable

import com.anjunar.scalaee.websocket.CloseReason
import com.anjunar.scalaee.websocket.internal.*

/** A transport in memory: what the protocol writes is kept, what a client sends is handed in by the test. */
final class FakeTransport extends Transport:
  val written                         = mutable.ArrayBuffer.empty[Array[Byte]]
  var closed                          = false
  var idle                            = 0L
  var shutdownHook: () => Unit        = null
  /** Writes fail with this, as a write the client does not take fails with Servlet's `WriteTimeoutException`. */
  var failWrites: Throwable           = null
  /** True: a write waits, as one to a client that does not read, until [[clientReads]]. */
  var stuck                           = false
  var paused                          = false
  private val waiting                 = mutable.Queue.empty[(Array[Byte], () => Unit, Throwable => Unit)]
  /** False: `close` does not end reading, which the test ends later (the JVM's engine, where another thread reads). */
  var endOnClose                      = true
  private var data: Array[Byte] => Unit = null
  private var end: () => Unit         = null
  private var error: Throwable => Unit = null
  private var ended                   = false

  def onData(d: Array[Byte] => Unit, e: () => Unit, err: Throwable => Unit): Unit =
    data = d
    end = e
    error = err
  def write(bytes: Array[Byte], done: () => Unit, failed: Throwable => Unit): Unit =
    if closed then failed(new java.io.IOException("closed"))
    else if failWrites != null then failed(failWrites)
    else if stuck then waiting.enqueue((bytes, done, failed))
    else
      written += bytes
      done()
  /** As Servlet's: reading ends with `end` once the connection is closed. */
  def close(): Unit =
    if !closed then
      closed = true
      if endOnClose then finish()
  def setIdleTimeout(millis: Long): Unit = idle = millis
  def onShutdown(hook: () => Unit): Unit = shutdownHook = hook
  def writeBlocks: Boolean = false
  def pause(): Unit  = paused = true
  def resume(): Unit = paused = false

  /** The client reads everything that waits. */
  def clientReads(): Unit =
    stuck = false
    while waiting.nonEmpty do
      val (bytes, done, _) = waiting.dequeue()
      written += bytes
      done()

  def send(bytes: Array[Byte]): Unit = if !ended then data(bytes)
  def clientEnds(): Unit =
    closed = true
    finish()
  def fails(t: Throwable): Unit =
    if !ended then
      ended = true
      error(t)
  private def finish(): Unit =
    if !ended && end != null then
      ended = true
      end()

  /** The frames written so far, parsed as a client parses them (unmasked). */
  def frames: Seq[(Int, Array[Byte])] = ServerFrames.parse(written.toSeq)

/** What a server wrote, as a client reads it. */
object ServerFrames:
  def parse(chunks: Seq[Array[Byte]]): Seq[(Int, Array[Byte])] =
    val out = mutable.ArrayBuffer.empty[(Int, Array[Byte])]
    var op  = 0
    val buf = new ByteBuffer(16)
    val parser = new FrameParser(
      new FrameSink:
        def frameStart(fin: Boolean, opcode: Int, length: Long): Unit = { op = opcode; buf.clear() }
        def payload(bytes: Array[Byte], from: Int, until: Int): Unit  = buf.append(bytes, from, until)
        def frameEnd(): Unit                                          = out += op -> buf.toArray
      ,
      requireMask = false
    )
    chunks.foreach(parser.feed)
    out.toSeq

  /** `<opcode> <text>` for a data frame, `close <code> <reason>` for a close frame (`close` when it is empty). */
  def render(chunks: Seq[Array[Byte]]): Seq[String] = parse(chunks).map { (op, p) =>
    if op == Opcode.Close then
      if p.isEmpty then "close" else s"close ${((p(0) & 0xff) << 8) | (p(1) & 0xff)} ${new String(p.drop(2), "UTF-8")}".trim
    else s"$op ${new String(p, "UTF-8")}"
  }

/** Timers run by the test. */
final class ManualTimers extends Timers:
  val pending = mutable.ArrayBuffer.empty[(Long, () => Unit)]
  def schedule(millis: Long)(task: () => Unit): () => Unit =
    val entry = millis -> task
    pending += entry
    () => pending -= entry
  def fireAll(): Unit =
    val now = pending.toSeq
    pending.clear()
    now.foreach(_._2())

/** Records what a connection reports. */
final class RecordingHandler extends ConnectionHandler:
  val events = mutable.ArrayBuffer.empty[String]
  def onText(text: String): Unit         = events += s"text $text"
  def onBinary(bytes: Array[Byte]): Unit = events += s"binary ${bytes.length}"
  def onError(error: Throwable): Unit    = events += s"error ${error.getMessage}"
  def onClose(reason: CloseReason): Unit = events += s"close ${reason.code.code} ${reason.reasonPhrase}"

/** Frames as a client sends them: masked. */
object ClientFrames:
  private val key = Array[Byte](0x12, 0x34, 0x56, 0x78)

  def frame(opcode: Int, payload: Array[Byte], fin: Boolean = true, rsv: Int = 0, masked: Boolean = true): Array[Byte] =
    val n    = payload.length
    val len  = if n < 126 then 0 else if n < 65536 then 2 else 8
    val head = 2 + len + (if masked then 4 else 0)
    val out  = new Array[Byte](head + n)
    out(0) = ((if fin then 0x80 else 0) | (rsv << 4) | opcode).toByte
    val m = if masked then 0x80 else 0
    if n < 126 then out(1) = (m | n).toByte
    else if n < 65536 then
      out(1) = (m | 126).toByte
      out(2) = (n >>> 8).toByte
      out(3) = n.toByte
    else
      out(1) = (m | 127).toByte
      for k <- 0 until 8 do out(9 - k) = (n.toLong >>> (8 * k)).toByte
    if masked then System.arraycopy(key, 0, out, 2 + len, 4)
    for i <- 0 until n do out(head + i) = (if masked then payload(i) ^ key(i & 3) else payload(i).toInt).toByte
    out

  def text(s: String, fin: Boolean = true): Array[Byte] = frame(Opcode.Text, s.getBytes("UTF-8"), fin)
  def continuation(s: String, fin: Boolean): Array[Byte] = frame(Opcode.Continuation, s.getBytes("UTF-8"), fin)
  def close(code: Int, reason: String = ""): Array[Byte] = frame(Opcode.Close, FrameWriter.closePayload(code, reason.getBytes("UTF-8")))
  def ping(s: String): Array[Byte] = frame(Opcode.Ping, s.getBytes("UTF-8"))

def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 0xff}%02x").mkString(" ")
