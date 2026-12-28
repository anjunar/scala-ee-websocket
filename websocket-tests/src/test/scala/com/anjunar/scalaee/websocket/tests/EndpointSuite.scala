package com.anjunar.scalaee.websocket.tests

import scala.collection.mutable

import com.anjunar.scalaee.reflection.{ClassDescriptor, Reflection}
import com.anjunar.scalaee.servlet.container.{DeploymentException, InstanceHandle, Servlets}
import com.anjunar.scalaee.websocket.*
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo
import com.anjunar.scalaee.websocket.internal.*
import com.anjunar.scalaee.websocket.tests.broken.*
import com.anjunar.scalaee.websocket.tests.fixtures.*

class EndpointSuite extends munit.FunSuite:

  private def model[T](using com.anjunar.scalaee.reflection.TypeToken[T]): EndpointModel =
    EndpointModel.read(Reflection.of[T]) match
      case Right(m) => m
      case Left(p)  => fail(p.mkString("; "))

  private def problems[T](using com.anjunar.scalaee.reflection.TypeToken[T]): Seq[String] =
    EndpointModel.read(Reflection.of[T]) match
      case Right(_) => Nil
      case Left(p)  => p.map(_.toString)

  test("path templates match whole segments; literals beat variables") {
    val t = PathTemplate.parse("/rooms/{room}/chat").toOption.get
    assertEquals(t.matches("/rooms/kitchen/chat"), Some(Map("room" -> "kitchen")))
    assertEquals(t.matches("/rooms//chat"), None)
    assertEquals(t.matches("/rooms/kitchen/chat/"), None)
    assertEquals(t.matches("/rooms/kitchen"), None)
    val exact = PathTemplate.parse("/rooms/lobby/chat").toOption.get
    assertEquals(Seq(t, exact).sorted(using PathTemplate.precedence).head, exact)
    assert(PathTemplate.parse("/a/{b}{c}").isLeft)
    assert(PathTemplate.parse("/a/{b}/{b}").isLeft)
    assert(PathTemplate.parse("a").isLeft)
  }

  test("an endpoint's model") {
    val m = model[RoomEndpoint]
    assertEquals(m.template.path, "/rooms/{room}")
    assertEquals(m.maxMessageSize, 32L)
    assertEquals(m.onOpen.map(_.arguments.toList), Some(List(Argument.SessionArg, Argument.PathArg("room"), Argument.ConfigArg)))
    assertEquals(m.onMessage.map(_.arguments.toList), Some(List(Argument.TextArg, Argument.SessionArg)))
    assertEquals(m.onClose.map(_.arguments.toList), Some(List(Argument.ReasonArg, Argument.PathArg("room"))))
    assertEquals(m.onError.map(_.arguments.toList), Some(List(Argument.SessionArg, Argument.ErrorArg)))
    assert(m.configurator.isEmpty)
    assertEquals(model[QuietEndpoint].maxMessageSize, -1L)
    assertEquals(model[WhoEndpoint].configurator.map(_.fullName), Some(classOf[WhoConfigurator].getName))
  }

  test("endpoints that are wrong: their problems") {
    assertEquals(problems[TwoMessages].map(_.take(5)), Seq("WS102"))
    assertEquals(problems[BadPathParam].map(_.take(5)), Seq("WS103", "WS103"))
    assert(problems[BadPathParam].exists(_.contains("@PathParam(\"rooom\") names no variable")), problems[BadPathParam])
    assert(problems[BadPathParam].exists(_.contains("is not a String")), problems[BadPathParam])
    assertEquals(problems[ErrorWithoutThrowable].map(_.take(5)).sorted, Seq("WS104", "WS104"))
    assertEquals(problems[BadTemplate].map(_.take(5)), Seq("WS101"))
  }

  test("install: every problem at once, and a clash of paths") {
    val e = intercept[DeploymentException] {
      WebSocketDeploymentInfo().discover("com.anjunar.scalaee.websocket.tests.broken").install(Servlets.deployment)
    }
    val codes = e.problems.map(_.code)
    assert(codes.contains("WS101") && codes.contains("WS102") && codes.contains("WS103") && codes.contains("WS104"), codes)
    val clash = intercept[DeploymentException] {
      WebSocketDeploymentInfo().addEndpoints(Reflection.of[RoomEndpoint], Reflection.of[SamePath]).install(Servlets.deployment)
    }
    assertEquals(clash.problems.map(_.code), Seq("WS106"))
  }

  test("discover finds the endpoints of a package") {
    val found = WebSocketDeploymentInfo().discover("com.anjunar.scalaee.websocket.tests.fixtures").endpointClasses.map(_.name)
    assertEquals(found, Seq("FloodEndpoint", "PushedEndpoint", "QuietEndpoint", "RoomEndpoint", "WhoEndpoint"))
  }

  private final class Run[T](m: EndpointModel, value: T):
    var released = false
    val handle = new InstanceHandle[Any]:
      def instance: Any   = value
      def release(): Unit = released = true
    val transport = new FakeTransport
    val config = new ServerEndpointConfig:
      def path: String                              = m.template.path
      def endpointClass: ClassDescriptor[?]         = m.descriptor
      val userProperties: mutable.Map[String, Any] = mutable.HashMap("who" -> "Mara")
    val connection = new Connection(transport, new ManualTimers,
      ConnectionSettings(if m.maxMessageSize > 0 then m.maxMessageSize else 1024, 0, false, 1000))
    val logged = mutable.ArrayBuffer.empty[String]
    val session = new EndpointSession(m, handle, config, connection, "/rooms/kitchen", None, Map("room" -> "kitchen"),
      (message, _) => logged += message)
    connection.start(session)(session.opened())
    def sent: Seq[String] = transport.frames.map { (op, p) =>
      if op == Opcode.Close then s"close ${((p(0) & 0xff) << 8) | (p(1) & 0xff)} ${new String(p.drop(2), "UTF-8")}"
      else s"$op ${new String(p, "UTF-8")}"
    }

  test("a connection's life: open, messages, a failing method, close") {
    val endpoint = new RoomEndpoint
    val run      = new Run(model[RoomEndpoint], endpoint)
    run.transport.send(ClientFrames.text("hi"))
    run.transport.send(ClientFrames.text("boom"))
    assertEquals(endpoint.events.toSeq, Seq(
      "open kitchen /rooms/{room} Mara",
      "message hi",
      "message boom",
      "error boom"
    ))
    assertEquals(run.sent, Seq("1 echo hi", "close 1011 message failed"))
    assert(!run.session.isOpen)
    run.transport.send(ClientFrames.close(1011))
    assertEquals(endpoint.events.last, "close kitchen 1011 message failed")
    assert(run.released)
  }

  test("the endpoint closes; the message limit of @OnMessage") {
    val endpoint = new RoomEndpoint
    val run      = new Run(model[RoomEndpoint], endpoint)
    run.transport.send(ClientFrames.text("close"))
    run.transport.send(ClientFrames.close(1008))
    assertEquals(endpoint.events.drop(1).toSeq, Seq("message close", "close kitchen 1008 asked to"))
    val second = new RoomEndpoint
    val big    = new Run(model[RoomEndpoint], second)
    big.transport.send(ClientFrames.text("x" * 33))
    assertEquals(second.events.drop(1).toSeq, Seq("error a message longer than 32 bytes", "close kitchen 1009 a message longer than 32 bytes"))
  }

  test("a programmatic endpoint shares discovery, the model and the connection engine") {
    import com.anjunar.scalaee.websocket.tests.programmatic.RoomSocket
    val m = model[RoomSocket]
    assertEquals(m.template.path, "/values/{room}")
    assertEquals(m.maxMessageSize, 32L)
    assert(m.onError.isEmpty)
    val deployment = WebSocketDeploymentInfo().discover("com.anjunar.scalaee.websocket.tests.programmatic")
    assertEquals(deployment.endpointClasses.map(_.name), Seq("RoomSocket"))
    deployment.install(Servlets.deployment)
    val endpoint = new RoomSocket
    val run = new Run(m, endpoint)
    run.transport.send(ClientFrames.text("hi"))
    run.transport.send(ClientFrames.close(1000))
    assertEquals(endpoint.events.toSeq, Seq("open kitchen", "message hi", "close"))
    assert(run.sent.head == "1 echo hi")
    assert(run.released)
  }

  test("a text message for an endpoint without @OnMessage: 1003") {
    val run = new Run(model[QuietEndpoint], new QuietEndpoint)
    run.transport.send(ClientFrames.text("anyone?"))
    assertEquals(run.sent, Seq("close 1003 this endpoint takes no text messages"))
    assert(!run.session.isOpen)
  }
