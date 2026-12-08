package com.anjunar.scalaee.websocket.internal

import com.anjunar.scalaee.reflection.{ClassDescriptor, Invocability, Method, Reflection}
import com.anjunar.scalaee.servlet.container.DeploymentProblem
import com.anjunar.scalaee.websocket.*

/** What a callback's parameter is bound to (docs/ARCHITECTURE.md 5.3). */
private[websocket] enum Argument:
  case SessionArg
  case ConfigArg
  case TextArg
  case ErrorArg
  case ReasonArg
  case PathArg(name: String)

/** The values a callback may take, for one call. */
private[websocket] final case class CallValues(
    session: Session,
    config: ServerEndpointConfig,
    text: String = null,
    error: Throwable = null,
    reason: CloseReason = null
)

/** One annotated method and how to call it, through Reflection's generated dispatcher (never `Method.invoke` of the
  * JDK).
  */
private[websocket] final class Callback(val method: Method[Any], val arguments: Vector[Argument]):
  def call(target: Any, values: CallValues): Unit =
    val args = arguments.map {
      case Argument.SessionArg    => values.session
      case Argument.ConfigArg     => values.config
      case Argument.TextArg       => values.text
      case Argument.ErrorArg      => values.error
      case Argument.ReasonArg     => values.reason
      case Argument.PathArg(name) => values.session.pathParameters.getOrElse(name, null)
    }
    method.invoke(target, args*)

/** An endpoint class read from its descriptor (5.1 to 5.3): its path, its configurator, its four callbacks. */
private[websocket] final class EndpointModel(
    val descriptor: ClassDescriptor[Any],
    val template: PathTemplate,
    val configurator: Option[ClassDescriptor[Any]],
    val onOpen: Option[Callback],
    val onMessage: Option[Callback],
    val maxMessageSize: Long,
    val onClose: Option[Callback],
    val onError: Option[Callback]
):
  override def toString: String = s"${descriptor.fullName} at ${template.path}"

private[websocket] object EndpointModel:
  /** The model of `descriptor`, or its problems (codes WS1nn, docs/ARCHITECTURE.md 5.6). */
  def read(descriptor: ClassDescriptor[?]): Either[Seq[DeploymentProblem], EndpointModel] =
    val d        = descriptor.asInstanceOf[ClassDescriptor[Any]]
    val name     = d.fullName
    val problems = Vector.newBuilder[DeploymentProblem]
    def problem(code: String, message: String): Unit = problems += DeploymentProblem(code, s"$name: $message")

    val annotation = d.annotation[ServerEndpoint]
    if annotation.isEmpty then problem("WS101", "does not carry @ServerEndpoint")
    val template = annotation.flatMap { a =>
      PathTemplate.parse(a.value) match
        case Right(t)  => Some(t)
        case Left(why) =>
          problem("WS101", why)
          None
    }
    val variables = template.map(_.variables.toSet).getOrElse(Set.empty)

    val configurator = annotation.map(_.configurator).filter(_ != classOf[ServerEndpointConfig.Configurator]).flatMap { cls =>
      val found = Reflection.registry.forClass(cls.asInstanceOf[Class[Any]])
      if found.isEmpty then
        problem("WS107", s"its configurator ${cls.getName} is not described by Scala EE Reflection; mark it with @reflect or widen the reflection scope")
      found
    }

    def callback(kind: String, methods: Seq[Method[Any]], allowed: Set[String]): Option[Callback] =
      if methods.size > 1 then
        problem("WS102", s"@$kind on ${methods.size} methods (${methods.map(_.name).mkString(", ")}); one is allowed")
        None
      else
        methods.headOption.flatMap { m =>
          var ok = true
          if m.invocability != Invocability.Invocable then
            problem("WS105", s"@$kind ${m.name} cannot be called: ${m.invocability}")
            ok = false
          val args = m.parameters.toVector.map { p =>
            val c = p.runtimeClass
            p.annotation[PathParam] match
              case Some(pp) =>
                if c != classOf[String] then
                  problem("WS103", s"@$kind ${m.name}: @PathParam(\"${pp.value}\") ${p.name} is not a String")
                  ok = false
                else if !variables.contains(pp.value) then
                  problem("WS103", s"@$kind ${m.name}: @PathParam(\"${pp.value}\") names no variable of ${template.fold("the path")(_.path)}")
                  ok = false
                Argument.PathArg(pp.value)
              case None =>
                val arg =
                  if c == classOf[Session] then Some(Argument.SessionArg)
                  else if c == classOf[ServerEndpointConfig] && allowed("config") then Some(Argument.ConfigArg)
                  else if c == classOf[String] && allowed("text") then Some(Argument.TextArg)
                  else if c == classOf[Throwable] && allowed("error") then Some(Argument.ErrorArg)
                  else if c == classOf[CloseReason] && allowed("reason") then Some(Argument.ReasonArg)
                  else None
                arg.getOrElse {
                  problem("WS103", s"@$kind ${m.name}: the parameter ${p.name}: ${p.tpe} cannot be bound here")
                  ok = false
                  Argument.SessionArg
                }
          }
          def once(arg: Argument, what: String): Unit =
            val n = args.count(_ == arg)
            if n > 1 then
              problem("WS103", s"@$kind ${m.name} takes $what $n times")
              ok = false
          once(Argument.SessionArg, "the Session")
          once(Argument.ConfigArg, "the ServerEndpointConfig")
          once(Argument.ErrorArg, "the Throwable")
          once(Argument.ReasonArg, "the CloseReason")
          if allowed("text") && args.count(_ == Argument.TextArg) != 1 then
            problem("WS104", s"@$kind ${m.name} takes ${args.count(_ == Argument.TextArg)} String parameters without @PathParam; one is the message")
            ok = false
          if allowed("error") && !args.contains(Argument.ErrorArg) then
            problem("WS104", s"@$kind ${m.name} takes no Throwable")
            ok = false
          if ok then Some(new Callback(m, args)) else None
        }

    def annotated(f: Method[Any] => Boolean): Seq[Method[Any]] = d.methods.filter(f)
    val onOpen    = callback("OnOpen", annotated(_.isAnnotated[OnOpen]), Set("config"))
    val messages  = annotated(_.isAnnotated[OnMessage])
    val onMessage = callback("OnMessage", messages, Set("text"))
    val maxSize   = messages.headOption.flatMap(_.annotation[OnMessage]).map(_.maxMessageSize).getOrElse(-1L)
    val onClose   = callback("OnClose", annotated(_.isAnnotated[OnClose]), Set("reason"))
    val onError   = callback("OnError", annotated(_.isAnnotated[OnError]), Set("error"))

    val found = problems.result()
    if found.nonEmpty then Left(found)
    else Right(new EndpointModel(d, template.get, configurator.map(_.asInstanceOf[ClassDescriptor[Any]]), onOpen, onMessage, maxSize, onClose, onError))
