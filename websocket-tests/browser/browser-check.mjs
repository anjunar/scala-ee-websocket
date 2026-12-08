// The browser check (docs/ARCHITECTURE.md 8): real browsers talk to the test server (websocket-tests/.../TestServer.scala)
// through their own WebSocket, on the JVM's engine or Node's.
//
//   node websocket-tests/browser/browser-check.mjs http://127.0.0.1:<port> chromium firefox webkit
//
// Playwright is not a dependency of this repository: it is resolved from PLAYWRIGHT_DIR, else from Scala EE UI's
// checkout next to this one (../scala-ee-ui/node_modules/playwright), which has its browsers installed. Firefox runs as
// the installed Firefox through Playwright's BiDi channel (channel `moz-firefox`, as in Scala EE UI), WebKit and
// Chromium as Playwright's builds. Prints one line per event and `PASS <browser>` or `FAIL <browser>`; exits 1 on a
// failure.

import { createRequire } from 'node:module'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const playwrightDir = process.env.PLAYWRIGHT_DIR ?? path.resolve(here, '../../../scala-ee-ui/node_modules/playwright')
const { chromium, firefox, webkit } = createRequire(import.meta.url)(playwrightDir)

const [base, ...names] = process.argv.slice(2)
if (!base) {
  console.error('usage: browser-check.mjs <base url> [chromium] [firefox] [webkit]')
  process.exit(2)
}
const browsers = names.length > 0 ? names : ['chromium']

// What each scenario must see, in order: the events of the browser's WebSocket.
const expected = [
  'kitchen: open',
  'kitchen: message hello Mara in kitchen',
  'kitchen: message kitchen: hi',
  'kitchen: message kitchen: ü€😀 and 𝄞',
  'kitchen: 100 answers in order: true',
  // The client closed: the server answers with the code alone, so the browser reports an empty reason (RFC 6455 7.1.5).
  'kitchen: close 1000 ',
  'hall: open',
  'hall: message hello Mara in hall',
  'hall: close 1009 a message longer than 64 bytes',
  'attic: open',
  'attic: message hello Mara in attic',
  'attic: close 1008 asked to',
  'cellar: open',
  'cellar: message hello Mara in cellar',
  'cellar: close 1011 message failed',
  'nowhere: error',
  'nowhere: close 1006 ',
  'anonymous: open',
  'anonymous: message hello anonymous in kitchen',
  'anonymous: close 1000 '
]

// Runs in the page: the scenarios, each on its own connection.
async function scenarios(logins) {
  const out = []
  const origin = location.origin.replace(/^http/, 'ws')
  function connect(name, path) {
    const ws = new WebSocket(origin + path)
    const events = []
    let wake = null
    const push = e => {
      events.push(e)
      if (wake) { const w = wake; wake = null; w() }
    }
    ws.onopen = () => push('open')
    ws.onmessage = e => push('message ' + e.data)
    ws.onerror = () => push('error')
    ws.onclose = e => push(`close ${e.code} ${e.reason}`)
    let read = 0
    const next = async (log = true) => {
      while (read >= events.length) await new Promise(r => { wake = r })
      const e = events[read++]
      if (log) out.push(`${name}: ${e}`)
      return e
    }
    return { ws, next }
  }
  async function until(c, prefix) {
    for (;;) { const e = await c.next(); if (e.startsWith(prefix)) return e }
  }
  if (logins) {
    await fetch('/login?name=Mara')
    let c = connect('kitchen', '/chat/kitchen')
    await c.next(); await c.next()
    c.ws.send('hi'); await c.next()
    c.ws.send('ü€😀 and 𝄞'); await c.next()
    for (let i = 0; i < 100; i++) c.ws.send('n' + i)
    const answers = []
    for (let i = 0; i < 100; i++) answers.push(await c.next(false))
    out.push(`kitchen: 100 answers in order: ${answers.every((a, i) => a === 'message kitchen: n' + i)}`)
    c.ws.close(1000, 'done'); await until(c, 'close')

    c = connect('hall', '/chat/hall')
    await c.next(); await c.next()
    c.ws.send('x'.repeat(65)); await until(c, 'close')

    c = connect('attic', '/chat/attic')
    await c.next(); await c.next()
    c.ws.send('close'); await until(c, 'close')

    c = connect('cellar', '/chat/cellar')
    await c.next(); await c.next()
    c.ws.send('boom'); await until(c, 'close')

    c = connect('nowhere', '/nowhere')
    await until(c, 'close')
  } else {
    const c = connect('anonymous', '/chat/kitchen')
    await c.next(); await c.next()
    c.ws.close(1000, 'bye'); await until(c, 'close')
  }
  return out
}

let failed = false
for (const name of browsers) {
  const type = { chromium, firefox, webkit }[name]
  const options = name === 'firefox' ? { channel: process.env.EMBER_FIREFOX_CHANNEL ?? 'moz-firefox' } : {}
  const browser = await type.launch(options)
  try {
    const lines = []
    for (const logins of [true, false]) {
      const context = await browser.newContext()
      const page = await context.newPage()
      await page.goto(base + '/')
      lines.push(...await page.evaluate(scenarios, logins))
      await context.close()
    }
    for (const l of lines) console.log(`${name} ${l}`)
    const ok = lines.length === expected.length && lines.every((l, i) => l === expected[i])
    if (!ok) {
      failed = true
      expected.forEach((e, i) => { if (lines[i] !== e) console.log(`${name} expected [${i}] ${e}, got ${lines[i]}`) })
    }
    console.log(`${ok ? 'PASS' : 'FAIL'} ${name} (${browser.version()})`)
  } finally {
    await browser.close()
  }
}
process.exit(failed ? 1 : 0)
