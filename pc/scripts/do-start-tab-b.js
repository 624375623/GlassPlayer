// 步骤B：不带 hash 启动，验证首屏落在「启动界面」设置指定的页面
(async () => {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const out = []

  for (let i = 0; i < 40 && !document.querySelector('.nav-item'); i++) await sleep(300)
  await sleep(1200)

  const active = document.querySelector('.nav-item.active')?.textContent.trim() || '(无)'
  const hash = window.location.hash
  const startTab = (await window.gp.invoke('store:snapshot')).settings.startTab
  const heading = document.querySelector('.content .page-head h2, .content h2, .content .page-head b')?.textContent?.trim() || '(无标题)'
  const cards = document.querySelectorAll('.vcard, .rcard').length

  out.push('设置里的 startTab: ' + startTab)
  out.push('实际高亮导航: ' + active)
  out.push('页面标题: ' + heading)
  out.push('URL hash: ' + (hash || '(空)'))
  out.push('列表卡片数: ' + cards)

  const expect = { library: '全部', cloud: '网盘', resource: '资源', history: '记录' }[startTab]
  out.push('按设置应打开: ' + (expect || '(未知)'))

  const ok = active === expect && hash === '#' + startTab
  out.push('结论: ' + (ok ? 'PASS' : 'FAIL'))
  return out.join('\n')
})()
