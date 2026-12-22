package com.anjunar.scalaee.websocket.live

import scala.collection.mutable
import scala.concurrent.Future
import scala.util.control.NonFatal

import com.anjunar.scalaee.json.Json
import com.anjunar.scalaee.json.mapper.{JsonMapper, MergeOptions}
import com.anjunar.scalaee.websocket.{CloseCodes, CloseReason, OnClose, OnMessage, Session}

/** The endpoint through which clients follow the models of the contract `C` (docs/ARCHITECTURE.md 12.3):
  *
  * {{{
  * @ServerEndpoint("/live")
  * class BoardsEndpoint(boards: BoardService, mapper: JsonMapper) extends LiveEndpoint(Boards, mapper):
  *   def models(session: Session): Boards = new Boards:
  *     def board(id: UUID): LiveModel[Board] = boards.open(id)
  * }}}
  *
  * It is a WebSocket endpoint like any other: made for each connection by the deployment's factory, with the handshake,
  * the origins and the limits of [[com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo]]. `mapper` reads the arguments of
  * the contract's methods.
  */
abstract class LiveEndpoint[C](contract: LiveContract[C], mapper: JsonMapper):
  import LiveEndpoint.*

  // The connection's callbacks run one after the other.
  private var implementation: Option[C] = None
  private val open                      = mutable.HashMap.empty[Int, () => Unit]

  /** The contract as the caller of `session` may use it: called once, for the connection's first model. Its methods find
    * the model and decide whether the caller may follow it: `throw new LiveRefusedException("sign in first")` tells the
    * client why not. They may wait on the JVM; elsewhere `LiveModel.later` answers a model that comes.
    */
  protected def models(session: Session): C

  /** How many models one connection may follow at once: 100. */
  protected def maxFollowed: Int = 100

  /** The connection is over, however it ended: what `models` began for the caller ends here. Runs once, last, also where
    * the connection never asked for a model.
    */
  protected def left(): Unit = ()

  /** An exception that a method of the contract threw, other than a `LiveRefusedException`, or that a model could not be
    * written for: the client learns only that it failed. By default its trace is printed.
    */
  protected def report(cause: Throwable): Unit = cause.printStackTrace()

  @OnMessage
  final def message(text: String, session: Session): Unit =
    val message =
      try Json.parse(text)
      catch case NonFatal(_) => Json.Null
    message match
      case m: Json.Obj if m.contains("ping") => val _ = session.sendText("""{"pong":true}""")
      case Opening(n, name, arguments)       => follow(new Channel(n, session), name, arguments)
      case Closing(n)                        => open.remove(n).foreach(_())
      case _                                 => session.close(CloseReason(CloseCodes.ProtocolError, "no message of a live client"))

  @OnClose
  final def closed(): Unit =
    val all = open.valuesIterator.toVector
    open.clear()
    try all.foreach(_())
    finally left()

  private def follow(channel: Channel, name: String, arguments: Vector[Json]): Unit =
    try
      if open.contains(channel.n) then throw new LiveRefusedException(s"the number ${channel.n} is taken")
      if open.size >= maxFollowed then throw new LiveRefusedException(s"more than $maxFollowed models at once")
      val called = contract.table.channel(name).getOrElse(throw new LiveRefusedException(s"there is no model '$name'"))
      if called.parameters.size != arguments.size then throw new LiveRefusedException(s"'$name' takes ${called.parameters.size} values")
      val values = called.parameters.zip(arguments).map { (tpe, json) =>
        try mapper.prepareNew(json, tpe, null, MergeOptions.default).orThrow().apply().target
        catch case NonFatal(_) => throw new LiveRefusedException(s"'$name' cannot be asked for with these values")
      }
      if implementation.isEmpty then implementation = Some(models(channel.session))
      open += channel.n -> called.call(implementation.get, values).open(channel)
    catch case NonFatal(t) => channel.refused(t)

  /** One model on one connection. */
  private final class Channel(val n: Int, val session: Session) extends Follower:
    def state(document: String): Future[Unit] = session.sendText(s"""{"n":$n,"is":$document}""")
    def change(delta: String): Future[Unit]   = session.sendText(s"""{"n":$n,"now":$delta}""")
    def ended(): Unit                         = { val _ = session.sendText(s"""{"n":$n,"ended":true}""") }
    def refused(cause: Throwable): Unit       =
      val why = cause match
        case r: LiveRefusedException => Json.Str(r.reason).render
        case other                   =>
          report(other)
          "true"
      val _ = session.sendText(s"""{"n":$n,"refused":$why}""")

private object LiveEndpoint:
  object Opening:
    def unapply(m: Json): Option[(Int, String, Vector[Json])] = m match
      case o: Json.Obj =>
        for
          n                    <- o.get("open").flatMap(number)
          case Json.Str(name)  <- o.get("model")
          case Json.Arr(values) <- o.get("with")
        yield (n, name, values)
      case _ => None

  object Closing:
    def unapply(m: Json): Option[Int] = m match
      case o: Json.Obj => o.get("close").flatMap(number)
      case _           => None

  private def number(json: Json): Option[Int] = json match
    case n: Json.Num if n.isIntegerLexeme && n.lexeme.length < 10 => Some(n.lexeme.toInt)
    case _                                                       => None
