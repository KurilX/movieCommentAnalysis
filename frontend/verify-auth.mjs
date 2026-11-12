// 验证登录态 UI 与 401 回跳
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'
const log = (l, ok, d) => console.log(`${ok ? '✅' : '❌'} ${l}${d ? ' — ' + d : ''}`)

// 每次跑用不同用户名，避免"已存在"导致注册路径测不到
const uname = 'u' + Date.now().toString().slice(-8)
const pwd = 'test123456'

const browser = await chromium.launch()
const ctx = await browser.newContext()
const page = await ctx.newPage({ viewport: { width: 1400, height: 900 } })
const errors = []
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })

const header = async () => {
  await page.waitForTimeout(900)
  return await page.locator('.app-menu').innerText()
}

try {
  // 1. 未登录：导航栏显示「登录」「注册」，不显示用户名
  await page.goto(BASE, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  let h = await header()
  log('未登录时显示「登录」', h.includes('登录'))
  log('未登录时显示「注册」', h.includes('注册'))
  log('未登录时不显示「退出登录」', !h.includes('退出登录'))
  await page.screenshot({ path: './screenshots/auth-logged-out.png' })

  // 2. 未登录点「提交分析」→ 401 → 应被导向登录页并带回跳地址
  //
  // 注意：/submit 页面本身是公开的（SecurityConfig 里只有提交动作需要认证），
  // 所以"进入页面被拦"这个断言是错的 —— 拦截发生在点击提交之后。
  await page.goto(`${BASE}/submit`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  log('未登录可以打开提交页（页面本身公开）', page.url().includes('/submit'))

  const ta = page.locator('textarea').first()
  if (await ta.count() > 0) {
    await ta.fill('剧情很拖沓，看到一半睡着了')
  }
  const submitBtn = page.getByRole('button', { name: /开始分析|提交|分析/ }).first()
  await submitBtn.click()
  await page.waitForTimeout(3000)

  const url2 = page.url()
  log('未登录提交被导向登录页', url2.includes('/login'), url2.replace(BASE, ''))
  log('回跳地址带上了原页面', decodeURIComponent(url2).includes('redirect=/submit'),
      decodeURIComponent(url2))
  await page.screenshot({ path: './screenshots/auth-401-redirect.png' })

  // 3. 注册（注册后应自动登录并回到首页）
  await page.goto(`${BASE}/register`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1200)
  const inputs = page.locator('input')
  await inputs.nth(0).fill(uname)
  await inputs.nth(1).fill(pwd)
  await inputs.nth(2).fill(pwd)
  await page.getByRole('button', { name: '注册' }).first().click()
  await page.waitForTimeout(3000)

  h = await header()
  log('注册后自动登录（导航栏出现用户名）', h.includes(uname), h.replace(/\n/g, ' | '))
  log('注册后不显示「登录」菜单项', !h.includes('\n登录\n'))

  // 4. 登录态持久化：刷新页面后仍然登录
  await page.reload({ waitUntil: 'networkidle' })
  await page.waitForTimeout(2000)
  h = await header()
  log('刷新后仍保持登录态', h.includes(uname))
  await page.screenshot({ path: './screenshots/auth-logged-in.png' })

  // 5. 退出登录
  const userMenu = page.locator('.app-menu .el-sub-menu').first()
  if (await userMenu.count() > 0) {
    await userMenu.click()
    await page.waitForTimeout(600)
    const logout = page.getByText('退出登录', { exact: true })
    if (await logout.count() > 0) {
      await logout.first().click()
      await page.waitForTimeout(1800)
      h = await header()
      log('退出后回到未登录态', h.includes('登录') && !h.includes(uname))
    } else {
      log('找到「退出登录」菜单项', false)
    }
  }

  // 6. 管理员登录后能进后台，且显示"管理员"标签
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1000)
  const li = page.locator('input')
  await li.nth(0).fill('admin')
  await li.nth(1).fill('admin123')
  await page.getByRole('button', { name: '登录' }).first().click()
  await page.waitForTimeout(3000)
  h = await header()
  log('管理员登录后显示管理员标签', h.includes('管理员'), h.replace(/\n/g, ' | '))
  await page.goto(`${BASE}/admin`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(2500)
  log('管理员能进后台不被踢', page.url().includes('/admin'), page.url().replace(BASE, ''))
  await page.screenshot({ path: './screenshots/auth-admin.png' })

  const real = errors.filter(e => !e.includes('401') && !e.includes('Failed to load resource'))
  log('无 JS 控制台错误', real.length === 0, real.slice(0, 2).join(' | '))
} finally {
  await browser.close()
}
