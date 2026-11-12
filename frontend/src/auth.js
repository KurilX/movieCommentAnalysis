/**
 * 全局登录状态。
 *
 * 为什么需要它：原实现只在 localStorage 里存了 token 和 user，
 * 但**没有任何响应式载体** —— 导航栏硬编码了「登录」两个字，
 * 登录成功后界面毫无变化，用户以为没登上。这是真实的可用性缺陷。
 *
 * 这里同时解决三件事：
 * 1. 单一真相源：token/user 读写都走这里，不在各处直接碰 localStorage
 * 2. 响应式：isLoggedIn 变化时导航栏自动更新，不需要刷新页面
 * 3. 过期自愈：token 存在但 /auth/me 失败时清掉，避免"看起来登录了但处处 401"
 *
 * 注意：这不是安全边界。真正的鉴权在后端，前端状态只影响界面显示。
 */
import { ref, computed } from 'vue'

const TOKEN_KEY = 'token'
const USER_KEY = 'user'

function readUser() {
  try {
    const raw = localStorage.getItem(USER_KEY)
    return raw ? JSON.parse(raw) : null
  } catch (e) {
    // 存量脏数据（比如手写过 localStorage）不该让整个应用白屏
    localStorage.removeItem(USER_KEY)
    return null
  }
}

const token = ref(localStorage.getItem(TOKEN_KEY) || '')
const user = ref(readUser())

export const authState = {
  token,
  user,
  isLoggedIn: computed(() => !!token.value),
  username: computed(() => user.value?.username || ''),
  isAdmin: computed(() => user.value?.role === 'ADMIN' || user.value?.admin === true),

  /** 登录成功时写入。token 与 user 必须一起更新，否则界面会半边新旧。 */
  setSession(newToken, newUser) {
    token.value = newToken || ''
    user.value = newUser || null
    if (newToken) {
      localStorage.setItem(TOKEN_KEY, newToken)
    } else {
      localStorage.removeItem(TOKEN_KEY)
    }
    if (newUser) {
      localStorage.setItem(USER_KEY, JSON.stringify(newUser))
    } else {
      localStorage.removeItem(USER_KEY)
    }
  },

  clear() {
    token.value = ''
    user.value = null
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(USER_KEY)
  }
}
