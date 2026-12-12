package com.anjunar.scalaee.websocket.internal

import com.anjunar.scalaee.http.{UpgradeIdleTimeoutException, UpgradedConnection}
import com.anjunar.scalaee.servlet.container.ProtocolUpgrade
import com.anjunar.scalaee.servlet.http.HttpServletRequest

/** Scala EE Servlet's upgrade seam of 1.1 (A-S5; docs/ARCHITECTURE.md 6.3, 7.1): `ProtocolUpgrade` switches the
  * request, its `UpgradedConnection` is the [[Transport]], the exchange's scheduler gives the timers and its error
  * listener the reports.
  */
private[websocket] object ServletSeam:
  def upgrade(request: HttpServletRequest)(listener: Transport => Unit): Unit =
    ProtocolUpgrade.upgrade(request, "websocket")(connection => listener(new SeamTransport(connection)))

  def timers(request: HttpServletRequest): Timers =
    val scheduler = exchange(request).scheduler
    new Timers:
      def schedule(millis: Long)(task: () => Unit): () => Unit =
        val c = scheduler.schedule(millis)(task)
        () => c.cancel()

  def reporter(request: HttpServletRequest): Throwable => Unit =
    val e = exchange(request)
    t => e.reportError(t)

  def report(request: HttpServletRequest, t: Throwable): Unit = reporter(request)(t)

  private def exchange(request: HttpServletRequest) =
    ProtocolUpgrade.exchange(request).getOrElse(throw new IllegalStateException("not a request of Scala EE Servlet"))

  private final class SeamTransport(connection: UpgradedConnection) extends Transport:
    def onData(data: Array[Byte] => Unit, end: () => Unit, error: Throwable => Unit): Unit =
      connection.onData(data, end, {
        case idle: UpgradeIdleTimeoutException => error(new IdleTimeout(idle.millis))
        case t                                 => error(t)
      })
    def write(bytes: Array[Byte], done: () => Unit, error: Throwable => Unit): Unit = connection.write(bytes, done, error)
    def close(): Unit                                                               = connection.close()
    def writeBlocks: Boolean                                                        = connection.writeBlocks
    def pause(): Unit                                                               = connection.pause()
    def resume(): Unit                                                              = connection.resume()
    def setIdleTimeout(millis: Long): Unit                                          = connection.setIdleTimeout(millis)
    def onShutdown(hook: () => Unit): Unit                                          = connection.onShutdown(hook)
