<template>
  <div class="eval-page">
    <h2>评测与实验数据</h2>

    <!-- 评测集说明：数据是什么、多少条、金标准怎么来的 -->
    <el-card class="set-card">
      <template #header>
        评测集
        <el-tag v-if="evalSet.available" type="success" size="small" class="ml8">已就绪</el-tag>
        <el-tag v-else type="danger" size="small" class="ml8">缺失</el-tag>
      </template>

      <div v-if="evalSet.available">
        <div class="set-row">
          <span class="label">样本数</span>
          <strong>{{ evalSet.sampleCount }}</strong>
          <span class="label" style="margin-left: 24px">分布</span>
          <el-tag
            v-for="(n, k) in evalSet.distribution"
            :key="k"
            size="small"
            :type="k === 'POSITIVE' ? 'success' : (k === 'NEGATIVE' ? 'danger' : 'warning')"
            class="ml8"
          >
            {{ k }} {{ n }}
          </el-tag>
        </div>

        <!-- 金标准来历必须显眼：这是论文局限，不能让读者误以为是人工标注 -->
        <el-alert type="warning" :closable="false" class="golden-alert">
          <template #title>金标准的来历（论文须作为局限说明）</template>
          {{ evalSet.goldenStandard }}
        </el-alert>
      </div>
      <div v-else>
        <el-alert type="error" :closable="false" :title="evalSetMissingTitle" />
        <p v-if="evalSetMissingHint" class="mode-hint mt8">{{ evalSetMissingHint }}</p>
      </div>
    </el-card>

    <!-- 运行参数 -->
    <el-card class="run-card">
      <template #header>运行评测</template>

      <div class="run-row">
        <span class="label">评测模型</span>
        <el-checkbox-group v-model="selectedModels">
          <el-checkbox-button
            v-for="m in availableModels"
            :key="m.key"
            :label="m.key"
          >
            {{ m.name }}
          </el-checkbox-button>
        </el-checkbox-group>
      </div>

      <div class="run-row">
        <span class="label">样本数</span>
        <el-input-number v-model="limit" :min="10" :max="500" :step="10" />
        <span class="hint">留 0 = 全部（{{ evalSet.sampleCount || 0 }} 条）</span>
      </div>

      <div class="run-row">
        <el-button type="primary" :loading="running" :disabled="!canRun" @click="runCompare">
          开始评测
        </el-button>
        <el-button :loading="thetaRunning" :disabled="!hasL2" @click="runTheta">
          θ 敏感性曲线（需 L2）
        </el-button>
        <span v-if="estimateHint" class="hint">{{ estimateHint }}</span>
      </div>

      <el-alert v-if="runState === 'ASYNC'" type="info" :closable="false" class="mt8"
                :title="`评测在后台运行中（已 ${asyncElapsed}s），完成后自动刷新`" />

      <el-alert v-if="error" type="error" :closable="false" :title="error" class="mt8" />
    </el-card>

    <!-- 对比结果 -->
    <el-card v-if="report" class="result-card">
      <template #header>三模型对比（{{ report.sampleCount }} 条样本）</template>

      <el-table :data="report.models" stripe>
        <el-table-column prop="model" label="模型" width="140" />
        <el-table-column label="Accuracy" width="120">
          <template #default="{ row }">{{ pct(row.accuracy) }}</template>
        </el-table-column>
        <el-table-column label="macro-F1" width="120">
          <template #default="{ row }">
            <strong>{{ pct(row.macroF1) }}</strong>
          </template>
        </el-table-column>
        <el-table-column label="macro-P" width="110">
          <template #default="{ row }">{{ pct(row.macroPrecision) }}</template>
        </el-table-column>
        <el-table-column label="macro-R" width="110">
          <template #default="{ row }">{{ pct(row.macroRecall) }}</template>
        </el-table-column>
        <el-table-column label="耗时" width="120">
          <template #default="{ row }">{{ fmtMs(row.elapsedMs) }}</template>
        </el-table-column>
      </el-table>

      <!-- 一致率：论文里讨论模型差异时最有说服力的一句话 -->
      <h4 class="section-title">两两一致率</h4>
      <div class="agreement-row">
        <el-tag v-for="a in report.agreements" :key="a.modelA + a.modelB" size="large" class="ml8">
          {{ a.modelA }} vs {{ a.modelB }}：{{ pct(a.agreement) }}
        </el-tag>
      </div>

      <h4 class="section-title">混淆矩阵</h4>
      <el-row :gutter="16">
        <el-col v-for="m in report.models" :key="m.model" :span="8">
          <el-card shadow="never" class="cm-card">
            <template #header>{{ m.model }}</template>
            <table class="cm-table">
              <thead>
                <tr>
                  <th></th>
                  <th v-for="p in POLARITIES" :key="p">预测{{ shortLabel(p) }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="actual in POLARITIES" :key="actual">
                  <th>真实{{ shortLabel(actual) }}</th>
                  <td
                    v-for="pred in POLARITIES"
                    :key="pred"
                    :class="{ diagonal: actual === pred, nonzero: cell(m, actual, pred) > 0 }"
                  >
                    {{ cell(m, actual, pred) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </el-card>
        </el-col>
      </el-row>

      <el-alert type="info" :closable="false" class="mt16" :title="confusionHint" />
    </el-card>

    <!-- 方面级评测 -->
    <el-card class="run-card">
      <template #header>
        方面级评测（per-aspect P/R/F1）
        <el-tag v-if="aspectReport" type="success" size="small" class="ml8">
          {{ aspectReport.sampleCount }} 条标注 · {{ aspectReport.model }}
        </el-tag>
      </template>

      <p class="aspect-intro">{{ aspectIntro }}</p>

      <div class="run-row">
        <span class="lbl">模型：</span>
        <el-select v-model="aspectModel" style="width: 200px" size="default">
          <el-option v-for="m in aspectModelChoices" :key="m" :label="m" :value="m" />
        </el-select>
        <el-button
          type="primary"
          data-test="run-aspect"
          :loading="aspectRunning"
          :disabled="!aspectModel"
          @click="runAspect"
        >开始方面级评测</el-button>
        <span v-if="aspectElapsed" class="hint">耗时 {{ fmtMs(aspectElapsed) }}</span>
      </div>

      <el-alert
        v-if="aspectError"
        type="error"
        :closable="false"
        class="mt16"
        :title="aspectError"
      />
    </el-card>

    <el-card v-if="aspectReport" class="result-card">
      <template #header>
        分方面指标
        <el-tag type="warning" size="small" class="ml8">{{ aspectReport.model }}</el-tag>
      </template>

      <el-tabs v-model="aspectTab">
        <el-tab-pane label="全量口径（未提及算第四类）" name="withUnmentioned">
          <p class="mode-hint">{{ modeHint.withUnmentioned }}</p>
          <el-table :data="aspectReport.withUnmentioned" stripe size="small">
            <el-table-column prop="aspect" label="方面" width="110" />
            <el-table-column prop="n" label="n" width="80" />
            <el-table-column label="Accuracy" width="110">
              <template #default="{ row }">{{ pct(row.accuracy) }}</template>
            </el-table-column>
            <el-table-column label="Precision" width="110">
              <template #default="{ row }">{{ pct(row.precision) }}</template>
            </el-table-column>
            <el-table-column label="Recall" width="110">
              <template #default="{ row }">{{ pct(row.recall) }}</template>
            </el-table-column>
            <el-table-column label="F1" width="110">
              <template #default="{ row }">
                <strong>{{ pct(row.f1) }}</strong>
              </template>
            </el-table-column>
            <el-table-column label="备注">
              <template #default="{ row }">
                <span v-if="row.reliable === false" class="warn-text">⚠ {{ row.note }}</span>
                <span v-else class="ok-text">可用</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="严格口径（只算双方都提及）" name="strict">
          <p class="mode-hint">{{ modeHint.strict }}</p>
          <el-table :data="aspectReport.strict" stripe size="small">
            <el-table-column prop="aspect" label="方面" width="110" />
            <el-table-column prop="n" label="n" width="80" />
            <el-table-column label="Accuracy" width="110">
              <template #default="{ row }">{{ pct(row.accuracy) }}</template>
            </el-table-column>
            <el-table-column label="Precision" width="110">
              <template #default="{ row }">{{ pct(row.precision) }}</template>
            </el-table-column>
            <el-table-column label="Recall" width="110">
              <template #default="{ row }">{{ pct(row.recall) }}</template>
            </el-table-column>
            <el-table-column label="F1" width="110">
              <template #default="{ row }">
                <strong>{{ pct(row.f1) }}</strong>
              </template>
            </el-table-column>
            <el-table-column label="备注">
              <template #default="{ row }">
                <span v-if="row.reliable === false" class="warn-text">⚠ {{ row.note }}</span>
                <span v-else class="ok-text">可用</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="检出行为与隐式方面" name="behavior">
          <el-descriptions :column="2" border size="small" class="mb16">
            <el-descriptions-item label="标注认定有态度的实例">
              {{ aspectReport.mentionBehavior.goldMentionedInstances }}
            </el-descriptions-item>
            <el-descriptions-item label="系统判定提及的实例">
              {{ aspectReport.mentionBehavior.predMentionedInstances }}
            </el-descriptions-item>
            <el-descriptions-item label="两者交集">
              {{ aspectReport.mentionBehavior.bothMentioned }}
            </el-descriptions-item>
            <el-descriptions-item label="提及召回率">
              <strong>{{ pct(aspectReport.mentionBehavior.mentionRecall) }}</strong>
            </el-descriptions-item>
            <el-descriptions-item label="标注开口率">
              {{ pct(aspectReport.mentionBehavior.goldMentionRate) }}
            </el-descriptions-item>
            <el-descriptions-item label="系统开口率">
              {{ pct(aspectReport.mentionBehavior.predMentionRate) }}
            </el-descriptions-item>
          </el-descriptions>

          <el-alert type="info" :closable="false" class="mb16"
            :title="aspectReport.mentionBehavior.note" />

          <div class="implicit-head">
            隐式方面检出率
            <el-tag type="danger" size="small" class="ml8">
              {{ pct(aspectReport.implicit.detectionRate) }}
              （{{ aspectReport.implicit.missed }}/{{ aspectReport.implicit.total }} 漏检）
            </el-tag>
          </div>
          <p class="mode-hint">{{ implicitHint }}</p>
          <el-table :data="aspectReport.implicit.perAspect" stripe size="small">
            <el-table-column prop="aspect" label="方面" width="110" />
            <el-table-column prop="implicitCount" label="隐式条数" width="110" />
            <el-table-column prop="missed" label="漏检" width="90" />
            <el-table-column label="检出率" width="110">
              <template #default="{ row }">{{ pct(row.detectionRate) }}</template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>

      <el-alert type="warning" :closable="false" class="mt16" :title="aspectCaveat" />
    </el-card>

    <!-- θ 曲线 -->
    <el-card v-if="theta" class="result-card">
      <template #header>
        θ 敏感性曲线（{{ theta.sampleCount }} 条，L2）
        <el-tag type="warning" size="small" class="ml8">
          最优 θ = {{ theta.bestTheta }}（macro-F1 {{ pct(theta.bestMacroF1) }}）
        </el-tag>
      </template>

      <div ref="thetaChart" class="theta-chart"></div>

      <el-table :data="theta.curve" stripe size="small" class="mt16">
        <el-table-column prop="theta" label="θ" width="90" />
        <el-table-column label="Accuracy" width="120">
          <template #default="{ row }">{{ pct(row.accuracy) }}</template>
        </el-table-column>
        <el-table-column label="macro-F1" width="120">
          <template #default="{ row }">{{ pct(row.macroF1) }}</template>
        </el-table-column>
        <el-table-column label="中性占比" width="120">
          <template #default="{ row }">{{ pct(row.neutralRatio) }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import { adminApi } from '../../api'

const POLARITIES = ['POSITIVE', 'NEUTRAL', 'NEGATIVE']

// 说明文案放在 script 里而不是模板属性中：
// 模板里用普通双引号包属性时，文案内部再出现引号就会把属性提前截断。
// 这里文案本身要引用「错在哪」这类短语，放进模板很容易踩坑。
const confusionHint = '怎么看这张表：Accuracy 会被类别不平衡欺骗，务必与 macro-F1 并列；'
  + '混淆矩阵看的是错在哪个方向，比单一准确率有信息量得多。'

const evalSet = ref({ available: false })
const availableModels = ref([])
const selectedModels = ref([])
const limit = ref(0)

// ===== 方面级评测 =====
// 为什么要并列两个口径：strict 只算双方都提及的样本（会奖励"少报"），
// withUnmentioned 把未提及当第四类（未提及占多数时准确率虚高）。
// 只给一个数字一定会被挑刺，所以页面上用 tab 并列展示，各带一句说明。
const aspectIntro = '在人工复核过的标注集上算六个方面各自的 P/R/F1。'
  + '与上面的文档级评测不同：文档级只看整条评论的正/中/负，这里看每个方面判得准不准。'
const modeHint = {
  withUnmentioned: '把「未提及」当成第四个类别，全量对比。优点是有全局视角；'
    + '缺点是未提及占多数时（如台词 96% 未提及）准确率会虚高。',
  strict: '只对「标注认为有提及、系统也认为有提及」的样本比极性。'
    + '优点是直接反映开口时的判断力；缺点是会奖励少报 —— 只开口一次且说对就能拿满分。'
}
const implicitHint = '隐式方面＝作者确实评价了该维度，但该维度的关键词没出现。'
  + '规则引擎靠锚点词判定，这类表达在构造上就抓不到，所以这个检出率就是它的召回天花板。'
const aspectCaveat = '两种口径必须并列引用，只报一个都会误导。'
  + '另外 n < 20 的指标波动极大，已在「备注」列标出，不可写进结论。'

const aspectModel = ref('')
const aspectRunning = ref(false)
const aspectError = ref('')
const aspectReport = ref(null)
const aspectElapsed = ref(0)
const aspectTab = ref('withUnmentioned')

// 方面级评测优先用 L0（快，全量 287 条约 100ms）；L2 要 20 秒左右。
//
// ⚠️ availableModels 里装的是 {key, name} 对象而不是字符串 ——
// 第一版直接把对象塞进 el-option 的 value，界面上显示成
// {"key":"L0","name":...} 的原始 JSON，点下去也传不对值。
const aspectModelChoices = computed(() => {
  const keys = availableModels.value.map(m => m.key).filter(Boolean)
  const list = keys.length ? keys : ['L0']
  return list.includes('L0') ? ['L0', ...list.filter(m => m !== 'L0')] : list
})

const running = ref(false)
const thetaRunning = ref(false)
const runState = ref(null)          // null | 'ASYNC'
const asyncElapsed = ref(0)
const error = ref('')
const report = ref(null)
const theta = ref(null)
const thetaChart = ref(null)

let pollTimer = null
let tickTimer = null
let chart = null

const hasL2 = computed(() =>
  availableModels.value.some(m => m.key === 'L2' && m.available))
const canRun = computed(() =>
  evalSet.value.available && selectedModels.value.length > 0 && !running.value)

// 预估耗时：基于实测单条成本（L1 ≈ 3.6s、L2 ≈ 90ms、L0 ≈ 0ms）
const estimateHint = computed(() => {
  const n = limit.value > 0 ? limit.value : (evalSet.value.sampleCount || 0)
  if (!n) return ''
  let per = 0
  for (const m of selectedModels.value) {
    if (m === 'L1') per = Math.max(per, 3600)
    else if (m === 'L2') per = Math.max(per, 90)
  }
  if (!per) return ''
  const s = per * n / 1000
  if (s < 1) return ''
  return s > 60
    ? `预计约 ${(s / 60).toFixed(1)} 分钟（将自动转为后台运行）`
    : `预计约 ${s.toFixed(0)} 秒`
})

const pct = (v) => v == null ? '-' : (v * 100).toFixed(1) + '%'
const fmtMs = (ms) => ms == null ? '-' : (ms < 1000 ? ms + ' ms' : (ms / 1000).toFixed(1) + ' s')
const shortLabel = (p) => ({ POSITIVE: '正', NEUTRAL: '中', NEGATIVE: '负' }[p] || p)
const cell = (m, actual, pred) => m.confusionMatrix?.[`${actual}-${pred}`] ?? 0

const loadEvalSet = async () => {
  try {
    evalSet.value = await adminApi.evalSet().then(r => r.data)
  } catch (e) {
    // ⚠️ 这里必须区分「没登录」和「文件真不存在」，否则会误导用户。
    //
    // 原实现失败时只设 error，而模板里 v-else 分支显示「评测集不存在」——
    // 结果未登录访问评测页时，页面告诉用户"评测集不存在"，
    // 让人以为要去找文件，实际只是 token 过期或没登录。
    // 用户就是这样被误导的：报告"评测集不存在用不了评测功能"。
    const status = e.response?.status
    const msg = e.response?.data?.error || e.message
    if (status === 401 || status === 403) {
      evalSet.value = {
        available: false,
        hint: '需要管理员登录才能查看评测集',
        authIssue: true
      }
    } else {
      evalSet.value = { available: false, hint: '加载评测集失败：' + msg }
    }
    error.value = ''
  }
}

// 评测集缺失时给出的标题与建议，按真实原因区分
const evalSetMissingTitle = computed(() => {
  if (evalSet.value.authIssue) return '需要管理员登录'
  return evalSet.value.hint || '评测集不存在'
})

const evalSetMissingHint = computed(() => {
  if (evalSet.value.authIssue) {
    return '评测页是后台功能，未登录或 token 已过期时无法读取。'
      + '请先用管理员账号（admin）登录，再回到本页。'
  }
  return '评测集文件位于 data/annotations/eval-set.csv，'
    + '若确实缺失请运行 data/scripts/build_eval_set.py 重新生成。'
})

const loadModels = async () => {
  try {
    const { data } = await adminApi.modelCapabilities()
    availableModels.value = (data.models || []).filter(m => m.available)
    selectedModels.value = availableModels.value.map(m => m.key)
  } catch (e) {
    console.error('加载模型能力失败', e)
  }
}

const runCompare = async () => {
  running.value = true
  error.value = ''
  report.value = null
  runState.value = null
  const payload = { models: selectedModels.value, limit: limit.value }
  try {
    // 先试同步：L0/L2 通常几秒到十几秒就够了。
    // 后端会拒绝预计过慢的组合（返回 400 + estimatedMs），此时自动转异步 ——
    // 让用户自己去判断"该点哪个接口"是不合理的，那是实现细节。
    const { data } = await adminApi.evalCompare(payload)
    report.value = data
  } catch (e) {
    const body = e.response?.data
    if (e.response?.status === 400 && body?.estimatedMs) {
      await runAsync(payload)
    } else {
      error.value = body?.error || e.message
    }
  } finally {
    if (runState.value !== 'ASYNC') running.value = false
  }
}

const runAsync = async (payload) => {
  try {
    const { data } = await adminApi.evalCompareAsync(payload)
    runState.value = 'ASYNC'
    asyncElapsed.value = 0
    startTicker()
    pollJob(data.taskId)
  } catch (e) {
    error.value = e.response?.data?.error || e.message
    running.value = false
    runState.value = null
  }
}

/**
 * 跑方面级评测。
 *
 * 不做同步/异步自动切换：方面级评测的最慢情况（L1 在全量 287 条上）
 * 理论上要好几分钟，但它不是演示路径上的操作，等就等了。
 * 真要跑 L1 时用户会看到 loading，且 L1 需要联网 —— 若不可用后端会直接返回 400。
 */
const runAspect = async () => {
  aspectRunning.value = true
  aspectError.value = ''
  aspectReport.value = null
  aspectElapsed.value = 0
  try {
    const { data } = await adminApi.evalAspect({ model: aspectModel.value, limit: 0 })
    aspectReport.value = data
    aspectElapsed.value = data.elapsedMs
    aspectTab.value = 'withUnmentioned'
  } catch (e) {
    const status = e.response?.status
    aspectError.value = (status === 401 || status === 403)
      ? '需要管理员登录才能运行方面级评测'
      : (e.response?.data?.error || e.message)
  } finally {
    aspectRunning.value = false
  }
}

const pollJob = (taskId) => {
  clearInterval(pollTimer)
  pollTimer = setInterval(async () => {
    try {
      const { data } = await adminApi.evalJob(taskId)
      if (data.state === 'DONE') {
        stopTimers()
        report.value = data.report
        runState.value = null
        running.value = false
        ElMessage.success(`评测完成，用时 ${fmtMs(data.elapsedMs)}`)
      } else if (data.state === 'FAILED') {
        stopTimers()
        error.value = data.error || '后台评测失败'
        runState.value = null
        running.value = false
      }
    } catch (e) {
      stopTimers()
      error.value = e.response?.data?.error || e.message
      running.value = false
    }
  }, 3000)
}

const startTicker = () => {
  clearInterval(tickTimer)
  tickTimer = setInterval(() => { asyncElapsed.value += 1 }, 1000)
}

const stopTimers = () => {
  clearInterval(pollTimer)
  clearInterval(tickTimer)
  pollTimer = null
  tickTimer = null
}

const runTheta = async () => {
  thetaRunning.value = true
  error.value = ''
  try {
    const { data } = await adminApi.evalTheta({ limit: limit.value || 120 })
    theta.value = data
    await nextTick()
    renderTheta()
  } catch (e) {
    error.value = e.response?.data?.error || e.message
  } finally {
    thetaRunning.value = false
  }
}

const renderTheta = async () => {
  await nextTick()
  if (!thetaChart.value) return
  if (!chart) chart = echarts.init(thetaChart.value)
  const xs = theta.value.curve.map(p => p.theta)
  chart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['macro-F1', 'Accuracy', '中性占比'] },
    grid: { left: 50, right: 30, top: 40, bottom: 40 },
    xAxis: { type: 'category', data: xs, name: 'θ' },
    yAxis: { type: 'value', min: 0, max: 1 },
    series: [
      { name: 'macro-F1', type: 'line', smooth: true, data: theta.value.curve.map(p => p.macroF1) },
      { name: 'Accuracy', type: 'line', smooth: true, data: theta.value.curve.map(p => p.accuracy) },
      { name: '中性占比', type: 'line', smooth: true, lineStyle: { type: 'dashed' },
        data: theta.value.curve.map(p => p.neutralRatio) }
    ]
  })
}

