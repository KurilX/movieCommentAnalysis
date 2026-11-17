# AGENTS.md

## 项目

基于方面级情感分析的电影评论分析系统 —— 本科毕业设计（论文题目同名）。
Java 后端 + Vue 前端，做中文影评的方面级情感分析与可视化。

## 怎么跑

```powershell
# MySQL（免安装版，非 Docker）。⚠️ 必须显式 --port=3307：
# 3306 被另一个 MySQL 实例（D:\mysql\mysql-8.4.11）占用且密码不同，
# 项目的 movie_sentiment 库在 3307。
C:\Users\zepeng.huang\Downloads\mysql-26.7.0-winx64\mysql-26.7.0-winx64\bin\mysqld `
  --datadir="C:/Users/zepeng.huang/Downloads/mysql-26.7.0-winx64/mysql-26.7.0-winx64/data" `
  --port=3307 --bind-address=127.0.0.1 --console

# 后端：application.yml 里写的是 3306，必须用环境变量覆盖到 3307
cd backend
$env:SPRING_DATASOURCE_URL = "jdbc:mysql://localhost:3307/movie_sentiment?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&createDatabaseIfNotExist=true&rewriteBatchedStatements=true"
mvn -o spring-boot:run                # :8081，首次约 3 分钟（导入+预计算）

cd frontend && npm run dev            # :5173
```

后台账号 `admin` / `admin123`。健康检查 `curl localhost:8081/actuator/health`。

**别用 `-Dspring-boot.run.arguments=...` 传这个 URL**：`&` 会被 cmd 当命令分隔符拆断，报 `'characterEncoding' is not recognized`。用环境变量。

## 技术栈

- 后端：Java 17（**必须 Temurin/Zulu**，否则 ONNX Runtime 报 `UnsatisfiedLinkError`）+ Spring Boot 3.2.5 + MyBatis-Plus + MySQL 8+
- 前端：Vue 3 + Element Plus + ECharts；设计系统在 `frontend/src/styles/design-system.css`
- PDF 导出：OpenPDF 1.3.39（LGPL/MPL，**不是 iText 的 AGPL**）
- 无 Redis、无 Docker（开发机无虚拟化权限）

## 目录与约定

| 目录 | 说明 |
|---|---|
| `backend/` | Spring Boot 后端，按功能分包：`sentiment`/`aspect`/`evaluation`/`movie`/`user`/`report`/`playlist`/`feedback` |
| `frontend/` | Vue 3 前端，页面在 `src/pages/`，接口集中在 `src/api.js` |
| `ml/` | Python 离线管线（ONNX 导出，**预留未启用**） |
| `data/` | 影评 CSV + 生成脚本，**必须提交 Git** |
| `docs/` | 决策记录、环境、状态审计 |
| `.scratch/` | Spec 与工单（本地 issue tracker） |

## 硬约束（会踩坑的）

1. **`SentimentAnalyzer.analyze()` 是全系统唯一测试接缝**。测 AI 逻辑一律走这个接口，不测内部实现。
2. **启动顺序不可调换**：`CsvDataImporter(@Order(1))` → `PrecomputeRunner(@Order(2))` → `AdminSeeder(@Order(3))`。预计算早于导入会看到 0 条评论而直接跳过，之后所有维度分数都是平滑后的 50 分（看起来像「各方面都中等」，实则一条数据都没读到）。`StartupOrderTest` 守着这条。
3. **演示路径绝不依赖实时网络请求**。海报用本地 SVG，爬虫用 mock，禁止任何外部 URL。
4. **`sampleCount` 字段名**：方面分析接口必须用 `sampleCount`（前端读的名字），不是 `mentionedCount`。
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
17. **标注集与评测集是两回事**。`eval-set.csv` 是星级映射（用于三模型对比），`annotation-*.csv` 是人工标注（用于方面级评测）。两者有 60 条重叠（都集中在负面），论文必须声明。
18. **L1 不能用来算 Cohen's κ**。它是被评测对象之一，用它当第二标注者构成循环论证。只能作为 silver standard 对照臂，κ 用自一致性（间隔 ≥3 天重标 120 条）。
19. **改标注脚本后必须跑 `selftest_annotation_tools.py`**。κ 算错时一切看起来都正常，那是最难发现的错。
20. **维度取舍看「每部影片样本量」，不看全库覆盖率**。维度分是每部电影一份，全库平均值不能代表单部可读性。当前纳入 5 维（含节奏），台词因每部中位仅 2 条而排除。判据实现见 `AnalysisService.DISPLAYED_ASPECTS`，阈值见 `AspectAggregate.SUFFICIENT_THRESHOLD`（≥10 条）。
21. **观点词（OPINION_LEXICON）与锚点词（ASPECT_LEXICON）必须分开**。锚点是"有人在谈这个方面"的证据，观点是评价。混用会让 `triggerWords` 出现"触发词：拖沓"这种自证循环。观点词只对低覆盖维度开放，且要过排除语境（`什么节奏`/`美得想睡觉`）。
22. **`analyzeAndSave` 必须保持「先算后删」的顺序**。算的时候可能抛异常（模型超时、输出截断），先删会把旧结果永久毁掉。事务是第二道保险，顺序是第一道。
23. **列表类查询禁止在循环里调单条查询**。`MovieService.list()` 曾对每部电影加载它的全部评论算好评率，等于 4000 行全量加载只为算 20 个百分比（236ms）；改 SQL 聚合后 17ms。
24. **H2 会把未加引号的 SQL 别名折叠成大写**。`SELECT SUM(...) AS positive` 在 H2 里 key 是 `POSITIVE`，MySQL 保留小写。跨库代码取值要做大小写归一化，否则测试库全 0 而生产正常。
25. **AI 标注草稿不是金标准**。`annotation-ai-draft.csv` 带 `source=AI` + `reviewed=false`，**只有 reviewed=true 的行能进评测**，否则就是「用 L1 的成绩证明 L1 准」的循环论证。
26. **L1 是推理模型，token 预算要给足**。`reasoning_tokens` 常占 400+，`max_tokens=700` 会把正文挤掉导致 JSON 截断；标注用 2000。代码已识别 `finish_reason=length` 并给出明确错误。
27. **解析失败绝不静默兜底**。空 `docPolarity` 抛异常而不是变成 UNSURE——后者会让"代码没读懂"伪装成"模型不确定"，复核的人根本发现不了。
28. **方面级评测必须并列报两种口径**。strict（只算双方都提及，奖励少报）与 withUnmentioned（未提及当第四类，未提及占多数时准确率虚高）。只报一个一定被挑刺，同「不能只报 micro-average」。
29. **样本量 < 20 的 per-aspect 指标不可引用**。strict 口径下台词 n=2、节奏 n=9，算出的 F1 波动极大；接口返回 `reliable:false` 与说明，论文只能写"样本不足，仅供参照"。

