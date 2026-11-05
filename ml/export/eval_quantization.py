#!/usr/bin/env python3
"""
L2 量化精度自检（工单 04 要求）。

回答一个问题：int8 量化掉了多少精度？
在真实影评上跑 FP32 与 int8 两个模型，逐条对比，给出：
  - Accuracy（金标准 = 真实星级映射：4-5 星正面 / 3 星中性 / 1-2 星负面）
  - 两个模型的一致率（量化前后判定变化的比例）
  - 平均耗时（论文性能数字）

注意：这个脚本只做**二分类**对比（模型的输出就是正/负概率）。
三分类由 Java 侧的 ThreeClassDeriver(θ) 完成，不在本脚本范围内 ——
否则就变成"两套推导口径"，正是本 spec 要避免的。

用法：
    python eval_quantization.py [影评CSV路径] [样本数]
"""

import csv
import sys
import time
from pathlib import Path

import numpy as np

ROOT = Path(__file__).parent.parent
MODELS = ROOT / "models"

MAX_LEN = 128


def load_samples(csv_path: Path, limit: int):
    """
    从 comments.csv 读影评 + 真实星级，并做**分层抽样**。

    为什么必须分层：数据集正面占 84.4%，直接取前 N 条会得到
    586 正面 / 14 负面 这种极端失衡样本。这时候 Accuracy 毫无意义
    （全猜正面就 97%），量化前后差几个点完全是噪声。

    所以按正负各取一半，让 Accuracy 对两类都敏感。
    """
    pos_texts, pos_labels = [], []
    neg_texts, neg_labels = [], []
    half = max(1, limit // 2)

    with csv_path.open(encoding="utf-8") as f:
        # 格式: movieId,text,author,publishTime,likeCount,rating
        reader = csv.reader(f)
        next(reader, None)   # 表头
        for row in reader:
            if len(row) < 6:
                continue
            text = row[1].strip()
            rating = row[-1].strip()
            if not text or not rating.isdigit():
                continue
            r = int(rating)
            if r not in (1, 2, 3, 4, 5):
                continue
            # 金标准二分类：>=4 正面，<=2 负面。
            # 3 星（中性）在二分类里没有对应类，直接跳过 —— 硬塞进任何一边
            # 都会人为抬高或压低准确率。
            if r >= 4 and len(pos_texts) < half:
                pos_texts.append(text)
                pos_labels.append(1)
            elif r <= 2 and len(neg_texts) < half:
                neg_texts.append(text)
                neg_labels.append(0)
            if len(pos_texts) >= half and len(neg_texts) >= half:
                break

    # 交错排列，避免前一半全正、后一半全负（影响任何缓存效应）
    texts, labels = [], []
    for i in range(max(len(pos_texts), len(neg_texts))):
        if i < len(pos_texts):
            texts.append(pos_texts[i])
            labels.append(pos_labels[i])
        if i < len(neg_texts):
            texts.append(neg_texts[i])
            labels.append(neg_labels[i])
    return texts, labels


def run_model(session, tokenizer, texts):
    """批量推理，返回 (预测列表, 概率列表, 总耗时ms)。"""
    input_names = [i.name for i in session.get_inputs()]
    preds, probs = [], []
    start = time.perf_counter()

    for text in texts:
        enc = tokenizer(text, return_tensors="np", padding="max_length",
                        truncation=True, max_length=MAX_LEN)
        feeds = {
            "input_ids": enc["input_ids"].astype(np.int64),
            "attention_mask": enc["attention_mask"].astype(np.int64),
        }
        if "token_type_ids" in input_names:
            feeds["token_type_ids"] = enc.get(
                "token_type_ids", np.zeros_like(enc["input_ids"])).astype(np.int64)

        logits = session.run(None, feeds)[0][0]
        exp = np.exp(logits - logits.max())
        p = exp / exp.sum()
        preds.append(int(np.argmax(p)))
        probs.append(float(p[1]))    # 正面概率

    elapsed_ms = (time.perf_counter() - start) * 1000
    return preds, probs, elapsed_ms


def binary_metrics(preds, labels):
    """
    二分类指标：Accuracy + macro-F1 + 各类 P/R。

    必须给 F1：数据集正面占 84.4%，只看 Accuracy 会被"全猜正面"碾压式误导
    （全猜正面 Accuracy = 84.4%，比很多真模型还高）。
    """
    tp = sum(1 for p, y in zip(preds, labels) if p == 1 and y == 1)
    tn = sum(1 for p, y in zip(preds, labels) if p == 0 and y == 0)
    fp = sum(1 for p, y in zip(preds, labels) if p == 1 and y == 0)
    fn = sum(1 for p, y in zip(preds, labels) if p == 0 and y == 1)

    def f1(prec, rec):
        return 0.0 if prec + rec == 0 else 2 * prec * rec / (prec + rec)

    pos_prec = tp / (tp + fp) if tp + fp else 0.0
    pos_rec = tp / (tp + fn) if tp + fn else 0.0
    neg_prec = tn / (tn + fn) if tn + fn else 0.0
    neg_rec = tn / (tn + fp) if tn + fp else 0.0
    pos_f1 = f1(pos_prec, pos_rec)
    neg_f1 = f1(neg_prec, neg_rec)
    acc = (tp + tn) / len(labels)
    return {
        "acc": acc,
        "macro_f1": (pos_f1 + neg_f1) / 2,
        "pos_prec": pos_prec, "pos_rec": pos_rec,
        "neg_prec": neg_prec, "neg_rec": neg_rec,
    }


def main():
    csv_path = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT.parent / "data" / "comments.csv"
    limit = int(sys.argv[2]) if len(sys.argv) > 2 else 500

    if not csv_path.exists():
        print(f"影评文件不存在: {csv_path}", file=sys.stderr)
        sys.exit(1)

    import onnxruntime as ort
    from transformers import AutoTokenizer

    tokenizer = AutoTokenizer.from_pretrained(str(MODELS / "tokenizer"), local_files_only=True)
    texts, labels = load_samples(csv_path, limit)
    print(f"评测样本: {len(texts)} 条（正面 {sum(labels)} / 负面 {len(labels) - sum(labels)}）")

    results = {}
    for name, path in (("FP32", MODELS / "sentiment_fp32_merged.onnx"),
                       ("int8", MODELS / "sentiment.onnx")):
        if not path.exists():
            print(f"跳过 {name}：文件不存在 {path}", file=sys.stderr)
            continue
        session = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
        preds, probs, elapsed = run_model(session, tokenizer, texts)
        m = binary_metrics(preds, labels)
        results[name] = {"preds": preds, "probs": probs, "m": m,
                         "elapsed": elapsed, "size": path.stat().st_size}
        print(f"\n[{name}]")
        print(f"  Accuracy  = {m['acc']:.4f}")
        print(f"  macro-F1  = {m['macro_f1']:.4f}")
        print(f"  正面 P/R  = {m['pos_prec']:.3f} / {m['pos_rec']:.3f}")
        print(f"  负面 P/R  = {m['neg_prec']:.3f} / {m['neg_rec']:.3f}")
        print(f"  平均耗时  = {elapsed / len(texts):.2f} ms/条")
        print(f"  模型大小  = {path.stat().st_size / 1024 / 1024:.1f} MB")

    if "FP32" in results and "int8" in results:
        a, b = results["FP32"], results["int8"]
        agree = sum(1 for x, y in zip(a["preds"], b["preds"]) if x == y)
        print("\n" + "=" * 64)
        print("量化前后对比")
        print("=" * 64)
        print(f"  一致率        : {agree / len(labels):.4f}（{agree}/{len(labels)} 条判定相同）")
        print(f"  Accuracy      : {a['m']['acc']:.4f} → {b['m']['acc']:.4f} "
              f"（{(b['m']['acc'] - a['m']['acc']) * 100:+.2f} pt）")
        print(f"  macro-F1      : {a['m']['macro_f1']:.4f} → {b['m']['macro_f1']:.4f} "
              f"（{(b['m']['macro_f1'] - a['m']['macro_f1']) * 100:+.2f} pt）")
        print(f"  体积          : {a['size'] / 1024 / 1024:.0f} MB → "
              f"{b['size'] / 1024 / 1024:.0f} MB（{a['size'] / b['size']:.1f}×）")
        print(f"  速度          : {a['elapsed'] / len(texts):.2f} → "
              f"{b['elapsed'] / len(texts):.2f} ms/条")
        print("=" * 64)
        print("\n注意：这是**二分类**（正/负）指标，不是三分类，也不是方面级。")
        print("数据集原始分布正面占 84.4%，论文必须把 Accuracy 与 macro-F1 并列报，")
        print("否则'全猜正面'就能拿到 84.4% 的 Accuracy，看起来比真模型还强。")


if __name__ == "__main__":
    main()
