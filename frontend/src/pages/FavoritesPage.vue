<template>
  <div class="fav-page">
    <!-- 个人中心页头：这个页面是「我的」视角，所以先明确是谁 -->
    <header class="page fav-head">
      <div class="head-main">
        <p class="kicker">个人中心 · 我的收藏</p>
        <h1 class="h-display head-title">我看过的片子</h1>
        <p class="lede head-lede">
          收藏会记在这里，按收藏时间倒序。点任意一张回到它的维度分析。
        </p>
      </div>

      <!-- 账号块：显示当前登录身份，退出也放这里（而不是只靠导航栏） -->
      <aside class="account-box">
        <p class="kicker">当前账号</p>
        <p class="acct-name">{{ displayName }}</p>
        <p class="acct-role" v-if="isAdmin">管理员</p>
        <button type="button" class="btn-ghost acct-logout" @click="handleLogout">
          退出登录
        </button>
      </aside>
    </header>

    <!-- 统计条：收藏数 + 平均好评率，让这一页也有「数据」而不只是列表 -->
    <section class="page" v-if="favorites.length">
      <dl class="fav-stats">
        <div>
          <dt>已收藏</dt>
          <dd>{{ favorites.length }}<span class="unit">部</span></dd>
        </div>
        <div>
          <dt>收藏片平均好评率</dt>
          <dd>{{ avgRate }}<span class="unit">%</span></dd>
        </div>
        <div>
          <dt>其中好评率最高</dt>
          <dd class="best-name">{{ bestOne }}</dd>
        </div>
      </dl>
    </section>

    <!-- 列表 -->
    <section class="page fav-body">
      <div class="section-head">
        <p class="kicker">收藏列表 · 按收藏时间倒序</p>
        <div class="sortline">
          <span>排序</span>
          <button
            v-for="opt in sortOptions"
            :key="opt.key"
            type="button"
            :aria-current="sortBy === opt.key ? 'true' : null"
            @click="sortBy = opt.key"
          >{{ opt.label }}</button>
        </div>
      </div>

      <p v-if="loading" class="state-note">加载中…</p>

      <div v-else-if="loadError" class="state-empty">
        <p>收藏列表加载失败</p>
        <small>{{ loadError }}</small>
      </div>

      <!-- 空状态要给出下一步，而不是只说「暂无数据」 -->
      <div v-else-if="!favorites.length" class="state-empty">
        <p>还没有收藏任何影片</p>
        <small>在任意影片详情页点「收藏这部片」就会出现在这里</small>
        <p style="margin-top:var(--sp-4)">
          <router-link to="/" class="btn-ink">去首页挑一部</router-link>
        </p>
      </div>

      <div v-else class="fav-list reveal-seq">
        <article
          v-for="(f, i) in sortedFavorites"
          :key="f.movieId"
          class="fav-row"
          :style="{ '--i': Math.min(i, 12) }"
        >
          <span class="fav-idx">{{ String(i + 1).padStart(2, '0') }}</span>

          <router-link :to="`/movie/${f.movieId}`" class="fav-poster">
            <img v-if="f.posterUrl" :src="assetUrl(f.posterUrl)" :alt="f.title || f.movieId">
            <span v-else class="poster-fallback">无封面</span>
          </router-link>

          <div class="fav-info">
            <router-link :to="`/movie/${f.movieId}`" class="fav-title">
              {{ splitTitle(f.title).zh || '（影片已不存在）' }}
            </router-link>
            <p class="fav-en" v-if="splitTitle(f.title).en">{{ splitTitle(f.title).en }}</p>
            <p class="fav-meta">
              <span v-if="f.available">{{ f.commentCount }} 条影评</span>
              <span v-else class="gone">该影片已从库中移除，收藏记录仍保留</span>
            </p>
          </div>

          <div class="fav-rate" v-if="f.available">
            <span class="rate-num">{{ (f.positiveRate * 100).toFixed(1) }}</span>
            <span class="rate-unit">% 好评率</span>
          </div>
          <div class="fav-rate" v-else><span class="rate-unit">—</span></div>

          <div class="fav-actions">
            <router-link :to="`/movie/${f.movieId}`" class="link-btn">查看分析</router-link>
            <button type="button" class="link-btn danger" @click="remove(f)">
              取消收藏
            </button>
          </div>
        </article>
      </div>
    </section>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { favoriteApi, assetUrl } from '../api'
