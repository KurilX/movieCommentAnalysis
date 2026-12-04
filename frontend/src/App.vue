<template>
  <div class="app-shell">
    <!-- 报头：全站固定的刊头区。
         原来是 Element Plus 的横向 el-menu，带默认蓝的下划线高亮。
         改成印刷品式的报头：左侧刊名（衬线）+ 右侧等宽字导航，
         当前项用 2px 下划线而不是填色块 —— 深色块会抢走数据的视觉权重。 -->
    <header class="masthead">
      <router-link to="/" class="wordmark">
        影评方面级情感分析
        <small>movie sentiment · aspect level</small>
      </router-link>

      <nav class="nav">
        <router-link to="/" :aria-current="isActive('/') ? 'page' : null">首页</router-link>
        <router-link to="/submit" :aria-current="isActive('/submit') ? 'page' : null">
          评论分析
        </router-link>
        <router-link to="/rankings" :aria-current="isActive('/rankings') ? 'page' : null">
          榜单
        </router-link>
        <!-- 管理后台与评测对所有人可见 —— 与原实现一致。
             ⚠️ 别给这两项加 v-if="isAdmin"：那是把「入口可见」和「权限校验」混为一谈。
             原代码一直是公开入口（未授权进去会被后端 403 挡，这才是该拦的地方）。
             2026-11-16 重构时误加了 isAdmin 条件，导致评测入口对未登录用户消失。 -->
        <router-link to="/admin" :aria-current="isActive('/admin') ? 'page' : null">
          管理后台
        </router-link>
        <router-link to="/admin/evaluation" :aria-current="isActive('/admin/evaluation') ? 'page' : null">
          评测
        </router-link>

        <!-- 我的收藏：只有登录后才有意义，所以跟着 isLoggedIn 走。
             注意它与「管理后台/评测」不同 —— 那两个是公开入口（未授权由后端 403 拦），
             而收藏对未登录用户根本不存在，显示出来只会点了 401。 -->
        <router-link
          v-if="isLoggedIn"
          to="/favorites"
          :aria-current="isActive('/favorites') ? 'page' : null"
        >我的收藏</router-link>
        <router-link
          v-if="isLoggedIn"
          to="/playlists"
          :aria-current="isActive('/playlists', true) ? 'page' : null"
        >我的片单</router-link>

        <template v-if="!isLoggedIn">
          <router-link to="/login" class="nav-login">登录</router-link>
          <router-link to="/register" class="nav-register">注册</router-link>
        </template>

        <!-- 已登录：名字 + 退出。退出用按钮而不是路由项，
             因为它是一个动作，不是导航目的地。 -->
        <span v-else class="nav-user">
          <span class="nav-name">{{ displayName }}</span>
          <span v-if="isAdmin" class="nav-role">管理员</span>
          <button type="button" class="nav-logout" @click="handleLogout">退出</button>
        </span>
      </nav>
    </header>

    <main class="app-main">
      <!-- 路由切换：整页淡入 + 轻微上抬。
           为什么不做左右滑动：这套设计是「翻页」而不是「层级推进」，
           滑动会暗示层级关系，而这里所有页面是并列的。
           mode="out-in" 是必须的 —— 默认同时进出会出现两页重叠的一帧。 -->
      <router-view v-slot="{ Component }">
        <transition name="page" mode="out-in">
          <component :is="Component" />
        </transition>
      </router-view>
    </main>

    <footer class="app-foot">
      <span>本科毕业设计 · 基于方面级情感分析的电影评论分析系统</span>
      <span class="foot-models">L0 规则 / L2 ONNX / L1 大模型</span>
    </footer>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { authState } from './auth'

const route = useRoute()
const router = useRouter()

const isLoggedIn = authState.isLoggedIn
const isAdmin = authState.isAdmin
const displayName = computed(() => authState.username.value || '我的账户')

