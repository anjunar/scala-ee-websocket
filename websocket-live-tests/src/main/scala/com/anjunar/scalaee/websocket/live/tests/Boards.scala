package com.anjunar.scalaee.websocket.live.tests

import java.util.UUID

import scala.concurrent.Promise

import com.anjunar.scalaee.json.mapper.{JsonMapper, View}
import com.anjunar.scalaee.json.mapper.annotation.JsonId
import com.anjunar.scalaee.property.{ListProperty, MapProperty, Property, computed}
import com.anjunar.scalaee.websocket.*
import com.anjunar.scalaee.websocket.live.*

/** A card has an identity: the page keeps its object where it moves. */
final class Card:
  @JsonId val id = Property(UUID(0, 0))
  val text       = Property("")

object Card:
  def apply(n: Int, text: String): Card =
    val c = new Card
    c.id.set(UUID(0, n))
    c.text.set(text)
    c

final class Place:
  val room  = Property("")
  val floor = Property(0)

/** A board as every window shows it. */
final class Board:
  val title   = Property("")
  val votes   = Property(0)
  val place   = Property(new Place)
  val best    = Property[Option[Card]](None)
  val cards   = ListProperty[Card]()
  val labels  = MapProperty[String, Int]()
  val secret  = Property("only the server's")
  val heading = computed { s"${title()} (${votes()})" }

object Board:
  val shown: View[Board] = View[Board](_.title, _.votes, _.place, _.best, _.cards, _.labels, _.heading)

final class Visitors:
  val now = Property(0)

final case class Search(word: String, rooms: Seq[Int])

@Live
trait Boards:
  def board(name: String): LiveModel[Board]
  def visitors: LiveModel[Visitors]
  def found(search: Search, limit: Option[Int]): LiveModel[Visitors]
  def later(): LiveModel[Visitors]

object Boards extends LiveContract[Boards]

/** What the server holds. */
final class World:
  val mapper: JsonMapper               = JsonMapper.permitAll
  val board: Board                     = new Board
  val source: LiveSource[Board]        = LiveSource(board, Board.shown, mapper)
  val visitors: LiveSource[Visitors]   = LiveSource(new Visitors, mapper)
  var made: Vector[Int]                = Vector.empty
  val rooms: LiveSources[Int, Visitors] = new LiveSources(n =>
    made :+= n
    val v = new Visitors
    v.now.set(n)
    LiveSource(v, mapper)
  )
  val later: Promise[LiveModel[Visitors]] = Promise()

  def contract: Boards = new Boards:
    def board(name: String): LiveModel[Board] = name match
      case "plans"  => source
      case "secret" => throw new LiveRefusedException("sign in first")
      case "broken" => throw new IllegalStateException("the database is gone")
      case _        => throw new LiveRefusedException(s"no board $name")
    def visitors: LiveModel[Visitors]                                  = World.this.visitors
    def found(search: Search, limit: Option[Int]): LiveModel[Visitors] = rooms(search.rooms.sum + limit.getOrElse(0) + search.word.length)
    def later(): LiveModel[Visitors]                                   = LiveModel.later(World.this.later.future)

object World:
  /** The world of the endpoint over sockets, which the container makes. */
  val shared: World = new World

@ServerEndpoint("/live")
class BoardsEndpoint(world: World) extends LiveEndpoint(Boards, world.mapper):
  def this() = this(World.shared)

  var reported: Vector[Throwable]                          = Vector.empty
  var ends                                                 = 0
  protected def models(session: Session): Boards           = world.contract
  override protected def left(): Unit                      = ends += 1
  override protected def maxFollowed: Int                  = 4
  override protected def report(cause: Throwable): Unit    = reported :+= cause
