<template>
  <div class="rk-page">
    <header class="page rk-head">
      <p class="kicker">全库榜单 · {{ totalMovies }} 部影片</p>
      <h1 class="h-display rk-title">谁在哪一维最能打</h1>
      <p class="lede rk-lede">
        只做数据支持的榜：维度榜与结构榜。
        不做「最热门」「最活跃」——数据里作者只有 2 个、点赞全为 0，
        那些榜做出来全是假的。
      </p>
    </header>

    <p v-if="loading" class="page state-note">加载中…</p>

    <div v-else-if="loadError" class="page state-empty">
      <p>{{ loadError }}</p>
      <small>请检查后端服务是否已启动</small>
    </div>

    <template v-else>
      <!-- ===== 维度榜 ===== -->
      <section class="page section">
        <div class="section-head">
          <p class="kicker">维度榜 · 每维的第一名</p>
          <span class="mono-note">只收录样本达标的影片</span>
        </div>

        <div class="dim-grid reveal-seq">
          <div v-for="(e, name, di) in data.byAspect" :key="name" class="dim-col" :style="{ '--i': di }">
            <h3 class="dim-name">{{ e.dimension }}</h3>
            <p class="dim-meta">
              {{ e.sufficientCount }}/{{ e.totalCount }} 部样本达标
            </p>

            <template v-if="e.best.length">
              <router-link :to="`/movie/${e.best[0].id}`" class="dim-top-movie">
                {{ splitTitle(e.best[0].title).zh }}
              </router-link>
              <p class="dim-top-score">{{ e.best[0].smoothedScore.toFixed(1) }}</p>

              <div class="dim-rest">
                <router-link
                  v-for="r in e.best.slice(1, 5)"
                  :key="r.id"
                  :to="`/movie/${r.id}`"
                  class="dim-rest-row"
                >
                  <span class="rr-name">{{ splitTitle(r.title).zh }}</span>
                  <span class="rr-val">{{ r.smoothedScore.toFixed(0) }}</span>
                </router-link>
              </div>
            </template>

            <!-- 没有达标影片：必须解释。空列看起来像渲染失败 -->
            <div v-else class="dim-empty">
              <p>没有影片达到样本门槛</p>
            </div>
          </div>
        </div>
      </section>

      <!-- ===== 结构榜：分化度 ===== -->
      <section class="page section">
        <div class="section-head">
          <p class="kicker">结构榜 · 维度分化度</p>
          <span class="mono-note">五维极差：越大说明倾向越鲜明</span>
        </div>

        <div class="two-col">
          <div>
            <p class="col-label">最有特点</p>
            <div class="rk-list">
              <router-link
                v-for="r in data.mostDistinct"
                :key="r.id"
                :to="`/movie/${r.id}`"
                class="rk-row"
              >
                <span class="rk-val">{{ r.spread.toFixed(1) }}</span>
                <span class="rk-name">{{ splitTitle(r.title).zh }}</span>
                <span class="rk-meta">{{ r.sufficientDims }}/{{ r.totalDims }} 维达标</span>
              </router-link>
            </div>
          </div>

          <div>
            <p class="col-label">最平均</p>
            <div class="rk-list">
              <router-link
                v-for="r in data.mostFlat"
                :key="r.id"
                :to="`/movie/${r.id}`"
                class="rk-row"
              >
                <span class="rk-val">{{ r.spread.toFixed(1) }}</span>
                <span class="rk-name">{{ splitTitle(r.title).zh }}</span>
                <span class="rk-meta">{{ r.sufficientDims }}/{{ r.totalDims }} 维达标</span>
              </router-link>
            </div>
          </div>
        </div>

        <p class="caption note">
          分化度 = 五维里最高分与最低分的差。它衡量的是「这部片有没有鲜明倾向」，
          不依赖任何单一维度的样本量，所以比单维排名更稳。
          但注意：极差大也可能只是某一维分数极端，不代表那一维可信。
        </p>
      </section>

      <!-- ===== 结构榜：样本完备度 ===== -->
      <section class="page section">
        <div class="section-head">
          <p class="kicker">结构榜 · 数据完备度</p>
          <span class="mono-note">有几维样本够下结论</span>
        </div>

        <div class="two-col">
          <div>
            <p class="col-label">数据最充分</p>
            <div class="rk-list">
              <router-link
                v-for="r in data.wellCovered"
                :key="r.id"
                :to="`/movie/${r.id}`"
                class="rk-row"
              >
                <span class="rk-val">{{ r.sufficientDims }}/{{ r.totalDims }}</span>
                <span class="rk-name">{{ splitTitle(r.title).zh }}</span>
                <span class="rk-meta">{{ r.mentions }} 条维度提及</span>
              </router-link>
            </div>
          </div>

          <div>
            <p class="col-label">数据最薄弱</p>
            <div class="rk-list">
              <router-link
                v-for="r in data.poorlyCovered"
                :key="r.id"
                :to="`/movie/${r.id}`"
                class="rk-row"
              >
                <span class="rk-val" :data-weak="r.sufficientDims === 0">
                  {{ r.sufficientDims }}/{{ r.totalDims }}
                </span>
                <span class="rk-name">{{ splitTitle(r.title).zh }}</span>
                <span class="rk-meta">{{ r.mentions }} 条维度提及</span>
              </router-link>
            </div>
          </div>
        </div>

        <p class="caption note">
          这张榜的价值在于：它告诉你<b>哪几部片的维度分析根本不能用</b>。
          0/5 的影片，它的五维分数全部是贝叶斯平滑收缩后的值，
          不是观众的真实评价。
        </p>
      </section>

      <section class="page">
        <p class="note-inline">{{ data.note }}</p>
      </section>
    </template>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { movieApi } from '../api'

