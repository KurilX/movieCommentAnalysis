<template>
  <div class="detail">
    <!-- 面包屑：详情页是从首页矩阵点进来的，要让用户能回去 -->
    <div class="page crumb">
      <router-link to="/">首页</router-link>
      <span>/</span>
      <span class="crumb-cur">{{ splitTitle(movie.title).zh || '加载中' }}</span>
    </div>

    <p v-if="loading" class="page state-note">加载中…</p>

    <template v-else>
      <!-- ===== 页头：片名 ===== -->
      <header class="page detail-head">
        <p class="kicker">
          片库 · 详情 ·
          <span>{{ distTotal }}</span> 条影评
        </p>
        <h1 class="h-display">{{ splitTitle(movie.title).zh }}</h1>
        <p v-if="splitTitle(movie.title).en" class="head-en">{{ splitTitle(movie.title).en }}</p>

        <!-- 元数据缺失如实标出。CSV 数据源没有导演/年份，
             渲染成「未知导演」会让人以为是真实值「未知」。 -->
        <p class="head-meta">
          <span class="meta-missing">导演数据缺失</span>
          <span class="meta-missing">年份数据缺失</span>
        </p>
      </header>

      <!-- ===== 观影建议：整页最大的东西 =====
        ⚠️ 这不是配角。用户打开详情页的唯一诉求是「值不值得看」，
        维度表、情感分布、关键词全是支撑这条结论的证据。
        第一版把它做成页头右侧一个 380px 的小方框，等于把主结论降级成了
        页头的装饰 —— 那和原来六张卡片平铺没有本质区别。
        现在：反白整块海报宽度、结论句 44px、强弱项并排、适合谁看单独一行。 -->
      <section v-if="advice" class="page verdict-hero reveal" :data-verdict="advice.verdict">
        <!-- 结论栏：黑底白字。整页最重的视觉权重放在这里，
             让「推荐 / 不推荐」是第一眼看到的东西。 -->
        <div class="vh-bar">
          <div class="vh-verdict">
            <p class="vh-label">观影建议</p>
            <p class="vh-word">{{ verdictWord }}</p>
          </div>
          <div class="vh-meta">
            <p class="vh-meta-line">
              可信度 <b>{{ confidenceLabel }}</b>
            </p>
            <p class="vh-meta-line">{{ advice.confidenceNote }}</p>
          </div>
          <div class="vh-rate">
            <span class="vh-rate-num">{{ positiveRatePct }}</span>
            <span class="vh-rate-unit">% 好评率</span>
          </div>
        </div>

        <!-- 结论句：headline 是后端算出来的整句话，字号给到 44px -->
        <p class="vh-headline">{{ advice.headline }}</p>

        <!-- 强项与短板并排。这是「值不值得看」之后第二个要回答的问题。
             ⚠️ 必须处理「两者都为空」的情况：玩具总动员3 与 时空恋旅人 都是
             highlights=[] 且 weakPoints=[]（维度分接近全片均分，判不出强弱项）。
             第一版只写了 v-if 包住整个区块，结果这两部片这里整块消失，
             结论句下面直接断裂 —— 看起来像渲染失败。 -->
        <div class="vh-split" v-if="advice.highlights.length || advice.weakPoints.length">
          <div class="vh-col" v-if="advice.highlights.length">
            <p class="vh-col-label">强在哪</p>
            <div v-for="h in advice.highlights" :key="'hi' + h.aspect" class="vh-item">
              <span class="vh-item-name">{{ h.aspect }}</span>
              <span class="vh-item-score">{{ h.score.toFixed(1) }}</span>
              <span class="vh-item-n">{{ h.samples }} 条</span>
            </div>
          </div>
          <div class="vh-col" v-if="advice.weakPoints.length">
            <p class="vh-col-label weak">弱在哪</p>
            <div v-for="w in advice.weakPoints" :key="'wk' + w.aspect" class="vh-item">
              <span class="vh-item-name">{{ w.aspect }}</span>
              <span class="vh-item-score">{{ w.score.toFixed(1) }}</span>
              <span class="vh-item-n">{{ w.samples }} 条</span>
            </div>
          </div>
          <div class="vh-col vh-audience" v-if="advice.audience.length">
            <p class="vh-col-label">适合谁看</p>
            <ul>
              <li v-for="(a, i) in advice.audience" :key="'au' + i">{{ a }}</li>
            </ul>
          </div>
        </div>

        <!-- 没有明显强项/短板：必须说清楚为什么，不能让区块空着消失 -->
        <div class="vh-flat" v-else>
          <p class="vh-flat-title">各维度分数接近，没有明显强项或短板</p>
          <p class="vh-flat-note">
            五个维度都处在 {{ advice.aspectAverage?.toFixed(1) }} 分附近，差距不足以判出强弱。
            这不等于「各方面都平庸」—— 也可能是评论多在谈整体观感、
            少提及具体维度，导致每维样本都不够。看下面的维度成绩表可知样本量。
          </p>
          <div class="vh-audience" v-if="advice.audience.length">
            <p class="vh-col-label">适合谁看</p>
            <ul>
              <li v-for="(a, i) in advice.audience" :key="'af' + i">{{ a }}</li>
            </ul>
          </div>
        </div>

        <!-- 结论怎么来的：默认收起，答辩被问到再展开。
             用原生 details 而不是 el-collapse —— 少一层组件、少一套样式要覆盖。 -->
        <details class="vh-why" v-if="advice.reasons.length">
          <summary>这个结论是怎么来的</summary>
          <ul>
            <li v-for="(r, i) in advice.reasons" :key="'rs' + i">{{ r }}</li>
          </ul>
          <p class="vh-why-src">{{ advice.dataSource }}</p>
          <p class="vh-why-src">{{ advice.scoring }}</p>
        </details>

        <div class="vh-actions">
          <button type="button" class="btn-ghost" @click="toggleFavorite">
            {{ favorited ? '已收藏 · 点击取消' : '收藏这部片' }}
          </button>
          <!-- 导出报告：详情页分析结果的「交付物」形态。
               用户可以把这份结论发给别人看，而不用截图或让对方自己上网页翻。 -->
          <a class="btn-ghost" :href="reportUrl" target="_blank" rel="noopener">导出分析报告 PDF</a>
          <!-- 加入片单：把这部片放进集合，之后能做多片对比 -->
          <div class="add-pl" v-if="playlists.length">
            <select v-model="pickPlaylist" class="add-pl-select">
              <option value="">加入片单…</option>
              <option v-for="p in playlists" :key="p.id" :value="p.id">{{ p.name }}</option>
            </select>
            <button
              type="button"
              class="btn-ghost"
              :disabled="!pickPlaylist || addingTo"
              @click="addToPlaylist"
            >{{ addingTo ? '添加中…' : '确定' }}</button>
          </div>
          <router-link v-else-if="isLoggedIn" to="/playlists" class="btn-ghost">
            新建片单
          </router-link>
        </div>

        <!-- 反馈：这条建议准不准？
             这不是「点赞」，是线上评测 —— 用户的判断与系统结论比对，
             聚合出「系统结论 vs 用户判断一致率」。
             刻意不做「好评/差评」情绪按钮：那是社区互动，与本系统无关。 -->
        <div class="fb-block">
          <p class="fb-question">这条建议准不准？</p>
          <div class="fb-buttons">
            <button
              type="button"
              class="fb-btn"
              :data-active="fb.myVote === true"
              :disabled="fbBusy"
              @click="vote(true)"
            >准</button>
            <button
              type="button"
              class="fb-btn"
              :data-active="fb.myVote === false"
              :disabled="fbBusy"
              @click="vote(false)"
            >不准</button>
            <button
              v-if="fb.myVote !== null && fb.myVote !== undefined"
              type="button"
              class="fb-retract"
              :disabled="fbBusy"
              @click="retractVote"
            >撤销</button>
          </div>
          <!-- 统计：票数少时只报票数，不报百分比 ——
               1 票 100% 一致率毫无意义，与「n<20 不可引用」是同一条原则 -->
          <p class="fb-stat">
            <template v-if="fb.totalVotes > 0">
              {{ fb.totalVotes }} 人表态：认为准 <b>{{ fb.agreeCount }}</b> ·
              认为不准 <b>{{ fb.disagreeCount }}</b>
              <span v-if="fb.agreementRate !== null" class="fb-rate">
                一致率 {{ (fb.agreementRate * 100).toFixed(0) }}%
              </span>
              <span v-if="!fb.reliable" class="fb-warn">（票数太少，仅供参考）</span>
            </template>
            <template v-else-if="!isLoggedIn">登录后可以对这条建议表态</template>
            <template v-else>还没有人表态，你的判断会成为第一条数据</template>
          </p>
        </div>
      </section>

      <!-- ===== 主体：左数据 / 右海报与侧栏 ===== -->
      <div class="page detail-body">
        <div class="main-col">
          <!-- 维度成绩表：为什么用它而不是雷达图 ——
               雷达图在 n=0 的维度上会画出一个点，看起来像「中性」，
               实际是「没数据」。表格能把样本量直接写在分数旁边。 -->
          <section class="block">
            <div class="section-head">
              <p class="kicker">维度成绩表 · 按样本量排序</p>
              <span class="mono-note">样本 &lt; {{ threshold }} 条标为仅参照</span>
            </div>

            <table class="dtable dim-table">
              <thead>
                <tr>
                  <th>维度</th>
                  <th class="num">平滑分</th>
                  <th class="num">样本</th>
                  <th class="num">正 / 中 / 负</th>
                  <th class="bar-col">分布</th>
                  <th>可引用性</th>
                </tr>
              </thead>
              <tbody class="reveal-seq">
                <tr v-for="(a, ai) in dims" :key="a.name" :style="{ '--i': ai }">
                  <td class="name">{{ a.name }}</td>
                  <td class="num big">
                    <CountUp
                      v-if="a.sampleCount > 0"
                      :value="a.smoothedScore"
                      :decimals="1"
                      :delay="ai * 60"
                    />
                    <template v-else>{{ a.smoothedScore.toFixed(1) }}</template>
                  </td>
                  <td class="num">{{ a.sampleCount }}</td>
                  <td class="num neg-pos">
                    {{ a.positiveCount }} / {{ a.neutralCount }} / {{ a.negativeCount }}
                  </td>
                  <td class="bar-col">
                    <div class="polarity-bar" :title="polarityTitle(a)">
                      <span
                        v-if="a.positiveCount"
                        class="pos"
                        :style="{ width: pctOf(a.positiveCount, a.sampleCount) }"
                      ></span>
                      <span
                        v-if="a.neutralCount"
                        class="neu"
                        :style="{ width: pctOf(a.neutralCount, a.sampleCount) }"
                      ></span>
                      <span
                        v-if="a.negativeCount"
                        class="neg"
                        :style="{ width: pctOf(a.negativeCount, a.sampleCount) }"
                      ></span>
                    </div>
                  </td>
                  <td>
                    <span class="tag-flag" :data-weak="!a.sufficientData">
                      {{ a.sufficientData ? '可引用' : '仅参照' }}
                    </span>
                  </td>
                </tr>
              </tbody>
            </table>

            <!-- 横向条：给一个不依赖表格的视觉比较。50 分基准刻度要标出来，
                 否则「50 分」会被读成「中等评价」而不是「没有信息」。
                 数字用 CountUp 与柱子同步增长 —— 柱子展开而数字直接跳出，
                 会让人以为是两件事。延迟按行错峰，跟入场顺序一致。 -->
            <div class="dim-bars reveal-seq">
              <div v-for="(a, ai) in dims" :key="a.name" class="dim-row" :style="{ '--i': ai }">
                <span class="dim-label">{{ a.name }}</span>
                <div class="bar-track dim-track">
                  <div
                    class="bar-fill"
                    :data-weak="!a.sufficientData"
                    :style="{ width: a.smoothedScore + '%' }"
                  ></div>
                  <span class="bar-mid"></span>
                </div>
                <span class="dim-val">
                  <CountUp
                    v-if="a.sampleCount > 0"
                    :value="a.smoothedScore"
                    :decimals="1"
                    :delay="ai * 80"
                  />
                  <!-- 0 条提及：数字仍然显示 50.0（与上面成绩表一致），但不做滚动。
                       50.0 在这里是贝叶斯平滑的产物、不是实测值；让它从 0 滚上来，
                       看起来就像「量出来的 50 分」。不滚 = 静态的占位感。 -->
                  <template v-else>{{ a.smoothedScore.toFixed(1) }}</template>
                </span>
                <span class="dim-n">n={{ a.sampleCount }}</span>
              </div>
            </div>
            <p class="caption">
              暗红刻度 = 50 分。贝叶斯平滑把小样本维度拉向 50，
              所以 50 表示「没有信息」，不是「评价中等」。
            </p>
          </section>

          <!-- 相似影片：基于五维形状，不需要任何用户行为数据 -->
          <section class="block" v-if="similar && similar.similar?.length">
            <div class="section-head">
              <p class="kicker">维度结构相似的影片</p>
              <span class="mono-note">中心化余弦 · 只看形状不看总分</span>
            </div>

            <div class="sim-list">
              <router-link
                v-for="s in similar.similar"
                :key="s.id"
                :to="`/movie/${s.id}`"
                class="sim-row"
              >
                <span class="sim-score">{{ s.similarity.toFixed(2) }}</span>
                <span class="sim-title">{{ splitTitle(s.title).zh }}</span>
                <span class="sim-diff">{{ diffText(s) }}</span>
                <span class="sim-ok" :data-weak="s.sufficientDims === 0">
                  {{ s.sufficientDims }}/{{ aspectNames.length }} 维达标
                </span>
              </router-link>
            </div>

            <p class="caption sim-note">
              {{ similar.method }}
              「达标」指两边该维度都有 ≥{{ threshold }} 条提及，数字越小说明这个相似度越不可靠。
            </p>

            <!-- 最不像：只在相似度确实为负时展示。
                 全为正说明这批片形状都差不多，硬列「最不像」会误导。 -->
            <div class="sim-diff-block" v-if="similar.different?.length">
              <p class="kicker" style="margin-bottom:8px">结构最不相似</p>
              <div class="sim-list">
                <router-link
                  v-for="s in similar.different"
                  :key="'d' + s.id"
                  :to="`/movie/${s.id}`"
                  class="sim-row"
                >
                  <span class="sim-score neg">{{ s.similarity.toFixed(2) }}</span>
                  <span class="sim-title">{{ splitTitle(s.title).zh }}</span>
                  <span class="sim-diff">{{ diffText(s) }}</span>
                  <span class="sim-ok" :data-weak="s.sufficientDims === 0">
                    {{ s.sufficientDims }}/{{ aspectNames.length }} 维达标
                  </span>
                </router-link>
              </div>
            </div>
          </section>

          <!-- 情感分布：单条比例带，替代原来的环形图 -->
          <section class="block">
            <div class="section-head">
              <p class="kicker">情感分布 · 基于星级映射</p>
              <span class="mono-note">好评率 {{ positiveRatePct }}%</span>
            </div>
            <div class="polarity-bar dist-bar">
              <span class="pos" :style="{ width: pctOf(dist.positive, distTotal) }"></span>
              <span class="neu" :style="{ width: pctOf(dist.neutral, distTotal) }"></span>
              <span class="neg" :style="{ width: pctOf(dist.negative, distTotal) }"></span>
            </div>
            <div class="legend-line">
              <span><i style="background:var(--ink)"></i>正面<b>{{ dist.positive }}</b></span>
              <span><i style="background:var(--rule-strong)"></i>中性<b>{{ dist.neutral }}</b></span>
              <span><i style="background:var(--accent)"></i>负面<b>{{ dist.negative }}</b></span>
            </div>
          </section>

          <!-- 关键词：不要胶囊标签，改成词流 + 热度条 -->
          <section class="block" v-if="keywords.length">
            <div class="section-head">
              <p class="kicker">观众都在说什么 · 词频</p>
              <span class="mono-note">Top {{ keywords.length }}</span>
            </div>
            <div class="keyflow">
              <span
                v-for="k in keywords"
                :key="k.word"
                :style="keyStyle(k)"
                :title="`${k.word} · ${k.count} 次`"
              >{{ k.word }}<sup>{{ k.count }}</sup></span>
            </div>
          </section>

          <!-- 好评 / 差评代表 -->
          <section class="block">
            <div class="section-head">
              <p class="kicker">好评代表 · 按置信度取前 {{ positiveComments.length }} 条</p>
            </div>
            <div class="quotes">
              <article v-for="(c, i) in positiveComments" :key="'p' + i" class="quote">
                <p class="quote-text">{{ c.text }}</p>
                <div class="quote-meta">
                  <b>置信 {{ Math.round(c.confidence * 100) }}%</b>
                  <span v-if="uniqTriggers(c).length">触发词 {{ uniqTriggers(c).join(' · ') }}</span>
                </div>
              </article>
              <p v-if="!positiveComments.length" class="state-note">暂无好评</p>
            </div>
          </section>

          <section class="block">
            <div class="section-head">
              <p class="kicker">差评代表 · 来自 {{ dist.negative }} 条负面判定</p>
            </div>
            <div class="quotes">
              <article v-for="(c, i) in negativeComments" :key="'n' + i" class="quote">
                <p class="quote-text">{{ c.text }}</p>
                <div class="quote-meta">
                  <b>置信 {{ Math.round(c.confidence * 100) }}%</b>
                  <span v-if="uniqTriggers(c).length">触发词 {{ uniqTriggers(c).join(' · ') }}</span>
                </div>
              </article>
              <p v-if="!negativeComments.length" class="state-note">暂无差评</p>
            </div>
          </section>

          <!-- 方法说明：把「结论怎么来的」摊开，答辩时会被问 -->
          <section class="block method" v-if="advice">
            <p class="kicker">这个结论是怎么来的</p>
            <ul class="method-list">
              <li v-for="(r, i) in advice.reasons" :key="i">{{ r }}</li>
            </ul>
            <ul class="method-list audience" v-if="advice.audience?.length">
              <li v-for="(a, i) in advice.audience" :key="i">{{ a }}</li>
            </ul>
            <p class="note-inline">{{ advice.dataSource }}</p>
            <p class="note-inline">{{ advice.scoring }}</p>
          </section>
        </div>

        <!-- 侧栏：海报 + 简要指标。数据在左，图在右，符合「先读结论后看图」 -->
        <aside class="side-col">
          <div class="side-block poster-block">
            <img
              :src="assetUrl(movie.posterUrl || `/posters/${movieId}.svg`)"
              :alt="movie.title"
              class="side-poster"
            >
            <!-- 封面说明必须区分两种来源：真实海报 / 抓取失败后的占位图。
                 早先这句写死「本地生成的占位封面」，换上真海报之后就成了假话。
                 判据是扩展名：抓取脚本落 .jpg，抓不到的片子仍是 .svg。 -->
            <p class="caption">{{ posterCaption }}</p>
          </div>

          <div class="side-block" v-if="advice">
            <p class="kicker">关键数字</p>
            <dl class="side-facts">
              <div>
                <dt>好评率</dt>
                <dd>
                  <CountUp :value="positiveRatePct" :decimals="1" />
                  <span class="unit">%</span>
                </dd>
              </div>
              <div>
                <dt>维度均值</dt>
                <dd>
                  <CountUp
                    v-if="advice.aspectAverage != null"
                    :value="advice.aspectAverage"
                    :decimals="1"
                    :delay="120"
                  />
                  <template v-else>—</template>
                </dd>
              </div>
              <div>
                <dt>影评样本</dt>
                <dd>
                  <CountUp :value="distTotal" :delay="240" />
                  <span class="unit">条</span>
                </dd>
              </div>
            </dl>
          </div>

          <div class="side-block" v-if="advice?.highlights?.length || advice?.weakPoints?.length">
            <p class="kicker">亮点与短板</p>
            <div v-for="h in advice.highlights" :key="'h' + h.aspect" class="aw-row">
              <span class="aw-tag good">亮点</span>
              <span class="aw-name">{{ h.aspect }}</span>
              <span class="aw-score">{{ h.score }}</span>
              <span class="aw-n">{{ h.samples }} 条</span>
            </div>
            <div v-for="w in advice.weakPoints" :key="'w' + w.aspect" class="aw-row">
              <span class="aw-tag bad">短板</span>
              <span class="aw-name">{{ w.aspect }}</span>
              <span class="aw-score">{{ w.score }}</span>
              <span class="aw-n">{{ w.samples }} 条</span>
            </div>
          </div>

          <div class="side-block" v-if="hasZeroDims">
            <p class="kicker">数据缺口</p>
            <p class="note-inline">
              {{ zeroDimNames.join('、') }} 维度在{{ splitTitle(movie.title).zh }}上一条提及都没有，
              这几维的分数不可用。
            </p>
          </div>
        </aside>
      </div>
    </template>
  </div>
