<template>
  <div class="register-page">
    <el-card class="register-card">
      <template #header>
        <h2>注册</h2>
      </template>
      <el-form :model="form" label-width="80px">
        <el-form-item label="用户名">
          <el-input v-model="form.username" placeholder="请输入用户名" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="form.password" type="password" placeholder="请输入密码（至少6位）" />
        </el-form-item>
        <el-form-item label="确认密码">
          <el-input v-model="form.confirmPassword" type="password" placeholder="请再次输入密码" />
        </el-form-item>
        <el-button type="primary" :loading="loading" @click="handleRegister" style="width: 100%">
          注册
        </el-button>
      </el-form>
      <div class="links">
        已有账号？<router-link to="/login">立即登录</router-link>
      </div>
    </el-card>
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
  // 原实现在密码不一致时直接 return，界面上一句提示都没有 ——
  // 用户只会觉得"点了没反应"。所有失败路径都必须给反馈。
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
    // 所以这里**紧接着自动登录一次**，让用户注册完直接就是登录态 ——
    // 否则注册完跳到登录页再输一遍密码，是白跑一趟。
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
.register-page {
  display: flex;
  justify-content: center;
  align-items: center;
  min-height: 60vh;
}
.register-card { width: 400px; }
.links { text-align: center; margin-top: 15px; }
</style>
