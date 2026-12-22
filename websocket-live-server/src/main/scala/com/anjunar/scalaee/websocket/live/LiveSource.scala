package com.anjunar.scalaee.websocket.live

import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.util.control.NonFatal

import com.anjunar.scalaee.json.Json
import com.anjunar.scalaee.json.mapper.{JsonMapper, View, WriteOptions}
import com.anjunar.scalaee.reflection.{Type, TypeToken}
import com.anjunar.scalaee.websocket.live.internal.Delta

/** A model on the server that every client which follows it sees change (docs/ARCHITECTURE.md 12.2):
  *
  * {{{
  * val board = LiveSource(new Board, mapper)
  * board.update(_.title.set("Today"))       // from any thread: every follower's `title` is "Today" in a moment
  * }}}
  *
  * The model is the source's alone: it is read and changed inside `update` and `read`, one call after the other. What a
  * call of `update` changes goes out together, once it is over, and only what differs. A follower whose connection still
  * takes the last change gets the next ones as one, so a slow client sees fewer steps and never an old state for long.
  *
  * Each `update` writes the whole document to find what differs, so many small changes belong into one call. Two sources
  * that are changed inside each other's `update` can wait for each other for ever.
  *
  * What the clients get is `view` of the model, as `mapper` writes it: everybody who follows a source sees the same. Who
  * may follow it is decided where a [[LiveEndpoint]]'s contract answers it.
  */
final class LiveSource[T] private (model: T, tpe: Type, view: View[T] | Null, mapper: JsonMapper) extends LiveModel[T]:

  // All guarded by `this`.
  private val open                       = mutable.LinkedHashSet.empty[Following]
  private var current: Json | Null       = null // the state as a document; null where nobody asked since it changed
  private var step: Step | Null          = null // what led to `current`, written once for all who need it
  private var isClosed                   = false

  /** Changes the model and tells everybody who follows it, also where `change` throws half way. */
  def update[R](change: T => R): R = synchronized {
    try change(model)
    finally tell()
  }

  /** Reads the model while nobody changes it. */
  def read[R](f: T => R): R = synchronized(f(model))

  /** How many follow it now. */
  def followers: Int = synchronized(open.size)

  /** Tells everybody that nothing more will come. The clients keep the model as it is and do not come back for it; a
    * server that stops leaves its sources open, so that they do.
    */
  def close(): Unit =
    val left = synchronized {
      isClosed = true
      val all = open.toVector
      open.clear()
      all
    }
    left.foreach(_.follower.ended())

  private[live] def open(follower: Follower): () => Unit = synchronized {
    if isClosed then
      follower.ended()
      () => ()
    else
      val now       = document()
      val following = new Following(follower, now)
      open += following
      following.began()
      () => synchronized { val _ = open.remove(following) }
  }

  private def document(): Json =
    if current == null then
      current = mapper.write(model, tpe, view, WriteOptions.default)
      step = null
    current.nn

  private def tell(): Unit =
    val before = current
    current = null
    if open.nonEmpty then
      val now =
        try document()
        catch
          case NonFatal(t) =>
            // The state cannot be written: nobody can follow it any more.
            val all = open.toVector
            open.clear()
            all.foreach(_.follower.refused(t))
            throw t
      step = Delta.between(before.nn, now).map(d => new Step(before.nn, now, d.render)).orNull
      if step == null then current = before
      else open.foreach(_.offer())

  private final class Step(val from: Json, val to: Json, val delta: String)

  private final class Following(val follower: Follower, private var told: Json):
    private var busy = true

    def began(): Unit = follower.state(told.render).onComplete(_ => taken())(using ExecutionContext.parasitic)

    /** Tells what differs from what was told last, unless the connection is still at that. */
    def offer(): Unit =
      val now = current
      if !busy && now != null && !(now.nn eq told) then
        val s     = step
        val delta =
          if s != null && (s.nn.from eq told) && (s.nn.to eq now.nn) then Some(s.nn.delta)
          else Delta.between(told, now.nn).map(_.render)
        told = now.nn
        delta.foreach { d =>
          busy = true
          follower.change(d).onComplete(_ => taken())(using ExecutionContext.parasitic)
        }

    private def taken(): Unit = LiveSource.this.synchronized {
      busy = false
      if open.contains(this) then offer()
    }

object LiveSource:
  /** A source that shows all of `model`, or the default view of its class. */
  def apply[T](model: T, mapper: JsonMapper)(using t: TypeToken[T]): LiveSource[T] = new LiveSource[T](model, t.tpe, null, mapper)

  /** A source that shows `view` of `model`. */
  def apply[T](model: T, view: View[T], mapper: JsonMapper)(using t: TypeToken[T]): LiveSource[T] =
    new LiveSource[T](model, t.tpe, view, mapper)

/** Sources by a key, each there for as long as somebody follows it (docs/ARCHITECTURE.md 12.2):
  *
  * {{{
  * val boards = new LiveSources[UUID, Board](id => LiveSource(load(id), mapper))
  *
  * def board(id: UUID): LiveModel[Board] = boards(id)       // in the contract's implementation
  * boards.update(id)(_.title.set("Today"))                  // where a board changes: nothing happens if nobody looks
  * }}}
  *
  * `make` runs for the first who follows a key, and may wait; the others who come meanwhile wait for it, and so does an
  * `update` of that key, so that no change is lost between the two.
  */
final class LiveSources[K, T](make: K => LiveSource[T]):
  private final class Entry:
    var source: LiveSource[T] | Null = null
    var users                        = 0 // guarded by `entries`

  private val entries = mutable.HashMap.empty[K, Entry]

  /** The model of `key`, for a contract to answer. */
  def apply(key: K): LiveModel[T] = new LiveModel[T]:
    private[live] def open(follower: Follower): () => Unit =
      val entry = entries.synchronized {
        val e = entries.getOrElseUpdate(key, new Entry)
        e.users += 1
        e
      }
      var left = false
      def leave(): Unit = entries.synchronized {
        if !left then
          left = true
          entry.users -= 1
          if entry.users == 0 && entries.get(key).exists(_ eq entry) then entries -= key
      }
      try
        val source = entry.synchronized {
          if entry.source == null then entry.source = make(key)
          entry.source.nn
        }
        val close = source.open(follower)
        () =>
          close()
          leave()
      catch
        case t: Throwable =>
          leave()
          throw t

  /** Changes the model of `key` if somebody follows it. */
  def update(key: K)(change: T => Unit): Unit =
    val entry = entries.synchronized(entries.get(key))
    entry.foreach { e =>
      val source = e.synchronized(e.source)
      if source != null then source.nn.update(change)
    }

  /** Tells those who follow the model of `key` that nothing more will come: it is deleted, for example. */
  def close(key: K): Unit =
    val entry = entries.synchronized(entries.remove(key))
    entry.foreach { e =>
      val source = e.synchronized(e.source)
      if source != null then source.nn.close()
    }

  /** The keys somebody follows now. */
  def keys: Set[K] = entries.synchronized(entries.keySet.toSet)
