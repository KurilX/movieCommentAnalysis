<template>
  <AdminShell kicker="管理后台 · 评测" title="评测与实验数据">
    <!-- ===== 线上评测：系统结论 vs 用户判断的一致率 =====
         放在最上面是有意的：它是唯一衡量「这个建议到底对不对」的指标。
         下面那些离线指标（Acc / macro-F1 / per-aspect）测的是文档级情感分类，
         不是「系统给的观影建议准不准」—— 两者不是一回事。 -->
    <el-card class="set-card">
      <template #header>
        线上评测 · 观影建议一致率
        <el-tag v-if="fbOverview.reliable" type="success" size="small" class="ml8">样本充足</el-tag>
        <el-tag v-else type="warning" size="small" class="ml8">样本不足</el-tag>
      </template>

      <div class="set-row">
        <span class="label">总票数</span>
        <strong>{{ fbOverview.totalVotes || 0 }}</strong>
        <span class="label" style="margin-left: 24px">认为准</span>
        <strong>{{ fbOverview.agreeCount || 0 }}</strong>
        <span class="label" style="margin-left: 16px">认为不准</span>
        <strong>{{ fbOverview.disagreeCount || 0 }}</strong>
        <span v-if="fbOverview.agreementRate !== null && fbOverview.agreementRate !== undefined" class="label" style="margin-left: 24px">
          一致率
        </span>
        <strong v-if="fbOverview.agreementRate !== null && fbOverview.agreementRate !== undefined">
          {{ (fbOverview.agreementRate * 100).toFixed(1) }}%
        </strong>
      </div>

      <el-table v-if="fbOverview.byVerdict?.length" :data="fbOverview.byVerdict" size="small" stripe class="mt8">
        <el-table-column prop="verdict" label="系统当时给的结论" width="200" />
        <el-table-column prop="agree" label="认为准" width="100" />
        <el-table-column prop="disagree" label="认为不准" width="110" />
        <el-table-column prop="total" label="总票数" width="100" />
        <el-table-column label="一致率" width="120">
          <template #default="{ row }">{{ pct(row.agreementRate) }}</template>
        </el-table-column>
      </el-table>

      <el-alert type="info" :closable="false" class="mt8" :title="fbOverview.note || '加载中…'" />

      <p class="mode-hint mt8">
        为什么这个指标重要：离线 macro-F1 衡量的是「三分类判得准不准」，
        而用户真正关心的是「你说的值得一看，到底准不准」。
        后者只能靠用户反馈来测。分结论统计是必要的 ——
        只看总体一致率会掩盖「说推荐时准、说不推荐时不准」这类结构性偏差。
      </p>
    </el-card>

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
        <el-select v-model="aspectModel" style="width: 260px" size="default">
          <el-option
            v-for="m in aspectModelChoices"
            :key="m"
            :label="m + '（' + strategyLabel(m) + '）'"
            :value="m"
          />
        </el-select>
        <el-button
          type="primary"
          data-test="run-aspect"
          :loading="aspectRunning"
          :disabled="!aspectModel"
          @click="runAspect"
        >开始方面级评测</el-button>
        <span v-if="aspectElapsed" class="hint">耗时 {{ fmtMs(aspectElapsed) }}</span>
        <span v-if="aspectAsync" class="hint">
          后台运行中 {{ aspectAsyncElapsed }} s —— L1 逐条调用大模型，可以先去别的页面
        </span>
        <span v-else-if="aspectModel === 'L1'" class="hint hint-warn">
          L1 全量约 12 分钟，将自动转后台运行
        </span>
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
        <el-tag
          :type="aspectReport.aspectStrategy === 'SEMANTIC' ? 'success' : 'info'"
          size="small"
          class="ml8"
        >{{ strategyLabel(aspectReport.modelKey) }}</el-tag>
        <el-tag v-if="aspectReport.failedCount > 0" type="danger" size="small" class="ml8">
          {{ aspectReport.failedCount }} 条失败已排除
        </el-tag>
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

          <!-- 全量口径的整体警告：这一整个 tab 的数字都不能当结论用。
               逐行 n 都是 287（全员），所以「可用」说的是样本量，
               不是这个口径的可信度 —— 两者不是一回事，必须分开讲。 -->
          <div class="mode-warn">
            <p>
              <b>这个口径的数字不要写进论文结论。</b>
              每维 n 都是 287（全员），所以逐行看都是「可用」；
              但未提及占比极高的维度（台词 96% 未提及），
              全猜「未提及」就能拿到 96% 的 Accuracy ——
              这里的 Accuracy 衡量的是「会不会说没提」，不是「判得准不准」。
              它只适合横向对比模型，不能单独引用。
            </p>
          </div>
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

          <!-- 严格口径才是能写结论的那个，但样本量卡得很死：
               257 条标注里，只有「剧情」一维的 n（47）跨过 20 条门槛。 -->
          <div class="mode-warn">
            <p>
              <b>这是唯一能写进结论的口径</b>，因为它只统计「标注说有、系统也说了」的样本。
              代价是样本量骤减：287 条标注里只有「剧情」（n=47）跨过 20 条门槛，
              其余五维全部标为仅参照 —— 这也是为什么论文只能报「剧情」的 per-aspect 指标，
              其他维度必须写明「样本不足，仅供参照」。
            </p>
          </div>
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
  </AdminShell>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import AdminShell from '../../components/AdminShell.vue'
