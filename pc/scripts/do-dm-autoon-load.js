// 验证：弹幕关着的时候，在弹幕面板的搜索页加载弹幕，开关会自动打开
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
  const isOnClass = () => !!toggleBtn()?.classList.contains('on')
  const setVal = (el, v) => {
    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
    setter.call(el, v)
    el.dispatchEvent(new Event('input', { bubbles: true }))
  }

  for (let i = 0; i < 40 && !document.querySelector('.vcard'); i++) await sleep(300)
  const card = document.querySelector('.vcard')
  if (!card) return '没有视频卡片'
  card.click()
  await sleep(9000)
  keep()
  setInterval(keep, 700)

  // 关掉弹幕
  for (let i = 0; i < 6 && (await dmOn()); i++) {
    keep()
    await sleep(400)
    const t = toggleBtn()
    if (t) t.click()
    await sleep(700)
  }
  if (await dmOn()) return '没能把弹幕关掉'
  out.push('加载前开关: 关')

  // 打开弹幕面板·搜索页
  for (let i = 0; i < 6 && !document.querySelector('.ppanel input'); i++) {
    keep()
    await sleep(400)
    const b = btnByTitle('搜索弹幕')
    if (b) b.click()
    await sleep(900)
  }
  const input = document.querySelector('.ppanel input')
  if (!input) return '弹幕面板没打开'
  setVal(input, '三国')
  await sleep(300)
  const searchBtn = [...document.querySelectorAll('.ppanel button.btn')].find((b) => b.textContent.trim() === '搜索')
  if (!searchBtn) return '找不到搜索按钮'
  searchBtn.click()

  let row = null
  for (let i = 0; i < 40; i++) {
    await sleep(300)
    row = document.querySelector('.ppanel .pitem')
    if (row) break
  }
  if (!row) return '搜索结果为空'
  out.push('搜索结果: ' + row.innerText.replace(/\n/g, ' / ').slice(0, 60))

  keep()
  row.click()
  await sleep(6000)
  out.push('点结果后开关: ' + ((await dmOn()) ? '开' : '关'))
  const afterRow = await dmOn()

  // 如果点的是整季，会展开选集、需要再点一集
  let afterEp = null
  const panelAlive = !!document.querySelector('.ppanel')
  if (panelAlive && /选集/.test(document.querySelector('.ppanel')?.innerText || '')) {
    // 先关掉，确认「选集」这一步也能单独把开关点亮
    for (let i = 0; i < 6 && (await dmOn()); i++) {
      keep()
      await sleep(400)
      const t = toggleBtn()
      if (t) t.click()
      await sleep(700)
    }
    out.push('（整季结果已展开选集）再关闭后开关: ' + ((await dmOn()) ? '开' : '关'))
    const epBtn = document.querySelector('.ppanel .pb div[style*="grid"] button')
    if (epBtn) {
      keep()
      epBtn.click()
      await sleep(7000)
      afterEp = await dmOn()
      out.push('点选集「' + epBtn.textContent.trim() + '」后开关: ' + (afterEp ? '开' : '关') + ' · 按钮高亮 ' + (isOnClass() ? 'on' : 'off'))
    } else {
      out.push('没找到选集按钮')
    }
  } else {
    out.push('（单片结果，直接加载）按钮高亮: ' + (isOnClass() ? 'on' : 'off'))
  }

  const ok = afterRow || afterEp
  out.push('结论: ' + (ok ? 'PASS' : 'FAIL'))
  return out.join('\n')
})()
