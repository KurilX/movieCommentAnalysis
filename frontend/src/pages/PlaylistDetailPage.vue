<template>
  <div class="pld-page">
    <div class="page crumb">
      <router-link to="/playlists">我的片单</router-link>
      <span>/</span>
      <span class="crumb-cur">{{ data?.name || '加载中' }}</span>
    </div>

    <p v-if="loading" class="page state-note">加载中…</p>

    <div v-else-if="loadError" class="page state-empty">
      <p>{{ loadError }}</p>
      <small>请检查片单是否存在，或返回上一页</small>
    </div>

    <template v-else-if="data">
      <!-- ===== 页头 ===== -->
      <header class="page pld-head">
        <div>
          <p class="kicker">片单 · {{ data.movies.length }} 部影片</p>
          <h1 class="h-display pld-title">{{ data.name }}</h1>
          <p class="pld-desc" v-if="data.description">{{ data.description }}</p>
        </div>
        <div class="head-actions">
          <button type="button" class="btn-ink" :disabled="!data.movies.length || exporting" @click="exportPdf">
            {{ exporting ? '生成中…' : '导出分析报告' }}
          </button>
        </div>
      </header>

      <!-- ===== 集合分析：这部分是整个片单的价值 ===== -->
      <section class="page pld-summary" v-if="data.movies.length">
        <dl class="sum-grid reveal-seq">
          <div class="emphasis" style="--i:0">
            <dt>片单平均好评率</dt>
            <dd>{{ (summary.avgPositiveRate * 100).toFixed(1) }}<span class="unit">%</span></dd>
            <div class="sub">按 {{ summary.availableCount }} 部有效影片计算</div>
          </div>
          <div style="--i:1">
            <dt>最强维度</dt>
            <dd class="dim-word">{{ summary.strongestDim || '—' }}</dd>
            <div class="sub">片单内均分 <b>{{ summary.strongestScore }}</b></div>
          </div>
          <div style="--i:2">
            <dt>最弱维度</dt>
            <dd class="dim-word">{{ summary.weakestDim || '—' }}</dd>
            <div class="sub">片单内均分 <b>{{ summary.weakestScore }}</b></div>
          </div>
          <div style="--i:3">
            <dt>样本不足的格子</dt>
            <dd>{{ summary.insufficientCells }}<span class="unit">/ {{ summary.totalCells }}</span></dd>
            <div class="sub">
              {{ data.movies.length }} 部 × {{ aspectCount }} 维，
              <b>{{ Math.round((summary.insufficientCells / (summary.totalCells || 1)) * 100) }}%</b> 不可引用
            </div>
          </div>
        </dl>

        <!-- 各维度在片单内的均分：横向条，暗红刻度标 50 分基准 -->
        <div class="dim-block">
          <div class="section-head">
            <p class="kicker">各维度在片单内的均分</p>
            <span class="mono-note">只统计有提及的影片</span>
          </div>
          <div class="dim-rows reveal-seq">
            <div
              v-for="(score, name, di) in summary.dimAvg"
              :key="name"
              class="dim-row"
              :style="{ '--i': di }"
            >
              <span class="dim-name">{{ name }}</span>
              <div class="bar-track dim-track">
                <div class="bar-fill" :style="{ width: score + '%' }"></div>
                <span class="bar-mid"></span>
              </div>
              <span class="dim-val">{{ score }}</span>
              <span class="dim-n">{{ summary.dimInsufficient[name] || 0 }} 部不足</span>
            </div>
          </div>
          <p class="caption">
            暗红刻度 = 50 分。贝叶斯平滑把小样本维度拉向 50，50 表示「没有信息」而非「评价中等」。
          </p>
        </div>
      </section>

      <!-- ===== 影片矩阵：这部片在这个片单里处于什么位置 ===== -->
      <section class="page pld-matrix">
        <div class="section-head">
          <p class="kicker">影片 × 维度明细</p>
          <span class="mono-note">实心 = 可引用 · 空心 = 仅参照</span>
        </div>

        <div v-if="!data.movies.length" class="state-empty">
          <p>片单里还没有影片</p>
          <small>从下面添加，或去详情页点「加入片单」</small>
        </div>

        <template v-else>
          <div class="mt-scroll">
            <div class="mt">
              <div class="mt-h first">影片</div>
              <div v-for="a in aspects" :key="a" class="mt-h dim">{{ a }}</div>
              <div class="mt-h rate">好评率</div>
              <div class="mt-h op"></div>

              <template v-for="m in data.movies" :key="m.movieId">
                <router-link :to="`/movie/${m.movieId}`" class="mt-name" :data-gone="!m.available">
                  {{ splitTitle(m.title).zh || '（影片已移除）' }}
                </router-link>
                <div v-for="a in aspects" :key="a" class="mt-cell">
                  <div
                    class="mt-block"
                    :data-tone="tone(cellOf(m, a).smoothedScore)"
                    :data-weak="cellOf(m, a).sampleCount > 0 && !cellOf(m, a).sufficientData"
                    :data-empty="cellOf(m, a).sampleCount === 0"
                    :title="cellTitle(a, cellOf(m, a))"
                  >
                    <span>{{ cellOf(m, a).sampleCount === 0 ? '—' : Math.round(cellOf(m, a).smoothedScore) }}</span>
                  </div>
                </div>
                <div class="mt-rate">{{ m.available ? (m.positiveRate * 100).toFixed(1) : '—' }}<span v-if="m.available" class="pct">%</span></div>
                <button type="button" class="mt-remove" title="移出片单" @click="removeItem(m)">×</button>
              </template>
            </div>
          </div>

          <!-- 亮点：片单内某个维度最高/最低的那部片。
               这是「集合」才有的视角，单部详情页给不出来。 -->
          <div class="callouts" v-if="callouts.length">
            <div v-for="c in callouts" :key="c.label" class="callout">
              <p class="callout-label">{{ c.label }}</p>
              <p class="callout-movie">{{ c.title }}</p>
              <p class="callout-val">{{ c.dim }} <b>{{ c.score }}</b> 分 · {{ c.samples }} 条提及</p>
            </div>
          </div>
        </template>
      </section>

      <!-- ===== 添加影片 ===== -->
      <section class="page add-block">
        <div class="section-head">
          <p class="kicker">添加影片</p>
          <span class="mono-note">最多 50 部</span>
        </div>
        <div class="add-row">
          <select v-model="pickId" class="ink-select">
            <option value="">从全库选择一部…</option>
            <option v-for="m in addableMovies" :key="m.id" :value="m.id">
              {{ splitTitle(m.title).zh }}
            </option>
          </select>
          <button type="button" class="btn-ink" :disabled="!pickId || adding" @click="addItem">
            {{ adding ? '添加中…' : '加入片单' }}
          </button>
        </div>
      </section>
    </template>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { playlistApi, movieApi, reportApi } from '../api'

