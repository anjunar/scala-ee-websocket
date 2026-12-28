package com.anjunar.scalaee.websocket.tests.programmatic

import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.websocket.*
import scala.collection.mutable.ArrayBuffer

final class RoomSocket extends Endpoint:
  val events = ArrayBuffer.empty[String]

  override def onOpen(session: Session): Unit = events += s"open ${session.pathParameters("room")}"
  override def onText(session: Session, text: String): Unit =
    events += s"message $text"
    val _ = session.sendText(s"echo $text")
  override def onClose(session: Session, reason: CloseReason): Unit = events += "close"

object Routes extends SocketRouteSource:
  def routes: Vector[SocketRoute] = Vector(SocketRoute(Reflection.of[RoomSocket], "/values/{room}", maxMessageSize = 32))
