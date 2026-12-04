<template>
  <span class="count-up">{{ display }}</span>
</template>

<script setup>
/**
 * 数字滚动：从 0 数到真实值。
 *
 * 为什么单独一个组件：这套 UI 里数字有 20 多处（首页四个看板、维度榜、
 * 详情页成绩表、榜单、片库统计…）。如果在每个页面各写一遍 rAF，
 * 就会散出七八份略微不同的实现，而且小数位、千分位、reduced-motion
 * 迟早会有一处忘记处理。
 *
 * 四条约束（改之前先读）：
 * 1. **必须尊重 prefers-reduced-motion**。系统要求减少动效时直接显示终值，
 *    绝不能为了「好玩」把动画强加给对动效敏感的用户。
 * 2. **只动数字，不动布局**。容器必须用 tabular-nums（等宽数字），
 *    否则 111 → 999 的过程中宽度会变，整行跟着抖。
 * 3. **非数字原样透传**。接口没数据时传进来的是 '—'，那不是 0，
 *    不能滚成 0 —— 那会把「没有数据」显示成「数据是零」。
 * 4. **用 easeOut**：前段快、末段慢，读起来像「数到位了」，
 *    线性速度会让人以为数字还没停。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { whenIdle } from '../idle'

const props = defineProps({
  /** 目标值。Number 或可解析的 String；不可解析时原样显示。 */
  value: { type: [Number, String], required: true },
  /** 小数位。不给则按 value 自身的位数推断（83.5 → 1 位，71 → 0 位）。 */
  decimals: { type: Number, default: undefined },
  /** 是否加千分位（4002 → 4,002）。 */
  separator: { type: Boolean, default: false },
  /** 总时长（毫秒）。刻意比数据条生长（--dur-3 = 380ms）长一档：
      柱子先展开、数字稍后才停稳，最后落定的才是「精确数值」，
      正好是「从少到多 → 到精确值」这个读法需要的层次。 */
  /** 总时长（毫秒）。
      1000ms 是「能看清在数、又不拖沓」的档位：60fps 下约 60 帧，
      从 0 数到 4002 的过程每一段都读得出来，收尾才落到精确值。
      刻意比数据条展开（--dur-bar = 700ms）长一档 ——
      柱子先撑开、数字稍后才停稳，这正是「从少到多 → 到精确值」的层次。 */
  duration: { type: Number, default: 1000 },
  /** 延迟（毫秒）。用于跟父容器的逐条入场错峰。 */
  delay: { type: Number, default: 0 }
})

const numeric = computed(() => {
  const n = typeof props.value === 'number' ? props.value : Number(String(props.value).replace(/,/g, ''))
  return Number.isFinite(n) ? n : null
})

const decimals = computed(() => {
  if (props.decimals !== undefined) return props.decimals
  if (typeof props.value === 'number') return Number.isInteger(props.value) ? 0 : 1
  const s = String(props.value)
  const dot = s.indexOf('.')
  return dot < 0 ? 0 : s.length - dot - 1
})

const fmt = (n) =>
  props.separator
    ? n.toLocaleString('en-US', {
        minimumFractionDigits: decimals.value,
        maximumFractionDigits: decimals.value
      })
    : n.toFixed(decimals.value)

// 初始就显示 0 而不是终值：否则第一帧会闪一下真实数字，再跳回 0。
const display = ref(numeric.value === null ? props.value : fmt(0))

let raf = 0
let timer = 0

const reduced = () =>
  typeof window !== 'undefined' &&
  window.matchMedia?.('(prefers-reduced-motion: reduce)').matches

const easeOut = (t) => 1 - Math.pow(1 - t, 3)

/**
 * 起跑时刻必须与数据条共用同一个「主线程空闲」信号，见 ../idle.js。
 *
 * 为什么不能各自等：CSS 动画在元素挂载时立刻开始，而数字的定时器要等
 * 主线程空出来。两者各等各的，中途就会出现「柱子已经 80%、数字还停在 50」
 * 这种自相矛盾的画面 —— 实测抓中间帧时确认过。
 * 现在 idle.js 统一在空闲时给 html 加 .bars-ready，柱子与数字同时起跑。
 */
const run = () => {
  if (raf) { cancelAnimationFrame(raf); raf = 0 }
  if (timer) { clearInterval(timer); timer = 0 }

  const to = numeric.value
  if (to === null) {
    display.value = props.value          // '—' 之类，原样显示
    return
  }
  if (reduced()) {                       // 系统要求减少动效：直接给终值
    display.value = fmt(to)
    return
  }

  // 先显示 0，等主线程空闲后再起跑
  display.value = fmt(0)
  const token = ++seq
  whenIdle().then(() => {
    if (token !== seq) return            // 期间 value 又变了，这一轮作废
    start_(to)
  })
}

let seq = 0

const start_ = (to) => {
  const start = performance.now() + Math.max(0, props.delay)

  /**
   * 驱动方式：定时器，而不是 requestAnimationFrame。
   *
   * 为什么不用 rAF：实测发现页面刚加载的那 1 秒里，rAF 会被压到个位数帧率
   * （首屏要解析 4000 条数据、渲染 20×5 矩阵，主线程一直是满的）。
   * 那一刻 rAF 一秒钟只回调两三次，数字就会从 0 直接跳到 2491 再到终值 ——
   * 用户看到的其实是「两次跳变」，比不动画还糟。
   *
   * 定时器不受绘制节流影响，即使掉帧也能稳定拿到台阶。
   * 进度仍然按 performance.now() 实时算（见下），所以总时长不受定时器抖动影响。
   */
  const step = () => {
    const t = Math.min(1, Math.max(0, (performance.now() - start) / props.duration))
    display.value = fmt(easeOut(t) * to)
    if (t >= 1) {
      display.value = fmt(to)            // 收尾对齐，避免浮点残留 0.1
      clearInterval(timer)
      timer = 0
    }
  }

  timer = setInterval(step, 40)          // 25 次/秒，足够读成「在数」
  step()                                  // 立刻先出一帧，别等到 40ms 后
}

// 数据是异步来的（接口返回后 value 才从 undefined 变成真实值），
// 所以既要挂载时跑一次，也要在 value 变化时重跑。
onMounted(run)
watch(() => props.value, run)

onBeforeUnmount(() => {
  if (raf) cancelAnimationFrame(raf)
  if (timer) clearInterval(timer)
})
</script>

<style scoped>
/* tabular-nums 是硬要求：等宽数字保证 111 → 999 时宽度不变，
   否则整行会随数字位数抖动一下，比没有动画更难看。 */
.count-up {
  font-variant-numeric: tabular-nums;
  font-feature-settings: "tnum" 1;
}
</style>
