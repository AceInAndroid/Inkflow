let nextDragId = 0

const css = `
  :host { position: fixed; top: 0; right: 0; bottom: 0; left: 0;
    z-index: 1000; pointer-events: none; }
  #marks { position: absolute; overflow: hidden; }
  #marks i { position: absolute; background: #111; }
  .tip { position: absolute; width: 8px; height: 8px; background: #111;
    border-radius: 50%; transform: translate(-50%, -50%); }
  .tip::before { content: ''; position: absolute; left: 3px; width: 2px;
    height: 9px; background: #111; }
  .start::before { top: 7px; } .end::before { bottom: 7px; }
  #targets { position: absolute; top: 0; right: 0; bottom: 0; left: 0; touch-action: none; }
  button { position: absolute; width: 48px; height: 48px; padding: 0; border: 0;
    background: transparent; pointer-events: auto; touch-action: none;
    transform: translate(-50%, -50%); -webkit-tap-highlight-color: transparent; }
  #preview { position: absolute; left: 50%; transform: translateX(-50%);
    box-sizing: border-box; width: 12em; max-width: calc(100% - 24px);
    height: 2em; display: flex; justify-content: center; align-items: center;
    overflow: hidden; white-space: nowrap; background: #fff; color: #111;
    border: 1px solid #111; font: 24px/1.2 system-ui, sans-serif; }
  #preview[hidden], button[hidden], .tip[hidden] { display: none; }
  #preview b { margin: 0 2px; height: 1.1em; border-left: 2px solid #111; }
`

// Coordinates cross the content iframe, but the handles never enter the book
// DOM or take part in its pagination, text extraction, or CFI calculation.
export class SelectionHandles {
  constructor({ doc, notify, previewRange, previewText, apply, supportsLayout, viewport }) {
    Object.assign(this, { doc, notify, previewRange, previewText, apply, supportsLayout, viewport })
    this.frame = doc.defaultView.frameElement
    this.win = this.frame?.ownerDocument.defaultView
    this.onResize = () => this.relayout()
    this.onBlur = () => this.finish(false)
  }

  get active() { return Boolean(this.drag) }

  mount() {
    if (this.host || !this.frame) return
    const doc = this.frame.ownerDocument
    this.host = doc.createElement('div')
    this.host.setAttribute('data-anx-selection-handles', '')
    const root = this.host.attachShadow({ mode: 'open' })
    root.innerHTML = `<style>${css}</style><div id="marks"></div>
      <i class="tip start" hidden></i><i class="tip end" hidden></i>
      <div id="targets"><button type="button" tabindex="-1" aria-label="Selection start" hidden></button>
      <button type="button" tabindex="-1" aria-label="Selection end" hidden></button></div>
      <div id="preview" aria-hidden="true" hidden><span></span><b></b><span></span></div>`
    this.tips = [...root.querySelectorAll('.tip')]
    this.targets = root.querySelector('#targets')
    this.buttons = [...root.querySelectorAll('button')]
    this.marks = root.querySelector('#marks')
    this.preview = root.querySelector('#preview')
    this.targets.addEventListener('pointerdown', event => this.start(event))
    this.targets.addEventListener('pointermove', event => {
      if (event.pointerId !== this.drag?.pointerId) return
      event.preventDefault()
      this.queueMove(event.clientX, event.clientY)
    })
    this.targets.addEventListener('pointerup', event => {
      if (event.pointerId !== this.drag?.pointerId) return
      this.move(event.clientX, event.clientY)
      this.finish(true)
    })
    for (const type of ['pointercancel', 'lostpointercapture']) {
      this.targets.addEventListener(type, event => {
        if (event.pointerId === this.drag?.pointerId) this.finish(false)
      })
    }
    this.targets.addEventListener('click', event => event.preventDefault())
    doc.body.append(this.host)
    this.win.addEventListener('resize', this.onResize)
    this.win.addEventListener('blur', this.onBlur)
  }

