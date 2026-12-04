# scripts — 开发与验证脚本

答辩前的回归验证脚本。**依赖 `frontend/node_modules` 里的 playwright**，所以要用 `--prefix` 或从 frontend 目录调用。

## 一键启动后端

```powershell
.\scripts\dev-backend.ps1
```

做了三件手工容易漏的事：

1. **把数据源指到 3307**。`application.yml` 写的是 3306，但本机 3306 被另一个 MySQL 实例占用（密码不同），项目库在 3307。
2. **注入 L1 三项配置**（`LLM_API_KEY` / `LLM_BASE_URL` / `LLM_MODEL`）并设 `NO_PROXY`。缺失时只警告不阻塞（L0/L2 照常可用）。
3. **启动前探测 3307 是否在监听**，没起 MySQL 就直接给出启动命令，而不是让你对着 `Communications link failure` 猜。

> 环境变量设在「用户级」后，**已经打开的终端读不到**（只看到启动那一刻的环境块副本）。脚本会显式回落到用户级读取，所以从旧窗口运行也有效。

L1 配置见 `docs/环境检查.md`。

## 前置

```powershell
# 服务必须先起来
.\scripts\dev-backend.ps1        # 含 MySQL 3307 检查
cd frontend && npm run dev
```

## 用法

```powershell
cd scripts

# 1. 后端接口端到端验证（登录/总览/爬虫/雷达图/重跑/提交评论）
node verify-e2e.mjs

# 2. 前端页面渲染验证（截图到 docs/screenshots/）
node verify-pages.mjs

# 3. 后台功能验证（真实登录 + 三个管理页 + 提交评论）
node verify-admin.mjs

# 4. 海报与动效验证（真实海报是否上线、占位图是否回退、动效是否挂上且可关）
node verify-posters.mjs
```

若报 `Cannot find package 'playwright'`，从 frontend 目录运行：

```powershell
cd frontend
node ../scripts/verify-e2e.mjs
```

## 脚本说明

| 脚本 | 验证内容 | 依赖 |
|---|---|---|
| `dev-backend.ps1` | 启动后端（MySQL 3307 覆盖 + L1 配置注入 + 前置检查） | PowerShell 5.1+ |
| `verify-e2e.mjs` | 8 项后端接口（管理员登录、数据总览、爬虫任务、雷达图样本量、代表句、一键重跑、提交评论） | 仅 Node，无 playwright |
| `verify-pages.mjs` | 5 个页面渲染 + 控制台错误检查 + 截图 | playwright |
| `verify-admin.mjs` | 真实登录后台 + 3 个管理页 + 提交评论，截图 | playwright |
| `verify-posters.mjs` | 海报链路三层（文件层 20 张都是真 JPEG / 接口层 posterUrl 全指 jpg / 渲染层真实浏览器看 naturalWidth）+ 动效（逐条入场、错峰、悬停描边、章节头顶线、reduced-motion 收口） | playwright |

> **方面级评测脚本在 `data/scripts/run_aspect_eval.py`**，不在本目录 —— 它属于数据/实验工具链，与这里的页面回归分开。
> 用法：`python data/scripts/run_aspect_eval.py --limit 60`（L1 全量约 12 分钟，脚本自动转异步轮询）。

## 预期输出

`verify-e2e.mjs` 全绿示例：

```
✅ 管理员登录 — role=ADMIN
✅ 数据总览 — 电影 20 / 评论 4000 / 已分析 4000
✅ 触发爬虫任务 — taskId=1
✅ 爬虫任务列表 — 1 个任务
✅ 雷达图数据 — 样本量 27/7/26/16（不应全为 0）
✅ 代表句 — 好评 10 条 / 差评 10 条
✅ 一键重跑 — count=4000        （约 4 秒，2026-11-04 批量插入后）
✅ 提交评论实时分析 — POSITIVE (90%)
```

**雷达图样本量若全为 0** → 说明 `PrecomputeRunner` 早于 `CsvDataImporter` 执行了，检查 `@Order` 注解。
