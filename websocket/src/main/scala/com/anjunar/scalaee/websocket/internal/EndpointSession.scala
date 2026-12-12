package com.anjunar.scalaee.websocket.internal

import java.util.concurrent.atomic.AtomicLong

import scala.collection.mutable
import scala.concurrent.Future
import scala.util.control.NonFatal

import com.anjunar.scalaee.servlet.container.InstanceHandle
import com.anjunar.scalaee.websocket.*

/** One connection of one endpoint (docs/ARCHITECTURE.md 7.2): the [[Session]] its methods see, and the handler that
  * turns the connection's events into calls of `@OnOpen`, `@OnMessage`, `@OnError` and `@OnClose`. A method that
  * throws is reported to `@OnError`, and the connection closes with 1011; the instance is released after `@OnClose`.
  */
private[websocket] final class EndpointSession(
    model: EndpointModel,
    handle: InstanceHandle[Any],
    config: ServerEndpointConfig,
    connection: Connection,
    val requestUri: String,
    val queryString: Option[String],
    val pathParameters: Map[String, String],
    log: (String, Throwable) => Unit,
    ended: () => Unit = () => ()
) extends Session
    with ConnectionHandler:
  val id: String                               = EndpointSession.nextId()
  val userProperties: mutable.Map[String, Any] = config.userProperties
  private val instance                         = handle.instance

  def isOpen: Boolean                       = connection.isOpen
  def sendText(text: String): Future[Unit]  = connection.sendText(text)
  def close(): Unit                         = close(CloseReason(CloseCodes.NormalClosure))
  def close(reason: CloseReason): Unit      = connection.close(reason)

  override def toString: String = s"Session($id, ${model.template.path})"

  /** `@OnOpen`, before the connection reads (Connection.start). */
  def opened(): Unit = model.onOpen.foreach(call(_, CallValues(this, config)))

  def onText(text: String): Unit = model.onMessage match
    case Some(callback) => call(callback, CallValues(this, config, text = text))
    case None           => connection.close(CloseReason(CloseCodes.CannotAccept, "this endpoint takes no text messages"))

  def onBinary(bytes: Array[Byte]): Unit =
    connection.close(CloseReason(CloseCodes.CannotAccept, "this endpoint takes no binary messages"))

  def onError(error: Throwable): Unit = reportError(error)

  def onClose(reason: CloseReason): Unit =
    ended()
    try model.onClose.foreach(c => invoke(c, CallValues(this, config, reason = reason)))
    finally
      try handle.release()
      catch case NonFatal(t) => log(s"$this: releasing the endpoint failed", t)

  private def call(callback: Callback, values: CallValues): Unit =
    try callback.call(instance, values)
    catch
      case NonFatal(t) =>
        reportError(t)
        if isOpen then
          connection.close(CloseReason(CloseCodes.UnexpectedCondition, Connection.truncated(s"${callback.method.name} failed")))

  private def invoke(callback: Callback, values: CallValues): Unit =
    try callback.call(instance, values)
    catch case NonFatal(t) => reportError(t)

  private def reportError(error: Throwable): Unit = model.onError match
    case Some(callback) =>
      try callback.call(instance, CallValues(this, config, error = error))
      catch case NonFatal(t) => log(s"$this: @OnError ${callback.method.name} threw", t)
    case None => log(s"$this: ${error.getMessage}", error)

private[websocket] object EndpointSession:
  private val ids = new AtomicLong

  private def nextId(): String = java.lang.Long.toHexString(ids.incrementAndGet())

