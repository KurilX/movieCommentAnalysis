<template>
  <div class="submit-page page">
    <header class="head">
      <p class="kicker">实时分析 · 单条影评</p>
      <h1 class="h-display head-title">写一句影评，<br>看它落在哪一维。</h1>
      <p class="lede head-lede">
        系统会同时给出整体情感与五个方面的判定。选哪个模型就用哪个模型 ——
        不可用的模型会就地说明原因，不会偷偷换成别的。
      </p>
    </header>

    <!-- ===== 输入区 ===== -->
    <section class="block">
      <div class="section-head">
        <p class="kicker">输入影评</p>
        <span class="mono-note" v-if="commentText.length">{{ commentText.length }} / 500</span>
      </div>

      <textarea
        v-model="commentText"
        class="ink-textarea"
        rows="3"
        maxlength="500"
        placeholder="例如：剧情紧凑演技在线，但是画面特效有点粗糙"
        @input="trimToLimit"
      ></textarea>

      <!-- 模型选择：可用性来自后端，不在前端硬编码。
           用文字型选项而不是按钮组：按钮组会占掉一整行视觉权重，
           而这里「选哪个模型」是次要决策。 -->
      <div class="model-row">
        <span class="model-label">分析方案</span>
        <div class="model-opts">
          <button
            v-for="m in models"
            :key="m.key"
            type="button"
            class="model-opt"
            :data-active="selectedModel === m.key"
            :data-available="m.available"
            :disabled="capabilitiesLoading"
            :title="m.available ? '' : m.reason"
            @click="m.available && (selectedModel = m.key)"
          >
            {{ modelLabel(m) }}
            <span v-if="!m.available" class="model-off">不可用</span>
          </button>
        </div>
      </div>

      <!-- 不可用原因就地说明，而不是让人点灰按钮猜 -->
      <p v-if="selectedCapability && !selectedCapability.available" class="model-reason">
        {{ modelLabel(selectedCapability) }} 当前不可用：{{ selectedCapability.reason }}
      </p>

      <button
        type="button"
        class="btn-ink run-btn"
        :disabled="!commentText.trim() || !selectedCapability?.available || analyzing"
        @click="handleAnalyze"
      >
        {{ analyzing ? '分析中…' : '开始分析' }}
      </button>

      <p class="caption" v-if="selectedModel === 'L1'">
        L1 是推理模型，单条约 3–4 秒；结果通过异步任务返回。
      </p>
    </section>

    <!-- ===== 结果 =====
         结果块用 transition 包住：点「开始分析」后结果是在原位置长出来的，
         不做过渡会「啪」地出现一整段复杂表格，容易被当成页面跳变。 -->
    <transition name="rise">
    <section v-if="result" class="block result">
      <div class="section-head">
        <p class="kicker">分析结果</p>
        <span class="mono-note">{{ result.analyzerName || selectedModel }}</span>
      </div>

      <!-- 极性 + 置信度：大号数字在前，标签在后 -->
      <div class="polarity-head">
        <span class="polarity-word" :data-p="result.polarity">{{ polarityLabel(result.polarity) }}</span>
        <span class="polarity-conf">
          <span class="figure conf-num">{{ (result.confidence * 100).toFixed(0) }}</span>
          <span class="unit">% 置信度</span>
        </span>
      </div>

      <!-- 触发词 -->
      <div v-if="result.triggerWords?.length" class="trigger-row">
        <span class="trigger-label">触发词</span>
        <span class="trigger-words">
          <span v-for="w in [...new Set(result.triggerWords)]" :key="w" class="tw">{{ w }}</span>
        </span>
      </div>

      <!-- 方面判定：五个维度逐条给出极性与置信度 -->
      <div class="aspect-section" v-if="aspectRows.length">
        <div class="section-head">
          <p class="kicker">方面判定 · {{ aspectRows.length }} 个维度</p>
        </div>
        <table class="dtable">
          <thead>
            <tr>
              <th>维度</th>
              <th>判定</th>
              <th class="num">置信度</th>
              <th>触发词</th>
            </tr>
          </thead>
          <tbody class="reveal-seq">
            <tr v-for="(row, ri) in aspectRows" :key="row.name" :style="{ '--i': ri }">
              <td class="name">{{ row.name }}</td>
              <td>
                <span class="polarity-mini" :data-p="row.polarity">{{ polarityLabel(row.polarity) }}</span>
              </td>
              <td class="num">{{ (row.confidence * 100).toFixed(0) }}%</td>
              <td class="trigger-cell">
                <span v-for="w in row.triggerWords" :key="w" class="tw small">{{ w }}</span>
                <span v-if="!row.triggerWords.length" class="dash">—</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- L1 异步结果 -->
      <div v-if="llmResult" class="llm-box">
        <p class="kicker">大模型结果 · 异步返回</p>
        <p class="llm-line">
          极性 <b :data-p="llmResult.polarity">{{ polarityLabel(llmResult.polarity) }}</b>
          · 置信度 <b>{{ (llmResult.confidence * 100).toFixed(1) }}%</b>
        </p>
      </div>
      <p v-else-if="selectedModel === 'L1' && analyzing" class="state-note">
        大模型分析中…（约 3–4 秒）
      </p>
    </section>
    </transition>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { commentApi, modelApi } from '../api'

