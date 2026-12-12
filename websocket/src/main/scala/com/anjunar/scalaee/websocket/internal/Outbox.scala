package com.anjunar.scalaee.websocket.internal

import java.io.IOException

import scala.collection.mutable
import scala.util.control.NonFatal

/** The client takes less than it is sent: more than the deployment's limit waits for it (docs/ARCHITECTURE.md 6.5). */
private[websocket] final class SlowClientException(limit: Long)
    extends IOException(s"the client is too slow: more than $limit bytes wait to be sent to it")

/** What waits to be written to one connection, in order (docs/ARCHITECTURE.md 6.5). Whoever sends only adds a frame
  * here, so that a client that does not read holds up nobody but itself; one writer at a time empties it, on a thread of
  * its own where a write blocks ([[Transport.writeBlocks]]) and here and now where it does not.
  *
  * While more than `Hold` bytes wait, nothing more is read from the client: what it sends makes this side answer, and it
  * would fill the outbox by sending alone. More than `limit` bytes can then wait only because the application sends
  * them; a frame beyond that is refused, unless it is the only one. The connection holds its lock while it calls `add`
  * and `closeWhenEmpty`, never while the transport writes.
  */
private[websocket] final class Outbox(transport: Transport, limit: Long):
  import Outbox.*

  private final class Entry(val frame: Array[Byte], val done: () => Unit, val error: Throwable => Unit)

  private val lock      = new Object
  // Guarded by `lock`.
  private val waiting   = mutable.Queue.empty[Entry]
  private var bytes     = 0L    // of the frames that wait and of those being written
  private var writing   = false // a writer runs
  private var held      = false // the client is not read
  private var closing: () => Unit = null // the transport closes once nothing waits; run when it does
  private var closed    = false

  /** Adds a frame; false if it does not fit. A control frame always does: there is at most one per frame of the client's,
    * and the client is held back long before the limit.
    */
  def add(frame: Array[Byte], control: Boolean, done: () => Unit, error: Throwable => Unit): Boolean =
    val (fits, start) = lock.synchronized {
      if !control && bytes > 0 && bytes + frame.length > limit then (false, false)
      else
        waiting += new Entry(frame, done, error)
        bytes += frame.length
        // Under the lock, so that a pause never overtakes the resume that follows it; neither waits.
        if !held && bytes > Hold then
          held = true
          transport.pause()
        val start = !writing
        writing = true
        (true, start)
    }
    if start then if transport.writeBlocks then Platform.aside(() => write()) else write()
    fits

  /** Whether everything is written. */
  def isEmpty: Boolean = lock.synchronized(bytes == 0)

  /** Closes the transport once everything that waits is written, at once if nothing does, and runs `then` before. */
  def closeWhenEmpty(`then`: () => Unit): Unit =
    val now = lock.synchronized {
      closing = `then`
      !writing && claimClose()
    }
    if now then
      `then`()
      transport.close()

  /** What waits fails, then the transport closes. */
  def closeNow(failure: Throwable): Unit =
    val dropped = lock.synchronized {
      val w = waiting.toList
      waiting.clear()
      w
    }
    dropped.foreach(e => quietly(e.error(failure)))
    if lock.synchronized(claimClose()) then transport.close()

  /** Whether the caller is the one to close the transport. Under the lock. */
  private def claimClose(): Boolean =
    val first = !closed
    closed = true
    first

  private def write(): Unit =
    var going = true
    while going do
      val (next, close) = lock.synchronized {
        if waiting.nonEmpty then (waiting.dequeue(), false)
        else
          writing = false
          (null, closing != null && claimClose())
      }
      if next == null then
        going = false
        if close then
          closing()
          transport.close()
      else
        transport.write(
          next.frame,
          () => { left(next.frame.length); quietly(next.done()) },
          t => { left(next.frame.length); quietly(next.error(t)) }
        )

  private def left(n: Int): Unit =
    lock.synchronized {
      bytes -= n
      if held && bytes <= Hold / 2 then
        held = false
        transport.resume()
    }

  private def quietly(body: => Unit): Unit =
    try body
    catch case NonFatal(_) => ()

private[websocket] object Outbox:
  /** The bytes that may wait before the client is no longer read. */
  final val Hold = 256L * 1024
