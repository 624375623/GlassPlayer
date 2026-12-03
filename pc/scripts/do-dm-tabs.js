// 验证：弹幕「搜索 / 设置」合并为同一个面板，顶栏 / 底栏 / 更多菜单都指向它
(async () => {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const out = []
  const keep = () => {
    const p = document.querySelector('.player')
    if (p) p.dispatchEvent(new MouseEvent('mousemove', { bubbles: true, clientY: 400 }))
  }
  const btnByTitle = (t) => [...document.querySelectorAll('.player button')].find((b) => (b.title || '') === t)
  const tabs = () => [...document.querySelectorAll('.dm-tab')]
  const tabOn = () => (document.querySelector('.dm-tab.on')?.textContent || '').trim()
  const clickTab = async (label) => {
    const t = tabs().find((b) => b.textContent.trim() === label)
    if (!t) return false
    keep()
    t.click()
    await sleep(700)
    return true
  }
  const panelOpen = () => !!document.querySelector('.ppanel.dm-panel')
  const hasSliders = () => !!document.querySelector('.bsl')
  const hasSearch = () => !!document.querySelector('.dm-panel .pfield input')

  for (let i = 0; i < 40 && !document.querySelector('.vcard'); i++) await sleep(300)
  const card = document.querySelector('.vcard')
  if (!card) return '没有视频卡片'
  card.click()
  await sleep(9000)
  keep()
  setInterval(keep, 700)
  out.push('进片后切页按钮: ' + [...document.querySelectorAll('.pcontrols button')].map((b) => b.title).join(' | '))

  // 1. 底栏「弹幕设置」→ 面板打开，默认落在「设置」页
  for (let i = 0; i < 6 && !panelOpen(); i++) {
    keep()
    await sleep(400)
    const b = btnByTitle('弹幕设置')
    if (b) b.click()
    await sleep(800)
  }
  if (!panelOpen()) return '弹幕面板没打开'
  const tabsTxt = tabs().map((t) => t.textContent.trim()).join('/')
  out.push(`面板打开 · 分页=${tabsTxt || '无'} · 当前=${tabOn() || '无'} · 滑条 ${hasSliders() ? '有' : '无'} · 搜索框 ${hasSearch() ? '有' : '无'}`)

  // 2. 切到「搜索」页
  const s1 = await clickTab('搜索')
  const searchState = { on: tabOn(), sliders: hasSliders(), search: hasSearch(), kw: (document.querySelector('.dm-panel .pfield input')?.value || '').trim() }
  out.push(`切搜索（${s1 ? 'ok' : '没找到分页'}）· 当前=${searchState.on} · 滑条 ${searchState.sliders ? '仍在(错)' : '已隐藏'} · 搜索框 ${searchState.search ? '有' : '无'} · 预填关键词=${JSON.stringify(searchState.kw.slice(0, 20)) || '空'}`)

  // 3. 切回「设置」页
  const s2 = await clickTab('设置')
  const setState = { on: tabOn(), sliders: hasSliders(), search: hasSearch() }
  out.push(`切设置（${s2 ? 'ok' : '没找到分页'}）· 当前=${setState.on} · 滑条 ${setState.sliders ? '有' : '无(错)'} · 搜索框 ${setState.search ? '仍在(错)' : '已隐藏'}`)

  // 4. 顶栏「搜索弹幕」应打开同一个面板并落在搜索页
  const closeBtn = document.querySelector('.dm-panel .ph > .pbtn')
  if (closeBtn) closeBtn.click()
  await sleep(600)
  const closed = !panelOpen()
  for (let i = 0; i < 6 && !panelOpen(); i++) {
    keep()
    await sleep(400)
    const b = btnByTitle('搜索弹幕')
    if (b) b.click()
    await sleep(800)
  }
  const topState = { open: panelOpen(), on: tabOn(), search: hasSearch() }
  out.push(`先关掉（${closed ? '已关' : '没关掉'}）→ 点顶栏「搜索弹幕」· 面板 ${topState.open ? '开' : '没开'} · 当前=${topState.on} · 搜索框 ${topState.search ? '有' : '无'}`)

  // 5. 同页再点底栏「弹幕设置」→ 切回设置页（而不是关掉）
  const b2 = btnByTitle('弹幕设置')
  if (b2) b2.click()
  await sleep(800)
  out.push(`面板开着时点底栏「弹幕设置」· 面板 ${panelOpen() ? '仍开' : '被关了'} · 当前=${tabOn()} · 滑条 ${hasSliders() ? '有' : '无'}`)

  // 6. 同页重复点 → 收起
  const b3 = btnByTitle('弹幕设置')
  if (b3) b3.click()
  await sleep(700)
  out.push(`再次点同一入口 · 面板 ${panelOpen() ? '仍开(应为关)' : '已收起'}`)

  const ok =
    tabsTxt === '搜索/设置' &&
    tabOn() !== '无' &&
    searchState.on === '搜索' && !searchState.sliders && searchState.search &&
    setState.on === '设置' && setState.sliders && !setState.search &&
    topState.open && topState.on === '搜索' && topState.search &&
    !panelOpen()
  out.push('结论: ' + (ok ? 'PASS' : 'FAIL'))
  return out.join('\n')
})()