/**
 * 导航高亮。
 *
 * two 种匹配方式：
 * - 精确（默认）：route.path === path。用于 /favorites、/playlists 这类叶子页。
 * - 前缀（prefix=true）：path 或其子路径都算命中。用于 /playlists/:id
 *   这种「列表 + 详情」的组合，进详情页时列表项仍要高亮。
 *
 * ⚠️ 不要用「只要有子路径就高亮」的通用规则：/admin 会因此命中 /admin/evaluation，
 * 两个导航项同时高亮。需要独占的页面必须按精确匹配处理。
 */
const isActive = (path, prefix = false) =>
  prefix ? route.path === path || route.path.startsWith(path + '/') : route.path === path

const handleLogout = () => {
  authState.clear()
  ElMessage.success('已退出登录')
  if (route.path.startsWith('/admin')) {
    router.push('/')
  }
}
</script>

<style scoped>
.app-shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

/* 报头：底边一条细线，不要投影 */
.masthead {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-7);
  max-width: var(--page-max);
  margin: 0 auto;
  width: 100%;
  padding: var(--sp-5) var(--page-pad) var(--sp-4);
  border-bottom: 1px solid var(--rule);
}

.wordmark {
  font-family: var(--serif);
  font-size: 21px;
  line-height: 1.15;
  letter-spacing: 0.02em;
  text-decoration: none;
  color: var(--ink);
  white-space: nowrap;
  flex-shrink: 0;
}

.wordmark small {
  display: block;
  font-family: var(--mono);
  font-size: 9px;
  letter-spacing: 0.26em;
  color: var(--ink-3);
  margin-top: 4px;
  text-transform: uppercase;
}

.nav {
  display: flex;
  align-items: center;
  gap: var(--sp-5);
  font-size: 12.5px;
  letter-spacing: 0.09em;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.nav a {
  text-decoration: none;
  color: var(--ink-2);
  padding-bottom: 5px;
  border-bottom: 2px solid transparent;
  white-space: nowrap;
}

.nav a:hover { color: var(--ink); }

.nav a[aria-current="page"] {
  color: var(--ink);
  border-bottom-color: var(--ink);
}

.nav-login { color: var(--ink-2); }

.nav-register {
  border: 1px solid var(--rule-strong);
  padding: 4px 12px !important;
  border-bottom-width: 1px !important;
}

.nav-register:hover { border-color: var(--ink); }

.nav-user {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  padding-left: var(--sp-5);
  border-left: 1px solid var(--rule);
  color: var(--ink-2);
}

.nav-name { color: var(--ink); }

.nav-role {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.12em;
  color: var(--accent);
  border: 1px solid var(--accent);
  padding: 1px 5px;
  text-transform: uppercase;
}

.nav-logout {
  font-family: var(--sans);
  font-size: 12.5px;
  letter-spacing: 0.09em;
  color: var(--ink-3);
  background: none;
  border: 0;
  padding: 0 0 5px;
  cursor: pointer;
  border-bottom: 2px solid transparent;
}

.nav-logout:hover { color: var(--ink); border-bottom-color: var(--rule-strong); }

.app-main { flex: 1; }

/* 路由切换过渡：进入时上抬 8px 淡入，离开时只淡出（不动方向）。
   ⚠️ 只过渡 opacity 与 transform —— 过渡 height 会触发整页重排，
   在维度矩阵这种大表上能明显卡一下。 */
.page-enter-active {
  transition: opacity var(--dur-3) var(--ease-out),
              transform var(--dur-3) var(--ease-out);
}

.page-leave-active {
  transition: opacity var(--dur-1) var(--ease-out);
}

.page-enter-from {
  opacity: 0;
  transform: translateY(8px);
}

.page-leave-to { opacity: 0; }

.app-foot {
  max-width: var(--page-max);
  margin: var(--sp-8) auto 0;
  width: 100%;
  padding: var(--sp-4) var(--page-pad) var(--sp-6);
  border-top: 1px solid var(--rule);
  display: flex;
  justify-content: space-between;
  gap: var(--sp-4);
  font-family: var(--mono);
  font-size: 10.5px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  text-transform: uppercase;
}

@media (max-width: 900px) {
  .masthead { flex-direction: column; align-items: flex-start; gap: var(--sp-4); }
  .nav { justify-content: flex-start; }
  .app-foot { flex-direction: column; gap: 6px; }
}
</style>
