package com.anjunar.scalaee.websocket.internal

import java.nio.charset.StandardCharsets.UTF_8

// The codec of RFC 6455 (docs/ARCHITECTURE.md 6.1, 6.2): the handshake's accept value, UTF-8 validation, frames.
// Shared code: no platform API beyond java.lang, java.util.Arrays and java.util.Base64, which Scala.js has.

/** The opcodes of RFC 6455 5.2. */
private[websocket] object Opcode:
  final val Continuation = 0
  final val Text         = 1
  final val Binary       = 2
  final val Close        = 8
  final val Ping         = 9
  final val Pong         = 10

  def isKnown(op: Int): Boolean   = op <= 2 || (op >= 8 && op <= 10)
  def isControl(op: Int): Boolean = op >= 8

/** The client broke the protocol, or sent what the endpoint cannot take: the connection fails with `code` (RFC 6455
  * 7.1.7; 1002, 1003, 1007 or 1009). What `@OnError` sees then.
  */
private[websocket] final class ProtocolViolation(val code: Int, message: String) extends java.io.IOException(message)

/** RFC 6455 4.2.2: the value of `Sec-WebSocket-Accept` for a client's `Sec-WebSocket-Key`. */
private[websocket] object Accept:
  private val Guid = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

  def of(key: String): String =
    java.util.Base64.getEncoder.encodeToString(Sha1.digest((key + Guid).getBytes(UTF_8)))

  /** RFC 6455 4.2.1 item 5: a base64 value that decodes to 16 bytes. */
  def isValidKey(key: String): Boolean =
    key.length == 24 && {
      try java.util.Base64.getDecoder.decode(key).length == 16
      catch case _: IllegalArgumentException => false
    }

/** SHA-1 (RFC 3174), for the handshake only: the same code on every platform, where the JDK's `MessageDigest` is not
  * (Scala.js).
  */
private[websocket] object Sha1:
  def digest(input: Array[Byte]): Array[Byte] =
    val padded = ((input.length + 9 + 63) / 64) * 64
    val msg    = new Array[Byte](padded)
    System.arraycopy(input, 0, msg, 0, input.length)
    msg(input.length) = 0x80.toByte
    val bits = input.length.toLong * 8
    var k    = 0
    while k < 8 do
      msg(padded - 1 - k) = (bits >>> (8 * k)).toByte
      k += 1
    var h0 = 0x67452301
    var h1 = 0xefcdab89
    var h2 = 0x98badcfe
    var h3 = 0x10325476
    var h4 = 0xc3d2e1f0
    val w  = new Array[Int](80)
    var chunk = 0
    while chunk < padded do
      var i = 0
      while i < 16 do
        val p = chunk + 4 * i
        w(i) = ((msg(p) & 0xff) << 24) | ((msg(p + 1) & 0xff) << 16) | ((msg(p + 2) & 0xff) << 8) | (msg(p + 3) & 0xff)
        i += 1
      while i < 80 do
        w(i) = Integer.rotateLeft(w(i - 3) ^ w(i - 8) ^ w(i - 14) ^ w(i - 16), 1)
        i += 1
      var a = h0
      var b = h1
      var c = h2
      var d = h3
      var e = h4
      i = 0
      while i < 80 do
        val (f, kk) =
          if i < 20 then ((b & c) | (~b & d), 0x5a827999)
          else if i < 40 then (b ^ c ^ d, 0x6ed9eba1)
          else if i < 60 then ((b & c) | (b & d) | (c & d), 0x8f1bbcdc)
          else (b ^ c ^ d, 0xca62c1d6)
        val t = Integer.rotateLeft(a, 5) + f + e + kk + w(i)
        e = d
        d = c
        c = Integer.rotateLeft(b, 30)
        b = a
        a = t
        i += 1
      h0 += a
      h1 += b
      h2 += c
      h3 += d
      h4 += e
      chunk += 64
    val out = new Array[Byte](20)
    Seq(h0, h1, h2, h3, h4).zipWithIndex.foreach { (h, j) =>
      out(4 * j) = (h >>> 24).toByte
      out(4 * j + 1) = (h >>> 16).toByte
      out(4 * j + 2) = (h >>> 8).toByte
      out(4 * j + 3) = h.toByte
    }
    out

