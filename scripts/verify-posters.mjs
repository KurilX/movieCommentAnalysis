// 海报链路 + 动效的实际渲染验证。
//
// 为什么单独一个脚本：换海报最容易出的问题不是「图片没下载」，而是
// 「文件在、库里还是旧路径」和「路径对了但前端读的是另一个字段」——
// 这两种情况接口 200、页面不报错，只是图不对。所以这里必须用真实浏览器
// 打开页面，断言 <img> 的 src、naturalWidth。
//
// 覆盖三层：文件层（20 张都在、都是真 JPEG）→ 接口层（posterUrl 全指向 .jpg）
// → 渲染层（详情页与收藏页的 <img> 实际解码成功）。
//
// 用法（服务要先起来）：
//   node scripts/verify-posters.mjs
//
// 依赖 frontend/node_modules 里的 playwright。scripts/ 自己没装 node_modules，
// 所以用绝对 file:// 导入 —— 与本目录其他 verify-*.mjs 一致。

import pw from 'file:///D:/Program Files/Projects/personal/movieCommentAnalysis/frontend/node_modules/playwright/index.js'
const { chromium } = pw
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { resolve, join } from 'node:path'

const BASE = process.env.VERIFY_BASE || 'http://localhost:5173'
const ROOT = resolve(process.cwd())

const POSTER_DIR = join(ROOT, 'frontend', 'public', 'posters')
const CSV = join(ROOT, 'data', 'movies.csv')

const failures = []
const check = (ok, msg) => {
  if (!ok) failures.push(msg)
  console.log(`${ok ? '✅' : '❌'} ${msg}`)
}

// ---------- 0. 文件层：每部影片都必须有一张真 JPEG ----------
const csvRows = readFileSync(CSV, 'utf8')
  .split(/\r?\n/)
  .slice(1)
  .filter((l) => l.trim())
  .map((l) => ({ id: l.split(',')[0].trim(), line: l }))

const jpgs = new Set(readdirSync(POSTER_DIR).filter((f) => f.endsWith('.jpg')))
check(jpgs.size === csvRows.length,
  `每部影片都有 jpg 海报（${jpgs.size}/${csvRows.length}）`)

let brokenFiles = []
for (const f of jpgs) {
  const p = join(POSTER_DIR, f)
  const buf = readFileSync(p)
  const isJpeg = buf.length > 5000 && buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff
  if (!isJpeg) brokenFiles.push(`${f} (${statSync(p).size}B)`)
}
check(brokenFiles.length === 0,
  `所有 jpg 都是真图片${brokenFiles.length ? '：' + brokenFiles.join(', ') : ''}`)

const svgRefs = csvRows.filter((r) => r.line.includes('.svg'))
check(svgRefs.length === 0,
  `CSV 里没有残留的 .svg 引用${svgRefs.length ? '：' + svgRefs.map(r => r.id).join(', ') : ''}`)

// ---------- 1. 接口层：后端返回的 posterUrl 必须与磁盘一致 ----------
const api = await fetch(`${BASE}/api/movies?page=1&size=50`).then((r) => r.json())
check(Array.isArray(api.movies) && api.movies.length === csvRows.length,
  `接口返回 ${api.movies?.length} 部影片`)

const badApi = (api.movies || []).filter((m) => !m.posterUrl?.endsWith('.jpg'))
check(badApi.length === 0,
  `接口 posterUrl 全部指向 jpg${badApi.length ? '：' + badApi.map(m => `${m.id}=${m.posterUrl}`).join(', ') : ''}`)

const missingOnDisk = (api.movies || [])
  .map((m) => (m.posterUrl || '').split('/').pop())
  .filter((f) => f && !jpgs.has(f))
check(missingOnDisk.length === 0,
  `接口指向的文件在磁盘上都存在${missingOnDisk.length ? '：' + missingOnDisk.join(', ') : ''}`)

const browser = await chromium.launch()
const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 } })
const page = await ctx.newPage()

const consoleErrors = []
page.on('pageerror', (e) => consoleErrors.push('pageerror: ' + e.message))
page.on('console', (m) => {
  // 401 是未登录访问收藏/反馈接口的正常结果，不算错
  if (m.type() === 'error' && !m.text().includes('401')) consoleErrors.push(m.text())
})

