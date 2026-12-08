package com.anjunar.scalaee.websocket.tests.server

import scala.concurrent.ExecutionContext.Implicits.global
import scala.util.{Failure, Success}

import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.websocket.*
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

/** Autobahn's endpoint (docs/ARCHITECTURE.md 8): every text message back, up to 16 MiB. */
@ServerEndpoint("/echo")
class EchoEndpoint:
  @OnMessage(maxMessageSize = 16L * 1024 * 1024)
  def echo(text: String, session: Session): Unit =
    val _ = session.sendText(text)

/** The browser check's endpoint, shaped like the stack's: the handshake reads the HTTP session, the endpoint greets,
  * answers, closes with a reason, fails.
  */
@ServerEndpoint(value = "/chat/{room}", configurator = classOf[SessionConfigurator])
class ChatEndpoint:
  @OnOpen
  def open(session: Session, @PathParam("room") room: String): Unit =
    val _ = session.sendText(s"hello ${session.userProperties.getOrElse("who", "?")} in $room")

  @OnMessage(maxMessageSize = 64L)
  def message(text: String, session: Session, @PathParam("room") room: String): Unit = text match
    case "close" => session.close(CloseReason(CloseCodes.ViolatedPolicy, "asked to"))
    case "boom"  => throw new IllegalStateException("boom")
    case _       => val _ = session.sendText(s"$room: $text")

/** Reads the user from the HTTP session, as the stack's handshake does, and marks the 101. */
@reflect
class SessionConfigurator extends ServerEndpointConfig.Configurator:
  override def modifyHandshake(config: ServerEndpointConfig, request: HandshakeRequest, response: HandshakeResponse): Unit =
    config.userProperties.update("who", request.httpSession.flatMap(_.getAttribute("who")).getOrElse("anonymous"))
    response.setHeader("X-Handshake", "seen")

/** `/` a page to run the browser check on, `/login?name=` puts a name into the session, `/shutdown` stops the server. */
final class Pages(stop: () => Unit) extends HttpServlet:
  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    request.servletPath match
      case "/login" =>
        request.getSession().setAttribute("who", request.getParameter("name").getOrElse("nobody"))
        response.contentType = "text/plain"
        response.writer.write("ok")
      case "/shutdown" =>
        response.contentType = "text/plain"
        response.writer.write("bye")
        stop()
      case _ =>
        response.contentType = "text/html; charset=UTF-8"
        response.writer.write("<!DOCTYPE html><html><head><title>scala-ee-websocket</title></head><body></body></html>")

/** The server of the browser check and of Autobahn, on the platform's engine: `TestServer [port]` (0 picks one). Prints
  * `listening <port>` once bound; `GET /shutdown` stops it.
  */
object TestServer:
  def main(args: Array[String]): Unit =
    val port   = Platform.args(args).headOption.fold(0)(_.toInt)
    var server = null: HttpServer
    val pages  = Servlets.servlet("pages", new Pages(() => { val _ = server.stop() }))
      .addMapping("/").addMapping("/login").addMapping("/shutdown")
    val info = Servlets.deployment.addServlet(pages)
    WebSocketDeploymentInfo().addEndpoints(Reflection.of[EchoEndpoint], Reflection.of[ChatEndpoint]).install(info)
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    server = HttpServer.builder.addHttpListener(port, "127.0.0.1").setHandler(manager.start()).build()
    server.start().onComplete {
      case Success(listeners) => Platform.announce(s"listening ${listeners.head.address.port}")
      case Failure(t)         => Platform.announce(s"failed ${t.getMessage}")
    }
