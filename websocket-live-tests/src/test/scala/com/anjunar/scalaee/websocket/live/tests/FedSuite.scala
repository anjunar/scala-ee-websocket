package com.anjunar.scalaee.websocket.live.tests

import scala.collection.mutable
import scala.concurrent.Future

import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.websocket.live.*

/** Sources that are fed while somebody looks (docs/ARCHITECTURE.md 12.2), seen from the server's side. */
class FedSuite extends munit.FunSuite:
  private final class Ear extends Follower:
    val told                                  = mutable.ArrayBuffer.empty[String]
    def heard: Seq[String]                    = { val all = told.toVector; told.clear(); all }
    def state(document: String): Future[Unit] = { told += s"is $document"; Future.unit }
    def change(delta: String): Future[Unit]   = { told += s"now $delta"; Future.unit }
    def ended(): Unit                         = told += "ended"
    def refused(cause: Throwable): Unit       = told += s"refused ${cause.getMessage}"

  /** A source of [[Visitors]], what fed it so far, and how often each was closed. */
  private final class Lab:
    val feeds  = mutable.ArrayBuffer.empty[LiveFeed[Visitors]]
    var closed = 0
    var begins: LiveFeed[Visitors] => Unit = _ => ()
    val source = LiveSource.fed(new Visitors, JsonMapper.permitAll) { feed =>
      feeds += feed
      begins(feed)
      () => closed += 1
    }

  test("it begins with the first who follows, and nobody is told anything before it has spoken"):
    val lab    = new Lab
    val (a, b) = (new Ear, new Ear)
    lab.source.update(_.now.set(1)) // the application's own change, while nobody looks
    assertEquals(lab.feeds.size, 0)
    lab.source.open(a)
    lab.source.update(_.now.set(2))
    assertEquals((lab.feeds.size, a.heard), (1, Nil))
    lab.feeds(0).update(_.now.set(3))
    assertEquals(a.heard, Seq("""is {"now":3}"""))
    lab.source.open(b)
    assertEquals((lab.feeds.size, b.heard), (1, Seq("""is {"now":3}""")))
    lab.feeds(0).update(_.now.set(4))
    lab.source.update(_.now.set(5))
    assertEquals((a.heard, b.heard), (Seq("""now {"now":["=",4]}""", """now {"now":["=",5]}"""), Seq("""now {"now":["=",4]}""", """now {"now":["=",5]}""")))

  test("it ends with the last, and what was left in the model is not shown to the next"):
    val lab    = new Lab
    val (a, b) = (new Ear, new Ear)
    val leaveA = lab.source.open(a)
    val leaveB = lab.source.open(b)
    lab.feeds(0).update(_.now.set(1))
    leaveA()
    leaveA()
    assertEquals(lab.closed, 0)
    leaveB()
    assertEquals(lab.closed, 1)
    lab.feeds(0).update(_.now.set(2)) // it was still at it
    assertEquals(lab.source.read(_.now.get), 1)
    val c = new Ear
    lab.source.open(c)
    assertEquals((lab.feeds.size, c.heard), (2, Nil))
    lab.feeds(0).update(_.now.set(3))
    assertEquals(c.heard, Nil)
    lab.feeds(1).update(_.now.set(1))
    assertEquals(c.heard, Seq("""is {"now":1}"""))

  test("a feed that speaks at once, that cannot begin, that ends the source"):
    val lab = new Lab
    val a   = new Ear
    lab.begins = _.update(_.now.set(7))
    val leave = lab.source.open(a)
    assertEquals(a.heard, Seq("""is {"now":7}"""))
    leave()
    lab.begins = _ => throw new IllegalStateException("no database")
    val _ = intercept[IllegalStateException](lab.source.open(a))
    assertEquals((lab.source.followers, a.heard), (0, Nil))
    lab.begins = _ => lab.source.close()
    lab.source.open(a)
    assertEquals((a.heard, lab.closed), (Seq("ended"), 2))
    lab.source.open(a)
    assertEquals((a.heard, lab.feeds.size), (Seq("ended"), 3))

  test("what fails tells nobody anything, and the next that goes well does"):
    var gone                    = true
    var feed: LiveFeed[Board]   = null
    val source                  = LiveSource.fed(new Board, Board.shown, JsonMapper.permitAll) { f => feed = f; () => () }
    val (a, b)                  = (new Ear, new Ear)
    // as an entity's list that a session loads when somebody reads it: here while the document is written
    def lazily(board: Board): Unit = board.cards.unload(() => if gone then throw new IllegalStateException("a row is gone") else board.cards.fill(Seq(Card(1, "one"))))
    source.open(a)
    val _ = intercept[IllegalStateException](feed.update { b => b.votes.set(1); throw new IllegalStateException("half way") })
    val _ = intercept[IllegalStateException](feed.update(lazily))
    source.open(b)
    assertEquals((a.heard, b.heard), (Nil, Nil))
    gone = false
    feed.update(_.votes.set(2))
    val is = """is {"title":"","votes":2,"place":{"room":"","floor":0},"best":null,"cards":[{"id":"00000000-0000-0000-0000-000000000001","text":"one"}],"labels":{},"heading":" (2)"}"""
    assertEquals((a.heard, b.heard), (Seq(is), Seq(is)))
    gone = true
    val _ = intercept[IllegalStateException](feed.update { b => b.votes.set(3); lazily(b) })
    assertEquals(source.followers, 2)
    gone = false
    feed.update(_ => ())
    assertEquals(a.heard, Seq("""now {"votes":["=",3],"heading":["="," (3)"]}"""))
