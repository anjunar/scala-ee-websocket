package com.anjunar.scalaee.websocket.internal

import scala.collection.mutable

import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpSession, HttpSessionEvent, HttpSessionListener}
import com.anjunar.scalaee.websocket.{CloseCodes, CloseReason}

/** The connections that a signed-in user opened within one HTTP session, kept in the session under
  * [[SessionConnections.Key]] (docs/ARCHITECTURE.md 7.1; Jakarta WebSocket 7.2): they end with it, so that a logout or
  * an expiry also ends what the user's pages still receive.
  */
private[websocket] final class SessionConnections:
  private val open  = mutable.LinkedHashSet.empty[Connection]
  private var ended = false

  /** Adds `connection`, or closes it where the session ended meanwhile. */
  def add(connection: Connection): Unit =
    if synchronized { if !ended then open += connection; ended } then SessionConnections.close(connection)

  def remove(connection: Connection): Unit = synchronized { val _ = open.remove(connection) }

  def end(): Unit =
    val all = synchronized {
      ended = true
      val a = open.toList
      open.clear()
      a
    }
    all.foreach(SessionConnections.close)

private[websocket] object SessionConnections:
  val Key = "com.anjunar.scalaee.websocket.connections"

  private def close(connection: Connection): Unit =
    connection.close(CloseReason(CloseCodes.ViolatedPolicy, "the HTTP session ended"))

  /** The session's connections if the handshake `request` comes from a signed-in user with a session. */
  def of(request: HttpServletRequest): Option[SessionConnections] =
    if request.userPrincipal.isEmpty then None else request.getSession(false).map(in)

  private def in(session: HttpSession): SessionConnections = synchronized {
    session.getAttribute(Key) match
      case Some(c: SessionConnections) => c
      case _ =>
        val c = new SessionConnections
        session.setAttribute(Key, c)
        c
  }

  /** Ends the connections of a session that is invalidated or expires; its attributes are still there. */
  final class Listener extends HttpSessionListener:
    override def sessionDestroyed(event: HttpSessionEvent): Unit =
      event.session.getAttribute(Key) match
        case Some(c: SessionConnections) => c.end()
        case _                           => ()
