# AGENTS.md

## 项目

基于方面级情感分析的电影评论分析系统 —— 本科毕业设计（论文题目同名）。
Java 后端 + Vue 前端，做中文影评的方面级情感分析与可视化。

## 怎么跑

```powershell
# MySQL（免安装版，非 Docker）
C:\Users\zepeng.huang\Downloads\mysql-26.7.0-winx64\mysql-26.7.0-winx64\bin\mysqld --console

cd backend && mvn spring-boot:run    # :8081，首次约 3 分钟（导入+预计算）
cd frontend && npm run dev           # :5173
```

后台账号 `admin` / `admin123`。健康检查 `curl localhost:8081/actuator/health`。

## 技术栈

- 后端：Java 17（**必须 Temurin/Zulu**，否则 ONNX Runtime 报 `UnsatisfiedLinkError`）+ Spring Boot 3.2.5 + MyBatis-Plus + MySQL 8+
- 前端：Vue 3 + Element Plus + ECharts
- 无 Redis、无 Docker（开发机无虚拟化权限）

## 目录与约定

| 目录 | 说明 |
|---|---|
| `backend/` | Spring Boot 后端，按功能分包（`sentiment`/`aspect`/`evaluation`/`movie`/`user`） |
| `frontend/` | Vue 3 前端，页面在 `src/pages/`，接口集中在 `src/api.js` |
| `ml/` | Python 离线管线（ONNX 导出，**预留未启用**） |
| `data/` | 影评 CSV + 生成脚本，**必须提交 Git** |
| `docs/` | 决策记录、环境、状态审计 |
| `.scratch/` | Spec 与工单（本地 issue tracker） |

## 硬约束（会踩坑的）

1. **`SentimentAnalyzer.analyze()` 是全系统唯一测试接缝**。测 AI 逻辑一律走这个接口，不测内部实现。
2. **启动顺序不可调换**：`CsvDataImporter(@Order(1))` → `PrecomputeRunner(@Order(2))` → `AdminSeeder(@Order(3))`。预计算早于导入会看到 0 条评论而跳过，雷达图全为 0。`StartupOrderTest` 守着这条。
3. **演示路径绝不依赖实时网络请求**。海报用本地 SVG，爬虫用 mock，禁止任何外部 URL。
4. **`sampleCount` 字段名**：雷达图接口必须用 `sampleCount`（前端读的名字），不是 `mentionedCount`。
5. **MySQL 26.x 不支持 `CREATE INDEX IF NOT EXISTS`**，索引在 `CREATE TABLE` 内用 `KEY` 声明。
6. **CSV 数据源无电影元数据**：导演/演员/年份/简介全为空，前端已做占位处理。
7. **模型装配只在 `AnalyzerRegistry` 一处**。不要在 Service/Controller 里 `new XxxSentimentAnalyzer()`——那正是「三模型只有界面没有骨架」这个 bug 的成因。
8. **模型不可用时必须报错，绝不静默降级到 L0**。请求的模型用不了就返回 4xx 并说明缺什么；换成 L0 顶替等于欺骗用户（L1 例外：它是异步兜底臂，按约定降级并标注）。
9. **`application-test.yml` 里 L2 路径必须指向不存在的目录**。否则导出过模型的机器上「不可用必须报错」这类断言会时绿时红，测出来的是机器状态而非代码行为。
10. **测试环境的 L2 与真实 L2 是两回事**：`L2OnnxSentimentAnalyzerTest` 自己用 `@EnabledIf` 探测模型，不依赖 Spring 配置里的路径。
11. **大模型密钥只能走环境变量**（`LLM_API_KEY` / `LLM_BASE_URL` / `LLM_MODEL`）。`application.yml` 里只有 `${LLM_API_KEY:}` 占位，**永远不要填真实密钥进去**——那是提交进 Git 的文件。
12. **调用本机代理必须设 `NO_PROXY` 且强制 HTTP/1.1**。企业代理会接管 `127.0.0.1` 的请求（401）；Java `HttpClient` 默认 HTTP/2 会对只支持 HTTP/1.1 的代理报 `header parser received no bytes`。两个坑都已在代码里处理，改网络相关代码时别把这两行删了。
13. **L1 的失败必须抛异常，不许返回"中性 0.5"**。从前 `parseResponse` 是占位实现，无论模型说什么都返回中性——那比未接入更危险，因为它看起来在工作。
14. **评测集必须分层抽样，且固定随机种子**。原始分布负面只占 2.0%，随机抽样会让 macro-F1 被一两句话左右；种子不固定则每次结论都不一样。改评测集必须重跑 `data/scripts/build_eval_set.py`。
15. **`TestSetLoader` 遇到坏行必须报错，不许静默跳过**。静默丢样会让指标不可复现而外部看不出异常——曾经 240 条里丢了 11 条（4.6%）。
16. **报 Accuracy 必须同时报 macro-F1**。"全猜正面"在原始分布上就有 84.4% 的 Accuracy，单看它会被碾压式误导。

## 当前状态与下一步

**已完成**：L0 规则引擎、L2 本地 ONNX 推理、L1 大模型接入、三分类派生、方面级分析（四维）、关键词、评测框架与评测接口、用户体系、9 个前端页面、后台管理。**241 个测试通过，5 跳过**（跳过的是 L1 真实调用，需环境变量才跑）。

**2026-11-06 完成的评测接口**（论文实验章节的数据出口）：
- **评测页 `/admin/evaluation`**：三模型对比 + 两两一致率 + 混淆矩阵 + θ 曲线，同步/异步自动切换。
- **评测集**：240 条（正 120 / 中 60 / 负 60），**分层抽样 + 固定种子**，由 `data/scripts/build_eval_set.py` 生成。
- **实测结论**（240 条）：L1 macro-F1 **0.5460** > L2 **0.4454** > L0 **0.4022**。
  L0 的 Accuracy 0.5417 看似不低，但混淆矩阵显示它把 **41/60 的负面判成正面** —— 全靠多数猜正面。
- **后台对比图接真实数据**，不再是写死的 `[0.374, null, null]`。
- **修掉两个真实缺陷**：`TestSetLoader` 静默丢样（丢 11/240）、L1 输出截断导致整批评测崩溃。

**⚠️ 与旧数字的差异**：L0 Accuracy 从 0.7698 变为 0.5417，**不是退化**，是评测集从
84.4% 正面的原始分布换成了均衡抽样。macro-F1 反而略升（0.3809 → 0.4022）。

**未完成**：
- **L0 Accuracy 未达 spec 的 0.85 验收线**（现在看，那条验收线本身就不合理：均衡分布下 0.85 很难，而 0.7698 是被不平衡分布抬高的）
- 「节奏」「台词」两维度覆盖率仍低于 5% 阈值，未替换
- 标注集（300-500 条人工双标注 + Cohen's κ）未建 —— 当前金标准是星级映射，不是人工情感标注

详见 `docs/项目状态审计.md`。

