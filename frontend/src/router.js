/**
 * 路由实例单独一个模块。
 *
 * 为什么从 main.js 抽出来：api.js 的 401 拦截器需要做软跳转（router.push），
 * 但 main.js 里又 import 了 api（入口会加载 axios 配置），
 * 直接互相 import 会形成循环依赖。抽到 router.js 后两边都只依赖它，没有环。
 */
import { createRouter, createWebHistory } from 'vue-router'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'home', component: () => import('./pages/HomePage.vue') },
    { path: '/movie/:id', name: 'movie-detail', component: () => import('./pages/MovieDetailPage.vue') },
    { path: '/submit', name: 'submit', component: () => import('./pages/SubmitPage.vue') },
    { path: '/login', name: 'login', component: () => import('./pages/LoginPage.vue') },
    { path: '/register', name: 'register', component: () => import('./pages/RegisterPage.vue') },
    { path: '/admin', name: 'admin-dashboard', component: () => import('./pages/admin/DashboardPage.vue') },
    { path: '/admin/crawler', name: 'admin-crawler', component: () => import('./pages/admin/CrawlerPage.vue') },
    { path: '/admin/data', name: 'admin-data', component: () => import('./pages/admin/DataPage.vue') },
    { path: '/admin/evaluation', name: 'admin-evaluation', component: () => import('./pages/admin/EvaluationPage.vue') }
  ]
})

export default router
