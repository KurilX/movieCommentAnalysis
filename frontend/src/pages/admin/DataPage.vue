<template>
  <AdminShell kicker="管理后台 · 数据" title="数据与模型">
    <!-- 操作区 -->
    <section class="block">
      <div class="section-head">
        <p class="kicker">全库重跑</p>
      </div>
      <div class="action-row">
        <button type="button" class="btn-ink" :disabled="rerunning" @click="rerunAll">
          {{ rerunning ? '重跑中…' : '一键重跑全库' }}
        </button>
        <span class="note-inline">
          覆盖所有已有分析结果。换默认模型后必须重跑，否则详情页仍是旧模型的结果。
        </span>
      </div>
    </section>

    <!-- 分析模型（情感判定） -->
    <section class="block">
      <div class="section-head">
        <p class="kicker">分析模型 · 情感判定用</p>
        <span class="mono-note" v-if="analyzedBy">当前结果由 {{ analyzedBy }} 产生</span>
      </div>

      <table class="dtable">
        <thead>
          <tr>
            <th style="width:70px">标识</th>
            <th style="width:130px">分析器</th>
            <th>状态</th>
            <th>说明</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in analysisModels" :key="row.key">
            <td class="mono">{{ row.key }}</td>
            <td>{{ row.name }}</td>
            <td>
              <span class="tag-flag">{{ row.available ? '可用' : '不可用' }}</span>
              <span v-if="row.isDefault" class="tag-default">默认</span>
            </td>
            <td class="explain">
              <span v-if="row.available" class="ok-note">就绪</span>
              <span v-else class="err-note">{{ row.reason }}</span>
            </td>
          </tr>
        </tbody>
      </table>

      <p class="caption">
        不可用的模型不参与选路，也不会被「换成 L0」静默顶替 ——
        前端选到不可用的模型会直接报错并说明缺什么。
      </p>
    </section>

    <!-- 分词模型（关键词提取） -->
    <section class="block">
      <div class="section-head">
        <p class="kicker">分词模型 · 关键词提取用</p>
        <span class="mono-note">{{ stateLabel }}</span>
      </div>

      <dl class="tok-facts">
        <div>
          <dt>当前生效</dt>
          <dd class="tok-val">{{ tokenizerLabel }}</dd>
        </div>
        <div>
          <dt>完整版状态</dt>
          <dd class="tok-val">{{ stateLabel }}</dd>
        </div>
      </dl>

      <div class="action-row">
        <button
          type="button"
          class="btn-ghost"
          :disabled="downloading"
          @click="downloadModel"
        >
          {{ downloading ? '下载中…' : '下载完整版语言模型' }}
        </button>
        <span class="note-inline">约 500MB · 下载后下次启动自动启用 · 失败不影响任何功能</span>
      </div>

      <p class="caption">
        默认使用 portable（纯 Java、词典内置、完全离线），演示与断网环境均可用。
      </p>
      <p v-if="modelError" class="err-note" style="margin-top:8px">
        最近一次下载失败：{{ modelError }}
      </p>
    </section>

    <!-- 电影数据 -->
    <section class="block">
      <div class="section-head">
        <p class="kicker">电影数据 · {{ movies.length }} 部</p>
      </div>

      <table class="dtable">
        <thead>
          <tr>
            <th style="width:150px">ID</th>
            <th>标题</th>
            <th class="num" style="width:90px">评论数</th>
            <th class="num" style="width:90px">好评率</th>
            <th style="width:70px"></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in movies" :key="row.id">
            <td class="mono dim">{{ row.id }}</td>
            <td>{{ splitTitle(row.title).zh }}</td>
            <td class="num">{{ row.commentCount }}</td>
            <td class="num">{{ (row.positiveRate * 100).toFixed(1) }}%</td>
            <td>
              <button type="button" class="link-btn" @click="viewDetail(row.id)">查看</button>
            </td>
          </tr>
        </tbody>
      </table>
      <p v-if="!movies.length" class="state-note">加载中…</p>
    </section>
  </AdminShell>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import AdminShell from '../../components/AdminShell.vue'
import { movieApi, adminApi } from '../../api'

const router = useRouter()
const movies = ref([])
const rerunning = ref(false)

// 分词模型状态
const modelState = ref('NOT_DOWNLOADED')
const activeTokenizer = ref('hanlp-portable')
const downloading = ref(false)
const modelError = ref(null)

// 分析模型状态（情感判定用，与分词模型是两回事）
const analysisModels = ref([])
const analyzedBy = ref(null)

const stateLabel = computed(() => ({
  NOT_DOWNLOADED: '未下载',
  DOWNLOADING: '下载中',
  READY: '已就绪',
  FAILED: '下载失败'
}[modelState.value] || '未知'))

const tokenizerLabel = computed(() =>
  activeTokenizer.value === 'hanlp-full' ? '完整版 (hanlp-full)' : 'portable（离线可用）')