</template>

<script setup>
import { ref, onMounted, computed } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { movieApi, favoriteApi, playlistApi, reportApi, feedbackApi, assetUrl } from '../api'
import { authState } from '../auth'
import CountUp from '../components/CountUp.vue'

const route = useRoute()
const movieId = route.params.id

const loading = ref(false)
const movie = ref({})
const advice = ref(null)
const aspectData = ref({})
const keywords = ref([])
const positiveComments = ref([])
const negativeComments = ref([])
const favorited = ref(false)

/** 报告下载地址（公开接口，直接 href 下载，不必走 axios）。 */
const reportUrl = computed(() => reportApi.movieUrl(movieId))

/** 当前用户的片单（未登录时空数组，UI 改为显示「新建片单」链接）。 */
const playlists = ref([])
const pickPlaylist = ref('')
const addingTo = ref(false)
const isLoggedIn = computed(() => authState.isLoggedIn.value)

/** 相似影片（维度形状口径）。null 表示还没加载或加载失败。 */
const similar = ref(null)
const aspectNames = ref([])

/** 反馈状态。myVote: true=认为准 / false=认为不准 / null=未表态。 */
const fb = ref({ myVote: null, agreeCount: 0, disagreeCount: 0, totalVotes: 0, agreementRate: null, reliable: false })
const fbBusy = ref(false)

