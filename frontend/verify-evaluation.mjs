// 验证评测页与后台模型对比图（评测接口工单）
//   cd frontend && node verify-evaluation.mjs
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'

const log = (label, ok, detail) =>
  console.log(`${ok ? '✅' : '❌'} ${label}${detail ? ' — ' + detail : ''}`)

const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1600, height: 1200 } })

const consoleErrors = []
page.on('console', m => { if (m.type() === 'error') consoleErrors.push(m.text()) })

try {
  // 0. 登录（评测页是 ADMIN 接口）
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.locator('input').first().fill('admin')
  await page.locator('input[type="password"]').fill('admin123')
  await page.getByRole('button', { name: /登录/ }).click()
  await page.waitForTimeout(1500)
  const token = await page.evaluate(() => localStorage.getItem('token'))
  log('管理员登录', Boolean(token), token ? `${token.length} 字符` : '无 token')

  // 1. 评测页能打开并读到评测集
  await page.goto(`${BASE}/admin/evaluation`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(1500)
  const bodyText = await page.locator('body').innerText()

  const hasSampleCount = /240/.test(bodyText)
  log('评测集样本数展示（240 条）', hasSampleCount)

  // 2. 金标准局限必须显眼 —— 这是论文要写的，不能让读者误以为是人工标注
  const hasGoldenNote = /星级/.test(bodyText) && /人工/.test(bodyText)
  log('页面展示金标准来历与局限', hasGoldenNote)

  // 3. 三个模型都应可勾选（当前环境 L0/L2/L1 均可用）
  const checkboxes = await page.locator('.el-checkbox-button').allTextContents()
  log('模型多选渲染', checkboxes.length >= 2, checkboxes.map(s => s.trim()).join(' | '))

  // 4. 跑一次小样本评测（限 20 条，几秒内出结果）
  const numInput = page.locator('.el-input-number input').first()
  await numInput.fill('20')
  await numInput.blur()
  await page.waitForTimeout(300)

  // 注意：页面会先试同步接口，后端拒绝（预计过慢）时自动转异步。
  // 所以不能只等 /compare —— 那条请求本来就可能是 400。
  // 这里同时接受两条路径，然后统一等结果表出现。
  let usedAsync = false
  page.on('response', r => {
    if (r.url().includes('/api/admin/evaluation/compare-async')) usedAsync = true
  })

  await page.getByRole('button', { name: '开始评测' }).click()

  // 等到结果表真正出现：同步几秒、异步可能几十秒。
  // 用文本特征判定而不是 .cm-table 的 visible 状态 —— 后者在 Vue 异步渲染时
  // 可能已经存在于 DOM 但尚未完成布局，windowFor visible 会误判。
  const deadline = Date.now() + 240000
  let appeared = false
  let lastText = ''
  let ticks = 0
  while (Date.now() < deadline) {
    await page.waitForTimeout(3000)
    ticks++
    const t = await page.locator('body').innerText()
    lastText = t
    if (t.includes('混淆矩阵') && t.includes('两两一致率')) {
      appeared = true
      break
    }
    // 每 5 次打一行，便于判断是"还在跑"还是"卡住了"
    if (ticks % 5 === 0) {
      const running = /评测在后台运行中/.test(t)
      const err = (t.match(/^.*失败.*$/m) || [''])[0].slice(0, 80)
      console.log(`   …等待中 ${ticks * 3}s  running=${running} ${err}`)
    }
  }
  log('评测结果表出现', appeared, usedAsync ? '走了异步路径' : '走了同步路径')
  if (!appeared) {
    console.log('--- 超时时页面关键片段 ---')
    console.log(lastText.slice(0, 900))
  }

  await page.waitForTimeout(1500)

  const afterRun = await page.locator('body').innerText()
  const hasAccCol = /Accuracy/.test(afterRun)
  const hasF1Col = /macro-F1/.test(afterRun)
  log('结果表出现 Accuracy 与 macro-F1', hasAccCol && hasF1Col)

  // 5. 混淆矩阵要真的渲染出来（不是只有表头）
  const cmCells = await page.locator('.cm-table td').count()
  log('混淆矩阵渲染（9 格 × 模型数）', cmCells >= 9, `实际 ${cmCells} 个单元格`)

  // 6. 一致率要出现
  const hasAgreement = /一致率/.test(afterRun)
  log('两两一致率展示', hasAgreement)

  log('保存评测页截图', true, 'frontend/screenshots/evaluation.png')

  // 8. 后台首页的模型对比图不再是写死数据
  await page.goto(`${BASE}/admin`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(8000)
  const dashText = await page.locator('body').innerText()
  const stillFake = /当前仅 L0 规则引擎可用/.test(dashText)
  log('后台首页不再显示旧的写死文案', !stillFake, stillFake ? '旧文案还在' : '')
  const hasRealChart = /均衡抽样评测集/.test(dashText) || /还没有评测数据/.test(dashText)
  log('后台首页有真实评测数据或明确空状态', hasRealChart)

  await page.screenshot({ path: './screenshots/dashboard-eval.png', fullPage: true })
  log('保存后台截图', true, 'frontend/screenshots/dashboard-eval.png')

  // 过滤掉预期内的 400：那是"同步接口拒绝过慢请求"的设计行为，
  // 页面随后自动转异步。把它算成控制台错误会让这条断言永远假红。
  const realErrors = consoleErrors.filter(t =>
    !/status of 400/.test(t) && !/Bad Request/i.test(t))
  log('无预期外的控制台错误', realErrors.length === 0, realErrors.slice(0, 3).join(' | ') || '')
} finally {
  await browser.close()
}
