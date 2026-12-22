package com.anjunar.scalaee.websocket.live

import scala.collection.mutable
import scala.concurrent.{Future, Promise}
import scala.util.control.NonFatal

import com.anjunar.scalaee.json.Json
import com.anjunar.scalaee.json.mapper.{JsonMapper, MergeOptions, WriteOptions}
import com.anjunar.scalaee.property.{Property, ReadOnlyProperty}
import com.anjunar.scalaee.websocket.live.internal.Delta
import com.anjunar.scalaee.websocket.live.spi.{LiveEngine, LiveSocket, LiveSocketListener}

/** How a followed model stands (docs/ARCHITECTURE.md 12.4). */
enum LiveState:
  /** Its first state has not come yet. */
  case Connecting

  /** It is as the server's. */
  case Live

  /** The connection is lost: the model is as it was then. The client connects again by itself. */
  case Lost

  /** The server closed the model: it stays as it is. */
  case Ended

  /** The server refused it, `LiveRefusedException`, or it could not be written into the page's model. */
  case Failed(cause: Throwable)

/** A model that follows the server's, until `close()`. */
trait Following[T] extends AutoCloseable:
  /** The model given to `follow`. */
  def model: T

  def state: ReadOnlyProperty[LiveState]

  /** Completes with the model once its first state is written into it; fails where it never will be. */
  def ready: Future[T]

  /** The model is no longer written. The last one that closes ends the connection. */
  def close(): Unit

/** Follows the models of the contract `C` that the endpoint at `url` serves (docs/ARCHITECTURE.md 12.4):
  *
  * {{{
  * val live  = new LiveClient[Boards]("/live", mapper)
  * val board = live.follow(_.board(id), new Board)   // board.model's properties are the server's from now on
  * board.close()                                     // when the page is left
  * }}}
  *
  * All of a client's models share one connection, which is made for the first and made again when it is lost: after a
  * second, then after twice the time, up to half a minute. The server then sends each state anew, so nothing is missed.
  * What a state writes into a model is what differs from the state before, in one batch.
  *
  * `mapper` reads the states; in a browser one built with `AccessControl.permitAll`. The models are written on the
  * engine's execution: in a browser the page's, on the JVM a thread of the client's own unless [[LiveEngine.on]] names
  * another.
  */
