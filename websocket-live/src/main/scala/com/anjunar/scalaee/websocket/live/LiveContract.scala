package com.anjunar.scalaee.websocket.live

import scala.annotation.StaticAnnotation

import com.anjunar.scalaee.reflection.{Type, TypeToken}
import com.anjunar.scalaee.reflection.annotation.reflect

/** Marks a contract of live models (docs/ARCHITECTURE.md 12.1), so that Reflection describes the models its methods name:
  * the JSON mapper needs that on both sides.
  */
@reflect
final class Live extends StaticAnnotation

/** The live models of an application, as one trait for the server and its clients (docs/ARCHITECTURE.md 12.1). Every
  * method names a model and says what it takes to find it:
  *
  * {{{
  * @Live
  * trait Boards:
  *   def board(id: UUID): LiveModel[Board]
  *   def visitors: LiveModel[Visitors]
  *
  * object Boards extends LiveContract[Boards]
  * }}}
  *
  * The server implements the trait ([[com.anjunar.scalaee.websocket.live.LiveModel]]s come from its sources), a client
  * calls it: `live.follow(_.board(id), board)`. A model that is not there, a value that is missing or of another type
  * does not compile. The compiler writes what is needed for it where the companion is declared, and reports a mistake in
  * the contract there; nothing is read at run time.
  */
abstract class LiveContract[C](using written: LiveTable[C]):
  private[live] val table: LiveTable[C] = written

  /** The names of the models, in the order of their names. */
  def names: Seq[String] = table.channels.map(_.name)

/** A method of a contract: its name, the types of its parameters and of its model, and how it is called. */
final class LiveChannel[C](
    private[live] val name: String,
    private[live] val parameters: Vector[Type],
    private[live] val model: Type,
    private[live] val call: (C, IndexedSeq[Any]) => LiveModel[?]
)

/** The methods of the contract `C`. The compiler writes one for every [[LiveContract]], beside the contract: a build that
  * compiles only what a change concerns would not write a table elsewhere again when the contract gets a method.
  */
final class LiveTable[C](private[live] val channels: Vector[LiveChannel[C]]):
  private val byName                                          = channels.map(c => c.name -> c).toMap
  private[live] def channel(name: String): Option[LiveChannel[C]] = byName.get(name)

object LiveTable:
  inline given written[C]: LiveTable[C] = ${ internal.LiveMacro.table[C] }

/** A call of a contract's method as a client sends it: the method's name and the arguments with their types. The macro
  * of [[LiveClient.follow]] writes it.
  */
final class LiveCall[T](
    private[live] val name: String,
    private[live] val arguments: Vector[(Any, Type)],
    private[live] val model: Type
)

object LiveCall:
  /** The call that `method` is, a method of the contract `C` with its arguments; it is not run. */
  inline def of[C, T](inline method: C => LiveModel[T]): LiveCall[T] = ${ internal.LiveMacro.call[C, T]('method) }

  /** What the macro writes. */
  def apply[T](name: String, arguments: (Any, TypeToken[?])*)(using model: TypeToken[T]): LiveCall[T] =
    new LiveCall[T](name, arguments.iterator.map((value, t) => (value, t.tpe)).toVector, model.tpe)
