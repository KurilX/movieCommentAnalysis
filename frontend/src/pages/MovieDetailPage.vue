<template>
  <div class="movie-detail" v-loading="loading">
    <!-- 电影信息 -->
    <el-card class="movie-header">
      <el-row :gutter="20">
        <el-col :span="6">
          <el-image
            :src="movie.posterUrl || `/posters/${movieId}.svg`"
            fit="cover"
            class="poster"
          >
            <template #error>
              <div class="poster-fallback">{{ movie.title }}</div>
            </template>
          </el-image>
        </el-col>
        <el-col :span="18">
          <h1>{{ movie.title }}</h1>
          <p class="meta">{{ movie.year }} · 导演: {{ movie.director || '未知' }}</p>
          <p class="synopsis">{{ movie.synopsis || '暂无简介' }}</p>
          <el-button
            :type="favorited ? 'danger' : 'primary'"
            @click="toggleFavorite"
          >
            {{ favorited ? '取消收藏' : '收藏' }}
          </el-button>
        </el-col>
      </el-row>
    </el-card>

    <!-- 观影建议：先给结论，再给图表。
         用户打开详情页的第一诉求是"值不值得看"，不是"帮我把数据画出来"。
         所以结论放在图表之上 —— 图表是支撑证据，不是目的。 -->
    <el-card v-if="advice" class="advice-card" :class="'advice-' + advice.verdict.toLowerCase()">
      <template #header>
        <span class="advice-title">观影建议</span>
        <el-tag
          :type="confidenceTagType"
          size="small"
          class="ml8"
        >可信度 {{ confidenceLabel }}</el-tag>
      </template>

      <div class="advice-headline">
        <el-icon class="advice-icon"><component :is="verdictIcon" /></el-icon>
        <span>{{ advice.headline }}</span>
      </div>

      <p class="advice-confidence">{{ advice.confidenceNote }}</p>

      <el-row :gutter="20" class="mt16">
        <el-col v-if="advice.highlights.length" :span="12">
          <div class="advice-block">
            <div class="advice-block-title good">亮点</div>
            <div v-for="h in advice.highlights" :key="h.aspect" class="advice-item">
              <el-tag type="success" size="small">{{ h.aspect }}</el-tag>
              <span class="advice-score">{{ h.score }} 分</span>
              <span class="advice-samples">{{ h.samples }} 条评论</span>
            </div>
          </div>
        </el-col>
        <el-col v-if="advice.weakPoints.length" :span="12">
          <div class="advice-block">
            <div class="advice-block-title bad">短板</div>
            <div v-for="w in advice.weakPoints" :key="w.aspect" class="advice-item">
              <el-tag type="danger" size="small">{{ w.aspect }}</el-tag>
              <span class="advice-score">{{ w.score }} 分</span>
              <span class="advice-samples">{{ w.samples }} 条评论</span>
            </div>
          </div>
        </el-col>
      </el-row>

      <div v-if="advice.audience.length" class="advice-audience">
        <div class="advice-block-title">适合谁看</div>
        <ul>
          <li v-for="(a, i) in advice.audience" :key="i">{{ a }}</li>
        </ul>
      </div>

      <el-collapse class="advice-why">
        <el-collapse-item title="这个结论是怎么来的？">
          <ul>
            <li v-for="(r, i) in advice.reasons" :key="i">{{ r }}</li>
          </ul>
          <p class="advice-source">{{ advice.dataSource }}</p>
          <p class="advice-source">{{ advice.scoring }}</p>
        </el-collapse-item>
      </el-collapse>
    </el-card>

    <!-- 情感分析结果 -->
    <el-row :gutter="20" class="charts-row">
      <!-- 情感分布饼图 -->
      <el-col :span="12">
        <el-card>
          <template #header>情感分布</template>
          <div ref="pieChart" style="height: 300px"></div>
        </el-card>
      </el-col>

      <!-- 方面雷达图 -->
      <el-col :span="12">
        <el-card>
          <template #header>
            方面情感雷达图
            <el-tooltip content="基于提及该维度的评论，经贝叶斯平滑">
              <el-icon><QuestionFilled /></el-icon>
            </el-tooltip>
          </template>
          <div ref="radarChart" style="height: 300px"></div>
          <div class="radar-note" v-if="aspectNote">{{ aspectNote }}</div>
        </el-card>
      </el-col>
    </el-row>

    <!-- 关键词词云 -->
    <el-card class="keywords-card">
      <template #header>关键词</template>
      <div class="keywords">
        <el-tag
          v-for="kw in keywords"
          :key="kw.word"
          :size="getKeywordSize(kw.weight)"
          :type="getKeywordType(kw.weight)"
          class="keyword-tag"
        >
          {{ kw.word }} ({{ kw.count }})
        </el-tag>
      </div>
    </el-card>

    <!-- 好评/差评代表句 -->
    <el-row :gutter="20">
      <el-col :span="12">
        <el-card>
          <template #header>
            <el-tag type="success">好评代表</el-tag>
          </template>
          <div v-for="(c, i) in positiveComments" :key="i" class="comment-item">
            <p class="comment-text">{{ c.text }}</p>
            <div class="comment-meta">
              <el-tag size="small" type="success">{{ (c.confidence * 100).toFixed(0) }}%</el-tag>
              <span class="trigger-words" v-if="c.triggerWords?.length">
                触发: {{ c.triggerWords.join('、') }}
              </span>
            </div>
          </div>
          <el-empty v-if="positiveComments.length === 0" description="暂无好评" />
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card>
          <template #header>
            <el-tag type="danger">差评代表</el-tag>
          </template>
          <div v-for="(c, i) in negativeComments" :key="i" class="comment-item">
            <p class="comment-text">{{ c.text }}</p>
            <div class="comment-meta">
              <el-tag size="small" type="danger">{{ (c.confidence * 100).toFixed(0) }}%</el-tag>
              <span class="trigger-words" v-if="c.triggerWords?.length">
                触发: {{ c.triggerWords.join('、') }}
              </span>
            </div>
          </div>
          <el-empty v-if="negativeComments.length === 0" description="暂无差评" />
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup>
import { ref, onMounted, computed, nextTick } from 'vue'
import { useRoute } from 'vue-router'
import * as echarts from 'echarts'
import { movieApi, favoriteApi } from '../api'
import { QuestionFilled, CircleCheckFilled, CircleCloseFilled, WarningFilled } from '@element-plus/icons-vue'