## 当前状态与下一步

**已完成**：L0/L2/L1 三方案、三分类派生、方面级分析（**五维**）、关键词、**文档级 + 方面级评测**、用户体系、**13 个前端页面**、后台管理、标注规范与工具链、AI 预标注工作流、事务与查询效率修复、**观影建议**、**我的收藏**、**片单集合分析**、**PDF 报告导出**、**相似影片**、**榜单**、**赞/踩线上评测**。**340 个测试通过，5 跳过**（跳过的是 L1 真实调用，需环境变量才跑），41 个测试类，12 个 Controller。

**2026-11-17 新增（UI 重设计 + 业务扩展）**：
- **UI 重设计**：纸色 `#F6F2EA` / 墨色 `#17130F` / 强调暗红 `#A6301B` 替换 Element Plus 默认蓝；无圆角、无投影、无渐变；层级靠字号与 1px 细线。设计系统在 `frontend/src/styles/design-system.css`，后台页头抽成 `components/AdminShell.vue`。
- **维度矩阵**（`GET /api/movies/matrix`）：20 部 × 5 维一次返回。**必须一条 SQL**（`CommentAspectMapper.aspectCountsByMovie`），禁止循环调 `movieAspects`（那是 40 条查询）。
- **PDF 报告**（`GET /api/reports/movies/{id}` 公开、`/playlists/{id}` 需登录）：中文**必须**用 `BaseFont.IDENTITY_H` + 嵌入 TrueType（simhei），默认 Helvetica 会生成整页空白且**不报错**。
- **片单**（`/api/playlists`）：表 `movie_playlist` + `movie_playlist_item`。集合分析查询次数固定为 4，与影片数无关。
- **相似影片**（`GET /api/movies/{id}/similar`）：**中心化余弦**，不是普通余弦 —— 五维分数都在 40–85 窄区间，普通余弦对任意两部片都给 0.99+，区分度仅 0.003；中心化后跨度 1.16。`SimilarAndRankingApiTest` 里有断言守着「相似度跨度必须 > 0.05」。
- **榜单**（`GET /api/movies/rankings`）：维度榜 + 结构榜（分化度、样本完备度）。**不做热度榜** —— author 仅 2 个、like_count 全 0、created_at 仅 5 个导入日期，做了全是假数据。
- **赞/踩反馈**（`/api/feedback`）：表 `advice_feedback`，一人一片一票，改判走 UPDATE。`system_verdict` 快照投票当时的结论。用途是算「系统结论 vs 用户判断一致率」，**不是社区互动**。

**2026-11-12 完成的方面级评测**（`POST /api/admin/evaluation/aspect`）：
- **两种口径并列**：strict（只算双方都提及）与 withUnmentioned（未提及当第四类）。
- **核心数字**：提及召回率 **0.4351**（标注 239 次提及，系统抓到 104 次；开口率 0.139 vs 0.067）。
- **隐式方面检出率 10.5%**（114 条隐式，漏检 102）。画面特效/台词/配乐三维是 **0%** —— 完全没有观点词通道。
- 节奏 19.4% 而非 0，是 2026-11-11 加观点词的成果；加词能改善但幅度有限（整体仍不到 11%），再提高需方面级模型或 LLM。
- **一个反例**：L2 剧情 F1 0.450 > L0 0.383，但演技 0.415 < 0.577。L2 只在子句级极性有差异，方面锚定仍走规则，不是全面更好。

**未完成**：
- strict 口径下除「剧情」（n=47）外样本量全部不足 20，**per-aspect 指标暂不能作为结论**
- 「台词」维度覆盖率 1.33%，未纳入展示
- 无全局异常处理（`@RestControllerAdvice`）
- 前端**没有测试框架**（`package.json` 里没有 test 脚本），页面回归靠 Playwright 手工跑
- L0 Accuracy 未达 spec 的 0.85 验收线（该验收线本身不合理，见审计文档）

详见 `docs/项目状态审计.md`。