final class LiveClient[C](url: String, mapper: JsonMapper, engine: LiveEngine = LiveEngine.default) extends AutoCloseable:
  import LiveClient.*

  /** Follows the model that `method` names: from now on `model` is written as the server's changes. Whatever `model`
    * holds stays until then, so a page may show at once what it was rendered with. `method` is not run here; the
    * server's implementation of the contract answers it.
    */
  inline def follow[T](inline method: C => LiveModel[T], model: T): Following[T] =
    followCall(LiveCall.of[C, T](method), model)

  /** As `follow`, for a call that was made before: `LiveCall.of[Boards, Board](_.board(id))`. */
  def followCall[T](call: LiveCall[T], model: T): Following[T] =
    val f = new Followed[T](call, model)
    engine.execute(() => add(f))
    f

  /** Ends every following and the connection. */
  def close(): Unit = engine.execute { () =>
    closed = true
    followed.valuesIterator.toVector.foreach(_.stop())
    disconnect()
  }

  // All below on the engine's execution.

  private val followed                      = mutable.LinkedHashMap.empty[Int, Followed[?]]
  private var last                          = 0
  private var connection: Connection | Null = null
  private var delay                         = FirstDelay
  private var cancelRetry: (() => Unit) | Null = null
  private var closed                        = false

  private def add(f: Followed[?]): Unit =
    if closed then f.over(LiveState.Failed(new IllegalStateException("the client is closed")))
    else if !f.isOver then
      last += 1
      f.number = last
      followed += last -> f
      val c = connection
      if c != null then c.nn.ask(f)
      else if cancelRetry == null then connect()

  private def remove(f: Followed[?]): Unit =
    if followed.remove(f.number).isDefined then
      val c = connection
      if c != null then c.nn.leave(f)
      // The next page's models come in a moment: they find the connection there.
      if followed.isEmpty then
        val _ = engine.schedule(Linger, () => if followed.isEmpty then disconnect())

  private def connect(): Unit =
    cancelRetry = null
    if followed.nonEmpty && !closed then
      val c = new Connection
      connection = c
      c.start()

  private def disconnect(): Unit =
    if cancelRetry != null then cancelRetry.nn()
    cancelRetry = null
    val c = connection
    connection = null
    if c != null then c.nn.stop()

  private def lost(): Unit =
    connection = null
    followed.valuesIterator.toVector.foreach(_.lost())
    // Up to a quarter earlier, so that the clients of one server do not all come at once.
    val wait = delay - (delay / 4 * math.random()).toLong
    delay = math.min(delay * 2, LastDelay)
    if followed.nonEmpty && !closed then cancelRetry = engine.schedule(wait, () => connect())

  /** One connection. What comes from its socket after it was given up is ignored. */
  private final class Connection extends LiveSocketListener:
    private var socket: LiveSocket | Null = null
    private var isOpen                    = false
    private var over                      = false
    private var heard                     = false // something came since the last look
    private var asked                     = false // a ping waits for its answer
    private var cancelWatch: () => Unit   = () => ()

    def start(): Unit =
      watch()
      try socket = engine.connect(url, this)
      catch
        case NonFatal(t) =>
          engine.report(t)
          end(1006)

    def stop(): Unit =
      over = true
      cancelWatch()
      if socket != null then socket.nn.close()

    def ask(f: Followed[?]): Unit =
      if isOpen then
        val arguments = f.call.arguments.map((value, tpe) => mapper.write(value, tpe, null, WriteOptions.default))
        send("open" -> Json.Num(f.number), "model" -> Json.Str(f.call.name), "with" -> Json.Arr(arguments))

    def leave(f: Followed[?]): Unit = if isOpen then send("close" -> Json.Num(f.number))

    private def send(fields: (String, Json)*): Unit = socket.nn.send(new Json.Obj(fields.toVector).render)

    /** A connection that says nothing for `Silence` is asked, and given up if it says nothing for as long again: a
      * computer that slept or changed its network is not told that its connection is gone.
      */
    private def watch(): Unit =
      cancelWatch = engine.schedule(Silence, () =>
        if !over then
          if heard then asked = false
          else if asked || !isOpen then giveUp()
          else
            asked = true
            send("ping" -> Json.True)
          heard = false
          if !over then watch()
      )

    private def giveUp(): Unit =
      if !over then
        stop()
        lost()

    def onOpen(): Unit = engine.execute { () =>
      if !over then
        isOpen = true
        heard = true
        followed.valuesIterator.toVector.foreach { f =>
          try ask(f)
          catch case NonFatal(t) => f.over(LiveState.Failed(t))
        }
    }

    def onText(text: String): Unit = engine.execute { () =>
      if !over then
        heard = true
        delay = FirstDelay
        try take(Json.parse(text))
        catch
          case NonFatal(t) =>
            engine.report(t)
            giveUp()
    }

    def onClosed(code: Int, reason: String): Unit = engine.execute(() => if !over then
      // The server ended it for a reason of its own, 1008: the user is signed out, for example.
      if code == ViolatedPolicy then
        val refused = new LiveRefusedException(if reason.isEmpty then "the server closed the connection" else reason)
        followed.valuesIterator.toVector.foreach(_.over(LiveState.Failed(refused)))
      end(code)
    )

    private def end(code: Int): Unit =
      if !over then
        over = true
        cancelWatch()
        lost()

    private def take(message: Json): Unit = message match
      case m: Json.Obj =>
        m.get("n") match
          case Some(n: Json.Num) =>
            followed.get(n.toDouble.toInt).foreach { f =>
              m.get("is").foreach(f.is)
              m.get("now").foreach(f.now)
              if m.contains("ended") then f.over(LiveState.Ended)
              m.get("refused").foreach {
                case Json.Str(reason) => f.over(LiveState.Failed(new LiveRefusedException(reason)))
                case _                => f.over(LiveState.Failed(new LiveRefusedException("the server could not open the model")))
              }
            }
          case _ => ()
      case _ => throw new IllegalArgumentException("no message of a live endpoint")

  private final class Followed[T](val call: LiveCall[T], val model: T) extends Following[T]:
    var number                       = 0
    private val told                 = Property[LiveState](LiveState.Connecting)
    private val first                = Promise[T]()
    // Set at once by `close()`, which any thread may call.
    @volatile private var left       = false
    private var known: Json | Null   = null // the state told last

    def state: ReadOnlyProperty[LiveState] = told
    def ready: Future[T]                   = first.future

    def close(): Unit =
      left = true
      engine.execute(() => remove(this))

    def isOver: Boolean = left || (told.get match
      case LiveState.Ended | LiveState.Failed(_) => true
      case _                                     => false
    )

    def is(document: Json): Unit =
      val before = known
      if before == null then write(document, document)
      else
        Delta.between(before.nn, document) match
          case Some(delta) => write(document, Delta.touched(document, delta))
          case None        => tell(LiveState.Live)

    def now(delta: Json): Unit =
      val document = Delta.applied(known.nn, delta)
      write(document, Delta.touched(document, delta))

    private def write(document: Json, touched: Json): Unit = if !left then
      known = document
      val change =
        try Right(mapper.prepare(touched, model, call.model, null, MergeOptions.default).orThrow())
        catch case NonFatal(t) => Left(t)
      change match
        case Right(c) =>
          // What a listener of the application's throws comes after the model was written.
          try c.apply()
          catch case NonFatal(t) => engine.report(t)
          first.trySuccess(model)
          tell(LiveState.Live)
        case Left(t) => over(LiveState.Failed(t))

    def lost(): Unit = if known != null then tell(LiveState.Lost)

    def over(state: LiveState): Unit =
      tell(state)
      state match
        case LiveState.Failed(cause) => first.tryFailure(cause)
        case _                       => ()
      remove(this)

    /** The client is closed. */
    def stop(): Unit =
      left = true
      first.tryFailure(new IllegalStateException("the client is closed"))
      followed -= number

    private def tell(state: LiveState): Unit =
      try told.set(state)
      catch case NonFatal(t) => engine.report(t)

private object LiveClient:
  final val FirstDelay     = 1000L
  final val LastDelay      = 30_000L
  final val Linger         = 5000L
  final val Silence        = 20_000L
  final val ViolatedPolicy = 1008