const route = useRoute()
const playlistId = route.params.id

const loading = ref(true)
const loadError = ref('')
const data = ref(null)
const allMovies = ref([])
const pickId = ref('')
const adding = ref(false)
const exporting = ref(false)

const summary = computed(() => data.value?.summary || {})

/** 维度名按影片矩阵里实际出现的顺序取，避免写死「五维」后接口变了 UI 不跟。 */
const aspects = computed(() => {
  const first = data.value?.movies?.[0]
  return first ? Object.keys(first.aspects || {}) : []
})

const aspectCount = computed(() => aspects.value.length || 5)

/** 还没在片单里的影片 —— 下拉框里不该出现已经加过的。 */
const addableMovies = computed(() => {
  const inList = new Set((data.value?.movies || []).map(m => m.movieId))
  return allMovies.value.filter(m => !inList.has(m.id))
})

const splitTitle = (t) => {
  if (!t) return { zh: '', en: '' }
  const i = t.search(/[A-Za-z]/)
  if (i <= 0) return { zh: t, en: '' }
  return { zh: t.slice(0, i).trim(), en: t.slice(i).trim() }
}

const cellOf = (m, a) =>
  m?.aspects?.[a] || { sampleCount: 0, smoothedScore: 50, sufficientData: false }

const tone = (score) => {
  if (score >= 80) return 6
  if (score >= 72) return 5
  if (score >= 65) return 4
  if (score >= 58) return 3
  if (score >= 52) return 2
  return 1
}

