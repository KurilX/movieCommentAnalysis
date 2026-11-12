// 验证方面级评测已接进前端评测页
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'
const log = (label, ok, detail) =>
  console.log(`${ok ? '✅' : '❌'} ${label}${detail ? ' — ' + detail : ''}`)

const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1500, height: 1600 } })
const errors = []
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })

try {
  // 登录拿 token 塞进 localStorage（评测页是 admin 页）
  await page.goto(BASE, { waitUntil: 'networkidle' })
  const login = await page.evaluate(async () => {
    const r = await fetch('/api/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'admin123' })
    })
    return await r.json()
  })
  await page.evaluate((t) => {
    localStorage.setItem('token', t)
  }, login.token)

  await page.goto(`${BASE}/admin/evaluation`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(2500)

  let text = await page.locator('body').innerText()
  log('页面出现「方面级评测」卡片', text.includes('方面级评测'))
  log('出现 per-aspect 说明', text.includes('per-aspect'))

  // 点「开始方面级评测」（用 data-test 定位：页面上还有另一个「开始评测」按钮）
  const btn = page.locator('[data-test="run-aspect"]')
  const hasBtn = await btn.count() > 0
  log('找到「开始方面级评测」按钮', hasBtn)
  if (!hasBtn) throw new Error('找不到按钮，后续无法验证')

  await btn.first().click()

  // 轮询直到出现分方面指标表格
  let ok = false
  for (let i = 0; i < 40; i++) {
    await page.waitForTimeout(700)
    text = await page.locator('body').innerText()
    if (text.includes('全量口径') && text.includes('严格口径')) { ok = true; break }
  }
  log('评测完成，出现两个口径的 tab', ok)

  const need = [
    ['全量口径（未提及算第四类）', '全量口径 tab'],
    ['严格口径（只算双方都提及）', '严格口径 tab'],
    ['检出行为与隐式方面', '检出行为 tab']
  ]
  for (const [needle, label] of need) {
    log(`页面包含「${label}」`, text.includes(needle))
  }

  // 六个方面都出现了
  const aspects = ['剧情', '演技', '画面特效', '配乐音效', '节奏', '台词']
  const missing = aspects.filter(a => !text.includes(a))
  log('六个方面全部展示', missing.length === 0, missing.join('/') || '全有')

  // 切到隐式方面 tab 再查那两处 —— 它们只在那个 tab 里渲染，
  // 在默认 tab 下查必然会漏（第一版就错报了两个 ❌）
  const tab = page.getByRole('tab', { name: /检出行为与隐式方面/ })
  if (await tab.count() > 0) {
    await tab.click()
    await page.waitForTimeout(1200)
    const t2 = await page.locator('body').innerText()
    log('页面包含「提及召回率」字段', t2.includes('提及召回率'))
    log('页面包含「隐式方面检出率」字段', t2.includes('隐式方面检出率'))
    log('检出率达 10.5% 显示正确', /10\.5%/.test(t2), t2.match(/10\.5%/)?.[0] || '未匹配')
  }

  await page.screenshot({ path: './screenshots/eval-aspect.png', fullPage: true })
  log('截图已保存', true, 'frontend/screenshots/eval-aspect.png')

  const realErrors = errors.filter(e => !e.includes('401') && !e.includes('Failed to load resource'))
  log('无 JS 控制台错误', realErrors.length === 0, realErrors.slice(0, 2).join(' | '))
} finally {
  await browser.close()
}
