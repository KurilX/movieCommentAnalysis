<template>
  <AdminShell kicker="管理后台 · 数据总览" title="全库状态">

    <!-- 四个数字：与首页同一套「大数字 + 等宽标注」排版 -->
    <dl class="kpis">
      <div>
        <dt>电影总数</dt>
        <dd>{{ stats.totalMovies }}</dd>
        <div class="kpi-sub">不含「未分类」占位条目</div>
      </div>
      <div>
        <dt>评论总数</dt>
        <dd>{{ stats.totalComments.toLocaleString('en-US') }}</dd>
        <div class="kpi-sub">数据库实际行数</div>
      </div>
      <div>
        <dt>已分析</dt>
        <dd>{{ stats.analyzedCount.toLocaleString('en-US') }}</dd>
        <div class="kpi-sub">
          <template v-if="stats.totalComments">
            覆盖率 {{ ((stats.analyzedCount / stats.totalComments) * 100).toFixed(1) }}%
          </template>
          <template v-else>—</template>
        </div>
      </div>
      <div>
        <dt>模型版本</dt>
        <dd>{{ stats.modelCount }}</dd>
        <div class="kpi-sub">当前注册的分析器</div>
      </div>
    </dl>

    <!-- 模型效果对比 -->
    <section class="block">
      <div class="section-head">
        <p class="kicker">模型效果对比 · 均衡抽样评测集</p>
        <router-link to="/admin/evaluation" class="go-eval">去评测 →</router-link>
      </div>

      <div v-if="chartData.length" ref="comparisonChart" class="chart"></div>
      <div v-else class="state-empty">
        <p>还没有评测数据</p>
        <small>看板只跑快速模型；完整评测去评测页</small>
        <p style="margin-top:16px">
          <router-link to="/admin/evaluation" class="btn-ink">去跑一次评测</router-link>
        </p>
      </div>

      <!-- 这张图以前是写死的 [0.374, null, null]，是 43 词旧规则时代的数字。
           现在从评测接口读真实结果；没有数据就明确说"没有"，不画假柱子。 -->
      <p v-if="chartData.length" class="caption chart-note">
        基于均衡抽样评测集（{{ evalSampleCount }} 条）。
        Accuracy 会被类别不平衡欺骗，务必与 macro-F1 并列看 ——
        全猜正面在原始分布上就有 84.4% 的 Accuracy。
      </p>
    </section>
  </AdminShell>
</template>

<script setup>
import { ref, onMounted, nextTick } from 'vue'
import * as echarts from 'echarts'
import AdminShell from '../../components/AdminShell.vue'
import { adminApi } from '../../api'

const stats = ref({ totalMovies: 0, totalComments: 0, analyzedCount: 0, modelCount: 1 })
const comparisonChart = ref(null)
const chartData = ref([])
const evalSampleCount = ref(0)

let chart = null

const loadStats = async () => {
  try {
    const { data } = await adminApi.overview()
    stats.value = data
  } catch (e) {
    console.error('加载统计失败', e)
  }
}

/**
 * 模型对比图。
 *
 * 图表也要落进设计系统：ECharts 默认是蓝紫配色 + 圆角 + 网格线，
 * 与纸色系统冲突。这里显式指定墨色/暗红两档，去掉所有装饰网格。
 */
