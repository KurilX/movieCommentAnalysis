<template>
  <div class="pl-page">
    <header class="page pl-head">
      <div>
        <p class="kicker">个人中心 · 我的片单</p>
        <h1 class="h-display pl-title">把片子放在一起看</h1>
        <p class="lede pl-lede">
          单部电影的分析回答「这部片怎么样」；片单回答的是「我关心的这批片子，
          整体强在哪、弱在哪、数据够不够支撑结论」。
        </p>
      </div>

      <!-- 新建：用一行输入而不是弹窗。片单是高频操作，
           弹窗要为它付一次「打开 → 填 → 确认」的往返，不划算。 -->
      <aside class="create-box">
        <p class="kicker">新建片单</p>
        <form @submit.prevent="create">
          <input
            v-model="newName"
            type="text"
            class="ink-input"
            placeholder="例如：2026 年剧情片口碑追踪"
            maxlength="100"
          >
          <input
            v-model="newDesc"
            type="text"
            class="ink-input sub"
            placeholder="备注（可选）"
            maxlength="500"
          >
          <button type="submit" class="btn-ink create-btn" :disabled="creating || !newName.trim()">
            {{ creating ? '创建中…' : '创建' }}
          </button>
        </form>
      </aside>
    </header>

    <section class="page pl-body">
      <div class="section-head">
        <p class="kicker">片单列表 · {{ lists.length }} 个</p>
        <router-link to="/favorites" class="sortline" style="text-decoration:none">
          <span style="color:var(--ink-2)">去看我的收藏 →</span>
        </router-link>
      </div>

      <p v-if="loading" class="state-note">加载中…</p>

      <div v-else-if="loadError" class="state-empty">
        <p>片单加载失败</p>
        <small>{{ loadError }}</small>
      </div>

      <div v-else-if="!lists.length" class="state-empty">
        <p>还没有创建片单</p>
        <small>在上面的输入框里命名一个，就能把影片放进来做集合分析</small>
      </div>

      <div v-else class="pl-list reveal-seq">
        <article
          v-for="(p, i) in lists"
          :key="p.id"
          class="pl-row"
          :style="{ '--i': Math.min(i, 12) }"
        >
          <span class="pl-idx">{{ String(i + 1).padStart(2, '0') }}</span>

          <div class="pl-info">
            <router-link :to="`/playlists/${p.id}`" class="pl-name">{{ p.name }}</router-link>
            <p class="pl-desc" v-if="p.description">{{ p.description }}</p>
            <p class="pl-meta">
              {{ p.itemCount }} 部影片 · 更新于 {{ fmtTime(p.updatedAt) }}
            </p>
          </div>

          <div class="pl-count">
            <span class="count-num">{{ p.itemCount }}</span>
            <span class="count-unit">部</span>
          </div>

          <div class="pl-actions">
            <router-link :to="`/playlists/${p.id}`" class="link-btn">打开</router-link>
            <button type="button" class="link-btn" @click="exportPdf(p)">导出</button>
            <button type="button" class="link-btn danger" @click="remove(p)">删除</button>
          </div>
        </article>
      </div>
    </section>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { playlistApi, reportApi } from '../api'

const loading = ref(true)
const loadError = ref('')
const lists = ref([])
const newName = ref('')
const newDesc = ref('')
const creating = ref(false)

const fmtTime = (t) => {
  if (!t) return '—'
  // 后端返回 ISO 字符串（LocalDateTime 序列化后无时区），直接截取日期部分即可
  return String(t).replace('T', ' ').slice(0, 16)
}

const load = async () => {
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await playlistApi.list()
    lists.value = data.playlists || []
  } catch (e) {
    if (e.response?.status !== 401) {
      loadError.value = e.response?.data?.error || '请检查后端服务是否已启动'
    }
  } finally {
    loading.value = false
  }
}

const create = async () => {
  if (!newName.value.trim()) return
  creating.value = true
  try {
    const { data } = await playlistApi.create({
      name: newName.value.trim(),
      description: newDesc.value.trim() || null
    })
    newName.value = ''
    newDesc.value = ''
    ElMessage.success('已创建')
    // 直接进详情页：新建片单的唯一目的是往里加片子，
    // 留在列表页还要再点一次「打开」。
    if (data?.id) {
      window.location.href = `/playlists/${data.id}`
    } else {
      await load()
    }
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '创建失败')
  } finally {
    creating.value = false
  }
}

