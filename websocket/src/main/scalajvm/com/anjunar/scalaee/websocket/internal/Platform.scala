package com.anjunar.scalaee.websocket.internal

private[websocket] object Platform:
  /** Runs a connection's writer on a virtual thread of its own. */
  def aside(task: () => Unit): Unit =
    val _ = Thread.ofVirtual().name("scala-ee-websocket-write").start(() => task())
