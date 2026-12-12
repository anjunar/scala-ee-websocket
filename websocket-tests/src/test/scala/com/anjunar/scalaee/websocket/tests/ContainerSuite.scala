package com.anjunar.scalaee.websocket.tests

import com.anjunar.scalaee.http.AllowedOrigins
import com.anjunar.scalaee.http.testing.{TestRequest, TestResponse}
import com.anjunar.scalaee.servlet.{Authentication, FilterChain, UserPrincipal}
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.http.{HttpFilter, HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.servlet.testkit.{ServletTestKit, TestServer}
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

/** End to end through Scala EE Servlet's container on its in-memory engine (docs/ARCHITECTURE.md 8): the handshake,
  * the upgrade seam, the endpoints. Compiled against Servlet 1.1 only (its upgrade seam, A-S5).
  */
class ContainerSuite extends munit.FunSuite:
  private val handshake = Seq(
    "Upgrade"               -> "websocket",
    "Connection"            -> "Upgrade",
    "Sec-WebSocket-Key"     -> "dGhlIHNhbXBsZSBub25jZQ==",
    "Sec-WebSocket-Version" -> "13"
  )

  /** A deployment with the fixtures' endpoints and no servlet: the built-in default servlet answers the rest. */
  private def deploy(configure: WebSocketDeploymentInfo => WebSocketDeploymentInfo = identity): TestServer =
    val info = Servlets.deployment
    configure(WebSocketDeploymentInfo().discover("com.anjunar.scalaee.websocket.tests.fixtures")).install(info)
    val server = ServletTestKit.deploy(info)
    server.engine.keepUpgradedOpen = true
    server

  private def open(server: TestServer, target: String, headers: (String, String)*): TestResponse =
    val r = server.get(target, (handshake ++ headers)*)
    assertEquals(r.status, 101, s"$target: ${r.text}")
    r

  private def sent(r: TestResponse): Seq[String] = ServerFrames.render(Seq(r.bytes))

  test("the handshake: 101 with RFC 6455's accept key, then messages both ways and the client's close") {
    val server = deploy()
    val r      = open(server, "/rooms/kitchen")
    assert(r.upgraded)
    assertEquals(r.header("Sec-WebSocket-Accept"), Some("s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))
    assertEquals(r.header("Upgrade").map(_.toLowerCase), Some("websocket"))
    server.engine.clientSends(r, ClientFrames.text("hi"))
    server.engine.clientSends(r, ClientFrames.text("fragm", fin = false) ++ ClientFrames.continuation("ented", fin = true))
    assertEquals(sent(r), Seq("1 echo hi", "1 echo fragmented"))
    server.engine.clientSends(r, ClientFrames.close(1000, "bye"))
    assertEquals(sent(r).last, "close 1000")
    assert(r.events.contains("closed"), r.events)
    assertEquals(server.engine.errors.toSeq, Nil)
  }

  test("requests that are not a handshake, or a wrong one") {
    val server = deploy()
    assertEquals(server.get("/rooms/kitchen").status, 404)
    assertEquals(server.request("POST", "/rooms/kitchen", headers = handshake).status, 405)
    assertEquals(server.get("/rooms/kitchen", handshake.map {
      case ("Connection", _) => "Connection" -> "keep-alive"
      case h                 => h
    }*).status, 400)
    val old = server.get("/rooms/kitchen", handshake.map {
      case ("Sec-WebSocket-Version", _) => "Sec-WebSocket-Version" -> "8"
      case h                            => h
    }*)
    assertEquals(old.status, 426)
    assertEquals(old.header("Sec-WebSocket-Version"), Some("13"))
    assertEquals(server.get("/rooms/kitchen", handshake.map {
      case ("Sec-WebSocket-Key", _) => "Sec-WebSocket-Key" -> "short"
      case h                        => h
    }*).status, 400)
    assertEquals(server.get("/nowhere", handshake*).status, 404)
    assertEquals(server.get("/rooms/", handshake*).status, 404)
  }

  test("a page of another origin may not connect: 403, before the configurator (WS-1)") {
    val server = deploy()
    def status(s: TestServer, headers: (String, String)*): Int = page(s, headers*).status
    def page(s: TestServer, headers: (String, String)*): TestResponse =
      s.send(TestRequest("GET", "/who", (("Host" -> "shop.example") +: handshake) ++ headers))
    assertEquals(status(server), 101) // no browser
    assertEquals(status(server, "Origin" -> "https://shop.example"), 101)
    assertEquals(status(server, "Origin" -> "https://evil.example"), 403)
    assertEquals(status(server, "Origin" -> "https://blog.shop.example"), 403)
    assertEquals(status(server, "Origin" -> "null"), 403)
    assertEquals(status(server, "Origin" -> "https://shop.example", "Origin" -> "https://evil.example"), 403)
    assertEquals(page(server, "Origin" -> "https://evil.example").header("X-Who-Seen"), None)
    val named = deploy(_.setAllowedOrigins(AllowedOrigins.own.and("http://localhost:5173")))
    assertEquals(status(named, "Origin" -> "http://localhost:5173"), 101)
    assertEquals(status(named, "Origin" -> "https://shop.example"), 101)
    assertEquals(status(named, "Origin" -> "https://evil.example"), 403)
    assertEquals(status(deploy(_.setAllowedOrigins(AllowedOrigins.any)), "Origin" -> "https://evil.example"), 101)
  }

  /** `/login` starts a session, `/logout` invalidates it; `X-User` signs a request in. */
  private def withSessions(configure: WebSocketDeploymentInfo => WebSocketDeploymentInfo = identity): TestServer =
    val info = Servlets.deployment.setDefaultSessionTimeout(60)
    info.addFilter(Servlets.filter("user", new HttpFilter:
      override protected def doFilter(rq: HttpServletRequest, rs: HttpServletResponse, chain: FilterChain): Unit =
        rq.getHeader("X-User").foreach { name =>
          rq.setAuthentication(new Authentication:
            def principal: UserPrincipal            = UserPrincipal(name)
            def authType: String                    = "TEST"
            def isUserInRole(role: String): Boolean = false)
        }
        if rq.requestURI == "/login" then { val _ = rq.getSession() }
        else if rq.requestURI == "/logout" then rq.getSession(false).foreach(_.invalidate())
        else chain.doFilter(rq, rs)
    )).addFilterUrlMapping("user", "/*")
    configure(WebSocketDeploymentInfo().discover("com.anjunar.scalaee.websocket.tests.fixtures")).install(info)
    val server = ServletTestKit.deploy(info)
    server.engine.keepUpgradedOpen = true
    server

  private def cookie(r: TestResponse): (String, String) = "Cookie" -> r.header("Set-Cookie").get.takeWhile(_ != ';')

  test("a signed-in user's connections end with the HTTP session (WS-2)") {
    val server = withSessions()
    val mine   = cookie(server.get("/login"))
    val other  = cookie(server.get("/login"))
    val a      = open(server, "/rooms/a", mine, "X-User" -> "ada")
    val b      = open(server, "/rooms/b", mine, "X-User" -> "ada")
    val c      = open(server, "/rooms/c", other, "X-User" -> "bob")
    val nobody = open(server, "/rooms/d", mine)
    server.engine.clientSends(b, ClientFrames.close(1000)) // gone before: nothing more is sent to it
    val _      = server.get("/logout", mine)
    assertEquals(sent(a), Seq("close 1008 the HTTP session ended"))
    assertEquals(sent(b), Seq("close 1000"))
    assertEquals(sent(c), Nil)
    assertEquals(sent(nobody), Nil)
    assertEquals(server.errors, Nil)
  }

  test("and with its expiry, unless the deployment says otherwise (WS-2)") {
    val server = withSessions()
    val r      = open(server, "/rooms/a", cookie(server.get("/login")), "X-User" -> "ada")
    server.advance(59 * 60000L)
    assertEquals(sent(r), Nil)
    server.advance(5 * 60000L)
    assertEquals(sent(r), Seq("close 1008 the HTTP session ended"))
    val keeps = withSessions(_.setCloseWithSession(false))
    val k     = open(keeps, "/rooms/a", cookie(keeps.get("/login")), "X-User" -> "ada")
    keeps.advance(90 * 60000L)
    assertEquals(sent(k), Nil)
  }

  test("the configurator sees the request and sets the 101's headers") {
    val server = deploy()
    val r      = open(server, "/who", "X-Who" -> "Mara")
    assertEquals(r.header("X-Who-Seen"), Some("yes"))
    server.engine.clientSends(r, ClientFrames.text("who?"))
    assertEquals(sent(r), Seq("1 Mara"))
  }

  test("the endpoint closes and the client never answers: the close time-out") {
    val server = deploy(_.setCloseTimeout(2000))
    val r      = open(server, "/rooms/attic")
    server.engine.clientSends(r, ClientFrames.text("close"))
    assertEquals(sent(r), Seq("close 1008 asked to"))
    assert(!r.events.contains("closed"))
    server.advance(2000)
    assert(r.events.contains("closed"), r.events)
  }

  test("the idle time-out says goodbye with 1001") {
    val server = deploy(_.setIdleTimeout(1000))
    val r      = open(server, "/rooms/attic")
    server.advance(999)
    assertEquals(sent(r), Nil)
    server.advance(1)
    assertEquals(sent(r), Seq("close 1001 idle"))
    assert(r.events.contains("closed"), r.events)
  }

  test("the server stops: 1001 to every open connection") {
    val server = deploy()
    val a      = open(server, "/rooms/a")
    val b      = open(server, "/who")
    val _      = server.engine.stop()
    assertEquals(sent(a), Seq("close 1001 the server is stopping"))
    assertEquals(sent(b), Seq("close 1001 the server is stopping"))
  }

  test("violations close the connection with their code") {
    val server = deploy()
    val r      = open(server, "/rooms/cellar")
    server.engine.clientSends(r, ClientFrames.frame(com.anjunar.scalaee.websocket.internal.Opcode.Text, "x".getBytes("UTF-8"), masked = false))
    assertEquals(sent(r), Seq("close 1002 an unmasked frame from a client"))
    assert(r.events.contains("closed"), r.events)
    val big = open(server, "/rooms/cellar")
    server.engine.clientSends(big, ClientFrames.text("y" * 33))
    assertEquals(sent(big), Seq("close 1009 a message longer than 32 bytes"))
  }

  test("a client that goes away without a close frame") {
    val server = deploy()
    val r      = open(server, "/rooms/kitchen")
    server.engine.clientEnds(r)
    assertEquals(sent(r), Nil)
    assert(r.events.contains("closed"), r.events)
  }
