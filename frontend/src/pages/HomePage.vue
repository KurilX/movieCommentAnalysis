<template>
  <div class="home">
    <!-- ===== 首屏：论点 + 四个关键数字 ===== -->
    <section class="page hero reveal">
      <p class="kicker">
        全库矩阵 · <span>{{ summary.totalMovies || '—' }}</span> 部 ×
        {{ aspects.length || 5 }} 个方面 · <span>{{ formatNum(summary.totalComments) }}</span> 条影评
      </p>
      <h1 class="h-display hero-title">
        好评率区分不开的片子，<br>五维结构能区分开。
      </h1>

      <!-- 四个数字看板。
           第一格反白（黑底白字）标出「这是结论性数字」；
           其余三格是支撑证据，用同一字号但纸底。
           为什么不用卡片：四张白卡片会各自成为独立焦点，
           而这里的四个数字是同一句话的四个分句，共用一个横排才读得通。 -->
      <dl class="figures reveal-seq">
        <div class="emphasis" style="--i:0">
          <dt>全库影评</dt>
          <dd>
            <CountUp :value="summary.totalComments || 0" separator />
            <span class="unit">条</span>
          </dd>
          <div class="sub">{{ summary.totalMovies }} 部影片 · 每部约 200 条</div>
        </div>
        <div style="--i:1">
          <dt>好评率区间</dt>
          <dd>
            <CountUp :value="rateRange.min" />
            <span class="unit">–</span><CountUp :value="rateRange.max" />
            <span class="unit">%</span>
          </dd>
          <div class="sub">跨度 {{ rateRange.span }} 点，<b>不足以区分</b></div>
        </div>
        <div style="--i:2">
          <dt>维度分数区间</dt>
          <dd>
            <CountUp :value="scoreRange.min" />
            <span class="unit">–</span><CountUp :value="scoreRange.max" />
          </dd>
          <div class="sub">跨度 {{ scoreRange.span }} 点，区分度是好评率的 <b>{{ scoreRange.ratio }} 倍</b></div>
        </div>
        <div style="--i:3">
          <dt>样本不足格</dt>
          <dd>
            <CountUp :value="summary.insufficientCells || 0" />
            <span class="unit">/ <CountUp :value="summary.totalCells || 0" /></span>
          </dd>
          <div class="sub">{{ summary.insufficientCells }} 格 <b>&lt;{{ threshold }} 条</b>，标为仅参照</div>
        </div>
      </dl>
    </section>

    <!-- ===== 引言：证明维度分比综合分更有信息量 ===== -->
    <section class="page intro" v-if="sameRatePair">
      <p class="kicker">数据里最能说明问题的一对</p>
      <p class="intro-text" v-if="sameRatePair.aDim === sameRatePair.bDim">
        同样 <b>{{ sameRatePair.rate }}%</b> 好评率的《{{ sameRatePair.a }}》和《{{ sameRatePair.b }}》：
        前者 <b>{{ sameRatePair.aDim }}</b> <b>{{ sameRatePair.aScore }}</b> 分，
        后者同样这一维只有 <b>{{ sameRatePair.bScore }}</b> 分。
        综合分把两部片判成一样，维度分把它们分开了。
      </p>
      <p class="intro-text" v-else>
        同样 <b>{{ sameRatePair.rate }}%</b> 好评率的《{{ sameRatePair.a }}》和《{{ sameRatePair.b }}》：
        前者最强项是 <b>{{ sameRatePair.aDim }}</b>（<b>{{ sameRatePair.aScore }}</b>），
        后者最强项是 <b>{{ sameRatePair.bDim }}</b>（<b>{{ sameRatePair.bScore }}</b>）。
        综合分完全一样，强项和短板却不同。
      </p>
    </section>

    <!-- ===== 全库维度矩阵 ===== -->
    <section class="page matrix-section">
      <div class="section-head">
        <p class="kicker">维度矩阵 · 每一格是一个方面的平滑好评度</p>
        <div class="sortline">
          <span>排序</span>
          <button
            v-for="opt in sortOptions"
            :key="opt.key"
            type="button"
            :aria-current="matrixSort === opt.key ? 'true' : null"
            @click="matrixSort = opt.key"
          >{{ opt.label }}</button>
        </div>
      </div>

      <!-- 加载中：不要用遮罩，遮罩会把已经排好的表头一起糊住 -->
      <p v-if="loading" class="state-note">加载中…</p>
      <div v-else-if="loadError" class="state-empty">
        <p>维度矩阵加载失败</p>
        <small>{{ loadError }}</small>
      </div>

      <template v-else>
        <div class="matrix-scroll">
          <div class="matrix reveal-seq">
            <!-- 表头：维度名 + 该维度有几部片有数据 -->
            <div class="mh first">影片</div>
            <div v-for="a in aspects" :key="a" class="mh dim">
              {{ a }}
              <small>{{ coveredByAspect[a] || 0 }} 部有数据</small>
            </div>
            <div class="mh rate">好评率</div>

            <!-- 行：每一行的三块（片名 / 五维格 / 好评率）共用同一个 --i，
                 于是同一行同时入场、相邻行错开 42ms —— 看起来是「一行行读下来」，
                 而不是 120 个格子同时炸出来。 -->
            <template v-for="(m, i) in sortedMovies" :key="m.id">
              <router-link
                :to="`/movie/${m.id}`"
                class="mname"
                :style="{ '--i': Math.min(i, 12) }"
              >
                <span class="idx">{{ String(i + 1).padStart(2, '0') }}</span>
                <span class="t" :title="m.title">{{ splitTitle(m.title).zh }}</span>
              </router-link>

              <div
                v-for="a in aspects"
                :key="a"
                class="mcell"
                :style="{ '--i': Math.min(i, 12) }"
              >
                <div
                  class="mblock"
                  :data-tone="tone(cellOf(m, a).smoothedScore)"
                  :data-weak="cellOf(m, a).sampleCount > 0 && !cellOf(m, a).sufficientData"
                  :data-empty="cellOf(m, a).sampleCount === 0"
                  :title="cellTitle(a, cellOf(m, a))"
                >
                  <span>{{ cellOf(m, a).sampleCount === 0 ? '—' : Math.round(cellOf(m, a).smoothedScore) }}</span>
                </div>
              </div>

              <router-link
                :to="`/movie/${m.id}`"
                class="mrate"
                :style="{ '--i': Math.min(i, 12) }"
              >
                {{ (m.positiveRate * 100).toFixed(1) }}<span class="pct">%</span>
              </router-link>
            </template>
          </div>
        </div>

        <!-- 图例：三种状态必须能分辨，否则「没数据」会被读成「评价一般」 -->
        <div class="matrix-legend">
          <span class="lg">
            <i class="sw solid" style="opacity:1"></i>样本达标 · 可引用
          </span>
          <span class="lg">
            <i class="sw solid" style="opacity:0.32"></i>分数较高
          </span>
          <span class="lg">
            <i class="sw hollow"></i>样本不足 · 仅参照
          </span>
          <span class="lg">
            <i class="sw none"></i>该维度 0 条提及
          </span>
          <span class="lg-note">颜色越深分数越高（色阶与数字同源）</span>
        </div>

        <!-- 三条解读：把「怎么读」写在表下面而不是塞进图例 -->
        <div class="matrix-notes">
          <p>
            <b>怎么读：</b>实心格 = 样本 ≥{{ threshold }} 条，可下结论；
            颜色越深分数越高。50 是「没有信息」的收缩点，不是「中等评价」——
            贝叶斯平滑会把小样本维度拉向 50。
          </p>
          <p>
            <b>空心描边格：</b>样本不足 {{ threshold }} 条，分数受平滑强烈收缩，
            <b>不可引用</b>。全表 {{ summary.totalCells }} 格里有
            {{ summary.insufficientCells }} 格是这种状态 —— 这本身就是结论。
          </p>
          <p>
            <b>各维达标情况：</b>
            <span v-for="(n, name) in enoughByAspect" :key="name" class="enough-chip">
              {{ name }} <b>{{ n }}</b>/{{ summary.totalMovies }}
            </span>
          </p>
        </div>
      </template>
    </section>

    <!-- ===== 维度榜：每个维度各自的第一名 ===== -->
    <section class="page leaders-section" v-if="!loading && !loadError">
      <div class="section-head">
        <p class="kicker">维度榜 · 五个方面各自的前五名</p>
        <router-link to="/submit" class="sortline" style="text-decoration:none">
          <span style="color:var(--ink-2)">分析一条影评 →</span>
        </router-link>
      </div>

      <div class="leaders reveal-seq">
        <div v-for="(a, ai) in aspects" :key="a" class="leader-col" :style="{ '--i': ai }">
          <h3 class="leader-dim">{{ a }}</h3>
          <p class="leader-dim-n">
            {{ coveredByAspect[a] || 0 }}/{{ summary.totalMovies }} 部有提及 ·
            {{ enoughByAspect[a] || 0 }} 部样本达标
          </p>

          <template v-if="leaderTop(a)">
            <div class="leader-top">
              <CountUp
                :value="leaderTop(a).smoothedScore"
                :decimals="1"
                :delay="ai * 90"
              />
            </div>
            <div class="leader-movie">
              {{ splitTitle(leaderTop(a).title).zh }}
              <br>
              <span class="leader-n">{{ leaderTop(a).sampleCount }} 条提及</span>
            </div>
            <div class="leader-list">
              <router-link
                v-for="r in leaderRest(a)"
                :key="r.id"
                :to="`/movie/${r.id}`"
                class="leader-item"
              >
                <span class="li-name">{{ splitTitle(r.title).zh }}</span>
                <span class="li-v">{{ r.smoothedScore.toFixed(0) }}</span>
              </router-link>
            </div>
          </template>

          <!-- 没有达标影片：必须解释，不能留空列（空列看起来像渲染失败） -->
          <template v-else>
            <div class="leader-empty">
              <p>
                <b>没有一部影片达到 {{ threshold }} 条提及。</b>
                这一维的分数<b>全部不可引用</b> —— 不是片子都不在意{{ a }}，
                而是「太拖了」「看得想睡」这类隐式表达不出现「{{ a }}」二字，
                规则锚点抓不到。
              </p>
            </div>
            <div class="leader-list">
              <router-link
                v-for="r in leaderRest(a)"
                :key="r.id"
                :to="`/movie/${r.id}`"
                class="leader-item"
              >
                <span class="li-name">{{ splitTitle(r.title).zh }}</span>
                <span class="li-v weak">{{ r.smoothedScore.toFixed(0) }}</span>
              </router-link>
            </div>
          </template>
        </div>
      </div>
    </section>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { movieApi } from '../api'
