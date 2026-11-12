// 截图另外两个 tab（全量口径 / 严格口径），确认表格渲染正常
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'
const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1500, height: 1200 } })

try {
  await page.goto(BASE, { waitUntil: 'networkidle' })
  const login = await page.evaluate(async () => {
    const r = await fetch('/api/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'admin123' })
    })
    return await r.json()
  })
  await page.evaluate(t => localStorage.setItem('token', t), login.token)

  await page.goto(`${BASE}/admin/evaluation`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(2000)
  await page.locator('[data-test="run-aspect"]').first().click()

  for (let i = 0; i < 40; i++) {
    await page.waitForTimeout(700)
    const t = await page.locator('body').innerText()
    if (t.includes('全量口径')) break
  }

  // 全量口径
  const tabA = page.getByRole('tab', { name: /全量口径/ })
  await tabA.click()
  await page.waitForTimeout(900)
  const cardA = page.locator('.result-card').last()
  await cardA.screenshot({ path: './screenshots/aspect-mode-all.png' })
  const textA = await cardA.innerText()
  console.log('全量口径含六方面:', ['剧情','演技','画面特效','配乐音效','节奏','台词'].every(a => textA.includes(a)))
  console.log('全量口径含"可用"标记:', textA.includes('可用'))

  // 严格口径
  const tabB = page.getByRole('tab', { name: /严格口径/ })
  await tabB.click()
  await page.waitForTimeout(900)
  const cardB = page.locator('.result-card').last()
  await cardB.screenshot({ path: './screenshots/aspect-mode-strict.png' })
  const textB = await cardB.innerText()
  console.log('严格口径含"样本量...不可靠"告警:', textB.includes('不可靠'))
} finally {
  await browser.close()
}
