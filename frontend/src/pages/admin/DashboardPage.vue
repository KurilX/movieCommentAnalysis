<template>
  <div class="dashboard">
    <h2>数据总览</h2>
    <el-row :gutter="20" v-loading="loading">
      <el-col :span="6">
        <el-card class="stat-card">
          <div class="stat-number">{{ stats.totalMovies }}</div>
          <div class="stat-label">电影总数</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card">
          <div class="stat-number">{{ stats.totalComments }}</div>
          <div class="stat-label">评论总数</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card">
          <div class="stat-number">{{ stats.analyzedCount }}</div>
          <div class="stat-label">已分析</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card">
          <div class="stat-number">{{ stats.modelCount }}</div>
          <div class="stat-label">模型版本</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card class="comparison-card">
      <template #header>
        模型效果对比
        <el-tooltip content="数据来自评测接口：均衡抽样评测集上实跑，不是估算值">
          <el-icon><QuestionFilled /></el-icon>
        </el-tooltip>
        <el-button link type="primary" class="go-eval" @click="$router.push('/admin/evaluation')">
          去评测 →
        </el-button>
      </template>

      <div v-if="chartData.length" ref="comparisonChart" style="height: 300px"></div>
      <el-empty v-else description="还没有评测数据">
        <el-button type="primary" @click="$router.push('/admin/evaluation')">去跑一次评测</el-button>
      </el-empty>

      <!-- 这张图以前是写死的 [0.374, null, null]，是 43 词旧规则时代的数字。
           现在从评测接口读真实结果；没有数据就明确说"没有"，而不是画一根假柱子。 -->
      <el-alert
        v-if="chartData.length"
        type="info"
        :closable="false"
        :title="`基于均衡抽样评测集（${evalSampleCount} 条）。Accuracy 会被类别不平衡欺骗，务必与 macro-F1 并列看。`"
        style="margin-top: 10px"
      />
    </el-card>
  </div>
</template>

<script setup>
import { ref, onMounted, nextTick } from 'vue'
import * as echarts from 'echarts'
import { adminApi } from '../../api'
import { QuestionFilled } from '@element-plus/icons-vue'

const stats = ref({ totalMovies: 0, totalComments: 0, analyzedCount: 0, modelCount: 1 })
const loading = ref(false)
const comparisonChart = ref(null)

// 评测数据来自评测接口，而不是写死的常量
const chartData = ref([])
const evalSampleCount = ref(0)

let chart = null

const loadStats = async () => {
  loading.value = true
  try {
    const { data } = await adminApi.overview()
    stats.value = data
  } catch (e) {
    console.error('加载统计失败', e)
  } finally {
    loading.value = false
  }
}

const renderComparison = async () => {
  await nextTick()
  if (!comparisonChart.value) return
  if (!chart) chart = echarts.init(comparisonChart.value)
  const models = chartData.value.map(d => d.model)
  chart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['Accuracy', 'macro-F1'] },
    xAxis: { type: 'category', data: models },
    yAxis: { type: 'value', min: 0, max: 1 },
    series: [
      // 文字用该模型自己的名字（L0-rule / L2-onnx / L1-llm），不用"L0 规则"这种别名 ——
      // 图上写的名字必须和数据库里 analyzer_name 一致，否则对不上号
      { name: 'Accuracy', type: 'bar', data: chartData.value.map(d => d.accuracy) },
      { name: 'macro-F1', type: 'bar', data: chartData.value.map(d => d.macroF1) }
    ]
  })
}

/**
 * 拉一次真实评测结果。
 *
 * 只评测"当前可用"的模型，并且限 60 条 —— 看板是打开就要有东西的页面，
 * 不能为了画一张图让人等十几分钟。完整评测去评测页跑。
 * L1 单条约 3.6 秒，60 条就是 3.6 分钟，所以这里只跑 L0/L2；
 * L1 的成绩由评测页的正式评测产出（那里有异步任务与进度）。
 */
const loadEvaluation = async () => {
  try {
    const { data: caps } = await adminApi.modelCapabilities()
    const usable = (caps.models || []).filter(m => m.available).map(m => m.key)
    const fast = usable.filter(k => k !== 'L1')     // 看板只跑快的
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
.dashboard { padding: 20px; }
.stat-card { text-align: center; }
.stat-number { font-size: 32px; font-weight: bold; color: #409EFF; }
.stat-label { color: #909399; margin-top: 5px; }
.comparison-card { margin-top: 20px; }
.go-eval { margin-left: 8px; }
</style>
