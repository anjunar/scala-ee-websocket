# Scala EE WebSocket: architecture

Draft 0.8, 2026-12-22. A member of the Scala EE family, decided by the owner on 2026-12-08 (14:42 local, "Ja,
beides Repos …"; `ANJUNAR-STACK-PLAN.md` Q-AS2, items A-W1 to A-W3; audit finding F-AS16). Ids: decisions `ADR-Wn`,
open questions `Q-Wn`, deployment problems `WSnnn`, requests to siblings `XR-Wn`.

**Status.** A-W1 to A-W3 are built and checked (section 8): the endpoint API, RFC 6455 on Scala EE Servlet 1.1's upgrade
seam (A-S5, Servlet `dd95d76`), the endpoints as CDI beans. 106 tests pass on the JVM and Node.js; Chromium, Firefox and
WebKit pass the browser check, and Autobahn's fuzzing client finds 242 of 245 cases OK and 3 informational, none
failed or non-strict, on the JVM, in a GraalVM native image without metadata and on Node.js. Drafts 0.3 and 0.4
follow Servlet's write time-out (A-S2, Servlet `d2a1785`; on Node.js's upgraded connections XR-W2, Servlet `27e2a3c`):
a send the client does not take ends the connection with `@OnError` and 1006, on both platforms, the same whichever
thread notices first (6.4, 6.5). Draft 0.5 fixes what the family's security review of 2026-12-12 found
(`IdeaProjects/SCALA-EE-SECURITY-REVIEW.md`, WS-1 to WS-4): a page of another origin may not connect (6.1), a signed-in
user's connections end with the HTTP session (7.2), and a client that does not read holds up neither whoever sends to
it nor the server's timers (6.4, 6.6). 1.1.0 was released on 2026-12-13 (`docs/release.md`). Draft 0.7 adds the live
models for 1.2 (section 12): a property on the server drives the property in the browser.

## 1. Purpose and scope

The Anjunar stack has two Jakarta WebSocket endpoints (`features/adventure/rest/…/AdventureSocket.scala` and
`AdventureCanonSocket.scala`), served today by Undertow's `undertow-websockets-jsr`. When the stack moves to Scala EE
they move with it: the handshake reads the principal from the HTTP session, and the session lives in Scala EE Servlet's
store then (audit F-AS16). This member gives them RFC 6455 on Scala EE Servlet's upgrade seam, on the JVM and on
Node.js, with an endpoint API after Jakarta WebSocket's annotated server endpoints.

