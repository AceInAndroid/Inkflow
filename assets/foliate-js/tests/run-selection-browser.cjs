// Real DOM Range / Selection verification using Chrome's DevTools protocol.
// Wait for the fixture result, rather than racing module/iframe loading with
// --dump-dom's virtual-time budget. No browser automation dependency is needed.
const http = require('node:http')
const fs = require('node:fs')
const path = require('node:path')
const os = require('node:os')
const { spawn, spawnSync } = require('node:child_process')
if (typeof WebSocket === 'undefined') {
  const child = spawnSync(process.execPath, ['--experimental-websocket', __filename, ...process.argv.slice(2)], { stdio: 'inherit' })
  if (child.error) throw child.error
  process.exit(child.status ?? 1)
}
const wait = ms => new Promise(resolve => setTimeout(resolve, ms))

;(async () => {
  const root = path.resolve(__dirname, '..')
  const fixture = process.argv[2] || 'selection-range.html'
  if (!/^[a-z0-9-]+\.html$/i.test(fixture)) throw Error('Expected a fixture filename in tests/')
  const candidates = [process.env.BROWSER_BINARY, '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser', '/usr/bin/google-chrome'].filter(Boolean)
  const browser = candidates.find(file => fs.existsSync(file))
  if (!browser) throw Error('Set BROWSER_BINARY to a local Chrome/Chromium executable')
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'anx-selection-'))
  const server = http.createServer((request, response) => {
    const pathname = new URL(request.url, 'http://localhost').pathname
    const file = path.resolve(root, '.' + decodeURIComponent(pathname))
    if (!file.startsWith(root + path.sep)) { response.writeHead(403).end(); return }
    fs.readFile(file, (error, data) => {
      if (error) { response.writeHead(404).end(); return }
      response.setHeader('Content-Type', file.endsWith('.js') ? 'text/javascript' : 'text/html')
      response.end(data)
    })
  })
  let processHandle, socket, send
  const errors = []
  try {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
    const port = server.address().port
    processHandle = spawn(browser, ['--headless', '--disable-gpu', '--no-first-run', '--no-default-browser-check', `--user-data-dir=${profile}`, '--remote-debugging-port=0', 'about:blank'], { stdio: 'ignore' })
    let launchError
    processHandle.once('error', error => { launchError = error })
    const deadline = Date.now() + 30000
    const portFile = path.join(profile, 'DevToolsActivePort')
    while (!fs.existsSync(portFile)) {
      if (launchError) throw launchError
      if (processHandle.exitCode !== null) throw Error(`Browser exited: ${processHandle.exitCode}`)
      if (Date.now() >= deadline) throw Error('Timed out starting Chrome DevTools')
      await wait(50)
    }
    const debugPort = fs.readFileSync(portFile, 'utf8').split('\n')[0]
    const targets = await (await fetch(`http://127.0.0.1:${debugPort}/json/list`)).json()
    const target = targets.find(item => item.type === 'page')
    if (!target) throw Error('Chrome did not expose a page target')
    socket = new WebSocket(target.webSocketDebuggerUrl)
    await new Promise((resolve, reject) => {
      socket.addEventListener('open', resolve, { once: true })
      socket.addEventListener('error', reject, { once: true })
    })
    const pending = new Map()
    let sequence = 0
    socket.addEventListener('message', event => {
      const message = JSON.parse(event.data)
      if (message.id) {
        const request = pending.get(message.id)
        if (!request) return
        pending.delete(message.id)
        if (message.error) request.reject(Error(message.error.message))
        else request.resolve(message.result)
      } else if (message.method === 'Runtime.exceptionThrown') {
        const detail = message.params.exceptionDetails
        errors.push(detail.exception?.description || detail.text)
      }
    })
    send = (method, params = {}) => new Promise((resolve, reject) => {
      const id = ++sequence
      pending.set(id, { resolve, reject })
      socket.send(JSON.stringify({ id, method, params }))
    })
    await send('Runtime.enable')
    await send('Page.navigate', { url: `http://127.0.0.1:${port}/tests/${fixture}` })
    let result, activeTest
    const fixtureDeadline = Date.now() + 60000
    while (Date.now() < fixtureDeadline) {
      if (errors.length) throw Error(errors.join('\n'))
      const evaluated = await send('Runtime.evaluate', {
        expression: `({
          content: document.querySelector('#results')?.textContent || '',
          activeTest: document.querySelector('#results')?.dataset.test,
          phase: document.querySelector('#results')?.dataset.phase,
          frameError: document.querySelector('#reader-frame')?.contentWindow?.__frameError,
          wheel: window.__testWheel,
          touch: window.__testTouch,
        })`,
        returnByValue: true,
      })
      const { content = '', wheel, touch, activeTest: name, phase, frameError } = evaluated.result?.value || {}
      if (frameError) throw Error(frameError)
      activeTest = [name, phase].filter(Boolean).join(' / ')
      if (content.startsWith('{')) { result = JSON.parse(content); break }
      if (wheel) {
        await send('Input.dispatchMouseEvent', { type: 'mouseWheel', ...wheel })
        await send('Runtime.evaluate', { expression: 'delete window.__testWheel' })
      }
      if (touch) {
        await send('Input.dispatchTouchEvent', touch)
        await send('Runtime.evaluate', { expression: 'delete window.__testTouch' })
      }
      await wait(50)
    }
    if (!result) throw Error(`Timed out waiting for ${fixture}${activeTest ? ` (${activeTest})` : ''}`)
    for (const item of result.results) if (!item.passed) console.error(`${item.name}: ${item.error}`)
    console.log(`${fixture}: ${result.passed} passed, ${result.failed} failed`)
    if (result.failed) process.exitCode = 1
  } finally {
    if (send && socket?.readyState === WebSocket.OPEN) {
      // Browser.close flushes profile writers in child processes as well.
      await Promise.race([send('Browser.close').catch(() => {}), wait(1000)])
    }
    if (socket) socket.close()
    if (processHandle && processHandle.exitCode === null) {
      const closed = new Promise(resolve => processHandle.once('exit', resolve))
      processHandle.kill('SIGTERM')
      await Promise.race([closed, wait(2000)])
      if (processHandle.exitCode === null) {
        processHandle.kill('SIGKILL')
        await closed
      }
    }
    await new Promise(resolve => server.close(resolve))
    for (let attempt = 0; attempt < 20; attempt++) {
      try { fs.rmSync(profile, { recursive: true, force: true }); break }
      catch (error) {
        if (attempt === 19) console.warn(`Could not remove temporary browser profile: ${error.message}`)
        else await wait(100)
      }
    }
  }
})().catch(error => { console.error(error); process.exitCode = 1 })
