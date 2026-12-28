package com.anjunar.scalaee.websocket

import com.anjunar.scalaee.reflection.{ClassDescriptor, ObjectDescriptor, Reflection}
import com.anjunar.scalaee.reflection.annotation.reflect

/** An endpoint whose lifecycle is expressed with ordinary Scala overrides. A route supplies its path. Every subclass
  * is described under Reflection's Annotated scope so an application needs no endpoint annotation.
  */
@reflect trait Endpoint:
  def onOpen(session: Session): Unit = ()
  def onText(session: Session, text: String): Unit = ()
  def onClose(session: Session, reason: CloseReason): Unit = ()
  def onError(session: Session, error: Throwable): Unit = ()

final case class SocketRoute(
    descriptor: ClassDescriptor[? <: Endpoint],
    path: String,
    maxMessageSize: Long = -1L,
    configurator: Option[ClassDescriptor[? <: ServerEndpointConfig.Configurator]] = None,
    position: String = ""
)

@reflect trait SocketRouteSource:
  def routes: Vector[SocketRoute]

object SocketRouteSource:
  def discovered: Vector[SocketRoute] = Reflection.registry.subtypesOf[SocketRouteSource].collect {
    case o: ObjectDescriptor[?] => o.instance.asInstanceOf[SocketRouteSource].routes
  }.flatten.toVector
