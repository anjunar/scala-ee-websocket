package com.anjunar.scalaee.websocket

import scala.annotation.StaticAnnotation

import com.anjunar.scalaee.reflection.annotation.reflect

// The annotations of docs/ARCHITECTURE.md 5.1, after Jakarta WebSocket's annotated server endpoints, read by the
// deployment through Scala EE Reflection. Each is marked `@reflect`: the endpoint classes that carry `@ServerEndpoint`
// are roots under `reflectionScope := Annotated`, and the arguments of every occurrence are readable at run time.

/** Declares a server endpoint at `value`, a path relative to the deployment's context: segments that are literals or
  * a whole-segment variable, `/game/{room}` (Jakarta's level 1 URI templates; 5.2). `configurator` sees every handshake
  * before the connection opens (5.4); the default, [[ServerEndpointConfig.Configurator]] itself, changes nothing.
  *
  * A connection gets an instance of its own, created by the deployment's class instance factory: a CDI bean where
  * Scala EE Servlet's CDI integration is installed, else through the public no-argument constructor (5.5).
  */
@reflect final class ServerEndpoint(
    val value: String,
    val configurator: Class[? <: ServerEndpointConfig.Configurator] = classOf[ServerEndpointConfig.Configurator]
) extends StaticAnnotation

/** The method called once the connection is open (5.3). Its parameters, in any order: the [[Session]], the
  * [[ServerEndpointConfig]] of the handshake, and `@PathParam` strings.
  */
@reflect final class OnOpen() extends StaticAnnotation

/** The method called with each whole text message (5.3): one `String` parameter without annotation, besides the
  * [[Session]] and `@PathParam` strings; the result is ignored, as is `Unit`'s. A message longer than `maxMessageSize`
  * bytes in UTF-8 closes the connection with 1009 (`CloseCodes.TooBig`) before it is read further; the default, -1,
  * stands for the deployment's limit (`WebSocketDeploymentInfo.setMaxMessageSize`, 64 KiB unless set).
  */
@reflect final class OnMessage(val maxMessageSize: Long = -1L) extends StaticAnnotation

/** The method called once when the connection has closed (5.3), however it closed: parameters among the [[Session]],
  * the [[CloseReason]] and `@PathParam` strings.
  */
@reflect final class OnClose() extends StaticAnnotation

/** The method called when the connection fails (5.3): a method of the endpoint threw, the client broke the protocol,
  * reading or writing failed. One `Throwable` parameter, besides the [[Session]] and `@PathParam` strings. The
  * connection closes after, and `@OnClose` follows.
  */
@reflect final class OnError() extends StaticAnnotation

/** Binds a variable of the endpoint's path template to a `String` parameter (5.2). */
@reflect final class PathParam(val value: String) extends StaticAnnotation