const remove = async (p) => {
  try {
    await ElMessageBox.confirm(
      `删除片单「${p.name}」？片单里的影片不会被删除，只是这个集合没了。`,
      '删除片单',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return   // 用户取消
  }
  try {
    await playlistApi.remove(p.id)
    lists.value = lists.value.filter(x => x.id !== p.id)
    ElMessage.success('已删除')
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '删除失败')
  }
}

/** 导出片单报告。空片单后端会 400，这里先拦一次，省一次往返。 */
const exportPdf = async (p) => {
  if (!p.itemCount) {
    ElMessage.warning('片单里还没有影片，无法生成报告')
    return
  }
  try {
    const { data } = await reportApi.downloadPlaylist(p.id)
    const url = URL.createObjectURL(new Blob([data], { type: 'application/pdf' }))
    const a = document.createElement('a')
    a.href = url
    a.download = `${p.name}-分析报告.pdf`
    document.body.appendChild(a)
    a.click()
    a.remove()
    // 释放 blob，否则每次导出都留一份在内存里
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (e) {
    ElMessage.error('导出失败：' + (e.response?.data?.error || e.message))
  }
}

onMounted(load)
</script>

<style scoped>
.pl-page { padding-bottom: var(--sp-8); }

.pl-head {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  gap: var(--sp-7);
  align-items: start;
  padding-top: var(--sp-7);
  padding-bottom: var(--sp-5);
  border-bottom: 2px solid var(--ink);
}

.pl-title { max-width: 16ch; }
.pl-lede { margin-top: var(--sp-4); }

.create-box { border-top: 2px solid var(--ink); padding-top: var(--sp-3); }

.ink-input {
  width: 100%;
  border: 0;
  border-bottom: 1px solid var(--rule-strong);
  background: transparent;
  font-family: var(--sans);
  font-size: 14px;
  color: var(--ink);
  padding: var(--sp-2) 0;
  outline: none;
  margin-bottom: var(--sp-3);
}

.ink-input.sub { font-size: 12.5px; }
.ink-input::placeholder { color: var(--ink-3); }
.ink-input:focus { border-bottom-color: var(--ink); }

.create-btn { width: 100%; }

.pl-body { padding-top: var(--sp-6); }

.pl-list { border-top: 2px solid var(--ink); }

.pl-row {
  display: grid;
  grid-template-columns: 40px minmax(0, 1fr) 80px 200px;
  gap: var(--sp-5);
  align-items: center;
  padding: var(--sp-4) 0;
  border-bottom: 1px solid var(--rule);
  transition: background-color var(--dur-2) var(--ease-out);
}

.pl-row:hover { background: var(--paper-2); }

.pl-idx {
  font-family: var(--mono);
  font-size: 11px;
  color: var(--ink-3);
}

.pl-info { min-width: 0; }

.pl-name {
  font-family: var(--serif);
  font-size: 20px;
  font-weight: 600;
  color: var(--ink);
  text-decoration: none;
  line-height: 1.35;
}

.pl-name:hover { color: var(--accent); }

.pl-desc {
  font-size: 12.5px;
  color: var(--ink-2);
  margin: 4px 0 0;
  line-height: 1.6;
}

.pl-meta {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.08em;
  color: var(--ink-3);
  text-transform: uppercase;
  margin: var(--sp-2) 0 0;
}

.pl-count { display: flex; align-items: baseline; justify-content: flex-end; gap: 2px; }

.count-num {
  font-family: var(--serif);
  font-size: 30px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

.count-unit { font-size: 10.5px; color: var(--ink-3); }

.pl-actions {
  display: flex;
  gap: var(--sp-4);
  justify-content: flex-end;
  flex-wrap: wrap;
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
  text-decoration: none;
  white-space: nowrap;
}

.link-btn:hover { color: var(--ink); border-bottom-color: var(--ink); }
.link-btn.danger { color: var(--ink-3); }
.link-btn.danger:hover { color: var(--accent); border-bottom-color: var(--accent); }

@media (max-width: 1100px) {
  .pl-head { grid-template-columns: 1fr; gap: var(--sp-5); }
  .create-box { max-width: 360px; }
  .pl-row { grid-template-columns: 32px minmax(0, 1fr) 70px; }
  .pl-actions { grid-column: 2 / -1; justify-content: flex-start; margin-top: var(--sp-2); }
}

@media (max-width: 700px) {
  .pl-row { grid-template-columns: minmax(0, 1fr) 60px; }
  .pl-idx { display: none; }
  .pl-actions { grid-column: 1 / -1; }
}
</style>
