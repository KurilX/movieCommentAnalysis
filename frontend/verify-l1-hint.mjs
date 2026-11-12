// 专门验证 L1 失败时的用户提示（ElMessage 是瞬时的，必须在几秒内抓）
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'
const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1400, height: 900 } })

try {
  await page.goto(BASE + '/login', { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const inputs = page.locator('input')
  await inputs.nth(0).fill('admin')
  await inputs.nth(1).fill('admin123')
  await page.getByRole('button', { name: '登录' }).first().click()
  await page.waitForTimeout(3000)

  await page.goto(BASE + '/submit', { waitUntil: 'networkidle' })
  await page.waitForTimeout(2000)
  await page.getByText(/L1/).first().click()
  await page.waitForTimeout(500)

  const ta = page.locator('textarea').first()
  await ta.fill('L1 提示验证')
  await page.getByRole('button', { name: /开始分析|提交|分析/ }).first().click()

  // ElMessage 只显示约 3 秒，紧盯着抓
  let found = ''
  for (let i = 0; i < 40; i++) {
    await page.waitForTimeout(300)
    const msg = page.locator('.el-message')
    if (await msg.count() > 0) {
      found = (await msg.first().innerText()).replace(/\n/g, ' ')
      break
    }
  }
  console.log(found ? `✅ 弹出提示：${found.slice(0, 100)}` : '❌ 未捕捉到提示')
  console.log('当前 URL:', page.url())
  console.log('是否跳到登录页:', page.url().includes('/login'))
  await page.screenshot({ path: './screenshots/l1-error-hint.png' })
} finally {
  await browser.close()
}