import { adminApi, feedbackApi } from '../../api'

const POLARITIES = ['POSITIVE', 'NEUTRAL', 'NEGATIVE']

// 说明文案放在 script 里而不是模板属性中：
// 模板里用普通双引号包属性时，文案内部再出现引号就会把属性提前截断。
// 这里文案本身要引用「错在哪」这类短语，放进模板很容易踩坑。
const confusionHint = '怎么看这张表：Accuracy 会被类别不平衡欺骗，务必与 macro-F1 并列；'
  + '混淆矩阵看的是错在哪个方向，比单一准确率有信息量得多。'

const evalSet = ref({ available: false })

/**
 * 线上评测（观影建议一致率）。
 *
 * 加载失败不阻塞页面 —— 离线评测才是这页的主体，
 * 反馈数据可能因为还没人投票而全为 0，那不算错误。
 */
const fbOverview = ref({ totalVotes: 0, agreeCount: 0, disagreeCount: 0, agreementRate: null, reliable: false, byVerdict: [], note: '' })

const loadFeedback = async () => {
  try {
    const { data } = await feedbackApi.overview()
    fbOverview.value = data
  } catch (e) {
    console.warn('加载线上评测失败', e.message)
  }
}

const availableModels = ref([])
const selectedModels = ref([])
const limit = ref(0)

// ===== 方面级评测 =====
// 为什么要并列两个口径：strict 只算双方都提及的样本（会奖励"少报"），
// withUnmentioned 把未提及当第四类（未提及占多数时准确率虚高）。
// 只给一个数字一定会被挑刺，所以页面上用 tab 并列展示，各带一句说明。
// ⚠️ 别只写「六个方面」：评测集确实标注了六个（含台词），
// 但展示口径只输出五个 —— 台词因每部中位仅 2 条被
// AnalysisService.DISPLAYED_ASPECTS 排除。用户会数不出第六个在哪，
// 所以要把「评测了但界面不展示」这层差别写出来。
const aspectIntro = '在人工复核过的标注集上算六个方面各自的 P/R/F1 —— '
  + '标注集标了全部六维（含台词），而展示口径只输出五维，'
  + '所以「台词」那一行属于评测了但界面不展示的参考项。'
  + '与上面的文档级评测不同：文档级只看整条评论的正/中/负，这里看每个方面判得准不准。'
  + '⚠️ 模型之间的差别不只是"换个模型"：L0/L2 走规则锚点（靠「剧情」「演技」这类词判断有没有提这个方面），'
  + 'L1 走语义判定（由大模型直接理解这句话在评价哪个方面）。'
  + '两者的隐式方面检出率差得很远，这正是本页最重要的对比。'
