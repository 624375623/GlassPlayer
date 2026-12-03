import type { DanmakuItem } from '../lib/types'

export type DanmakuConfig = {
  opacity: number
  scale: number
  speed: number
  area: number
  showScroll: boolean
  showTop: boolean
  showBottom: boolean
  bold: boolean
  stroke: boolean
  blockWords: string
  blockRegex: string
  offsetMs: number
}

type Active = {
  text: string
  size?: number
  color: number
  mode: 'scroll' | 'top' | 'bottom'
  born: number
  duration: number
  y: number
  width: number
  x: number
}

const BASE_DURATION = 9000

export class DanmakuEngine {
  private canvas: HTMLCanvasElement
  private ctx: CanvasRenderingContext2D
  private items: DanmakuItem[] = []
  private active: Active[] = []
  private cursor = 0
  private lastTime = 0
  private cfg: DanmakuConfig
  private dpr = 1
  /**
   * flowLanes 是三种弹幕共用的一张轨道时间表。
   * 滚动与顶部弹幕的 y 从显示区域顶部往下排（idx * lineHeight），底部弹幕优先抢最靠下的行，
   * 但 y 同样按 idx 计算 —— 分表的话显示区域一小，顶部/底部就会和滚动弹幕叠在同一行。
   */
  private flowLanes: number[] = []
  /** 每行最后一条滚动弹幕彻底飘出画面的时间：顶部/底部这种静态居中的弹幕要等它走了才能占这行 */
  private laneTail: number[] = []
  /** 滚动弹幕上一次落到的行，用于轮转，避免稀疏时全挤在第一行 */
  private flowCursor = 0
  /** 轨道全忙被丢弃的条数，仅供调试探针读取 */
  dropped = 0
  private fontFamily = '"Microsoft YaHei UI","PingFang SC",system-ui,sans-serif'
  enabled = true

  constructor(canvas: HTMLCanvasElement, cfg: DanmakuConfig) {
    this.canvas = canvas
    this.ctx = canvas.getContext('2d')!
    this.cfg = cfg
    this.resize()
  }

  setConfig(cfg: DanmakuConfig) {
    const relayout =
      Math.abs((cfg.area || 0) - (this.cfg.area || 0)) > 0.001 ||
      Math.abs((cfg.scale || 0) - (this.cfg.scale || 0)) > 0.001
    this.cfg = cfg
    // 显示区域或字号变了，轨道行数与行高就变了，正在飞的那些会跑到区域外，
    // 这里做一次「软重置」：清掉在屏弹幕与轨道占用，但不回退 cursor，避免从头重播。
    if (relayout) {
      this.active = []
      this.flowCursor = 0
      this.clearLanes()
    }
  }

  setItems(items: DanmakuItem[]) {
    const words = this.cfg.blockWords
      .split(/[,，、\s]+/)
      .map((w) => w.trim())
      .filter(Boolean)
    let regexes: RegExp[] = []
    try {
      regexes = this.cfg.blockRegex
        .split('\n')
        .map((r) => r.trim())
        .filter(Boolean)
        .map((r) => new RegExp(r, 'i'))
    } catch (_) {
      regexes = []
    }
    const filtered = items.filter((it) => {
      if (!it.text) return false
      if (it.mode === 'scroll' && !this.cfg.showScroll) return false
      if (it.mode === 'top' && !this.cfg.showTop) return false
      if (it.mode === 'bottom' && !this.cfg.showBottom) return false
      if (words.some((w) => it.text.includes(w))) return false
      if (regexes.some((r) => r.test(it.text))) return false
      return true
    })
    this.items = filtered.sort((a, b) => a.time - b.time)
    this.reset()
  }

  reset() {
    this.active = []
    this.cursor = 0
    this.lastTime = 0
    this.dropped = 0
    this.flowCursor = 0
    this.clearLanes()
  }

  private clearLanes() {
    this.flowLanes = []
    this.laneTail = []
  }

  resize() {
    const rect = this.canvas.getBoundingClientRect()
    this.dpr = Math.min(window.devicePixelRatio || 1, 2)
    this.canvas.width = Math.max(1, Math.floor(rect.width * this.dpr))
    this.canvas.height = Math.max(1, Math.floor(rect.height * this.dpr))
    this.ctx.setTransform(this.dpr, 0, 0, this.dpr, 0, 0)
    this.active = []
    this.clearLanes()
  }

