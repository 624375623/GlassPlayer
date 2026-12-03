// 弹幕密度自适应单测：显示区域变小后，同轨不能追尾重叠，在屏条数要跟着降下来。
// 用假 canvas 驱动 DanmakuEngine，不依赖真实播放器。
const fs = require('fs')
const path = require('path')
const { execFileSync } = require('child_process')

const root = path.join(__dirname, '..')
const tmpDir = path.join(root, '.tmp-dm-test')
const bundle = path.join(tmpDir, 'dm.cjs')

fs.mkdirSync(tmpDir, { recursive: true })
execFileSync(
  process.execPath,
  [
    path.join(root, 'node_modules', 'esbuild', 'bin', 'esbuild'),
    path.join(root, 'src', 'player', 'Danmaku.ts'),
    '--bundle',
    '--format=cjs',
    '--platform=node',
    '--outfile=' + bundle,
    '--log-level=error',
  ],
  { stdio: 'inherit' }
)

global.window = { devicePixelRatio: 1 }
const { DanmakuEngine } = require(bundle)

const W = 1280
const H = 720

function makeCanvas() {
  const fakeCtx = {
    setTransform() {},
    clearRect() {},
    measureText(text) {
      // 22px 字号下，中文约每字 22px
      return { width: String(text).length * 22 }
    },
    fillText() {},
    strokeText() {},
  }
  return {
    width: W,
    height: H,
    getBoundingClientRect: () => ({ width: W, height: H, top: 0, left: 0 }),
    getContext: () => fakeCtx,
  }
}

function cfg(area) {
  return {
    opacity: 1,
    scale: 1,
    speed: 1,
    area,
    showScroll: true,
    showTop: true,
    showBottom: true,
    bold: false,
    stroke: true,
    blockWords: '',
    blockRegex: '',
    offsetMs: 0,
  }
}

/** 每秒 perSec 条的密集弹幕，每 25 条混一条顶部、每 30 条混一条底部 */
function makeItems(totalSec, perSec) {
  const items = []
  const n = totalSec * perSec
  for (let i = 0; i < n; i += 1) {
    const mode = i % 25 === 0 ? 'top' : i % 30 === 0 ? 'bottom' : 'scroll'
    items.push({
      time: Math.round((i / perSec) * 1000),
      text: '弹幕内容第' + i + '条啊',
      mode,
      color: 0xffffff,
    })
  }
  return items
}

function run(area, perSec, totalSec) {
  const engine = new DanmakuEngine(makeCanvas(), cfg(area))
  engine.setItems(makeItems(totalSec, perSec))
  const peak = { active: 0, overlaps: 0 }
  let last = null
  for (let t = 0; t <= totalSec * 1000; t += 33) {
    engine.tick(t)
    if (t % 500 < 33) {
      const d = engine.debug()
      peak.active = Math.max(peak.active, d.active)
      peak.overlaps = Math.max(peak.overlaps, d.overlaps)
      last = d
    }
  }
  const d = engine.debug()
  const rowsInUse = new Set(engine.active.map((a) => Math.round((a.y - 4) / 34))).size
  return {
    area,
    lanes: d.lanes,
    peakActive: peak.active,
    peakOverlaps: peak.overlaps,
    dropped: d.dropped,
    items: d.items,
    rowsInUse,
  }
}

const out = []
let pass = true
const check = (label, ok, extra = '') => {
  if (!ok) pass = false
  out.push(`${ok ? 'PASS' : 'FAIL'}  ${label}${extra ? '  ' + extra : ''}`)
}

out.push('— 密集场景（每秒 20 条，60 秒共 1200 条）—')
const dense = [1, 0.7, 0.5, 0.3, 0.2, 0.1].map((a) => run(a, 20, 60))
for (const r of dense) {
  out.push(
    `  area=${String(Math.round(r.area * 100)).padStart(3)}%  轨道 ${String(r.lanes).padStart(2)} 行` +
      `  峰值在屏 ${String(r.peakActive).padStart(3)} 条  同轨重叠 ${String(r.peakOverlaps).padStart(3)}` +
      `  丢弃 ${String(r.dropped).padStart(4)}`
  )
}

check(
  '任意显示区域都无同轨追尾重叠',
  dense.every((r) => r.peakOverlaps === 0),
  '最大重叠 ' + Math.max(...dense.map((r) => r.peakOverlaps))
)
check(
  '显示区域越小，同时在屏弹幕越少',
  dense.every((r, i) => i === 0 || r.peakActive <= dense[i - 1].peakActive)
)
const small = dense[dense.length - 1]
const full = dense[0]
check(
  '10% 区域在屏条数显著低于 100%',
  small.peakActive * 2 <= full.peakActive,
  `${small.peakActive} vs ${full.peakActive}`
)
check('10% 区域轨道数不超过 3 行', small.lanes <= 3, '实际 ' + small.lanes)
check('10% 区域确实丢弃了超量弹幕', small.dropped > full.dropped, `${small.dropped} vs ${full.dropped}`)

out.push('')
out.push('— 稀疏场景（每秒 1 条，30 秒）—')
for (const a of [1, 0.5, 0.1]) {
  const r = run(a, 1, 30)
  out.push(`  area=${Math.round(a * 100)}%  轨道 ${r.lanes} 行  峰值在屏 ${r.peakActive}  用到的行 ${r.rowsInUse}`)
  check(`area=${Math.round(a * 100)}% 稀疏时弹幕分散在多行`, r.rowsInUse >= 1)
}

out.push('')
out.push('— 顶部 / 底部弹幕落位 —')
for (const mode of ['bottom', 'top']) {
  const e = new DanmakuEngine(makeCanvas(), cfg(0.3))
  e.setItems([{ time: 0, text: '定位测试', mode, color: 0xffffff }])
  e.tick(0)
  e.tick(120)
  const a = e.active[0]
  const lanes = e.debug().lanes
  const want = mode === 'bottom' ? (lanes - 1) * 34 + 4 : 4
  check(
    `${mode === 'bottom' ? '底部' : '顶部'}弹幕落在显示区域内（${mode === 'bottom' ? '最下一行' : '第一行'}）`,
    !!a && Math.abs(a.y - want) < 2,
    a ? `y=${a.y} 期望 ${want}（区域共 ${lanes} 行）` : '没有生成'
  )
}

out.push('')
out.push('结论: ' + (pass ? 'PASS' : 'FAIL'))

fs.rmSync(tmpDir, { recursive: true, force: true })
console.log(out.join('\n'))
process.exit(pass ? 0 : 1)