  show(range, sessionId, revision) {
    if (!this.win || !this.supportsLayout()) { this.hide(); return }
    this.finish(false)
    this.mount()
    this.selection = { range: range.cloneRange(), sessionId, revision }
    this.render(range)
  }

  geometry() {
    const frame = this.frame.getBoundingClientRect()
    const view = this.viewport()
    return {
      frame,
      sx: frame.width / (this.frame.clientWidth || 1) || 1,
      sy: frame.height / (this.frame.clientHeight || 1) || 1,
      left: Math.max(0, view.left), right: Math.min(this.win.innerWidth, view.right),
      top: Math.max(0, view.top), bottom: Math.min(this.win.innerHeight, view.bottom),
    }
  }

  render(range) {
    const g = this.geometry()
    const rects = Array.from(range.getClientRects()).filter(r => r.width > 0 && r.height > 0)
      .map(r => ({ left: g.frame.left + r.left * g.sx, right: g.frame.left + r.right * g.sx,
        top: g.frame.top + r.top * g.sy, bottom: g.frame.top + r.bottom * g.sy }))
    // A Range can include enclosing block rectangles as well as text rects.
    // Draw the visible text geometry as one layer, not stacked opacity per rect.
    const view = r => r.right > g.left && r.left < g.right && r.bottom > g.top && r.top < g.bottom
    const fragments = rects.filter(view).filter((r, _, visible) =>
      !visible.some(other => other !== r && other.top >= r.top && other.bottom <= r.bottom &&
        other.left >= r.left && other.right <= r.right &&
        (other.bottom - other.top < r.bottom - r.top || other.right - other.left < r.right - r.left)))
    Object.assign(this.marks.style, { left: `${g.left}px`, top: `${g.top}px`,
      width: `${Math.max(0, g.right - g.left)}px`, height: `${Math.max(0, g.bottom - g.top)}px`, opacity: '.18' })
    const marks = this.host.ownerDocument.createDocumentFragment()
    for (const r of fragments) {
      const mark = this.host.ownerDocument.createElement('i')
      Object.assign(mark.style, { left: `${r.left - g.left}px`, top: `${r.top - g.top}px`,
        width: `${r.right - r.left}px`, height: `${r.bottom - r.top}px` })
      marks.appendChild(mark)
    }
    this.marks.textContent = ''
    this.marks.appendChild(marks)
    this.points = [rects[0], rects[rects.length - 1]].map((r, i) => {
      const x = i === 0 ? r?.left : r?.right
      if (!r || !view(r) || x < g.left || x > g.right) return null
      const y = Math.max(g.top + 4, Math.min(g.bottom - 4, i === 0 ? r.top - 8 : r.bottom + 8))
      return { x, y, glyphY: (r.top + r.bottom) / 2 }
    })
    for (let i = 0; i < 2; i++) {
      const point = this.points[i]
      for (const element of [this.tips[i], this.buttons[i]]) {
        element.hidden = !point
        if (!point) continue
        element.style.left = `${point.x}px`
        element.style.top = `${point.y}px`
      }
    }
  }

  start(event) {
    if (this.drag) { this.finish(false); return }
    // The AOC 8R1 WebView reports an empty type for touchscreen pointers.
    const touch = event.pointerType === 'touch' || event.pointerType === ''
    if (!this.selection || !this.supportsLayout() || !touch || !event.isPrimary) return
    const distance = p => p && Math.abs(p.x - event.clientX) <= 24 && Math.abs(p.y - event.clientY) <= 24
      ? Math.hypot(p.x - event.clientX, p.y - event.clientY) : Infinity
    const distances = this.points.map(distance)
    if (distances.every(d => !Number.isFinite(d))) return
    const i = distances[0] <= distances[1] ? 0 : 1
    const point = this.points[i]
    this.beginDrag(event.clientX, event.clientY, i === 0 ? 'start' : 'end',
      event.pointerId, point.x - event.clientX, point.glyphY - event.clientY)
    event.preventDefault()
    try { this.targets.setPointerCapture(event.pointerId) } catch (_) { /* Synthetic events have no capture. */ }
  }