  private fontSize() {
    return Math.round(22 * this.cfg.scale)
  }

  private lineHeight() {
    return Math.round(this.fontSize() * 1.55)
  }

  private laneCount() {
    const h = this.canvas.height / this.dpr
    const usable = h * Math.min(1, Math.max(0.1, this.cfg.area))
    return Math.max(1, Math.floor(usable / this.lineHeight()))
  }

  /**
   * 给一条弹幕分配轨道，返回 -1 表示当前没有可用轨道、这条直接不显示。
   *
   * 显示区域调小以后轨道会跟着变少（area=10% 时通常只剩 2 行），
   * 如果还像以前那样「轨道全满就挑最早空闲的硬塞」，同一条轨道上会同时压着好几条
   * 弹幕互相追尾，看起来就是糊成一团。这里改成满载即丢弃，弹幕密度自然跟着显示
   * 区域一起降下来。
   *
   * start 是这条弹幕真正开始移动的时间（可能比 now 稍晚，因为会提前 60ms 预生成），
   * 占轨必须按 start 算，否则下一条会被提前放进来造成十几像素的追尾。
   */
  private pickLane(kind: 'scroll' | 'top' | 'bottom', start: number, width: number, duration: number): number {
    const lanes = this.laneCount()
    // 三种弹幕共用一张轨道表：显示区域被压小后行数本来就不多，
    // 再各用各的表，顶部/底部弹幕就会和滚动弹幕叠在同一行上。
    const store = this.flowLanes
    while (store.length < lanes) {
      store.push(0)
      this.laneTail.push(0)
    }
    if (store.length > lanes) {
      store.length = lanes
      this.laneTail.length = lanes
    }

    // 滚动弹幕：等这条的尾巴完全进入画面后再放下一条，避免同轨追尾
    const hold = kind === 'scroll' ? (width / this.pxPerSec(duration)) * 1000 + 320 : duration

    // 搜索顺序：滚动弹幕轮转（从上一条的下一行开始），顶部从上往下、底部从下往上，
    // 这样轨道稀疏时也不会全堆在同一行。
    const order: number[] = []
    if (kind === 'scroll') {
      for (let k = 0; k < lanes; k += 1) order.push((this.flowCursor + k) % lanes)
    } else if (kind === 'bottom') {
      for (let i = lanes - 1; i >= 0; i -= 1) order.push(i)
    } else {
      for (let i = 0; i < lanes; i += 1) order.push(i)
    }

    for (const i of order) {
      // 静态居中的顶部/底部弹幕占满整行，必须等同行的滚动弹幕彻底飘走（或已过静置期）才能放
      const freeAt = kind === 'scroll' ? store[i] : Math.max(store[i], this.laneTail[i] || 0)
      if (start >= freeAt) {
        store[i] = start + hold
        if (kind === 'scroll') {
          // 1.15 是弹幕宽度造成的溢出余量：duration 时刻左边缘已到 -200，宽弹幕还要再飘一会儿
          this.laneTail[i] = Math.max(this.laneTail[i] || 0, start + duration * 1.15)
          this.flowCursor = (i + 1) % lanes
        }
        return i
      }
    }
    return -1
  }

  private pxPerSec(duration: number) {
    return (this.canvas.width / this.dpr + 200) / (duration / 1000)
  }

