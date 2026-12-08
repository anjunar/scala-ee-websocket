package com.anjunar.scalaee.websocket.internal

import com.anjunar.scalaee.servlet.http.HttpServletRequest

/** A placeholder while the build compiles against Scala EE Servlet 1.0, whose upgrade API lacks what the protocol
  * needs (F-AS10): the protocol and the endpoints are built and tested without a server until Servlet 1.1's seam
  * (A-S5) is published; then `scala-servlet-1.1` replaces this file.
  */
private[websocket] object ServletSeam:
  private def missing: Nothing =
    throw new UnsupportedOperationException("WebSocket handshakes need Scala EE Servlet 1.1's upgrade seam (A-S5)")

  def upgrade(request: HttpServletRequest)(listener: Transport => Unit): Unit = missing
  def timers(request: HttpServletRequest): Timers                            = missing
  def reporter(request: HttpServletRequest): Throwable => Unit               = missing
  def report(request: HttpServletRequest, t: Throwable): Unit                = missing
