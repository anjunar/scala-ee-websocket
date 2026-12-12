package com.anjunar.scalaee.websocket.internal

private[websocket] object Platform:
  /** Not called: no write blocks on Node.js, where there is no other thread. */
  def aside(task: () => Unit): Unit = task()
