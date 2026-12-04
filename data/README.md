# data — 数据留存

爬完的电影评论数据**必须**导出为 CSV/JSON 存入此目录并提交 Git。

## 为什么

**铁律**：演示路径绝不依赖实时网络请求。豆瓣每次仅返回 4 条评论，且 robots.txt 明确禁止 `/j/` 接口。数据落库后立即导出到 `data/`，即使站点改版，数据永远在手。

## 目录约定

- `movies.csv` — 电影元数据（`posterUrl` 列指向本地封面，见下）
- `comments.csv` — 评论数据（评论文本、电影 ID、时间、点赞数等）
- `annotations/` — 方面级标注集（300–500 条，含双标注 ≥100 条）
- `sql/` — Docker MySQL 初始化 SQL（可选）

## 封面（posters）

`movies.csv` 的 `posterUrl` 是 `/posters/{movieId}.jpg` 或 `.svg`，对应
`frontend/public/posters/` 下的真实文件。两种格式并存是**设计内**的：

| 来源 | 格式 | 说明 |
|---|---|---|
| `fetch_posters.py` 从豆瓣抓 | `.jpg` | 真实海报，m 档 540×786，本地托管 |
| `generate_posters.py` 生成 | `.svg` | 抓不到时回退的占位图（片名印在色块上） |

```powershell
# 抓真实海报（幂等：已有有效 JPEG 会跳过）
python data/scripts/fetch_posters.py

# 重新生成 SVG 占位图（只在新增影片、又没有海报时用）
python data/scripts/generate_posters.py

# 被限流时补抓漏掉的几张（按片重试 + 退避，最多等 30 分钟）
python data/scripts/retry_missing_posters.py --minutes 30
```

三个坑（脚本里都已处理，改之前先读）：

1. **图片必须带 Referer**，否则 doubanio 返回 418。
2. **必须校验 JPEG 魔数**。反爬有时返回 HTTP 200 + 1KB 的 JS 反爬页，
   只看状态码会把脚本当成图片存下来，页面里表现为「封面是碎的」。
3. **suggest 接口限流时返回空数组而不是报错**（HTTP 仍是 200），
   看起来像「豆瓣没有这部片」。所以脚本要限速（2s/次）、空结果重试。
   限流严重时整机 IP 都会被挡，用 `retry_missing_posters.py` 等恢复。

`posterUrl` 换了之后**不需要手动改库**：`CsvDataImporter` 启动时会对已存在的
影片同步这一列（`CsvDataImporterPosterTest` 守着）。
