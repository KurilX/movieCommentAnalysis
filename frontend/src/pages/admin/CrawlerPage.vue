<template>
  <AdminShell kicker="管理后台 · 爬虫" title="爬虫任务">
    <!-- 演示模式声明放在最上面：这是演示路径的硬约束，
         看这页的人第一眼就该知道这里不会发真实网络请求。 -->
    <section class="block">
      <div class="demo-note">
        <span class="demo-tag">演示模式</span>
        <p>任务只记录、不发真实网络请求。演示路径绝不依赖实时网络。</p>
      </div>
    </section>

    <!-- 创建任务 -->
    <section class="block">
      <div class="section-head">
        <p class="kicker">创建任务</p>
      </div>

      <form class="task-form" @submit.prevent="triggerTask">
        <label class="form-field">
          <span class="form-label">电影 ID</span>
          <input v-model="form.movieId" type="text" placeholder="如 Mef6dbb82">
        </label>

        <label class="form-field">
          <span class="form-label">抓取数量</span>
          <input v-model.number="form.maxCount" type="number" min="10" max="500" step="10">
        </label>

        <button type="submit" class="btn-ink" :disabled="submitting || !form.movieId">
          {{ submitting ? '触发中…' : '触发任务' }}
        </button>
      </form>
    </section>

    <!-- 任务列表 -->
    <section class="block">
      <div class="section-head">
        <p class="kicker">任务列表 · {{ tasks.length }} 条</p>
        <button type="button" class="link-btn" @click="loadTasks">刷新</button>
      </div>

      <table class="dtable" v-if="tasks.length">
        <thead>
          <tr>
            <th style="width:70px">ID</th>
            <th style="width:150px">电影 ID</th>
            <th style="width:90px">状态</th>
            <th style="width:180px">进度</th>
            <th>消息</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in tasks" :key="row.id">
            <td class="mono">{{ row.id }}</td>
            <td class="mono dim">{{ row.movieId }}</td>
            <td>
              <span class="tag-flag" :data-state="row.status">{{ row.status }}</span>
            </td>
            <td>
              <div class="progress-cell">
                <div class="bar-track prog-track">
                  <div class="bar-fill" :style="{ width: (row.progress || 0) + '%' }"></div>
                </div>
                <span class="prog-num">{{ row.progress || 0 }}%</span>
              </div>
            </td>
            <td class="msg">{{ row.message || '—' }}</td>
          </tr>
        </tbody>
      </table>

      <div v-else class="state-empty">
        <p>暂无任务</p>
        <small>上面创建一条后这里会出现记录</small>
      </div>
    </section>
  </AdminShell>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import AdminShell from '../../components/AdminShell.vue'
import { adminApi } from '../../api'

const form = ref({ movieId: '', maxCount: 100 })
const tasks = ref([])
const submitting = ref(false)

const loadTasks = async () => {
  try {
    const { data } = await adminApi.crawlerTasks()
    tasks.value = data.tasks || []
  } catch (e) {
    console.error('加载任务失败', e)
  }
}

const triggerTask = async () => {
  if (!form.value.movieId) return
  submitting.value = true
  try {
    await adminApi.triggerCrawler({
      movieId: form.value.movieId,
      maxCount: form.value.maxCount
    })
    ElMessage.success('任务已创建')
    await loadTasks()
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '触发任务失败')
  } finally {
    submitting.value = false
  }
}

onMounted(loadTasks)
</script>

<style scoped>
.block { margin-top: var(--sp-6); }

.demo-note {
  display: flex;
  align-items: baseline;
  gap: var(--sp-4);
  border: 1px dashed var(--rule-strong);
  background: var(--paper-2);
  padding: var(--sp-4);
}

.demo-tag {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--accent);
  border: 1px solid var(--accent);
  padding: 2px 6px;
  flex-shrink: 0;
}

.demo-note p {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--ink-2);
}

.task-form {
  display: grid;
  grid-template-columns: minmax(0, 1.4fr) minmax(0, 0.8fr) auto;
  gap: var(--sp-5);
  align-items: end;
}

.form-field { display: block; }

.form-label {
  display: block;
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin-bottom: var(--sp-2);
}

.form-field input {
  width: 100%;
  border: 0;
  border-bottom: 1px solid var(--ink);
  background: transparent;
  font-family: var(--sans);
  font-size: 15px;
  color: var(--ink);
  padding: var(--sp-2) 0;
  outline: none;
}

.form-field input::placeholder { color: var(--ink-3); }

.mono {
  font-family: var(--mono);
  font-size: 11px;
  letter-spacing: 0.04em;
}

.mono.dim { color: var(--ink-3); font-size: 10.5px; }

/* 状态标记：颜色只用于区分，文字本身已说明状态 */
.tag-flag[data-state="完成"] { color: #2F6B3F; }
.tag-flag[data-state="失败"] { color: var(--accent); }
.tag-flag[data-state="进行中"] { color: var(--ink); }

.progress-cell {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
}

.prog-track { flex: 1; height: 8px; }

.prog-num {
  font-family: var(--mono);
  font-size: 10.5px;
  color: var(--ink-2);
  min-width: 34px;
  text-align: right;
}

.msg { color: var(--ink-2); font-size: 12.5px; }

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

@media (max-width: 800px) {
  .task-form { grid-template-columns: 1fr; }
}
</style>