/** 样本量门槛。与后端 AspectAggregate.SUFFICIENT_THRESHOLD / 首页矩阵同一口径。 */
const threshold = ref(10)

const confidenceLabel = computed(() => ({
  HIGH: '高', MEDIUM: '中', LOW: '低', NONE: '无'
}[advice.value?.confidence] || '中'))

/**
 * 结论词。
 *
 * 后端的 verdict 是机器可读的枚举（RECOMMENDED 等），直接显示英文不行；
 * 但也不能只显示「推荐/不推荐」两个词 —— MIXED 和 INSUFFICIENT 是新加的
 * 两种「说不准」状态，混进「不推荐」里会误导人（那是「数据不够」不是「片子差」）。
 */
const verdictWord = computed(() => ({
  RECOMMENDED: '值得一看',
  NOT_RECOMMENDED: '不太推荐',
  MIXED: '褒贬不一',
  INSUFFICIENT: '数据不足'
}[advice.value?.verdict] || '暂无结论'))

const dist = computed(() => movie.value.sentimentDistribution || { positive: 0, neutral: 0, negative: 0 })
const distTotal = computed(() => (dist.value.positive || 0) + (dist.value.neutral || 0) + (dist.value.negative || 0))

const positiveRatePct = computed(() => {
  if (!distTotal.value) return '0.0'
  return ((dist.value.positive / distTotal.value) * 100).toFixed(1)
})

