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

## 当前状态与下一步

**已完成**：L0 规则引擎、L2 本地 ONNX 推理、L1 大模型接入、三分类派生、方面级分析（四维）、关键词、评测框架、用户体系、8 个前端页面、后台管理。**231 个测试通过，5 跳过**（跳过的是 L1 真实调用，需环境变量才跑）。

**2026-11-06 完成的 L1 接入**：
- **L1 从空壳变成真能用**：原 `parseResponse` 是占位实现，永远返回 `NEUTRAL 0.5`。现在真实解析极性与六维方面。
- **密钥走环境变量**，yml 只留占位符；`LLM_MODEL` 支持 `deepseek-v4.1-flash` / `glm-5.3-flash`，两个都实测通过。
- **超时 3 秒 → 20 秒**：实测单条 2.1–2.5 秒，原值余量只剩 0.5 秒，现场必超时。
- **启动预热**：首次调用从 10.5 秒降到 2.6 秒。
- **L1 的方面级真正基于语义**（L2 的方面分析仍走规则引擎）：能正确判出"特效五毛很出戏 → 画面特效 NEGATIVE"。

**2026-11-05 完成的 P0 项**（spec：`.scratch/p0-model-wiring/`）：
- **分析器注册表**：`AnalyzerRegistry` 成为唯一装配点，按 `L0`/`L2`/`L1` 解析；两处硬编码 `new L0RuleSentimentAnalyzer()` 已清除。
- **模型选路真的生效**：`/api/comments/analyze` 从前**完全不读** `model` 字段（选 L2 也返回 L0 的结果）。现在按请求选路，不可用则报 400 并说明原因，落库记录实际使用的分析器名。
- **能力查询接口**：`GET /api/models/capabilities`（公开），供前端渲染按钮可用性与默认项。
- **L2 模型已导出**：int8 99.1 MB，10 个 L2 测试从"跳过"变为实际执行。量化代价 Acc −2.21 pt / macro-F1 −2.63 pt，换 4× 体积压缩（数字见审计文档）。
- **L2 中性判定走统一派生器**：删除硬写的 `0.2`，改由 `ThreeClassDeriver(θ)` 判定，θ 由配置给（出厂 0.2）。
- **后台模型状态**：展示各模型就绪状态与「全库结果由谁产生」。

**未完成**：
- **L0 Accuracy 0.7698 未达 spec 的 0.85 验收线**（瓶颈在语境消歧，不在词典规模；详见审计文档 3.1 节）
- 「节奏」「台词」两维度覆盖率仍低于 5% 阈值，未替换
- 评测能力（`Evaluator`/`ThetaSensitivityAnalyzer`）**没有 Controller 出口**，后台模型对比图仍是写死的旧数字

详见 `docs/项目状态审计.md`。

