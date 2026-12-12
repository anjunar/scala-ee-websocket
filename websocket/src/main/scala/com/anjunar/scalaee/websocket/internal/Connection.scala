package com.anjunar.scalaee.websocket.internal

import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.{Future, Promise}
import scala.util.control.NonFatal

import com.anjunar.scalaee.websocket.{CloseCode, CloseCodes, CloseReason}

/** What the protocol needs of an upgraded connection (docs/ARCHITECTURE.md 6.3): Scala EE Servlet's
  * `UpgradedConnection` with its 1.1 additions (A-S5), behind an adapter, so that the protocol is tested without a server.
  */
private[websocket] trait Transport:
  /** Delivers what the client sends, one chunk at a time on the connection's execution; then exactly one of `end` (the
    * client or this side closed) and `error` (a failed read, the idle time-out).
    */
  def onData(data: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit
  /** Writes `bytes` whole, then `done` or `error`. Writes do not interleave. It may wait for the client to read. */
  def write(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit
  /** Whether a write waits for the client on the calling thread. */
  def writeBlocks: Boolean
  /** Closes after what was written; reading ends with `end`. It never waits. */
  def close(): Unit
  /** Stops delivering what the client sends until `resume`. */
  def pause(): Unit
  def resume(): Unit
  /** 0 switches the time-out off. */
  def setIdleTimeout(millis: Long): Unit
  /** Runs once when the server stops while the connection is open. */
  def onShutdown(hook: () => Unit): Unit

/** The idle time-out of the transport (Scala EE HTTP's `UpgradeIdleTimeoutException`, translated by the adapter). */
private[websocket] final class IdleTimeout(millis: Long) extends IOException(s"the connection was idle for $millis ms")

/** Timers, from the engine's scheduler (Scala EE HTTP's `Scheduler`). */
private[websocket] trait Timers:
  /** Runs `task` once after `millis`; the result cancels it. */
  def schedule(millis: Long)(task: () => Unit): () => Unit

/** What a [[Connection]] reports to the layer above (the endpoint's session, 7.2). Called one at a time on the
  * connection's execution, never while the connection holds its lock.
  */
private[websocket] trait ConnectionHandler:
  def onText(text: String): Unit
  def onBinary(bytes: Array[Byte]): Unit
  /** The client broke the protocol (a [[ProtocolViolation]]) or the transport failed; `onClose` follows. */
  def onError(error: Throwable): Unit
  /** Once, last. */
  def onClose(reason: CloseReason): Unit

/** The limits of one connection (6.4). A message longer than its limit fails the connection with 1009; a binary
  * message where none is accepted fails it with 1003 at its first frame; more than `maxUnsent` bytes that wait for the
  * client end it with 1006 ([[Outbox]]).
  */
private[websocket] final case class ConnectionSettings(
    maxTextMessage: Long,
    maxBinaryMessage: Long,
    acceptBinary: Boolean,
    closeTimeoutMillis: Long,
    maxUnsent: Long = 8L * 1024 * 1024
)

/** One WebSocket connection after the handshake (RFC 6455 5 to 7; docs/ARCHITECTURE.md 6.3): reads frames, joins
  * fragments into messages, answers pings, runs the closing handshake, fails the connection on a violation. Sending is
  * safe from any thread: a lock orders the frames and the state, and is held neither while the handler runs nor while
  * the transport writes ([[Outbox]]).
  */
private[websocket] final class Connection(transport: Transport, timers: Timers, settings: ConnectionSettings)
    extends FrameSink:
  import Connection.*

  private val lock   = new Object
  private val outbox = new Outbox(transport, settings.maxUnsent)
  // Guarded by `lock`.
  private var state                       = Open
  private var initiated: CloseReason      = null
  /** The reason the connection is closing with, set before the transport is closed: an engine may report the end at
    * once, inside `close()`.
    */
  private var closing: CloseReason        = null
  private var cancelCloseTimer: () => Unit = () => ()
  private var finished                    = false
  /** The first write that failed (6.5); the end of reading reports it. */
  private var writeFailure: Throwable     = null

  // Read side: the connection's execution only.
  private var handler: ConnectionHandler = null
  private val parser                     = new FrameParser(this)
  private var reading                    = true
  private var inMessage                  = false
  private var messageOpcode              = 0
  private var frameFin                   = false
  private var frameOpcode                = 0
  private val message                    = new ByteBuffer(256)
  private val control                    = new ByteBuffer(16)
  private val utf8                       = new Utf8Validator

  def isOpen: Boolean = lock.synchronized(state == Open)

  /** Starts reading for `handler`, after `opened` (the endpoint's `@OnOpen`, which may already send or close). */
  def start(h: ConnectionHandler)(opened: => Unit): Unit =
    handler = h
    transport.onShutdown(() => close(CloseReason(CloseCodes.GoingAway, "the server is stopping")))
    opened
    transport.onData(received, ended, failed)

  // -- sending ----------------------------------------------------------------------------------------------------------

  def sendText(text: String): Future[Unit] = send(Opcode.Text, text.getBytes(UTF_8))

  def sendBinary(bytes: Array[Byte]): Future[Unit] = send(Opcode.Binary, bytes)

  private def send(opcode: Int, payload: Array[Byte]): Future[Unit] =
    val promise = Promise[Unit]()
    val slow = lock.synchronized {
      if state != Open then
        promise.failure(new IOException("the WebSocket session is not open"))
        false
      else
        !outbox.add(FrameWriter.frame(opcode, payload), control = false, () => promise.trySuccess(()), t => { promise.tryFailure(t); writeFailed(t) })
    }
    if slow then
      val t = new SlowClientException(settings.maxUnsent)
      promise.tryFailure(t)
      writeFailed(t)
    promise.future

  /** Starts the closing handshake (RFC 6455 7.1.2): the close frame, then the client's answer or the time-out. Nothing
    * when the handshake has begun already.
    */
  def close(reason: CloseReason): Unit =
    val payload = closePayloadOf(reason)
    lock.synchronized {
      if state == Open then
        state = CloseSent
        initiated = reason
        write(FrameWriter.frame(Opcode.Close, payload))
        if state == CloseSent then cancelCloseTimer = forceClose()
    }

  /** After the close time-out the transport closes, whatever still waits for the client: with 1006 if something does,
    * the close frame at least.
    */
  private def forceClose(): () => Unit =
    timers.schedule(settings.closeTimeoutMillis) { () =>
      val t = new IOException("the client took nothing before the close time-out")
      if outbox.isEmpty then outbox.closeNow(t) else writeFailed(t)
    }

  private def write(frame: Array[Byte]): Unit =
    val _ = outbox.add(frame, control = true, () => (), writeFailed)

  /** A write failed: the client took nothing for Servlet's `ServerOptions.WriteTimeout` (a `WriteTimeoutException`),
    * more waits for it than the limit ([[SlowClientException]]), or the connection broke. Nothing more is sent, the
    * transport closes, and the end of reading reports the failure, `@OnError` and then 1006, whether the transport ends
    * reading or fails it first (6.5).
    */
  private def writeFailed(t: Throwable): Unit =
    lock.synchronized {
      if writeFailure == null && !finished then
        writeFailure = t
        if state == Open || state == CloseSent then
          state = Closing
          closing = CloseReason(CloseCodes.ClosedAbnormally, phraseOf(t))
    }
    outbox.closeNow(t)

  // -- receiving --------------------------------------------------------------------------------------------------------

  private def received(bytes: Array[Byte]): Unit =
    if reading then
      try parser.feed(bytes)
      catch case v: ProtocolViolation => fail(v)

  private def ended(): Unit =
    reading = false
    parser.stop()
    val (reason, failure) = lock.synchronized {
      val r =
        if closing != null then closing
        else if state == CloseSent && initiated != null then initiated
        else CloseReason(CloseCodes.ClosedAbnormally, "the connection ended without a close frame")
      (r, if finished then null else writeFailure)
    }
    if failure != null then report(failure)
    finish(reason)

  private def failed(error: Throwable): Unit =
    reading = false
    parser.stop()
    val earlier = lock.synchronized(if finished then null else writeFailure)
    if earlier != null then
      report(earlier)
      finish(lock.synchronized(if closing != null then closing else CloseReason(CloseCodes.ClosedAbnormally, phraseOf(earlier))))
    else if error.isInstanceOf[IdleTimeout] then
      close(CloseReason(CloseCodes.GoingAway, "idle"))
      finish(lock.synchronized(if initiated != null then initiated else CloseReason(CloseCodes.GoingAway, "idle")))
    else
      report(error)
      finish(CloseReason(CloseCodes.ClosedAbnormally, phraseOf(error)))

  /** RFC 6455 7.1.7: the close frame with `code`, then the connection closes without waiting for the client. */
  private def fail(v: ProtocolViolation): Unit =
    reading = false
    parser.stop()
    val reason = CloseReason(CloseCode(v.code), truncated(v.getMessage))
    report(v)
    lock.synchronized {
      if state == Open then write(FrameWriter.frame(Opcode.Close, closePayloadOf(reason)))
      state = Closing
      closing = reason
    }
    finish(reason)
    closeAfterWriting()

  /** Closes the transport once what waits is written, after the close time-out at the latest. */
  private def closeAfterWriting(): Unit =
    val cancel = forceClose()
    outbox.closeWhenEmpty(cancel)

  def frameStart(fin: Boolean, opcode: Int, length: Long): Unit =
    frameOpcode = opcode
    if Opcode.isControl(opcode) then control.clear()
    else
      if opcode == Opcode.Continuation then
        if !inMessage then throw new ProtocolViolation(1002, "a continuation frame without a message to continue")
      else
        if inMessage then throw new ProtocolViolation(1002, "a new message inside a fragmented one")
        if opcode == Opcode.Binary && !settings.acceptBinary then
          throw new ProtocolViolation(1003, "this endpoint takes no binary messages")
        inMessage = true
        messageOpcode = opcode
        message.clear()
        utf8.reset()
      val limit = if messageOpcode == Opcode.Text then settings.maxTextMessage else settings.maxBinaryMessage
      if message.length + length > limit then
        throw new ProtocolViolation(1009, s"a message longer than $limit bytes")
      frameFin = fin

  def payload(bytes: Array[Byte], from: Int, until: Int): Unit =
    if Opcode.isControl(frameOpcode) then control.append(bytes, from, until)
    else
      if messageOpcode == Opcode.Text && !utf8.feed(bytes, from, until) then
        throw new ProtocolViolation(1007, "a text message that is not UTF-8")
      message.append(bytes, from, until)

  def frameEnd(): Unit =
    if Opcode.isControl(frameOpcode) then controlFrame(frameOpcode, control.toArray)
    else if frameFin then
      inMessage = false
      val bytes = message.toArray
      message.clear()
      if messageOpcode == Opcode.Text then
        if !utf8.isComplete then throw new ProtocolViolation(1007, "a text message that ends inside a character")
        if isOpen then handler.onText(new String(bytes, UTF_8))
      else if isOpen then handler.onBinary(bytes)

  private def controlFrame(opcode: Int, payload: Array[Byte]): Unit = opcode match
    case Opcode.Ping =>
      lock.synchronized { if state == Open || state == CloseSent then write(FrameWriter.frame(Opcode.Pong, payload)) }
    case Opcode.Pong => ()
    case _ => closeFrame(payload)

  /** The client's close frame (RFC 6455 5.5.1, 7.1.5, 7.4): answered with the same code when this side has not sent one,
    * then the connection closes, this side first.
    */
  private def closeFrame(payload: Array[Byte]): Unit =
    val received =
      if payload.isEmpty then CloseReason(CloseCodes.NoStatusCode)
      else if payload.length == 1 then throw new ProtocolViolation(1002, "a close frame with a one-byte payload")
      else
        val code = ((payload(0) & 0xff) << 8) | (payload(1) & 0xff)
        if !CloseCodes.isValidOnTheWire(code) then throw new ProtocolViolation(1002, s"the close code $code")
        val phrase = java.util.Arrays.copyOfRange(payload, 2, payload.length)
        if !Utf8.isValid(phrase) then throw new ProtocolViolation(1007, "a close reason that is not UTF-8")
        CloseReason(CloseCode(code), new String(phrase, UTF_8))
    reading = false
    parser.stop()
    val reason = lock.synchronized {
      val r =
        if state == Open then
          val echo = if payload.isEmpty then Array.emptyByteArray else FrameWriter.closePayload(received.code.code, Array.emptyByteArray)
          write(FrameWriter.frame(Opcode.Close, echo))
          received
        else if initiated != null then initiated
        else received
      state = Closing
      closing = r
      r
    }
    finish(reason)
    closeAfterWriting()

  // -- the end ----------------------------------------------------------------------------------------------------------

  private def report(error: Throwable): Unit =
    try handler.onError(error)
    catch case NonFatal(_) => ()

  private def finish(reason: CloseReason): Unit =
    val first = lock.synchronized {
      val was = finished
      finished = true
      state = Closed
      cancelCloseTimer()
      !was
    }
    if first then
      try handler.onClose(reason)
      catch case NonFatal(_) => ()

private[websocket] object Connection:
  private final val Open      = 0
  private final val CloseSent = 1
  private final val Closing   = 2
  private final val Closed    = 3

  /** The reason phrase `@OnClose` hears for a failure. */
  def phraseOf(t: Throwable): String = Option(t.getMessage).getOrElse(t.getClass.getName)

  /** At most 123 bytes of UTF-8, cut at a character boundary. */
  def truncated(phrase: String): String =
    val bytes = phrase.getBytes(UTF_8)
    if bytes.length <= 123 then phrase
    else
      var n = 123
      while n > 0 && (bytes(n) & 0xc0) == 0x80 do n -= 1
      new String(bytes, 0, n, UTF_8)

  /** The close frame's payload for `reason`; throws `IllegalArgumentException` for a code that may not be sent and a
    * phrase longer than 123 bytes.
    */
  def closePayloadOf(reason: CloseReason): Array[Byte] =
    if !CloseCodes.isValidOnTheWire(reason.code.code) then
      throw new IllegalArgumentException(s"a close frame cannot carry the code ${reason.code}")
    val phrase = reason.reasonPhrase.getBytes(UTF_8)
    if phrase.length > 123 then
      throw new IllegalArgumentException(s"a close reason of ${phrase.length} bytes; at most 123 fit a close frame")
    FrameWriter.closePayload(reason.code.code, phrase)
