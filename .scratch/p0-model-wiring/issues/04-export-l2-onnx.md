# 04: 导出 L2 ONNX 模型并落地可用性

**What to build:** `ml/models` 里第一次出现真的模型文件。跑一次导出脚本，产出 int8 量化的 ONNX 与 tokenizer，后端启动时按配置的路径探测到它们、把 L2 标成就绪，4 个被条件跳过的推理测试自动转绿。同时产出一份量化前后的精度自检数字——没有这份数字，论文里就不许写"量化无损"。

**Blocked by:** 01（分析器注册表与选路骨架；注册表要先认得 L2，导出后才有地方挂）

**Status:** done（2026-11-05）

- [x] 导出脚本在 Windows + Python 3.12 环境下跑通，产出 ONNX 模型与 tokenizer 目录
- [x] 产物落在 gitignore 的目录里，不进 Git
- [x] 遇到 `transformers` 5.x 破坏 `optimum` 时按既定退路；实际退到了离线导出路径，写进 README
- [x] 后端启动时按配置路径探测模型，探测到则 L2 判为就绪，探测不到则降级且系统照常启动
- [x] 4 个 `@EnabledIf` 跳过的 L2 测试在模型就绪后自动执行并通过（现共 10 个，全部实跑）
- [x] 精度自检：在同一评测集上跑量化后模型，报告 Accuracy 与量化前的差异
- [x] 记录 CPU 单条推理耗时（论文用）
- [x] 量化前后精度与推理耗时写进 `docs/项目状态审计.md`

## Comments

### 实际走的路径与预想不同

预想的退路是"固定 `transformers<5`"，但实际根因不是 transformers 版本：

1. **optimum 2.3.0 已把 ONNX 后端拆成独立包 `optimum-onnx`**，得单独装。
2. 装完仍失败：**hf-mirror 对 `/api/models/.../tree` 限流 10000 次/5 分钟，撞 429**。
   而权重早就下载到本地缓存了 —— 导出根本不需要联网。
3. 于是新增 `export_onnx_local.py`，从本地目录完全离线导出。这条路径比"回退 transformers 版本"更稳，
   因为它把网络依赖整个去掉了。

### 导出链路上又踩了 4 个坑（README 已记录）

- torch 2.15 需要 `onnxscript`
- 导出器打印 ✅ 撞 GBK 控制台编码 → 需 `PYTHONIOENCODING=utf-8`
- `requirements.txt` 的中文注释让 pip 用 GBK 解码失败 → 文件改纯 ASCII
- 量化前 shape inference 报 `768 vs 2`：torch 把 767 条中间张量末维错标成 num_labels → 量化前清掉过期标注

### 精度自检结果（分层抽样 181 条，二分类口径）

| 指标 | FP32 | int8 | 变化 |
|---|---|---|---|
| Accuracy | 0.8177 | 0.7956 | −2.21 pt |
| macro-F1 | 0.8176 | 0.7913 | −2.63 pt |
| 体积 | 391.4 MB | 99.1 MB | 4.0× 压缩 |
| CPU 单条 | 534 ms | 373 ms | 1.4× 加速 |

**第一次跑出来的数字是错的，已查明原因**：不分层直接取前 600 条 → 586 正 / 14 负，
FP32 Accuracy 0.7250 竟然**低于全猜正面（84.4%）**，而 int8 反而"比 FP32 高"。
不是量化有增益，是极端失衡样本下 Accuracy 全是噪声。改成分层抽样（正负各半）后才得到上表。
**这个教训要写进论文**：Accuracy 必须与 macro-F1 并列，否则"全猜正面"就能赢过真模型。

### 测试路径的一个坑

`L2OnnxSentimentAnalyzerTest` 原本写死 `Path.of("ml/models/sentiment.onnx")`，
而测试工作目录是 `backend/`，模型在仓库根的 `ml/models/` —— **永远探测不到，模型导出与否看起来一模一样**。
现在两处都探。
