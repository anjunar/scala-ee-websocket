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