const route = useRoute()
const movieId = route.params.id

const loading = ref(false)
const movie = ref({})
const advice = ref(null)

// 结论图标：直接返回组件对象，模板里用 <component :is>
const verdictIcon = computed(() => {
  const v = advice.value?.verdict
  return v === 'RECOMMENDED' ? CircleCheckFilled
    : v === 'NOT_RECOMMENDED' ? CircleCloseFilled
      : WarningFilled
})

const confidenceLabel = computed(() => ({
  HIGH: '高', MEDIUM: '中', LOW: '低', NONE: '无'
}[advice.value?.confidence] || '中'))

const confidenceTagType = computed(() => ({
  HIGH: 'success', MEDIUM: 'warning', LOW: 'danger', NONE: 'info'
}[advice.value?.confidence] || 'info'))
const aspectData = ref({})
const keywords = ref([])
const positiveComments = ref([])
const negativeComments = ref([])
const favorited = ref(false)

const pieChart = ref(null)
const radarChart = ref(null)

const aspectNote = computed(() => {
  const aspects = Object.values(aspectData.value)
  const total = aspects.reduce((sum, a) => sum + (a.sampleCount || 0), 0)
  return total > 0 ? `基于 ${total} 条维度提及，经贝叶斯平滑` : ''
})

const load = async () => {
  loading.value = true
  try {
    const [detail, analysis, kw, favStatus, adv] = await Promise.all([
      movieApi.detail(movieId),
      movieApi.analyze(movieId),
      movieApi.keywords(movieId),
      favoriteApi.status(movieId).catch(() => ({ data: { favorited: false } })),
      // 观影建议失败不该让整页崩掉：没有结论照样能看图表
      movieApi.advice(movieId).catch(() => ({ data: null }))
    ])
    movie.value = detail.data.movie || {}
    aspectData.value = analysis.data.aspects || {}
    positiveComments.value = analysis.data.positiveComments || []
    negativeComments.value = analysis.data.negativeComments || []
    keywords.value = kw.data.keywords || []
    favorited.value = favStatus.data.favorited
    advice.value = adv.data

    await nextTick()
    renderPie()
    renderRadar()
  } catch (e) {
    console.error('加载失败', e)
  } finally {
    loading.value = false
  }
}

const renderPie = () => {
  if (!pieChart.value) return
  const chart = echarts.init(pieChart.value)
  const dist = movie.value.sentimentDistribution || { positive: 60, neutral: 25, negative: 15 }
  chart.setOption({
    tooltip: { trigger: 'item' },
    legend: { bottom: 0 },
    series: [{
      type: 'pie',
      radius: ['40%', '70%'],
      data: [
        { value: dist.positive, name: '正面', itemStyle: { color: '#67C23A' } },
        { value: dist.neutral, name: '中性', itemStyle: { color: '#E6A23C' } },
        { value: dist.negative, name: '负面', itemStyle: { color: '#F56C6C' } }
      ],
      label: { formatter: '{b}: {c} ({d}%)' }
    }]
  })
}

