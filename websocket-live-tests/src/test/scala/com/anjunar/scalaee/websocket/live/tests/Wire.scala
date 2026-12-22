package com.anjunar.scalaee.websocket.live.tests

import scala.collection.mutable
import scala.concurrent.{Future, Promise}

import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.websocket.{CloseReason, Session}
import com.anjunar.scalaee.websocket.live.*
import com.anjunar.scalaee.websocket.live.spi.*

/** A client and an endpoint on a socket in memory, with a clock of the test's own: nothing happens before `run`. */
final class Wire(val world: World = new World):
  private val tasks  = mutable.Queue.empty[() => Unit]
  private var timers = Vector.empty[(Long, Int, () => Unit)]
  private var clock  = 0L
  private var serial = 0

  /** Every message, in order: `>` the client's, `<` the server's. */
  val log               = mutable.ArrayBuffer.empty[String]
  val reported          = mutable.ArrayBuffer.empty[Throwable]
  var connections       = Vector.empty[Connection]
  /** Whether a connection comes to be. */
  var reachable         = true
  /** Whether the client's side takes what is sent. */
  var takes             = true

  final class Connection(listener: LiveSocketListener) extends LiveSocket:
    val endpoint                          = new BoardsEndpoint(world)
    var closed: Option[Int]               = None
    val untaken                           = mutable.Queue.empty[Promise[Unit]]
    /** A connection that is gone without a word: nothing arrives any more, on either side. */
    var dead                              = false
    val session: Session = new Session:
      val id                                                     = "s"
      def isOpen                                                 = closed.isEmpty
      def requestUri                                             = "/live"
      def queryString                                            = None
      def pathParameters                                         = Map.empty
      val userProperties                                         = mutable.Map.empty
      def sendText(text: String): Future[Unit]                   =
        val taken = Promise[Unit]()
        if closed.nonEmpty then taken.failure(new java.io.IOException("closed"))
        else
          if !dead then
            log += s"< $text"
            tasks += (() => if closed.isEmpty then listener.onText(text))
          if takes then tasks += (() => { val _ = taken.trySuccess(()) }) else untaken += taken
        taken.future
      def close(): Unit                                          = close(CloseReason(com.anjunar.scalaee.websocket.CloseCodes.NormalClosure))
      def close(reason: CloseReason): Unit                       = cut(reason.code.code, reason.reasonPhrase)

    def send(text: String): Unit =
      if closed.isEmpty && !dead then
        log += s"> $text"
        tasks += (() => if closed.isEmpty then endpoint.message(text, session))
    def close(): Unit =
      if closed.isEmpty then
        closed = Some(1000)
        tasks += (() => endpoint.closed())
    def cut(code: Int = 1006, reason: String = ""): Unit =
      if closed.isEmpty then
        closed = Some(code)
        tasks += (() => { endpoint.closed(); listener.onClosed(code, reason) })

  val engine: LiveEngine = new LiveEngine:
    def connect(url: String, listener: LiveSocketListener): LiveSocket =
      val c = new Connection(listener)
      connections :+= c
      if reachable then tasks += (() => if c.closed.isEmpty then listener.onOpen())
      else c.cut()
      c
    def execute(task: () => Unit): Unit                  = tasks += task
    def schedule(millis: Long, task: () => Unit): () => Unit =
      serial += 1
      val timer = (clock + millis, serial, task)
      timers :+= timer
      () => timers = timers.filterNot(_ eq timer)
    def report(error: Throwable): Unit = reported += error

  val client = new LiveClient[Boards]("/live", JsonMapper.permitAll, engine)

  def run(): Wire =
    while tasks.nonEmpty do tasks.dequeue()()
    this

  /** Lets the time pass, a tenth of a second after the other. */
  def pass(millis: Long): Wire =
    val end = clock + millis
    run()
    while clock < end do
      clock += 100
      val (due, later) = timers.partition(_._1 <= clock)
      timers = later
      due.sortBy(t => (t._1, t._2)).foreach { t =>
        t._3()
        run()
      }
    this

  def last: Connection = connections.last

  /** The messages since the last call. */
  def said: Seq[String] =
    val s = log.toVector
    log.clear()
    s