const modeHint = {
  withUnmentioned: '把「未提及」当成第四个类别，全量对比。优点是有全局视角；'
    + '缺点是未提及占多数时（如台词 96% 未提及）准确率会虚高。',
  strict: '只对「标注认为有提及、系统也认为有提及」的样本比极性。'
    + '优点是直接反映开口时的判断力；缺点是会奖励少报 —— 只开口一次且说对就能拿满分。'
}
const implicitHint = '隐式方面＝作者确实评价了该维度，但该维度的关键词没出现。'
  + '规则锚定只能靠锚点词，这类表达在构造上就抓不到；语义判定不依赖关键词，所以这个数字的对比就是方法差异的直接证据。'
const aspectCaveat = '两种口径必须并列引用，只报一个都会误导。'
  + '另外 n < 20 的指标波动极大，已在「备注」列标出，不可写进结论。'

// 方面识别方式的中文名。后端在报告里给出 aspectStrategy（SEMANTIC / RULE_ANCHOR），
// 但模型下拉框在还没跑评测时就要能看出差别，所以按模型标识本地映射一份。
const strategyLabel = (modelKey) => ({
  L1: '语义判定',
  L0: '规则锚点',
  L2: '规则锚点'
}[modelKey] || (modelKey ? '规则锚点' : ''))

const aspectModel = ref('')
const aspectRunning = ref(false)
const aspectError = ref('')
const aspectReport = ref(null)
const aspectElapsed = ref(0)
const aspectTab = ref('withUnmentioned')
const aspectAsync = ref(false)          // L1 走后台任务
const aspectAsyncElapsed = ref(0)
let aspectPollTimer = null
let aspectTickTimer = null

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
 * 两条路径，按后端估算自动选（与文档级对比同一个原则：不把实现细节推给用户）：
 * - L0/L2：同步，几百毫秒到 20 秒，直接等。
 * - L1：**必须异步**。287 条约 12 分钟，任何 HTTP 超时都兜不住；
 *   而且 axios 默认 10 秒（api.js），不转异步就会在 10 秒时被前端中断 ——
 *   用户看到"超时"，服务端还在继续烧大模型配额，是最难解释的一种失败。
 *
 * 后端对预计超时的同步请求会返回 400 + estimatedMs，这里兜住它自动转异步，
 * 不给用户"该点哪个接口"这种问题。
 */
const runAspect = async () => {
  aspectRunning.value = true
  aspectError.value = ''
  aspectReport.value = null
  aspectElapsed.value = 0
  const payload = { model: aspectModel.value, limit: 0 }
  try {
    const { data } = await adminApi.evalAspect(payload, { timeout: 2 * 60 * 1000 })
    applyAspectReport(data, data.elapsedMs)
  } catch (e) {
    const body = e.response?.data
    if (e.response?.status === 400 && body?.estimatedMs) {
      await runAspectAsync(payload)
      return
    }
    aspectError.value = (e.response?.status === 401 || e.response?.status === 403)
      ? '需要管理员登录才能运行方面级评测'
      : (body?.error || e.message)
    aspectRunning.value = false
  }
}

const applyAspectReport = (data, elapsedMs) => {
  aspectReport.value = data
  aspectElapsed.value = elapsedMs
  aspectTab.value = 'withUnmentioned'
}

const runAspectAsync = async (payload) => {
  aspectAsync.value = true
  aspectAsyncElapsed.value = 0
  startAspectTicker()
  try {
    const { data } = await adminApi.evalAspectAsync(payload)
    pollAspectJob(data.taskId)
  } catch (e) {
    stopAspectTimers()
    aspectAsync.value = false
    aspectRunning.value = false
    aspectError.value = e.response?.data?.error || e.message
  }
}

/**
 * 轮询方面级评测任务。
 *
 * 间隔 3 秒：L1 是逐条模型调用，任务状态不会高频变化，
 * 太密只是白打接口；太疏则 12 分钟里用户看不到任何进展。
 */
