package com.anjunar.scalaee.websocket.cdi.tests

import scala.collection.mutable

import com.anjunar.scalaee.annotation.{PostConstruct, PreDestroy}
import com.anjunar.scalaee.cdi.context.ApplicationScoped
import com.anjunar.scalaee.cdi.inject.{Produces, Singleton}
import com.anjunar.scalaee.servlet.cdi.ServerStartup
import com.anjunar.scalaee.websocket.*

/** What happens, in order. The tests run on one execution: no locks. */
object Log:
  private val lines = mutable.ArrayBuffer.empty[String]
  def add(line: String): Unit = lines += line
  def take(): Seq[String] =
    val r = lines.toSeq
    lines.clear()
    r

/** The suite builds its deployments by hand: no server on port 8080, which another program may have. */
@Singleton class NoServer:
  @Produces def startup: ServerStartup = ServerStartup.Disabled

trait Greeter:
  def greet(name: String): String

@ApplicationScoped class FriendlyGreeter extends Greeter:
  def greet(name: String): String = s"Hello, $name"

/** Not a bean: created through CDI's `Unmanaged`, once per endpoint, with a bean injected (docs/ARCHITECTURE.md 5.4,
  * 5.5).
  */
class GreetConfigurator(greeter: Greeter) extends ServerEndpointConfig.Configurator:
  @PostConstruct def ready(): Unit = Log.add("configurator created")
  override def modifyHandshake(config: ServerEndpointConfig, request: HandshakeRequest, response: HandshakeResponse): Unit =
    config.userProperties.update("salutation", greeter.greet(request.header("X-Name").getOrElse("stranger")))

/** Not a bean: created through `Unmanaged` for each connection, with injection, `@PostConstruct` and `@PreDestroy`. */
@ServerEndpoint(value = "/greet", configurator = classOf[GreetConfigurator])
class GreetEndpoint(greeter: Greeter):
  @PostConstruct def ready(): Unit = Log.add("greet endpoint created")
  @PreDestroy def gone(): Unit     = Log.add("greet endpoint destroyed")

  @OnOpen
  def open(session: Session): Unit =
    val _ = session.sendText(session.userProperties.getOrElse("salutation", "?").toString)

  @OnMessage
  def message(text: String, session: Session): Unit =
    val _ = session.sendText(greeter.greet(text))

/** A bean: every connection gets the application-scoped instance. */
@ApplicationScoped
@ServerEndpoint("/count")
class CountEndpoint:
  private var n = 0
  @PostConstruct def ready(): Unit = Log.add("count endpoint created as a bean")

  @OnMessage
  def message(text: String, session: Session): Unit =
    n += 1
    val _ = session.sendText(n.toString)
