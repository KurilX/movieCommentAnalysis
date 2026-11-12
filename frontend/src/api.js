import axios from 'axios'

const api = axios.create({
  baseURL: '/api',
  timeout: 10000
})

// 请求拦截器：添加 JWT
api.interceptors.request.use(config => {
  const token = localStorage.getItem('token')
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
    if (error.response?.status === 401 && !silent) {
      localStorage.removeItem('token')
      localStorage.removeItem('user')
      window.location.href = '/login'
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
  keywords: (id) => api.get(`/movies/${id}/keywords`)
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
