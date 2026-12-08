package com.anjunar.scalaee.websocket.tests

import scala.collection.mutable

import com.anjunar.scalaee.websocket.internal.*

class CodecSuite extends munit.FunSuite:

  test("the accept value of RFC 6455 1.3's example") {
    assertEquals(Accept.of("dGhlIHNhbXBsZSBub25jZQ=="), "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")
    assert(Accept.isValidKey("dGhlIHNhbXBsZSBub25jZQ=="))
    assert(!Accept.isValidKey("dGhlIHNhbXBsZQ=="))
    assert(!Accept.isValidKey("not base64 at all !!!!!!"))
  }

  test("SHA-1 of FIPS 180's examples") {
    def sha(s: String) = Sha1.digest(s.getBytes("UTF-8")).map(b => f"${b & 0xff}%02x").mkString
    assertEquals(sha("abc"), "a9993e364706816aba3e25717850c26c9cd0d89d")
    assertEquals(sha(""), "da39a3ee5e6b4b0d3255bfef95601890afd80709")
    assertEquals(sha("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"), "84983e441c3bd26ebaae4aa1f95129e5e54670f1")
    assertEquals(sha("a" * 1000), "291e9a6c66994949b57ba5e650361e98fc36b1ba")
  }

  private def bytes(xs: Int*): Array[Byte] = xs.map(_.toByte).toArray

  test("UTF-8: well-formed sequences") {
    for s <- Seq("", "Hello", "κόσμε", "日本語", "😀 smile", "\u0000\u007f\u0080߿ࠀ￿") do
      assert(Utf8.isValid(s.getBytes("UTF-8")), s)
    assert(Utf8.isValid(bytes(0xf4, 0x8f, 0xbf, 0xbf)), "U+10FFFF")
  }

  test("UTF-8: ill-formed sequences fail at their first bad byte") {
    val bad = Seq(
      bytes(0xc0, 0x80) -> 0,           // overlong NUL
      bytes(0xe0, 0x80, 0x80) -> 1,     // overlong
      bytes(0xed, 0xa0, 0x80) -> 1,     // a surrogate
      bytes(0xf4, 0x90, 0x80, 0x80) -> 1, // beyond U+10FFFF
      bytes(0xf8, 0x88, 0x80, 0x80, 0x80) -> 0,
      bytes(0x41, 0x80) -> 1,           // a lone continuation byte
      bytes(0xce, 0xba, 0xe1, 0xbd, 0xb9, 0xcf, 0x83, 0xce, 0xbc, 0xce, 0xb5, 0xed, 0xa0, 0x80, 0x65) -> 12
    )
    for (b, at) <- bad do
      val v = new Utf8Validator
      assert(v.feed(b, 0, at), s"${hex(b)} accepted up to $at")
      val w = new Utf8Validator
      assert(!w.feed(b, 0, at + 1), s"${hex(b)} refused at $at")
    val cut = new Utf8Validator
    assert(cut.feed(bytes(0xe6, 0x97), 0, 2))
    assert(!cut.isComplete, "ends inside a character")
  }

  private final class Collect extends FrameSink:
    val frames                                                = mutable.ArrayBuffer.empty[String]
    private val buf                                           = new ByteBuffer(4)
    private var head                                          = ""
    def frameStart(fin: Boolean, opcode: Int, length: Long): Unit = { head = s"$opcode/$fin/$length"; buf.clear() }
    def payload(b: Array[Byte], from: Int, until: Int): Unit  = buf.append(b, from, until)
    def frameEnd(): Unit                                      = frames += s"$head ${new String(buf.toArray, "UTF-8")}"

  test("frames of RFC 6455 5.7, whole and byte by byte") {
    val masked = bytes(0x81, 0x85, 0x37, 0xfa, 0x21, 0x3d, 0x7f, 0x9f, 0x4d, 0x51, 0x58)
    val whole  = new Collect
    new FrameParser(whole).feed(masked)
    assertEquals(whole.frames.toSeq, Seq("1/true/5 Hello"))
    val single = new Collect
    val p      = new FrameParser(single)
    masked.foreach(b => p.feed(Array(b)))
    assertEquals(single.frames.toSeq, Seq("1/true/5 Hello"))
    val fragments = new Collect
    new FrameParser(fragments, requireMask = false).feed(bytes(0x01, 0x03, 0x48, 0x65, 0x6c, 0x80, 0x02, 0x6c, 0x6f))
    assertEquals(fragments.frames.toSeq, Seq("1/false/3 Hel", "0/true/2 lo"))
  }

  test("lengths of 16 and 64 bits, and two frames in one chunk") {
    val c   = new Collect
    val big = "x" * 300
    val two = ClientFrames.text(big) ++ ClientFrames.text("y" * 70000)
    new FrameParser(c).feed(two)
    assertEquals(c.frames.map(_.take(12)).toSeq, Seq("1/true/300 x", "1/true/70000"))
  }

  test("the writer's lengths") {
    assertEquals(hex(FrameWriter.frame(Opcode.Text, "Hello".getBytes("UTF-8"))), "81 05 48 65 6c 6c 6f")
    assertEquals(hex(FrameWriter.frame(Opcode.Binary, new Array[Byte](256)).take(4)), "82 7e 01 00")
    assertEquals(hex(FrameWriter.frame(Opcode.Binary, new Array[Byte](65536)).take(10)), "82 7f 00 00 00 00 00 01 00 00")
  }

  test("what a frame alone breaks: 1002") {
    def violation(frame: Array[Byte]): String =
      try
        new FrameParser(new Collect).feed(frame)
        "none"
      catch case v: ProtocolViolation => s"${v.code} ${v.getMessage}"
    assertEquals(violation(ClientFrames.frame(Opcode.Text, Array[Byte](1), masked = false)), "1002 an unmasked frame from a client")
    assertEquals(violation(ClientFrames.frame(Opcode.Text, Array[Byte](1), rsv = 4)), "1002 a reserved bit is set, and no extension was agreed")
    assertEquals(violation(ClientFrames.frame(3, Array[Byte](1))), "1002 reserved opcode 3")
    assertEquals(violation(ClientFrames.frame(11, Array[Byte]())), "1002 reserved opcode 11")
    assertEquals(violation(ClientFrames.frame(Opcode.Ping, Array[Byte](), fin = false)), "1002 a fragmented control frame")
    assertEquals(violation(ClientFrames.frame(Opcode.Ping, new Array[Byte](126))), "1002 a control frame longer than 125 bytes")
    assertEquals(violation(bytes(0x82, 0xff, 0x80, 0, 0, 0, 0, 0, 0, 0)), "1002 a payload length with its most significant bit set")
  }