import CountUp from '../components/CountUp.vue'

const loading = ref(true)
const loadError = ref('')
const data = ref(null)
const matrixSort = ref('positiveRate')

const aspects = computed(() => data.value?.aspects || [])
const summary = computed(() => data.value?.summary || {})
const threshold = computed(() => data.value?.sufficientThreshold ?? 10)
const coveredByAspect = computed(() => summary.value.coveredByAspect || {})
const enoughByAspect = computed(() => summary.value.enoughByAspect || {})

const load = async () => {
  loading.value = true
  loadError.value = ''
  try {
    const { data: res } = await movieApi.matrix()
    data.value = res
  } catch (e) {
    loadError.value = e.response?.data?.error || '请检查后端服务是否已启动'
    console.error('加载维度矩阵失败', e)
  } finally {
    loading.value = false
  }
}

/** 「玩具总动员3 Toy Story 3」→ { zh, en }。中文在前、英文在后是数据集的既有格式。 */
const splitTitle = (t) => {
  if (!t) return { zh: '', en: '' }
  const i = t.search(/[A-Za-z]/)
  if (i <= 0) return { zh: t, en: '' }
  return { zh: t.slice(0, i).trim(), en: t.slice(i).trim() }
}

const formatNum = (n) => (n == null ? '—' : n.toLocaleString('en-US'))

