package com.anjunar.scalaee.websocket.tests.fixtures

import scala.collection.mutable

import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.websocket.*

/** The endpoints of the unit tests (docs/ARCHITECTURE.md 8.1). Main sources, so that Reflection's plug-in describes
  * them (it generates for `Compile`).
  */
@ServerEndpoint("/rooms/{room}")
class RoomEndpoint:
  val events = mutable.ArrayBuffer.empty[String]

  @OnOpen
  def open(session: Session, @PathParam("room") room: String, config: ServerEndpointConfig): Unit =
    events += s"open $room ${config.path} ${session.userProperties.getOrElse("who", "-")}"

  @OnMessage(maxMessageSize = 32L)
  def message(text: String, session: Session): Unit =
    events += s"message $text"
    text match
      case "boom"  => throw new IllegalStateException("boom")
      case "close" => session.close(CloseReason(CloseCodes.ViolatedPolicy, "asked to"))
      case _       => session.sendText(s"echo $text")

  @OnClose
  def closed(reason: CloseReason, @PathParam("room") room: String): Unit =
    events += s"close $room ${reason.code.code} ${reason.reasonPhrase}"

  @OnError
  def failed(session: Session, error: Throwable): Unit = events += s"error ${error.getMessage}"

/** Only `@OnOpen`: a text message closes with 1003. */
@ServerEndpoint("/quiet")
class QuietEndpoint:
  @OnOpen
  def open(): Unit = ()

/** Puts a value into the handshake's user properties. `@reflect`: under `reflectionScope := Annotated` a class that only
  * an annotation's argument names is not described otherwise (WS107).
  */
@reflect
class WhoConfigurator extends ServerEndpointConfig.Configurator:
  override def modifyHandshake(config: ServerEndpointConfig, request: HandshakeRequest, response: HandshakeResponse): Unit =
    config.userProperties.update("who", request.header("X-Who").getOrElse("nobody"))
    // The header map ignores the case of names, on every platform.
    response.setHeader("X-Who-Seen", if request.headers.get("x-wHO").isDefined then "yes" else "no")

@ServerEndpoint(value = "/who", configurator = classOf[WhoConfigurator])
class WhoEndpoint:
  @OnMessage
  def message(text: String, session: Session): Unit =
    session.sendText(session.userProperties.getOrElse("who", "?").toString)

/** An endpoint whose session a test sends to from outside (docs/ARCHITECTURE.md 6.5): what it hears goes to the
  * companion, which the test reads. Not [[FloodEndpoint]], whose suite runs beside this one's in the same process.
  */
@ServerEndpoint("/pushed")
class PushedEndpoint:
  @OnOpen
  def open(session: Session): Unit =
    PushedEndpoint.session = session
    PushedEndpoint.record("open")

  @OnClose
  def closed(reason: CloseReason): Unit = PushedEndpoint.record(s"close ${reason.code.code} ${reason.reasonPhrase}")

  @OnError
  def failed(error: Throwable): Unit = PushedEndpoint.record(s"error ${error.getMessage}")

object PushedEndpoint:
  @volatile var session: Session = null
  private val events              = mutable.ArrayBuffer.empty[String]

  def record(event: String): Unit = events.synchronized { events += event; () }
  def seen: Seq[String]           = events.synchronized(events.toSeq)

/** The endpoint of the write time-out's test over sockets (docs/ARCHITECTURE.md 8): "flood" sends 64 KiB messages until
  * a send fails, to a client that takes nothing. What it hears goes to the companion, which the test reads.
  */
@ServerEndpoint("/flood")
class FloodEndpoint:
  @OnOpen
  def open(session: Session): Unit =
    FloodEndpoint.session = session
    FloodEndpoint.record("open")

  @OnMessage
  def message(text: String, session: Session): Unit =
    if text == "flood" then FloodEndpoint.flood(session)

  @OnClose
  def closed(reason: CloseReason): Unit = FloodEndpoint.record(s"close ${reason.code.code} ${reason.reasonPhrase}")

  @OnError
  def failed(error: Throwable): Unit = FloodEndpoint.record(s"error ${error.getMessage}")

object FloodEndpoint:
  @volatile var session: Session = null
  private val events              = mutable.ArrayBuffer.empty[String]

  def record(event: String): Unit = events.synchronized { events += event; () }
  def seen: Seq[String]           = events.synchronized(events.toSeq)
  def reset(): Unit =
    session = null
    events.synchronized(events.clear())

  /** Sends until a send fails (at most `budget` messages of 64 KiB), each after the last one's future, then records how
    * it failed.
    */
  def flood(session: Session, budget: Int = 4096): Unit =
    val chunk = "x" * (64 * 1024)
    var left  = budget
    var going = true
    while going && left > 0 do
      val sent = session.sendText(chunk)
      left -= 1
      sent.value match
        case Some(scala.util.Success(_)) => ()
        case Some(scala.util.Failure(t)) =>
          record(s"send failed ${t.getClass.getSimpleName}")
          going = false
        case None =>
          going = false
          sent.onComplete {
            case scala.util.Success(_) => flood(session, left)
            case scala.util.Failure(t) => record(s"send failed ${t.getClass.getSimpleName}")
          }(scala.concurrent.ExecutionContext.parasitic)