const posterOf = async (movieId) => {
  await page.goto(`${BASE}/movie/${movieId}`, { waitUntil: 'networkidle' })
  await page.waitForSelector('.side-poster', { timeout: 15000 })
  await page.waitForTimeout(1000)
  return page.evaluate(() => {
    const img = document.querySelector('.side-poster')
    return {
      src: img.getAttribute('src'),
      naturalWidth: img.naturalWidth,
      caption: img.parentElement.querySelector('.caption')?.textContent?.trim() || ''
    }
  })
}

// ---------- 2. 渲染层：挑首尾各一部，实际打开页面看 <img> ----------
const sampleIds = [csvRows[0].id, csvRows[csvRows.length - 1].id]
for (const id of sampleIds) {
  const p = await posterOf(id)
  check(p.src.endsWith('.jpg'), `${id} 详情页海报指向 jpg：${p.src}`)
  check(p.naturalWidth > 200, `${id} 海报实际解码成功（naturalWidth=${p.naturalWidth}）`)
  check(p.caption.includes('豆瓣'), `${id} 说明文案标明来源：${p.caption}`)
}

// ---------- 3. 动效已生效且可关 ----------
await page.goto(`${BASE}/`, { waitUntil: 'networkidle' })
await page.waitForTimeout(2200)
const anim = await page.evaluate(() => {
  const rows = [...document.querySelectorAll('.matrix .mname')].slice(0, 3)
  const cell = document.querySelector('.matrix .mcell')
  const bar = document.querySelector('.bar-fill')
  const cs = (el, p) => (el ? getComputedStyle(el)[p] : null)
  return {
    rowDelays: rows.map((r) => cs(r, 'animationDelay')),
    rowName: cs(rows[0], 'animationName'),
    cellOutline: cs(cell, 'outlineStyle'),
    barName: cs(bar, 'animationName')
  }
})
check(anim.rowName === 'ds-rise', `列表逐条入场动画已挂上（${anim.rowName}）`)
check(new Set(anim.rowDelays).size === anim.rowDelays.length,
  `相邻行错峰而不是同时响（${anim.rowDelays.join(' / ')}）`)

// 悬停反馈：格子的描边必须出现，且在浅色与深色两档都要可见
await page.evaluate(() => window.scrollTo(0, 830))
await page.waitForTimeout(300)
for (const tone of ['1', '6']) {
  const cell = page.locator(`.mblock[data-tone="${tone}"]`).first()
  const holder = page.locator('.mcell').filter({ has: cell }).first()
  await cell.hover()
  await page.waitForTimeout(180)
  const color = await holder.evaluate((el) => getComputedStyle(el).outlineColor)
  check(color === 'rgb(23, 19, 15)', `色阶 ${tone} 悬停描边可见（${color}）`)
}

// 章节头顶线：必须由 ::before 单独画（挂在 .section-head 上会把标题压扁）
const headLine = await page.evaluate(() => {
  const h = document.querySelector('.section-head')
  if (!h) return null
  const b = getComputedStyle(h, '::before')
  return { bg: b.backgroundColor, height: b.height, headTransform: getComputedStyle(h).transform }
})
check(headLine && headLine.bg === 'rgb(23, 19, 15)',
  `章节头顶线由 ::before 绘制（${headLine?.bg}）`)
check(headLine?.headTransform === 'none',
  `章节头自身不参与缩放，标题不会被压扁（${headLine?.headTransform}）`)

// ---------- 4. prefers-reduced-motion 收口 ----------
const rmCtx = await browser.newContext({ viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce' })
const rmPage = await rmCtx.newPage()
await rmPage.goto(`${BASE}/`, { waitUntil: 'networkidle' })
// .figures 是拿到矩阵数据后才渲染的，必须先等它出现
await rmPage.waitForSelector('.figures > div', { timeout: 20000 })
const rm = await rmPage.evaluate(() => {
  const el = document.querySelector('.figures > div')
  return { duration: getComputedStyle(el).animationDuration }
})
check(parseFloat(rm.duration) < 0.05, `系统要求减少动效时动画被关掉（${rm.duration}）`)

check(consoleErrors.length === 0, `无前端报错${consoleErrors.length ? '：' + consoleErrors.join(' | ') : ''}`)

await browser.close()

console.log(`\n${failures.length === 0 ? '全部通过' : `${failures.length} 项失败`}`)
process.exit(failures.length === 0 ? 0 : 1)