/** 取某一格。后端保证每部片每个维度都有对象，这里仍兜底，避免某个维度缺失时整页崩。 */
const cellOf = (movie, aspect) =>
  movie?.aspects?.[aspect] || { sampleCount: 0, smoothedScore: 50, sufficientData: false }

const cellTitle = (aspect, cell) => {
  if (cell.sampleCount === 0) return `${aspect}：0 条提及`
  const suff = cell.sufficientData ? '样本达标' : '样本不足，仅参照'
  return `${aspect}：${cell.smoothedScore.toFixed(1)} 分 · ${cell.sampleCount} 条提及（${suff}）`
}

/** 分数 → 6 级色阶。阈值固定，保证跨影片可比。 */
const tone = (score) => {
  if (score >= 80) return 6
  if (score >= 72) return 5
  if (score >= 65) return 4
  if (score >= 58) return 3
  if (score >= 52) return 2
  return 1
}

const sortOptions = [
  { key: 'positiveRate', label: '好评率' },
  { key: 'commentCount', label: '评论数' },
  { key: 'title', label: '片名' },
  { key: 'scoreSpread', label: '维度跨度' }
]

/** 一部片五个维度里最高与最低分之差 —— 用它排序能先看到「结构最不均」的片子。 */
const spreadOf = (m) => {
  const scores = aspects.value
    .map(a => cellOf(m, a))
    .filter(c => c.sampleCount > 0)
    .map(c => c.smoothedScore)
  if (scores.length < 2) return 0
  return Math.max(...scores) - Math.min(...scores)
}