/**
 * 草稿保存：被 401 踢去登录时不丢已写的内容。
 *
 * 用 sessionStorage 而不是 localStorage：草稿是本次会话的临时内容，
 * 关掉标签页就该清掉；localStorage 会让隔天打开还残留上一条无关文本。
 */
const DRAFT_KEY = 'submit_draft'

const commentText = ref(sessionStorage.getItem(DRAFT_KEY) || '')
watch(commentText, (v) => {
  if (v) {
    sessionStorage.setItem(DRAFT_KEY, v)
  } else {
    sessionStorage.removeItem(DRAFT_KEY)
  }
})

/** 中文输入法下 maxlength 在部分浏览器不生效，手动截断兜底。 */
const trimToLimit = () => {
  if (commentText.value.length > 500) {
    commentText.value = commentText.value.slice(0, 500)
  }
}

const selectedModel = ref(null)
const models = ref([])
const capabilitiesLoading = ref(true)
const analyzing = ref(false)
const result = ref(null)
const llmResult = ref(null)

const LABELS = {
  L0: 'L0 规则引擎',
  L2: 'L2 本地模型',
  L1: 'L1 大模型'
}

const modelLabel = (m) => LABELS[m?.key] || m?.name || m?.key || ''

const selectedCapability = computed(
  () => models.value.find(m => m.key === selectedModel.value) || null
)

const aspectRows = computed(() => {
  if (!result.value?.aspects) return []
  return Object.entries(result.value.aspects).map(([name, d]) => ({
    name,
    polarity: d.polarity,
    confidence: d.confidence || 0,
    triggerWords: [...new Set(d.triggerWords || [])]
  }))
})

const loadCapabilities = async () => {
  capabilitiesLoading.value = true
  try {
    const { data } = await modelApi.capabilities()
    models.value = data.models || []
    // 默认模型也可能不可用（配置成 L2 但模型没导出），回落到第一个可用的
    const preferred = models.value.find(m => m.key === data.defaultModel && m.available)
    const fallback = models.value.find(m => m.available)
    selectedModel.value = (preferred || fallback || models.value[0])?.key || null
  } catch (e) {
    console.error('加载模型能力失败', e)
    // 兜底：至少让 L0 能用，保证页面不是死的
    models.value = [{ key: 'L0', name: 'L0-rule', available: true, reason: null }]
    selectedModel.value = 'L0'
  } finally {
    capabilitiesLoading.value = false
  }
}

const handleAnalyze = async () => {
  analyzing.value = true
  result.value = null
  llmResult.value = null

  try {
    const { data } = await commentApi.submit({
      text: commentText.value,
      model: selectedModel.value
    })
    result.value = data.result
    // 提交成功：草稿已完成使命，清掉，避免下次进来重复提交
    sessionStorage.removeItem(DRAFT_KEY)

    if (selectedModel.value === 'L1') {
      pollLlmResult(data.taskId)
    }
  } catch (e) {
    // 后端对「模型不可用」返回 4xx 并说明缺什么 —— 原样透出，不吞成通用错误
    const reason = e.response?.data?.error
    if (reason) {
      ElMessage.error(reason)
    } else {
      console.error('分析失败', e)
      ElMessage.error('分析失败，请稍后重试')
    }
  } finally {
    analyzing.value = false
  }
}

const pollLlmResult = async (taskId) => {
  if (!taskId) return
  let attempts = 0
  const timer = setInterval(async () => {
    attempts++
    try {
      const { data } = await commentApi.pollResult(taskId)
      if (data.result) {
        llmResult.value = data.result
        clearInterval(timer)
      }
    } catch (e) {
      console.error('轮询失败', e)
    }
    if (attempts > 10) clearInterval(timer)
  }, 500)
}

const polarityLabel = (p) => ({
  POSITIVE: '正面',
  NEGATIVE: '负面',
  NEUTRAL: '中性'
}[p] || '中性')

onMounted(loadCapabilities)
</script>

<style scoped>
.submit-page { padding-top: var(--sp-7); padding-bottom: var(--sp-8); max-width: 900px; }

