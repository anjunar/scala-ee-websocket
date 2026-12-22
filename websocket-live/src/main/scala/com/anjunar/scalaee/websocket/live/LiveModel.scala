package com.anjunar.scalaee.websocket.live

import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Success}
import scala.util.control.NoStackTrace

/** A model that the server holds and that others follow (docs/ARCHITECTURE.md 12.1): the result of a [[LiveContract]]'s
  * methods. On the server it is a `LiveSource`, on a client nobody makes one: `follow` names it.
  */
abstract class LiveModel[T] private[live] ():
  /** Tells `follower` the state now and each one after it, until the function that is given back is called. */
  private[live] def open(follower: Follower): () => Unit

object LiveModel:
  /** A model that is found later, by a query for example that nothing can wait for on Node.js. A failure refuses it as an
    * exception of the contract's method does.
    */
  def later[T](model: Future[LiveModel[T]]): LiveModel[T] = new LiveModel[T]:
    private[live] def open(follower: Follower): () => Unit =
      val lock            = new Object
      var closed          = false
      var close: () => Unit = null
      model.onComplete { found =>
        val go = lock.synchronized(!closed)
        if go then
          found match
            case Success(m) =>
              try
                val c   = m.open(follower)
                val now = lock.synchronized {
                  if !closed then close = c
                  closed
                }
                if now then c()
              catch case scala.util.control.NonFatal(t) => follower.refused(t)
            case Failure(t) => follower.refused(t)
      }(using ExecutionContext.parasitic)
      () =>
        val c = lock.synchronized {
          closed = true
          close
        }
        if c != null then c()

/** Who follows a model, as its source sees them: one connection of the server's. */
private[live] trait Follower:
  /** The whole state as a document, rendered. The future completes when the client's connection has taken it. */
  def state(document: String): Future[Unit]

  /** What differs from the state told last, rendered. */
  def change(delta: String): Future[Unit]

  /** Nothing more will come. */
  def ended(): Unit

  /** The model is not the caller's to follow, or cannot be written. */
  def refused(cause: Throwable): Unit

/** Thrown by a contract's method, on the server: whoever asked may not follow the model, or there is none. The client
  * gets `reason`, in [[LiveState.Failed]]; of any other exception it learns only that it failed.
  */
final class LiveRefusedException(val reason: String) extends RuntimeException(reason) with NoStackTrace