const sortedMovies = computed(() => {
  const list = [...(data.value?.movies || [])]
  switch (matrixSort.value) {
    case 'commentCount':
      return list.sort((a, b) => b.commentCount - a.commentCount)
    case 'title':
      return list.sort((a, b) => splitTitle(a.title).zh.localeCompare(splitTitle(b.title).zh, 'zh'))
    case 'scoreSpread':
      return list.sort((a, b) => spreadOf(b) - spreadOf(a))
    default:
      return list.sort((a, b) => b.positiveRate - a.positiveRate)
  }
})

/** 好评率区间。用真实最大最小，不写死。 */
const rateRange = computed(() => {
  const list = data.value?.movies || []
  if (!list.length) return { min: '—', max: '—', span: '—' }
  const vals = list.map(m => m.positiveRate * 100)
  const min = Math.min(...vals)
  const max = Math.max(...vals)
  return { min: min.toFixed(0), max: max.toFixed(0), span: (max - min).toFixed(0) }
})

/** 维度分区间 + 与好评率区分度的倍数。它是「为什么需要五维」的量化依据。 */
const scoreRange = computed(() => {
  const s = summary.value
  const min = s.minScore || 0
  const max = s.maxScore || 0
  const span = max - min
  const rateSpan = parseFloat(rateRange.value.span) || 0
  return {
    min: min.toFixed(0),
    max: max.toFixed(0),
    span: span.toFixed(0),
    ratio: rateSpan > 0 ? (span / rateSpan).toFixed(1) : '—'
  }
})

