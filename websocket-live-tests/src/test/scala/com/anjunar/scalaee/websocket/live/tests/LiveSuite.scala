package com.anjunar.scalaee.websocket.live.tests

import scala.collection.mutable

import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.websocket.live.*

/** A client and an endpoint, message by message (docs/ARCHITECTURE.md 12). */
class LiveSuite extends munit.FunSuite:
  private def reason(f: Following[?]): String = f.state.get match
    case LiveState.Failed(t) => s"${t.getClass.getSimpleName}: ${t.getMessage}"
    case other               => other.toString

  test("a property of the server's drives the page's"):
    val w     = new Wire
    w.world.source.update { b => b.title.set("Plans"); b.votes.set(1) }
    val board = new Board
    val f     = w.client.follow(_.board("plans"), board)
    assertEquals(f.state.get, LiveState.Connecting)
    w.run()
    assertEquals(f.state.get, LiveState.Live)
    assertEquals((board.title.get, board.votes.get, board.heading.get), ("Plans", 1, "Plans (1)"))
    assertEquals(board.secret.get, "only the server's") // not in the view: the page's own initial value
    assertEquals(w.said, Seq(
      """> {"open":1,"model":"board","with":["plans"]}""",
      """< {"n":1,"is":{"title":"Plans","votes":1,"place":{"room":"","floor":0},"best":null,"cards":[],"labels":{},"heading":"Plans (1)"}}"""
    ))
    val seen = mutable.ArrayBuffer.empty[String]
    board.title.onChange((_, now) => seen += s"title $now")
    board.votes.onChange((_, now) => seen += s"votes $now")
    board.heading.onChange((_, now) => seen += s"heading $now")
    w.world.source.update(_.votes.set(2))
    w.run()
    assertEquals(seen.toSeq, Seq("votes 2", "heading Plans (2)"))
    assertEquals(w.said, Seq("""< {"n":1,"now":{"votes":["=",2],"heading":["=","Plans (2)"]}}"""))
    // Both at once are one message and one batch.
    seen.clear()
    w.world.source.update { b => b.title.set("Plan"); b.votes.set(3) }
    w.run()
    assertEquals(seen.toSeq, Seq("title Plan", "votes 3", "heading Plan (3)"))
    assertEquals(w.said.size, 1)
    // What changes nothing says nothing, and neither does what the view leaves out.
    w.world.source.update { b => b.votes.set(9); b.votes.set(3); b.secret.set("still") }
    w.run()
    assertEquals(w.said, Nil)

  test("lists, objects, options and maps"):
    val w     = new Wire
    val board = new Board
    val _     = w.client.follow(_.board("plans"), board)
    w.world.source.update(_.cards.addAll(Seq(Card(1, "one"), Card(2, "two"))))
    w.run()
    val two = board.cards(1)
    w.said
    w.world.source.update { b => b.cards.insert(0, Card(3, "three")); b.best.set(Some(Card(9, "nine"))); b.labels.put("new", 1) }
    w.run()
    assertEquals(board.cards.asSeq.map(_.text.get).toSeq, Seq("three", "one", "two"))
    assert(board.cards(2) eq two, "a card keeps its object")
    assertEquals(board.best.get.map(_.text.get), Some("nine"))
    assertEquals(board.labels.asMap, Map("new" -> 1))
    assertEquals(w.said, Seq(
      """< {"n":1,"now":{"best":["=",{"id":"00000000-0000-0000-0000-000000000009","text":"nine"}],"cards":["#",0,0,[{"id":"00000000-0000-0000-0000-000000000003","text":"three"}]],"labels":{"new":["=",1]}}}"""
    ))
    w.world.source.update { b => b.cards(2).text.set("2"); b.place.get.floor.set(4); b.best.set(None); b.labels.remove("new") }
    w.run()
    assertEquals((two.text.get, board.place.get.floor.get, board.best.get, board.labels.asMap), ("2", 4, None, Map.empty[String, Int]))
    assertEquals(w.said, Seq("""< {"n":1,"now":{"place":{"floor":["=",4]},"best":["=",null],"cards":["~",[2,{"text":["=","2"]}]],"labels":{"new":["-"]}}}"""))
    w.world.source.update(_.cards.setAll(w.world.board.cards.asSeq.toVector.sortBy(_.text.get)))
    w.run()
    assertEquals(board.cards.asSeq.map(_.text.get).toSeq, Seq("2", "one", "three"))
    assert(board.cards(0) eq two)
    w.world.source.update(_.cards.removeAt(1))
    w.run()
    assertEquals(board.cards.asSeq.map(_.text.get).toSeq, Seq("2", "three"))

  test("what the page changes stays until the server changes it"):
    val w     = new Wire
    val board = new Board
    val _     = w.client.follow(_.board("plans"), board)
    w.run()
    board.title.set("typed here")
    w.world.source.update(_.votes.set(5))
    w.run()
    assertEquals((board.title.get, board.votes.get), ("typed here", 5))
    w.world.source.update(_.title.set("the server's"))
    w.run()
    assertEquals(board.title.get, "the server's")

  test("arguments of any type, and models without any"):
    val w = new Wire
    val a = w.client.follow(_.visitors, new Visitors)
    val b = w.client.follow(_.found(Search("ab", Seq(1, 2)), Some(10)), new Visitors)
    val c = w.client.follow(_.found(limit = None, search = Search("", Nil)), new Visitors)
    w.world.visitors.update(_.now.set(7))
    w.run()
    assertEquals(Seq(a, b, c).map(_.model.now.get), Seq(7, 15, 0))
    assertEquals(w.said.filter(_.startsWith(">")), Seq(
      """> {"open":1,"model":"visitors","with":[]}""",
      """> {"open":2,"model":"found","with":[{"word":"ab","rooms":[1,2]},10]}""",
      """> {"open":3,"model":"found","with":[{"word":"","rooms":[]},null]}"""
    ))
    assertEquals(w.connections.size, 1)

  test("refused, failed, not there, too many"):
    val w      = new Wire
    val secret = w.client.follow(_.board("secret"), new Board)
    val broken = w.client.follow(_.board("broken"), new Board)
    w.run()
    assertEquals(reason(secret), "LiveRefusedException: sign in first")
    assertEquals(secret.ready.value.map(_.isFailure), Some(true))
    assertEquals(reason(broken), "LiveRefusedException: the server could not open the model")
    assertEquals(w.last.endpoint.reported.map(_.getMessage), Vector("the database is gone"))
    val many = (1 to 5).map(_ => w.client.follow(_.visitors, new Visitors))
    w.run()
    assertEquals(many.map(reason), Vector.fill(4)("Live") :+ "LiveRefusedException: more than 4 models at once")
    many.head.close()
    val again = w.client.follow(_.visitors, new Visitors)
    w.run()
    assertEquals(reason(again), "Live")
    w.said
    val session = w.last.session
    w.last.endpoint.message("""{"open":77,"model":"none","with":[]}""", session)
    w.last.endpoint.message("""{"open":78,"model":"board","with":[]}""", session)
    w.last.endpoint.message("""{"open":79,"model":"board","with":[["x"]]}""", session)
    assertEquals(w.said, Seq(
      """< {"n":77,"refused":"more than 4 models at once"}""",
      """< {"n":78,"refused":"more than 4 models at once"}""",
      """< {"n":79,"refused":"more than 4 models at once"}"""
    ))
    many.foreach(_.close())
    w.run()
    w.said
    w.last.endpoint.message("""{"open":77,"model":"none","with":[]}""", session)
    w.last.endpoint.message("""{"open":78,"model":"board","with":[]}""", session)
    w.last.endpoint.message("""{"open":79,"model":"board","with":[["x"]]}""", session)
    assertEquals(w.said, Seq(
      """< {"n":77,"refused":"there is no model 'none'"}""",
      """< {"n":78,"refused":"'board' takes 1 values"}""",
      """< {"n":79,"refused":"'board' cannot be asked for with these values"}"""
    ))
    w.last.endpoint.message("nonsense", session)
    assertEquals(w.last.closed, Some(1002))

  test("a model that comes later"):
    val w = new Wire
    val f = w.client.follow(_.later(), new Visitors)
    val g = w.client.follow(_.later(), new Visitors)
    w.run()
    assertEquals(f.state.get, LiveState.Connecting)
    g.close()
    w.run()
    w.world.later.success(w.world.visitors)
    w.run()
    assertEquals(f.state.get, LiveState.Live)
    assertEquals(w.world.visitors.followers, 1)
    val x = new Wire
    val h = x.client.follow(_.later(), new Visitors)
    x.run()
    x.world.later.failure(new LiveRefusedException("not today"))
    x.run()
    assertEquals(reason(h), "LiveRefusedException: not today")

  test("closing: the model, the last one, the client"):
    val w = new Wire
    val a = w.client.follow(_.visitors, new Visitors)
    val b = w.client.follow(_.board("plans"), new Board)
    w.run()
    assertEquals((w.world.visitors.followers, w.world.source.followers), (1, 1))
    a.close()
    w.world.visitors.update(_.now.set(1))
    w.run()
    assertEquals(a.model.now.get, 0)
    assertEquals((w.world.visitors.followers, w.world.source.followers), (0, 1))
    b.close()
    w.pass(4000)
    assertEquals(w.last.closed, None)
    val c = w.client.follow(_.visitors, new Visitors) // the next page, on the connection that is there
    w.pass(4000)
    assertEquals((w.connections.size, w.last.closed), (1, None))
    c.close()
    w.pass(6000)
    assertEquals(w.last.closed, Some(1000))
    val d = w.client.follow(_.visitors, new Visitors)
    w.run()
    assertEquals((w.connections.size, reason(d)), (2, "Live"))
    w.client.close()
    w.run()
    assertEquals((w.last.closed, w.world.visitors.followers), (Some(1000), 0))
    assertEquals(w.connections.map(_.endpoint.ends), Vector(1, 1))
    val e = w.client.follow(_.visitors, new Visitors)
    w.run()
    assertEquals(reason(e), "IllegalStateException: the client is closed")

  test("the connection is lost and made again, and nothing is missed"):
    val w     = new Wire
    val board = new Board
    w.world.source.update(_.cards.addAll(Seq(Card(1, "one"), Card(2, "two"))))
    val f     = w.client.follow(_.board("plans"), board)
    w.run()
    val one = board.cards(0)
    val seen = mutable.ArrayBuffer.empty[String]
    f.state.onChange((_, now) => seen += now.toString)
    board.title.onChange((_, now) => seen += s"title $now")
    board.votes.onChange((_, now) => seen += s"votes $now")
    w.last.cut()
    w.run()
    w.world.source.update { b => b.title.set("while away"); b.cards.removeAt(1) }
    w.reachable = false
    w.pass(8000) // attempts after about 1, 2 and 4 s
    assertEquals(seen.toSeq, Seq("Lost"))
    assertEquals(w.connections.size, 4)
    w.reachable = true
    w.pass(9000)
    assertEquals(seen.toSeq, Seq("Lost", "title while away", "Live"))
    assertEquals((board.cards.size, board.cards(0) eq one), (1, true))
    assertEquals(w.connections.size, 5)
    w.last.cut()
    w.pass(1100) // from the beginning: a connection that worked
    assertEquals(w.connections.size, 6)
    assertEquals(f.state.get, LiveState.Live)

  test("a connection that is gone without a word"):
    val w = new Wire
    val f = w.client.follow(_.visitors, new Visitors)
    w.pass(50_000)
    assertEquals(w.said.drop(2), Seq("""> {"ping":true}""", """< {"pong":true}"""))
    w.last.dead = true
    w.world.visitors.update(_.now.set(3))
    w.pass(60_000)
    assertEquals(w.connections.size, 2)
    assertEquals((f.state.get, f.model.now.get), (LiveState.Live, 3))

  test("the server ends a model, a connection for good, a whole server"):
    val w = new Wire
    val a = w.client.follow(_.visitors, new Visitors)
    val b = w.client.follow(_.board("plans"), new Board)
    w.run()
    w.world.visitors.close()
    w.run()
    assertEquals((a.state.get, b.state.get), (LiveState.Ended, LiveState.Live))
    val late = w.client.follow(_.visitors, new Visitors)
    w.run()
    assertEquals(late.state.get, LiveState.Ended)
    w.last.cut(1001, "the server stops")
    w.pass(1100)
    assertEquals((b.state.get, w.connections.size), (LiveState.Live, 2))
    w.last.cut(1008, "the HTTP session ended")
    w.pass(60_000)
    assertEquals((reason(b), w.connections.size), ("LiveRefusedException: the HTTP session ended", 2))

  test("a client that is slow gets fewer steps"):
    val w = new Wire
    val f = w.client.follow(_.board("plans"), new Board)
    val g = w.client.follow(_.visitors, new Visitors)
    w.run()
    w.said
    w.takes = false
    (1 to 100).foreach(n => w.world.source.update(b => { b.votes.set(n); val _ = b.cards.add(Card(n, "")) }))
    w.run()
    assertEquals(w.said.size, 1) // the first, which the connection is still at
    assertEquals(f.model.votes.get, 1)
    w.takes = true
    w.last.untaken.dequeueAll(_ => true).foreach(_.success(()))
    w.run()
    assertEquals(w.said.size, 1)
    assertEquals((f.model.votes.get, f.model.cards.size), (100, 100))
    assertEquals(g.state.get, LiveState.Live)

  test("what a listener throws is reported, and the model follows on"):
    val w = new Wire
    val f = w.client.follow(_.visitors, new Visitors)
    w.run()
    f.model.now.onChange((_, now) => if now == 1 then throw new IllegalStateException("a listener"))
    w.world.visitors.update(_.now.set(1))
    w.run()
    w.world.visitors.update(_.now.set(2))
    w.run()
    assertEquals(w.reported.map(_.getMessage).toSeq, Seq("a listener"))
    assertEquals((f.model.now.get, f.state.get), (2, LiveState.Live))

  test("a change that throws half way is told as far as it went"):
    val w = new Wire
    val f = w.client.follow(_.board("plans"), new Board)
    w.run()
    val _ = intercept[IllegalStateException](w.world.source.update { b => b.title.set("half"); throw new IllegalStateException("x") })
    w.run()
    assertEquals(f.model.title.get, "half")

  test("sources that are there while somebody follows them"):
    val w = new Wire
    w.world.rooms.update(3)(_.now.set(99)) // nobody looks: nothing happens
    val a = w.client.follow(_.found(Search("", Seq(3)), None), new Visitors)
    val b = w.client.follow(_.found(Search("", Seq(1, 2)), None), new Visitors)
    w.run()
    assertEquals((w.world.made, w.world.rooms.keys, a.model.now.get), (Vector(3), Set(3), 3))
    w.world.rooms.update(3)(_.now.set(30))
    w.run()
    assertEquals((a.model.now.get, b.model.now.get), (30, 30))
    a.close()
    w.run()
    assertEquals(w.world.rooms.keys, Set(3))
    b.close()
    w.run()
    assertEquals(w.world.rooms.keys, Set.empty[Int])
    val c = w.client.follow(_.found(Search("", Seq(3)), None), new Visitors)
    w.run()
    assertEquals((w.world.made, c.model.now.get), (Vector(3, 3), 3))
    w.world.rooms.close(3)
    w.run()
    assertEquals((c.state.get, w.world.rooms.keys), (LiveState.Ended, Set.empty[Int]))
