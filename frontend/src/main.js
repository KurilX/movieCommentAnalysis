import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
// 设计系统要在 Element 之后引入：它覆盖 EP 的变量与圆角/投影，
// 顺序反了会被组件库默认样式盖回去（圆角会回来）。
import './styles/design-system.css'
import App from './App.vue'
import router from './router'
import { authState } from './auth'

// 注意：这里**不要**提前调用 idle.js 的 armIdle()。
// 那样会在首屏渲染（20×5 矩阵，主线程被占 1.6s）期间就把 .bars-ready 加上，
// 数据条在动画还没轮到绘制时就开始跑，等空闲下来时它已经跑完 ——
// 而数字那时才起跑，于是出现「柱子 80%、数字 50」的脱节画面。
// 正确做法是让第一个 CountUp 在挂载后懒触发 whenIdle()，
// 那一刻才是「数据已渲染完、主线程真的空下来了」。

/**
 * 启动时校验一次登录态。
 *
 * 解决的问题：localStorage 里的 token 可能已过期（JWT 有有效期）或已被后端作废。
 * 那种情况下导航栏会显示"已登录"，但点任何需要权限的功能都 401、被踢去登录页 ——
 * 用户看到的是"我明明登录了却处处被拦"，这正是本次要修的体验问题之一。
 *
 * 用 /auth/me 校验：它需要认证，200 表示 token 有效。
 * 失败就清掉本地状态，让界面从"未登录"开始，行为与真实状态一致。
 *
 * silent 是必须的：不走 401 拦截器的跳转 ——
 * 启动校验失败时安静清掉即可，用户可能只是想浏览公开页面。
 */
async function validateSession() {
  if (!authState.token.value) {
    return
  }
  try {
    const { default: api } = await import('./api')
    const { data } = await api.get('/auth/me', { silent: true })
    // 后端返回的用户信息是最新的（角色可能在后台被改过），以它为准
    const u = data.user || data
    if (u && (u.username || u.id)) {
      authState.setSession(authState.token.value, u)
    }
  } catch (e) {
    authState.clear()
  }
}

const app = createApp(App)
app.use(ElementPlus).use(router)

// 等校验完再挂载：否则会先闪一下"已登录"再变"未登录"
validateSession().finally(() => {
  app.mount('#app')
})