/** Validates UTF-8 as it arrives, byte by byte (Unicode 15, table 3-7: no overlong forms, no surrogates, nothing beyond
  * U+10FFFF), so that a text message fails at its first bad byte (RFC 6455 8.1), even in the middle of a frame.
  */
private[websocket] final class Utf8Validator:
  private var need = 0
  private var lo   = 0x80
  private var hi   = 0xbf

  def reset(): Unit =
    need = 0
    lo = 0x80
    hi = 0xbf

  /** False at the first byte that cannot continue a well-formed sequence. */
  def feed(bytes: Array[Byte], from: Int, until: Int): Boolean =
    var i  = from
    var ok = true
    while ok && i < until do
      val b = bytes(i) & 0xff
      if need == 0 then
        if b < 0x80 then ()
        else if b >= 0xc2 && b <= 0xdf then { need = 1; lo = 0x80; hi = 0xbf }
        else if b == 0xe0 then { need = 2; lo = 0xa0; hi = 0xbf }
        else if (b >= 0xe1 && b <= 0xec) || b == 0xee || b == 0xef then { need = 2; lo = 0x80; hi = 0xbf }
        else if b == 0xed then { need = 2; lo = 0x80; hi = 0x9f }
        else if b == 0xf0 then { need = 3; lo = 0x90; hi = 0xbf }
        else if b >= 0xf1 && b <= 0xf3 then { need = 3; lo = 0x80; hi = 0xbf }
        else if b == 0xf4 then { need = 3; lo = 0x80; hi = 0x8f }
        else ok = false
      else if b < lo || b > hi then ok = false
      else
        need -= 1
        lo = 0x80
        hi = 0xbf
      i += 1
    ok

  /** Whether the bytes so far end on a character boundary. */
  def isComplete: Boolean = need == 0

private[websocket] object Utf8:
  def isValid(bytes: Array[Byte]): Boolean =
    val v = new Utf8Validator
    v.feed(bytes, 0, bytes.length) && v.isComplete

/** A growable byte array for a message or a control frame's payload. */
private[websocket] final class ByteBuffer(initial: Int):
  private var bytes = new Array[Byte](math.max(16, initial))
  private var size  = 0

  def length: Int = size

  def append(chunk: Array[Byte], from: Int, until: Int): Unit =
    val n = until - from
    if size + n > bytes.length then
      bytes = java.util.Arrays.copyOf(bytes, math.max(size + n, bytes.length * 2))
    System.arraycopy(chunk, from, bytes, size, n)
    size += n

  def toArray: Array[Byte] = java.util.Arrays.copyOf(bytes, size)

  def clear(): Unit =
    size = 0
    if bytes.length > 65536 then bytes = new Array[Byte](16)

/** What a [[FrameParser]] reports, in order: per frame `frameStart`, its payload in chunks (unmasked), `frameEnd`. */
private[websocket] trait FrameSink:
  def frameStart(fin: Boolean, opcode: Int, length: Long): Unit
  def payload(bytes: Array[Byte], from: Int, until: Int): Unit
  def frameEnd(): Unit

/** Reads frames from the bytes a client sends (RFC 6455 5.2), incrementally: a frame may arrive in any number of
  * chunks, a chunk may hold any number of frames. Checks what a frame alone can break (reserved bits, unknown opcodes,
  * control frames that are fragmented or longer than 125 bytes, a missing mask, a 64-bit length with its top bit set)
  * and throws [[ProtocolViolation]] with 1002; what needs the message (continuations, sizes, UTF-8) is the sink's.
  */