/**
 * 封面来源说明。
 *
 * 真实海报来自豆瓣（`data/scripts/fetch_posters.py` 抓取后本地托管）。
 * 当前 20 部全部是真海报，但回退分支必须保留：新增影片或抓取失败时
 * 仍会落到 `generate_posters.py` 的 SVG 占位图。
 *
 * 两者的说明必须不一样 —— 把占位图说成「真实海报」是伪造，
 * 把真海报说成「占位封面」则是自我贬低，还抹掉了「无外部请求」这个真优势。
 */
const posterCaption = computed(() => {
  const url = movie.value.posterUrl || ''
  if (url.endsWith('.jpg')) {
    return '海报图源：豆瓣 · 已本地托管，页面不发起外部请求'
  }
  return '本地生成的占位封面 · 该片海报未抓到'
})

/**
 * 维度列表：按样本量降序。
 *
 * 为什么按样本量而不是分数排序：详情页第一眼要回答「哪几维的数据能看」，
 * 而不是「哪维分数最高」。分数再高、只有 2 条提及也是噪声。
 */
const dims = computed(() =>
  Object.entries(aspectData.value)
    .map(([name, d]) => ({ name, ...d }))
    .sort((a, b) => (b.sampleCount || 0) - (a.sampleCount || 0))
)