import { authState } from '../auth'

const router = useRouter()

const loading = ref(true)
const loadError = ref('')
const favorites = ref([])
const sortBy = ref('recent')

const displayName = computed(() => authState.username.value || '我的账户')
const isAdmin = authState.isAdmin

const sortOptions = [
  { key: 'recent', label: '收藏时间' },
  { key: 'rate', label: '好评率' },
  { key: 'title', label: '片名' }
]

const splitTitle = (t) => {
  if (!t) return { zh: '', en: '' }
  const i = t.search(/[A-Za-z]/)
  if (i <= 0) return { zh: t, en: '' }
  return { zh: t.slice(0, i).trim(), en: t.slice(i).trim() }
}

/**
 * 排序。
 *
 * 后端已按收藏时间倒序返回，所以 recent 直接沿用原顺序，
 * 不再按 createdAt 重排 —— 一是省一次解析，二是时间相同（批量导入）
 * 时能保持稳定顺序。
 */
const sortedFavorites = computed(() => {
  const list = [...favorites.value]
  switch (sortBy.value) {
    case 'rate':
      return list.sort((a, b) => (b.positiveRate || 0) - (a.positiveRate || 0))
    case 'title':
      return list.sort((a, b) =>
        splitTitle(a.title).zh.localeCompare(splitTitle(b.title).zh, 'zh'))
    default:
      return list
  }
})

/** 平均好评率：只算仍存在的影片，避免被「已移除」的 0% 拉低。 */
const avgRate = computed(() => {
  const alive = favorites.value.filter(f => f.available && f.positiveRate > 0)
  if (!alive.length) return '0.0'
  const sum = alive.reduce((s, f) => s + f.positiveRate, 0)
  return ((sum / alive.length) * 100).toFixed(1)
})

const bestOne = computed(() => {
  const alive = favorites.value.filter(f => f.available)
  if (!alive.length) return '—'
  const best = alive.reduce((a, b) => (b.positiveRate > a.positiveRate ? b : a))
  return splitTitle(best.title).zh
})

const load = async () => {
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await favoriteApi.list()
    favorites.value = data.favorites || []
  } catch (e) {
    // 未登录时后端返回 401，拦截器会导去登录页，这里只兜其他错误
    if (e.response?.status !== 401) {
      loadError.value = e.response?.data?.error || '请检查后端服务是否已启动'
    }
  } finally {
    loading.value = false
  }
}

const remove = async (f) => {
  try {
    await favoriteApi.remove(f.movieId)
    // 就地移除，不整页重载 —— 用户刚点的这条消失是最直接的反馈
    favorites.value = favorites.value.filter(x => x.movieId !== f.movieId)
    ElMessage.success('已取消收藏')
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '取消收藏失败')
  }
}

const handleLogout = () => {
  authState.clear()
  ElMessage.success('已退出登录')
  router.push('/')
}

onMounted(load)
</script>

<style scoped>
.fav-page { padding-bottom: var(--sp-8); }

/* ---------- 页头 ---------- */
.fav-head {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 260px;
  gap: var(--sp-7);
  align-items: start;
  padding-top: var(--sp-7);
  padding-bottom: var(--sp-5);
  border-bottom: 2px solid var(--ink);
}

.head-title { max-width: 18ch; }
.head-lede { margin-top: var(--sp-4); }

.account-box {
  border: 1px solid var(--rule-strong);
  padding: var(--sp-4);
}

.acct-name {
  font-family: var(--serif);
  font-size: 22px;
  margin: 0 0 var(--sp-2);
}

.acct-role {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.12em;
  text-transform: uppercase;
  color: var(--accent);
  margin: 0 0 var(--sp-3);
}

.acct-logout { width: 100%; margin-top: var(--sp-2); }

/* ---------- 统计条 ---------- */
.fav-stats {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  border-bottom: 1px solid var(--rule);
  margin: 0;
}

.fav-stats > div {
  padding: var(--sp-5) var(--sp-5) var(--sp-5) 0;
  border-right: 1px solid var(--rule);
  min-width: 0;
}

.fav-stats > div:last-child { border-right: 0; }

.fav-stats dt {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin-bottom: var(--sp-3);
}

