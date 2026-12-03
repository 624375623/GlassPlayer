// 验证：弹幕关着的时候改动「弹幕设置」里的任意一项，弹幕开关会自动打开
(async () => {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const out = []
  const keep = () => {
    const p = document.querySelector('.player')
    if (p) p.dispatchEvent(new MouseEvent('mousemove', { bubbles: true, clientY: 400 }))
  }
  const snap = () => window.gp.invoke('store:snapshot')
  const dmOn = async () => !!(await snap()).settings.danmakuEnabled
  const btnByTitle = (t) => [...document.querySelectorAll('.player button')].find((b) => (b.title || '') === t)
  const toggleBtn = () => [...document.querySelectorAll('.player button')].find((b) => (b.title || '').startsWith('弹幕开关'))
  const isOnClass = () => {
    const b = toggleBtn()
    return !!b && b.classList.contains('on')
  }

  for (let i = 0; i < 40 && !document.querySelector('.vcard'); i++) await sleep(300)
  const card = document.querySelector('.vcard')
  if (!card) return '没有视频卡片'
  card.click()
  await sleep(9000)
  keep()
  setInterval(keep, 700)

  out.push('进片后开关: ' + ((await dmOn()) ? '开' : '关'))

  // 第一步：手动关掉弹幕
  for (let i = 0; i < 6 && (await dmOn()); i++) {
    keep()
    await sleep(400)
    const t = toggleBtn()
    if (t) t.click()
    await sleep(700)
  }
  if (await dmOn()) return '没能把弹幕关掉'
  out.push('手动关闭后: 关 · 按钮高亮 ' + (isOnClass() ? 'on' : 'off'))

  // 打开弹幕设置面板（隐藏态下第一次点击只唤出控制栏，循环点）
  for (let i = 0; i < 6 && !document.querySelector('.bsl'); i++) {
    keep()
    await sleep(400)
    const g = btnByTitle('弹幕设置')
    if (g) g.click()
    await sleep(900)
  }
  if (!document.querySelector('.bsl')) return '弹幕设置面板没打开'
  out.push('面板打开时开关: ' + ((await dmOn()) ? '开' : '关') + '（打开面板本身不算更改，应保持关）')

  const drag = async (label, value) => {
    const row = [...document.querySelectorAll('.bsl')].find((r) => r.querySelector('.bsl-label')?.textContent === label)
    if (!row) return false
    const input = row.querySelector('input[type=range]')
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set
    setter.call(input, String(value))
    input.dispatchEvent(new Event('input', { bubbles: true }))
    input.dispatchEvent(new Event('change', { bubbles: true }))
    keep()
    await sleep(800)
    return true
  }

  // 第二步：关着弹幕拖「不透明度」
  const a1 = await drag('不透明度', 0.45)
  out.push(`拖不透明度（${a1 ? '成功' : '没找到滑条'}）后 → 开关 ${(await dmOn()) ? '开' : '关'} · 按钮高亮 ${isOnClass() ? 'on' : 'off'}`)
  const step1 = (await dmOn()) && isOnClass()

  // 第三步：再关掉，点「显示类型」的顶部
  for (let i = 0; i < 6 && (await dmOn()); i++) {
    keep()
    await sleep(400)
    const t = toggleBtn()
    if (t) t.click()
    await sleep(700)
  }
  const offAgain = !(await dmOn())
  const chip = [...document.querySelectorAll('.dm-chip')].find((c) => c.textContent.trim() === '顶部')
  if (chip) chip.click()
  keep()
  await sleep(800)
  out.push(`再次关闭（${offAgain ? '关成功' : '关失败'}）后点「顶部」chip → 开关 ${(await dmOn()) ? '开' : '关'} · 按钮高亮 ${isOnClass() ? 'on' : 'off'}`)
  const step2 = offAgain && (await dmOn())

  // 第四步：再关掉，拖「时间偏移」
  for (let i = 0; i < 6 && (await dmOn()); i++) {
    keep()
    await sleep(400)
    const t = toggleBtn()
    if (t) t.click()
    await sleep(700)
  }
  const off3 = !(await dmOn())
  const a3 = await drag('时间偏移', 1200)
  out.push(`再次关闭（${off3 ? '关成功' : '关失败'}）后拖时间偏移（${a3 ? '成功' : '没找到'}）→ 开关 ${(await dmOn()) ? '开' : '关'}`)
  const step3 = off3 && (await dmOn())

  // 第五步：开关本身必须还能关掉（不能被强制点亮）
  for (let i = 0; i < 6 && (await dmOn()); i++) {
    keep()
    await sleep(400)
    const t = toggleBtn()
    if (t) t.click()
    await sleep(700)
  }
  const offFinal = !(await dmOn())
  out.push('开关按钮本身仍可关闭: ' + (offFinal ? '可以' : '不行（被强制打开了）'))

  const ok = step1 && step2 && step3 && offFinal
  out.push('结论: ' + (ok ? 'PASS' : 'FAIL'))
  return out.join('\n')
})()