const zeroDimNames = computed(() => dims.value.filter(d => !d.sampleCount).map(d => d.name))
const hasZeroDims = computed(() => zeroDimNames.value.length > 0)

const splitTitle = (t) => {
  if (!t) return { zh: '', en: '' }
  const i = t.search(/[A-Za-z]/)
  if (i <= 0) return { zh: t, en: '' }
  return { zh: t.slice(0, i).trim(), en: t.slice(i).trim() }
}

const pctOf = (n, total) => (total ? `${(n / total) * 100}%` : '0%')

const polarityTitle = (a) => {
  if (!a.sampleCount) return `${a.name}：0 条提及`
  return `${a.name}：正 ${a.positiveCount} / 中 ${a.neutralCount} / 负 ${a.negativeCount}（共 ${a.sampleCount} 条）`
}

/** 触发词去重：同一句里「感动」可能命中两次，直接 join 会出现「感动、感动」。 */
const uniqTriggers = (c) => [...new Set(c.triggerWords || [])].slice(0, 5)

/** 词流字号：权重映射到 13–28px，低权重也不小于正文，保证可读。 */
const keyStyle = (k) => {
  const size = 13 + (k.weight || 0) * 15
  return {
    fontSize: `${size.toFixed(1)}px`,
    opacity: (0.55 + (k.weight || 0) * 0.45).toFixed(2)
  }
}

const load = async () => {
  loading.value = true
  try {
    const [detail, analysis, kw, favStatus, adv, matrix] = await Promise.all([
      movieApi.detail(movieId),
      movieApi.analyze(movieId),
      movieApi.keywords(movieId).catch(() => ({ data: { keywords: [] } })),
      favoriteApi.status(movieId).catch(() => ({ data: { favorited: false } })),
      // 观影建议失败不该让整页崩掉：没有结论照样能看维度表
      movieApi.advice(movieId).catch(() => ({ data: null })),
      // 只为拿阈值，失败也无所谓（沿用默认 10）
      movieApi.matrix().catch(() => null)
    ])
    movie.value = detail.data.movie || {}
    aspectData.value = analysis.data.aspects || {}
    positiveComments.value = analysis.data.positiveComments || []
    negativeComments.value = analysis.data.negativeComments || []
    keywords.value = kw.data.keywords || []
    favorited.value = favStatus.data.favorited
    advice.value = adv.data
    if (matrix?.data?.sufficientThreshold) {
      threshold.value = matrix.data.sufficientThreshold
    }
  } catch (e) {
    console.error('加载失败', e)
    ElMessage.error(e.response?.data?.error || '加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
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
    // 收藏是需要登录的操作：未登录时 401 会被拦截器导去登录页，
    // 这里只处理其他错误（例如电影不存在）。
    if (e.response?.status !== 401) {
      ElMessage.error('收藏操作失败')
    }
  }
}

/** 拉当前用户的片单，用于「加入片单」下拉。未登录时静默跳过（不该弹错误）。 */
const loadPlaylists = async () => {
  if (!authState.isLoggedIn.value) {
    return
  }
  try {
    const { data } = await playlistApi.list()
    playlists.value = data.playlists || []
  } catch (e) {
    // 片单拉不到不影响这一页的主要内容，安静降级
    console.warn('加载片单失败', e.message)
  }
}

const addToPlaylist = async () => {
  if (!pickPlaylist.value) return
  addingTo.value = true
  try {
    await playlistApi.addItem(pickPlaylist.value, movieId)
    ElMessage.success('已加入片单')
    pickPlaylist.value = ''
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '加入失败')
  } finally {
    addingTo.value = false
  }
}

/** 相似影片的差异说明：「配乐音效 -6.3」表示对方在这一维比本片低 6.3 分。 */
const diffText = (s) => {
  const diffs = s.diffs || []
  if (!diffs.length) return ''
  return diffs.map(d => `${d.aspect} ${d.gap > 0 ? '+' : ''}${d.gap.toFixed(1)}`).join(' · ')
}

const loadSimilar = async () => {
  try {
    const { data } = await movieApi.similar(movieId, 5)
    similar.value = data
    aspectNames.value = data.aspects || []
  } catch (e) {
    // 相似影片不是主内容，失败就安静隐藏
    console.warn('加载相似影片失败', e.message)
  }
}

const loadFeedback = async () => {
  try {
    const { data } = await feedbackApi.stats(movieId)
    fb.value = { ...fb.value, ...data }
  } catch (e) {
    console.warn('加载反馈失败', e.message)
  }
}

/**
 * 投票。
 *
 * 未登录时不弹窗、不跳转，只提示「需要登录」——
 * 用户可能只是想看看这条建议准不准，不该因为点了一下就被踢去登录页。
 */
