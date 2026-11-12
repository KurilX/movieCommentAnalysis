import axios from 'axios'
import { authState } from './auth'

const api = axios.create({
  baseURL: '/api',
  timeout: 10000
})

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
  detail: (id) => api.get(`/movies/${id}`),
  analyze: (id) => api.get(`/movies/${id}/analyze`),
  keywords: (id) => api.get(`/movies/${id}/keywords`),
  // 观影建议：把分析数据转成"值不值得看"的结论（推荐与否、亮点短板、适合人群）
  advice: (id) => api.get(`/movies/${id}/advice`)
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
  evalAspect: (data) => api.post('/admin/evaluation/aspect', data),
  // 完整版分词模型（可选增强，未下载时自动降级 portable）
  // 下载改为后端异步执行，接口立即返回，因此不需要超长 timeout
  modelStatus: () => api.get('/admin/model/status'),
  downloadModel: () => api.post('/admin/model/download')
}
