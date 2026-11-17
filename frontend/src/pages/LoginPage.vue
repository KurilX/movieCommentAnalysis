<template>
  <div class="auth-page page">
    <div class="auth-grid">
      <!-- 左侧：说明。登录页是用户进入系统的第一屏，
           不该只有一张 400px 的白卡片悬在中间。 -->
      <section class="auth-intro">
        <p class="kicker">登录</p>
        <h1 class="h-display auth-title">看一部片之前，<br>先看它的五个方面。</h1>
        <p class="lede auth-lede">
          全库 20 部影片、4,002 条影评已按维度拆解并与好评率并列。
          登录后可以收藏影片、提交自己的影评做实时分析。
        </p>
        <dl class="auth-facts">
          <div>
            <dt>影评</dt>
            <dd>4,002<span class="unit">条</span></dd>
          </div>
          <div>
            <dt>影片</dt>
            <dd>20<span class="unit">部</span></dd>
          </div>
          <div>
            <dt>维度</dt>
            <dd>5<span class="unit">个</span></dd>
          </div>
        </dl>
      </section>

      <!-- 右侧：表单。label 在上、输入框只有一条底线 -->
      <section class="auth-form">
        <form @submit.prevent="handleLogin">
          <label class="form-field">
            <span class="form-label">用户名</span>
            <input
              v-model="form.username"
              type="text"
              autocomplete="username"
              placeholder="请输入用户名"
            >
          </label>

          <label class="form-field">
            <span class="form-label">密码</span>
            <input
              v-model="form.password"
              type="password"
              autocomplete="current-password"
              placeholder="请输入密码"
            >
          </label>

          <button type="submit" class="btn-ink auth-submit" :disabled="loading">
            {{ loading ? '登录中…' : '登录' }}
          </button>
        </form>

        <p class="auth-switch">
          还没有账号？<router-link to="/register">立即注册</router-link>
        </p>
      </section>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { authApi } from '../api'
import { authState } from '../auth'

const router = useRouter()
const route = useRoute()
const form = ref({ username: '', password: '' })
const loading = ref(false)

/**
 * 从 401 拦截器带过来的回跳地址。
 *
 * 拦截器把它放在 hash（`/login#redirect=/movie/xxx`）而不是 query：
 * 现有路由没配 query 透传，hash 更稳。这里两种都兼容。
 */
const readRedirect = () => {
  const hash = window.location.hash || ''
  const m = hash.match(/redirect=([^&]+)/)
  if (m) {
    try {
      return decodeURIComponent(m[1])
    } catch (e) {
      return null
    }
  }
  return route.query.redirect || null
}

const handleLogin = async () => {
  if (!form.value.username || !form.value.password) {
    ElMessage.warning('请填写用户名和密码')
    return
  }
  loading.value = true
  try {
    const { data } = await authApi.login(form.value)
    // 走 store 而不是直接写 localStorage：导航栏会立刻更新，不需要刷新
    authState.setSession(data.token, data.user)
    ElMessage.success('登录成功')

    const target = readRedirect()
    // replace 而不是 push：避免用户点浏览器后退又回到登录页
    router.replace(target && target !== '/login' ? target : '/')
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '登录失败，请检查用户名和密码')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.auth-page { padding-top: var(--sp-7); padding-bottom: var(--sp-8); }

.auth-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.1fr) minmax(0, 0.9fr);
  gap: var(--sp-8);
  align-items: start;
}

.auth-title { max-width: 18ch; }
.auth-lede { margin-top: var(--sp-4); }

/* 三个数字：不写「已收录 XXX」这种空话，直接给可核对的值 */
.auth-facts {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  border-top: 2px solid var(--ink);
  margin: var(--sp-6) 0 0;
}

.auth-facts > div {
  padding: var(--sp-4) var(--sp-4) var(--sp-4) 0;
  border-right: 1px solid var(--rule);
}

.auth-facts > div:last-child { border-right: 0; }

.auth-facts dt {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin-bottom: var(--sp-2);
}

.auth-facts dd {
  margin: 0;
  font-family: var(--serif);
  font-size: 36px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

/* ---------- 表单 ---------- */
.auth-form {
  border-top: 2px solid var(--ink);
  padding-top: var(--sp-5);
}

.form-field {
  display: block;
  margin-bottom: var(--sp-6);
}

.form-label {
  display: block;
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin-bottom: var(--sp-2);
}

.form-field input {
  width: 100%;
  border: 0;
  border-bottom: 1px solid var(--ink);
  background: transparent;
  font-family: var(--sans);
  font-size: 16px;
  color: var(--ink);
  padding: var(--sp-2) 0;
  outline: none;
}

.form-field input::placeholder { color: var(--ink-3); }

.auth-submit { width: 100%; padding: 12px; margin-top: var(--sp-2); }

.auth-switch {
  margin: var(--sp-5) 0 0;
  font-size: 13px;
  color: var(--ink-3);
  text-align: center;
}

.auth-switch a {
  color: var(--ink);
  text-decoration: none;
  border-bottom: 1px solid var(--rule-strong);
  padding-bottom: 1px;
}

.auth-switch a:hover { border-bottom-color: var(--ink); }

@media (max-width: 900px) {
  .auth-grid { grid-template-columns: 1fr; gap: var(--sp-6); }
}
</style>