const cellTitle = (a, c) => {
  if (c.sampleCount === 0) return `${a}：0 条提及`
  return `${a}：${c.smoothedScore.toFixed(1)} 分 · ${c.sampleCount} 条提及（${c.sufficientData ? '样本达标' : '仅参照'}）`
}

/**
 * 片单内的极值。
 *
 * 只在「样本达标」的格子里找 —— 否则会把「玩具总动员3 演技 45.5 分」
 * （只有 1 条提及）当成片单里最差的演技，那是噪声不是结论。
 */
const callouts = computed(() => {
  const movies = (data.value?.movies || []).filter(m => m.available)
  if (!movies.length || !aspects.value.length) return []

  let best = null
  let worst = null
  for (const m of movies) {
    for (const a of aspects.value) {
      const c = cellOf(m, a)
      if (!c.sufficientData) continue
      const item = { title: splitTitle(m.title).zh, dim: a, score: c.smoothedScore.toFixed(1), samples: c.sampleCount, raw: c.smoothedScore }
      if (!best || item.raw > best.raw) best = item
      if (!worst || item.raw < worst.raw) worst = item
    }
  }

  const out = []
  if (best) out.push({ label: '片单内单项最高', ...best })
  if (worst && worst.raw !== best?.raw) out.push({ label: '片单内单项最低', ...worst })
  return out
})

const load = async () => {
  loading.value = true
  loadError.value = ''
  try {
    const [detail, movies] = await Promise.all([
      playlistApi.detail(playlistId),
      movieApi.list({ sort: 'positiveRate' }).catch(() => ({ data: { movies: [] } }))
    ])
    data.value = detail.data
    allMovies.value = movies.data.movies || []
  } catch (e) {
    loadError.value = e.response?.data?.error || '片单加载失败'
  } finally {
    loading.value = false
  }
}

const addItem = async () => {
  if (!pickId.value) return
  adding.value = true
  try {
    await playlistApi.addItem(playlistId, pickId.value)
    pickId.value = ''
    ElMessage.success('已加入')
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '加入失败')
  } finally {
    adding.value = false
  }
}

const removeItem = async (m) => {
  try {
    await playlistApi.removeItem(playlistId, m.movieId)
    data.value.movies = data.value.movies.filter(x => x.movieId !== m.movieId)
    // 移除后集合统计已失效，重新拉一次而不是本地重算 ——
    // 统计口径（均值、最强/最弱维度、不足格数）逻辑在后端，前端不该复制一份。
    await load()
    ElMessage.success('已移出')
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '移出失败')
  }
}

