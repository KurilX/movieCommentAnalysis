// 验证提交页的模型选择接真实能力（03 号工单）
// 依赖 frontend/node_modules 里的 playwright，所以从 frontend 目录跑：
//   cd frontend && node verify-submit-models.mjs
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'
const SUBMIT = `${BASE}/submit`

const log = (label, ok, detail) =>
  console.log(`${ok ? '✅' : '❌'} ${label}${detail ? ' — ' + detail : ''}`)

const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })

const consoleErrors = []
page.on('console', m => { if (m.type() === 'error') consoleErrors.push(m.text()) })

try {
  // 0. 先登录：提交评论接口需要认证，未登录会拿到 401。
  //    这一步不能省 —— 否则后面所有关于"分析器名"的断言测的都是 401 页面。
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.locator('input').first().fill('admin')
  await page.locator('input[type="password"]').fill('admin123')
  await page.getByRole('button', { name: /登录/ }).click()
  await page.waitForTimeout(1500)
  const token = await page.evaluate(() => localStorage.getItem('token'))
  log('管理员登录成功', Boolean(token), token ? `${token.length} 字符` : '未拿到 token')

  // 1. 打开提交页，等能力接口返回并渲染
  await page.goto(SUBMIT, { waitUntil: 'networkidle' })
  await page.waitForSelector('.el-radio-button', { timeout: 10000 })
  await page.waitForTimeout(800)

  // 2. 三个模型都应该出现
  const radios = (await page.locator('.el-radio-button').allTextContents()).map(s => s.trim())
  log('渲染出三个模型选项', radios.length === 3, radios.join(' | '))

  // 3. 不可用的模型必须置灰 —— 这是本工单的核心
  const l1 = page.locator('.el-radio-button', { hasText: 'L1' }).first()
  const l1Disabled = await l1.evaluate(el => el.classList.contains('is-disabled'))
  log('L1 未接入时置灰', l1Disabled, l1Disabled ? '' : 'L1 仍然可点，前端没接能力接口')

  // 4. 默认选中项来自后端（当前 defaultModel = L0）
  const active = (await page.locator('.el-radio-button.is-active').allTextContents())
    .map(s => s.trim()).join('')
  log('默认选中 L0（后端给的默认模型）', active.includes('L0'), active || '(无选中)')

  // 5. L2 应可用（模型已导出）
  const l2 = page.locator('.el-radio-button', { hasText: 'L2' }).first()
  const l2Disabled = await l2.evaluate(el => el.classList.contains('is-disabled'))
  log('L2 模型已导出处可用', !l2Disabled, l2Disabled ? 'L2 被置灰了' : '')

  // 6. 选 L2 提交，断言响应里的分析器名真的是 L2-onnx
  await l2.click()
  await page.locator('textarea').fill('剧情紧凑，演技在线，非常推荐')
  // 在 waitForResponse 的判定回调里就把 body 读掉：等响应对象返回外部再读，
  // 页面可能已重新渲染，Chromium 会丢 body 并报 No resource with given identifier。
  let analyzedBy = null
  const respPromise = page.waitForResponse(async r => {
    if (r.url().includes('/api/comments/analyze') && r.request().method() === 'POST') {
      try {
        const body = await r.json()
        analyzedBy = body.result?.analyzerName
      } catch (e) {
        analyzedBy = `<读取失败: ${e.message}>`
      }
      return true
    }
    return false
  })
  await page.getByRole('button', { name: '开始分析' }).click()
  await respPromise
  log('选 L2 时后端确实用 L2 算', analyzedBy === 'L2-onnx', `analyzerName=${analyzedBy}`)

  // 7. 界面上能看到是哪个模型算的
  await page.waitForTimeout(1000)
  const tag = await page.locator('.analyzer-tag').first().textContent().catch(() => '')
  log('结果区展示实际分析器名', (tag || '').includes('L2-onnx'), tag || '(未展示)')

  await page.screenshot({ path: './screenshots/submit-models.png', fullPage: true })
  log('截图已保存', true, 'frontend/screenshots/submit-models.png')

  log('无控制台错误', consoleErrors.length === 0, consoleErrors.join(' | ') || '')
} finally {
  await browser.close()
}