.head { margin-bottom: var(--sp-7); }
.head-title { max-width: 20ch; }
.head-lede { margin-top: var(--sp-4); }

.block { margin-bottom: var(--sp-7); }

.mono-note {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  text-transform: uppercase;
}

/* 下划线多行输入：去掉了 Element 的圆角边框盒，
   靠一条底线 + 大号正文让「写作」这件事有仪式感 */
.ink-textarea {
  width: 100%;
  border: 0;
  border-bottom: 1px solid var(--ink);
  background: transparent;
  font-family: var(--sans);
  font-size: 17px;
  line-height: 1.75;
  color: var(--ink);
  padding: var(--sp-3) 0;
  resize: vertical;
  outline: none;
  min-height: 96px;
}

.ink-textarea::placeholder { color: var(--ink-3); }

/* ---------- 模型选择 ---------- */
.model-row {
  display: flex;
  align-items: baseline;
  gap: var(--sp-5);
  margin-top: var(--sp-5);
  flex-wrap: wrap;
}

.model-label {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  flex-shrink: 0;
}

.model-opts { display: flex; gap: var(--sp-4); flex-wrap: wrap; }

.model-opt {
  font-family: var(--sans);
  font-size: 13px;
  letter-spacing: 0.04em;
  background: none;
  border: 0;
  border-bottom: 2px solid transparent;
  padding: 0 0 4px;
  cursor: pointer;
  color: var(--ink-2);
}

.model-opt[data-active="true"] {
  color: var(--ink);
  border-bottom-color: var(--ink);
}

.model-opt[data-available="false"] {
  color: var(--ink-3);
  cursor: not-allowed;
  text-decoration: line-through;
  text-decoration-color: var(--rule-strong);
}

.model-off {
  font-family: var(--mono);
  font-size: 9px;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--accent);
  margin-left: 6px;
  text-decoration: none;
  display: inline-block;
}

.model-reason {
  margin: var(--sp-3) 0 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--accent);
  border-left: 2px solid var(--accent);
  padding-left: var(--sp-3);
}

.run-btn { margin-top: var(--sp-5); }

/* ---------- 结果 ---------- */
.polarity-head {
  display: flex;
  align-items: baseline;
  gap: var(--sp-5);
  padding: var(--sp-4) 0;
  border-top: 2px solid var(--ink);
  border-bottom: 1px solid var(--rule);
  flex-wrap: wrap;
}

.polarity-word {
  font-family: var(--serif);
  font-size: 52px;
  line-height: 1;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.polarity-word[data-p="POSITIVE"] { color: var(--ink); }
.polarity-word[data-p="NEGATIVE"] { color: var(--accent); }
.polarity-word[data-p="NEUTRAL"] { color: var(--ink-3); }

.polarity-conf { display: flex; align-items: baseline; gap: 4px; }

.conf-num { font-size: 34px; }

/* 触发词：等宽小字列表，不用胶囊 */
.trigger-row {
  display: flex;
  align-items: baseline;
  gap: var(--sp-4);
  padding: var(--sp-4) 0;
  border-bottom: 1px solid var(--rule);
  flex-wrap: wrap;
}

.trigger-label {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  flex-shrink: 0;
}

.trigger-words { display: flex; gap: var(--sp-3); flex-wrap: wrap; }

.tw {
  font-family: var(--mono);
  font-size: 12px;
  color: var(--ink);
  border-bottom: 1px solid var(--rule-strong);
  padding-bottom: 1px;
}

.tw.small { font-size: 10.5px; color: var(--ink-2); }

.aspect-section { margin-top: var(--sp-6); }

.polarity-mini {
  font-family: var(--mono);
  font-size: 11px;
  letter-spacing: 0.06em;
}

.polarity-mini[data-p="POSITIVE"] { color: #2F6B3F; }
.polarity-mini[data-p="NEGATIVE"] { color: var(--accent); }
.polarity-mini[data-p="NEUTRAL"] { color: var(--ink-3); }

.trigger-cell { color: var(--ink-3); }
.trigger-cell .tw { margin-right: var(--sp-2); }
.dash { color: var(--rule-strong); }

.llm-box {
  margin-top: var(--sp-6);
  padding: var(--sp-4) 0;
  border-top: 2px solid var(--ink);
}

.llm-line {
  font-family: var(--serif);
  font-size: 19px;
  margin: 0;
  color: var(--ink-2);
}

.llm-line b { color: var(--ink); }
.llm-line b[data-p="NEGATIVE"] { color: var(--accent); }

@media (max-width: 700px) {
  .ink-textarea { font-size: 16px; }
  .polarity-word { font-size: 40px; }
}
</style>