const renderComparison = async () => {
  await nextTick()
  if (!comparisonChart.value) return
  if (!chart) chart = echarts.init(comparisonChart.value)
  const models = chartData.value.map(d => d.model)
  chart.setOption({
    grid: { left: 8, right: 16, top: 44, bottom: 8, containLabel: true },
    tooltip: {
      trigger: 'axis',
      backgroundColor: '#17130F',
      borderWidth: 0,
      textStyle: { color: '#F6F2EA', fontSize: 12 },
      axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(23,19,15,0.05)' } }
    },
    legend: {
      data: ['Accuracy', 'macro-F1'],
      top: 0,
      left: 0,
      itemWidth: 10,
      itemHeight: 10,
      textStyle: { color: '#4A423A', fontSize: 11 }
    },
    xAxis: {
      type: 'category',
      data: models,
      axisLine: { lineStyle: { color: '#17130F' } },
      axisTick: { show: false },
      axisLabel: { color: '#17130F', fontSize: 11 }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 1,
      splitLine: { lineStyle: { color: '#D9D0C1', type: 'solid' } },
      axisLabel: { color: '#8A7F72', fontSize: 10 }
    },
    series: [
      // 图上写的名字必须和数据库里 analyzer_name 一致，否则对不上号
      { name: 'Accuracy', type: 'bar', data: chartData.value.map(d => d.accuracy), itemStyle: { color: '#17130F' }, barMaxWidth: 36 },
      { name: 'macro-F1', type: 'bar', data: chartData.value.map(d => d.macroF1), itemStyle: { color: '#A6301B' }, barMaxWidth: 36 }
    ]
  })
}

/**
 * 拉一次真实评测结果。
 *
 * 只评测"当前可用"的模型，并且限 60 条 —— 看板是打开就要有东西的页面，
 * 不能为了画一张图让人等十几分钟。L1 单条约 3.6 秒，60 条就是 3.6 分钟，
 * 所以这里只跑 L0/L2；L1 的成绩由评测页的正式评测产出。
 */
const loadEvaluation = async () => {
  try {
    const { data: caps } = await adminApi.modelCapabilities()
    const usable = (caps.models || []).filter(m => m.available).map(m => m.key)
    const fast = usable.filter(k => k !== 'L1')
    if (!fast.length) {
      chartData.value = []
      return
    }
    const { data } = await adminApi.evalCompare({ models: fast, limit: 60 })
    chartData.value = data.models || []
    evalSampleCount.value = data.sampleCount || 0
  } catch (e) {
    // 评测集缺失或模型不可用时，明确留空并显示引导，不画假数据
    console.warn('加载评测数据失败（看板将显示空状态）', e.response?.data?.error || e.message)
    chartData.value = []
  }
}

onMounted(async () => {
  await loadStats()
  await loadEvaluation()
  await renderComparison()
})
</script>

<style scoped>
/* 页头（admin-title / admin-nav）已移进 AdminShell 组件，这里不再重复定义。
   四个后台页面各写一份导航样式正是当初高亮不同步的根因。 */

/* 四个 KPI */
.kpis {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  border-bottom: 1px solid var(--rule);
  margin: 0;
}

.kpis > div {
  padding: var(--sp-5) var(--sp-5) var(--sp-5) 0;
  border-right: 1px solid var(--rule);
  min-width: 0;
}

.kpis > div:last-child { border-right: 0; }

.kpis dt {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin-bottom: var(--sp-3);
}

.kpis dd {
  margin: 0;
  font-family: var(--serif);
  font-size: 52px;
  line-height: 0.95;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.03em;
}

.kpi-sub {
  margin-top: var(--sp-3);
  font-size: 12px;
  color: var(--ink-3);
  line-height: 1.5;
}

.block { margin-top: var(--sp-7); }

.go-eval {
  font-size: 12.5px;
  color: var(--ink-2);
  text-decoration: none;
  border-bottom: 1px solid var(--rule-strong);
  padding-bottom: 2px;
}

.go-eval:hover { color: var(--accent); border-bottom-color: var(--accent); }

.chart { height: 300px; }

.chart-note { max-width: 76ch; line-height: 1.7; }

@media (max-width: 900px) {
  .kpis { grid-template-columns: repeat(2, 1fr); }
  .kpis > div:nth-child(2) { border-right: 0; }
  .kpis dd { font-size: 40px; }
}

@media (max-width: 560px) {
  .kpis { grid-template-columns: 1fr; }
  .kpis > div { border-right: 0; border-bottom: 1px solid var(--rule); }
}
</style>
