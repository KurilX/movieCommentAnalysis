<template>
  <div class="login-page">
    <el-card class="login-card">
      <template #header>
        <h2>登录</h2>
      </template>
      <el-form :model="form" label-width="80px">
        <el-form-item label="用户名">
          <el-input v-model="form.username" placeholder="请输入用户名" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="form.password" type="password" placeholder="请输入密码" />
        </el-form-item>
        <el-button type="primary" :loading="loading" @click="handleLogin" style="width: 100%">
          登录
        </el-button>
      </el-form>
      <div class="links">
        还没有账号？<router-link to="/register">立即注册</router-link>
      </div>
    </el-card>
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
 * 现有路由没配 query 透传，hash 更稳。这里两种都兼容，免得以后改成 query 后失效。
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
    // 走 store 而不是直接写 localStorage：这样导航栏会立刻更新，不需要刷新页面
    authState.setSession(data.token, data.user)
    ElMessage.success('登录成功')

    const target = readRedirect()
    // replace 而不是 push：避免用户点浏览器后退又回到登录页
    router.replace(target && target !== '/login' ? target : '/')
  } catch (e) {
    // 原实现只 console.error，界面上一句提示都没有 —— 密码错了也像"点了没反应"
    ElMessage.error(e.response?.data?.error || '登录失败，请检查用户名和密码')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  display: flex;
  justify-content: center;
  align-items: center;
  min-height: 60vh;
}
.login-card { width: 400px; }
.links { text-align: center; margin-top: 15px; }
</style>