/**
 * 找一对「好评率完全相同、但维度结构不同」的影片。
 *
 * 这是「为什么需要方面级分析」最有说服力的证据：综合分一样，结论却应该不同。
 *
 * 选哪一对很关键。只取各自最强维度会比较泛（「一个强在配乐、一个强在演技」
 * 这种说法太容易成立）。所以优先选**同一维度上差距最大**的一对 ——
 * 「同样是 85%，一部画面 71 分，另一部只有 59 分」这种才是真正打脸的证据。
 * 找不到就用最强维度差异兜底；都找不到就整段不渲染，不硬凑。
 */
const sameRatePair = computed(() => {
  const list = (data.value?.movies || []).filter(m => m.commentCount > 0)
  const cellOfSafe = (m, a) => cellOf(m, a)

  const bestDim = (m) => {
    const scored = aspects.value
      .map(a => ({ a, c: cellOfSafe(m, a) }))
      .filter(x => x.c.sampleCount > 0)
      .sort((x, y) => y.c.smoothedScore - x.c.smoothedScore)
    return scored[0] || null
  }

  let best = null       // 同一维度差距最大的候选
  let fallback = null   // 最强维度不同的兜底候选

  for (let i = 0; i < list.length; i++) {
    for (let j = i + 1; j < list.length; j++) {
      const ra = (list[i].positiveRate * 100).toFixed(1)
      const rb = (list[j].positiveRate * 100).toFixed(1)
      if (ra !== rb) continue

      const A = list[i]
      const B = list[j]

      // 同一维度、双方都有样本、差距最大
      for (const dim of aspects.value) {
        const ca = cellOfSafe(A, dim)
        const cb = cellOfSafe(B, dim)
        if (ca.sampleCount < threshold.value || cb.sampleCount < threshold.value) continue
        const gap = Math.abs(ca.smoothedScore - cb.smoothedScore)
        if (gap < 6) continue      // 差距太小的不算「结构不同」
        if (!best || gap > best.gap) {
          const [hiMovie, hiCell, loMovie, loCell] =
            ca.smoothedScore >= cb.smoothedScore
              ? [A, ca, B, cb]
              : [B, cb, A, ca]
          best = {
            gap,
            rate: ra,
            a: splitTitle(hiMovie.title).zh,
            b: splitTitle(loMovie.title).zh,
            aDim: dim, aScore: hiCell.smoothedScore.toFixed(0),
            bDim: dim, bScore: loCell.smoothedScore.toFixed(0)
          }
        }
      }

      if (!fallback) {
        const bestA = bestDim(A)
        const bestB = bestDim(B)
        if (bestA && bestB && bestA.a !== bestB.a) {
          fallback = {
            rate: ra,
            a: splitTitle(A.title).zh,
            b: splitTitle(B.title).zh,
            aDim: bestA.a, aScore: bestA.c.smoothedScore.toFixed(0),
            bDim: bestB.a, bScore: bestB.c.smoothedScore.toFixed(0)
          }
        }
      }
    }
  }
  return best || fallback
})

/** 某维度的完整排名（后端已按平滑分降序，含样本不足的在内） */
const rankOf = (aspect) => data.value?.aspectRanks?.[aspect] || []

/**
 * 该维度第一名 —— 只从「样本达标」的影片里选。
 *
 * 这是全页最重要的口径：如果允许样本不足的片子当第一名，
 * 就会出现「2 条评论打出 90 分，全库第一」这种荒谬结论。
 * 没有达标影片时返回 null，模板会走解释分支。
 */
const leaderTop = (aspect) => {
  const suff = rankOf(aspect).filter(r => r.sufficientData)
  return suff[0] || null
}

/** 第一名之后的 2–5 名。无达标影片时退回展示原始榜单（标注为仅参照）。 */
const leaderRest = (aspect) => {
  const all = rankOf(aspect)
  const suff = all.filter(r => r.sufficientData)
  if (suff.length) return suff.slice(1, 5)
  return all.slice(0, 4)
}

onMounted(load)
</script>

<style scoped>
.home { padding-bottom: var(--sp-8); }

/* ---------- 首屏 ---------- */
.hero { padding-top: var(--sp-7); }

