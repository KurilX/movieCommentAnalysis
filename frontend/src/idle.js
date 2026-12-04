/**
 * 主线程空闲信号。
 *
 * 为什么需要它：首屏拿到数据后要一次性渲染 20×5 矩阵和五个榜单，
 * 实测主线程会被连续占用 1.1s、0.5s、1.6s 三段。
 * 如果动画在这期间开始，CSS 动画和定时器都排不上队 ——
 * 表现就是「数字从 0 直接跳到终值」，等于没有动画。
 *
 * 这里提供**唯一一份**空闲信号：数字滚动与数据条生长都等它，
 * 保证两者同时起跑。各自 requestIdleCallback 会拿到不同的时刻，
 * 中途就会出现「柱子已经 80%、数字还停在 50」这种自相矛盾的画面。
 */

let ready = null

/**
 * 武装信号。**第一次调用时才真正开始监听**，这点很关键：
 * 不要在任何入口模块里提前调它 —— 那样会在首屏渲染期间就加 .bars-ready，
 * 数据条在动画还没轮到绘制时就跑完了，等数字起跑时两者已经错开。
 * 由第一个 CountUp 在挂载后调用，那一刻才是「数据渲染完、主线程真空了」。
 */
const arm = () => {
  if (!ready) {
    ready = new Promise((resolve) => {
      const fire = () => {
        // 给数据条用的全局开关：CSS 在 html.bars-ready 下才开始播放 ds-bar。
        // 没有这个 class 时 .bar-fill 一直是 scaleX(0)，不会闪。
        if (typeof document !== 'undefined') {
          document.documentElement.classList.add('bars-ready')
        }
        resolve()
      }
      if (typeof requestIdleCallback === 'function') {
        requestIdleCallback(fire, { timeout: 600 })
      } else {
        setTimeout(fire, 32)
      }
    })
  }
  return ready
}

/** 返回一个在「主线程空闲」时 resolve 的 Promise。重复调用拿到同一个 Promise。 */
export const whenIdle = () => arm()