const pollAspectJob = (taskId) => {
  clearInterval(aspectPollTimer)
  aspectPollTimer = setInterval(async () => {
    try {
      const { data } = await adminApi.evalAspectJob(taskId)
      if (data.state === 'DONE') {
        stopAspectTimers()
        applyAspectReport(data.report, data.elapsedMs)
        aspectAsync.value = false
        aspectRunning.value = false
        ElMessage.success(`方面级评测完成，用时 ${fmtMs(data.elapsedMs)}`)
      } else if (data.state === 'FAILED') {
        stopAspectTimers()
        aspectAsync.value = false
        aspectRunning.value = false
        aspectError.value = data.error || '后台方面级评测失败'
      }
    } catch (e) {
      stopAspectTimers()
      aspectAsync.value = false
      aspectRunning.value = false
      aspectError.value = e.response?.data?.error || e.message
    }
  }, 3000)
}

const startAspectTicker = () => {
  clearInterval(aspectTickTimer)
  aspectTickTimer = setInterval(() => { aspectAsyncElapsed.value += 1 }, 1000)
}

const stopAspectTimers = () => {
  clearInterval(aspectPollTimer)
  clearInterval(aspectTickTimer)
  aspectPollTimer = null
  aspectTickTimer = null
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
  // 三条线的颜色只能分到墨色 / 暗红 / 浅灰三档：这套配色里没有第四个语义色。
  // 中性占比用虚线，即使与 Accuracy 同为灰调也能靠线型区分。
  const INK = '#17130F'
  const ACCENT = '#A6301B'
  const MUTED = '#B9AE9C'
  chart.setOption({
    grid: { left: 8, right: 16, top: 44, bottom: 8, containLabel: true },
    tooltip: {
      trigger: 'axis',
      backgroundColor: INK,
      borderWidth: 0,
      textStyle: { color: '#F6F2EA', fontSize: 12 }
    },
    legend: {
      data: ['macro-F1', 'Accuracy', '中性占比'],
      top: 0,
      left: 0,
      itemWidth: 10,
      itemHeight: 10,
      textStyle: { color: '#4A423A', fontSize: 11 }
    },
    xAxis: {
      type: 'category',
      data: xs,
      name: 'θ',
      nameTextStyle: { color: '#8A7F72', fontSize: 11 },
      axisLine: { lineStyle: { color: INK } },
      axisTick: { show: false },
      axisLabel: { color: '#17130F', fontSize: 10 }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 1,
      splitLine: { lineStyle: { color: '#D9D0C1' } },
      axisLabel: { color: '#8A7F72', fontSize: 10 }
    },
    series: [
      { name: 'macro-F1', type: 'line', smooth: true, symbolSize: 4,
        itemStyle: { color: INK }, lineStyle: { color: INK, width: 2 },
        data: theta.value.curve.map(p => p.macroF1) },
      { name: 'Accuracy', type: 'line', smooth: true, symbolSize: 4,
        itemStyle: { color: ACCENT }, lineStyle: { color: ACCENT, width: 2 },
        data: theta.value.curve.map(p => p.accuracy) },
      { name: '中性占比', type: 'line', smooth: true, symbolSize: 3,
        itemStyle: { color: MUTED }, lineStyle: { color: MUTED, width: 1.5, type: 'dashed' },
        data: theta.value.curve.map(p => p.neutralRatio) }
    ]
  })
}

const onResize = () => chart && chart.resize()

onMounted(async () => {
  await Promise.all([loadEvalSet(), loadModels(), loadFeedback()])
  // 方面级评测默认选 L0：最快（全量 287 条约 100ms），先让人看到结果再考虑换慢的模型
  aspectModel.value = aspectModelChoices.value[0] || 'L0'
  window.addEventListener('resize', onResize)

  // 打开就自动跑一次方面级评测。
  //
  // 为什么要自动跑：这页的全部价值是「系统到底准不准」，
  // 但三个按钮都不点的话页面只有一堆说明文字，结论区完全是空的 ——
  // 用户看到的是一个「什么结论都没有」的评测页，会以为功能坏了。
  // 方面级评测 L0 全量只要约 140ms（实测），代价极小，没有理由让人等一次点击。
  //
  // 文档级对比（L0+L2，60 条约 6 秒）不自动跑：它慢一个数量级，
  // 且每次进页面都重算会给后端添无谓的负载。
  if (aspectModel.value) {
    runAspect()
  }
})

