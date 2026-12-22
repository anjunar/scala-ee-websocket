package com.anjunar.scalaee.websocket.live.internal

import com.anjunar.scalaee.json.Json

/** What differs between two states of a model, as a document (docs/ARCHITECTURE.md 12.3). Both sides hold the state that was told last,
  * so a difference may be about the documents alone: it knows nothing of the model's classes.
  *
  * {{{
  * ["=", value]                 the value is another
  * {"price": …, "bids": …}      an object: what differs in its members
  * ["-"]                        a member that is gone
  * ["~", [index, …], …]         a list of the same length: what differs in its elements
  * ["#", at, gone, [value, …]]  a list: from `at` on, so many elements are gone and these came
  * }}}
  */
private[live] object Delta:
  import Json.*

  private val Is      = Str("=")
  private val Gone    = Arr.of(Str("-"))
  private val Within  = Str("~")
  private val Spliced = Str("#")

  /** What leads from `old` to `now`, none if they are equal. */
  def between(old: Json, now: Json): Option[Json] =
    if old eq now then None
    else
      (old, now) match
        case (a: Obj, b: Obj) => objects(a, b)
        case (a: Arr, b: Arr) => lists(a.elements, b.elements)
        case _                => Option.when(old != now)(is(now))

  private def is(now: Json): Json = Arr.of(Is, now)

  private def objects(old: Obj, now: Obj): Option[Json] =
    val members = Vector.newBuilder[(String, Json)]
    var any     = false
    now.fields.foreach { (name, value) =>
      val delta = old.get(name).fold(Option(is(value)))(between(_, value))
      delta.foreach { d =>
        any = true
        members += name -> d
      }
    }
    old.keys.foreach { name =>
      if !now.contains(name) then
        any = true
        members += name -> Gone
    }
    Option.when(any)(new Obj(members.result()))

  private def lists(old: Vector[Json], now: Vector[Json]): Option[Json] =
    val shorter = math.min(old.size, now.size)
    var head    = 0
    while head < shorter && old(head) == now(head) do head += 1
    if head == old.size && head == now.size then None
    else
      var tail = 0
      while tail < shorter - head && old(old.size - 1 - tail) == now(now.size - 1 - tail) do tail += 1
      if old.size == now.size then
        val within = (head until old.size - tail).flatMap(i => between(old(i), now(i)).map(d => Arr.of(Num(i), d)))
        Some(Arr(Within +: within.toVector))
      else Some(Arr.of(Spliced, Num(head), Num(old.size - tail - head), Arr(now.slice(head, now.size - tail))))

  /** The state after `delta`; an `IllegalArgumentException` where it does not fit `old`. */
  def applied(old: Json, delta: Json): Json = (old, delta) match
    case (_, Arr(Vector(Is, value)))  => value
    case (o: Obj, d: Obj)             => members(o, d)
    case (Arr(elements), Arr(Vector(Within, changes*))) =>
      Arr(changes.foldLeft(elements) {
        case (all, Arr(Vector(At(i), d))) if i < all.size => all.updated(i, applied(all(i), d))
        case _                                            => misfit()
      })
    case (Arr(elements), Arr(Vector(Spliced, At(at), At(gone), Arr(came)))) if at + gone <= elements.size =>
      Arr(elements.patch(at, came, gone))
    case _ => misfit()

  private def members(old: Obj, delta: Obj): Json =
    val kept = old.fields.flatMap { (name, value) =>
      delta.get(name) match
        case None                 => Some(name -> value)
        case Some(d) if d == Gone => None
        case Some(d)              => Some(name -> applied(value, d))
    }
    val came = delta.fields.collect {
      case (name, Arr(Vector(Is, value))) if !old.contains(name) => name -> value
      case (name, _) if !old.contains(name)                      => misfit()
    }
    new Obj(kept ++ came)

  /** The members of the state `now` that `delta` names, whole, and all of it where the delta replaces it: what a client
    * writes into its model, so that it leaves alone what did not change.
    */
  def touched(now: Json, delta: Json): Json = (now, delta) match
    case (n: Obj, d: Obj) => new Obj(n.fields.filter((name, _) => d.contains(name)))
    case _                => now

  private object At:
    def unapply(json: Json): Option[Int] = json match
      case n: Num if n.isIntegerLexeme && n.lexeme.length < 10 && !n.lexeme.startsWith("-") => Some(n.lexeme.toInt)
      case _                                                                              => None

  private def misfit(): Nothing = throw new IllegalArgumentException("the change does not fit the state it is about")
