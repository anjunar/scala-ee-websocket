package com.anjunar.scalaee.websocket.tests.broken

import com.anjunar.scalaee.websocket.*

// Endpoints that are wrong on purpose (docs/ARCHITECTURE.md 5.6): the unit tests read each and expect its problems.

@ServerEndpoint("/two-messages")
class TwoMessages:
  @OnMessage def a(text: String): Unit = ()
  @OnMessage def b(text: String): Unit = ()

@ServerEndpoint("/rooms/{room}")
class BadPathParam:
  @OnOpen def open(@PathParam("rooom") room: String): Unit = ()
  @OnClose def closed(@PathParam("room") room: Int): Unit = ()

@ServerEndpoint("/errors")
class ErrorWithoutThrowable:
  @OnError def failed(session: Session): Unit = ()
  @OnMessage def twoTexts(a: String, b: String): Unit = ()

@ServerEndpoint("rooms/{room")
class BadTemplate:
  @OnOpen def open(): Unit = ()

@ServerEndpoint("/rooms/{lobby}")
class SamePath:
  @OnOpen def open(): Unit = ()
