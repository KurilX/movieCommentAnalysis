import axios from 'axios'
import { authState } from './auth'

/**
 * API 基地址。
 *
 * 两种部署形态（同一份代码，靠构建期变量区分）：
 * 1. 服务器版：前后端同源，nginx 把 /api 反代到 8081，用默认的 '/api'。
 * 2. GitHub Pages 版：静态站托管在 kurilx.github.io，API 在另一台机器上，
 *    必须给绝对地址。由 workflow 注入 VITE_API_BASE。
 *
 * ⚠️ Pages 是 HTTPS。如果这里填 http:// 的地址，浏览器会按「混合内容」直接拦截，
 * 页面会白屏且控制台报 Mixed Content —— 这不是代码 bug，是浏览器安全策略。
 * 所以 Pages 版的目标 API 必须同样是 HTTPS（见 docs/部署.md 的说明）。
 */
const base = import.meta.env.VITE_API_BASE || ''

const api = axios.create({
  baseURL: base ? `${base}/api` : '/api',
  timeout: 10000
})

/** 后端绝对地址（用于下载 PDF 这类不走 axios 的地方）。 */
export const API_ORIGIN = base

/**
 * 海报等静态资源的基地址。
 *
 * 海报由后端返回 `/posters/Mxxx.jpg` 这种**根绝对**路径（服务器版由 nginx 直接服务）。
 * 但 GitHub Pages 把站点挂在 `/movieCommentAnalysis/` 子路径下，
 * 浏览器会把 `/posters/...` 解析成 `https://kurilx.github.io/posters/...` → 404。
 *
 * 两种部署下海报都在「前端的静态目录」里，所以：
 * - 服务器版：BASE_URL 是 '/'，拼出来还是 '/posters/...'
 * - Pages 版：BASE_URL 是 '/movieCommentAnalysis/'，拼成 '/movieCommentAnalysis/posters/...'
 */
const BASE_URL = import.meta.env.BASE_URL || '/'