.hero-title { max-width: 24ch; }

/* ---------- 四数字看板 ---------- */
.figures {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  border-top: 2px solid var(--ink);
  border-bottom: 1px solid var(--rule);
  margin: var(--sp-6) 0 0;
}

.figures > div {
  padding: var(--sp-5) var(--sp-5) var(--sp-5) 0;
  border-right: 1px solid var(--rule);
  min-width: 0;
}

.figures > div:last-child { border-right: 0; }

.figures dt {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin-bottom: var(--sp-3);
}

.figures dd {
  margin: 0;
  font-family: var(--serif);
  font-size: 62px;
  line-height: 0.9;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.035em;
}

.figures .sub {
  margin-top: var(--sp-3);
  font-size: 12px;
  color: var(--ink-2);
  line-height: 1.55;
}

.figures .sub b { color: var(--ink); font-weight: 600; }

/* 第一格反白：标出它是结论性数字，与后面三个支撑数字区分开 */
.figures > div.emphasis {
  background: var(--ink);
  padding-left: var(--sp-5);
  padding-right: var(--sp-5);
}

.figures > div.emphasis dt { color: rgba(246, 242, 234, 0.55); }
.figures > div.emphasis dd { color: var(--paper); }
.figures > div.emphasis :deep(.unit) { color: rgba(246, 242, 234, 0.6); }
.figures > div.emphasis .sub { color: rgba(246, 242, 234, 0.72); }

/* ---------- 引言 ---------- */
/* 只限制正文宽度，不要改动 .page 的 max-width ——
   覆盖它会触发 margin:auto 的居中，整段文字看起来像被缩进了。 */
.intro { padding-top: var(--sp-7); }

.intro-text {
  font-family: var(--serif);
  font-size: 19px;
  line-height: 1.75;
  color: var(--ink-2);
  margin: 0;
  max-width: 74ch;
  text-wrap: pretty;
}

.intro-text b {
  color: var(--ink);
  font-variant-numeric: tabular-nums;
  font-weight: 600;
}

/* ---------- 矩阵 ---------- */
.matrix-section { padding-top: var(--sp-8); }

/* 矩阵宽 900px 起，窄屏横向滚动而不是压扁 —— 压扁会让数字挤在一起 */
.matrix-scroll { overflow-x: auto; }

/* 单元格入场见 design-system.css 的 .reveal-seq；这里只管悬停反馈。

   ⚠️ 不做「整行高亮」：这是一张 20×5 的对照表，读法是纵向比同一维度，
   整行变色会把注意力强行拉到横向，反而干扰对比。

   ⚠️ 环画在 .mcell 的留白上，不画在色块边缘：
   色块有六档深浅（从浅纸到纯黑），画在色块上的环必然在某一档看不见 ——
   墨色环在深色格上消失，纸色环在浅色格上消失。画在格子的留白处，
   底下永远是纸色，一色通吃六档，也不用按 data-tone 分两套。 */
.mcell { transition: outline-color var(--dur-1) var(--ease-out); }

.mcell:hover {
  outline: 1px solid var(--ink);
  outline-offset: -3px;
}

/* 空心格（样本不足）描边本来就是墨色，悬停换成强调色才有反馈 */
.mcell:hover .mblock[data-weak="true"] { border-color: var(--accent); }
.mcell:hover .mblock[data-empty="true"] { background: var(--paper-3); }

.matrix {
  display: grid;
  grid-template-columns: 250px repeat(5, minmax(80px, 1fr)) 90px;
  min-width: 880px;
}

.mh {
  font-size: var(--fs-small);
  letter-spacing: 0.04em;
  padding: 0 0 var(--sp-3);
  border-bottom: 2px solid var(--ink);
  color: var(--ink);
  font-weight: 400;
}

.mh.first { padding-bottom: var(--sp-3); }

