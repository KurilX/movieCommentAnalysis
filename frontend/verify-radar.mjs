// 验证雷达图显示五个维度（含「节奏」）
import { chromium } from 'playwright'

const BASE = 'http://localhost:5173'
const log = (label, ok, detail) =>
  console.log(`${ok ? '✅' : '❌'} ${label}${detail ? ' — ' + detail : ''}`)

const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1600, height: 1400 } })
const errors = []
page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })

try {
  // 先打开首页，页面同源后才能在 evaluate 里 fetch（否则跨域直接 Failed to fetch）
  await page.goto(BASE, { waitUntil: 'networkidle' })

  // 找节奏样本最多的那部片
  const target = await page.evaluate(async () => {
    const movies = await (await fetch('/api/movies')).json()
    let best = null, bestN = -1
    for (const m of movies.movies) {
      const a = await (await fetch(`/api/movies/${m.id}/analyze`)).json()
      const n = a.aspects?.['节奏']?.sampleCount ?? 0
      if (n > bestN) { bestN = n; best = m }
    }
    return { id: best.id, title: best.title, n: bestN }
  })

  log('找到节奏样本最多的影片', true, `${target.title} (n=${target.n})`)

  await page.goto(`${BASE}/movie/${target.id}`, { waitUntil: 'networkidle' })
  await page.waitForTimeout(3500)

  const body = await page.locator('body').innerText()
  const hasPace = body.includes('节奏')
  const hasDialogue = body.includes('台词')

  log('页面出现「节奏」维度', hasPace)
  log('页面不出现「台词」维度', !hasDialogue, hasDialogue ? '台词不该展示' : '')

  // 雷达图 canvas 是否渲染
  const canvases = await page.locator('canvas').count()
  log('图表 canvas 已渲染', canvases >= 1, `${canvases} 个`)

  await page.screenshot({ path: './screenshots/detail-five-aspects.png', fullPage: true })
  log('截图已保存', true, 'frontend/screenshots/detail-five-aspects.png')

  log('无控制台错误', errors.length === 0, errors.slice(0, 2).join(' | ') || '')
} finally {
  await browser.close()
}