const vote = async (agrees) => {
  if (!isLoggedIn.value) {
    ElMessage.info('登录后才能对建议表态')
    return
  }
  fbBusy.value = true
  try {
    const { data } = await feedbackApi.vote(movieId, agrees)
    fb.value = { ...fb.value, ...data }
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '提交失败')
  } finally {
    fbBusy.value = false
  }
}

const retractVote = async () => {
  fbBusy.value = true
  try {
    const { data } = await feedbackApi.retract(movieId)
    fb.value = { ...fb.value, ...data }
  } catch (e) {
    ElMessage.error(e.response?.data?.error || '撤销失败')
  } finally {
    fbBusy.value = false
  }
}

onMounted(() => {
  load()
  loadPlaylists()
  loadSimilar()
  loadFeedback()
})
</script>

<style scoped>
.detail { padding-bottom: var(--sp-8); }

/* ---------- 面包屑 ---------- */
.crumb {
  padding-top: var(--sp-5);
  font-family: var(--mono);
  font-size: 10.5px;
  letter-spacing: 0.12em;
  color: var(--ink-3);
  text-transform: uppercase;
}

.crumb a { color: var(--ink-3); text-decoration: none; }
.crumb a:hover { color: var(--ink); }
.crumb span:first-of-type { color: var(--rule-strong); margin: 0 8px; }
.crumb-cur { color: var(--ink-2); }

/* ---------- 页头（只剩片名） ---------- */
.detail-head {
  padding-top: var(--sp-5);
  padding-bottom: var(--sp-4);
  border-bottom: 2px solid var(--ink);
}

.head-en {
  font-family: var(--sans);
  font-size: 14px;
  color: var(--ink-3);
  margin: var(--sp-3) 0 0;
}

.head-meta {
  display: flex;
  gap: var(--sp-2);
  flex-wrap: wrap;
  margin: var(--sp-4) 0 0;
}

.meta-missing {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  text-transform: uppercase;
  border: 1px dashed var(--rule-strong);
  padding: 2px 7px;
}

/* ==========================================================================
   观影建议：整页最重的视觉块
   --------------------------------------------------------------------------
   第一版是页头右侧 380px 的小方框 + 一道暗红竖线，结论句 25px。
   那等于把系统的主结论降级成页头装饰 —— 用户第一眼看到的是一个
   跟片名抢占空间的旁注，而不是「这片子值不值得看」。

   现在：黑底结论栏横贯整页 → 44px 结论句 → 强项/短板/适合谁看三栏并排。
   黑底是整套设计里唯一的大面积深色，用在这里是因为它承载唯一的主结论。
   ========================================================================== */

.verdict-hero {
  padding-top: var(--sp-5);
}

.vh-bar {
  display: grid;
  grid-template-columns: minmax(0, auto) minmax(0, 1fr) auto;
  align-items: center;
  gap: var(--sp-7);
  background: var(--ink);
  color: var(--paper);
  padding: var(--sp-5) var(--sp-6);
}

.vh-label {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.22em;
  text-transform: uppercase;
  color: rgba(246, 242, 234, 0.55);
  margin: 0 0 var(--sp-2);
}

.vh-word {
  font-family: var(--serif);
  font-size: 40px;
  line-height: 1.1;
  font-weight: 600;
  margin: 0;
  white-space: nowrap;
}

/* 不推荐 / 褒贬不一用暗红标出，值得一看保持纸白 ——
   颜色只承担「这个结论是负向还是正向」，不额外增加第四种色。 */
.verdict-hero[data-verdict="NOT_RECOMMENDED"] .vh-word { color: #E8A092; }
.verdict-hero[data-verdict="MIXED"] .vh-word { color: #D9C08A; }
.verdict-hero[data-verdict="INSUFFICIENT"] .vh-word { color: rgba(246, 242, 234, 0.7); }

.vh-meta-line {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.8;
  color: rgba(246, 242, 234, 0.72);
}

.vh-meta-line b { color: var(--paper); font-weight: 600; }

.vh-rate {
  display: flex;
  align-items: baseline;
  gap: 5px;
  white-space: nowrap;
}

.vh-rate-num {
  font-family: var(--serif);
  font-size: 54px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.03em;
}

.vh-rate-unit {
  font-size: 12px;
  color: rgba(246, 242, 234, 0.6);
}

/* 结论句：后端算出来的整句话，给到 44px —— 与首页主标题同级。
   它值得这个字号，因为它就是这一页的答案。 */
.vh-headline {
  font-family: var(--serif);
  font-size: 44px;
  line-height: 1.2;
  font-weight: 600;
  letter-spacing: 0.005em;
  margin: var(--sp-5) 0 0;
  max-width: 26ch;
  text-wrap: balance;
}

/* 三栏：强项 / 短板 / 适合谁看 */
.vh-split {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0;
  margin-top: var(--sp-6);
  border-top: 2px solid var(--ink);
  border-bottom: 1px solid var(--rule);
}

.vh-col {
  padding: var(--sp-4) var(--sp-5) var(--sp-4) 0;
  border-right: 1px solid var(--rule);
  min-width: 0;
}

.vh-col:last-child { border-right: 0; padding-right: 0; }
.vh-col:not(:first-child) { padding-left: var(--sp-5); }

.vh-col-label {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin: 0 0 var(--sp-3);
}

.vh-col-label.weak { color: var(--accent); }

.vh-item {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 62px 52px;
  gap: var(--sp-3);
  align-items: baseline;
  padding: 7px 0;
  border-bottom: 1px solid var(--rule);
}

.vh-item:last-child { border-bottom: 0; }

.vh-item-name {
  font-family: var(--serif);
  font-size: 17px;
}

.vh-item-score {
  font-family: var(--serif);
  font-size: 24px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  text-align: right;
  letter-spacing: -0.02em;
}

.vh-item-n {
  font-family: var(--mono);
  font-size: 10px;
  color: var(--ink-3);
  text-align: right;
  letter-spacing: 0.04em;
}

.vh-audience ul {
  margin: 0;
  padding: 0;
  list-style: none;
}

.vh-audience li {
  font-size: 13px;
  line-height: 1.75;
  color: var(--ink-2);
  padding: 6px 0 6px 16px;
  position: relative;
  border-bottom: 1px solid var(--rule);
}

.vh-audience li:last-child { border-bottom: 0; }

.vh-audience li::before {
  content: "—";
  position: absolute;
  left: 0;
  color: var(--rule-strong);
}

/* 无强项/短板时的说明块。不能留空 —— 空块看起来像渲染失败。 */
.vh-flat {
  margin-top: var(--sp-6);
  padding-top: var(--sp-4);
  border-top: 2px solid var(--ink);
  border-bottom: 1px solid var(--rule);
  padding-bottom: var(--sp-4);
}

.vh-flat-title {
  font-family: var(--serif);
  font-size: 20px;
  font-weight: 600;
  margin: 0 0 var(--sp-2);
  color: var(--ink);
}

.vh-flat-note {
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-2);
  margin: 0 0 var(--sp-4);
  max-width: 76ch;
}

.vh-flat .vh-audience { margin-top: var(--sp-3); }

/* 结论依据：默认收起。答辩被问「怎么算的」再展开 ——
   放在第一屏会稀释结论句的冲击力。 */
.vh-why {
  margin-top: var(--sp-4);
  border-top: 1px solid var(--rule);
  padding-top: var(--sp-3);
}

.vh-why summary {
  font-family: var(--mono);
  font-size: 10.5px;
  letter-spacing: 0.12em;
  text-transform: uppercase;
  color: var(--ink-3);
  cursor: pointer;
  list-style: none;
  padding: 4px 0;
}

.vh-why summary::-webkit-details-marker { display: none; }

.vh-why summary::before {
  content: "＋ ";
  color: var(--rule-strong);
}

.vh-why[open] summary::before { content: "－ "; }

.vh-why summary:hover { color: var(--ink); }

.vh-why ul {
  margin: var(--sp-3) 0 0;
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-2);
}