.mh.dim {
  text-align: center;
  font-family: var(--serif);
  font-size: 16px;
}

.mh.dim small {
  display: block;
  font-family: var(--mono);
  font-size: 9px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  margin-top: 4px;
  text-transform: uppercase;
  font-weight: 400;
}

.mh.rate { text-align: right; }

.mname {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  padding: 10px var(--sp-5) 10px 0;
  border-bottom: 1px solid var(--rule);
  text-decoration: none;
  color: inherit;
  min-width: 0;
  transition: padding-left var(--dur-2) var(--ease-out);
}

/* 片名悬停：整格右移 3px + 变强调色。
   位移方向与「点进去」一致，是这套设计里少数允许动的地方。 */
.mname:hover { padding-left: 3px; }
.mname:hover .t { color: var(--accent); }

.mname .idx {
  font-family: var(--mono);
  font-size: 10px;
  color: var(--ink-3);
  width: 20px;
  flex-shrink: 0;
}

.mname .t {
  font-family: var(--serif);
  font-size: 15px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mcell {
  border-bottom: 1px solid var(--rule);
  padding: 6px 4px;
  display: flex;
  align-items: center;
  justify-content: center;
}

/* 单元格：实心 = 可引用，空心描边 = 仅参照，纸色 = 0 条 */
.mblock {
  width: 100%;
  height: 36px;
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  font-family: var(--mono);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.02em;
  cursor: default;
}

.mblock::before {
  content: "";
  position: absolute;
  inset: 0;
}

.mblock span { position: relative; z-index: 1; }

.mblock[data-tone="1"]::before { background: var(--ink); opacity: 0.18; }
.mblock[data-tone="2"]::before { background: var(--ink); opacity: 0.32; }
.mblock[data-tone="3"]::before { background: var(--ink); opacity: 0.48; }
.mblock[data-tone="4"]::before { background: var(--ink); opacity: 0.66; }
.mblock[data-tone="5"]::before { background: var(--ink); opacity: 0.85; }
.mblock[data-tone="6"]::before { background: var(--ink); opacity: 1; }

.mblock[data-tone="5"] span,
.mblock[data-tone="6"] span { color: var(--paper); }

/* 样本不足：不填色，只描边。靠「有没有墨」区分，不靠深浅 —— 否则
   低分达标格会比高分不足格还浅，读出来的结论正好相反。 */
.mblock[data-weak="true"] { border: 1px solid var(--rule-strong); }
.mblock[data-weak="true"]::before { display: none; }
.mblock[data-weak="true"] span { color: var(--ink-2); }

/* 0 条提及：纸色 + 短横，与「低分」绝不共用外观 */
.mblock[data-empty="true"] { background: var(--paper-2); }
.mblock[data-empty="true"] span { color: var(--rule-strong); }

.mrate {
  border-bottom: 1px solid var(--rule);
  font-family: var(--serif);
  font-size: 17px;
  text-align: right;
  font-variant-numeric: tabular-nums;
  text-decoration: none;
  color: inherit;
  padding: 10px 0;
  display: flex;
  align-items: center;
  justify-content: flex-end;
}

.mrate:hover { color: var(--accent); }

.mrate .pct { font-size: 11px; color: var(--ink-3); margin-left: 1px; }

/* ---------- 图例 ---------- */
.matrix-legend {
  display: flex;
  align-items: center;
  gap: var(--sp-5);
  flex-wrap: wrap;
  padding-top: var(--sp-4);
  margin-top: var(--sp-1);
  border-top: 1px solid var(--rule);
  font-size: 12px;
  color: var(--ink-2);
}

.lg { display: inline-flex; align-items: center; gap: 7px; }

.sw {
  width: 18px;
  height: 11px;
  display: block;
  background: var(--ink);
}

.sw.hollow {
  background: transparent;
  border: 1px solid var(--rule-strong);
}

.sw.none { background: var(--paper-2); }

.lg-note {
  margin-left: auto;
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.08em;
  color: var(--ink-3);
  text-transform: uppercase;
}

/* ---------- 解读 ---------- */
.matrix-notes {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--sp-6);
  margin-top: var(--sp-5);
  padding-top: var(--sp-5);
  border-top: 1px solid var(--rule);
}