**Only what the two endpoints need** (the plan's A-W2): open, text messages with `maxMessageSize`, close, error,
`sendText`, `close(reason)`, a handshake hook that sees the headers and the session, a path variable, endpoints as CDI
beans. Left out on purpose, each an addition later if an application needs it:

| Left out | Why / what happens instead |
|---|---|
| A client (`ContainerProvider`, `@ClientEndpoint`) | The stack's browser code uses the browser's `WebSocket`; the live models bring a client of their own (12.4) |
| Binary messages in the API, `sendBinary` | The protocol reads them (6.2); an endpoint answers one with 1003, as Jakarta does without a binary handler |
| Subprotocols, extensions (permessage-deflate) | Not negotiated: the 101 names none, so the client sends plain frames |
| Encoders and decoders, partial messages, `@OnMessage` results | The stack sends JSON strings it encodes itself |
| `getBasicRemote` / `getAsyncRemote`, pings from the server, `setMaxIdleTimeout` per session | `Session.sendText` returns a `Future` (5.3); the deployment's idle time-out (6.4) |
| Programmatic endpoints (`Endpoint`, `ServerApplicationConfig`), `ServerContainer.addEndpoint` at run time | `WebSocketDeploymentInfo.addEndpoint` or `discover()` (7.1) |
| Refusing a handshake from the configurator | The stack admits after the 101 and closes with 1008 and a reason the client shows. Jakarta's `checkOrigin` is the deployment's `setAllowedOrigins` (6.1) |

## 2. The owner's rules, as they apply here

As in every member: the concepts and ergonomics of Jakarta EE, not its API (an experienced Java EE developer finds
`@ServerEndpoint`, `@OnMessage(maxMessageSize)`, `Session`, `CloseReason`, `ServerEndpointConfig.Configurator` in the
same roles); Scala types in the API (`Option`, `Future`, `Map`, no `null`); application code is called only through
Scala EE Reflection's generated dispatchers; only Scala annotations; closed world, no class-path scanning; JVM and
Node.js. The licence is MIT. Nothing is pushed or published without the owner.

## 3. What the stack uses, and where it goes

| Jakarta WebSocket in the stack | Scala EE WebSocket |
|---|---|
| `@ServerEndpoint(value = "/service/adventure/play", configurator = classOf[AdventureHandshake])` | The same annotation, `com.anjunar.scalaee.websocket.ServerEndpoint` (5.1) |
| `/service/adventure/canon/playtest/{revision}`, `@PathParam("revision") revision: String` | The same (5.2) |
| `ServerEndpointConfig.Configurator.modifyHandshake(config, request, response)` | The same signature (5.4); `config.userProperties` is per handshake here, so the stack's admission no longer races between two handshakes |
| `request.getHeaders.get(name)`, `request.getHttpSession` | `request.headers` / `request.header(name)`, `request.httpSession: Option[HttpSession]` |
| `config.getEndpointClass` (for `EndpointPolicy.declaredOn`) | `config.endpointClass: ClassDescriptor[?]`, with its annotations |
| `@OnOpen def open(session: Session)`, `session.getUserProperties.get(key)` | `@OnOpen`, `session.userProperties.get(key)` |
| `@OnMessage(maxMessageSize = 16384L) def message(text: String)` | The same (5.3) |
| `@OnClose`, `@OnError def failed(error: Throwable)` | The same |
| `session.getBasicRemote.sendText(text)` inside `session.synchronized`, `IOException` caught | `session.sendText(text): Future[Unit]`; thread-safe, so the `synchronized` can go (5.3) |
| `session.close(new CloseReason(CloseCodes.VIOLATED_POLICY, reason))`, `session.isOpen` | `session.close(CloseReason(CloseCodes.ViolatedPolicy, reason))`, `session.isOpen` |
| `WebSocketDeploymentInfo().addEndpoint(classOf[…])` as a servlet context attribute; `setDispatchToWorkerThread(true)` | `WebSocketDeploymentInfo().addEndpoint(Reflection.of[…]).install(info)` (7.1); on the JVM every connection reads on its own virtual thread already, so a handler may block |
| `RuntimeContext.getBean(classOf[AdventurePlay])` in the endpoint | Unchanged, or constructor injection: the endpoint is created by the deployment's class instance factory, a CDI bean with Scala EE Servlet's CDI integration (5.5) |

## 4. Modules

| Module | Artifact | Depends on | Platforms |
|---|---|---|---|
| `websocket-api/` | `scala-ee-websocket-api` | `scala-ee-servlet-api` (for `HttpSession`, `UserPrincipal`), Reflection | JVM, Scala.js |
| `websocket/` | `scala-ee-websocket` | the API, `scala-ee-servlet` (the container, the HTTP core's seam) | JVM, Scala.js (Node.js) |
| `websocket-live/` | `scala-ee-websocket-live` | JSON Mapper, which brings Property, and Reflection; nothing of Servlet's (12) | JVM, Scala.js (browsers, Node.js) |
| `websocket-live-server/` | `scala-ee-websocket-live-server` | `websocket/`, `websocket-live/` | JVM, Scala.js (Node.js) |
| `websocket-tests/` | not published | the API and the implementation, MUnit | JVM, Node.js |
| `websocket-live-tests/` | not published | the live models, MUnit | JVM, Node.js |
| `websocket-cdi-tests/` | not published | the above, `scala-ee-servlet-cdi`, Scala EE CDI's plug-in | JVM, Node.js |

Versions: Scala 3.9.0, sbt 2.1.2, Scala.js 1.23.0, Reflection 1.1.0, Servlet 1.1.0 (its seam of 6.3, A-S5). The first release is the family's
1.1.0. Until Servlet's seam existed, a placeholder adapter refused handshakes, so that
the rest was built and tested meanwhile; it is gone since the build uses Servlet 1.1.

## 5. The API (`com.anjunar.scalaee.websocket`)

### 5.1 Annotations

`@ServerEndpoint(value, configurator)`, `@OnOpen`, `@OnMessage(maxMessageSize = -1L)`, `@OnClose`, `@OnError`,
`@PathParam(value)`. Each annotation class carries `@reflect`, so an endpoint class is a root of Reflection's
`Annotated` scope and its methods, parameters and annotation arguments are described.

### 5.2 Paths

`@ServerEndpoint`'s value starts with `/` and has literal segments and whole-segment variables (`{name}`), Jakarta's
level-1 templates. It is matched against the request's context-relative decoded path (`servletPath + pathInfo`),
segment by segment; a variable matches one non-empty segment. Of two templates that match, the one with a literal where
the other has a variable, at the first segment where they differ, wins (Jakarta 3.1.1). Two endpoints with the same
template are WS106.

### 5.3 Callbacks, `Session`, `CloseReason`

At most one method per annotation. Parameters are bound by type, in any order:

| Callback | May take | Must take |
|---|---|---|
| `@OnOpen` | `Session`, `ServerEndpointConfig`, `@PathParam` strings | — |
| `@OnMessage` | `Session`, `@PathParam` strings | exactly one `String` without annotation: the message |
| `@OnClose` | `Session`, `CloseReason`, `@PathParam` strings | — |
| `@OnError` | `Session`, `@PathParam` strings | one `Throwable` |

Results are ignored. A callback that throws goes to `@OnError` (or the server's error listener when there is none) and
the connection closes with 1011. `@OnClose` runs once, last, however the connection ended; the instance is released
after it. An endpoint without `@OnMessage` answers a text message with 1003.

`Session`: `id`, `isOpen`, `requestUri`, `queryString`, `pathParameters`, `userProperties` (a mutable map per
connection, filled by the configurator), `sendText(text): Future[Unit]`, `close()`, `close(reason)`. Safe from any
thread; messages go out whole and in the order their calls took the connection's lock. `sendText` never waits: the
future completes when the frame is handed to the transport (ADR-W4, 6.6). After the closing handshake began, `sendText`
fails with an `IOException`.

`CloseReason(code: CloseCode, reasonPhrase: String = "")`; `CloseCode(code: Int)`; `CloseCodes` names the registered
codes in Scala's case (`NormalClosure`, `GoingAway`, `ViolatedPolicy`, …). `close(reason)` refuses codes that may not
be sent (1005, 1006, 1015, outside 1000 to 4999) and phrases over 123 bytes with `IllegalArgumentException`.

### 5.4 The handshake hook

`ServerEndpointConfig.Configurator.modifyHandshake(config, request, response)`, Jakarta's signature. `config`
(`path`, `endpointClass`, `userProperties`) is made per handshake (ADR-W2). `HandshakeRequest`: `headers` (names
without case), `header(name)`, `httpSession` (never created), `userPrincipal` (Scala EE Servlet's `Authentication`, so
`scala-ee-security`'s principal is there once it exists), `requestUri`, `queryString`. `HandshakeResponse`:
`setHeader`, `addHeader`. An exception refuses the handshake with 500. The configurator is created once per endpoint
by the deployment's class instance factory (a CDI bean with CDI), at the filter's `init`, and called from several
threads at once.

### 5.5 Instances and CDI

Each connection gets its own endpoint instance from the servlet deployment's class instance factory, created during
the handshake (so a failure is a 500, not a broken socket) and released after `@OnClose`. With Scala EE Servlet's CDI
integration installed (`ServletCdi.install`, before or after `WebSocketDeploymentInfo.install`: the factory is read at
the filter's `init`), an endpoint that is a bean is created as that bean, any other class through CDI's `Unmanaged`
(injection, `@PostConstruct`, `@PreDestroy`); without CDI through its public no-argument constructor. Callbacks run
after the request has ended, so no request context is active in them, as with Jakarta WebSocket on Weld (Q-W1).

### 5.6 Deployment problems

`install` reads every endpoint and throws one `DeploymentException` with all problems:

| Code | Problem |
|---|---|
| WS101 | No `@ServerEndpoint`, or its path is not a template of 5.2 |
| WS102 | An annotation of 5.3 on more than one method |
| WS103 | A parameter that cannot be bound there; `@PathParam` not on a `String` or naming no variable of the path; a value taken twice |
| WS104 | `@OnMessage` without exactly one message `String`; `@OnError` without a `Throwable` |
| WS105 | A callback Reflection generated no dispatcher for |
| WS106 | Two endpoints with the same template |
| WS107 | A configurator class Reflection does not describe (under `reflectionScope := Annotated` it needs `@reflect`) |

## 6. The protocol (`internal`)

### 6.1 Handshake (RFC 6455 4.2)

Checked in the filter, before the configurator: `GET` (else 405), `Connection` with the `upgrade` option (400),
`Sec-WebSocket-Version: 13` (else 426 with `Sec-WebSocket-Version: 13`), `Sec-WebSocket-Key` of 16 bytes in base64
(400), and the origin of the page that connects (403). The core checks HTTP/1.1, `Upgrade` and the absence of content
when it switches (Servlet's RFC 9110 7.8 rule).

**The origin** (RFC 6455 10.2, ADR-W6). A browser sends the user's cookies with a handshake of any page and applies no
CORS rule to it, so a page of another origin would connect as the user and read what the endpoint sends. `SameSite=Lax`,
the session cookie's default, keeps another site out, but not another origin of the same site: a sibling subdomain, a
tenant's beside another's, another port. A handshake whose `Origin` the deployment's `AllowedOrigins` (Scala EE
Servlet's) do not name is answered 403 before the configurator runs. The default is the request's own origin, the one
with the host and port of `Host`; `setAllowedOrigins(AllowedOrigins.own.and(…))` names more, `AllowedOrigins.any` all,
for a configurator that checks the origin itself or an endpoint that takes no account of cookies. A handshake without
`Origin` comes from no browser and passes. Behind a proxy that puts an internal name into `Host`, name the public origin
or let Servlet's `ProxyPeerAddressHandler` restore it.

The 101 carries `Upgrade: websocket`, `Connection: Upgrade` (the core's) and `Sec-WebSocket-Accept`, base64 of SHA-1
of the key and RFC 6455's GUID. SHA-1 is our own (`Sha1`, 60 lines), the same on every platform, because Scala.js has
no `MessageDigest`; it serves the handshake only.

### 6.2 Frames and messages (RFC 6455 5)

`FrameParser` reads incrementally (any chunking) and fails with 1002 on what a frame alone breaks: a reserved bit
(no extension is agreed), a reserved opcode, a fragmented control frame, a control frame over 125 bytes, an unmasked
client frame, a 64-bit length with its top bit set. The connection joins fragments and fails with 1002 on a
continuation without a message and a new message inside a fragmented one, with 1009 at the first frame whose message
exceeds the limit (before its payload is read), with 1003 at the first frame of a binary message where none is
accepted, and with 1007 at the first byte that cannot continue well-formed UTF-8 (`Utf8Validator`, Unicode's table
3-7: no overlong forms, no surrogates, nothing beyond U+10FFFF), also in the middle of a frame (Autobahn's "fail
fast"). Control frames may come between fragments. Pings are answered with a pong of the same payload; pongs are
ignored. Server frames are whole and unmasked; a message goes out as one frame.

### 6.3 The transport

`Transport` is what the protocol needs of Servlet's `UpgradedConnection` with its 1.1 additions (A-S5, F-AS10):
`onData(data, end, error)` (a failed read reported, exactly one of `end` and `error`), `write(bytes, done, error)`,
`writeBlocks`, `close()`, `pause()` and `resume()`, `setIdleTimeout`, `onShutdown(hook)`. The adapter (`ServletSeam`)
also takes the timers from the exchange's `Scheduler` and reports errors to the server's error listener. The protocol is
tested against an in-memory transport.

**The outbox** (`Outbox`, ADR-W7). Whoever sends adds a frame to the connection's outbox and goes on; one writer at a
time empties it, on a virtual thread of its own where a write waits for the client (`writeBlocks`, the JVM's engine) and
at once where it does not (Node.js, the in-memory engine). While more than 256 KiB wait, nothing more is read from the
client, whose messages and pings are what makes this side answer, until half of it is written. The transport closes once
the outbox is empty, or with what is left in it when the close time-out passes.

### 6.4 Limits and time-outs

`WebSocketDeploymentInfo`: `maxMessageSize` 64 KiB where `@OnMessage` sets none (Jakarta's default is unlimited; a
server bounds it, ADR-W3), `closeTimeoutMillis` 5 s, `idleTimeoutMillis` 0 (none of its own: Servlet's
`ServerOptions.UpgradeIdleTimeout`), `maxUnsentBytes` 8 MiB. On the idle time-out the connection says goodbye with 1001
"idle".

**A client that takes nothing.** Servlet's `ServerOptions.WriteTimeout` (1.1; 30 s by default, each 64 KiB of a write
may take that long) ends a write the client takes nothing of: the send fails with Servlet's `WriteTimeoutException`,
the connection closes, and `@OnError` hears it, then `@OnClose` 1006 with its message (6.5). A client that reads slowly
but keeps reading is not cut off. On the JVM such a write holds up the connection's writer until then (A-S2), and
Servlet closes the connection abortively. On Node.js what the client does not take waits in Node's buffer, and the
time-out runs while no piece leaves (XR-W2). On both the send's future stays incomplete meanwhile. Unlike the idle
time-out, it does not end a connection that is only quiet; the server sends no pings.

**A client that takes less than it is sent.** What waits for it is bounded by `maxUnsentBytes`: a message that would not
fit fails with "the client is too slow", and the connection ends as after a failed write. A message that is larger by
itself can be sent while nothing else waits. An application that sends much waits for a send's future before the next
one.

### 6.5 Closing (RFC 6455 7)

States: open, close sent, closing, closed. The endpoint's `close(reason)` sends the close frame and starts the close
time-out; the client's close frame (or the time-out, or the end of the stream) ends it, and `@OnClose` gets the
endpoint's reason. The client's close frame is answered with its code (an empty one with an empty one; `@OnClose` sees
1005) and `@OnClose` gets the client's reason. A close frame with one byte of payload, a code that may not be sent, or
a phrase that is not UTF-8 fails the connection (1002, 1002, 1007). A failure (7.1.7) sends the close frame and closes
once it is written; `@OnError` sees the violation, then `@OnClose` the code sent. Where the close frame, or anything
before it, still waits for the client when the close time-out passes, the connection ends with 1006 instead of the
endpoint's reason. An end without a close frame is 1006. A write
that fails (the write time-out of 6.4, a reset) ends the connection: the send's future fails, nothing more is sent, the
transport closes, and when reading ends, `@OnError` hears the write's failure and `@OnClose` 1006 with its message,
once, whether the engine then ends reading or fails it, and on the JVM whichever thread notices first. The server
closes the TCP connection first. At the server's stop every open connection says goodbye with 1001 (the seam's
shutdown hook), and Servlet waits its `ShutdownTimeout` for them.

### 6.6 Threads

What the client sends arrives on the connection's execution (its virtual thread on the JVM, the event loop on Node.js),
one chunk at a time; `@OnOpen`, `@OnMessage`, `@OnError` and `@OnClose` run there, so on the JVM a callback may block
(the stack's database calls) and holds up only its own connection. A lock orders state changes and the frames;
callbacks never run while it is held, and neither does a write (the outbox, 6.3). So a client that takes nothing holds
up its own writer and nobody else: not a thread that sends to many clients, not the one that closes it, not the engine's
timer thread. Until draft 0.4 a write was made under the lock on the sender's thread. One client that did not read kept
a broadcast waiting for the write time-out, and one that pinged a connection which the endpoint had closed, and did not
read the pongs, stopped every timer of the server for good, the write time-out among them: the close time-out's task
waited for the stuck write on the engine's only timer thread (the security review's WS-4; Servlet's part is XR-W3).
A send's future completes, and may fail, on the writer's thread, before or after `@OnError` and `@OnClose` run.

## 7. In the servlet container

### 7.1 `WebSocketDeploymentInfo`

`addEndpoint(ClassDescriptor)`, `addEndpoints`, `discover()` / `discover(packages*)` (Reflection's
`annotatedWith[ServerEndpoint]`), `setMaxMessageSize`, `setCloseTimeout`, `setIdleTimeout`, `setAllowedOrigins`,
`setCloseWithSession`, `setMaxUnsentBytes`, `install(info)`. `install` adds the filter `scala-ee-websocket` mapped to
`/*` for requests, and a listener for the end of HTTP sessions (7.2); filters added before it run before it.
`scala-ee-security` maps its filter first on every path for requests (its thread, 2026-12-08), so a handshake has the
caller in `HandshakeRequest.userPrincipal`; the stack's handshake reads its own session attribute, which security does
not touch. A request without `Upgrade: websocket`, or on no endpoint's path, goes on along the chain; with no servlet
mapped, the container's built-in default servlet answers it with 404, so a deployment needs no servlet of its own (`ContainerSuite` deploys none).

### 7.2 A connection

`EndpointSession` is the `Session` and the connection's handler: it binds the callbacks' arguments, calls them through
Reflection's dispatchers, reports failures and releases the instance.

**The end of the HTTP session** (`SessionConnections`; Jakarta WebSocket 7.2). A connection whose handshake came from a
signed-in user (`userPrincipal`) within an HTTP session is closed with 1008 "the HTTP session ended" when that session is
invalidated or expires, so that a logout also ends what the user's open pages still receive. Messages do not keep an
HTTP session alive, requests do: an application whose users only exchange messages for longer than the session's
time-out raises that, sends a request now and then, or sets `setCloseWithSession(false)`. A user whom only the
application's own session attribute names, as the stack's, is not signed in for this; its endpoints close their
connections themselves.

## 8. Tests

* **Unit** (MUnit, JVM and Node.js, `websocketTests/test`, `websocketTestsJS/test`): the codec (RFC 6455's examples,
  FIPS 180's SHA-1 vectors, UTF-8 edge cases), the connection on an in-memory transport (fragments, pings, every way of
  closing, every violation and its code, the time-outs, the shutdown hook, a send, a pong and a close frame the client
  does not take, with reading ending or failing after or before it, and what waits for a client that does not read: the
  pause, the limit, the close time-out), the endpoint model (callbacks and their
  arguments, WS101 to WS107, discovery) and a connection's life through `EndpointSession`.
* **Through the container** (`ContainerSuite`, MUnit on the JVM and Node.js, 11 tests): the handshake and its
  refusals, another origin's among them, the configurator's headers, messages both ways, the close and idle time-outs,
  the end of the HTTP session, the server's stop, violations and a client that goes away, on Scala EE Servlet's
  in-memory engine, with a deployment that has no servlet.
* **A slow client over sockets** (`SlowClientSuite`, MUnit on the JVM, 2 tests): 125 MiB sent to a client that does not
  read return at once and end its connection at the limit; a client that pings a closing connection for seconds without
  reading a pong, while another client's request needs the server's timers.
* **The write time-out over sockets** (`WriteTimeoutSuite`, MUnit on the JVM and Node.js, 2 tests each): the
  platform's engine with `WriteTimeout` 1 s and a client that shakes hands and then reads nothing (a `java.net.Socket`
  with a small receive buffer; a paused `node:net` socket); the endpoint sends 64 KiB messages from `@OnMessage`, then
  from outside a callback (on the JVM another thread, while the connection reads). Either way the send fails with
  `WriteTimeoutException` after about a second and the endpoint hears `@OnError`, then 1006, once.
* **CDI** (`websocket-cdi-tests`, `websocketCdiTests/test` and `websocketCdiTestsJS/test`, 3 tests): an endpoint and its
  configurator created through CDI's `Unmanaged` with injection, `@PostConstruct` and `@PreDestroy`, with the CDI
  integration installed before and after; an endpoint that is an application-scoped bean shared by every connection.
* **Over sockets** (`websocket-tests/run-e2e.ps1`): the test server (`TestServer`) on the JVM's engine on HotSpot, the
  same as a GraalVM native image built without any reachability metadata (`--exact-reachability-metadata`), and on
  Node's engine linked to JavaScript, each checked by
  * **browsers** (`websocket-tests/browser/browser-check.mjs`): Chromium 153, Firefox 161 and WebKit 26.6 through
    Playwright: a login in the HTTP session that the handshake reads, messages with characters outside the BMP, 100
    messages in order, the limit (1009), the endpoint's close (1008), a failing method (1011), an unknown path, an
    anonymous connection. When the client closes, the server answers with the code alone, so a browser reports an
    empty reason (RFC 6455 7.1.5);
  * **Autobahn** (`websocket-tests/autobahn/run-autobahn.ps1`): Autobahn's fuzzing client (wstest, AutobahnTestSuite
    25.10.1) against the test server's `/echo`, the cases for text frames and closing (1.1, 2, 3, 4, 5, 6, 7, 9.1, 10;
    not 1.2 and 9.2's binary echo, not 12 and 13's compression), 245 cases.

  Results of 2026-12-08 (`docs/evidence/`): every browser passes on all three servers; Autobahn gives 242 OK and 3
  INFORMATIONAL on all three, none NON-STRICT or FAILED. The informational ones are informational by definition: 7.1.6
  (how long a large message and a close take) and 7.13.1 and 7.13.2 (close codes 5000 and 65535, answered with 1002).
  For comparison, wstest's own echo server: 236 OK, 6 NON-STRICT, 3 INFORMATIONAL.

**Live models** (`websocket-live-tests`, `websocketLiveTests/test` and `websocketLiveTestsJS/test`, 19 tests; on the JVM
and Node.js, and linked to WebAssembly):

* `ContractSuite`: what does not compile, of a contract and of a call (12.1), and the difference of two states (12.3), by
  example and from 20,000 random states to others.
* `LiveSuite`: a client and an endpoint, message by message, on a socket in memory with a clock of the test's own: the
  first state, changes of every kind of member, arguments, refusals, a model that comes later, closing, the way back
  after a loss, a connection that is gone without a word, a client that is slow, listeners and changes that throw.
* `SocketSuite`: the platform's server and its client, the JDK's and Node.js' `WebSocket`: two clients, a thousand
  changes, a change of 4 MB, a server that stops and comes back.
* In Chrome 153, by hand (`docs/evidence/live-models.txt`): the family's template with the tasks as a live model, in two
  windows.

`reflectionCheck`, in the CI too, reads the class files of the published JARs, for the JVM and for Scala.js, what
Reflection generates included: no `java.lang.reflect`, no class loaded, created or found by its name, no method handle,
no structural type (`project/ReflectionScan.scala`).

## 9. Decisions and open questions

| Id | Decision |
|---|---|
| ADR-W1 | Jakarta's annotated endpoint model, read through Reflection, rather than a Scala trait per endpoint: the stack's two endpoints move by changing imports, and the family's JAX-RS does the same |
| ADR-W2 | `ServerEndpointConfig` per handshake: Jakarta's shared `getUserProperties` is a race between handshakes, which the stack's configurator runs into |
| ADR-W3 | A default message limit of 64 KiB: a server bounds what it buffers |
| ADR-W4 | `sendText` returns `Future[Unit]` instead of a basic and an async remote: one call. Until draft 0.4 it blocked where the platform blocks; since draft 0.5 it blocks nowhere (ADR-W7) |
| ADR-W5 | Our own SHA-1 and UTF-8 validation, the same code on every platform |
| ADR-W6 | Only the request's own origin may connect unless the deployment names others: what is safe without a word from the application, where Jakarta's `checkOrigin` admits every origin by default and few applications override it |
| ADR-W7 | An outbox per connection and a writer of its own on the JVM, rather than a write on the sender's thread: what one client does not read is that client's problem. The cost is a virtual thread per burst and a bound on what waits |
| ADR-W8 | Live models are one trait for both sides, as the REST contracts and the pages are, rather than names of topics: a model that is not there does not compile. One name per method: the message names it |
| ADR-W9 | One way: the server's model drives the client's, and a client asks for a change through the application's REST API, with its validation, its rights and its answer. Two copies that both change would need rules for conflicts, and a second way in beside the API |
| ADR-W10 | What differs is found by comparing the model's document with the one before, rather than by listening to its properties: any type the mapper writes can be a model, a view and a computed value count as the client sees them, and a change that takes itself back sends nothing. The cost is writing the document once per `update`, however many follow |
| ADR-W11 | After a loss the server sends the whole state, rather than what was missed: it keeps nothing for clients that are away, and the client writes only what differs |
| ADR-W12 | A source can be fed by whatever is `AutoCloseable`, while somebody follows it (12.2). No dependency on the ORM, and none of the ORM on this project: a line in the application joins the two |

| Id | Question | Recommendation |
|---|---|---|
| Q-W1 | Activate a CDI request context around each callback? | **Decided** as recommended on 2026-12-08, under the owner's delegation of that day ("Kläre so viel wie möglich selbst … nur wenn es wirklich harte Entscheidungen sind bitte fragen"): not now. Jakarta on Weld does not either, and the stack's endpoints use application-scoped beans; it is added if phase C4 shows a need |
| Q-W2 | Autobahn needs Python 2.7 (no Docker or WSL on the owner's machine) | **Decided** by the owner on 2026-12-08 ("sonst installieren"): Python 2.7.18 from python.org, its MSI unpacked (`msiexec /a`) into the session's scratch folder, not installed; `autobahntestsuite` 25.10.1 from PyPI with its pinned dependencies, without the C accelerators `wsaccel` and `ujson`, which need a compiler (Autobahn then validates UTF-8 in Python) |

## 10. Requests to siblings

| Id | To | Request | State |
|---|---|---|---|
| XR-W1 | Servlet | The upgrade seam of 6.3 (A-S5): `ProtocolUpgrade.upgrade` and `exchange`, the 1.1 members of `UpgradedConnection`, `UpgradeIdleTimeoutException`, `ServerOptions.UpgradeIdleTimeout` | **Done**: Servlet `dd95d76` (A-S5), 1.1.0-SNAPSHOT published locally on 2026-12-08, the API as this adapter expected it |
| XR-W2 | Servlet | `ServerOptions.WriteTimeout` for an upgraded connection on Node.js too, as the response's write already has it: a write that waits for `drain` longer than the time-out fails with `WriteTimeoutException` and the connection is destroyed. Until then only the idle time-out bounded a client that takes nothing there, and it also ends a connection that is only quiet (6.4) | **Done**: Servlet `27e2a3c` (1.1.0-SNAPSHOT published locally, 2026-12-08 18:47 local): pieces of 64 KiB as on the JVM, the waiting writes fail with `WriteTimeoutException`, the reader hears it, the socket is destroyed. `WriteTimeoutSuite` on Node.js checks it here (8) |

| XR-W3 | Servlet | For the security review's WS-1, WS-3 and WS-4: `UpgradedConnection.close` never waits, not for a write of another thread either, and works on no timer thread; `UpgradedConnection.writeBlocks` says whether a write waits for the client; on Node.js nothing more is read from a client whose answers pile up in the socket; `AllowedOrigins` | **Done** in Servlet's draft 0.22, 2026-12-12 |

## 11. Log

| Date | What |
|---|---|
| 2026-12-08 | Repository created; draft 0.1; API, protocol, endpoint model and filter written; 35 unit tests green on the JVM and Node.js against Servlet 1.0.0 with the placeholder seam |
| 2026-12-08 | Draft 0.2: on Servlet 1.1's seam (XR-W1 done); the container and CDI suites, the browsers and Autobahn pass on the JVM, in a native image and on Node.js (8). Found on the way: the handshake's header map used `java.util.Locale`, which Scala.js does not link; it lowers ASCII now. Q-W1 decided as recommended (not now); no question is open. The repository is on GitHub (anjunar/scala-ee-websocket, the owner's OK) |
| 2026-12-08 | Draft 0.3: Servlet's write time-out (A-S2, Servlet `d2a1785`). A failed write is remembered and reported when reading ends, `@OnError` then 1006, once; before, the JVM's race between the stuck writer and the reader could end with 1006 "ended without a close frame" and no `@OnError`. No close time-out after a close frame that failed. 5 unit tests on both platforms, `WriteTimeoutSuite` on the JVM; 104 tests; the browsers and Autobahn again on the JVM and Node.js against Servlet's new snapshot, all pass (8, `docs/evidence/write-timeout.txt`). XR-W2 to Servlet (Node.js) |
| 2026-12-08 | Draft 0.4: XR-W2 done in Servlet `27e2a3c`; `WriteTimeoutSuite` on Node.js too (a paused `node:net` client), the flood fixture continues on a send's future where it does not complete at once; 106 tests; 6.4 rewritten for both platforms; the browsers and Autobahn again on the JVM and Node.js against Servlet `27e2a3c` (8, `docs/evidence/write-timeout.txt`) |
| 2026-12-12 | Draft 0.5: the family's security review, on the owner's word ("Bitte alles beheben"). WS-1: `setAllowedOrigins`, the request's own origin by default (6.1). WS-2: a signed-in user's connections end with the HTTP session (7.2). WS-3: the outbox, its limit and the pause of reading (6.3, 6.4). WS-4, found on the way: one client could stop every timer of the JVM's server (6.6; `SlowClientSuite` failed before). `Session.sendText` no longer blocks on the JVM. XR-W3 to Servlet. The browsers and Autobahn again (8, `docs/evidence/security-review.txt`) |
| 2026-12-22 | Draft 0.6: `reflectionCheck`, in the CI too: the published class files, both rows, are read for reflection at run time (8). From the owner's roadmap of that day, phase 1, package 5 |
| 2026-12-22 | Draft 0.7: live models (12), two new modules, 19 tests on the JVM and Node.js. From the owner's roadmap, phase 3, package 2 ("eine `Property` auf dem Server führt die `Property` im Browser nach"). ADR-W8 to ADR-W11. Nothing changed in the modules of 1.1 |
| 2026-12-22 | Draft 0.8: `LiveSource.fed` (12.2, ADR-W12), for the live queries of Scala EE ORM 1.2: phase 3, package 3 of the roadmap ("zwei Browserfenster dieselbe Änderung ohne Neuladen") |

## 12. Live models (`com.anjunar.scalaee.websocket.live`)

A page shows a model of properties. A **live model** is held by the server, and every page that follows it has its own
copy, whose properties are set as the server's are: whatever the page binds to them, an input, a list, a computed
heading, follows without a line of code for messages.

```scala
// for both sides
final class Board:
  val title = Property("")
  val cards = ListProperty[Card]()

@Live
trait Boards:
  def board(id: UUID): LiveModel[Board]

object Boards extends LiveContract[Boards]

// on the server
val boards = new LiveSources[UUID, Board](id => LiveSource(load(id), mapper))

@ServerEndpoint("/live")
class BoardsEndpoint extends LiveEndpoint(Boards, mapper):
  def models(session: Session): Boards = new Boards:
    def board(id: UUID): LiveModel[Board] = boards(id)

boards.update(id)(_.title.set("Today"))          // from any thread

// in a page
val live      = new LiveClient[Boards]("/live", mapper)
val following = live.follow(_.board(id), board)  // board.title is "Today" in a moment
```

It goes one way (ADR-W9): a page that wants a change calls the application's REST API, and the answer to everybody,
itself included, is the model that changes.

### 12.1 The contract

A trait with `@Live`, whose abstract methods answer `LiveModel[T]`, with one plain list of parameters or none. Its
companion extends `LiveContract`, whose macro reads the methods while the application compiles and writes a table: the
name of each method, the types of its parameters and of its model (`TypeToken`), and a function that calls it. A contract
that is a class, lacks `@Live`, has two methods of one name, or one with given, by-name or repeated parameters, with type
parameters or with another result does not compile, and the message says which. The table is written beside the contract,
so that an incremental build writes it again when the contract changes.

`@Live` carries `@reflect`: under `reflectionScope := Annotated` the contract is a root, and Reflection describes the
types its methods name, which the mapper needs on both sides.

`follow(_.board(id), …)` is a call of a method of the trait that is not run: a macro takes it apart into the method's name
and its arguments with their types (`LiveCall`). Whatever else stands there does not compile. An argument may be of any
type the mapper writes. An argument that is left to its default does not compile either: the default is the server's.

### 12.2 The sources

`LiveSource(model, mapper)` holds a model, `LiveSource(model, view, mapper)` shows a part of it: what goes out is the
document that `mapper` writes. The model belongs to the source: `update` and `read` hand it out, one call after the
other, on any thread. When a call of `update` ends, the document is written, compared with the one before, and what
differs goes to everybody who follows, once, whether the call changed one member or fifty. An `update` that throws half
way sends what it changed until then: the model is what the clients show. An `update` of one source inside an `update` of
another holds both, so two sources that do that to each other can wait for each other for ever.

Everybody who follows a source sees the same, whatever the mapper's `AccessControl` would allow the one or the other: the
document is written for all, outside every request. So the mapper is not the request's, and what only some may see is
another source, with another view, which the contract's implementation answers to them.

**A client that is slow.** Each follower has at most one message under way (`Session.sendText`'s future, 5.3). Changes
that come meanwhile are not queued: when the message is through, what differs between the state it told and the state now
goes as one. So a client on a slow line sees fewer steps and is never far behind, and what waits for it is one message for each model
it follows, however often they change.

`LiveSources(make)` holds sources by a key, each while somebody follows it: `make` runs for the first who comes, on the
connection's execution, and the source is dropped after the last who leaves. `update(key)` does nothing where nobody
looks. `close` of either tells the clients that nothing more comes: a board that was deleted.

**A source that is fed.** Where the state is somewhere else, in a database first of all, `update` has to be called
wherever it changes. `LiveSource.fed(model, mapper)(start)` turns that round: `start` begins something that keeps the
model as it should be, such as a live query of Scala EE ORM 1.2 (its architecture, 8.5), when the first comes who
follows, and what it answers is closed when the last has left (ADR-W12):

```scala
val board = LiveSource.fed(new Board, mapper): board =>
  db.live:
    val tasks = Session.current.query[Task].orderBy(_.id.asc).list
    board.update(_.tasks.setAll(tasks))
```

`start` gets the way to the model, a `LiveFeed`. Until its first `update` a follower is told nothing: the page keeps what
it was rendered with, and never sees an empty model or what an earlier feed had left. The document is written before
`update` ends, so a list that an entity loads when it is read is loaded in the query's session, and the query knows that
it read it. Where a run fails, in the middle of `update` too, nobody is told anything until one goes well: a feed comes
back, unlike the caller of `LiveSource.update`. A run that ends after the last has left changes nothing any more.
Neither module knows the other; whatever is `AutoCloseable` can feed a source. `LiveSources` of fed sources is one query
for each key that somebody looks at.

### 12.3 The endpoint and its messages

`LiveEndpoint(contract, mapper)` is an endpoint of section 5 like any other, to which the application adds
`@ServerEndpoint`, and `models(session)`, the contract as that caller may use it: asked for once per connection, with the
first model. A method that throws a `LiveRefusedException` tells the client why; of any other exception, which goes to
`report`, the client learns only that it failed. A model that is found by a `Future` is `LiveModel.later(future)`, for
Node.js and for whoever does not want to wait. `left()` runs once when the connection is over. A connection may follow
`maxFollowed` models at once, 100 unless overridden; its messages have the deployment's `maxMessageSize`. The handshake,
its origins, and the end of a signed-in user's connection with the HTTP session (6.1, 7.2) are the container's.

All messages are JSON objects. `n` is the client's number for a model.

| From the client | |
|---|---|
| `{"open":1,"model":"board","with":["…"]}` | Follow a model, with the arguments as the mapper writes them |
| `{"close":1}` | No longer |
| `{"ping":true}` | Is somebody there? (12.4) |

| From the server | |
|---|---|
| `{"n":1,"is":{…}}` | The whole state: the answer to `open` |
| `{"n":1,"now":…}` | What differs from the state told last |
| `{"n":1,"ended":true}` | The source is closed |
| `{"n":1,"refused":"sign in first"}`, `{"n":1,"refused":true}` | Not to be followed; `true` where the reason is the server's own |
| `{"pong":true}` | |

What differs, `δ`, of an object is an object of its members' differences, and of anything else an array:

| `δ` | |
|---|---|
| `{"votes":δ, …}` | These members differ, the others are as before |
| `["=",value]` | It is `value` now |
| `["-"]` | The member is gone (a map's key) |
| `["~",[2,δ],…]` | A list of the same length: these elements differ |
| `["#",at,gone,[…]]` | A list: from `at`, `gone` elements are gone, and these are there instead |

For a list the common beginning and the common end are left out, so a card that is added or removed costs that card, and
one that moves costs the stretch it moved over. Anything else the client sends ends the connection with 1002.

### 12.4 The client

`LiveClient[C](url, mapper)` runs in a browser, on Node.js (their `WebSocket`) and on the JVM (the JDK's). A path as `url`
is taken from the page's address. All models of a client share one connection, which is made when the first is followed,
ended five seconds after the last is closed, so that the next page finds it, and made again whenever it is lost.

`follow(_.board(id), model)` writes into `model`, the page's own. Until the first state comes `model` stays as it is, so a
page that the server rendered, or that read the model by REST, follows it from there. The mapper merges the states into
it, in one batch each: only members that differ are written, objects and list elements that carry an identity
(`@JsonId`) stay the same objects, and rows that a page shows for them stay.

* **What the page changes itself** stays until the server's member changes: a difference only writes the members of the
  root that it names. A model that a form edits is better not the followed one, or a view without what is edited.
* A key of a map that is written as members of its object (`@JsonInline`) is not removed: the mapper does not know it any
  more. A `MapProperty` as a member of its own has no such limit.
* **On which thread.** In a browser there is one. On the JVM the models are written on a virtual thread of the client's,
  one change after the other; `LiveEngine.on(executor)` names another, such as JavaFX's `Platform.runLater`.

`Following` has the model, `state` (a property to show: `Connecting`, `Live`, `Lost`, `Ended`, `Failed(cause)`), `ready` (a
`Future` of the first state) and `close()`.

**A connection that is lost** is made again after a second, then after twice as long, up to 30 seconds, each time up to a
quarter earlier, so that a server which starts again does not meet all its clients at once. The models stay and are `Lost`
until the server has sent each state anew (ADR-W11). A server that stops says 1001 and is come back to; 1008, which the end
of the HTTP session and an endpoint's own refusal say, is for good: all models are `Failed`. A computer that slept or
changed its network is not told that its connection is gone: after 20 seconds without a message the client sends a `ping`,
and gives the connection up when nothing comes for another 20.

A page that is rendered on the server does not follow there: `follow` belongs after the hydration.
