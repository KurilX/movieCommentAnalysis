<template>
  <div class="submit-page">
    <el-card>
      <template #header>
        <h2>评论情感分析</h2>
      </template>

      <!-- 输入区 -->
      <el-input
        v-model="commentText"
        type="textarea"
        :rows="4"
        placeholder="请输入电影评论，例如：剧情紧凑演技在线，但是画面特效有点粗糙"
        maxlength="500"
        show-word-limit
      />

      <!-- 模型选择：可用性来自后端，不在前端硬编码 -->
      <div class="model-selector">
        <span>分析方案：</span>
        <el-radio-group v-model="selectedModel" :disabled="capabilitiesLoading">
          <el-radio-button
            v-for="m in models"
            :key="m.key"
            :label="m.key"
            :disabled="!m.available"
          >
            <span :title="m.available ? '' : m.reason">
              {{ modelLabel(m) }}
            </span>
            <el-tag v-if="!m.available" size="small" type="info" class="unavailable-tag">
              不可用
            </el-tag>
          </el-radio-button>
        </el-radio-group>
      </div>

      <!-- 不可用原因就地说明，而不是让人点灰按钮猜 -->
      <el-alert
        v-if="selectedCapability && !selectedCapability.available"
        type="info"
        :closable="false"
        :title="`${selectedModel} 当前不可用：${selectedCapability.reason}`"
        class="reason-alert"
      />

      <el-button
        type="primary"
        :loading="analyzing"
        @click="handleAnalyze"
        :disabled="!commentText.trim() || !selectedCapability?.available"
      >
        开始分析
      </el-button>
    </el-card>

    <!-- 分析结果 -->
    <el-card v-if="result" class="result-card">
      <template #header>
        分析结果
        <el-tag v-if="result.analyzerName" size="small" class="analyzer-tag">
          {{ result.analyzerName }}
        </el-tag>
      </template>

      <!-- 整体情感 -->
      <div class="polarity-result">
        <el-tag :type="getPolarityType(result.polarity)" size="large">
          {{ getPolarityLabel(result.polarity) }}
        </el-tag>
        <span class="confidence">置信度: {{ (result.confidence * 100).toFixed(1) }}%</span>
      </div>

      <!-- 触发关键词 -->
      <div class="trigger-section" v-if="result.triggerWords?.length">
        <h4>触发关键词</h4>
        <el-tag
          v-for="word in result.triggerWords"
          :key="word"
          type="warning"
          class="trigger-tag"
        >
          {{ word }}
        </el-tag>
      </div>

      <!-- 方面分析 -->
      <div class="aspects-section" v-if="result.aspects">
        <h4>方面分析</h4>
        <el-table :data="aspectTableData" stripe>
          <el-table-column prop="name" label="维度" width="120" />
          <el-table-column label="情感" width="120">
            <template #default="{ row }">
              <el-tag :type="getPolarityType(row.polarity)" size="small">
                {{ getPolarityLabel(row.polarity) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="confidence" label="置信度" width="120">
            <template #default="{ row }">
              {{ (row.confidence * 100).toFixed(0) }}%
            </template>
          </el-table-column>
          <el-table-column label="触发词">
            <template #default="{ row }">
              <el-tag v-for="w in row.triggerWords" :key="w" size="small" class="trigger-tag">
                {{ w }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <!-- L1 异步结果 -->
      <div v-if="llmResult" class="llm-section">
        <el-alert type="success" :closable="false" title="大模型分析结果（异步）">
          <template #default>
            <p>极性: {{ getPolarityLabel(llmResult.polarity) }}</p>
            <p>置信度: {{ (llmResult.confidence * 100).toFixed(1) }}%</p>
          </template>
        </el-alert>
      </div>
      <div v-else-if="selectedModel === 'L1' && analyzing" class="llm-loading">
        <el-alert type="info" :closable="false" title="大模型分析中..." />
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { commentApi, modelApi } from '../api'

/**
 * 草稿保存：被 401 踢去登录时不丢已写的内容。
 *
 * 为什么需要：用户写好一段影评、点提交、被 MyJWT 拦截跳登录，
 * 登录回来发现文本没了 —— 这是"被拦截"体验里最伤人的一环。
 * 虽然 401 拦截器已改成软跳转，但登录页切换仍会销毁本组件，
 * 所以必须真的把草稿存下来。
 *
 * 用 sessionStorage 而不是 localStorage：
 * 草稿是本次会话的临时内容，关掉标签页就该清掉；
 * localStorage 会让隔天打开页面还残留上一条无关文本。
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
// 默认选中项来自后端，不在前端写死一个可能不存在的模型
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

const modelLabel = (m) => LABELS[m.key] || m.name || m.key

const selectedCapability = computed(
  () => models.value.find(m => m.key === selectedModel.value) || null
)

const aspectTableData = computed(() => {
  if (!result.value?.aspects) return []
  return Object.entries(result.value.aspects).map(([name, data]) => ({
    name,
    polarity: data.polarity,
    confidence: data.confidence || 0,
    triggerWords: data.triggerWords || []
  }))
})

const loadCapabilities = async () => {
  capabilitiesLoading.value = true
  try {
    const { data } = await modelApi.capabilities()
    models.value = data.models || []
    // 默认模型也可能不可用（比如配置成 L2 但模型没导出），此时回落到第一个可用的
    const preferred = models.value.find(
      m => m.key === data.defaultModel && m.available
    )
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
    // 提交成功：草稿已完成使命，清掉。
    // 不清理的话下次进来会看到上一条已分析过的文本，容易重复提交。
    sessionStorage.removeItem(DRAFT_KEY)

    if (selectedModel.value === 'L1') {
      pollLlmResult(data.taskId)
    }
  } catch (e) {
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

const getPolarityType = (p) => {
  switch (p) {
    case 'POSITIVE': return 'success'
    case 'NEGATIVE': return 'danger'
    default: return 'warning'
  }
}

const getPolarityLabel = (p) => {
  switch (p) {
    case 'POSITIVE': return '正面'
    case 'NEGATIVE': return '负面'
    default: return '中性'
  }
}

onMounted(loadCapabilities)
</script>

<style scoped>
.submit-page { padding: 20px; max-width: 800px; margin: 0 auto; }
.model-selector { margin: 15px 0; display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.unavailable-tag { margin-left: 4px; }
.reason-alert { margin-bottom: 12px; }
.result-card { margin-top: 20px; }
.analyzer-tag { margin-left: 8px; }
.polarity-result { display: flex; align-items: center; gap: 15px; margin-bottom: 20px; }
.confidence { font-size: 18px; color: #606266; }
.trigger-section { margin-bottom: 20px; }
.trigger-tag { margin: 3px; }
.aspects-section { margin-bottom: 20px; }
.llm-section { margin-top: 20px; }
.llm-loading { margin-top: 20px; }
</style>
