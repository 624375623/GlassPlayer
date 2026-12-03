// 进入播放页，跳到弹幕密集位置，输出引擎实际运行数据（供截图对照）
(async () => {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const out = []
  const keep = () => {
    const p = document.querySelector('.player')
    if (p) p.dispatchEvent(new MouseEvent('mousemove', { bubbles: true, clientY: 400 }))
  }

  for (let i = 0; i < 40 && !document.querySelector('.vcard'); i++) await sleep(300)
  const card = document.querySelector('.vcard')
  if (!card) return '没有视频卡片'
  card.click()
  await sleep(9000)
  keep()

  const v = document.querySelector('video')
  if (!v) return '没有 video 元素'
  const dur = v.duration || 0
  out.push(`片长 ${Math.round(dur)}s`)
  // 往中间跳一段，一般那里弹幕最密
  if (dur > 400) v.currentTime = Math.round(dur * 0.35)
  await sleep(7000)
  keep()

  const dm = window.__dm
  if (!dm) return '引擎未挂载'
  keep()
  await sleep(4000)
  const d = dm.debug()
  out.push(`显示区域 ${Math.round(d.area * 100)}% · 轨道 ${d.lanes} 行 · 弹幕总数 ${d.items}`)
  out.push(`当前时间 ${v.currentTime.toFixed(0)}s · 在屏 ${d.active} 条 · 丢弃 ${d.dropped} · 同轨重叠 ${d.overlaps}`)
  out.push('结论: ' + (d.overlaps === 0 ? 'PASS' : 'FAIL'))
  keep()
  return out.join('\n')
})()
