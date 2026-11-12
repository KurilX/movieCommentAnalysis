<template>
  <el-container>
    <el-header class="app-header">
      <el-menu mode="horizontal" :router="true" :default-active="activeIndex" :ellipsis="false"
        class="app-menu">
        <el-menu-item index="/">首页</el-menu-item>
        <el-menu-item index="/submit">评论分析</el-menu-item>
        <el-menu-item index="/admin">管理后台</el-menu-item>
        <el-menu-item index="/admin/evaluation">评测</el-menu-item>

        <div class="menu-spacer" />

        <!-- 未登录：只显示登录/注册 -->
        <template v-if="!isLoggedIn">
          <el-menu-item index="/login">登录</el-menu-item>
          <el-menu-item index="/register">注册</el-menu-item>
        </template>

        <!-- 已登录：显示用户名 + 退出。
             原实现这里永远显示「登录」两个字，登录成功后界面毫无变化，
             用户会以为根本没登上 —— 这是本次修复的主因。 -->
        <el-sub-menu v-else index="user">
          <template #title>
            <span class="user-name">{{ displayName }}</span>
            <el-tag v-if="isAdmin" size="small" type="danger" class="ml6">管理员</el-tag>
          </template>
          <el-menu-item index="/submit">提交评论</el-menu-item>
          <el-menu-item v-if="isAdmin" index="/admin">管理后台</el-menu-item>
          <el-menu-item divided @click="handleLogout">退出登录</el-menu-item>
        </el-sub-menu>
      </el-menu>
    </el-header>
    <el-main>
      <router-view />
    </el-main>
  </el-container>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { authState } from './auth'

const route = useRoute()
const router = useRouter()

const activeIndex = computed(() => route.path)
const isLoggedIn = authState.isLoggedIn
const isAdmin = authState.isAdmin
const displayName = computed(() => authState.username.value || '我的账户')

const handleLogout = () => {
  authState.clear()
  ElMessage.success('已退出登录')
  // 退出后如果停在需要权限的页面，回首页；其他页面留在原地
  if (route.path.startsWith('/admin')) {
    router.push('/')
  }
}
</script>

<style scoped>
.app-header {
  padding: 0;
  border-bottom: 1px solid #ebeef5;
}
.app-menu {
  border-bottom: none;
}
/* 把用户区推到右边，和导航区分开 */
.menu-spacer {
  flex: 1;
}
.user-name {
  margin-right: 2px;
}
.ml6 {
  margin-left: 6px;
}
</style>
