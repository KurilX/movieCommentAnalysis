<template>
  <div class="auth-page page">
    <div class="auth-grid">
      <section class="auth-intro">
        <p class="kicker">注册</p>
        <h1 class="h-display auth-title">建个账号，<br>把分析结果留下来。</h1>
        <p class="lede auth-lede">
          注册后可以收藏影片、提交影评做实时分析，并在详情页看到自己写过的那条。
          注册成功会自动登录，不用再输一遍密码。
        </p>
      </section>

      <section class="auth-form">
        <form @submit.prevent="handleRegister">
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
              autocomplete="new-password"
              placeholder="至少 6 位"
            >
          </label>

          <label class="form-field">
            <span class="form-label">确认密码</span>
            <input
              v-model="form.confirmPassword"
              type="password"
              autocomplete="new-password"
              placeholder="请再次输入密码"
            >
          </label>

          <button type="submit" class="btn-ink auth-submit" :disabled="loading">
            {{ loading ? '注册中…' : '注册' }}
          </button>
        </form>

        <p class="auth-switch">
          已有账号？<router-link to="/login">立即登录</router-link>
        </p>
      </section>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { authApi } from '../api'
import { authState } from '../auth'

const router = useRouter()
const form = ref({ username: '', password: '', confirmPassword: '' })
const loading = ref(false)

const handleRegister = async () => {
  // 所有失败路径都必须给反馈。原实现在密码不一致时直接 return，
  // 界面上一句提示都没有 —— 用户只会觉得"点了没反应"。
  if (!form.value.username || !form.value.password) {
    ElMessage.warning('请填写用户名和密码')
    return
  }
  if (form.value.password !== form.value.confirmPassword) {
    ElMessage.error('两次输入的密码不一致')
    return
  }
  loading.value = true
  try {
    await authApi.register({
      username: form.value.username,
      password: form.value.password
    })

    // 注册接口只返回 user、不返回 token（后端不接受客户端自选角色，这是对的）。
    // 所以这里紧接着自动登录一次，让用户注册完直接就是登录态。
    const { data } = await authApi.login({
      username: form.value.username,
      password: form.value.password
    })
    authState.setSession(data.token, data.user)
    ElMessage.success('注册成功，已自动登录')
    router.replace('/')
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '注册失败')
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

.auth-title { max-width: 16ch; }
.auth-lede { margin-top: var(--sp-4); }

.auth-form {
  border-top: 2px solid var(--ink);
  padding-top: var(--sp-5);
}

.form-field {
  display: block;
  margin-bottom: var(--sp-5);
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
