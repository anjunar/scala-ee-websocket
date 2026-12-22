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
  *
  * A source that is `fed` gets its model from something that runs only while somebody looks, such as a live query of a
  * database.
  */
final class LiveSource[T] private (model: T, tpe: Type, view: View[T] | Null, mapper: JsonMapper,
                                   start: (LiveFeed[T] => AutoCloseable) | Null) extends LiveModel[T]:

  // All guarded by `this`.
  private val open                       = mutable.LinkedHashSet.empty[Following]
  private var current: Json | Null       = null // the state as a document; null where nobody asked since it changed
  private var step: Step | Null          = null // what led to `current`, written once for all who need it
  private var isClosed                   = false
  private var feed: Feed | Null          = null // of a source that is fed, while somebody follows it

  /** Changes the model and tells everybody who follows it, also where `change` throws half way. */
  def update[R](change: T => R): R = synchronized {
    try change(model)
    finally tell()
  }

  /** Reads the model while nobody changes it. */
  def read[R](f: T => R): R = synchronized(f(model))

  /** Whether the model is worth showing: not while a feed has yet to say how things are. */
  private def shown: Boolean = start == null || feed != null && feed.nn.spoke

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
      starve()
      all
    }
    left.foreach(_.follower.ended())

  private[live] def open(follower: Follower): () => Unit = synchronized {
    if isClosed then
      follower.ended()
      () => ()
    else
      val following = new Following(follower)
      if shown then following.begin(document())
      open += following
      def leave(): Unit = if open.remove(following) && open.isEmpty then starve()
      if start != null && feed == null then
        try
          val begun = new Feed
          feed = begun
          val running = start.nn(begun)
          // it may have ended the source already
          if begun.over then running.close() else begun.running = running
        catch
          case t: Throwable =>
            leave()
            throw t
      () => synchronized(leave())
  }

  /** What feeds the model ends with the last who follows it. */
  private def starve(): Unit =
    val old = feed
    feed = null
    if old != null then
      current = null
      old.nn.over = true
      if old.nn.running != null then old.nn.running.nn.close()

  private final class Feed extends LiveFeed[T]:
    var over                           = false
    var spoke                          = false
    var running: AutoCloseable | Null  = null

    def update(change: T => Unit): Unit = LiveSource.this.synchronized {
      if !over then
        change(model)
        val first = !spoke
        spoke = true
        try tell()
        catch
          case t: Throwable =>
            if first then spoke = false
            throw t
    }

  private def document(): Json =
    if current == null then
      current = mapper.write(model, tpe, view, WriteOptions.default)
      step = null
    current.nn

  private def tell(): Unit =
    val before = current
    current = null
    if open.nonEmpty && shown then
      val now =
        try document()
        catch
          case t: Throwable if start != null =>
            current = before // what feeds it will come back; until then they have what they have
            throw t
          case NonFatal(t) =>
            // The state cannot be written: nobody can follow it any more.
            val all = open.toVector
            open.clear()
            all.foreach(_.follower.refused(t))
            throw t
      if before == null then open.foreach(_.offer())
      else
        step = Delta.between(before.nn, now).map(d => new Step(before.nn, now, d.render)).orNull
        if step == null then current = before
        open.foreach(_.offer())

  private final class Step(val from: Json, val to: Json, val delta: String)

  private final class Following(val follower: Follower):
    private var told: Json | Null = null // nothing yet
    private var busy              = false

    def begin(now: Json): Unit =
      told = now
      busy = true
      follower.state(now.render).onComplete(_ => taken())(using ExecutionContext.parasitic)

    /** Tells what differs from what was told last, unless the connection is still at that. */
    def offer(): Unit =
      val now = current
      if told == null then { if now != null then begin(now.nn) }
      else if !busy && now != null && !(now.nn eq told) then
        val s     = step
        val delta =
          if s != null && (s.nn.from eq told) && (s.nn.to eq now.nn) then Some(s.nn.delta)
          else Delta.between(told.nn, now.nn).map(_.render)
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
  def apply[T](model: T, mapper: JsonMapper)(using t: TypeToken[T]): LiveSource[T] = new LiveSource[T](model, t.tpe, null, mapper, null)

  /** A source that shows `view` of `model`. */
  def apply[T](model: T, view: View[T], mapper: JsonMapper)(using t: TypeToken[T]): LiveSource[T] =
    new LiveSource[T](model, t.tpe, view, mapper, null)

  /** A source whose model something keeps as it should be while somebody follows it (docs/ARCHITECTURE.md 12.2), such as
    * a live query of the database:
    *
    * {{{
    * val board = LiveSource.fed(new Board, mapper): board =>
    *   db.live:
    *     val tasks = Session.current.query[Task].orderBy(_.id.asc).list
    *     board.update(_.tasks.setAll(tasks))
    * }}}
    *
    * `start` runs when the first comes who follows it, and what it answers is closed when the last has left. It gets the
    * way to the model, a [[LiveFeed]]. Its first `update` says how things are; who follows gets no state before it, and
    * what an earlier feed had left in the model is not shown.
    */
  def fed[T](model: T, mapper: JsonMapper)(start: LiveFeed[T] => AutoCloseable)(using t: TypeToken[T]): LiveSource[T] =
    new LiveSource[T](model, t.tpe, null, mapper, start)

  /** `fed`, with a source that shows `view` of `model`. */
  def fed[T](model: T, view: View[T], mapper: JsonMapper)(start: LiveFeed[T] => AutoCloseable)(using t: TypeToken[T]): LiveSource[T] =
    new LiveSource[T](model, t.tpe, view, mapper, start)

/** The way from what feeds a [[LiveSource]] to its model, from the first who follows it to the last. */
trait LiveFeed[T]:
  /** Changes the model and tells everybody who follows it, as `LiveSource.update` does. The document is written before
    * the call ends, so what it needs may still be loaded in it. Where `change` throws, or the document cannot be written,
    * nobody is told anything until a call that goes well. Does nothing once the last who followed it has left.
    */
  def update(change: T => Unit): Unit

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