private[websocket] final class FrameParser(sink: FrameSink, requireMask: Boolean = true):
  private final val Head0   = 0
  private final val Head1   = 1
  private final val Length  = 2
  private final val MaskKey = 3
  private final val Payload = 4

  private var state       = Head0
  private var fin         = false
  private var opcode      = 0
  private var masked      = false
  private var lengthBytes = 0
  private var length      = 0L
  private val mask        = new Array[Byte](4)
  private var maskRead    = 0
  private var remaining   = 0L
  private var maskPos     = 0
  private var stopped     = false

  /** Reports nothing more, also of the chunk being read: the connection has closed or failed. */
  def stop(): Unit = stopped = true

  private def violate(message: String): Nothing = throw new ProtocolViolation(1002, message)

  def feed(data: Array[Byte]): Unit = feed(data, 0, data.length)

  def feed(data: Array[Byte], from: Int, until: Int): Unit =
    var i = from
    while i < until && !stopped do
      state match
        case Head0 =>
          val b = data(i) & 0xff
          i += 1
          fin = (b & 0x80) != 0
          if (b & 0x70) != 0 then violate("a reserved bit is set, and no extension was agreed")
          opcode = b & 0x0f
          if !Opcode.isKnown(opcode) then violate(s"reserved opcode $opcode")
          if Opcode.isControl(opcode) && !fin then violate("a fragmented control frame")
          state = Head1
        case Head1 =>
          val b = data(i) & 0xff
          i += 1
          masked = (b & 0x80) != 0
          if masked != requireMask then violate(if requireMask then "an unmasked frame from a client" else "a masked frame from a server")
          val len7 = b & 0x7f
          if Opcode.isControl(opcode) && len7 > 125 then violate("a control frame longer than 125 bytes")
          if len7 == 126 then { lengthBytes = 2; length = 0L; state = Length }
          else if len7 == 127 then { lengthBytes = 8; length = 0L; state = Length }
          else
            length = len7.toLong
            afterLength()
        case Length =>
          length = (length << 8) | (data(i) & 0xff).toLong
          i += 1
          lengthBytes -= 1
          if lengthBytes == 0 then
            if length < 0 then violate("a payload length with its most significant bit set")
            afterLength()
        case MaskKey =>
          mask(maskRead) = data(i)
          i += 1
          maskRead += 1
          if maskRead == 4 then startPayload()
        case _ =>
          val take  = math.min((until - i).toLong, remaining).toInt
          val chunk = java.util.Arrays.copyOfRange(data, i, i + take)
          if masked then
            var j = 0
            while j < take do
              chunk(j) = (chunk(j) ^ mask(maskPos & 3)).toByte
              maskPos += 1
              j += 1
          i += take
          remaining -= take
          sink.payload(chunk, 0, take)
          if remaining == 0 then
            state = Head0
            sink.frameEnd()

  private def afterLength(): Unit =
    if masked then
      maskRead = 0
      state = MaskKey
    else startPayload()

  private def startPayload(): Unit =
    remaining = length
    maskPos = 0
    sink.frameStart(fin, opcode, length)
    if remaining == 0 then
      state = Head0
      sink.frameEnd()
    else state = Payload

/** Writes frames as a server does (RFC 6455 5.2): whole, unmasked. */
private[websocket] object FrameWriter:
  def frame(opcode: Int, payload: Array[Byte]): Array[Byte] =
    val n    = payload.length
    val head = if n < 126 then 2 else if n < 65536 then 4 else 10
    val out  = new Array[Byte](head + n)
    out(0) = (0x80 | opcode).toByte
    if n < 126 then out(1) = n.toByte
    else if n < 65536 then
      out(1) = 126.toByte
      out(2) = (n >>> 8).toByte
      out(3) = n.toByte
    else
      out(1) = 127.toByte
      var k = 0
      while k < 8 do
        out(9 - k) = (n.toLong >>> (8 * k)).toByte
        k += 1
    System.arraycopy(payload, 0, out, head, n)
    out

  /** A close frame's payload: the code, then the phrase in UTF-8; none for no code (RFC 6455 5.5.1). */
  def closePayload(code: Int, reason: Array[Byte]): Array[Byte] =
    if code < 0 then Array.emptyByteArray
    else
      val out = new Array[Byte](2 + reason.length)
      out(0) = (code >>> 8).toByte
      out(1) = code.toByte
      System.arraycopy(reason, 0, out, 2, reason.length)
      out
