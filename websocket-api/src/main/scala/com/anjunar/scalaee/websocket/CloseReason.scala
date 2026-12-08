package com.anjunar.scalaee.websocket

/** A status code of a close frame (RFC 6455 7.4; docs/ARCHITECTURE.md 5.3). The registered ones are in [[CloseCodes]];
  * 3000 to 4999 belong to libraries and applications.
  */
final case class CloseCode(code: Int):
  override def toString: String = CloseCodes.names.get(code).fold(code.toString)(n => s"$code $n")

/** The codes of RFC 6455 7.4.1 and the IANA registry, by Jakarta's names in Scala's case. */
object CloseCodes:
  val NormalClosure       = CloseCode(1000)
  val GoingAway           = CloseCode(1001)
  val ProtocolError       = CloseCode(1002)
  val CannotAccept        = CloseCode(1003)
  /** Never sent: what `@OnClose` sees when the client's close frame had no code. */
  val NoStatusCode        = CloseCode(1005)
  /** Never sent: what `@OnClose` sees when the connection ended without a close frame. */
  val ClosedAbnormally    = CloseCode(1006)
  val NotConsistent       = CloseCode(1007)
  val ViolatedPolicy      = CloseCode(1008)
  val TooBig              = CloseCode(1009)
  val NoExtension         = CloseCode(1010)
  val UnexpectedCondition = CloseCode(1011)
  val ServiceRestart      = CloseCode(1012)
  val TryAgainLater       = CloseCode(1013)
  /** Never sent: the TLS handshake failed. */
  val TlsHandshakeFailure = CloseCode(1015)

  private[websocket] val names: Map[Int, String] = Map(
    1000 -> "NormalClosure", 1001 -> "GoingAway", 1002 -> "ProtocolError", 1003 -> "CannotAccept",
    1005 -> "NoStatusCode", 1006 -> "ClosedAbnormally", 1007 -> "NotConsistent", 1008 -> "ViolatedPolicy",
    1009 -> "TooBig", 1010 -> "NoExtension", 1011 -> "UnexpectedCondition", 1012 -> "ServiceRestart",
    1013 -> "TryAgainLater", 1015 -> "TlsHandshakeFailure"
  )

  /** Whether a close frame may carry `code` on the wire (RFC 6455 7.4.1, 7.4.2): the registered codes but 1004, 1005,
    * 1006 and 1015, and 3000 to 4999.
    */
  def isValidOnTheWire(code: Int): Boolean =
    (code >= 1000 && code <= 1003) || (code >= 1007 && code <= 1014) || (code >= 3000 && code <= 4999)

/** Why a connection closed (docs/ARCHITECTURE.md 5.3; Jakarta's `CloseReason`): the code and the phrase of a close
  * frame, at most 123 bytes in UTF-8 when it is sent.
  */
final case class CloseReason(code: CloseCode, reasonPhrase: String = ""):
  override def toString: String = if reasonPhrase.isEmpty then code.toString else s"$code: $reasonPhrase"
