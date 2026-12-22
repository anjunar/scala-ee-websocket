package com.anjunar.scalaee.websocket.live.spi

import com.anjunar.scalaee.websocket.live.internal.Platform

/** What a [[com.anjunar.scalaee.websocket.live.LiveClient]] needs of its platform (docs/ARCHITECTURE.md 12.4): sockets, a timer, and
  * one execution on which everything of the client happens. A test gives one of its own.
  */
trait LiveEngine:
  /** Opens a WebSocket to `url`, which may be a path where the platform has a page. The listener is told on any thread;
    * a connection that cannot be made is `onClosed`.
    */
  def connect(url: String, listener: LiveSocketListener): LiveSocket

  /** Runs `task` on the client's execution, after the tasks before it and one at a time. The models are written there:
    * a program whose models belong to a thread, that of its user interface, runs the tasks there.
    */
  def execute(task: () => Unit): Unit

  /** Runs `task` on the client's execution after `millis`; the function given back cancels it. */
  def schedule(millis: Long, task: () => Unit): () => Unit

  /** What nobody asked for: the exception of a listener that a change of a model called, for example. */
  def report(error: Throwable): Unit

/** A socket that `connect` opened. */
trait LiveSocket:
  /** Sends a text message; ignored once the socket is closed. */
  def send(text: String): Unit

  /** Closes it, however far it is; `onClosed` may follow. */
  def close(): Unit

/** Told what happens on a socket, in order. */
trait LiveSocketListener:
  def onOpen(): Unit
  def onText(text: String): Unit

  /** The connection is over, or never came to be: once, the last call. 1006 where the server said nothing. */
  def onClosed(code: Int, reason: String): Unit

object LiveEngine:
  /** The platform's: the `WebSocket` of a browser or of Node.js; on the JVM that of `java.net.http`, with a thread of the
    * client's own on which the models are written.
    */
  def default: LiveEngine = Platform.engine(null)

  /** As `default`, with the models written by `executor`: `LiveEngine.on(task => Platform.runLater(() => task()))` for
    * JavaFX. It has to run the tasks one after the other, in the order they come.
    */
  def on(executor: (() => Unit) => Unit): LiveEngine = Platform.engine(executor)
