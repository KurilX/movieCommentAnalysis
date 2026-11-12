// 验证详情页的「观影建议」模块
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'
const log = (l, ok, d) => console.log(`${ok ? '✅' : '❌'} ${l}${d ? ' — ' + d : ''}`)

const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1500, height: 1400 } })
const errors = []
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })

try {
  await page.goto(BASE, { waitUntil: 'networkidle' })
  await page.waitForTimeout(2000)

  // 找「房间」——它各方面差异明显，能验证亮点/短板都渲染出来
  const target = await page.evaluate(async () => {
    const movies = (await (await fetch('/api/movies')).json()).movies
    const m = movies.find(x => x.title.includes('房间')) || movies[0]
    return { id: m.id, title: m.title }
  })
  console.log('测试影片:', target.title)

  await page.goto(`${BASE}/movie/${target.id}`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(3500)

  const text = await page.locator('body').innerText()
  log('页面出现「观影建议」', text.includes('观影建议'))
  log('出现结论句', /值得一看|不太推荐|口碑分歧|样本太少/.test(text),
      (text.match(/值得一看[^\n]*/) || [])[0] || '')
  log('出现可信度标签', /可信度/.test(text))
  log('出现「亮点」', text.includes('亮点'))
  log('出现「短板」', text.includes('短板'))
  log('出现「适合谁看」', text.includes('适合谁看'))
  log('有可折叠的「结论是怎么来的」', text.includes('这个结论是怎么来的'))

  // 展开原因
  const collapse = page.getByText('这个结论是怎么来的？')
  if (await collapse.count() > 0) {
    await collapse.first().click()
    await page.waitForTimeout(800)
    const t2 = await page.locator('body').innerText()
    log('展开后显示数据来源声明', t2.includes('未使用黑盒推荐算法'))
  }

  // 结论必须显示在图表上方
  const adviceBox = await page.locator('.advice-card').boundingBox()
  const radar = await page.locator('canvas').first().boundingBox()
  if (adviceBox && radar) {
    log('建议卡片在图表上方', adviceBox.y < radar.y,
        `建议 y=${Math.round(adviceBox.y)} 图表 y=${Math.round(radar.y)}`)
  }

  await page.screenshot({ path: './screenshots/advice-card.png', fullPage: false })

  const real = errors.filter(e => !e.includes('401') && !e.includes('Failed to load resource'))
  log('无 JS 控制台错误', real.length === 0, real.slice(0, 2).join(' | '))
} finally {
  await browser.close()
}
