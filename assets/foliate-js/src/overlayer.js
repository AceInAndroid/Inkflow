const createSVGElement = tag =>
    document.createElementNS('http://www.w3.org/2000/svg', tag)

export class Overlayer {
    #svg = createSVGElement('svg')
    #map = new Map()
    #doc = null
    constructor(doc) {
        this.#doc = doc
        Object.assign(this.#svg.style, {
            position: 'absolute', top: '0', left: '0',
            width: '100%', height: '100%',
            pointerEvents: 'none',
        })
    }
    get element() {
        return this.#svg
    }
    get #zoom() {
        // Safari does not zoom the client rects, while Chrome, Edge and Firefox does
        if (/^((?!chrome|android).)*AppleWebKit/i.test(navigator.userAgent) && !window.chrome) {
            return window.getComputedStyle(this.#doc.body).zoom || 1.0
        }
        return 1.0
    }
    #splitRangeByParagraph(range) {
        const ancestor = range.commonAncestorContainer
        const paragraphs = Array.from(ancestor.querySelectorAll?.('p, h1, h2, h3, h4') || [])

        const splitRanges = []
        paragraphs.forEach((p) => {
            const pRange = document.createRange()
            if (range.intersectsNode(p)) {
                pRange.selectNodeContents(p)
                if (pRange.compareBoundaryPoints(Range.START_TO_START, range) < 0) {
                    pRange.setStart(range.startContainer, range.startOffset)
                }
                if (pRange.compareBoundaryPoints(Range.END_TO_END, range) > 0) {
                    pRange.setEnd(range.endContainer, range.endOffset)
                }
                splitRanges.push(pRange)
            }
        })
        return splitRanges.length === 0 ? [range] : splitRanges
    }
    add(key, range, draw, options) {
        if (this.#map.has(key)) this.remove(key)
        if (typeof range === 'function') range = range(this.#svg.getRootNode())
        const zoom = this.#zoom
        let rects = []
        this.#splitRangeByParagraph(range).forEach((pRange) => {
            const pRects = Array.from(pRange.getClientRects()).map(rect => ({
                left: rect.left * zoom,
                top: rect.top * zoom,
                right: rect.right * zoom,
                bottom: rect.bottom * zoom,
                width: rect.width * zoom,
                height: rect.height * zoom,
            }))
            rects = rects.concat(pRects)
        })
        const element = draw(rects, options)
        this.#svg.append(element)
        this.#map.set(key, { range, draw, options, element, rects })
    }
    remove(key) {
        if (!this.#map.has(key)) return
        this.#svg.removeChild(this.#map.get(key).element)
        this.#map.delete(key)
    }
    redraw() {
        for (const obj of this.#map.values()) {
            const { range, draw, options, element } = obj
            this.#svg.removeChild(element)
            const zoom = this.#zoom
            let rects = []
            this.#splitRangeByParagraph(range).forEach((pRange) => {
                const pRects = Array.from(pRange.getClientRects()).map(rect => ({
                    left: rect.left * zoom,
                    top: rect.top * zoom,
                    right: rect.right * zoom,
                    bottom: rect.bottom * zoom,
                    width: rect.width * zoom,
                    height: rect.height * zoom,
                }))
                rects = rects.concat(pRects)
            })
            const el = draw(rects, options)
            this.#svg.append(el)
            obj.element = el
            obj.rects = rects
        }
    }
    hitTest({ x, y }, { includeLine = false, accept } = {}) {
        const arr = Array.from(this.#map.entries())
        let strokeHit
        // loop in reverse to hit more recently added items first
        for (let i = arr.length - 1; i >= 0; i--) {
            const [key, obj] = arr[i]
            if (accept && !accept(key)) continue
            const isLine = includeLine && [Overlayer.underline,
                Overlayer.dashedUnderline, Overlayer.squiggly].includes(obj.draw)
            const vertical = obj.options?.writingMode?.startsWith('vertical-')
            const width = obj.options?.width ?? 2
            const padding = obj.options?.padding ?? (obj.draw === Overlayer.squiggly ? 0 : 1)
            const reach = padding + (obj.draw === Overlayer.squiggly ? 1.5 : .5) * width + 1
            for (const rect of obj.rects) {
                const { left, top, right, bottom } = rect
                if (right <= left || bottom <= top || y < top || x < left) continue
                if (y < bottom && x < right) return [key, obj.range, rect]
                if (!strokeHit && isLine && (vertical ? y < bottom && x <= right + reach
                    : x < right && y <= bottom + reach)) strokeHit = [key, obj.range, rect]
            }
        }
        return strokeHit ?? []
    }
    // Unknown synchronized underline variants retain their identity while
    // remaining readable as a plain underline on this client.
    static annotation(type, note) {
        if (type === 'highlight') return Overlayer.highlight
        if (type === 'underline.dashed' ||
            (type === 'underline' && note === 'reading-difficulty')) return Overlayer.dashedUnderline
        if (type === 'underline.wavy' || type === 'squiggly') return Overlayer.squiggly
        if (type === 'underline' || (typeof type === 'string' && type.startsWith('underline.')))
            return Overlayer.underline
        return null
    }
    static underline(rects, options = {}) {
        const { color = 'red', width: strokeWidth = 2, padding = 0, writingMode } = options
        const g = createSVGElement('g')
        g.setAttribute('fill', color)
        if (writingMode === 'vertical-rl' || writingMode === 'vertical-lr')
            for (const { right, top, height } of rects) {
                const el = createSVGElement('rect')
                el.setAttribute('x', right - strokeWidth / 2 + padding)
                el.setAttribute('y', top)
                el.setAttribute('height', height)
                el.setAttribute('width', strokeWidth)
                g.append(el)
            }
        else for (const { left, bottom, width } of rects) {
            const el = createSVGElement('rect')
            el.setAttribute('x', left)
            el.setAttribute('y', bottom - strokeWidth / 2 + padding)
            el.setAttribute('height', strokeWidth)
            el.setAttribute('width', width)
            g.append(el)
        }
        return g
    }
    static dashedUnderline(rects, options = {}) {
        const { color = 'black', width: strokeWidth = 2, padding = 1, writingMode } = options
        const g = createSVGElement('g')
        g.setAttribute('fill', 'none')
        g.setAttribute('stroke', color)
        g.setAttribute('stroke-width', strokeWidth)
        g.setAttribute('stroke-dasharray', `${2 * strokeWidth} ${1.5 * strokeWidth}`)
        if (writingMode === 'vertical-rl' || writingMode === 'vertical-lr')
            for (const { right, top, bottom } of rects) {
                const el = createSVGElement('line')
                el.setAttribute('x1', right + padding)
                el.setAttribute('x2', right + padding)
                el.setAttribute('y1', top)
                el.setAttribute('y2', bottom)
                g.append(el)
            }
        else for (const { left, right, bottom } of rects) {
            const el = createSVGElement('line')
            el.setAttribute('x1', left)
            el.setAttribute('x2', right)
            el.setAttribute('y1', bottom + padding)
            el.setAttribute('y2', bottom + padding)
            g.append(el)
        }
        return g
    }
    static strikethrough(rects, options = {}) {
        const { color = 'red', width: strokeWidth = 2, writingMode } = options
        const g = createSVGElement('g')
        g.setAttribute('fill', color)
        if (writingMode === 'vertical-rl' || writingMode === 'vertical-lr')
            for (const { right, left, top, height } of rects) {
                const el = createSVGElement('rect')
                el.setAttribute('x', (right + left) / 2)
                el.setAttribute('y', top)
                el.setAttribute('height', height)
                el.setAttribute('width', strokeWidth)
                g.append(el)
            }
        else for (const { left, top, bottom, width } of rects) {
            const el = createSVGElement('rect')
            el.setAttribute('x', left)
            el.setAttribute('y', (top + bottom) / 2)
            el.setAttribute('height', strokeWidth)
            el.setAttribute('width', width)
            g.append(el)
        }
        return g
    }
    static squiggly(rects, options = {}) {
        const { color = 'red', width: strokeWidth = 2, padding = 0, writingMode } = options
        const g = createSVGElement('g')
        g.setAttribute('fill', 'none')
        g.setAttribute('stroke', color)
        g.setAttribute('stroke-width', strokeWidth)
        const halfWave = Math.max(3, strokeWidth * 2)
        const wave = (length, start, baseline, vertical) => {
            const n = Math.max(1, Math.ceil(length / halfWave))
            const step = length / n
            let path = vertical ? `M${baseline} ${start}` : `M${start} ${baseline}`
            for (let i = 0; i < n; i++) {
                const control = baseline + (i % 2 ? -2 : 2) * strokeWidth
                const middle = start + step * (i + .5)
                const end = start + step * (i + 1)
                path += vertical ? `Q${control} ${middle} ${baseline} ${end}`
                    : `Q${middle} ${control} ${end} ${baseline}`
            }
            return path
        }
        if (writingMode === 'vertical-rl' || writingMode === 'vertical-lr')
            for (const { right, top, height } of rects) {
                const el = createSVGElement('path')
                el.setAttribute('d', wave(height, top, right + padding, true))
                g.append(el)
            }
        else for (const { left, bottom, width } of rects) {
            const el = createSVGElement('path')
            el.setAttribute('d', wave(width, left, bottom + padding, false))
            g.append(el)
        }
        return g
    }
    static highlight(rects, options = {}) {
        const { color = 'red', padding = 0 } = options
        const g = createSVGElement('g')
        g.setAttribute('fill', color)
        g.style.opacity = 'var(--overlayer-highlight-opacity, .3)'
        g.style.mixBlendMode = 'var(--overlayer-highlight-blend-mode, normal)'
        for (const { left, top, height, width } of rects) {
            const el = createSVGElement('rect')
            el.setAttribute('x', left - padding)
            el.setAttribute('y', top - padding)
            el.setAttribute('height', height + padding * 2)
            el.setAttribute('width', width + padding * 2)
            g.append(el)
        }
        return g
    }
    static ttsSentence(rects, options = {}) {
        const {
            color = '#2F6FED',
            style = 'background',
            eInkMode = false,
            isDark = false,
            writingMode,
        } = options
        const g = createSVGElement('g')
        if (!rects || rects.length === 0) return g

        if (eInkMode) {
            // Crisp monochrome print underline + whisper tint for E-INK clarity.
            const tint = createSVGElement('g')
            tint.setAttribute('fill', '#000000')
            tint.style.opacity = '0.07'
            for (const { left, top, height, width } of rects) {
                if (width <= 0 || height <= 0) continue
                const el = createSVGElement('rect')
                el.setAttribute('x', left)
                el.setAttribute('y', top)
                el.setAttribute('width', width)
                el.setAttribute('height', height)
                tint.append(el)
            }
            g.append(tint)

            const rules = createSVGElement('g')
            rules.setAttribute('fill', '#000000')
            const isVertical = writingMode === 'vertical-rl' || writingMode === 'vertical-lr'
            for (const { left, top, right, bottom, width, height } of rects) {
                if (width <= 0 || height <= 0) continue
                const el = createSVGElement('rect')
                if (isVertical) {
                    el.setAttribute('x', right + 1)
                    el.setAttribute('y', top)
                    el.setAttribute('width', '1.8')
                    el.setAttribute('height', height)
                } else {
                    el.setAttribute('x', left)
                    el.setAttribute('y', bottom + 0.5)
                    el.setAttribute('width', width)
                    el.setAttribute('height', '1.8')
                }
                rules.append(el)
            }
            g.append(rules)
            return g
        }

        if (style === 'underline') {
            const rules = createSVGElement('g')
            rules.setAttribute('fill', color)
            rules.style.opacity = isDark ? '0.9' : '0.85'
            const isVertical = writingMode === 'vertical-rl' || writingMode === 'vertical-lr'
            for (const { left, top, right, bottom, width, height } of rects) {
                if (width <= 0 || height <= 0) continue
                const el = createSVGElement('rect')
                if (isVertical) {
                    el.setAttribute('x', right + 1)
                    el.setAttribute('y', top)
                    el.setAttribute('width', '2.2')
                    el.setAttribute('height', height)
                    el.setAttribute('rx', '1')
                } else {
                    el.setAttribute('x', left)
                    el.setAttribute('y', bottom + 0.5)
                    el.setAttribute('width', width)
                    el.setAttribute('height', '2.2')
                    el.setAttribute('rx', '1')
                }
                rules.append(el)
            }
            g.append(rules)
            return g
        }

        const fills = createSVGElement('g')
        fills.setAttribute('fill', color)
        fills.style.opacity = isDark ? '0.24' : '0.16'
        for (const { left, top, height, width } of rects) {
            if (width <= 0 || height <= 0) continue
            const el = createSVGElement('rect')
            el.setAttribute('x', left - 2)
            el.setAttribute('y', top - 1)
            el.setAttribute('width', width + 4)
            el.setAttribute('height', height + 2)
            el.setAttribute('rx', '4')
            el.setAttribute('ry', '4')
            fills.append(el)
        }
        g.append(fills)
        return g
    }
    static ttsWord(rects, options = {}) {
        const { color = '#2F6FED', eInkMode = false, isDark = false } = options
        const g = createSVGElement('g')
        if (eInkMode || !rects || rects.length === 0) return g
        const fills = createSVGElement('g')
        fills.setAttribute('fill', color)
        fills.style.opacity = isDark ? '0.42' : '0.32'
        for (const { left, top, height, width } of rects) {
            if (width <= 0 || height <= 0) continue
            const el = createSVGElement('rect')
            el.setAttribute('x', left - 1.5)
            el.setAttribute('y', top - 1)
            el.setAttribute('width', width + 3)
            el.setAttribute('height', height + 2)
            el.setAttribute('rx', '4')
            el.setAttribute('ry', '4')
            fills.append(el)
        }
        g.append(fills)
        return g
    }
    static outline(rects, options = {}) {
        const { color = 'red', width: strokeWidth = 3, padding = 0, radius = 3 } = options
        const g = createSVGElement('g')
        g.setAttribute('fill', 'none')
        g.setAttribute('stroke', color)
        g.setAttribute('stroke-width', strokeWidth)
        for (const { left, top, height, width } of rects) {
            const el = createSVGElement('rect')
            el.setAttribute('x', left - padding)
            el.setAttribute('y', top - padding)
            el.setAttribute('height', height + padding * 2)
            el.setAttribute('width', width + padding * 2)
            el.setAttribute('rx', radius)
            g.append(el)
        }
        return g
    }
    // make an exact copy of an image in the overlay
    // one can then apply filters to the entire element, without affecting them;
    // it's a bit silly and probably better to just invert images twice
    // (though the color will be off in that case if you do heu-rotate)
    static copyImage([rect], options = {}) {
        const { src } = options
        const image = createSVGElement('image')
        const { left, top, height, width } = rect
        image.setAttribute('href', src)
        image.setAttribute('x', left)
        image.setAttribute('y', top)
        image.setAttribute('height', height)
        image.setAttribute('width', width)
        return image
    }
}
