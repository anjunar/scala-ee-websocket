# Changelog

## Unreleased (1.1.0-SNAPSHOT)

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
* A send that the client does not take ends the connection: with Scala EE Servlet 1.1's `ServerOptions.WriteTimeout`
  (30 s by default) on the JVM, the send's future fails with Servlet's `WriteTimeoutException`, `@OnError` hears it
  and `@OnClose` gets 1006 with its message, once, whichever thread notices first. On Node.js only the idle time-out
  ends such a connection (`docs/ARCHITECTURE.md` 6.4).
