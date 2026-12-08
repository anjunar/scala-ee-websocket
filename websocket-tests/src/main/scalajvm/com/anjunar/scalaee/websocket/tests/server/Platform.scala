package com.anjunar.scalaee.websocket.tests.server

object Platform:
  def args(args: Array[String]): Seq[String] = args.toSeq

  /** Prints and flushes at once: the checks wait for the line that names the port. */
  def announce(line: String): Unit =
    System.out.println(line)
    System.out.flush()