onBeforeUnmount(() => {
  stopTimers()
  stopAspectTimers()
  window.removeEventListener('resize', onResize)
  if (chart) { chart.dispose(); chart = null }
})
</script>

<style scoped>
/* 评测页保留 el-table 等组件承载密集表格（重写风险高、收益低），
   这里只做视觉对齐：把间距、颜色、字号拉进设计系统，去掉蓝色与圆角。

   ⚠️ 不要在这里改 .eval-page —— 模板根节点已换成 AdminShell，
   那个类名不再存在。 */
.ml8 { margin-left: 8px; }
.mt8 { margin-top: 8px; }
.mt16 { margin-top: 16px; }
.mb16 { margin-bottom: 16px; }

.set-card, .run-card, .result-card { margin-bottom: var(--sp-6); }

.set-row, .run-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--sp-3);
  margin-bottom: var(--sp-3);
}

.label { color: var(--ink-3); font-size: 12px; min-width: 70px; letter-spacing: 0.04em; }
.lbl { color: var(--ink-3); font-size: 12px; }

.hint { color: var(--ink-3); font-size: 12px; line-height: 1.6; }
/* L1 耗时的提醒：不用红色（那是错误色），用强调暗红只做提示 */
.hint-warn { color: var(--accent); }

.golden-alert { margin-top: var(--sp-3); }

.section-title {
  margin: var(--sp-5) 0 var(--sp-3);
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  font-weight: 400;
}

.agreement-row { display: flex; flex-wrap: wrap; gap: var(--sp-2); }

/* 混淆矩阵：靠细线分格，不用背景色块。
   diagonal 用浅纸色标出对角线，而不是绿色高亮 —— 绿色在这套配色里没有语义位置。 */
.cm-card { font-size: 13px; }
.cm-table { width: 100%; border-collapse: collapse; text-align: center; }
.cm-table th, .cm-table td {
  border: 1px solid var(--rule);
  padding: 6px 4px;
  font-variant-numeric: tabular-nums;
}
.cm-table th {
  background: transparent;
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.06em;
  color: var(--ink-3);
  font-weight: 400;
}
.cm-table td.diagonal { background: var(--paper-2); }
.cm-table td.nonzero { font-weight: 600; color: var(--ink); }
.cm-table td { color: var(--ink-3); }

.theta-chart { height: 320px; }

/* 方面级评测 */
.aspect-intro {
  color: var(--ink-2);
  font-size: 12.5px;
  line-height: 1.75;
  margin: 0 0 var(--sp-4);
  max-width: 78ch;
}

.mode-hint {
  color: var(--ink-3);
  font-size: 12px;
  line-height: 1.7;
  margin: 0 0 var(--sp-3);
  max-width: 78ch;
}

.implicit-head {
  font-size: 13px;
  color: var(--ink);
  margin: var(--sp-2) 0 var(--sp-2);
}

.warn-text { color: #8A6A1F; font-size: 11.5px; }
.ok-text { color: var(--ink-3); font-size: 11.5px; }

/* 口径警告块：这一块存在的意义是阻止「把虚高的数字写进论文」。
   用左侧暗红竖线 + 纸色底，比 el-alert 更能与表格咬合。 */
.mode-warn {
  margin: var(--sp-4) 0 var(--sp-2);
  padding: var(--sp-3) var(--sp-4);
  background: var(--paper-2);
  border-left: 3px solid var(--accent);
}

.mode-warn p {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.75;
  color: var(--ink-2);
  max-width: 92ch;
}

.mode-warn b { color: var(--ink); font-weight: 600; }
</style>