.fav-stats dd {
  margin: 0;
  font-family: var(--serif);
  font-size: 48px;
  line-height: 0.95;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.03em;
}

.fav-stats dd.best-name {
  font-size: 26px;
  line-height: 1.2;
  letter-spacing: 0;
  word-break: break-word;
}

/* ---------- 列表 ---------- */
.fav-body { padding-top: var(--sp-6); }

.fav-list { border-top: 2px solid var(--ink); }

.fav-row {
  display: grid;
  grid-template-columns: 44px 92px minmax(0, 1fr) 130px 160px;
  gap: var(--sp-5);
  align-items: center;
  padding: var(--sp-4) 0;
  border-bottom: 1px solid var(--rule);
  transition: background-color var(--dur-2) var(--ease-out);
}

.fav-row:hover { background: var(--paper-2); }

.fav-idx {
  font-family: var(--mono);
  font-size: 11px;
  color: var(--ink-3);
}

/* 92×129 而不是 62×88：早期占位海报是「片名写在海报上」的设计，
   缩小到 62px 宽时上面的字完全糊掉，只剩一个色块。
   现在换成了真实海报，这个尺寸仍然合适 —— 92px 恰好能看清海报画面。 */
.fav-poster {
  display: block;
  width: 92px;
  height: 129px;
  background: var(--paper-2);
  overflow: hidden;
}

.fav-poster img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  /* 悬停时照片极轻微放大。1.03 是上限 —— 再大就变成图库网站的语汇了。 */
  transition: transform var(--dur-2) var(--ease-out);
}

.fav-poster:hover img { transform: scale(1.03); }

.poster-fallback {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  font-family: var(--mono);
  font-size: 9px;
  color: var(--ink-3);
}

.fav-info { min-width: 0; }

.fav-title {
  font-family: var(--serif);
  font-size: 19px;
  font-weight: 600;
  line-height: 1.35;
  color: var(--ink);
  text-decoration: none;
}

.fav-title:hover { color: var(--accent); }

.fav-en {
  font-size: 12px;
  color: var(--ink-3);
  margin: 3px 0 0;
}

.fav-meta {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.08em;
  color: var(--ink-3);
  text-transform: uppercase;
  margin: var(--sp-2) 0 0;
}

.fav-meta .gone { color: var(--accent); text-transform: none; letter-spacing: 0.02em; }

.fav-rate {
  display: flex;
  align-items: baseline;
  gap: 3px;
  justify-content: flex-end;
}

.rate-num {
  font-family: var(--serif);
  font-size: 30px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
}

.rate-unit { font-size: 10.5px; color: var(--ink-3); white-space: nowrap; }

.fav-actions {
  display: flex;
  gap: var(--sp-4);
  justify-content: flex-end;
  flex-wrap: wrap;
}

.link-btn {
  font-family: var(--sans);
  font-size: 12px;
  letter-spacing: 0.04em;
  background: none;
  border: 0;
  border-bottom: 1px solid var(--rule-strong);
  padding: 0 0 1px;
  cursor: pointer;
  color: var(--ink-2);
  text-decoration: none;
  white-space: nowrap;
}

.link-btn:hover { color: var(--ink); border-bottom-color: var(--ink); }

.link-btn.danger { color: var(--ink-3); }
.link-btn.danger:hover { color: var(--accent); border-bottom-color: var(--accent); }

/* ---------- 响应式 ---------- */
@media (max-width: 1100px) {
  .fav-head { grid-template-columns: 1fr; gap: var(--sp-5); }
  .account-box { max-width: 320px; }
  .fav-stats dd { font-size: 36px; }
  .fav-row {
    grid-template-columns: 40px 92px minmax(0, 1fr) 110px;
    gap: var(--sp-4);
  }
  .fav-actions { grid-column: 2 / -1; justify-content: flex-start; margin-top: var(--sp-2); }
}

@media (max-width: 700px) {
  .fav-stats { grid-template-columns: 1fr; }
  .fav-stats > div { border-right: 0; border-bottom: 1px solid var(--rule); }
  .fav-stats dd { font-size: 30px; }
  .fav-row { grid-template-columns: 92px minmax(0, 1fr); }
  .fav-idx { display: none; }
  .fav-rate { grid-column: 2; justify-content: flex-start; }
}
</style>
