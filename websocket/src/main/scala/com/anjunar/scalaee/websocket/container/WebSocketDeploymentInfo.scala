package com.anjunar.scalaee.websocket.container

import scala.collection.mutable

import com.anjunar.scalaee.reflection.{ClassDescriptor, Reflection}
import com.anjunar.scalaee.servlet.DispatcherType
import com.anjunar.scalaee.servlet.container.{DeploymentException, DeploymentInfo, DeploymentProblem, Servlets}
import com.anjunar.scalaee.websocket.ServerEndpoint
import com.anjunar.scalaee.websocket.internal.{EndpointModel, PathTemplate, UpgradeFilter}

/** The WebSocket endpoints of a servlet deployment (docs/ARCHITECTURE.md 7.1; Undertow's `WebSocketDeploymentInfo`):
  * classes that carry `@ServerEndpoint`, added one by one or found in Scala EE Reflection's registry, and the limits of
  * their connections. [[install]] adds them to a servlet deployment's `DeploymentInfo` as a filter that answers the
  * handshakes:
  *
  * {{{
  * val info = Servlets.deployment.setContextPath("/").addServlet(…)
  * WebSocketDeploymentInfo().addEndpoint(Reflection.of[ChatSocket]).install(info)
  * }}}
  *
  * The endpoints are created by the deployment's class instance factory, so they are CDI beans where Scala EE Servlet's
  * CDI integration is installed (`ServletCdi.install`), before or after this.
  */
final class WebSocketDeploymentInfo:
  private val endpoints = mutable.LinkedHashSet.empty[ClassDescriptor[?]]

  /** The limit of a text message where `@OnMessage` sets none: 64 KiB of UTF-8. */
  var maxMessageSize: Long = 64L * 1024
  /** How long the closing handshake waits for the client's close frame before the connection closes: 5 seconds. */
  var closeTimeoutMillis: Long = 5000L
  /** A connection without a byte read or written for this long is closed with 1001; 0, the default, sets none: the
    * server's `ServerOptions.UpgradeIdleTimeout` applies.
    */
  var idleTimeoutMillis: Long = 0L

  def addEndpoint(endpointClass: ClassDescriptor[?]): WebSocketDeploymentInfo =
    endpoints += endpointClass
    this

  def addEndpoints(endpointClasses: ClassDescriptor[?]*): WebSocketDeploymentInfo =
    endpointClasses.foreach(addEndpoint)
    this

  /** Adds every class of Reflection's registry that carries `@ServerEndpoint`, in the order of their names. */
  def discover(): WebSocketDeploymentInfo = discoverIn(Nil)

  /** As `discover()`, limited to the classes of `packages` and their subpackages. */
  def discover(packages: String*): WebSocketDeploymentInfo = discoverIn(packages)

  private def discoverIn(packages: Seq[String]): WebSocketDeploymentInfo =
    def inScope(d: ClassDescriptor[?]): Boolean =
      packages.isEmpty || packages.exists(p => d.packageName == p || d.packageName.startsWith(p + "."))
    Reflection.registry.annotatedWith[ServerEndpoint]
      .filter(inScope).sortBy(_.fullName).foreach(addEndpoint)
    this

  def setMaxMessageSize(bytes: Long): WebSocketDeploymentInfo =
    require(bytes > 0, "the message limit must be positive")
    maxMessageSize = bytes
    this

  def setCloseTimeout(millis: Long): WebSocketDeploymentInfo =
    require(millis > 0, "the close time-out must be positive")
    closeTimeoutMillis = millis
    this

  def setIdleTimeout(millis: Long): WebSocketDeploymentInfo =
    require(millis >= 0, "the idle time-out cannot be negative")
    idleTimeoutMillis = millis
    this

  /** The endpoint classes added so far. */
  def endpointClasses: Seq[ClassDescriptor[?]] = endpoints.toSeq

  /** Reads the endpoints and adds the filter that answers their handshakes to `info`, mapped to every path for requests
    * (7.1); filters added to `info` before it run before it. Throws a `DeploymentException` with every problem of the
    * endpoints (codes WS101 to WS107, 5.6).
    */
  def install(info: DeploymentInfo): DeploymentInfo =
    val models = endpoints.toSeq.map(EndpointModel.read)
    val found  = models.collect { case Left(p) => p }.flatten
    val read   = models.collect { case Right(m) => m }
    val paths  = read.groupBy(_.template.segments.map {
      case PathTemplate.Segment.Literal(t)  => t
      case PathTemplate.Segment.Variable(_) => "{}"
    })
    val clashes = paths.values.filter(_.size > 1).map { ms =>
      DeploymentProblem("WS106", s"${ms.map(_.descriptor.fullName).mkString(" and ")} have the same path ${ms.head.template.path}")
    }
    val all = found ++ clashes
    if all.nonEmpty then throw new DeploymentException(all)
    val filter = new UpgradeFilter(read, this, info)
    info.addFilter(Servlets.filter(UpgradeFilter.Name, filter).setAsyncSupported(true))
    info.addFilterUrlMapping(UpgradeFilter.Name, "/*", DispatcherType.Request)

object WebSocketDeploymentInfo:
  def apply(): WebSocketDeploymentInfo = new WebSocketDeploymentInfo
