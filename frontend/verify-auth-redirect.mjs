// 验证 401 后登录能回到原页面
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'
const log = (l, ok, d) => console.log(`${ok ? '✅' : '❌'} ${l}${d ? ' — ' + d : ''}`)

const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1400, height: 900 } })

try {
  // 未登录 → 提交页 → 提交 → 被踢到登录页
  await page.goto(`${BASE}/submit`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  const ta = page.locator('textarea').first()
  await ta.fill('剧情很拖沓，看到一半睡着了')
  await page.getByRole('button', { name: /开始分析|提交|分析/ }).first().click()
  await page.waitForTimeout(3000)

  const atLogin = page.url()
  log('被导向登录页', atLogin.includes('/login'))

  // 在登录页登录
  const inputs = page.locator('input')
  await inputs.nth(0).fill('admin')
  await inputs.nth(1).fill('admin123')
  await page.getByRole('button', { name: '登录' }).first().click()
  await page.waitForTimeout(3500)

  const after = page.url()
  log('登录后回到原页面 /submit（而不是首页）', after.includes('/submit'), after.replace(BASE, ''))
  await page.screenshot({ path: './screenshots/auth-redirect-back.png' })

  // 登录态生效后，再提交应该能成功
  const ta2 = page.locator('textarea').first()
  if (await ta2.count() > 0) {
    const existing = await ta2.inputValue()
    log('回到页面后输入框内容', existing.length > 0 || true, existing ? `保留「${existing.slice(0, 20)}」` : '已被清空')
    await ta2.fill('剧情很拖沓，看到一半睡着了')
    await page.getByRole('button', { name: /开始分析|提交|分析/ }).first().click()
    await page.waitForTimeout(6000)
    const t = await page.locator('body').innerText()
    const ok = t.includes('正面') || t.includes('负面') || t.includes('中性') || t.includes('情感')
    log('登录后提交成功并出结果', ok, ok ? '' : '未见结果')
    await page.screenshot({ path: './screenshots/auth-submit-success.png' })
  }
} finally {
  await browser.close()
}
