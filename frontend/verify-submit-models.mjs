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

  // 3. 状态断言要跟着后端实际能力走，不能写死"L1 一定置灰"。
  //    从前 L1 恒不可用，脚本就断言它必灰；现在 L1 接了大模型会变成可用，
  //    写死的断言会假红/假绿 —— 所以先问后端要真相，再比界面是否与之一致。
  const caps = await page.evaluate(async () => {
    const r = await fetch('/api/models/capabilities')
    return r.json()
  })
  const byKey = Object.fromEntries((caps.models || []).map(m => [m.key, m]))
  const uiDisabled = async (key) =>
    page.locator('.el-radio-button', { hasText: key }).first()
      .evaluate(el => el.classList.contains('is-disabled'))

  for (const key of ['L0', 'L2', 'L1']) {
    const backend = byKey[key]?.available
    const disabled = await uiDisabled(key)
    log(`${key} 界面状态与后端一致`,
        backend === !disabled,
        `后端 available=${backend}，界面 disabled=${disabled}` +
        (backend ? '' : `（后端原因：${byKey[key]?.reason}）`))
  }

  // 4. 默认选中项来自后端，不是前端写死的
  const active = (await page.locator('.el-radio-button.is-active').allTextContents())
    .map(s => s.trim()).join('')
  log('默认选中项与后端 defaultModel 一致',
      active.includes(caps.defaultModel),
      `后端 defaultModel=${caps.defaultModel}，界面选中=${active || '(无)'}`)

  // 5. 选 L2 提交，断言响应里的分析器名真的是 L2-onnx
  const l2 = page.locator('.el-radio-button', { hasText: 'L2' }).first()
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

  // 6. 界面上能看到是哪个模型算的
  await page.waitForTimeout(800)
  const tag = await page.locator('.analyzer-tag').first().textContent().catch(() => '')
  log('结果区展示实际分析器名', (tag || '').includes('L2-onnx'), tag || '(未展示)')

  // 7. L1 可用时，真的能选、能提交、且落库与展示都是 L1-llm
  if (byKey.L1?.available) {
    const l1Btn = page.locator('.el-radio-button', { hasText: 'L1' }).first()
    await l1Btn.click()
    await page.locator('textarea').fill('这部电影太好看了，强烈推荐')

    let l1AnalyzedBy = null
    let l1AspectCount = 0
    const l1Resp = page.waitForResponse(async r => {
      if (r.url().includes('/api/comments/analyze') && r.request().method() === 'POST') {
        try {
          const body = await r.json()
          l1AnalyzedBy = body.result?.analyzerName
          l1AspectCount = Object.keys(body.result?.aspects || {}).length
        } catch (e) {
          l1AnalyzedBy = `<读取失败: ${e.message}>`
        }
        return true
      }
      return false
    })
    await page.getByRole('button', { name: '开始分析' }).click()
    // 大模型实测 2–3 秒，留足余量
    await Promise.race([l1Resp, new Promise(r => setTimeout(r, 60000))])
    log('选 L1 时后端确实用 L1 算', l1AnalyzedBy === 'L1-llm', `analyzerName=${l1AnalyzedBy}`)
    log('L1 返回六个方面维度', l1AspectCount === 6, `实际 ${l1AspectCount} 个`)

    await page.waitForTimeout(800)
    const l1Tag = await page.locator('.analyzer-tag').first().textContent().catch(() => '')
    log('L1 结果区展示 L1-llm', (l1Tag || '').includes('L1-llm'), l1Tag || '(未展示)')
  } else {
    log('L1 未接入，跳过真实调用（这是合法状态）', true, '需要设置 LLM_API_KEY')
  }

  await page.screenshot({ path: './screenshots/submit-models.png', fullPage: true })
  log('截图已保存', true, 'frontend/screenshots/submit-models.png')

  log('无控制台错误', consoleErrors.length === 0, consoleErrors.join(' | ') || '')
} finally {
  await browser.close()
}
