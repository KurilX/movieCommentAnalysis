#!/usr/bin/env python3
"""
生成待标注模板 data/annotations/annotation-template.csv。

为什么要有这个脚本，而不是手工挑 300 条：

1. **可复现**。论文里的标注集必须能被人按同样规则重建。固定随机种子 + 分层抽样，
   换机器、换时间都生成同一份。
2. **分层是必须的**。原始分布负面只占 2.0%（81 条），随机抽 300 条只拿到 6 条负面，
   per-aspect 的负面指标就没有意义了。
3. **要能排除评测集**。eval-set.csv 已用掉 240 条（其中负面 60 条），
   若不复用同一批样本，两套实验会交叉污染——尤其负面池只剩 21 条。

用法：
    python data/scripts/build_annotation_set.py
    python data/scripts/build_annotation_set.py --exclude-eval-set   # 与评测集不重叠（推荐）
    python data/scripts/build_annotation_set.py --total 20 --out data/annotations/pilot.csv
"""

import argparse
import csv
import random
import sys
from pathlib import Path


def find_root(start: Path) -> Path:
    for p in [start, *start.parents]:
        if (p / "data" / "comments.csv").exists():
            return p
    raise SystemExit(f"找不到 data/comments.csv，起始目录: {start}")


ROOT = find_root(Path(__file__).resolve().parent)
SRC = ROOT / "data" / "comments.csv"
EVAL_SET = ROOT / "data" / "annotations" / "eval-set.csv"
DEFAULT_OUT = ROOT / "data" / "annotations" / "annotation-template.csv"

SEED = 20261110

# 六维方面：列名 → 中文名（中文名只用于文档与日志，CSV 用英文列名）
ASPECTS = {
    "plot": "剧情",
    "acting": "演技",
    "visual": "画面特效",
    "music": "配乐音效",
    "pace": "节奏",
    "dialogue": "台词",
}


def rating_to_polarity(rating: int):
    if rating >= 4:
        return "POSITIVE"
    if rating == 3:
        return "NEUTRAL"
    if 1 <= rating <= 2:
        return "NEGATIVE"
    return None


def load_pool():
    """读原始影评，按类别分桶。"""
    buckets = {"POSITIVE": [], "NEUTRAL": [], "NEGATIVE": []}
    with SRC.open(encoding="utf-8") as f:
        reader = csv.reader(f)
        next(reader, None)   # 表头：movieId,text,author,publishTime,likeCount,rating
        for row in reader:
            if len(row) < 6:
                continue
            text = row[1].strip()
            rating = row[-1].strip()
            if not text or not rating.isdigit():
                continue
            pol = rating_to_polarity(int(rating))
            if pol is None:
                continue
            buckets[pol].append({"text": text, "rating": int(rating),
                                 "movie_id": row[0].strip()})
    return buckets


def load_used_texts():
    """eval-set.csv 里已经用掉的文本，用于排除重叠。"""
    if not EVAL_SET.exists():
        return set()
    used = set()
    with EVAL_SET.open(encoding="utf-8") as f:
        reader = csv.reader(f)
        next(reader, None)
        for row in reader:
            if len(row) >= 2:
                used.add(row[1].strip())
    return used


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--total", type=int, default=300, help="总条数，默认 300")
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    ap.add_argument("--exclude-eval-set", action="store_true",
                    help="排除 eval-set.csv 已用的样本，避免两套实验重叠（推荐）")
    ap.add_argument("--seed", type=int, default=SEED)
    args = ap.parse_args()

    buckets = load_pool()
    used = load_used_texts() if args.exclude_eval_set else set()
    if args.exclude_eval_set:
        for pol in buckets:
            before = len(buckets[pol])
            buckets[pol] = [x for x in buckets[pol] if x["text"] not in used]
            print(f"  {pol}: 排除评测集样本后 {before} → {len(buckets[pol])} 条")

    # 分层配额：按经验比例分配，负面尽可能多占
    # 300 条时：正 120 / 中 100 / 负 80
    ratio = {"POSITIVE": 0.40, "NEUTRAL": 0.3333, "NEGATIVE": 0.2667}
    quota = {pol: max(1, round(args.total * r)) for pol, r in ratio.items()}

    # 配额不足时（负面池太小），把缺口匀给正面/中性，而不是虚报样本量
    shortfalls = {}
    for pol in quota:
        if quota[pol] > len(buckets[pol]):
            shortfalls[pol] = quota[pol] - len(buckets[pol])
            quota[pol] = len(buckets[pol])

    if shortfalls:
        print()
        print("⚠️ 以下类别样本不足，已按实际可用数量取用：")
        for pol, lack in shortfalls.items():
            print(f"   {pol} 缺 {lack} 条（池中仅 {len(buckets[pol])} 条）")
        print("   论文里必须说明：该类样本量受限于原始数据，指标置信区间较宽。")

    rng = random.Random(args.seed)
    picked = []
    for pol, n in quota.items():
        pool = buckets[pol]
        if not pool:
            continue
        take = min(n, len(pool))
        for item in rng.sample(pool, take):
            picked.append((pol, item))

    rng.shuffle(picked)   # 打散类间顺序，避免连续标同类造成注意力偏差

    rows = []
    for i, (pol, item) in enumerate(picked, 1):
        row = {
            "id": f"ann-{i:04d}",
            "text": item["text"],
            # 星级只作参考，**不作为金标准**——标注者的判断才是金标准
            "rating_hint": item["rating"],
            "doc_polarity": "",
        }
        for col in ASPECTS:
            row[col] = ""
        row["implicit_aspects"] = ""
        row["notes"] = ""
        rows.append(row)

    args.out.parent.mkdir(parents=True, exist_ok=True)
    fieldnames = (["id", "text", "rating_hint", "doc_polarity"]
                  + list(ASPECTS.keys()) + ["implicit_aspects", "notes"])
    # 手写 CSV 而不是用 csv.writer：text 列无条件加引号，
    # 让格式与内容无关（评论里有没有半角逗号都不影响解析）。
    with args.out.open("w", encoding="utf-8", newline="\n") as f:
        f.write(",".join(fieldnames) + "\n")
        for row in rows:
            escaped = row["text"].replace('"', '""')
            parts = [row["id"], f'"{escaped}"', str(row["rating_hint"]),
                     row["doc_polarity"]]
            parts += [row[c] for c in ASPECTS]
            parts += [row["implicit_aspects"], row["notes"]]
            f.write(",".join(parts) + "\n")

    print()
    print(f"已生成 {args.out}")
    print(f"  总数 {len(rows)} 条，随机种子 {args.seed}")
    print(f"  排除评测集样本: {'是' if args.exclude_eval_set else '否'}")
    print()
    print("  类别分布（按星级预分，仅用于均衡抽样，不是金标准）：")
    counts = {}
    for pol, _ in picked:
        counts[pol] = counts.get(pol, 0) + 1
    for pol in ("POSITIVE", "NEUTRAL", "NEGATIVE"):
        print(f"    {pol:9s}: {counts.get(pol, 0):3d} 条")
    print()
    print("下一步：")
    print("  1. 先试标 20 条（--total 20）检查规范是否够用")
    print("  2. 正式标注时把结果填进 doc_polarity / 六个方面列")
    print("  3. 完成后运行 validate_annotations.py 校验格式与统计 kappa")


if __name__ == "__main__":
    main()
