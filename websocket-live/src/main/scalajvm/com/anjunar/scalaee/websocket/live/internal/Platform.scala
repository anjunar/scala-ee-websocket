package com.anjunar.scalaee.websocket.live.internal

import java.net.URI
import java.net.http.{HttpClient, WebSocket}
import java.util.concurrent.{CompletableFuture, CompletionStage, Executors, ScheduledExecutorService, TimeUnit}

import scala.collection.mutable
import scala.util.control.NonFatal

import com.anjunar.scalaee.websocket.live.spi.{LiveEngine, LiveSocket, LiveSocketListener}

private[live] object Platform:
  def engine(executor: ((() => Unit) => Unit) | Null): LiveEngine = new JdkEngine(executor)

  // Shared by all engines, made with the first: a daemon thread that only hands tasks on, and the JDK's client.
  private object Shared:
    val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform.daemon.name("live-timer").factory)
    val http: HttpClient                = HttpClient.newHttpClient()

  /** The JDK's WebSocket. */
  private final class JdkEngine(executor: ((() => Unit) => Unit) | Null) extends LiveEngine:
    // The client's own execution: a virtual thread for as long as there are tasks.
    private val lock    = new Object
    private val tasks   = mutable.Queue.empty[() => Unit]
    private var running = false

    def execute(task: () => Unit): Unit =
      if executor != null then executor.nn(() => guarded(task))
      else
        val start = lock.synchronized {
          tasks += task
          val s = !running
          running = true
          s
        }
        if start then
          val _ = Thread.startVirtualThread(() => drain())

    private def drain(): Unit =
      var task = next()
      while task != null do
        guarded(task.nn)
        task = next()

    private def next(): (() => Unit) | Null = lock.synchronized {
      if tasks.nonEmpty then tasks.dequeue()
      else
        running = false
        null
    }

    private def guarded(task: () => Unit): Unit =
      try task()
      catch case NonFatal(t) => report(t)

    def schedule(millis: Long, task: () => Unit): () => Unit =
      val later: Runnable = () => execute(task)
      val timer           = Shared.timer.schedule(later, millis, TimeUnit.MILLISECONDS)
      () =>
        val _ = timer.cancel(false)

    def report(error: Throwable): Unit = error.printStackTrace()

    def connect(url: String, listener: LiveSocketListener): LiveSocket =
      val socket = new JdkSocket(listener)
      Shared.http.newWebSocketBuilder().buildAsync(URI.create(url), socket).whenComplete((_, failure) => if failure != null then socket.over(1006, failure.toString))
      socket

  /** One socket. The JDK takes one message at a time, so what is sent waits for what was sent before. */
  private final class JdkSocket(listener: LiveSocketListener) extends LiveSocket, WebSocket.Listener:
    private val text                               = new java.lang.StringBuilder
    private var socket: WebSocket | Null           = null
    private var isOver                             = false
    private var sending: CompletableFuture[Any]    = CompletableFuture.completedFuture(null)

    override def onOpen(ws: WebSocket): Unit =
      val closed = synchronized {
        socket = ws
        isOver
      }
      if closed then ws.abort()
      else
        listener.onOpen()
        ws.request(1)

    override def onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage[?] | Null =
      text.append(data)
      if last then
        val whole = text.toString
        text.setLength(0)
        listener.onText(whole)
      ws.request(1)
      null

    override def onClose(ws: WebSocket, code: Int, reason: String): CompletionStage[?] | Null =
      over(code, reason)
      null

    override def onError(ws: WebSocket, error: Throwable): Unit = over(1006, error.toString)

    def over(code: Int, reason: String): Unit =
      val first = synchronized {
        val f = !isOver
        isOver = true
        f
      }
      if first then listener.onClosed(code, reason)

    def send(message: String): Unit = synchronized {
      val ws = socket
      if ws != null && !isOver then
        sending = sending.handle((_, _) => null).thenCompose(_ => ws.nn.sendText(message, true).asInstanceOf[CompletionStage[Any]])
    }

    def close(): Unit =
      val ws = synchronized {
        isOver = true
        socket
      }
      // Not a closing handshake that waits for the other side: the client is done with it.
      if ws != null then
        val goodbye = synchronized(sending).handle((_, _) => null).thenCompose(_ => ws.nn.sendClose(WebSocket.NORMAL_CLOSURE, "").asInstanceOf[CompletionStage[Any]])
        val _       = goodbye.orTimeout(1, TimeUnit.SECONDS).whenComplete((_, _) => Shared.timer.schedule((() => ws.nn.abort()): Runnable, 1, TimeUnit.SECONDS))