  // The original long-press contact stays in the book iframe; it cannot be
  // captured by a handle button in the outer document.
  startFromTouch(x, y) {
    if (this.drag || !this.selection || !this.supportsLayout()) return false
    const g = this.geometry()
    this.beginDrag(g.frame.left + x * g.sx, g.frame.top + y * g.sy, 'end', null, 0, 0)
    return true
  }

  moveFromTouch(touch, final = false) {
    if (this.drag?.pointerId !== null || !touch) return
    const g = this.geometry()
    const x = g.frame.left + touch.clientX * g.sx, y = g.frame.top + touch.clientY * g.sy
    if (final) this.move(x, y)
    else this.queueMove(x, y)
  }

  beginDrag(x, y, endpoint, pointerId, dx, dy) {
    const { range, sessionId, revision } = this.selection
    this.drag = { pointerId, dragId: ++nextDragId, sessionId, revision, baseline: range,
      current: range, endpoint, followTouch: pointerId === null, x, y, dx, dy,
      segments: new WeakMap(), moved: false }
    this.preview.style.top = y < this.win.innerHeight / 2 ? 'auto' : '12px'
    this.preview.style.bottom = y < this.win.innerHeight / 2 ? '12px' : 'auto'
    this.updatePreview(range, endpoint)
    this.notify({ phase: 'start', sessionId, revision, dragId: this.drag.dragId })
    this.otherPointer = e => { if (e.pointerId !== this.drag?.pointerId) this.finish(false) }
    this.win.addEventListener('pointerdown', this.otherPointer, true)
  }

  queueMove(x, y) {
    this.pendingMove = [x, y]
    if (!this.animationFrame) this.animationFrame = this.win.requestAnimationFrame(() => {
      this.animationFrame = null
      const point = this.pendingMove
      this.pendingMove = null
      this.move(...point)
    })
  }

  move(clientX, clientY) {
    const d = this.drag
    if (!d || !d.moved && Math.hypot(clientX - d.x, clientY - d.y) < 3) return
    d.moved = true
    const g = this.geometry()
    const x = clientX + d.dx, y = clientY + d.dy
    if (x < g.left || x > g.right || y < g.top || y > g.bottom) return
    const range = this.previewRange(d, (x - g.frame.left) / g.sx, (y - g.frame.top) / g.sy)
    if (!range) return
    d.current = range
    this.render(range)
    this.updatePreview(range, d.endpoint)
  }

  updatePreview(range, endpoint) {
    const parts = this.previewText(range, endpoint)
    if (!parts) { this.preview.hidden = true; return }
    this.preview.hidden = false
    const { firstElementChild: before, lastElementChild: after } = this.preview
    if (before.textContent !== parts[0]) before.textContent = parts[0]
    if (after.textContent !== parts[1]) after.textContent = parts[1]
  }

  finish(commit) {
    const d = this.drag
    if (!d) return
    this.drag = null
    if (this.animationFrame) this.win.cancelAnimationFrame(this.animationFrame)
    this.animationFrame = null
    this.pendingMove = null
    this.win.removeEventListener('pointerdown', this.otherPointer, true)
    if (d.pointerId !== null && this.targets.hasPointerCapture(d.pointerId)) this.targets.releasePointerCapture(d.pointerId)
    this.preview.hidden = true
    try {
      if (!commit || !this.apply(d.current, d.baseline)) this.render(d.baseline)
    } finally {
      this.notify({ phase: 'finish', sessionId: d.sessionId, revision: d.revision, dragId: d.dragId })
    }
  }

  relayout() {
    this.finish(false)
    if (!this.selection) return
    if (this.supportsLayout()) this.render(this.selection.range)
    else this.hide()
  }

  hide() {
    this.finish(false)
    if (!this.host) return
    this.win.removeEventListener('resize', this.onResize)
    this.win.removeEventListener('blur', this.onBlur)
    this.host.remove()
    this.host = null
    this.selection = null
  }
}