  tick(rawTime: number, paused = false) {
    const ctx = this.ctx
    const w = this.canvas.width / this.dpr
    const h = this.canvas.height / this.dpr
    ctx.clearRect(0, 0, w, h)
    if (!this.enabled) return

    const time = rawTime + (this.cfg.offsetMs || 0)
    if (time < this.lastTime - 400) {
      this.active = []
      this.clearLanes()
      this.cursor = this.seekIndex(time)
    }
    this.lastTime = time

    // 生成新弹幕
    const horizon = time + 60
    while (this.cursor < this.items.length && this.items[this.cursor].time <= horizon) {
      const item = this.items[this.cursor]
      this.cursor += 1
      if (item.time < time - 1200) continue
      this.spawn(item, time, w)
    }

    const size = this.fontSize()
    ctx.font = `${this.cfg.bold ? '700' : '500'} ${size}px ${this.fontFamily}`
    ctx.textBaseline = 'top'
    ctx.globalAlpha = this.cfg.opacity

    const alive: Active[] = []
    for (const a of this.active) {
      const elapsed = time - a.born
      if (elapsed < 0) {
        alive.push(a)
        continue
      }
      let x = a.x
      const y = a.y
      if (a.mode === 'scroll') {
        x = w - (elapsed / 1000) * this.pxPerSec(a.duration)
        if (x + a.width < 0) continue
      } else {
        if (elapsed > a.duration) continue
      }
      const color = `#${a.color.toString(16).padStart(6, '0')}`
      if (this.cfg.stroke) {
        ctx.lineWidth = Math.max(2, size / 8)
        ctx.strokeStyle = 'rgba(0,0,0,0.72)'
        ctx.lineJoin = 'round'
        ctx.strokeText(a.text, x, y)
      }
      ctx.fillStyle = color
      ctx.fillText(a.text, x, y)
      alive.push({ ...a, x })
    }
    this.active = alive
    void paused
  }

  debug() {
    const lanes = this.laneCount()
    // 逐行统计在屏弹幕，用来判断有没有同轨追尾
    const rows: Record<number, { text: string; left: number; right: number }[]> = {}
    for (const a of this.active) {
      const row = Math.round((a.y - 4) / this.lineHeight())
      ;(rows[row] ||= []).push({ text: a.text, left: Math.round(a.x), right: Math.round(a.x + a.width) })
    }
    let overlaps = 0
    for (const list of Object.values(rows)) {
      list.sort((p, q) => p.left - q.left)
      for (let i = 1; i < list.length; i += 1) {
        if (list[i].left < list[i - 1].right) overlaps += 1
      }
    }
    return {
      items: this.items.length,
      active: this.active.length,
      dropped: this.dropped,
      lanes,
      area: this.cfg.area,
      overlaps,
      cursor: this.cursor,
      size: [this.canvas.width, this.canvas.height],
      sample: this.active.slice(0, 5).map((a) => ({ x: Math.round(a.x), y: Math.round(a.y), c: a.color, t: a.text })),
    }
  }

  private seekIndex(time: number) {
    let lo = 0
    let hi = this.items.length - 1
    while (lo <= hi) {
      const mid = (lo + hi) >> 1
      if (this.items[mid].time < time) lo = mid + 1
      else hi = mid - 1
    }
    return lo
  }

  private spawn(item: DanmakuItem, now: number, width: number) {
    const ctx = this.ctx
    const size = Math.round(this.fontSize() * (item.scale && item.scale > 0.7 && item.scale < 2 ? item.scale : 1))
    ctx.font = `${this.cfg.bold ? '700' : '500'} ${size}px ${this.fontFamily}`
    const textWidth = ctx.measureText(item.text).width
    const lane = this.lineHeight()
    const duration = BASE_DURATION / Math.max(0.4, this.cfg.speed)
    // 提前 60ms 预生成的弹幕，真正开始移动的时间是 item.time，占轨要按这个算
    const start = Math.max(now, item.time)

    if (item.mode === 'scroll') {
      const laneIdx = this.pickLane('scroll', start, textWidth, duration)
      if (laneIdx < 0) {
        this.dropped += 1
        return
      }
      this.active.push({
        text: item.text,
        color: item.color,
        mode: 'scroll',
        born: start,
        duration,
        y: laneIdx * lane + 4,
        width: textWidth,
        x: width,
      })
      return
    }
    const idx = this.pickLane(item.mode, start, textWidth, 4200)
    if (idx < 0) {
      this.dropped += 1
      return
    }
    this.active.push({
      text: item.text,
      color: item.color,
      mode: item.mode,
      born: start,
      duration: 4200,
      // 顶部与底部弹幕现在都落在显示区域内的行上（底部优先抢最靠下的行），
      // 不再贴画面底边，这样显示区域调小后也不会和滚动弹幕压在同一行。
      y: idx * lane + 4,
      width: textWidth,
      x: Math.max(0, (width - textWidth) / 2),
    })
  }
}
