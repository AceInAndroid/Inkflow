const BLOCK_SELECTOR = 'p,li,blockquote,h1,h2,h3,h4,h5,h6,td,th,pre,figcaption,dd,dt'
const SKIP_SELECTOR = 'script,style,noscript,input,textarea,button,select,[hidden],.anx-translated,.translation,.anx-selection-overlay'
const WORD_CHAR = /[A-Za-z0-9'\u2019\-]/
const CJK_CHAR = /[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]/
const SENTENCE_END = /[.!?\u3002\uff01\uff1f]/
const TRAILING_PUNCTUATION = /["'\u2019\u201d\u300d\u300f\u3011\uff09)]/
const ABBREVIATIONS = new Set([
  'mr.', 'mrs.', 'ms.', 'dr.', 'prof.', 'sr.', 'jr.', 'st.', 'vs.',
  'etc.', 'e.g.', 'i.e.', 'no.',
])
const LONG_PRESS_DELAY_MS = 400
const LONG_PRESS_MOVE_SLOP = 10
const EDGE_TURN_DELAY_MS = 800
const EDGE_TURN_MAX_PAGES = 5
const EDGE_ZONE_RATIO = 0.11
const EDGE_ZONE_MIN_PX = 44
const SCROLL_EDGE_RATIO = 0.12
const SCROLL_STEP_PX = 180
let nextSelectionSessionId = 0

const isValidRange = range => Boolean(
  range && !range.collapsed &&
  range.startContainer?.isConnected && range.endContainer?.isConnected
)

const selectedRange = doc => {
  if (isValidRange(doc.__anxActiveRange)) return doc.__anxActiveRange
  const selection = doc.getSelection()
  return selection?.rangeCount && !selection.isCollapsed ? selection.getRangeAt(0) : null
}

const sameRange = (left, right) => Boolean(left && right &&
  left.startContainer === right.startContainer && left.startOffset === right.startOffset &&
  left.endContainer === right.endContainer && left.endOffset === right.endOffset)

const domConstants = doc => ({
  Node: doc.defaultView.Node,
  NodeFilter: doc.defaultView.NodeFilter,
})

const textNodes = root => {
  const doc = root.ownerDocument || root
  const constants = domConstants(doc)
  const walker = doc.createTreeWalker(root, constants.NodeFilter.SHOW_TEXT, {
    acceptNode(node) {
      if (!node.nodeValue || !node.nodeValue.trim()) return constants.NodeFilter.FILTER_REJECT
      const parent = node.parentElement
      if (!parent || parent.closest(SKIP_SELECTOR)) return constants.NodeFilter.FILTER_REJECT
      return constants.NodeFilter.FILTER_ACCEPT
    },
  })
  const result = []
  let node
  while ((node = walker.nextNode())) result.push(node)
  return result
}

const buildTextMap = root => {
  const entries = []
  let text = ''
  textNodes(root).forEach(node => {
    const start = text.length
    text += node.nodeValue
    entries.push({ node, start, end: text.length })
  })
  return { text, entries }
}

const buildTextMapFromNodes = nodes => {
  const entries = []
  let text = ''
  nodes.forEach(node => {
    const start = text.length
    text += node.nodeValue
    entries.push({ node, start, end: text.length })
  })
  return { text, entries }
}

const pdfParagraphMap = (textLayer, anchorNode) => {
  const spans = Array.from(textLayer.querySelectorAll('span'))
    .filter(span => span.textContent && span.textContent.trim())
  const anchorElement = anchorNode.parentElement
  const anchorSpan = anchorElement && anchorElement.closest('span')
  const anchorIndex = spans.indexOf(anchorSpan)
  if (anchorIndex < 0) return null
  const belongsToSameBlock = (left, right) => {
    const leftRect = left.getBoundingClientRect()
    const rightRect = right.getBoundingClientRect()
    const lineHeight = Math.max(leftRect.height, rightRect.height, 1)
    const verticalGap = rightRect.top - leftRect.bottom
    return verticalGap <= Math.max(8, lineHeight * 0.9)
  }
  let start = anchorIndex
  let end = anchorIndex
  while (start > 0 && belongsToSameBlock(spans[start - 1], spans[start])) start--
  while (end + 1 < spans.length && belongsToSameBlock(spans[end], spans[end + 1])) end++
  const nodes = spans.slice(start, end + 1).reduce(
    (result, span) => result.concat(textNodes(span)),
    [],
  )
  return nodes.length ? buildTextMapFromNodes(nodes) : null
}

const pointAt = (map, offset, preferEnd) => {
  if (!map.entries.length) return null
  const safe = Math.max(0, Math.min(map.text.length, offset))
  let entryIndex = map.entries.findIndex(item => safe < item.end)
  if (entryIndex < 0) entryIndex = map.entries.length - 1
  if (preferEnd && safe <= map.entries[entryIndex].start && entryIndex > 0) entryIndex--
  const entry = map.entries[entryIndex]
  return {
    node: entry.node,
    offset: Math.max(0, Math.min(entry.node.nodeValue.length, safe - entry.start)),
  }
}

const rangeFromOffsets = (doc, map, start, end) => {
  const startPoint = pointAt(map, start, false)
  const endPoint = pointAt(map, end, true)
  if (!startPoint || !endPoint || end <= start) return null
  const range = doc.createRange()
  range.setStart(startPoint.node, startPoint.offset)
  range.setEnd(endPoint.node, endPoint.offset)
  return range
}

const offsetForPoint = (map, node, offset) => {
  const entry = map.entries.find(item => item.node === node)
  if (entry) return entry.start + offset
  // Visible page ranges can end at an element boundary, not a text node.
  const doc = node.ownerDocument
  if (!doc || !map.entries.length) return -1
  const point = doc.createRange()
  point.setStart(node, offset)
  point.collapse(true)
  for (const item of map.entries) {
    if (point.comparePoint(item.node, 0) >= 0) return item.start
    if (point.comparePoint(item.node, item.node.length) === 0) return item.end
  }
  return map.text.length
}

const caretRangeFromPoint = (doc, x, y) => {
  if (doc.caretRangeFromPoint) return doc.caretRangeFromPoint(x, y)
  if (!doc.caretPositionFromPoint) return null
  const point = doc.caretPositionFromPoint(x, y)
  if (!point) return null
  const range = doc.createRange()
  range.setStart(point.offsetNode, point.offset)
  range.collapse(true)
  return range
}

const resolveTextCaretPoint = (doc, x, y) => {
  const TextNode = domConstants(doc).Node.TEXT_NODE
  const probeAt = (px, py) => {
    const r = caretRangeFromPoint(doc, px, py)
    if (!r || !r.startContainer) return null
    if (r.startContainer.nodeType === TextNode) {
      const parent = r.startContainer.parentElement
      if (parent && !parent.closest(SKIP_SELECTOR) && r.startContainer.nodeValue?.trim()) {
        return { node: r.startContainer, offset: r.startOffset }
      }
    }
    return null
  }
  const direct = probeAt(x, y)
  if (direct) return direct
  const offsets = [
    [0, -8], [0, 8], [-10, 0], [10, 0],
    [0, -16], [0, 16], [-20, 0], [20, 0],
    [0, -24], [0, 24],
  ]
  for (const [dx, dy] of offsets) {
    const found = probeAt(x + dx, y + dy)
    if (found) return found
  }
  return null
}

const compareDomPoints = (doc, a, b) => {
  const ra = doc.createRange()
  ra.setStart(a.node, a.offset)
  ra.collapse(true)
  const rb = doc.createRange()
  rb.setStart(b.node, b.offset)
  rb.collapse(true)
  return ra.compareBoundaryPoints(doc.defaultView.Range.START_TO_START, rb)
}

const nearestBlock = (doc, node) => {
  const element = node.nodeType === domConstants(doc).Node.ELEMENT_NODE ? node : node.parentElement
  if (!element) return null
  // PDF text must remain in its current page's text layer.
  const textLayer = element.closest('.textLayer')
  return textLayer || element.closest(BLOCK_SELECTOR)
}

const wordBounds = (text, offset) => {
  if (!text.length) return null
  const index = Math.max(0, Math.min(text.length - 1, offset === text.length ? offset - 1 : offset))
  if (CJK_CHAR.test(text[index] || '')) return { start: index, end: index + 1, needsDictionary: true }
  if (!WORD_CHAR.test(text[index] || '')) return null
  let start = index
  let end = index + 1
  while (start > 0 && WORD_CHAR.test(text[start - 1])) start--
  while (end < text.length && WORD_CHAR.test(text[end])) end++
  while (start < end && /['\u2019\-]/.test(text[start])) start++
  while (end > start && /['\u2019\-]/.test(text[end - 1])) end--
  return start < end ? { start, end, needsDictionary: false } : null
}

const graphemeSegments = text => {
  if (typeof Intl !== 'undefined' && Intl.Segmenter) {
    return Array.from(new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(text),
      item => ({ start: item.index, end: item.index + item.segment.length }))
  }
  // Chrome 83 has no Segmenter. Keep combining marks, variation selectors,
  // emoji modifiers, joined emoji and flag pairs intact without a dependency.
  const result = []
  let cursor = 0
  let previous = ''
  let regionalCount = 0
  for (const char of Array.from(text)) {
    const code = char.codePointAt(0)
    const regional = code >= 0x1F1E6 && code <= 0x1F1FF
    const continuation = /\p{Mark}/u.test(char) || code === 0xFE0F || code === 0xFE0E ||
      (code >= 0x1F3FB && code <= 0x1F3FF) || char === '\u200D' || previous === '\u200D' ||
      (regional && regionalCount % 2 === 1)
    if (continuation && result.length) result[result.length - 1].end = cursor + char.length
    else result.push({ start: cursor, end: cursor + char.length })
    regionalCount = regional ? regionalCount + 1 : 0
    cursor += char.length
    previous = char
  }
  return result
}

const characterBounds = (text, offset) => {
  if (!text.length) return null
  const index = Math.max(0, Math.min(text.length - 1, offset === text.length ? offset - 1 : offset))
  return graphemeSegments(text).find(item => item.start <= index && index < item.end) || null
}

const isSentenceEnd = (text, index) => {
  const char = text[index]
  if (!SENTENCE_END.test(char || '')) return false
  if (char === '.' && /\d/.test(text[index - 1] || '') && /\d/.test(text[index + 1] || '')) return false
  if (char === '.') {
    const match = text.slice(Math.max(0, index - 8), index + 1).toLowerCase().match(/[a-z.]+$/)
    const token = match ? match[0] : ''
    if (ABBREVIATIONS.has(token) || /^[a-z]\.$/.test(token)) return false
  }
  return true
}

const sentenceBounds = (text, offset) => {
  if (!text.trim()) return null
  let start = Math.max(0, Math.min(text.length, offset))
  while (start > 0 && !isSentenceEnd(text, start - 1) && text[start - 1] !== '\n') start--
  while (start < text.length && /\s/.test(text[start])) start++
  let end = Math.max(start, Math.min(text.length, offset))
  while (end < text.length && !isSentenceEnd(text, end) && text[end] !== '\n') end++
  if (end < text.length && isSentenceEnd(text, end)) {
    end++
    while (end < text.length && TRAILING_PUNCTUATION.test(text[end])) end++
  }
  while (end > start && /\s/.test(text[end - 1])) end--
  return start < end ? { start, end } : null
}

const readableBlocks = (doc, current) => {
  const page = current.closest('.page') || current.closest('[data-page-number]')
  const root = current.classList && current.classList.contains('textLayer') ? current : doc
  return Array.from(root.querySelectorAll(BLOCK_SELECTOR + ',.textLayer'))
    .filter(item => item !== current && !item.closest(SKIP_SELECTOR) && item.textContent.trim())
    .filter(item => !page || item.closest('.page') === page || item.closest('[data-page-number]') === page)
}

// Selection never turns a page by dwell time. This adapter is the only
// cross-page path; native range changes remain local and side-effect free.
export const createSelectionPageAdapter = (view, doc, index) => {
  const supported = () => !view.isFixedLayout && !doc.__isFootNote &&
    !doc.querySelector('.textLayer') && view.renderer?.getContents?.().some(item => item.doc === doc && item.index === index)
  const currentRange = () => selectedRange(doc)
  const flow = () => view.renderer?.getAttribute?.('flow') === 'scrolled' ? 'scrolled' : 'paginated'
  const state = () => {
    const renderer = view.renderer
    const selection = currentRange()
    const visible = view.lastLocation?.range
    let sourceProgress = null
    // The visible page-end fraction is safe only when it covers the exact
    // selected end. Never approximate evidence progress from character ratios.
    if (selection && visible && visible.endContainer.ownerDocument === doc &&
        selection.compareBoundaryPoints(doc.defaultView.Range.END_TO_END, visible) <= 0 &&
        Number.isFinite(view.lastLocation.fraction) && view.lastLocation.fraction >= 0 && view.lastLocation.fraction <= 1) sourceProgress = view.lastLocation.fraction
    const supportedLayout = supported()
    let atChapterEnd = !selection
    if (selection) {
      const remainder = doc.createRange()
      remainder.selectNodeContents(doc.body)
      remainder.setStart(selection.endContainer, selection.endOffset)
      atChapterEnd = !remainder.toString().trim()
    }
    const pageAtEnd = renderer && (renderer.scrolled
      ? renderer.viewSize - renderer.end <= 2
      : renderer.page >= renderer.pages - 2)
    return {
      flow: flow(), sourceProgress, visibleFromProgress: sourceProgress,
      canShowSelectionEnd: Boolean(selection && typeof renderer?.scrollToAnchor === 'function'),
      canExtendNextPage: Boolean(supportedLayout && !atChapterEnd && !pageAtEnd),
      extensionUnavailableReason: !supportedLayout ? 'unsupportedLayout' : atChapterEnd || pageAtEnd ? 'chapterEnd' : null,
    }
  }
  return {
    state,
    capture: () => ({ cfi: view.lastLocation?.cfi, range: view.lastLocation?.range?.cloneRange() }),
    showEnd: async range => {
      if (typeof view.renderer?.scrollToAnchor !== 'function') return false
      const endpoint = range.cloneRange()
      endpoint.collapse(false)
      await view.renderer.scrollToAnchor(endpoint)
      return true
    },
    restore: async page => {
      if (page.range?.startContainer.isConnected) await view.renderer.scrollToAnchor(page.range)
      else if (page.cfi) await view.goTo(page.cfi)
    },
    advance: async () => {
      if (!state().canExtendNextPage) return null
      const range = currentRange()?.cloneRange()
      if (!range) return null
      // A paragraph may already span pages: advance from its end, not its start.
      range.collapse(false)
      await view.renderer.scrollToAnchor(range)
      const renderer = view.renderer
      const atEnd = renderer.scrolled ? renderer.viewSize - renderer.end <= 2
        : renderer.page >= renderer.pages - 2
      if (atEnd) return null
      await view.next()
      const visible = view.lastLocation?.range
      return visible?.endContainer.ownerDocument === doc ? visible.cloneRange() : null
    },
    turn: async direction => {
      if (!supported()) return null
      const renderer = view.renderer
      if (!renderer) return null
      if (renderer.scrolled) {
        const container = renderer.shadowRoot?.querySelector('#container')
        if (!container) return null
        const before = container.scrollTop
        container.scrollBy({ top: direction > 0 ? SCROLL_STEP_PX : -SCROLL_STEP_PX, behavior: 'smooth' })
        await new Promise(resolve => setTimeout(resolve, 180))
        if (Math.abs(container.scrollTop - before) < 2) return null
        const visible = view.lastLocation?.range
        return visible?.endContainer.ownerDocument === doc ? visible.cloneRange() : null
      }
      if (direction > 0) {
        if (renderer.page >= renderer.pages - 2) return null
        await view.next()
      } else {
        if (renderer.page <= 1) return null
        await view.prev()
      }
      const visible = view.lastLocation?.range
      if (!visible) return null
      if (visible.startContainer.ownerDocument !== doc || visible.endContainer.ownerDocument !== doc) {
        return null
      }
      return visible.cloneRange()
    },
    isRtl: () => Boolean(view.book?.dir === 'rtl' || view.renderer?.getAttribute?.('dir') === 'rtl'),
  }
}


export class SelectionRangeController {
  constructor({
    doc,
    index,
    emitSelection,
    requestWordBoundary,
    pageAdapter = null,
    longPressMode = 'word',
    onDragStart = null,
    onDragEnd = null,
    onHaptic = null,
    onClearSelection = null,
  }) {
    this.doc = doc
    this.index = index
    this.pageAdapter = pageAdapter
    this.revision = 0
    this.extensionHistory = []
    this.extending = false
    this.emitSelection = emitSelection
    this.requestWordBoundary = requestWordBoundary
    this.onDragStart = onDragStart
    this.onDragEnd = onDragEnd
    this.onHaptic = onHaptic
    this.onClearSelection = onClearSelection
    this.longPressMode = longPressMode
    this.swipeToTurnPage = true
    this.offlineDictionaryMode = false
    this.eInkMode = false
    this.sessionId = 0
    this.rangeType = 'custom'
    this.trigger = 'manual'
    this.anchor = null
    this.programmatic = false
    this.lastTouch = null
    this.pendingWordTimer = null
    this.pendingWordRequest = null
    this.activeRange = null
    // Android can report the temporary native selection before the configured
    // long-press range (word/sentence) has been applied. Keep that state in
    // the controller so the temporary range never opens a second menu.
    this.nativeSelectionStarted = false
    this.longPressExpandedForTouch = false
    this.lastReportedSelection = null
    // Touch drag-selection & 800ms edge auto-turn state
    this.longPressTimer = null
    this.edgeTurnTimer = null
    this.edgeTurnDirection = 0
    this.edgeTurnCount = 0
    this.dragState = null // { mode: 'longPress'|'handle', anchorStart, anchorEnd, handle }
    this.lastDragViewportPoint = null
    this.visualOverlayEl = null
    this.edgeIndicatorEl = null
    this.handleCoords = { start: null, end: null }
  }

  configure(config) {
    if (typeof config.swipeToTurnPage === 'boolean') {
      this.swipeToTurnPage = config.swipeToTurnPage
    }
    if (config.longPressMode === 'word' || config.longPressMode === 'sentence') {
      this.longPressMode = config.longPressMode
    }
    if (typeof config.offlineDictionaryMode === 'boolean') {
      this.offlineDictionaryMode = config.offlineDictionaryMode
    }
    if (typeof config.eInkMode === 'boolean') {
      this.eInkMode = config.eInkMode
      if (this.getActiveRange()) this.refreshVisualOverlay()
    }
  }

  getActiveRange() {
    if (isValidRange(this.activeRange)) return this.activeRange
    const native = selectedRange(this.doc)
    if (isValidRange(native)) {
      this.activeRange = native.cloneRange()
      this.doc.__anxActiveRange = this.activeRange
      return this.activeRange
    }
    return null
  }

  cancelPendingLongPress() {
    if (this.longPressTimer) {
      clearTimeout(this.longPressTimer)
      this.longPressTimer = null
    }
    this._cancelEdgeAutoTurn()
  }

  clearSelection() {
    this.cancelPendingLongPress()
    this.dragState = null
    this.lastDragViewportPoint = null
    this.activeRange = null
    this.doc.__anxActiveRange = null
    globalThis.__anxDragSelecting = false
    globalThis.__anxHasActiveSelection = false
    this.clearVisualOverlay()
  }

  clearVisualOverlay() {
    this.handleCoords = { start: null, end: null }
    if (this.visualOverlayEl && this.visualOverlayEl.parentNode) {
      this.visualOverlayEl.parentNode.removeChild(this.visualOverlayEl)
    }
    this.visualOverlayEl = null
    this._hideEdgeIndicator()
  }

  refreshVisualOverlay() {
    const range = this.getActiveRange()
    if (!range) {
      this.clearVisualOverlay()
      return
    }
    this.renderVisualOverlay({ showHandles: !this.dragState })
  }

  renderVisualOverlay({ showHandles = true } = {}) {
    const range = this.getActiveRange()
    if (!range) {
      this.clearVisualOverlay()
      return
    }
    const doc = this.doc
    const rawRects = Array.from(range.getClientRects()).filter(r => r.width > 0.5 && r.height > 0.5)
    if (!rawRects.length) {
      this.clearVisualOverlay()
      return
    }
    if (!this.visualOverlayEl || !this.visualOverlayEl.isConnected) {
      const svg = doc.createElementNS('http://www.w3.org/2000/svg', 'svg')
      svg.classList.add('anx-selection-overlay')
      Object.assign(svg.style, {
        position: 'fixed',
        top: '0',
        left: '0',
        width: '100vw',
        height: '100vh',
        overflow: 'visible',
        pointerEvents: 'none',
        zIndex: '2147483640',
      })
      ;(doc.documentElement || doc.body).appendChild(svg)
      this.visualOverlayEl = svg
    }
    const svg = this.visualOverlayEl
    while (svg.firstChild) svg.removeChild(svg.firstChild)

    const isEInk = this.eInkMode
    const fill = isEInk ? 'rgba(0, 0, 0, 0.09)' : 'rgba(59, 130, 246, 0.24)'
    const accent = isEInk ? '#000000' : '#2563EB'
    const radius = isEInk ? 0 : 3

    for (const r of rawRects) {
      const rectEl = doc.createElementNS('http://www.w3.org/2000/svg', 'rect')
      rectEl.setAttribute('x', String(r.left))
      rectEl.setAttribute('y', String(r.top))
      rectEl.setAttribute('width', String(r.width))
      rectEl.setAttribute('height', String(r.height))
      if (radius > 0) {
        rectEl.setAttribute('rx', String(radius))
        rectEl.setAttribute('ry', String(radius))
      }
      rectEl.setAttribute('fill', fill)
      if (isEInk) {
        rectEl.setAttribute('stroke', '#000000')
        rectEl.setAttribute('stroke-width', '1.5')
      }
      svg.appendChild(rectEl)
    }

    const firstRect = rawRects[0]
    const lastRect = rawRects[rawRects.length - 1]
    const stemWidth = isEInk ? 2.5 : 2
    const knobR = isEInk ? 7 : 6.5

    // Start handle (teardrop knob sits cleanly above top-left of first rect)
    const startX = firstRect.left
    const startStemTop = firstRect.top
    const startStemBottom = firstRect.bottom
    const startKnobY = startStemTop - knobR - 3

    // End handle (teardrop knob sits cleanly below bottom-right of last rect)
    const endX = lastRect.right
    const endStemTop = lastRect.top
    const endStemBottom = lastRect.bottom
    const endKnobY = endStemBottom + knobR + 3

    this.handleCoords = {
      start: { cx: startX, cy: startKnobY, lineTop: startStemTop, lineBottom: startStemBottom },
      end: { cx: endX, cy: endKnobY, lineTop: endStemTop, lineBottom: endStemBottom },
    }

    if (showHandles) {
      const drawHandle = (x, stemTop, stemBottom, knobY, isStart) => {
        const line = doc.createElementNS('http://www.w3.org/2000/svg', 'line')
        line.setAttribute('x1', String(x))
        line.setAttribute('y1', String(stemTop))
        line.setAttribute('x2', String(x))
        line.setAttribute('y2', String(stemBottom))
        line.setAttribute('stroke', accent)
        line.setAttribute('stroke-width', String(stemWidth))
        svg.appendChild(line)

        if (isEInk) {
          const box = doc.createElementNS('http://www.w3.org/2000/svg', 'rect')
          box.setAttribute('x', String(x - knobR))
          box.setAttribute('y', String(knobY - knobR))
          box.setAttribute('width', String(knobR * 2))
          box.setAttribute('height', String(knobR * 2))
          box.setAttribute('fill', '#000000')
          box.setAttribute('stroke', '#FFFFFF')
          box.setAttribute('stroke-width', '1.5')
          svg.appendChild(box)
        } else {
          // WeRead-style crisp teardrop / circle handle
          const circle = doc.createElementNS('http://www.w3.org/2000/svg', 'circle')
          circle.setAttribute('cx', String(x))
          circle.setAttribute('cy', String(knobY))
          circle.setAttribute('r', String(knobR))
          circle.setAttribute('fill', accent)
          circle.setAttribute('stroke', '#FFFFFF')
          circle.setAttribute('stroke-width', '1.8')
          svg.appendChild(circle)
        }
      }
      drawHandle(startX, startStemTop, startStemBottom, startKnobY, true)
      drawHandle(endX, endStemTop, endStemBottom, endKnobY, false)
    }
  }

  _hitTestHandle(clientX, clientY) {
    const hitR = this.eInkMode ? 32 : 26
    const start = this.handleCoords.start
    const end = this.handleCoords.end
    const dStart = start && clientY <= start.lineTop
      ? Math.hypot(clientX - start.cx, clientY - start.cy)
      : Infinity
    const dEnd = end && clientY >= end.lineBottom
      ? Math.hypot(clientX - end.cx, clientY - end.cy)
      : Infinity
    if (Math.min(dStart, dEnd) > hitR) return null
    return dStart <= dEnd ? 'start' : 'end'
  }

  _toViewportPoint(clientX, clientY) {
    const frameEl = this.doc.defaultView?.frameElement
    if (!frameEl) return { x: clientX, y: clientY }
    const rect = frameEl.getBoundingClientRect()
    return { x: rect.left + clientX, y: rect.top + clientY }
  }

  _toDocPoint(viewportX, viewportY) {
    const frameEl = this.doc.defaultView?.frameElement
    if (!frameEl) return { x: viewportX, y: viewportY }
    const rect = frameEl.getBoundingClientRect()
    return { x: viewportX - rect.left, y: viewportY - rect.top }
  }

  _viewportSize() {
    const topWin = this.doc.defaultView?.parent || this.doc.defaultView || globalThis
    return {
      width: topWin.innerWidth || this.doc.documentElement?.clientWidth || 360,
      height: topWin.innerHeight || this.doc.documentElement?.clientHeight || 640,
    }
  }

  _showEdgeIndicator(direction) {
    const hostDoc = this.doc.defaultView?.parent?.document || this.doc
    if (!hostDoc?.body) return
    if (!this.edgeIndicatorEl || !this.edgeIndicatorEl.isConnected) {
      const el = hostDoc.createElement('div')
      el.className = 'anx-selection-overlay'
      Object.assign(el.style, {
        position: 'fixed',
        top: '50%',
        transform: 'translateY(-50%)',
        zIndex: '2147483645',
        pointerEvents: 'none',
        padding: '10px 8px',
        borderRadius: this.eInkMode ? '0px' : '16px',
        fontSize: '12px',
        fontWeight: '600',
        letterSpacing: '0.5px',
        writingMode: 'vertical-rl',
        textOrientation: 'upright',
        boxShadow: this.eInkMode ? 'none' : '0 4px 16px rgba(0,0,0,0.28)',
        border: this.eInkMode ? '1.5px solid #000000' : '1px solid rgba(255,255,255,0.18)',
        background: this.eInkMode ? '#FFFFFF' : 'rgba(32, 35, 42, 0.90)',
        color: this.eInkMode ? '#000000' : '#F2F4F8',
        overflow: 'hidden',
      })
      hostDoc.body.appendChild(el)
      this.edgeIndicatorEl = el
    }
    const el = this.edgeIndicatorEl
    const isRtl = this.pageAdapter?.isRtl?.() === true
    const atRight = isRtl ? direction < 0 : direction > 0
    el.style.left = atRight ? 'auto' : '8px'
    el.style.right = atRight ? '8px' : 'auto'
    const label = direction > 0 ? '下一页' : '上一页'
    if (this.eInkMode) {
      el.innerHTML = `<span>${label}</span>`
    } else {
      el.innerHTML = `
        <span style="position:relative;z-index:1;">${label}</span>
        <div class="anx-edge-fill" style="position:absolute;left:0;right:0;bottom:0;height:0%;background:rgba(96,165,250,0.38);transition:height ${EDGE_TURN_DELAY_MS}ms linear;"></div>
      `
      // Trigger smooth 800ms progress fill on next frame
      const fill = el.querySelector('.anx-edge-fill')
      if (fill) {
        requestAnimationFrame(() => {
          fill.style.height = '100%'
        })
      }
    }
  }

  _hideEdgeIndicator() {
    if (this.edgeIndicatorEl && this.edgeIndicatorEl.parentNode) {
      this.edgeIndicatorEl.parentNode.removeChild(this.edgeIndicatorEl)
    }
    this.edgeIndicatorEl = null
  }

  _cancelEdgeAutoTurn() {
    if (this.edgeTurnTimer) {
      clearTimeout(this.edgeTurnTimer)
      this.edgeTurnTimer = null
    }
    this.edgeTurnDirection = 0
    this._hideEdgeIndicator()
  }

  _detectEdgeDirection(viewportX, viewportY) {
    const { width, height } = this._viewportSize()
    const flow = this.pageAdapter?.state?.()?.flow || 'paginated'
    if (flow === 'scrolled') {
      const edgeH = Math.max(48, Math.round(height * SCROLL_EDGE_RATIO))
      if (viewportY >= height - edgeH) return 1
      if (viewportY <= edgeH) return -1
      return 0
    }
    const edgeW = Math.max(EDGE_ZONE_MIN_PX, Math.round(width * EDGE_ZONE_RATIO))
    const isRtl = this.pageAdapter?.isRtl?.() === true
    if (viewportX >= width - edgeW) return isRtl ? -1 : 1
    if (viewportX <= edgeW) return isRtl ? 1 : -1
    return 0
  }

  _updateEdgeAutoTurn(viewportX, viewportY) {
    if (!this.dragState || !this.pageAdapter) {
      this._cancelEdgeAutoTurn()
      return
    }
    const dir = this._detectEdgeDirection(viewportX, viewportY)
    if (dir === 0) {
      this._cancelEdgeAutoTurn()
      return
    }
    if (this.edgeTurnCount >= EDGE_TURN_MAX_PAGES) {
      this._cancelEdgeAutoTurn()
      return
    }
    if (dir === this.edgeTurnDirection && this.edgeTurnTimer) {
      return
    }
    this._cancelEdgeAutoTurn()
    this.edgeTurnDirection = dir
    this._showEdgeIndicator(dir)
    this.edgeTurnTimer = setTimeout(() => {
      this.edgeTurnTimer = null
      this._performEdgeAutoTurn(dir)
    }, EDGE_TURN_DELAY_MS)
  }

  async _performEdgeAutoTurn(direction) {
    if (!this.dragState || this.extending || this.edgeTurnCount >= EDGE_TURN_MAX_PAGES) {
      this._cancelEdgeAutoTurn()
      return
    }
    this._hideEdgeIndicator()
    this.edgeTurnDirection = 0
    const turnFn = this.pageAdapter?.turn
      ? () => this.pageAdapter.turn(direction)
      : (direction > 0 && this.pageAdapter?.advance ? () => this.pageAdapter.advance() : null)
    if (!turnFn) return

    this.extending = true
    try {
      this.onHaptic?.('edgeTurn')
      const visible = await turnFn()
      if (!this.dragState || !visible) return
      this.edgeTurnCount += 1

      // Allow one frame (~16ms) for layout & scrollLeft to settle after page turn
      // (use setTimeout rather than rAF so headless/throttled WebViews never stall).
      await new Promise(resolve => setTimeout(resolve, 16))
      if (!this.dragState) return

      const vp = this.lastDragViewportPoint
      const { width, height } = this._viewportSize()
      const frameEl = this.doc.defaultView?.frameElement
      const frameRect = frameEl?.getBoundingClientRect?.()
      let focusPoint = null
      if (vp) {
        const clampedVpX = Math.max(24, Math.min(width - 24, vp.x))
        const clampedVpY = Math.max(24, Math.min(height - 24, vp.y))
        const docPt = this._toDocPoint(clampedVpX, clampedVpY)
        const insideFrame = !frameRect || (
          clampedVpX >= frameRect.left && clampedVpX <= frameRect.right &&
          clampedVpY >= frameRect.top && clampedVpY <= frameRect.bottom
        )
        if (insideFrame) {
          focusPoint = resolveTextCaretPoint(this.doc, docPt.x, docPt.y)
        }
      }
      if (!focusPoint) {
        focusPoint = direction > 0
          ? { node: visible.endContainer, offset: visible.endOffset }
          : { node: visible.startContainer, offset: visible.startOffset }
      }
      this._updateDragRangeToPoint(focusPoint)

      // If the user is still holding inside the edge zone, arm the next 800ms turn
      if (this.dragState && this.lastDragViewportPoint) {
        this._updateEdgeAutoTurn(this.lastDragViewportPoint.x, this.lastDragViewportPoint.y)
      }
    } finally {
      this.extending = false
    }
  }

  _updateDragRangeToPoint(focusPoint) {
    if (!this.dragState || !focusPoint?.node?.isConnected) return false
    const { anchorStart, anchorEnd } = this.dragState
    if (!anchorStart?.node?.isConnected || !anchorEnd?.node?.isConnected) return false
    const doc = this.doc
    let startPt
    let endPt
    if (this.dragState.mode === 'handle') {
      const fixed = this.dragState.handle === 'start' ? anchorEnd : anchorStart
      const cmp = compareDomPoints(doc, focusPoint, fixed)
      if (cmp === 0) return false
      if (cmp < 0) {
        startPt = focusPoint
        endPt = fixed
      } else {
        startPt = fixed
        endPt = focusPoint
      }
    } else {
      // Long-press drag: keep the initial anchor word/char included in both directions
      const cmpStart = compareDomPoints(doc, focusPoint, anchorStart)
      const cmpEnd = compareDomPoints(doc, focusPoint, anchorEnd)
      if (cmpStart < 0) {
        startPt = focusPoint
        endPt = anchorEnd
      } else if (cmpEnd > 0) {
        startPt = anchorStart
        endPt = focusPoint
      } else {
        startPt = anchorStart
        endPt = anchorEnd
      }
    }
    const nextRange = doc.createRange()
    try {
      nextRange.setStart(startPt.node, startPt.offset)
      nextRange.setEnd(endPt.node, endPt.offset)
    } catch (_) {
      return false
    }
    if (nextRange.collapsed || !nextRange.toString().trim()) return false
    this.trigger = this.dragState.mode === 'handle' ? 'handleDrag' : 'longPressDrag'
    return this.applyRange(nextRange, 'custom', { emit: false, showHandles: false })
  }

  install() {
    this.doc.addEventListener('dblclick', event => {
      if (event.button !== 0) return
      if (this.selectAtPoint(event.clientX, event.clientY, 'word', 'doubleTap')) {
        event.preventDefault()
        event.stopPropagation()
        this.doc.__anxSuppressClick = true
      }
    }, true)
    this.doc.addEventListener('touchstart', event => {
      const touch = event.touches && event.touches[0]
      const active = this.getActiveRange()
      if (touch) {
        this.longPressExpandedForTouch = false
        if (!active) this.nativeSelectionStarted = false
        this.lastTouch = {
          x: touch.clientX,
          y: touch.clientY,
          at: Date.now(),
          hadSelection: Boolean(active),
        }
      }
    }, { passive: true, capture: true })
    this.doc.addEventListener('selectstart', () => {
      if (this.programmatic) return
      if (!this.lastTouch?.hadSelection || !this.sessionId) this.sessionId = ++nextSelectionSessionId
      this.rangeType = 'custom'
      this.trigger = 'manual'
      this.nativeSelectionStarted = false
      this.lastReportedSelection = null
      this.extensionHistory = []
    })
  }

  consumeNavigation() {
    const active = this.getActiveRange()
    const selection = this.doc.getSelection()
    const hadNative = Boolean(selection && !selection.isCollapsed)
    if (!active && !hadNative) return false
    this.clearSelection()
    this.lastReportedSelection = null
    this.extensionHistory = []
    this.pendingWordRequest = null
    clearTimeout(this.pendingWordTimer)
    this.revision += 1
    this.doc.__anxSelectionClearedAt = Date.now()
    this.doc.__anxSuppressClick = true
    if (selection) selection.removeAllRanges()
    this.onClearSelection?.()
    return true
  }

  installGestureGuard() {
    const doc = this.doc
    // Unified single-winner gesture guard:
    // 1. Overlay blocked (toolbar/AI sheet/annotation bubble) -> block paginator, tap outside dismisses bubble
    // 2. Active handle hit -> DRAG_HANDLE (with 800ms edge auto-page-turn)
    // 3. Long-press 400ms (<10px slop) -> DRAG_SELECTING (with 800ms edge auto-page-turn)
    // 4. Swipe before 400ms -> cancel long-press, let paginator turn page cleanly
    let selectionTouch = null
    let sentenceSwipe = null
    let pressCandidate = null
    const stopGesture = event => {
      event.stopImmediatePropagation()
      if (event.cancelable) event.preventDefault()
    }
    const finishDragSession = event => {
      const wasDragging = Boolean(this.dragState)
      this.cancelPendingLongPress()
      this.dragState = null
      this.lastDragViewportPoint = null
      this.edgeTurnCount = 0
      globalThis.__anxDragSelecting = false
      if (!wasDragging) return false
      this.onDragEnd?.()
      const finalRange = this.getActiveRange()
      if (finalRange) {
        this.renderVisualOverlay({ showHandles: true })
        this.emitSelection(this)
      }
      doc.__anxConsumedSelectionClickUntil = Date.now() + 500
      doc.__anxSuppressClick = true
      if (event) stopGesture(event)
      return true
    }
    doc.addEventListener('touchstart', event => {
      this.cancelPendingLongPress()
      sentenceSwipe = null
      pressCandidate = null
      selectionTouch = null

      const touch = event.touches?.[0]
      if (!touch || event.touches.length !== 1) return

      // Toolbar or mobile AI sheet open: block all page gestures immediately
      if (globalThis.__anxOverlayBlocked && globalThis.__anxOverlayReason !== 'selectionBubble') {
        stopGesture(event)
        return
      }

      const range = this.getActiveRange()

      // 1. Check custom start/end teardrop handle drag first
      if (range) {
        const hitHandle = this._hitTestHandle(touch.clientX, touch.clientY)
        if (hitHandle) {
          this.dragState = {
            mode: 'handle',
            handle: hitHandle,
            anchorStart: { node: range.startContainer, offset: range.startOffset },
            anchorEnd: { node: range.endContainer, offset: range.endOffset },
          }
          this.edgeTurnCount = 0
          this.lastDragViewportPoint = this._toViewportPoint(touch.clientX, touch.clientY)
          globalThis.__anxDragSelecting = true
          this.onDragStart?.()
          this.renderVisualOverlay({ showHandles: false })
          stopGesture(event)
          return
        }
      }

      // 2. Active selection OR existing highlight bubble open: block paginator & dismiss on outside tap
      if (range || globalThis.__anxOverlayReason === 'selectionBubble') {
        const nearSelection = range
          ? Array.from(range.getClientRects()).some(rect =>
              touch.clientX >= rect.left - 28 && touch.clientX <= rect.right + 28 &&
              touch.clientY >= rect.top - 28 && touch.clientY <= rect.bottom + 28)
          : false
        selectionTouch = { range: range ? range.cloneRange() : null, outside: !nearSelection }
        event.stopImmediatePropagation()
        if (!nearSelection) {
          if (range) this.consumeNavigation()
          else this.onClearSelection?.()
          doc.__anxConsumedSelectionClickUntil = Date.now() + 500
          doc.__anxSuppressClick = true
          if (event.cancelable) event.preventDefault()
        }
        return
      }

      // 3. Clean IDLE state: arm 400ms long-press drag-selection (and opt-in sentenceSwipe if swipeToTurnPage == false)
      doc.__anxConsumedSelectionClickUntil = 0
      doc.__anxSuppressClick = false
      doc.__anxSelectionClearedAt = 0

      if ((globalThis.visualViewport?.scale ?? 1) <= 1 &&
          !event.target.closest?.('a,button,input,textarea,select,[contenteditable="true"]')) {
        const vp = this._toViewportPoint(touch.clientX, touch.clientY)
        pressCandidate = {
          clientX: touch.clientX,
          clientY: touch.clientY,
          viewportX: vp.x,
          viewportY: vp.y,
        }
        this.longPressTimer = setTimeout(() => {
          this.longPressTimer = null
          if (!pressCandidate || globalThis.__anxOverlayBlocked) return
          const startX = pressCandidate.clientX
          const startY = pressCandidate.clientY
          const startVp = { x: pressCandidate.viewportX, y: pressCandidate.viewportY }
          pressCandidate = null
          sentenceSwipe = null

          // Start long-press selection without popping bubble yet (bubble shows on touchend)
          const ok = this.selectAtPoint(startX, startY, this.longPressMode, 'longPress', {
            emit: false,
            showHandles: false,
          })
          const initial = ok ? this.getActiveRange() : null
          if (!initial) return

          this.dragState = {
            mode: 'longPress',
            handle: 'end',
            anchorStart: { node: initial.startContainer, offset: initial.startOffset },
            anchorEnd: { node: initial.endContainer, offset: initial.endOffset },
          }
          this.edgeTurnCount = 0
          this.lastDragViewportPoint = startVp
          globalThis.__anxDragSelecting = true
          this.onHaptic?.('longPress')
          this.onDragStart?.()
          this.renderVisualOverlay({ showHandles: false })
        }, LONG_PRESS_DELAY_MS)

        if (!this.swipeToTurnPage) {
          sentenceSwipe = {
            x: touch.clientX,
            y: touch.clientY,
            onText: Boolean(nearestBlock(doc, event.target)),
            moved: false,
            scrollMode: this.pageAdapter?.state?.().flow === 'scrolled',
          }
        }
      }
    }, { capture: true, passive: false })

    doc.addEventListener('touchmove', event => {
      const touch = event.touches?.[0]
      if (!touch || event.touches.length !== 1) {
        if (this.dragState) finishDragSession(event)
        this.cancelPendingLongPress()
        pressCandidate = null
        sentenceSwipe = null
        return
      }

      // Active drag-selection or handle-drag owns the entire gesture stream
      if (this.dragState) {
        stopGesture(event)
        const vp = this._toViewportPoint(touch.clientX, touch.clientY)
        this.lastDragViewportPoint = vp
        const focusPoint = resolveTextCaretPoint(doc, touch.clientX, touch.clientY)
        if (focusPoint) {
          this._updateDragRangeToPoint(focusPoint)
        }
        this._updateEdgeAutoTurn(vp.x, vp.y)
        return
      }

      // Cancel pending 400ms long-press as soon as finger starts swiping (>= 10px)
      if (pressCandidate) {
        const moveDist = Math.hypot(
          touch.clientX - pressCandidate.clientX,
          touch.clientY - pressCandidate.clientY,
        )
        if (moveDist >= LONG_PRESS_MOVE_SLOP) {
          this.cancelPendingLongPress()
          pressCandidate = null
        }
      }

      if (sentenceSwipe) {
        if (this.nativeSelectionStarted || this.getActiveRange()) {
          sentenceSwipe = null
        } else {
          const dx = Math.abs(touch.clientX - sentenceSwipe.x)
          const dy = Math.abs(touch.clientY - sentenceSwipe.y)
          if (Math.max(dx, dy) >= 5) {
            if (sentenceSwipe.scrollMode && dy >= dx) sentenceSwipe = null
            else {
              sentenceSwipe.blocked = true
              sentenceSwipe.moved ||= Math.max(dx, dy) >= 24
              stopGesture(event)
              return
            }
          }
        }
      }

      if (!selectionTouch) return
      event.stopImmediatePropagation()
      if (selectionTouch.outside || !this.nativeSelectionStarted) {
        if (event.cancelable) event.preventDefault()
      }
    }, { capture: true, passive: false })

    doc.addEventListener('touchend', event => {
      this.cancelPendingLongPress()
      pressCandidate = null
      if (finishDragSession(event)) {
        sentenceSwipe = null
        selectionTouch = null
        return
      }
      if (sentenceSwipe?.blocked) {
        const swipe = sentenceSwipe
        sentenceSwipe = null
        if (swipe.moved && swipe.onText && !this.nativeSelectionStarted && !this.getActiveRange()) {
          this.selectAtPoint(swipe.x, swipe.y, 'sentence', 'swipe')
        }
        doc.__anxConsumedSelectionClickUntil = Date.now() + 500
        doc.__anxSuppressClick = true
        stopGesture(event)
        return
      }
      sentenceSwipe = null
      if (!selectionTouch) return
      const current = this.getActiveRange()
      const unchanged = !current || sameRange(current, selectionTouch.range)
      if (selectionTouch.outside || unchanged) {
        if (current) this.consumeNavigation()
        else this.onClearSelection?.()
        doc.__anxConsumedSelectionClickUntil = Date.now() + 500
        stopGesture(event)
      } else event.stopImmediatePropagation()
      selectionTouch = null
    }, { capture: true, passive: false })

    doc.addEventListener('touchcancel', () => {
      this.cancelPendingLongPress()
      pressCandidate = null
      if (this.dragState) finishDragSession(null)
      selectionTouch = null
      sentenceSwipe = null
    }, true)

    doc.addEventListener('pointerdown', event => {
      if (event.pointerType !== 'mouse' || event.button !== 0) return
      const range = this.getActiveRange()
      if (!range) {
        doc.__anxConsumedSelectionClickUntil = 0
        doc.__anxSuppressClick = false
        doc.__anxSelectionClearedAt = 0
        return
      }
      const nearSelection = Array.from(range.getClientRects()).some(rect =>
        event.clientX >= rect.left - 8 && event.clientX <= rect.right + 8 &&
        event.clientY >= rect.top - 8 && event.clientY <= rect.bottom + 8)
      if (!nearSelection) {
        this.consumeNavigation()
        doc.__anxConsumedSelectionClickUntil = Date.now() + 500
        stopGesture(event)
      }
    }, true)

    const navigationKeys = new Set(['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown',
      'PageUp', 'PageDown', ' ', 'Space', 'AudioVolumeUp', 'AudioVolumeDown'])
    const blockedKeys = new Set()
    doc.addEventListener('keydown', event => {
      const key = event.code || event.key
      if (blockedKeys.has(key)) { stopGesture(event); return }
      if (event.shiftKey || event.ctrlKey || event.metaKey || event.altKey ||
          !navigationKeys.has(event.key) && !navigationKeys.has(event.code)) return
      if (this.consumeNavigation()) {
        blockedKeys.add(key)
        stopGesture(event)
      }
    }, true)
    doc.addEventListener('keyup', event => {
      const key = event.code || event.key
      if (blockedKeys.delete(key)) stopGesture(event)
    }, true)
    doc.defaultView.addEventListener('blur', () => {
      blockedKeys.clear()
      this.cancelPendingLongPress()
    })
    doc.addEventListener('click', event => {
      if (Date.now() < (doc.__anxConsumedSelectionClickUntil || 0)) {
        doc.__anxConsumedSelectionClickUntil = 0
        doc.__anxSuppressClick = false
        doc.__anxSelectionClearedAt = 0
        stopGesture(event)
      }
    }, true)
  }

  markNativeSelectionStarted() {
    this.nativeSelectionStarted = true
  }

  get hasPendingNativeLongPress() {
    return this.nativeSelectionStarted &&
      Boolean(this.lastTouch && !this.lastTouch.hadSelection)
  }

  markManual() {
    if (this.programmatic) return
    this.rangeType = 'custom'
    this.trigger = 'manual'
  }

  expandLongPressSelection() {
    if (this.longPressExpandedForTouch) return false
    if (this.lastTouch && this.lastTouch.hadSelection) return false
    const selection = this.doc.getSelection()
    if (!selection || selection.isCollapsed || !selection.rangeCount) return false
    const range = selection.getRangeAt(0)
    const rect = range.getBoundingClientRect()
    const point = this.lastTouch || { x: rect.left, y: rect.top }
    const wasNativeSelectionStarted = this.nativeSelectionStarted
    this.nativeSelectionStarted = false
    this.longPressExpandedForTouch = true
    const expanded = this.selectAtPoint(point.x, point.y, this.longPressMode, 'longPress')
    if (!expanded) {
      this.nativeSelectionStarted = wasNativeSelectionStarted
      this.longPressExpandedForTouch = false
    }
    return expanded
  }

  shouldSkipDuplicateReport(range) {
    const previous = this.lastReportedSelection
    if (!previous || previous.sessionId !== this.sessionId) return false
    const sameRange = previous.range.startContainer === range.startContainer &&
      previous.range.startOffset === range.startOffset &&
      previous.range.endContainer === range.endContainer &&
      previous.range.endOffset === range.endOffset
    return sameRange
  }

  recordSelectionReport(range) {
    this.revision += 1
    this.lastReportedSelection = {
      sessionId: this.sessionId,
      range: range.cloneRange(),
    }
  }

  selectAtPoint(x, y, type, trigger, options = {}) {
    let caret = caretRangeFromPoint(this.doc, x, y)
    let caretNode = caret?.startContainer
    let caretOffset = caret?.startOffset ?? 0
    if (!caretNode || !nearestBlock(this.doc, caretNode)) {
      const resolved = resolveTextCaretPoint(this.doc, x, y)
      if (!resolved) return false
      caretNode = resolved.node
      caretOffset = resolved.offset
    }
    const block = nearestBlock(this.doc, caretNode)
    if (!block || block.closest(SKIP_SELECTOR)) return false
    let map = buildTextMap(block)
    const offset = offsetForPoint(map, caretNode, caretOffset)
    if (offset < 0) return false
    if (type === 'paragraph' && block.classList.contains('textLayer')) {
      map = pdfParagraphMap(block, caretNode)
      if (!map) return false
    }
    this.anchor = { block, map, offset }
    if (trigger !== 'rangeButton') {
      this.sessionId = ++nextSelectionSessionId
      this.extensionHistory = []
    }
    this.trigger = trigger
    if (type === 'paragraph') return this.applyBounds(0, map.text.length, 'paragraph', options)
    if (type === 'sentence') {
      const bounds = sentenceBounds(map.text, offset)
      return bounds ? this.applyBounds(bounds.start, bounds.end, 'sentence', options) : false
    }
    if (type === 'character') {
      const bounds = characterBounds(map.text, offset)
      return bounds ? this.applyBounds(bounds.start, bounds.end, 'character', options) : false
    }
    const bounds = wordBounds(map.text, offset)
    if (!bounds) {
      const charBounds = characterBounds(map.text, offset)
      return charBounds ? this.applyBounds(charBounds.start, charBounds.end, 'character', options) : false
    }
    // Long press selects the touched character; dictionary expansion belongs
    // to an explicit range action, independently of connectivity.
    if (trigger === 'longPress' &&
        bounds.needsDictionary) {
      return this.applyBounds(bounds.start, bounds.end, 'character', options)
    }
    if (!bounds.needsDictionary || !this.requestWordBoundary) {
      return this.applyBounds(bounds.start, bounds.end, 'word', options)
    }
    const contextStart = Math.max(0, offset - 12)
    const contextEnd = Math.min(map.text.length, offset + 13)
    const requestSession = this.sessionId
    const requestRevision = this.revision
    const requestAnchor = this.anchor
    this.pendingWordRequest = { sessionId: requestSession, revision: requestRevision, anchor: requestAnchor }
    this.requestWordBoundary({
      sessionId: requestSession,
      text: map.text.slice(contextStart, contextEnd),
      offset: offset - contextStart,
    })
    clearTimeout(this.pendingWordTimer)
    this.pendingWordTimer = setTimeout(() => {
      if (this.sessionId === requestSession && this.revision === requestRevision && this.anchor === requestAnchor) this.applyBounds(bounds.start, bounds.end, 'word', options)
    }, 180)
    return true
  }

  selectOfflineDictionaryAtLastTouch() {
    if (!this.lastTouch) return false
    return this.selectAtPoint(this.lastTouch.x, this.lastTouch.y, 'word', 'longPress')
  }

  applyResolvedWord({ sessionId, startOffset, endOffset }) {
    const pending = this.pendingWordRequest
    if (!this.anchor || sessionId !== this.sessionId || !pending ||
        pending.sessionId !== sessionId || pending.revision !== this.revision || pending.anchor !== this.anchor) return false
    clearTimeout(this.pendingWordTimer)
    const contextStart = Math.max(0, this.anchor.offset - 12)
    return this.applyBounds(contextStart + startOffset, contextStart + endOffset, 'word')
  }

  applyBounds(start, end, type, options = {}) {
    if (!this.anchor) return false
    const range = rangeFromOffsets(this.doc, this.anchor.map, start, end)
    if (!range || !range.toString().trim()) return false
    return this.applyRange(range, type, options)
  }

  applyRange(range, type = 'custom', { emit = true, showHandles = true } = {}) {
    if (!range || range.collapsed || !range.toString().trim()) return false
    this.pendingWordRequest = null
    clearTimeout(this.pendingWordTimer)
    this.programmatic = true
    this.activeRange = range.cloneRange()
    this.doc.__anxActiveRange = this.activeRange
    globalThis.__anxHasActiveSelection = true
    const selection = this.doc.getSelection()
    if (selection) {
      try {
        selection.removeAllRanges()
        selection.addRange(range)
      } catch (_) {
        // Touch mode may disable native selection; activeRange + SVG overlay remain authoritative.
      }
    }
    this.rangeType = type
    this.renderVisualOverlay({ showHandles })
    if (emit) {
      this.emitSelection(this)
    }
    setTimeout(() => { this.programmatic = false }, 0)
    return true
  }

  changeRange(type) {
    if (!['character', 'word', 'sentence', 'paragraph'].includes(type)) return false
    const range = this.getActiveRange()
    if (!range) return false
    const block = nearestBlock(this.doc, range.startContainer)
    if (!block) return false
    let map = buildTextMap(block)
    const offset = offsetForPoint(map, range.startContainer, range.startOffset)
    if (offset < 0) return false
    if (type === 'paragraph' && block.classList.contains('textLayer')) {
      map = pdfParagraphMap(block, range.startContainer)
      if (!map) return false
    }
    this.anchor = { block, map, offset }
    this.trigger = 'rangeButton'
    if (type === 'paragraph') return this.applyBounds(0, map.text.length, type)
    const bounds = type === 'character'
      ? characterBounds(map.text, offset)
      : type === 'word'
        ? wordBounds(map.text, offset)
        : sentenceBounds(map.text, offset)
    if (!bounds) return false
    if (type === 'word' && bounds.needsDictionary && this.requestWordBoundary) {
      return this.selectAtPointFromRange(range, type)
    }
    return this.applyBounds(bounds.start, bounds.end, type)
  }

  selectAtPointFromRange(range, type) {
    const rect = range.getBoundingClientRect()
    return this.selectAtPoint(rect.left + 1, rect.top + Math.min(8, rect.height / 2), type, 'rangeButton')
  }

  adjacentSentence(direction, apply) {
    const range = this.getActiveRange()
    if (!range) return false
    const block = nearestBlock(this.doc, range.startContainer)
    if (!block) return false
    let map = buildTextMap(block)
    const boundary = direction < 0
      ? offsetForPoint(map, range.startContainer, range.startOffset)
      : offsetForPoint(map, range.endContainer, range.endOffset)
    let probe = direction < 0 ? boundary - 1 : boundary
    while (probe >= 0 && probe < map.text.length && /\s/.test(map.text[probe])) probe += direction
    let bounds = probe >= 0 && probe < map.text.length ? sentenceBounds(map.text, probe) : null
    let targetBlock = block
    if (!bounds) {
      const blocks = readableBlocks(this.doc, block)
      const all = [block].concat(blocks).sort((a, b) => {
        const position = a.compareDocumentPosition(b)
        return position & domConstants(this.doc).Node.DOCUMENT_POSITION_FOLLOWING ? -1 : 1
      })
      const targetIndex = all.indexOf(block) + direction
      if (targetIndex < 0 || targetIndex >= all.length) return false
      targetBlock = all[targetIndex]
      map = buildTextMap(targetBlock)
      bounds = sentenceBounds(map.text, direction < 0 ? map.text.length - 1 : 0)
    }
    if (!bounds) return false
    if (!apply) return true
    this.anchor = { block: targetBlock, map, offset: bounds.start }
    this.trigger = direction < 0 ? 'previousSentence' : 'nextSentence'
    return this.applyBounds(bounds.start, bounds.end, 'sentence')
  }

  moveSentence(direction) {
    return this.adjacentSentence(direction < 0 ? -1 : 1, true)
  }

  adjacentCharacter(direction, apply) {
    const range = this.getActiveRange()
    if (!range) return false
    const block = nearestBlock(this.doc, range.startContainer)
    if (!block) return false
    let targetBlock = block
    let map = buildTextMap(block)
    const boundary = direction < 0
      ? offsetForPoint(map, range.startContainer, range.startOffset) - 1
      : offsetForPoint(map, range.endContainer, range.endOffset)
    const findCharacter = (text, start) => {
      let index = start
      while (index >= 0 && index < text.length) {
        if (!/\s/.test(text[index])) return index
        index += direction
      }
      return -1
    }
    let probe = findCharacter(map.text, boundary)
    if (probe < 0) {
      const blocks = [block].concat(readableBlocks(this.doc, block)).sort((a, b) => {
        const position = a.compareDocumentPosition(b)
        return position & domConstants(this.doc).Node.DOCUMENT_POSITION_FOLLOWING ? -1 : 1
      })
      const targetIndex = blocks.indexOf(block) + direction
      if (targetIndex < 0 || targetIndex >= blocks.length) return false
      targetBlock = blocks[targetIndex]
      map = buildTextMap(targetBlock)
      probe = findCharacter(map.text, direction < 0 ? map.text.length - 1 : 0)
    }
    if (probe < 0) return false
    const bounds = characterBounds(map.text, probe)
    if (!bounds) return false
    if (!apply) return true
    this.anchor = { block: targetBlock, map, offset: bounds.start }
    this.trigger = direction < 0 ? 'previousCharacter' : 'nextCharacter'
    return this.applyBounds(bounds.start, bounds.end, 'character')
  }

  moveCharacter(direction) {
    return this.adjacentCharacter(direction < 0 ? -1 : 1, true)
  }

  boundaryMap() {
    const range = this.getActiveRange()
    if (!range) return null
    const block = nearestBlock(this.doc, range.startContainer)
    // PDF range adjustment stays inside the current page's text layer.
    const root = block?.classList.contains('textLayer') ? block : this.doc.body
    if (!root) return null
    const entries = []
    let text = ''
    let previousBlock = null
    for (const node of textNodes(root)) {
      const currentBlock = nearestBlock(this.doc, node)
      if (previousBlock && currentBlock !== previousBlock) text += '\n'
      const start = text.length
      text += node.nodeValue
      entries.push({ node, start, end: text.length })
      previousBlock = currentBlock
    }
    const map = { text, entries }
    const start = offsetForPoint(map, range.startContainer, range.startOffset)
    const end = offsetForPoint(map, range.endContainer, range.endOffset)
    return start >= 0 && end > start ? { map, start, end, range } : null
  }

  adjustedBoundary(endpoint, direction, unit = 'character', boundaryState = undefined) {
    if (!['start', 'end'].includes(endpoint) || ![-1, 1].includes(Number(direction)) || !['character', 'word', 'sentence'].includes(unit)) return null
    const state = boundaryState === undefined ? this.boundaryMap() : boundaryState
    if (!state) return null
    const { map, start, end } = state
    const current = endpoint === 'start' ? start : end
    const step = direction < 0 ? -1 : 1
    let probe = step < 0 ? current - 1 : current
    while (probe >= 0 && probe < map.text.length && /\s/.test(map.text[probe])) probe += step
    if (probe < 0 || probe >= map.text.length) return null
    const bounds = unit === 'sentence' ? sentenceBounds(map.text, probe)
      : unit === 'word' ? wordBounds(map.text, probe) || characterBounds(map.text, probe)
        : characterBounds(map.text, probe)
    if (!bounds) return null
    const next = step < 0 ? bounds.start : bounds.end
    const nextStart = endpoint === 'start' ? next : start
    const nextEnd = endpoint === 'end' ? next : end
    if (nextStart >= nextEnd || next === current) return null
    return rangeFromOffsets(this.doc, map, nextStart, nextEnd)
  }

  adjustBoundary(endpoint, direction, unit) {
    const range = this.adjustedBoundary(endpoint, direction, unit)
    if (!range) return false
    this.trigger = 'boundaryAdjustment'
    return this.applyRange(range)
  }

  extensionState() {
    const state = this.pageAdapter?.state()
    if (!state) return { canExtendNextPage: false, extensionUnavailableReason: 'unsupportedLayout' }
    return state
  }

  async extendPage() {
    if (this.extending || !this.extensionState().canExtendNextPage) return false
    const active = this.getActiveRange()
    if (!active) return false
    const range = active.cloneRange()
    const sessionId = this.sessionId
    const revision = this.revision
    const page = this.pageAdapter.capture()
    this.extending = true
    try {
      const visible = await this.pageAdapter.advance()
      if (sessionId !== this.sessionId || revision !== this.revision || !sameRange(this.getActiveRange(), range) || !visible ||
          visible.endContainer.ownerDocument !== this.doc) {
        await this.pageAdapter.restore(page)
        return false
      }
      if (range.compareBoundaryPoints(this.doc.defaultView.Range.END_TO_END, visible) >= 0) {
        await this.pageAdapter.restore(page)
        return false
      }
      const extended = range.cloneRange()
      extended.setEnd(visible.endContainer, visible.endOffset)
      this.extensionHistory.push({ range, page })
      this.trigger = 'extendPage'
      return this.applyRange(extended)
    } catch (error) {
      await this.pageAdapter.restore(page)
      throw error
    } finally {
      this.extending = false
    }
  }

  async undoExtension() {
    if (this.extending || !this.extensionHistory.length) return false
    const previous = this.extensionHistory[this.extensionHistory.length - 1]
    const page = this.pageAdapter.capture()
    const current = this.getActiveRange()?.cloneRange()
    const sessionId = this.sessionId
    const revision = this.revision
    this.extending = true
    try {
      await this.pageAdapter.restore(previous.page)
      if (sessionId !== this.sessionId || revision !== this.revision || !sameRange(this.getActiveRange(), current)) return false
      this.extensionHistory.pop()
      this.trigger = 'undoExtension'
      return this.applyRange(previous.range)
    } catch (error) {
      await this.pageAdapter.restore(page)
      throw error
    } finally {
      this.extending = false
    }
  }

  async showEnd() {
    if (this.extending || !this.pageAdapter?.showEnd) return false
    const current = this.getActiveRange()?.cloneRange()
    if (!current) return false
    const revision = this.revision
    const sessionId = this.sessionId
    this.extending = true
    try {
      if (!await this.pageAdapter.showEnd(current)) return false
      if (revision !== this.revision || sessionId !== this.sessionId ||
          !sameRange(this.getActiveRange(), current)) return false
      // Even the same range needs a fresh report: its end may now be visible,
      // changing the evidence boundary from unknown to safely covered.
      return this.restoreRange(current)
    } finally {
      this.extending = false
    }
  }

  restoreRange(range) {
    if (!range || range.startContainer.ownerDocument !== this.doc || range.endContainer.ownerDocument !== this.doc) return false
    this.lastReportedSelection = null
    return this.applyRange(range, this.rangeType)
  }

  restoreReportedSelection() {
    const range = this.lastReportedSelection?.range
    if (!range || !range.startContainer.isConnected || !range.endContainer.isConnected) return false
    this.activeRange = range.cloneRange()
    this.doc.__anxActiveRange = this.activeRange
    globalThis.__anxHasActiveSelection = true
    const selection = this.doc.getSelection()
    if (selection && selection.isCollapsed) {
      this.programmatic = true
      try {
        selection.removeAllRanges()
        selection.addRange(range.cloneRange())
      } catch (_) {}
      setTimeout(() => { this.programmatic = false }, 0)
    }
    this.renderVisualOverlay({ showHandles: !this.dragState })
    return true
  }

  snapshot() {
    const range = this.getActiveRange()
    const block = range ? nearestBlock(this.doc, range.startContainer) : null
    const boundaryState = this.boundaryMap()
    return {
      sessionId: this.sessionId,
      revision: this.revision,
      canAdjustStartPrevious: Boolean(this.adjustedBoundary('start', -1, 'character', boundaryState)),
      canAdjustStartNext: Boolean(this.adjustedBoundary('start', 1, 'character', boundaryState)),
      canAdjustEndPrevious: Boolean(this.adjustedBoundary('end', -1, 'character', boundaryState)),
      canAdjustEndNext: Boolean(this.adjustedBoundary('end', 1, 'character', boundaryState)),
      ...this.extensionState(),
      canUndoExtension: this.extensionHistory.length > 0,
      rangeType: this.rangeType,
      trigger: this.trigger,
      canMovePrevious: this.rangeType === 'character'
        ? this.adjacentCharacter(-1, false)
        : this.adjacentSentence(-1, false),
      canMoveNext: this.rangeType === 'character'
        ? this.adjacentCharacter(1, false)
        : this.adjacentSentence(1, false),
      supportsRangeSelection: Boolean(block && buildTextMap(block).entries.length),
    }
  }
}

export const selectionAlgorithms = { characterBounds, wordBounds, sentenceBounds, graphemeSegments }
