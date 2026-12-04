/**
 * 路由实例单独一个模块。
 *
 * 为什么从 main.js 抽出来：api.js 的 401 拦截器需要做软跳转（router.push），
 * 但 main.js 里又 import 了 api（入口会加载 axios 配置），
 * 直接互相 import 会形成循环依赖。抽到 router.js 后两边都只依赖它，没有环。
 */
import { createRouter, createWebHistory } from 'vue-router'

/**
 * 路由 base。
 *
 * GitHub Pages 的站点挂在 `/<repo>/` 子路径下（https://kurilx.github.io/movieCommentAnalysis/），
 * 不是域名根。如果 base 还是 '/'，刷新任意深层路由（如 /movie/xxx）都会被 Pages
 * 当成不存在的文件返回 404 —— SPA 的 history 路由在静态托管上必须靠 404.html 兜底，
 * 而 Github Pages 兜底后 URL 仍是根路径，vue-router 又会匹配不上。
 *
 * 用 Vite 的 BASE_URL：构建时由 --base 决定，服务器版是 '/'，Pages 版是 '/movieCommentAnalysis/'。
 * 两边共用同一份代码，不需要分叉。
 */
const base = import.meta.env.BASE_URL || '/'

const router = createRouter({
  history: createWebHistory(base),
  routes: [
    { path: '/', name: 'home', component: () => import('./pages/HomePage.vue') },
    { path: '/movie/:id', name: 'movie-detail', component: () => import('./pages/MovieDetailPage.vue') },
    { path: '/submit', name: 'submit', component: () => import('./pages/SubmitPage.vue') },
    // 榜单：维度榜 + 结构榜（分化度、数据完备度）。公开，不需要登录。
    { path: '/rankings', name: 'rankings', component: () => import('./pages/RankingsPage.vue') },
    // 个人中心：目前只有「我的收藏」。
    // 收藏接口（favoriteApi.list）一早就有，但此前没有任何页面调用它 ——
    // 用户收藏完之后再也找不回来，等于收藏功能只写不读。
    { path: '/favorites', name: 'favorites', component: () => import('./pages/FavoritesPage.vue') },
    // 片单：业务扩展 —— 把多部影片作为集合做对比分析。
    // 详情用 /playlists/:id，列表是 /playlists（两者顺序不能反，vue-router 不会混淆，
    // 但放前面读起来更清楚）。
    { path: '/playlists', name: 'playlists', component: () => import('./pages/PlaylistsPage.vue') },
    { path: '/playlists/:id', name: 'playlist-detail', component: () => import('./pages/PlaylistDetailPage.vue') },
    { path: '/login', name: 'login', component: () => import('./pages/LoginPage.vue') },
    { path: '/register', name: 'register', component: () => import('./pages/RegisterPage.vue') },
    { path: '/admin', name: 'admin-dashboard', component: () => import('./pages/admin/DashboardPage.vue') },
    { path: '/admin/crawler', name: 'admin-crawler', component: () => import('./pages/admin/CrawlerPage.vue') },
    { path: '/admin/data', name: 'admin-data', component: () => import('./pages/admin/DataPage.vue') },
    { path: '/admin/evaluation', name: 'admin-evaluation', component: () => import('./pages/admin/EvaluationPage.vue') }
  ]
})

export default router
