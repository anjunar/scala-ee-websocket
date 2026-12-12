package com.anjunar.scalaee.websocket.internal

import scala.collection.mutable
import scala.util.control.NonFatal

import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.{FilterChain, FilterConfig, UserPrincipal}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, InstanceFactory, InstanceHandle}
import com.anjunar.scalaee.servlet.http.{HttpFilter, HttpServletRequest, HttpServletResponse, HttpSession}
import com.anjunar.scalaee.websocket.*
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

/** The handshake (RFC 6455 4.2; docs/ARCHITECTURE.md 7.1), as a filter on every path of the deployment: a request that
  * asks for `websocket` on an endpoint's path is answered here, any other goes on along the chain. The checks of RFC
  * 6455 4.2.1 and of the page's origin (10.2), the configurator, the endpoint's instance, then Scala EE Servlet's
  * upgrade: the 101 goes out when the request's turn ends, and the connection starts on the connection's execution.
  */
private[websocket] final class UpgradeFilter(
    endpoints: Seq[EndpointModel],
    deployment: WebSocketDeploymentInfo,
    info: DeploymentInfo
) extends HttpFilter:
  /** The most specific template first (Jakarta WebSocket 3.1.1). */
  private val ordered = endpoints.sortBy(_.template)(using PathTemplate.precedence)

  // Made at `init`, when the deployment's class instance factory is final (CDI's integration may be installed after).
  private var factories     = Map.empty[EndpointModel, InstanceFactory[Any]]
  private var configurators = Map.empty[EndpointModel, ServerEndpointConfig.Configurator]
  private val configuratorHandles = mutable.ArrayBuffer.empty[InstanceHandle[Any]]

  override def init(config: FilterConfig): Unit =
    super.init(config)
    val factoryOf = info.classInstanceFactory
    factories = endpoints.map(m => m -> factoryOf(m.descriptor)).toMap
    configurators = endpoints.flatMap { m =>
      m.configurator.map { c =>
        val handle = factoryOf(c).createInstance()
        configuratorHandles += handle
        m -> handle.instance.asInstanceOf[ServerEndpointConfig.Configurator]
      }
    }.toMap

  override def destroy(): Unit =
    configuratorHandles.foreach(h => try h.release() catch case NonFatal(_) => ())
    configuratorHandles.clear()

  override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
    if !asksForWebSocket(request) then chain.doFilter(request, response)
    else
      val path = request.servletPath + request.pathInfo.getOrElse("")
      ordered.iterator.map(m => m -> m.template.matches(path)).collectFirst { case (m, Some(values)) => (m, values) } match
        case None                   => chain.doFilter(request, response)
        case Some((model, values)) => handshake(model, values, request, response)

  private def asksForWebSocket(request: HttpServletRequest): Boolean =
    request.getHeaders("Upgrade").flatMap(_.split(',')).exists(_.trim.equalsIgnoreCase("websocket"))

  /** RFC 6455 4.2.1 and 4.2.2. A request this side cannot switch is answered with 400, or 426 for another version. */
  private def handshake(model: EndpointModel, values: Map[String, String], request: HttpServletRequest, response: HttpServletResponse): Unit =
    val connectionOptions = request.getHeaders("Connection").flatMap(_.split(',')).map(_.trim)
    val key               = request.getHeader("Sec-WebSocket-Key").map(_.trim)
    if request.method != "GET" then response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED, "a WebSocket handshake is a GET")
    else if !connectionOptions.exists(_.equalsIgnoreCase("upgrade")) then
      response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Connection has no upgrade option")
    else if !request.getHeader("Sec-WebSocket-Version").map(_.trim).contains("13") then
      response.setHeader("Sec-WebSocket-Version", "13")
      response.sendError(426, "this server speaks WebSocket version 13")
    else if !key.exists(Accept.isValidKey) then
      response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Sec-WebSocket-Key is not 16 bytes in base64")
    else if !deployment.allowedOrigins.allows(origin(request), request.getHeader("Host")) then
      response.sendError(HttpServletResponse.SC_FORBIDDEN, "a page of this origin may not connect here")
    else
      val config = UpgradeFilter.Config(model.template.path, model.descriptor, mutable.HashMap.empty[String, Any])
      val accepted =
        try
          configurators.get(model).foreach(_.modifyHandshake(config, UpgradeFilter.Request(request), UpgradeFilter.Response(response)))
          true
        catch
          case NonFatal(t) =>
            ServletSeam.report(request, t)
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR)
            false
      if accepted then
        val handle = factories(model).createInstance()
        try
          response.setHeader("Sec-WebSocket-Accept", Accept.of(key.get))
          val requestUri  = request.requestURI
          val queryString = request.queryString
          val settings = ConnectionSettings(
            maxTextMessage = if model.maxMessageSize > 0 then model.maxMessageSize else deployment.maxMessageSize,
            maxBinaryMessage = 0L,
            acceptBinary = false,
            closeTimeoutMillis = deployment.closeTimeoutMillis,
            maxUnsent = deployment.maxUnsentBytes
          )
          val sameSession = if deployment.closeWithSession then SessionConnections.of(request) else None
          val timers   = ServletSeam.timers(request)
          val reporter = ServletSeam.reporter(request)
          val idle     = deployment.idleTimeoutMillis
          ServletSeam.upgrade(request) { transport =>
            if idle > 0 then transport.setIdleTimeout(idle)
            val connection = new Connection(transport, timers, settings)
            val session = new EndpointSession(model, handle, config, connection, requestUri, queryString, values,
              (message, t) => reporter(new RuntimeException(message, t)), () => sameSession.foreach(_.remove(connection)))
            connection.start(session) {
              session.opened()
              sameSession.foreach(_.add(connection))
            }
          }
        catch
          case NonFatal(t) =>
            handle.release()
            throw t

  /** The `Origin` field; more than one is no origin, which the check refuses. */
  private def origin(request: HttpServletRequest): Option[String] = request.getHeaders("Origin") match
    case Seq()  => None
    case values => Some(values.mkString(" "))

