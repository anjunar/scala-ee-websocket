package com.anjunar.scalaee.websocket.live.internal

import scala.scalajs.js

import com.anjunar.scalaee.websocket.live.spi.{LiveEngine, LiveSocket, LiveSocketListener}

private[live] object Platform:
  def engine(executor: ((() => Unit) => Unit) | Null): LiveEngine = new WebSocketEngine(executor)

/** The `WebSocket` of a browser or of Node.js. */
private final class WebSocketEngine(executor: ((() => Unit) => Unit) | Null) extends LiveEngine:
  import js.Dynamic.global

  def execute(task: () => Unit): Unit =
    if executor == null then
      try task()
      catch case t: Throwable => report(t)
    else executor.nn(task)

  def schedule(millis: Long, task: () => Unit): () => Unit =
    val timer = global.setTimeout(() => execute(task), millis.toDouble)
    () =>
      val _ = global.clearTimeout(timer)

  def report(error: Throwable): Unit = global.console.error(error.toString)

  def connect(url: String, listener: LiveSocketListener): LiveSocket =
    val socket = js.Dynamic.newInstance(global.WebSocket)(absolute(url))
    socket.onopen = (_: js.Any) => listener.onOpen()
    socket.onmessage = (event: js.Dynamic) => if js.typeOf(event.data) == "string" then listener.onText(event.data.asInstanceOf[String])
    socket.onclose = (event: js.Dynamic) => listener.onClosed(event.code.asInstanceOf[Int], event.reason.asInstanceOf[String])
    // `close` follows, which says as much: a page is not told why.
    socket.onerror = (_: js.Any) => ()
    new LiveSocket:
      def send(text: String): Unit = if socket.readyState.asInstanceOf[Int] == 1 then
        val _ = socket.send(text)
      def close(): Unit =
        val _ = socket.close()

  /** The address of a path beside the page, for the browsers that do not resolve one themselves. */
  private def absolute(url: String): String =
    if js.typeOf(global.location) == "undefined" || url.startsWith("ws:") || url.startsWith("wss:") then url
    else
      val address = js.Dynamic.newInstance(global.URL)(url, global.location.href)
      address.protocol = if address.protocol.asInstanceOf[String] == "https:" then "wss:" else "ws:"
      address.href.asInstanceOf[String]
