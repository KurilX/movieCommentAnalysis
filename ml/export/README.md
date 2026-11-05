# ONNX 导出脚本（ml/export/）

**用途**：把 `IDEA-CCNL/Erlangshen-Roberta-110M-Sentiment` 导出为 ONNX 并 int8 量化。

**重要**：这是**一次性**操作，导出后推理期不需要 Python。

## 前置条件

- Python 3.10–3.12
- 网络能访问 HuggingFace（或用镜像 `HF_ENDPOINT=https://hf-mirror.com`）

## 两条导出路径（先试第一条，撞墙再换第二条）

### 路径 A：`export_onnx.py`（optimum，需要能连 hub）

```bash
cd ml/export
pip install -r requirements.txt
pip install optimum-onnx          # 见下方坑 1
python export_onnx.py
```

### 路径 B：`export_onnx_local.py`（完全离线，**2026-11-05 实际走通的是这条**）

模型权重已经在本地 HF 缓存里时，不需要再联网。先把缓存里散落两处的文件拼成一个完整目录：

```bash
# 从 $HF_HOME/hub/models--IDEA-CCNL--Erlangshen-Roberta-110M-Sentiment/snapshots/<rev>/
# 把 config.json、vocab.txt、model.safetensors 拷进同一个目录
python export_onnx_local.py "..\models\_src"
```

为什么需要这条路径：optimum 导出会请求 hub 的 `/api/models/.../tree` API，
hf-mirror 对这条 API 限流 10000 次 / 5 分钟，实测撞 429 直接失败 ——
而权重其实早就下载好了，导出本身根本不需要联网。

## 输出

- `ml/models/sentiment.onnx`（int8 量化，约 99 MB）
- `ml/models/tokenizer/`（tokenizer 文件）

产物全部在 gitignore 的 `ml/models/` 里，不进 Git。

## 精度自检（做完导出必须跑）

```bash
python eval_quantization.py ../../data/comments.csv 200
```

输出 FP32 与 int8 的 Accuracy / macro-F1 / 一致率 / 体积 / 耗时对比。
**没跑出这组数字，论文里不许写"量化无损"。**

## 踩过的坑（换机器复现时按顺序排查）

1. **`No module named 'optimum.onnxruntime'`**
   optimum 2.3.0 已把 ONNX 后端拆成独立包，必须另装 `optimum-onnx`。

2. **hf-mirror 429 Too Many Requests**
   走路径 B 离线导出。

3. **`No module named 'onnxscript'`**
   torch 2.15 的新导出器依赖它，`pip install onnxscript`。

4. **`UnicodeEncodeError: 'gbk' codec can't encode character '\u2705'`**
   torch 导出器会往 stdout 打 ✅，zh-CN Windows 控制台是 GBK 编不了。
   设 `PYTHONIOENCODING=utf-8`（或 `PYTHONUTF8=1`）再跑。

5. **`pip` 读 requirements.txt 报 `UnicodeDecodeError: 'gbk' codec`**
   pip 用系统 locale 编码读 requirements 文件，文件里有 UTF-8 中文注释就炸。
   **requirements.txt 必须保持纯 ASCII**，中文说明写在本 README 里。

6. **量化时 `ShapeInferenceError: Inferred shape and existing shape differ (768) vs (2)`**
   torch 2.15 把 767 条中间张量的末维错标成 num_labels=2（实际是 hidden=768）。
   `export_onnx_local.py` 在量化前会清掉这些过期标注，见 `_drop_stale_intermediate_shapes`。

7. **FP32 模型只有 1.4 MB**
   不是导出失败 —— 大模型权重存在同目录的 `.onnx.data` 外部数据文件里（实测 409 MB）。
   量化前必须先 `onnx.load(..., load_external_data=True)` 合并成自包含文件。

## 已知风险

`transformers` 5.x 可能破坏 `optimum` 导出。若报错，固定 `transformers` 到 4.x：
```bash
pip install "transformers<5" optimum onnxruntime
```
