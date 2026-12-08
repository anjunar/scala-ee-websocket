package com.anjunar.scalaee.websocket

import scala.collection.mutable

import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.UserPrincipal
import com.anjunar.scalaee.servlet.http.HttpSession

/** One handshake's view of its endpoint (docs/ARCHITECTURE.md 5.4; Jakarta's `ServerEndpointConfig`). Unlike
  * Jakarta's, it is made per handshake: [[userProperties]] is fresh for each, so that two handshakes at once never see
  * each other's values, and becomes the [[Session.userProperties]] of the connection that follows.
  */
trait ServerEndpointConfig:
  /** The path template of `@ServerEndpoint`. */
  def path: String
  /** The endpoint's class, with its annotations. */
  def endpointClass: ClassDescriptor[?]
  def userProperties: mutable.Map[String, Any]

object ServerEndpointConfig:
  /** Sees every handshake of the endpoints that name it in `@ServerEndpoint(configurator = …)` before the connection
    * opens (5.4): the moment the HTTP request, its headers and its session still exist. Created once per endpoint by
    * the deployment's class instance factory, a CDI bean where CDI is installed; called from several threads at once.
    * What it throws refuses the handshake with 500.
    */
  trait Configurator:
    def modifyHandshake(config: ServerEndpointConfig, request: HandshakeRequest, response: HandshakeResponse): Unit = ()

/** The HTTP request of a handshake (5.4; Jakarta's `HandshakeRequest`). Valid during `modifyHandshake` only. */
trait HandshakeRequest:
  /** The header fields by name; a name's case does not matter for lookups. */
  def headers: Map[String, Seq[String]]
  /** The first value of a header field. */
  def header(name: String): Option[String]
  /** The request's session if it has one; a handshake never creates one. */
  def httpSession: Option[HttpSession]
  /** The principal an authentication mechanism in front of the endpoint set for the request (Scala EE Servlet's
    * `Authentication`), if any.
    */
  def userPrincipal: Option[UserPrincipal]
  /** The path as the client sent it, without the query, still encoded. */
  def requestUri: String
  def queryString: Option[String]

/** The 101 of a handshake (5.4; Jakarta's `HandshakeResponse`): header fields to send with it. */
trait HandshakeResponse:
  def setHeader(name: String, value: String): Unit
  def addHeader(name: String, value: String): Unit
