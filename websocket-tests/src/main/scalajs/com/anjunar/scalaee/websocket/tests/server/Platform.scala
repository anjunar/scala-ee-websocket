package com.anjunar.scalaee.websocket.tests.server

import scala.scalajs.js

object Platform:
  /** A Scala.js program's `main` gets no arguments: they are Node's `process.argv` after the script. */
  def args(args: Array[String]): Seq[String] =
    js.Dynamic.global.process.argv.asInstanceOf[js.Array[String]].toSeq.drop(2)

  /** Prints at once: the checks wait for the line that names the port. */
  def announce(line: String): Unit =
    val _ = js.Dynamic.global.process.stdout.write(line + "\n")
