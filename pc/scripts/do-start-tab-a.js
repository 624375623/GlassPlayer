// 步骤A：在设置页验证「启动界面」选取栏，点击「资源」并确认落盘
(async () => {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const out = []

  for (let i = 0; i < 40 && !document.querySelector('.card-panel'); i++) await sleep(300)

  const rows = [...document.querySelectorAll('.form-row')]
  const row = rows.find((r) => r.querySelector('.label b')?.textContent === '启动界面')
  if (!row) return '设置页里没有「启动界面」这一行'

  const seg = row.querySelector('.segmented')
  const labels = [...seg.querySelectorAll('button')].map((b) => b.textContent.trim())
  out.push('可选界面: ' + labels.join(' / '))
  out.push('当前选中: ' + (seg.querySelector('button.active')?.textContent.trim() || '(无)'))

  const pick = (t) => [...seg.querySelectorAll('button')].find((b) => b.textContent.trim() === t)
  pick('资源').click()
  await sleep(700)
  const after = (await window.gp.invoke('store:snapshot')).settings.startTab
  out.push('点「资源」后选中: ' + (seg.querySelector('button.active')?.textContent.trim() || '(无)'))
  out.push('落盘 startTab: ' + after)

  pick('全部').click()
  await sleep(700)
  const back = (await window.gp.invoke('store:snapshot')).settings.startTab
  out.push('点「全部」后落盘: ' + back)

  // 恢复成「资源」供步骤B验证启动页
  pick('资源').click()
  await sleep(700)
  out.push('最终落盘: ' + (await window.gp.invoke('store:snapshot')).settings.startTab)

  const ok = labels.length === 4 && after === 'resource' && back === 'library'
  out.push('结论: ' + (ok ? 'PASS' : 'FAIL'))
  return out.join('\n')
})()
