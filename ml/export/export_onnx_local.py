#!/usr/bin/env python3
"""
从本地已下载的模型目录导出 ONNX（离线回退路径）。

为什么需要这个脚本：
    export_onnx.py 走 optimum 的 HuggingFace 下载路径，会请求 hub 的
    /api/models/.../tree API。hf-mirror 对这条 API 有严格限流
    （10000 次 / 5 分钟，实测会撞 429），一旦撞上导出就整个失败。
    但模型权重早就下载到本地缓存了 —— 导出根本不需要再联网。

    所以这里给出一条完全离线的路径：从本地目录直接加载模型并导出 ONNX。

用法：
    python export_onnx_local.py <本地模型目录>

本地模型目录至少要含：config.json、vocab.txt、model.safetensors
（从 $HF_HOME/hub/models--IDEA-CCNL--Erlangshen-Roberta-110M-Sentiment/snapshots/<rev>/ 拼起来）

输出与 export_onnx.py 一致：ml/models/sentiment.onnx + ml/models/tokenizer/
"""

import sys
from pathlib import Path

OUTPUT_DIR = Path(__file__).parent.parent / "models"


def _drop_stale_intermediate_shapes(model):
    """
    清掉中间张量上的形状标注，让下游自己重新推断。

    torch 2.15 的导出器会把一批 val_* 中间张量的最后一维错标成 num_labels（=2），
    而它们实际是 hidden_size（=768）。onnxruntime 量化前的 shape inference 遇到
    这种"推断值与标注值矛盾"会直接抛 InferenceError，量化整个失败。

    只清中间张量（value_info），保留 graph.input / graph.output 的形状 ——
    那两个是接口契约，不能动。
    """
    keep = {i.name for i in model.graph.input} | {o.name for o in model.graph.output}
    stale = [v for v in model.graph.value_info if v.name not in keep]
    for v in stale:
        model.graph.value_info.remove(v)
    return len(stale)


def main():
    if len(sys.argv) < 2:
        print("用法: python export_onnx_local.py <本地模型目录>", file=sys.stderr)
        sys.exit(1)

    src = Path(sys.argv[1]).resolve()
    if not src.is_dir():
        print(f"目录不存在: {src}", file=sys.stderr)
        sys.exit(1)

    for required in ("config.json", "vocab.txt"):
        if not (src / required).exists():
            print(f"缺少必需文件: {src / required}", file=sys.stderr)
            sys.exit(1)
    if not (src / "model.safetensors").exists() and not (src / "pytorch_model.bin").exists():
        print(f"缺少模型权重（model.safetensors 或 pytorch_model.bin）: {src}", file=sys.stderr)
        sys.exit(1)

    import torch
    from transformers import AutoTokenizer, AutoModelForSequenceClassification

    print(f"[1/4] 从本地目录加载模型 {src} ...")
    tokenizer = AutoTokenizer.from_pretrained(str(src), local_files_only=True)
    model = AutoModelForSequenceClassification.from_pretrained(str(src), local_files_only=True)
    model.eval()

    print(f"[2/4] 导出 FP32 ONNX ...")
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    fp32_path = OUTPUT_DIR / "sentiment_fp32.onnx"

    # 固定的 dummy 输入：batch=1, seq=32（覆盖大多数短评；动态轴在下面声明）
    dummy = tokenizer(
        "这部电影的剧情紧凑，演技在线，强烈推荐",
        return_tensors="pt",
        padding="max_length",
        truncation=True,
        max_length=32,
    )

    input_names = ["input_ids", "attention_mask"]
    output_names = ["logits"]
    dynamic_axes = {
        "input_ids": {0: "batch", 1: "sequence"},
        "attention_mask": {0: "batch", 1: "sequence"},
        "logits": {0: "batch"},
    }

    args = (dummy["input_ids"], dummy["attention_mask"])
    # 该模型是 Roberta 架构，token_type_ids 通常不存在；若存在则一并导出
    if "token_type_ids" in dummy:
        args = args + (dummy["token_type_ids"],)
        input_names.insert(2, "token_type_ids")
        dynamic_axes["token_type_ids"] = {0: "batch", 1: "sequence"}

    with torch.no_grad():
        torch.onnx.export(
            model,
            args,
            str(fp32_path),
            input_names=input_names,
            output_names=output_names,
            dynamic_axes=dynamic_axes,
            # torch 2.15 的新导出器最低只实现到 opset 18。写 14 会被自动抬到 18
            # 并在转换时告警，所以这里显式写 18，避免"声明与实际不符"。
            opset_version=18,
            do_constant_folding=True,
        )
    total = sum(f.stat().st_size for f in OUTPUT_DIR.glob("sentiment_fp32.onnx*"))
    print(f"  FP32 ONNX: {fp32_path} ({total / 1024 / 1024:.1f} MB 含外部数据)")

    print(f"[3/4] int8 动态量化 ...")
    from onnxruntime.quantization import quantize_dynamic, QuantType

    int8_path = OUTPUT_DIR / "sentiment.onnx"
    # 大模型权重是外部数据（.onnx.data），量化前必须先合并成自包含文件，
    # 否则 onnxruntime 的 shape inference 会读不到权重而报 InferenceError。
    import onnx

    merged_path = OUTPUT_DIR / "sentiment_fp32_merged.onnx"
    print("  合并外部数据 ...")
    onnx_model = onnx.load(str(fp32_path), load_external_data=True)

    # torch 2.15 新导出器会把一批中间张量（val_*）的最后一维错标成 num_labels=2，
    # 而实际是 hidden=768。onnxruntime 量化前的 shape inference 会因
    # "Inferred shape and existing shape differ in dimension 0: (768) vs (2)" 直接失败。
    # 这些 value_info 只是给下游看的缓存，量化本身不依赖，所以直接清掉，
    # 让 onnxruntime 自己按算子重新推断 —— 比手改数字安全。
    dropped = _drop_stale_intermediate_shapes(onnx_model)
    print(f"  清除 {dropped} 条错误中间形状标注")
    onnx.save(onnx_model, str(merged_path), save_as_external_data=False)

    quantize_dynamic(str(merged_path), str(int8_path), weight_type=QuantType.QInt8)
    size_mb = int8_path.stat().st_size / 1024 / 1024
    print(f"  int8 量化完成: {int8_path} ({size_mb:.1f} MB)")

    print(f"[4/4] 保存 tokenizer ...")
    tokenizer.save_pretrained(str(OUTPUT_DIR / "tokenizer"))

    # 立刻自检：量化后的模型能不能跑通、标签对不对
    print("[自检] 用量化模型推理一条明确正面的影评 ...")
    import onnxruntime as ort
    import numpy as np

    sess = ort.InferenceSession(str(int8_path), providers=["CPUExecutionProvider"])
    enc = tokenizer("这部电影太好看了，强烈推荐", return_tensors="np", padding="max_length",
                    truncation=True, max_length=32)
    feeds = {"input_ids": enc["input_ids"].astype(np.int64),
             "attention_mask": enc["attention_mask"].astype(np.int64)}
    if "token_type_ids" in [i.name for i in sess.get_inputs()]:
        feeds["token_type_ids"] = enc.get(
            "token_type_ids", np.zeros_like(enc["input_ids"])).astype(np.int64)
    logits = sess.run(None, feeds)[0][0]
    exp = np.exp(logits - logits.max())
    probs = exp / exp.sum()
    print(f"  logits={logits}, probs={probs}")
    print(f"  id2label={model.config.id2label}")
    print("  → 正面样本应判为正面；若相反，说明标签顺序需要调整")

    print("\n✅ 导出完成")


if __name__ == "__main__":
    main()