.matrix-notes p {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.75;
  color: var(--ink-2);
}

.matrix-notes b { color: var(--ink); }

.enough-chip {
  display: inline-block;
  font-family: var(--mono);
  font-size: 10.5px;
  letter-spacing: 0.04em;
  color: var(--ink-2);
  border: 1px solid var(--rule);
  padding: 1px 6px;
  margin: 3px 4px 0 0;
}

.enough-chip b { color: var(--ink); }

/* ---------- 维度榜 ---------- */
.leaders-section { padding-top: var(--sp-8); }

.leaders {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  border-top: 2px solid var(--ink);
}

.leader-col {
  padding: var(--sp-5) var(--sp-5) var(--sp-5) 0;
  border-right: 1px solid var(--rule);
  min-width: 0;
}

.leader-col:last-child { border-right: 0; padding-right: 0; }
.leader-col:not(:first-child) { padding-left: var(--sp-5); }

.leader-dim {
  font-family: var(--serif);
  font-size: 20px;
  font-weight: 600;
  margin: 0 0 4px;
}

.leader-dim-n {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  text-transform: uppercase;
  margin: 0 0 var(--sp-4);
  line-height: 1.6;
}

.leader-top {
  font-family: var(--serif);
  font-size: 46px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.03em;
  margin-bottom: 4px;
}

.leader-movie {
  font-size: 12.5px;
  color: var(--ink-2);
  line-height: 1.5;
  margin-bottom: var(--sp-4);
  min-height: 40px;
}

.leader-n {
  font-family: var(--mono);
  font-size: 10px;
  color: var(--ink-3);
  letter-spacing: 0.08em;
}

.leader-list { border-top: 1px solid var(--rule); }

.leader-item {
  display: flex;
  justify-content: space-between;
  gap: var(--sp-2);
  padding: 7px 0;
  border-bottom: 1px solid var(--rule);
  font-size: 11.5px;
  text-decoration: none;
  color: inherit;
  transition: padding-left var(--dur-1) var(--ease-out);
}

.leader-item:hover { padding-left: 3px; }
.leader-item:hover .li-name { color: var(--accent); }

.li-name {
  color: var(--ink-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.li-v {
  font-family: var(--mono);
  font-variant-numeric: tabular-nums;
  color: var(--ink);
  flex-shrink: 0;
}

.li-v.weak { color: var(--ink-3); }

.leader-empty {
  padding: var(--sp-3) var(--sp-4);
  border: 1px dashed var(--rule-strong);
  background: var(--paper-2);
  margin-bottom: var(--sp-3);
}

.leader-empty p {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--ink-2);
}

.leader-empty b { color: var(--accent); }

/* ---------- 响应式 ---------- */
@media (max-width: 1100px) {
  .figures { grid-template-columns: repeat(2, 1fr); }
  .figures > div:nth-child(2) { border-right: 0; }
  .figures > div:nth-child(3) { border-top: 1px solid var(--rule); }
  .figures > div:nth-child(4) { border-top: 1px solid var(--rule); }
  .matrix-notes { grid-template-columns: 1fr; gap: var(--sp-4); }
  .leaders { grid-template-columns: repeat(2, 1fr); }
  .leader-col { border-right: 0; padding-left: 0 !important; }
}

@media (max-width: 700px) {
  .figures { grid-template-columns: 1fr; }
  .figures > div { border-right: 0; border-top: 1px solid var(--rule); }
  .figures > div:first-child { border-top: 0; }
  .figures dd { font-size: 48px; }
  .leaders { grid-template-columns: 1fr; }
}
</style>