const loading = ref(true)
const loadError = ref('')
const data = ref(null)

const totalMovies = computed(() => {
  const d = data.value
  if (!d?.byAspect) return '—'
  // 取任一维度的 totalCount 即为影片总数（后端每个维度都统计了全集）
  const first = Object.values(d.byAspect)[0]
  return first?.totalCount ?? '—'
})

const splitTitle = (t) => {
  if (!t) return { zh: '', en: '' }
  const i = t.search(/[A-Za-z]/)
  if (i <= 0) return { zh: t, en: '' }
  return { zh: t.slice(0, i).trim(), en: t.slice(i).trim() }
}

const load = async () => {
  loading.value = true
  loadError.value = ''
  try {
    const { data: res } = await movieApi.rankings()
    data.value = res
  } catch (e) {
    loadError.value = e.response?.data?.error || '榜单加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.rk-page { padding-bottom: var(--sp-8); }

.rk-head { padding-top: var(--sp-7); padding-bottom: var(--sp-5); border-bottom: 2px solid var(--ink); }
.rk-title { max-width: 18ch; }
.rk-lede { margin-top: var(--sp-4); }

.section { padding-top: var(--sp-7); }

.mono-note {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  text-transform: uppercase;
}

/* ---------- 维度榜 ---------- */
.dim-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  border-top: 2px solid var(--ink);
}

.dim-col {
  padding: var(--sp-5) var(--sp-4) var(--sp-5) 0;
  border-right: 1px solid var(--rule);
  min-width: 0;
}

.dim-col:last-child { border-right: 0; padding-right: 0; }
.dim-col:not(:first-child) { padding-left: var(--sp-4); }

.dim-name {
  font-family: var(--serif);
  font-size: 19px;
  font-weight: 600;
  margin: 0 0 4px;
}

.dim-meta {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.08em;
  color: var(--ink-3);
  text-transform: uppercase;
  margin: 0 0 var(--sp-4);
  line-height: 1.6;
}

.dim-top-movie {
  font-size: 12.5px;
  color: var(--ink-2);
  text-decoration: none;
  display: block;
  line-height: 1.4;
}

.dim-top-movie:hover { color: var(--accent); }

.dim-top-score {
  font-family: var(--serif);
  font-size: 42px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.03em;
  margin: 6px 0 var(--sp-4);
}

.dim-rest { border-top: 1px solid var(--rule); }

.dim-rest-row {
  display: flex;
  justify-content: space-between;
  gap: var(--sp-2);
  padding: 6px 0;
  border-bottom: 1px solid var(--rule);
  text-decoration: none;
  font-size: 11.5px;
}

.rr-name { color: var(--ink-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rr-val { font-family: var(--mono); font-variant-numeric: tabular-nums; color: var(--ink); flex-shrink: 0; }
.dim-rest-row:hover .rr-name { color: var(--accent); }

.dim-empty {
  padding: var(--sp-3);
  border: 1px dashed var(--rule-strong);
  background: var(--paper-2);
}

.dim-empty p { margin: 0; font-size: 11.5px; color: var(--ink-3); line-height: 1.6; }

/* ---------- 结构榜 ---------- */
.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--sp-7);
}

.col-label {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin: 0 0 var(--sp-3);
}

.rk-list { border-top: 1px solid var(--ink); }

.rk-row {
  display: grid;
  grid-template-columns: 68px minmax(0, 1fr) auto;
  gap: var(--sp-4);
  align-items: baseline;
  padding: 9px 0;
  border-bottom: 1px solid var(--rule);
  text-decoration: none;
  transition: padding-left var(--dur-1) var(--ease-out),
              background-color var(--dur-2) var(--ease-out);
}

.rk-row:hover {
  padding-left: 3px;
  background: var(--paper-2);
}

.rk-val {
  font-family: var(--serif);
  font-size: 19px;
  font-variant-numeric: tabular-nums;
}

.rk-val[data-weak="true"] { color: var(--accent); }

.rk-name {
  font-family: var(--serif);
  font-size: 14.5px;
  color: var(--ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.rk-row:hover .rk-name { color: var(--accent); }

.rk-meta {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.06em;
  color: var(--ink-3);
  white-space: nowrap;
}

.note { max-width: 88ch; line-height: 1.75; }

.note b { color: var(--ink); font-weight: 600; }

@media (max-width: 1100px) {
  .dim-grid { grid-template-columns: repeat(2, 1fr); }
  .dim-col { border-right: 0; padding-left: 0 !important; }
  .two-col { grid-template-columns: 1fr; gap: var(--sp-6); }
}

@media (max-width: 600px) {
  .dim-grid { grid-template-columns: 1fr; }
}
</style>