const splitTitle = (t) => {
  if (!t) return { zh: '', en: '' }
  const i = t.search(/[A-Za-z]/)
  if (i <= 0) return { zh: t, en: '' }
  return { zh: t.slice(0, i).trim(), en: t.slice(i).trim() }
}

const loadMovies = async () => {
  try {
    const { data } = await movieApi.list({ sort: 'commentCount' })
    movies.value = data.movies || []
  } catch (e) {
    console.error('加载电影失败', e)
  }
}

const loadModelStatus = async () => {
  try {
    const { data } = await adminApi.modelStatus()
    modelState.value = data.state
    activeTokenizer.value = data.activeTokenizer
    modelError.value = data.error || null
  } catch (e) {
    console.error('加载模型状态失败', e)
  }
}

const loadAnalysisModels = async () => {
  try {
    const { data } = await adminApi.modelCapabilities()
    analysisModels.value = data.models || []
    analyzedBy.value = data.analyzedBy || null
  } catch (e) {
    console.error('加载分析模型状态失败', e)
  }
}

const downloadModel = async () => {
  downloading.value = true
  try {
    const { data } = await adminApi.downloadModel()
    modelState.value = data.state
    activeTokenizer.value = data.activeTokenizer
    modelError.value = data.error || null
    if (data.started) {
      ElMessage.success(data.message || '已开始下载')
      pollStatus()
    } else {
      ElMessage.info(data.message || '当前状态不允许下载')
      downloading.value = false
    }
  } catch (e) {
    ElMessage.error('下载请求失败：' + (e.response?.data?.error || e.message))
    downloading.value = false
  }
}

/** 下载是异步的，轮询状态直到就绪或失败。最多 20 分钟。 */
const pollStatus = () => {
  const timer = setInterval(async () => {
    try {
      const { data } = await adminApi.modelStatus()
      modelState.value = data.state
      activeTokenizer.value = data.activeTokenizer
      modelError.value = data.error || null

      if (data.state === 'READY') {
        clearInterval(timer)
        downloading.value = false
        ElMessage.success('完整版模型已就绪，下次启动自动启用')
      } else if (data.state === 'FAILED') {
        clearInterval(timer)
        downloading.value = false
        ElMessage.warning('下载失败，系统继续使用 portable 分词')
      }
    } catch (e) {
      clearInterval(timer)
      downloading.value = false
    }
  }, 3000)

  setTimeout(() => { clearInterval(timer); downloading.value = false }, 20 * 60 * 1000)
}

const rerunAll = async () => {
  rerunning.value = true
  try {
    const { data } = await adminApi.rerunAll()
    ElMessage.success(`重跑完成，共 ${data.count} 条评论`)
    await loadAnalysisModels()
  } catch (e) {
    ElMessage.error('重跑失败：' + (e.response?.data?.error || e.message))
  } finally {
    rerunning.value = false
  }
}

const viewDetail = (id) => router.push(`/movie/${id}`)

onMounted(() => {
  loadMovies()
  loadModelStatus()
  loadAnalysisModels()
})
</script>

<style scoped>
.block { margin-top: var(--sp-6); }

.mono-note {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  text-transform: uppercase;
}

.action-row {
  display: flex;
  align-items: center;
  gap: var(--sp-4);
  flex-wrap: wrap;
  margin-bottom: var(--sp-3);
}

.mono {
  font-family: var(--mono);
  font-size: 11px;
  letter-spacing: 0.04em;
}

.mono.dim { color: var(--ink-3); font-size: 10.5px; }

.ok-note { color: #2F6B3F; font-size: 12.5px; }
.err-note { color: var(--accent); font-size: 12.5px; }

.explain { color: var(--ink-2); font-size: 12.5px; }

.tag-default {
  font-family: var(--mono);
  font-size: 9px;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--accent);
  border: 1px solid var(--accent);
  padding: 1px 5px;
  margin-left: 6px;
}

.tok-facts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 220px));
  gap: 0 var(--sp-6);
  margin: 0 0 var(--sp-4);
  border-top: 1px solid var(--rule);
}

.tok-facts > div {
  padding: var(--sp-3) 0;
  border-bottom: 1px solid var(--rule);
}

.tok-facts dt {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin-bottom: 4px;
}

.tok-facts .tok-val {
  margin: 0;
  font-size: 14px;
  color: var(--ink);
}

.link-btn {
  font-family: var(--sans);
  font-size: 12px;
  letter-spacing: 0.04em;
  background: none;
  border: 0;
  border-bottom: 1px solid var(--rule-strong);
  padding: 0 0 1px;
  cursor: pointer;
  color: var(--ink-2);
}

.link-btn:hover { color: var(--accent); border-bottom-color: var(--accent); }

@media (max-width: 700px) {
  .tok-facts { grid-template-columns: 1fr; }
}
</style>
