#!/usr/bin/env python3
"""
从 data/comments.csv 生成评测集（data/annotations/eval-set.csv）。

为什么要单独生成、而不是运行时从 comments.csv 直接抽：

1. **可复现**。论文里的数字必须能被人重跑出同样的结果。
   随机抽样每次结果不同，等于每跑一次就换一个结论。
   这里用固定随机种子，生成一份确定性的文件，之后评测只读它。

2. **分层抽样是必须的，不是"更精细"**。
   原始分布：正面 3376 (84.4%) / 中性 543 (13.6%) / 负面 81 (2.0%)。
   随机抽 300 条，负面只有约 6 条 —— 宏平均 F1 会被一两句话左右，
   而宏平均 F1 恰恰是三分类评测最该看的指标（Accuracy 会被"全猜正面"碾压误导）。

3. **金标准的来历要说清楚**。
   金标准是豆瓣真实星级映射：4-5 星=正面、3 星=中性、1-2 星=负面。
   这是数据集里唯一的真实标签，但它**不等于**人工情感标注 ——
   星级里混着"打 1 星是因为讨厌演员"这类与文本情感无关的情况。
   这一点必须写进论文局限，不能假装它是 gold。

输出格式与 TestSetLoader 期望一致：id,text,polarity,source
"""

import csv
import random
import sys
from pathlib import Path

# 定位仓库根：脚本在 <root>/data/scripts/ 下，向上两级是 <root>/data … 再向上一级才是根。
# 用一个"往上找 data/comments.csv"的循环代替固定的 parent 层数 ——
# 前者在脚本被移动或从别处调用时都不容易错，后者错一次就是 data/data/comments.csv。
def find_root(start: Path) -> Path:
    for p in [start, *start.parents]:
        if (p / "data" / "comments.csv").exists():
            return p
    raise SystemExit(f"找不到 data/comments.csv，起始目录: {start}")


ROOT = find_root(Path(__file__).resolve().parent)
SRC = ROOT / "data" / "comments.csv"
OUT = ROOT / "data" / "annotations" / "eval-set.csv"

# 固定种子：换机器、换时间都必须生成同一份评测集
SEED = 20261106

# 每类抽多少条。负面总共只有 81 条，抽 60 条已接近全部，
# 再抽就是在硬凑同一个样本池，对统计没有帮助反而虚报样本量。
PER_CLASS = {
    "POSITIVE": 120,
    "NEUTRAL": 60,
    "NEGATIVE": 60,
}


def rating_to_polarity(rating: int):
    if rating >= 4:
        return "POSITIVE"
    if rating == 3:
        return "NEUTRAL"
    if 1 <= rating <= 2:
        return "NEGATIVE"
    return None


def main():
    if not SRC.exists():
        print(f"源数据不存在: {SRC}", file=sys.stderr)
        sys.exit(1)

    buckets = {k: [] for k in PER_CLASS}

    with SRC.open(encoding="utf-8") as f:
        reader = csv.reader(f)
        next(reader, None)   # 表头
        for row in reader:
            if len(row) < 6:
                continue
            text = row[1].strip()
            rating = row[-1].strip()
            if not text or not rating.isdigit():
                continue
            pol = rating_to_polarity(int(rating))
            if pol is None or pol not in buckets:
                continue
            # 太短的评论（"好""难看"）对评测没什么区分度，
            # 但也不能全丢——短评恰恰是 L0 规则引擎最容易翻车的地方。
            # 这里只去掉空串，保留短评并如实记录。
            buckets[pol].append(text)

    rng = random.Random(SEED)
    rows = []
    for pol, n in PER_CLASS.items():
        pool = buckets[pol]
        take = min(n, len(pool))
        picked = rng.sample(pool, take)
        for i, text in enumerate(picked):
            rows.append((f"{pol[:3].lower()}-{i:03d}", text, pol, "douban-rating"))

    # 打散类间顺序：评测时若按类连续跑，任何缓存效应都会被放大成偏差
    rng.shuffle(rows)

    OUT.parent.mkdir(parents=True, exist_ok=True)
    # utf-8-sig：Excel 打开不乱码；TestSetLoader 读的是 UTF-8，BOM 会被当成 id 首字符，
    # 所以这里用不带 BOM 的 utf-8，宁可 Excel 乱码也不要污染 id。
    #
    # 为什么手写而不用 csv.writer：csv.writer 的默认 QUOTE_MINIMAL 只在"该字段含
    # 分隔符/引号/换行"时才加引号，于是输出格式**依赖内容** ——
    # 评论里有没有半角逗号，产出的行结构就不一样。曾经因此埋了 11 条歧义行：
    # 正文含逗号却没加引号，解析方只能猜，猜错就静默丢样。
    # 这里对 text 列**无条件加引号**，让格式与内容无关，解析方永远不用猜。
    with OUT.open("w", encoding="utf-8", newline="\n") as f:
        f.write("id,text,polarity,source\n")
        for sid, text, pol, src in rows:
            escaped = text.replace('"', '""')
            f.write(f'{sid},"{escaped}",{pol},{src}\n')

    print(f"已生成 {OUT}")
    print(f"  总数 {len(rows)} 条，随机种子 {SEED}")
    for pol in PER_CLASS:
        actual = sum(1 for r in rows if r[2] == pol)
        print(f"  {pol:9s}: {actual:3d} 条（池中可用 {len(buckets[pol])} 条）")
    print()
    print("⚠️ 金标准来自豆瓣星级映射，不是人工情感标注。")
    print("   星级里混有与文本情感无关的情况（如因厌恶演员打 1 星），")
    print("   论文必须把这一点写进局限，不能当作 gold standard。")


if __name__ == "__main__":
    main()
