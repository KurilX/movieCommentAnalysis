<template>
  <div class="admin page">
    <!-- 管理后台的共用页头。
         四个后台页面各自写过一遍导航，结果是四份不同步的样式与高亮逻辑。
         抽成组件后：导航项只在这里维护，各页面只管标题与内容。 -->
    <header class="admin-head">
      <p class="kicker">{{ kicker }}</p>
      <h1 class="h-display admin-title">{{ title }}</h1>
      <nav class="admin-nav">
        <router-link
          v-for="item in navItems"
          :key="item.to"
          :to="item.to"
          :aria-current="isActive(item) ? 'page' : null"
        >{{ item.label }}</router-link>
      </nav>
    </header>

    <slot />
  </div>
</template>

<script setup>
import { useRoute } from 'vue-router'

defineProps({
  kicker: { type: String, default: '管理后台' },
  title: { type: String, required: true }
})

const route = useRoute()

const navItems = [
  { to: '/admin', label: '总览', exact: true },
  { to: '/admin/data', label: '数据' },
  { to: '/admin/crawler', label: '爬虫' },
  { to: '/admin/evaluation', label: '评测' }
]

/**
 * 高亮判定。
 *
 * /admin 是前缀式路径，会让 /admin/data 也命中「总览」。
 * 所以总览用精确匹配，其余用精确匹配即可（它们没有子页面）。
 */
const isActive = (item) => route.path === item.to
</script>

<style scoped>
.admin-head { padding-top: var(--sp-6); }

.admin-title { font-size: 34px; }

.admin-nav {
  display: flex;
  gap: var(--sp-5);
  margin-top: var(--sp-4);
  padding-bottom: var(--sp-3);
  border-bottom: 2px solid var(--ink);
  font-size: 12.5px;
  letter-spacing: 0.09em;
  flex-wrap: wrap;
}

.admin-nav a {
  text-decoration: none;
  color: var(--ink-2);
  padding-bottom: 4px;
  border-bottom: 2px solid transparent;
  white-space: nowrap;
}

.admin-nav a:hover { color: var(--ink); }

.admin-nav a[aria-current="page"] {
  color: var(--ink);
  border-bottom-color: var(--accent);
}
</style>