const exportPdf = async () => {
  exporting.value = true
  try {
    const { data: blob } = await reportApi.downloadPlaylist(playlistId)
    const url = URL.createObjectURL(new Blob([blob], { type: 'application/pdf' }))
    const a = document.createElement('a')
    a.href = url
    a.download = `${data.value.name}-分析报告.pdf`
    document.body.appendChild(a)
    a.click()
    a.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (e) {
    ElMessage.error('导出失败：' + (e.response?.data?.error || e.message))
  } finally {
    exporting.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.pld-page { padding-bottom: var(--sp-8); }

.crumb {
  padding-top: var(--sp-5);
  font-family: var(--mono);
  font-size: 10.5px;
  letter-spacing: 0.12em;
  color: var(--ink-3);
  text-transform: uppercase;
}

.crumb a { color: var(--ink-3); text-decoration: none; }
.crumb a:hover { color: var(--ink); }
.crumb span:first-of-type { color: var(--rule-strong); margin: 0 8px; }
.crumb-cur { color: var(--ink-2); }

.pld-head {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: var(--sp-6);
  align-items: end;
  padding-top: var(--sp-5);
  padding-bottom: var(--sp-5);
  border-bottom: 2px solid var(--ink);
}

.pld-title { max-width: 20ch; }
.pld-desc { font-size: 13.5px; color: var(--ink-2); margin: var(--sp-3) 0 0; max-width: 70ch; }
.head-actions { display: flex; gap: var(--sp-3); }

/* ---------- 集合统计 ---------- */
.pld-summary { padding-top: var(--sp-6); }

.sum-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  border-bottom: 1px solid var(--rule);
  margin: 0;
}

.sum-grid > div {
  padding: var(--sp-5) var(--sp-5) var(--sp-5) 0;
  border-right: 1px solid var(--rule);
  min-width: 0;
}

.sum-grid > div:last-child { border-right: 0; }

.sum-grid dt {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin-bottom: var(--sp-3);
}

.sum-grid dd {
  margin: 0;
  font-family: var(--serif);
  font-size: 52px;
  line-height: 0.95;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.03em;
}

.sum-grid dd.dim-word { font-size: 38px; letter-spacing: 0; }

.sum-grid .sub {
  margin-top: var(--sp-3);
  font-size: 12px;
  color: var(--ink-2);
  line-height: 1.55;
}

.sum-grid .sub b { color: var(--ink); }

.sum-grid > div.emphasis { background: var(--ink); padding-left: var(--sp-5); padding-right: var(--sp-5); }
.sum-grid > div.emphasis dt { color: rgba(246, 242, 234, 0.55); }
.sum-grid > div.emphasis dd { color: var(--paper); }
.sum-grid > div.emphasis :deep(.unit) { color: rgba(246, 242, 234, 0.6); }
.sum-grid > div.emphasis .sub { color: rgba(246, 242, 234, 0.72); }

/* ---------- 维度均分 ---------- */
.dim-block { margin-top: var(--sp-6); }

.mono-note {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  text-transform: uppercase;
}

.dim-rows { border-top: 1px solid var(--rule); padding-top: var(--sp-3); }

.dim-row {
  display: grid;
  grid-template-columns: 84px minmax(0, 1fr) 52px 76px;
  gap: var(--sp-4);
  align-items: center;
  padding: 9px 0;
}

.dim-name { font-size: 13.5px; }
.dim-track { height: 14px; }

.dim-val {
  font-family: var(--serif);
  font-size: 17px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.dim-n {
  font-family: var(--mono);
  font-size: 10px;
  color: var(--ink-3);
  text-align: right;
  letter-spacing: 0.04em;
}

/* ---------- 矩阵 ---------- */
.pld-matrix { padding-top: var(--sp-7); }

.mt-scroll { overflow-x: auto; }

.mt {
  display: grid;
  grid-template-columns: 220px repeat(5, minmax(72px, 1fr)) 88px 40px;
  min-width: 760px;
}

.mt-h {
  font-size: 12.5px;
  padding: 0 0 var(--sp-3);
  border-bottom: 2px solid var(--ink);
  color: var(--ink);
}

.mt-h.dim { text-align: center; font-family: var(--serif); font-size: 15px; }
.mt-h.rate { text-align: right; }
.mt-h.op { }

.mt-name {
  display: flex;
  align-items: center;
  padding: 10px var(--sp-4) 10px 0;
  border-bottom: 1px solid var(--rule);
  font-family: var(--serif);
  font-size: 14.5px;
  color: var(--ink);
  text-decoration: none;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mt-name:hover { color: var(--accent); }
.mt-name[data-gone="true"] { color: var(--ink-3); font-style: italic; }

.mt-cell {
  border-bottom: 1px solid var(--rule);
  padding: 6px 4px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.mt-block {
  width: 100%;
  height: 32px;
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  font-family: var(--mono);
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
  cursor: default;
}

.mt-block::before { content: ""; position: absolute; inset: 0; }
.mt-block span { position: relative; z-index: 1; }

.mt-block[data-tone="1"]::before { background: var(--ink); opacity: 0.18; }
.mt-block[data-tone="2"]::before { background: var(--ink); opacity: 0.32; }
.mt-block[data-tone="3"]::before { background: var(--ink); opacity: 0.48; }
.mt-block[data-tone="4"]::before { background: var(--ink); opacity: 0.66; }
.mt-block[data-tone="5"]::before { background: var(--ink); opacity: 0.85; }
.mt-block[data-tone="6"]::before { background: var(--ink); opacity: 1; }
.mt-block[data-tone="5"] span, .mt-block[data-tone="6"] span { color: var(--paper); }

.mt-block[data-weak="true"] { border: 1px solid var(--rule-strong); }
.mt-block[data-weak="true"]::before { display: none; }
.mt-block[data-weak="true"] span { color: var(--ink-2); }

.mt-block[data-empty="true"] { background: var(--paper-2); }
.mt-block[data-empty="true"] span { color: var(--rule-strong); }

.mt-rate {
  border-bottom: 1px solid var(--rule);
  font-family: var(--serif);
  font-size: 16px;
  text-align: right;
  font-variant-numeric: tabular-nums;
  padding: 10px var(--sp-2) 10px 0;
  display: flex;
  align-items: center;
  justify-content: flex-end;
}

.mt-rate .pct { font-size: 10px; color: var(--ink-3); margin-left: 1px; }

.mt-remove {
  border-bottom: 1px solid var(--rule);
  border-left: 0; border-right: 0; border-top: 0;
  background: none;
  color: var(--rule-strong);
  font-size: 16px;
  cursor: pointer;
  padding: 10px 0;
}

.mt-remove:hover { color: var(--accent); }

/* ---------- 极值提示 ---------- */
.callouts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--sp-5);
  margin-top: var(--sp-5);
  padding-top: var(--sp-4);
  border-top: 2px solid var(--ink);
}

.callout { border-left: 3px solid var(--accent); padding-left: var(--sp-4); }
.callout-label {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--accent);
  margin: 0 0 var(--sp-2);
}
.callout-movie { font-family: var(--serif); font-size: 20px; font-weight: 600; margin: 0; }
.callout-val { font-size: 12.5px; color: var(--ink-2); margin: 4px 0 0; }
.callout-val b { color: var(--ink); font-size: 15px; }

/* ---------- 添加 ---------- */
.add-block { padding-top: var(--sp-7); }

.add-row { display: flex; gap: var(--sp-4); align-items: center; flex-wrap: wrap; }

.ink-select {
  flex: 1;
  min-width: 240px;
  max-width: 460px;
  border: 0;
  border-bottom: 1px solid var(--ink);
  background: transparent;
  font-family: var(--sans);
  font-size: 14px;
  color: var(--ink);
  padding: var(--sp-2) 0;
  outline: none;
  cursor: pointer;
}

@media (max-width: 1100px) {
  .sum-grid { grid-template-columns: repeat(2, 1fr); }
  .sum-grid > div:nth-child(2) { border-right: 0; }
  .sum-grid dd { font-size: 40px; }
  .sum-grid dd.dim-word { font-size: 30px; }
  .pld-head { grid-template-columns: 1fr; }
  .callouts { grid-template-columns: 1fr; }
}

@media (max-width: 700px) {
  .sum-grid { grid-template-columns: 1fr; }
  .sum-grid > div { border-right: 0; border-bottom: 1px solid var(--rule); }
  .dim-row { grid-template-columns: 70px minmax(0, 1fr) 46px; }
  .dim-n { display: none; }
}
</style>
