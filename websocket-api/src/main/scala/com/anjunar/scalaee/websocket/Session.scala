package com.anjunar.scalaee.websocket

import scala.collection.mutable
import scala.concurrent.Future

/** One open WebSocket connection as its endpoint sees it (docs/ARCHITECTURE.md 5.3; Jakarta's `Session`). Safe to use
  * from any thread: messages sent from several threads go out whole, one after the other.
  */
trait Session:
  /** Unique among the connections of this process. */
  def id: String

  /** Until the closing handshake begins: false after `close`, after the client's close frame, after a failure. */
  def isOpen: Boolean

  /** The path of the handshake as the client sent it, without the query, still encoded. */
  def requestUri: String

  def queryString: Option[String]

  /** The values of the path template's variables, decoded (5.2). */
  def pathParameters: Map[String, String]

  /** What the configurator put into the handshake's [[ServerEndpointConfig.userProperties]], then the endpoint's own:
    * one map per connection (5.4).
    */
  def userProperties: mutable.Map[String, Any]

  /** Sends `text` as one text message, after everything sent before. It never waits: a client that does not read holds
    * up nobody but itself. The future completes when the message is handed to the transport, on the JVM on a thread of
    * the connection's writer, and fails with an `IOException` when the session is not open, the write failed or more
    * waits for the client than the deployment allows (`setMaxUnsentBytes`), which ends the connection. Whoever sends
    * much waits for the future before sending more.
    */
  def sendText(text: String): Future[Unit]

  /** Starts the closing handshake with 1000 (`CloseCodes.NormalClosure`). */
  def close(): Unit

  /** Starts the closing handshake with `reason`: the close frame goes out, the connection closes when the client
    * answers or after the deployment's close time-out; `@OnClose` then gets `reason`. Does nothing when the session is
    * no longer open. Throws `IllegalArgumentException` for a code an endpoint may not send (1005, 1006, 1015, outside
    * 1000 to 4999) and for a phrase longer than 123 bytes in UTF-8.
    */
  def close(reason: CloseReason): Unit
