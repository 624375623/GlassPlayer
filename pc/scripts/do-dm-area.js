// 验证「显示区域」10%~100%、步进 10%、显示值为整数百分比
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
  await sleep(7000)
  setInterval(keep, 800)
  keep()

  // 隐藏态下第一次点击只会唤出控件栏，循环点到面板真的出来
  for (let i = 0; i < 6 && !document.querySelector('.bsl'); i++) {
    keep()
    await sleep(400)
    const gear = [...document.querySelectorAll('.player button')].find((b) => b.title === '弹幕设置')
    if (gear) gear.click()
    await sleep(900)
  }
  if (!document.querySelector('.bsl')) return '弹幕设置面板没打开'
  keep()

  const row = [...document.querySelectorAll('.bsl')].find((r) => r.querySelector('.bsl-label')?.textContent === '显示区域')
  if (!row) return '面板里没有显示区域滑条'
  const input = row.querySelector('input[type=range]')
  const val = row.querySelector('.bsl-val')

  out.push(`量程: min=${input.min} max=${input.max} step=${input.step}`)

  const setVal = async (v) => {
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set
    setter.call(input, String(v))
    input.dispatchEvent(new Event('input', { bubbles: true }))
    input.dispatchEvent(new Event('change', { bubbles: true }))
    keep()
    await sleep(600)
    const saved = (await window.gp.invoke('store:snapshot')).settings.danmakuArea
    return { shown: val.textContent.trim(), saved }
  }

  const results = []
  out.push('— 逐档设置 —')
  for (const v of [0.1, 0.2, 0.3, 0.5, 0.7, 1]) {
    const r = await setVal(v)
    results.push(r)
    out.push(`  拖到 ${Math.round(v * 100)}% → 显示 ${r.shown} · 落盘 ${r.saved}`)
  }

  // 中间值不会出现在 10% 网格上，浏览器应自动吸附到最近一档
  const snap = await setVal(0.35)
  out.push(`  拖到 35%（非网格）→ 显示 ${snap.shown} · 落盘 ${snap.saved}`)

  const pcts = results.map((r) => Number((r.shown.match(/(\d+)%/) || [])[1]))
  const allInt = pcts.every((p) => Number.isFinite(p) && p % 10 === 0)
  const expect = [10, 20, 30, 50, 70, 100]
  const exact = pcts.every((p, i) => p === expect[i])
  const savedOk = results.every((r, i) => Math.abs(r.saved - expect[i] / 100) < 1e-6)
  const snapOk = snap.shown === '40%' || snap.shown === '30%'

  out.push(`显示为 10 的整数倍: ${allInt ? '✓' : '✗'} (${pcts.join(', ')})`)
  out.push(`每档对应正确: ${exact ? '✓' : '✗'}`)
  out.push(`落盘值正确: ${savedOk ? '✓' : '✗'}`)
  out.push(`非网格值吸附: ${snapOk ? '✓' : '✗'}`)

  const ok =
    Number(input.min) === 0.1 &&
    Number(input.max) === 1 &&
    Number(input.step) === 0.1 &&
    allInt &&
    exact &&
    savedOk &&
    snapOk
  out.push('结论: ' + (ok ? 'PASS' : 'FAIL'))
  return out.join('\n')
})()
