package com.anjunar.scalaee.websocket.internal

/** A path of `@ServerEndpoint` (docs/ARCHITECTURE.md 5.2): segments that are literals or a whole-segment variable,
  * `/game/{room}` (Jakarta WebSocket 3.1.1, level 1 URI templates).
  */
private[websocket] final case class PathTemplate(path: String, segments: Vector[PathTemplate.Segment]):
  import PathTemplate.Segment

  def variables: Seq[String] = segments.collect { case Segment.Variable(n) => n }

  /** The variables' values when `requestPath` (decoded, context-relative) matches. */
  def matches(requestPath: String): Option[Map[String, String]] =
    val parts = requestPath.split("/", -1)
    if parts.length != segments.length + 1 || parts(0).nonEmpty then None
    else
      var values = Map.empty[String, String]
      var i      = 0
      var ok     = true
      while ok && i < segments.length do
        segments(i) match
          case Segment.Literal(text) => ok = parts(i + 1) == text
          case Segment.Variable(name) =>
            ok = parts(i + 1).nonEmpty
            values += name -> parts(i + 1)
        i += 1
      if ok then Some(values) else None

private[websocket] object PathTemplate:
  enum Segment:
    case Literal(text: String)
    case Variable(name: String)

  /** The template of `path`, or why it is none. */
  def parse(path: String): Either[String, PathTemplate] =
    if !path.startsWith("/") then Left(s"the path '$path' does not start with '/'")
    else
      val parts = path.split("/", -1).toVector.drop(1)
      val segments = parts.map { p =>
        if p.startsWith("{") && p.endsWith("}") && p.length > 2 && !p.substring(1, p.length - 1).exists("{}/".contains(_))
        then Right(Segment.Variable(p.substring(1, p.length - 1)))
        else if p.exists("{}".contains(_)) then Left(s"the segment '$p' of '$path' is neither a literal nor a whole variable")
        else Right(Segment.Literal(p))
      }
      segments.collectFirst { case Left(why) => why } match
        case Some(why) => Left(why)
        case None =>
          val t     = PathTemplate(path, segments.collect { case Right(s) => s })
          val names = t.variables
          names.diff(names.distinct).headOption match
            case Some(dup) => Left(s"the variable '$dup' appears twice in '$path'")
            case None      => Right(t)

  /** Jakarta WebSocket 3.1.1: of two templates that match one path, the one with a literal where the other has a
    * variable, at the first segment where they differ, wins; an exact path beats every template.
    */
  val precedence: Ordering[PathTemplate] = (x, y) =>
    x.segments.zip(y.segments).iterator.map {
      case (Segment.Literal(_), Segment.Variable(_)) => -1
      case (Segment.Variable(_), Segment.Literal(_)) => 1
      case _                                         => 0
    }.find(_ != 0).getOrElse(0)