const onResize = () => chart && chart.resize()

onMounted(async () => {
  await Promise.all([loadEvalSet(), loadModels()])
  // 方面级评测默认选 L0：最快（全量 287 条约 100ms），先让人看到结果再考虑换慢的模型
  aspectModel.value = aspectModelChoices.value[0] || 'L0'
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  stopTimers()
  window.removeEventListener('resize', onResize)
  if (chart) { chart.dispose(); chart = null }
})
</script>

<style scoped>
.eval-page { padding: 20px; }
.ml8 { margin-left: 8px; }
.mt8 { margin-top: 8px; }
.mt16 { margin-top: 16px; }
.set-card, .run-card { margin-bottom: 20px; }
.run-card { margin-bottom: 20px; }
.set-row, .run-row { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; }
.label { color: #606266; font-size: 13px; min-width: 70px; }
.hint { color: #909399; font-size: 13px; }
.golden-alert { margin-top: 12px; }
.result-card { margin-bottom: 20px; }
.section-title { margin: 20px 0 10px; font-size: 14px; color: #303133; }
.agreement-row { display: flex; flex-wrap: wrap; gap: 8px; }
.cm-card { font-size: 13px; }
.cm-table { width: 100%; border-collapse: collapse; text-align: center; }
.cm-table th, .cm-table td { border: 1px solid #ebeef5; padding: 6px 4px; }
.cm-table th { background: #fafafa; font-weight: 500; color: #606266; }
.cm-table td.diagonal { background: #f0f9eb; }
.cm-table td.nonzero { font-weight: 600; }
.theta-chart { height: 320px; }
/* 方面级评测 */
.aspect-intro { color: #606266; font-size: 13px; line-height: 1.7; margin: 0 0 14px; }
.mode-hint { color: #909399; font-size: 12px; line-height: 1.6; margin: 0 0 10px; }
.implicit-head { font-size: 14px; color: #303133; margin: 4px 0 6px; }
.warn-text { color: #e6a23c; font-size: 12px; }
.ok-text { color: #67c23a; font-size: 12px; }
.mb16 { margin-bottom: 16px; }
</style>
