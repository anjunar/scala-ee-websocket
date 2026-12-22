package com.anjunar.scalaee.websocket.live.internal

import scala.quoted.*

import com.anjunar.scalaee.reflection.TypeToken
import com.anjunar.scalaee.websocket.live.*

/** The macros of [[LiveContract]] and [[LiveClient]] (docs/ARCHITECTURE.md 12.1): they read the contract's methods while the
  * application is compiled.
  */
private[live] object LiveMacro:
  def table[C: Type](using Quotes): Expr[LiveTable[C]] = new LiveMacro[C].table

  def call[C: Type, T: Type](method: Expr[C => LiveModel[T]])(using Quotes): Expr[LiveCall[T]] =
    new LiveMacro[C].call[T](method)

private final class LiveMacro[C: Type](using quotes: Quotes):
  import quotes.reflect.*

  private val contract = TypeRepr.of[C]
  private val name     = contract.typeSymbol.name

  private def token[T: Type](what: String): Expr[TypeToken[T]] =
    Expr.summon[TypeToken[T]].getOrElse(report.errorAndAbort(s"$what: the type ${Type.show[T]} is not known here."))

  def table: Expr[LiveTable[C]] =
    if !contract.typeSymbol.flags.is(Flags.Trait) then report.errorAndAbort(s"$name is no trait: a contract is one, with a method for each model.")
    val methods = contract.typeSymbol.methodMembers.filter(m => m.flags.is(Flags.Deferred) && !m.flags.is(Flags.Synthetic))
    if methods.isEmpty then report.errorAndAbort(s"$name has no method that names a model: def board(id: UUID): LiveModel[Board].")
    if !contract.baseClasses.exists(_.hasAnnotation(TypeRepr.of[Live].typeSymbol)) then
      report.errorAndAbort(s"$name lacks @Live, by which its models are described for the JSON mapper.")
    methods.groupBy(_.name).valuesIterator.find(_.size > 1).foreach { same =>
      report.errorAndAbort(s"$name.${same.head.name} is there ${same.size} times: a model has one name.")
    }
    val channels = methods.sortBy(_.name).map(channel)
    '{ new LiveTable[C](Vector(${ Varargs(channels) }*)) }

  private def channel(method: Symbol): Expr[LiveChannel[C]] =
    val title               = s"$name.${method.name}"
    val (parameters, model) = signature(method)
    val types               = parameters.map { (parameter, tpe) =>
      tpe.asType match
        case '[p] => '{ ${ token[p](s"$title, $parameter") }.tpe }
    }
    val invoke = Lambda(
      Symbol.spliceOwner,
      MethodType(List("contract", "arguments"))(_ => List(contract, TypeRepr.of[IndexedSeq[Any]]), _ => TypeRepr.of[LiveModel[?]]),
      { case (_, List(receiver, arguments)) =>
        val called = Ref(receiver.symbol).select(method)
        val values = parameters.zipWithIndex.map { case ((_, tpe), index) =>
          val value = Select.unique(Ref(arguments.symbol), "apply").appliedTo(Literal(IntConstant(index)))
          Select.unique(value, "asInstanceOf").appliedToType(tpe)
        }
        if method.paramSymss.isEmpty then called else called.appliedToArgs(values)
      case _ => report.errorAndAbort(title)
      }
    ).asExprOf[(C, IndexedSeq[Any]) => LiveModel[?]]
    model.asType match
      case '[m] =>
        '{ new LiveChannel[C](${ Expr(method.name) }, Vector(${ Varargs(types) }*), ${ token[m](title) }.tpe, $invoke) }

  /** The parameters with their types, and the type of the model. */
  private def signature(method: Symbol): (List[(String, TypeRepr)], TypeRepr) =
    val title               = s"$name.${method.name}"
    def refuse(why: String): Nothing = report.errorAndAbort(s"$title $why", method.pos.getOrElse(Position.ofMacroExpansion))
    def modelOf(result: TypeRepr): TypeRepr =
      result.asType match
        case '[LiveModel[t]] => TypeRepr.of[t]
        case _               => refuse(s"answers ${result.show}: a method of a contract answers a LiveModel.")
    contract.memberType(method) match
      case m: MethodType =>
        if m.isImplicit || m.isContextual then refuse("takes given parameters, which cannot be sent.")
        m.resType match
          case _: MethodType => refuse("has more than one list of parameters.")
          case _             => ()
        val parameters = m.paramNames.zip(m.paramTypes).map { (n, t) =>
          t match
            case ByNameType(_)                                                       => refuse(s"takes $n by name.")
            case AnnotatedType(_, a) if a.tpe.typeSymbol.name == "Repeated"           => refuse(s"takes $n repeatedly; take a Seq.")
            case other if other.typeSymbol == defn.RepeatedParamClass                 => refuse(s"takes $n repeatedly; take a Seq.")
            case other                                                               => n -> other
        }
        (parameters, modelOf(m.resType))
      case _: PolyType      => refuse("has type parameters.")
      case ByNameType(result) => (Nil, modelOf(result))
      case result           => (Nil, modelOf(result))

  def call[T: Type](method: Expr[C => LiveModel[T]]): Expr[LiveCall[T]] =
    def notACall(): Nothing =
      report.errorAndAbort(s"A model is named by a call of one method of $name, such as _.board(id).", method)
    val (contractParameter, body) = strip(method.asTerm) match
      case Lambda(List(parameter), inner) => (parameter.symbol, inner)
      case _                              => notACall()
    val (called, arguments) = strip(body) match
      case Apply(select, values) => (strip(select), values)
      case other                 => (other, Nil)
    val declared = called match
      case select @ Select(receiver, _) if strip(receiver).symbol == contractParameter && select.symbol.isDefDef => select.symbol
      case _                                                                                                    => notACall()
    val (parameters, _) = signature(declared)
    val usesContract    = new TreeAccumulator[Boolean]:
      def foldTree(found: Boolean, tree: Tree)(owner: Symbol): Boolean =
        found || (tree match
          case reference: Ident if reference.symbol == contractParameter => true
          case _                                                         => foldOverTree(found, tree)(owner)
        )
    val values = parameters.zip(arguments).map { case ((parameter, tpe), argument) =>
      if usesContract.foldTree(false, argument)(Symbol.spliceOwner) then
        report.errorAndAbort(s"$name.${declared.name}: $parameter needs a value here: a default is the server's, and it is not asked.", method)
      tpe.asType match
        case '[p] =>
          val value = strip(argument).changeOwner(Symbol.spliceOwner).asExprOf[p]
          '{ (($value: Any), ${ token[p](s"$name.${declared.name}, $parameter") }: TypeToken[?]) }
    }
    '{ LiveCall[T](${ Expr(declared.name) }, ${ Varargs(values) }*)(using ${ token[T](s"$name.${declared.name}") }) }

  private def strip(term: Term): Term = term match
    case Inlined(_, Nil, inner) => strip(inner)
    case Typed(inner, _)        => strip(inner)
    case Block(Nil, inner)      => strip(inner)
    case NamedArg(_, inner)     => strip(inner)
    case other                  => other
