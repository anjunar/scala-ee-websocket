# Changelog

## 2.0.0 (2026-12-28)

- Support programmatic endpoints and route definitions through the existing deployment and dispatch models.

* **Live models**, new (`docs/ARCHITECTURE.md` 12): a model of properties that the server holds and that pages follow,
  whose properties drive theirs. `scala-ee-websocket-live` has the contract, a trait for both sides (`@Live`,
  `LiveContract`), and the client for browsers, Node.js and the JVM (`LiveClient`), which connects again by itself;
  `scala-ee-websocket-live-server` has `LiveSource`, `LiveSources` and `LiveEndpoint`. Only what differs is sent, once for
  each `update`; a client that is slow gets fewer steps. A model that the contract does not have does not compile.
  `LiveSource.fed` takes its model from something that runs while somebody looks, such as a live query of Scala EE ORM
  1.2: `LiveSource.fed(new Board, mapper)(board => db.live(board.update(…)))`.
* `reflectionCheck` reads the class files of the published JARs for reflection at run time.

## 1.1.0 (2026-12-13)

The first version, for the family's 1.1 (items A-W1 to A-W3 of the Anjunar stack plan).

* `scala-ee-websocket-api`: the annotated endpoint API after Jakarta WebSocket: `@ServerEndpoint` with a path template
  and a configurator, `@OnOpen`, `@OnMessage` with `maxMessageSize`, `@OnClose`, `@OnError`, `@PathParam`; `Session`
  with `sendText` and `close(reason)`; `CloseReason`, `CloseCode` and `CloseCodes`; `ServerEndpointConfig` with its
  `Configurator`, `HandshakeRequest` (headers, HTTP session, principal) and `HandshakeResponse`.
* `scala-ee-websocket`: RFC 6455 (frames, masking, fragmentation, pings and pongs, the closing handshake, fail-fast UTF-8
  validation, message limits, the close and idle time-outs, goodbye at the server's stop), the endpoint model read
  through Scala EE Reflection with deployment problems WS101 to WS107, and `WebSocketDeploymentInfo`, which installs the
  handshake as a filter of a servlet deployment. Endpoints are created by the deployment's class instance factory, so
  they are CDI beans with Scala EE Servlet's CDI integration.
* Only pages of the request's own origin may connect: a handshake whose `Origin` is another one is answered 403, since a
  browser sends the user's cookies with a handshake of any page. `setAllowedOrigins(AllowedOrigins.own.and("https://…"))`
  names more origins and `AllowedOrigins.any` all. A client without `Origin` is no browser and connects. Behind a proxy
  that changes `Host`, name the public origin.
* A connection that a signed-in user opened within an HTTP session is closed with 1008 when the session is invalidated
  or expires, unless `setCloseWithSession(false)`.
* A client that does not read holds up nobody else. `Session.sendText` never waits, on the JVM either: frames wait in an
  outbox per connection with a writer of its own, and the future completes when the frame is handed over. More than
  `setMaxUnsentBytes` (8 MiB) waiting for one client ends its connection, and above 256 KiB nothing more is read from it.
* A send that the client does not take ends the connection: with Scala EE Servlet 1.1's `ServerOptions.WriteTimeout`
  (30 s by default), on the JVM and Node.js, the send's future fails with Servlet's `WriteTimeoutException`,
  `@OnError` hears it and `@OnClose` gets 1006 with its message, once, whichever thread notices first
  (`docs/ARCHITECTURE.md` 6.4).