/** 把后端给的 `/posters/x.jpg` 转成当前部署形态下可访问的地址。 */
export const assetUrl = (path) => {
  if (!path) return ''
  // 已经是绝对 URL（http/https/data:）就原样返回，别再拼前缀
  if (/^(https?:)?\/\//.test(path) || path.startsWith('data:')) return path
  const normalized = path.startsWith('/') ? path.slice(1) : path
  return BASE_URL.endsWith('/') ? BASE_URL + normalized : `${BASE_URL}/${normalized}`
}

// 请求拦截器：添加 JWT
api.interceptors.request.use(config => {
  const token = authState.token.value
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

// 响应拦截器：处理 401
// 注意：只有"需要登录才能用"的请求才跳登录页。
// 可选的请求（如收藏状态）用 silent: true 标记，401 时静默失败，不打断页面。
api.interceptors.response.use(
  response => response,
  error => {
    const silent = error.config?.silent === true
    const status = error.response?.status
    const bodyMsg = error.response?.data?.error || ''

    // ⚠️ 不是所有 401 都是"没登录"。
    //
    // 实测踩过：L1 大模型代理没启动时后端抛了未捕获异常，
    // 异常恰好落进 Spring Security 的异常处理，返回了 401 + {"error":"未登录"}。
    // 前端看到 401 就跳登录页 —— 用户明明已登录却被要求再登一次，
    // 而真实原因是模型服务连不上，跟登录毫无关系。
    //
    // 后端已改成对这类情况返回 502。这里再加一道保险：
    // 只有当响应里明确说"未登录"或响应体为空（Spring Security 的默认 401）时才跳。
    // 若 401 带了其他业务错误文案，说明是后端把它当业务错误返回的，
    // 那就只提示、不动登录态 —— 宁可少跳一次，也不要把用户踢出登录。
    const looksUnauthenticated = bodyMsg === ''
      || /未登录|unauthorized|token|jwt|认证/i.test(bodyMsg)

    if (status === 401 && !silent && looksUnauthenticated) {
      authState.clear()

      const current = window.location.pathname + window.location.search
      // 带回跳地址，登录后能回到原页面。
      //
      // 用 hash 而不是 query：现有路由没配 query 透传，query 在部分场景会被吃掉；
      // hash 不参与服务端路由，前端读起来也更稳。
      const target = (current && current !== '/login')
        ? '/login#redirect=' + encodeURIComponent(current)
        : '/login'

      // ⚠️ 用 router 软跳转而不是 window.location.href。
      //
      // 硬跳会整页重载，**页面里所有未保存的输入全部丢失** ——
      // 用户辛苦写了一段影评、点提交、被踢去登录、回来发现文本没了。
      // 这是"被拦截去登录"最伤人的地方，比多跳一次更烦。
      import('./router').then(({ default: router }) => {
        router.push(target)
      }).catch(() => {
        // 极端情况下拿不到 router（比如循环依赖），退回硬跳，至少不卡死
        window.location.href = target
      })
    }
    return Promise.reject(error)
  }
)

export default api

// 认证 API
export const authApi = {
  register: (data) => api.post('/auth/register', data),
  login: (data) => api.post('/auth/login', data),
  me: () => api.get('/auth/me')
}

// 电影 API（全部公开，无需登录）
export const movieApi = {
  list: (params) => api.get('/movies', { params }),
  // 全库维度矩阵：一次返回「每部片 × 每个方面」的格子、各维度排名与汇总。
  // 首页要一屏展示 20 部 × 5 维，逐部调 analyze 会是 20 次请求。
  matrix: () => api.get('/movies/matrix'),
  detail: (id) => api.get(`/movies/${id}`),
  analyze: (id) => api.get(`/movies/${id}/analyze`),
  keywords: (id) => api.get(`/movies/${id}/keywords`),
  // 观影建议：把分析数据转成"值不值得看"的结论（推荐与否、亮点短板、适合人群）
  advice: (id) => api.get(`/movies/${id}/advice`),
  // 相似影片：基于五维形状（中心化余弦），不需要用户行为数据
  similar: (id, limit = 6) => api.get(`/movies/${id}/similar`, { params: { limit } }),
  // 全库榜单：维度榜 + 结构榜（分化度、样本完备度）
  rankings: () => api.get('/movies/rankings')
}

// 观影建议反馈（赞/踩）—— 不是社区互动，是线上评测：
// 用它算「系统结论 vs 用户判断」的一致率，这是离线指标测不到的东西。
export const feedbackApi = {
  // 读：公开（详情页未登录也要显示「已有 N 人认同」），用 silent 避免 401 跳登录
  stats: (movieId) => api.get(`/feedback/${movieId}`, { silent: true }),
  // 写：需要登录
  vote: (movieId, agrees) => api.post(`/feedback/${movieId}`, { agrees }),
  retract: (movieId) => api.delete(`/feedback/${movieId}`),
  // 全库一致率总览（线上评测口径）
  overview: () => api.get('/feedback/stats/overview')
}

// 评论 API
export const commentApi = {
  submit: (data) => api.post('/comments/analyze', data),
  analyzeAsync: (data) => api.post('/comments/analyze-async', data),
  pollResult: (taskId) => api.get(`/comments/result/${taskId}`)
}

// 模型能力 API（公开，无需登录）
// 提交页在登录前就要知道哪些模型可用，所以这个接口必须公开
export const modelApi = {
  capabilities: () => api.get('/models/capabilities')
}

// 收藏 API（需要登录；状态查询用 silent，未登录时不跳转）
export const favoriteApi = {
  add: (movieId) => api.post(`/favorites/${movieId}`),
  remove: (movieId) => api.delete(`/favorites/${movieId}`),
  list: () => api.get('/favorites'),
  status: (movieId) => api.get(`/favorites/${movieId}/status`, { silent: true })
}

// 片单 API（需要登录）—— 业务扩展：把多部影片作为集合来对比分析
export const playlistApi = {
  list: () => api.get('/playlists'),
  create: (data) => api.post('/playlists', data),
  detail: (id) => api.get(`/playlists/${id}`),
  update: (id, data) => api.put(`/playlists/${id}`, data),
  remove: (id) => api.delete(`/playlists/${id}`),
  addItem: (id, movieId) => api.post(`/playlists/${id}/items`, { movieId }),
  removeItem: (id, movieId) => api.delete(`/playlists/${id}/items/${movieId}`)
}

// 报告导出。
//
// 用 window.open / <a href> 直接下载而不是 axios 拿 blob：
// 报告是 GET + 附件响应，浏览器原生就能处理，
// 走 axios 反而要手动拼 Content-Disposition 里的中文文件名（容易乱码）。
// 但带鉴权的片单报告必须用 axios（要加 Authorization 头），见 FavoritesPage 的用法。
export const reportApi = {
  // 下载地址走 API_ORIGIN：Pages 版前端与后端不同源，
  // 写死 '/api/...' 会请求到 github.io 上（404），必须拼上后端的绝对地址。
  movieUrl: (movieId) => `${API_ORIGIN}/api/reports/movies/${movieId}`,
  playlistUrl: (playlistId) => `${API_ORIGIN}/api/reports/playlists/${playlistId}`,
  // 需要鉴权的下载：返回 blob
  downloadPlaylist: (playlistId) =>
    api.get(`/reports/playlists/${playlistId}`, { responseType: 'blob' })
}

// 管理 API（需管理员权限）
export const adminApi = {
  setEnabled: (userId, enabled) => api.put(`/admin/users/${userId}/enabled`, null, { params: { enabled } }),
  resetPassword: (userId, newPassword) => api.put(`/admin/users/${userId}/password`, { newPassword }),
  crawlerTasks: () => api.get('/admin/crawler/tasks'),
  triggerCrawler: (data) => api.post('/admin/crawler/trigger', data),
  rerunAll: () => api.post('/admin/analysis/rerun-all'),
  overview: () => api.get('/admin/overview'),
  // 模型管理：能力/就绪状态与全库分析口径
  modelCapabilities: () => api.get('/admin/model/capabilities'),
  // 评测（论文实验章节的数据出口）
  // 注意：L1 单条约 3.6 秒，240 条要十几分钟 —— 所以评测接口有同步/异步两条路，
  // 页面按后端估算耗时自动选，不让用户自己判断该点哪个。
  evalSet: () => api.get('/admin/evaluation/eval-set'),
  evalCompare: (data) => api.post('/admin/evaluation/compare', data),
  evalCompareAsync: (data) => api.post('/admin/evaluation/compare-async', data),
  evalJob: (taskId) => api.get(`/admin/evaluation/job/${taskId}`),
  evalTheta: (data) => api.post('/admin/evaluation/theta', data),
  // 方面级评测：在人工复核过的标注集上算 per-aspect P/R/F1（含隐式方面检出率）
  // config 可覆盖 timeout —— L1 全量 287 条约 10–15 分钟，默认 10 秒必超时
  evalAspect: (data, config) => api.post('/admin/evaluation/aspect', data, config),
  // 方面级评测异步版：L1 太慢，必须后台跑 + 轮询
  evalAspectAsync: (data) => api.post('/admin/evaluation/aspect-async', data),
  evalAspectJob: (taskId) => api.get(`/admin/evaluation/aspect-job/${taskId}`),
  // 完整版分词模型（可选增强，未下载时自动降级 portable）
  // 下载改为后端异步执行，接口立即返回，因此不需要超长 timeout
  modelStatus: () => api.get('/admin/model/status'),
  downloadModel: () => api.post('/admin/model/download')
}
