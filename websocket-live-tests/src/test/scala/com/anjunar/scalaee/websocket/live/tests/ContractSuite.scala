package com.anjunar.scalaee.websocket.live.tests

import scala.compiletime.testing.typeCheckErrors
import scala.util.Random

import com.anjunar.scalaee.json.Json
import com.anjunar.scalaee.websocket.live.*
import com.anjunar.scalaee.websocket.live.internal.Delta

/** The contract's macros and the difference of two states (docs/ARCHITECTURE.md 12.1, 12.3). */
class ContractSuite extends munit.FunSuite:
  private def refused(errors: List[scala.compiletime.testing.Error])(why: String): Unit =
    assert(errors.exists(_.message.contains(why)), errors.map(_.message).mkString("; "))

  test("a contract that is wrong does not compile"):
    assertEquals(Boards.names, Seq("board", "found", "later", "visitors"))
    refused(typeCheckErrors("trait A { def a: LiveModel[Visitors] }; object A extends LiveContract[A]"))("A lacks @Live")
    refused(typeCheckErrors("@Live trait A; object A extends LiveContract[A]"))("has no method that names a model")
    refused(typeCheckErrors("@Live trait A { def a: Visitors }; object A extends LiveContract[A]"))("a method of a contract answers a LiveModel")
    refused(typeCheckErrors("@Live trait A { def a: LiveModel[Visitors]; def a(n: Int): LiveModel[Visitors] }; object A extends LiveContract[A]"))("A.a is there 2 times")
    refused(typeCheckErrors("@Live trait A { def a(n: Int)(m: Int): LiveModel[Visitors] }; object A extends LiveContract[A]"))("more than one list of parameters")
    refused(typeCheckErrors("@Live trait A { def a(using Int): LiveModel[Visitors] }; object A extends LiveContract[A]"))("takes given parameters")
    refused(typeCheckErrors("@Live trait A { def a[T]: LiveModel[Visitors] }; object A extends LiveContract[A]"))("has type parameters")
    refused(typeCheckErrors("@Live trait A { def a(n: Int*): LiveModel[Visitors] }; object A extends LiveContract[A]"))("repeatedly")

  test("a call that is wrong does not compile"):
    val client = (new Wire).client
    refused(typeCheckErrors("client.follow(_.borad(\"plans\"), new Board)"))("value borad is not a member")
    refused(typeCheckErrors("client.follow(_.board(7), new Board)"))("Required: String")
    refused(typeCheckErrors("client.follow(_.board(\"plans\"), new Visitors)"))("Visitors")
    refused(typeCheckErrors("client.follow(b => LiveModel.later(null), new Board)"))("A model is named by a call of one method")

  test("the difference of two states"):
    def between(old: String, now: String): String = Delta.between(Json.parse(old), Json.parse(now)).fold("nothing")(_.render)
    assertEquals(between("""{"a":1,"b":[1,2]}""", """{"b":[1,2],"a":1.0}"""), "nothing")
    assertEquals(between("""{"a":1,"b":{"c":1,"d":2}}""", """{"a":1,"b":{"c":3,"d":2}}"""), """{"b":{"c":["=",3]}}""")
    assertEquals(between("""{"a":1,"b":2}""", """{"b":2,"c":null}"""), """{"c":["=",null],"a":["-"]}""")
    assertEquals(between("[1,2,3]", "[1,2,3,4,5]"), """["#",3,0,[4,5]]""")
    assertEquals(between("[1,2,3]", "[1,3]"), """["#",1,1,[]]""")
    assertEquals(between("[1,2,3]", "[1,9,3]"), """["~",[1,["=",9]]]""")
    assertEquals(between("[]", "[[]]"), """["#",0,0,[[]]]""")
    assertEquals(between("""[{"a":1}]""", """{"a":1}"""), """["=",{"a":1}]""")
    assertEquals(between("""{"a":["=",1]}""", """{"a":["=",2]}"""), """{"a":["~",[1,["=",2]]]}""")
    val _ = intercept[IllegalArgumentException](Delta.applied(Json.parse("[1]"), Json.parse("""["#",1,1,[]]""")))
    val _ = intercept[IllegalArgumentException](Delta.applied(Json.parse("""{"a":1}"""), Json.parse("""{"b":["-"]}""")))

  test("the difference leads from any state to any other"):
    val random = new Random(20261222)
    def value(depth: Int): Json = random.nextInt(if depth == 0 then 4 else 7) match
      case 0 => Json.Null
      case 1 => Json.Bool(random.nextBoolean())
      case 2 => Json.Num(random.nextInt(3))
      case 3 => Json.Str(Seq("=", "-", "~", "#", "a")(random.nextInt(5)))
      case 4 => Json.Arr(Vector.fill(random.nextInt(5))(value(depth - 1)))
      case _ => new Json.Obj(Seq("a", "b", "=", "~").filter(_ => random.nextBoolean()).map(_ -> value(depth - 1)).toVector)
    // One that has much in common with another: some places are changed.
    def changed(json: Json): Json = json match
      case _ if random.nextInt(6) == 0 => value(2)
      case Json.Arr(all)               =>
        val kept = all.flatMap(e => random.nextInt(8) match { case 0 => Nil; case 1 => Seq(value(1), e); case 2 => Seq(changed(e)); case _ => Seq(e) })
        Json.Arr(if random.nextInt(6) == 0 then random.shuffle(kept) else kept)
      case o: Json.Obj => new Json.Obj(o.fields.map((k, v) => k -> (if random.nextInt(3) == 0 then changed(v) else v)))
      case other       => other
    (1 to 20000).foreach { _ =>
      val old = value(3)
      val now = if random.nextInt(4) == 0 then value(3) else changed(old)
      Delta.between(old, now) match
        case None    => assertEquals(old, now)
        case Some(d) =>
          assert(old != now)
          val sent = Json.parse(d.render)
          assertEquals(Delta.applied(old, sent), now)
    }