private[websocket] object UpgradeFilter:
  val Name = "scala-ee-websocket"

  final case class Config(path: String, endpointClass: ClassDescriptor[?], userProperties: mutable.Map[String, Any])
      extends ServerEndpointConfig

  /** The request as the configurator sees it; header names are matched without case. */
  final case class Request(request: HttpServletRequest) extends HandshakeRequest:
    lazy val headers: Map[String, Seq[String]] =
      val byName = request.headerNames.map(n => n -> request.getHeaders(n)).toMap
      new CaseInsensitiveMap(byName)
    def header(name: String): Option[String]       = request.getHeader(name)
    def httpSession: Option[HttpSession]           = request.getSession(false)
    def userPrincipal: Option[UserPrincipal]       = request.userPrincipal
    def requestUri: String                         = request.requestURI
    def queryString: Option[String]                = request.queryString

  final case class Response(response: HttpServletResponse) extends HandshakeResponse:
    def setHeader(name: String, value: String): Unit = response.setHeader(name, value)
    def addHeader(name: String, value: String): Unit = response.addHeader(name, value)

  /** A map whose lookups ignore the case of the key, as HTTP's header names do (ASCII: Scala.js has no `Locale`). */
  final class CaseInsensitiveMap(underlying: Map[String, Seq[String]]) extends Map[String, Seq[String]]:
    private def lowered(s: String): String = s.map(c => if c >= 'A' && c <= 'Z' then (c + 32).toChar else c)
    private val lower = underlying.map((k, v) => lowered(k) -> (k, v))
    def get(key: String): Option[Seq[String]] = lower.get(lowered(key)).map(_._2)
    def iterator: Iterator[(String, Seq[String])] = underlying.iterator
    def removed(key: String): Map[String, Seq[String]] =
      new CaseInsensitiveMap(underlying.filterNot(_._1.equalsIgnoreCase(key)))
    def updated[V1 >: Seq[String]](key: String, value: V1): Map[String, V1] =
      underlying.filterNot(_._1.equalsIgnoreCase(key)).updated(key, value)