.vh-why-src {
  font-size: 11.5px;
  color: var(--ink-3);
  line-height: 1.7;
  margin: var(--sp-2) 0 0;
}

.vh-actions {
  margin-top: var(--sp-4);
  display: flex;
  gap: var(--sp-3);
  align-items: center;
  flex-wrap: wrap;
}

.add-pl { display: flex; gap: var(--sp-2); align-items: center; }

.add-pl-select {
  border: 0;
  border-bottom: 1px solid var(--rule-strong);
  background: transparent;
  font-family: var(--sans);
  font-size: 12.5px;
  color: var(--ink);
  padding: 6px 0;
  outline: none;
  cursor: pointer;
  max-width: 200px;
}

/* ---------- 反馈（赞/踩 = 线上评测，不是点赞） ---------- */
.fb-block {
  margin-top: var(--sp-5);
  padding-top: var(--sp-4);
  border-top: 1px solid var(--rule);
}

.fb-question {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
  color: var(--ink-3);
  margin: 0 0 var(--sp-3);
}

.fb-buttons { display: flex; gap: var(--sp-3); align-items: center; }

.fb-btn {
  font-family: var(--sans);
  font-size: 12.5px;
  letter-spacing: 0.06em;
  padding: 7px 18px;
  border: 1px solid var(--rule-strong);
  background: transparent;
  color: var(--ink-2);
  border-radius: 0;
  cursor: pointer;
}

.fb-btn:hover:not(:disabled) { border-color: var(--ink); color: var(--ink); }

/* 已投的立场反白 —— 与导航「当前项」用同一种表达（填色而非描边） */
.fb-btn[data-active="true"] {
  background: var(--ink);
  border-color: var(--ink);
  color: var(--paper);
}

.fb-btn:disabled { opacity: 0.5; cursor: not-allowed; }

.fb-retract {
  font-family: var(--sans);
  font-size: 11.5px;
  background: none;
  border: 0;
  border-bottom: 1px solid var(--rule-strong);
  color: var(--ink-3);
  padding: 0 0 1px;
  cursor: pointer;
}

.fb-retract:hover { color: var(--accent); border-bottom-color: var(--accent); }

.fb-stat {
  font-size: 12.5px;
  color: var(--ink-2);
  line-height: 1.7;
  margin: var(--sp-3) 0 0;
}

.fb-stat b { color: var(--ink); font-variant-numeric: tabular-nums; }

.fb-rate {
  font-family: var(--mono);
  font-size: 11px;
  letter-spacing: 0.06em;
  color: var(--ink);
  margin-left: var(--sp-3);
}

.fb-warn { color: var(--ink-3); font-size: 11.5px; }

/* ---------- 相似影片 ---------- */
.sim-list { border-top: 1px solid var(--rule); }

.sim-row {
  display: grid;
  grid-template-columns: 60px minmax(0, 1fr) minmax(0, 1.1fr) 82px;
  gap: var(--sp-4);
  align-items: baseline;
  padding: 10px 0;
  border-bottom: 1px solid var(--rule);
  text-decoration: none;
  color: inherit;
}

.sim-row:hover .sim-title { color: var(--accent); }

.sim-score {
  font-family: var(--serif);
  font-size: 19px;
  font-variant-numeric: tabular-nums;
  text-align: right;
}

.sim-score.neg { color: var(--ink-3); }