const renderRadar = () => {
  if (!radarChart.value) return
  const chart = echarts.init(radarChart.value)
  const aspects = aspectData.value
  const names = Object.keys(aspects)
  const values = names.map(n => Number((aspects[n].smoothedScore || 0).toFixed(1)))
  const counts = names.map(n => aspects[n].sampleCount || 0)
  const sufficient = names.map(n => aspects[n].sufficientData !== false)

  chart.setOption({
    tooltip: {
      formatter: (params) => {
        const i = params.dataIndex
        return `${names[i]}<br/>平滑分: ${values[i]}<br/>样本量: ${counts[i]} 条${sufficient[i] ? '' : '<br/><span style="color:#E6A23C">样本量不足，仅供参考</span>'}`
      }
    },
    radar: {
      indicator: names.map(n => ({ name: n, max: 100 })),
      radius: '58%',
      axisName: { color: '#606266', fontSize: 13 }
    },
    series: [{
      type: 'radar',
      data: [{
        value: values,
        name: '方面情感',
        areaStyle: { color: 'rgba(64, 158, 255, 0.3)' },
        lineStyle: { color: '#409EFF' },
        itemStyle: {
          // 样本量不足的维度用橙色标记
          color: (params) => sufficient[params.dataIndex] ? '#409EFF' : '#E6A23C'
        },
        label: {
          show: true,
          fontSize: 11,
          // 注意：ECharts 雷达图的 label.formatter 回调里 params.dataIndex 恒为 0，
          // 必须用 params.dimensionIndex 或闭包索引，否则所有轴显示同一个样本量。
          formatter: (params) => {
            const i = params.dimensionIndex ?? params.dataIndex ?? 0
            return `${values[i]}\n(${counts[i]}条)`
          }
        }
      }]
    }]
  })
}

const toggleFavorite = async () => {
  try {
    if (favorited.value) {
      await favoriteApi.remove(movieId)
      favorited.value = false
    } else {
      await favoriteApi.add(movieId)
      favorited.value = true
    }
  } catch (e) {
    console.error('收藏操作失败', e)
  }
}

const getKeywordSize = (weight) => weight > 0.7 ? 'large' : weight > 0.4 ? 'default' : 'small'
const getKeywordType = (weight) => weight > 0.7 ? 'danger' : weight > 0.4 ? 'warning' : 'info'

onMounted(load)
</script>

<style scoped>
.movie-detail { padding: 20px; }
.movie-header { margin-bottom: 20px; }
.poster { width: 100%; border-radius: 8px; }
.meta { color: #909399; margin: 10px 0; }
.synopsis { color: #606266; line-height: 1.6; margin-bottom: 15px; }
.charts-row { margin-bottom: 20px; }
.radar-note { text-align: center; color: #909399; font-size: 12px; margin-top: 10px; }
.keywords-card { margin-bottom: 20px; }
.keywords { display: flex; flex-wrap: wrap; gap: 8px; }
.keyword-tag { margin: 2px; }
.comment-item { padding: 10px 0; border-bottom: 1px solid #EBEEF5; }
.comment-item:last-child { border-bottom: none; }
.comment-text { margin: 0 0 8px; line-height: 1.5; }
.comment-meta { display: flex; align-items: center; gap: 8px; }
.trigger-words { font-size: 12px; color: #909399; }
/* 观影建议：结论区要一眼看清，所以用左边框色带 + 大字标题 */
.advice-card { margin-bottom: 20px; border-left: 4px solid #409EFF; }
.advice-card.advice-recommended { border-left-color: #67C23A; }
.advice-card.advice-not_recommended { border-left-color: #F56C6C; }
.advice-card.advice-mixed,
.advice-card.advice-insufficient { border-left-color: #E6A23C; }
.advice-title { font-size: 15px; font-weight: 600; }
.advice-headline {
  display: flex; align-items: center; gap: 8px;
  font-size: 18px; font-weight: 600; color: #303133; line-height: 1.5;
}
.advice-icon { font-size: 22px; }
.advice-confidence { color: #909399; font-size: 13px; margin: 8px 0 0; }
.advice-block-title { font-size: 13px; color: #606266; margin-bottom: 8px; font-weight: 600; }
.advice-block-title.good { color: #67C23A; }
.advice-block-title.bad { color: #F56C6C; }
.advice-item { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; }
.advice-score { font-weight: 600; color: #303133; }
.advice-samples { font-size: 12px; color: #909399; }
.advice-audience { margin-top: 16px; }
.advice-audience ul { margin: 4px 0 0; padding-left: 20px; color: #606266; font-size: 13px; }
.advice-audience li { line-height: 1.8; }
.advice-why { margin-top: 16px; }
.advice-why ul { margin: 0; padding-left: 20px; color: #606266; font-size: 13px; }
.advice-why li { line-height: 1.8; }
.advice-source { color: #909399; font-size: 12px; margin: 10px 0 0; }
</style>