.sim-title {
  font-family: var(--serif);
  font-size: 15px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sim-diff {
  font-family: var(--mono);
  font-size: 10px;
  color: var(--ink-3);
  letter-spacing: 0.02em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sim-ok {
  font-family: var(--mono);
  font-size: 9.5px;
  letter-spacing: 0.06em;
  color: var(--ink-2);
  text-align: right;
  white-space: nowrap;
}

.sim-ok[data-weak="true"] { color: var(--accent); }

.sim-note { max-width: 88ch; line-height: 1.7; }

.sim-diff-block { margin-top: var(--sp-5); }

/* ---------- 主体双栏 ---------- */
.detail-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: var(--sp-7);
  align-items: start;
  padding-top: var(--sp-6);
}

.main-col { min-width: 0; }

.block { margin-bottom: var(--sp-7); }

.mono-note {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.1em;
  color: var(--ink-3);
  text-transform: uppercase;
}

/* ---------- 维度表 ---------- */
.dim-table { margin-bottom: var(--sp-5); }

.dim-table .name { font-size: 17px; }
.dim-table .big { font-size: 26px; }

.neg-pos {
  font-family: var(--mono) !important;
  font-size: 11.5px !important;
  color: var(--ink-2);
  white-space: nowrap;
}

.bar-col { width: 22%; min-width: 90px; }

.dim-table .polarity-bar { height: 10px; }

/* 横向条 */
.dim-bars {
  border-top: 1px solid var(--rule);
  padding-top: var(--sp-4);
}

.dim-row {
  display: grid;
  grid-template-columns: 84px minmax(0, 1fr) 52px 62px;
  gap: var(--sp-4);
  align-items: center;
  padding: 9px 0;
}

.dim-label { font-size: 13.5px; }

.dim-track { height: 14px; }

.dim-val {
  font-family: var(--serif);
  font-size: 17px;
  font-variant-numeric: tabular-nums;
  text-align: right;
}

.dim-n {
  font-family: var(--mono);
  font-size: 10px;
  color: var(--ink-3);
  letter-spacing: 0.06em;
  text-align: right;
}

/* ---------- 情感分布 ---------- */
.dist-bar { height: 12px; }

/* ---------- 关键词词流 ---------- */
.keyflow {
  font-family: var(--serif);
  line-height: 2.3;
  color: var(--ink-2);
}

.keyflow span {
  white-space: nowrap;
  margin-right: 4px;
}

.keyflow sup {
  font-family: var(--mono);
  font-size: 9px;
  color: var(--ink-3);
  margin-left: 2px;
  vertical-align: super;
  letter-spacing: 0.02em;
}

/* ---------- 引文 ---------- */
.quotes { border-top: 1px solid var(--rule); }

.quote {
  padding: var(--sp-4) 0;
  border-bottom: 1px solid var(--rule);
}

.quote-text {
  margin: 0;
  font-size: 14px;
  line-height: 1.85;
  color: var(--ink-2);
  text-wrap: pretty;
}

.quote-text::before {
  content: "“";
  font-family: var(--serif);
  font-size: 24px;
  color: var(--rule-strong);
  margin-right: 2px;
  vertical-align: -5px;
}

.quote-meta {
  display: flex;
  align-items: center;
  gap: var(--sp-4);
  margin-top: var(--sp-2);
  font-family: var(--mono);
  font-size: 10.5px;
  letter-spacing: 0.08em;
  color: var(--ink-3);
  text-transform: uppercase;
  flex-wrap: wrap;
}

.quote-meta b { font-weight: 400; color: var(--ink-2); }

/* ---------- 方法说明 ---------- */
.method {
  border-top: 2px solid var(--ink);
  padding-top: var(--sp-4);
}

.method-list {
  margin: 0 0 var(--sp-3);
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-2);
}

.method-list.audience { color: var(--ink-3); }

/* ---------- 侧栏 ---------- */
.side-col { min-width: 0; }

.side-block {
  padding-bottom: var(--sp-5);
  margin-bottom: var(--sp-5);
  border-bottom: 1px solid var(--rule);
}

.side-block:last-child { border-bottom: 0; margin-bottom: 0; }

.side-poster {
  width: 100%;
  aspect-ratio: 5 / 7;
  object-fit: cover;
  background: var(--paper-2);
}

.side-facts { margin: 0; }

.side-facts > div {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: var(--sp-4);
  padding: 8px 0;
  border-bottom: 1px solid var(--rule);
}

.side-facts dt {
  font-family: var(--mono);
  font-size: 10px;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--ink-3);
}

.side-facts dd {
  margin: 0;
  font-family: var(--serif);
  font-size: 22px;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

.aw-row {
  display: grid;
  grid-template-columns: 40px minmax(0, 1fr) 34px 48px;
  gap: var(--sp-2);
  align-items: baseline;
  padding: 7px 0;
  border-bottom: 1px solid var(--rule);
  font-size: 12.5px;
}

.aw-tag {
  font-family: var(--mono);
  font-size: 9px;
  letter-spacing: 0.1em;
  text-transform: uppercase;
}

.aw-tag.good { color: #2F6B3F; }
.aw-tag.bad { color: var(--accent); }

.aw-name { color: var(--ink-2); }

.aw-score {
  font-family: var(--serif);
  font-size: 16px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.aw-n {
  font-family: var(--mono);
  font-size: 9.5px;
  color: var(--ink-3);
  text-align: right;
}

/* ---------- 响应式 ---------- */
@media (max-width: 1100px) {
  /* 结论栏三列并置在窄屏会挤成一坨：改成两行，
     结论词与好评率同一行，可信度说明下移到第二行。 */
  .vh-bar {
    grid-template-columns: minmax(0, 1fr) auto;
    gap: var(--sp-4);
    padding: var(--sp-4) var(--sp-5);
  }
  .vh-meta { grid-column: 1 / -1; }

  .vh-headline { font-size: 34px; }

  .vh-split { grid-template-columns: 1fr; }
  .vh-col {
    border-right: 0;
    padding-left: 0 !important;
    border-bottom: 1px solid var(--rule);
  }
  .vh-col:last-child { border-bottom: 0; }

  .detail-body { grid-template-columns: 1fr; }
  .side-col { display: grid; grid-template-columns: repeat(2, 1fr); gap: var(--sp-5); }
  .poster-block { grid-row: span 2; }
}

@media (max-width: 700px) {
  .vh-word { font-size: 30px; }
  .vh-rate-num { font-size: 40px; }
  .vh-headline { font-size: 27px; }

  .dim-table .bar-col { display: none; }
  .dim-row { grid-template-columns: 70px minmax(0, 1fr) 46px; }
  .dim-n { display: none; }
  .side-col { grid-template-columns: 1fr; }
}
</style>
