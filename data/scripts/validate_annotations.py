#!/usr/bin/env python3
"""
标注结果校验与一致性分析。

做四件事：
1. **格式校验**：标签是否合法、隐式方面是否在范围内、UNSURE/SKIP 是否写了原因
2. **覆盖率统计**：各取值分布、UNSURE/SKIP 占比（超过 10% 说明规范需要细化）
3. **一致性**：两份标注（interval 重标，或两人标注）的 Cohen's κ，逐维度 + 整体
4. **分歧定位**：把分歧条目列出来，方便回头改规范

用法：
    # 校验单份
    python data/scripts/validate_annotations.py data/annotations/annotation-a.csv

    # 两份一致性（自一致性 / 双标注）
    python data/scripts/validate_annotations.py a.csv --compare b.csv

设计说明：
- κ 用**未加权 Cohen's κ**，因为标签是名义变量（POSITIVE/NEUTRAL/NEGATIVE 无序）。
  不要用加权 κ —— 那是在假定"正面与中性比正面与负面更接近"，本任务没这个前提。
- UNSURE/SKIP 从 κ 计算中排除，但**单独统计条数并打印**。
  把它们算进去会让 κ 虚高（两边都填 UNSURE 就算一致，这是假的）。
"""

import argparse
import csv
import sys
from collections import Counter, defaultdict
from pathlib import Path

DOC_LABELS = {"POSITIVE", "NEUTRAL", "NEGATIVE", "UNSURE", "SKIP"}
ASPECT_LABELS = {"POSITIVE", "NEUTRAL", "NEGATIVE", "UNMENTIONED"}
ASPECT_COLS = ["plot", "acting", "visual", "music", "pace", "dialogue"]
ASPECT_CN = {
    "plot": "剧情", "acting": "演技", "visual": "画面特效",
    "music": "配乐音效", "pace": "节奏", "dialogue": "台词",
}
REQUIRED_COLS = ["id", "text", "doc_polarity"] + ASPECT_COLS + ["implicit_aspects"]
UNSURE_SKIP_WARN_RATIO = 0.10


def read_csv(path: Path):
    if not path.exists():
        raise SystemExit(f"文件不存在: {path}")
    with path.open(encoding="utf-8-sig") as f:
        return list(csv.DictReader(f))


def is_filled(v):
    return v is not None and v.strip() != ""


def validate(rows, path):
    errors = []
    warnings = []
    filled = 0

    for i, row in enumerate(rows, start=2):   # 2 = 第一行数据（1 是表头）
        rid = row.get("id", f"<第{i}行>")

        if not is_filled(row.get("doc_polarity")):
            # 没填的行不算错，只是还没标——但要能区分"没标"和"标错"
            continue
        filled += 1

        doc = row["doc_polarity"].strip()
        if doc not in DOC_LABELS:
            errors.append(f"{rid}: doc_polarity='{doc}' 不是合法值 {sorted(DOC_LABELS)}")

        for col in ASPECT_COLS:
            v = (row.get(col) or "").strip()
            if v == "":
                errors.append(f"{rid}: {col}({ASPECT_CN[col]}) 未填 "
                              f"（应填 UNMENTIONED 或三分类之一）")
            elif v not in ASPECT_LABELS:
                errors.append(f"{rid}: {col}='{v}' 不是合法值 {sorted(ASPECT_LABELS)}")

        # 隐式方面列：必须是合法的列名集合
        imp = (row.get("implicit_aspects") or "").strip()
        if imp:
            parts = [p.strip() for p in imp.replace("，", ",").split(",") if p.strip()]
            for p in parts:
                if p not in ASPECT_COLS:
                    errors.append(f"{rid}: implicit_aspects 含未知列名 '{p}'，"
                                  f"应为 {ASPECT_COLS} 之一")
                else:
                    # 标了隐式，该维度就不该是 UNMENTIONED —— 两者矛盾
                    v = (row.get(p) or "").strip()
                    if v == "UNMENTIONED":
                        errors.append(f"{rid}: implicit_aspects 含 '{p}'，"
                                      f"但 {p} 标的是 UNMENTIONED（矛盾）")

        # UNSURE / SKIP 必须写原因
        if doc in ("UNSURE", "SKIP") and not is_filled(row.get("notes")):
            errors.append(f"{rid}: doc_polarity={doc} 但 notes 为空（必须写原因）")

    # UNSURE/SKIP 比例
    if filled:
        counts = Counter(r["doc_polarity"].strip() for r in rows if is_filled(r.get("doc_polarity")))
        bad = counts.get("UNSURE", 0) + counts.get("SKIP", 0)
        ratio = bad / filled
        if ratio > UNSURE_SKIP_WARN_RATIO:
            warnings.append(
                f"UNSURE+SKIP 占 {ratio:.1%}（{bad}/{filled}），超过 "
                f"{UNSURE_SKIP_WARN_RATIO:.0%} 阈值 —— 说明规范对这类样本覆盖不足，"
                f"应补充第四节速查表后重新试标，而不是照标下去。")

    return filled, errors, warnings, rows


def cohen_kappa(pairs):
    """
    Cohen's κ = (Po - Pe) / (1 - Pe)

    Po = 观察一致率；Pe = 随机一致率（按各自边际分布算）。
    κ=1 完全一致；κ=0 与随机无异；κ<0 比随机还差。
    """
    n = len(pairs)
    if n == 0:
        return None
    agree = sum(1 for a, b in pairs if a == b)
    po = agree / n
    ca = Counter(a for a, _ in pairs)
    cb = Counter(b for _, b in pairs)
    pe = sum((ca[k] / n) * (cb[k] / n) for k in set(ca) | set(cb))
    if pe == 1.0:
        return 1.0     # 两边都只用一个标签，完全一致
    return (po - pe) / (1 - pe)


def kappa_level(k):
    if k is None:
        return "无法计算"
    if k > 0.8:
        return "优秀"
    if k >= 0.6:
        return "中等"
    return "不合格（按规范必须改标注规范，不要照报数字）"


def compare(rows_a, rows_b):
    by_id_b = {r["id"]: r for r in rows_b}
    common = [r for r in rows_a if r["id"] in by_id_b]

    print(f"两份标注可比条目: {len(common)}")
    if not common:
        print("⚠️ 没有 id 重合，无法比较")
        return

    # 文档级
    doc_pairs = []
    for r in common:
        a = (r.get("doc_polarity") or "").strip()
        b = (by_id_b[r["id"]].get("doc_polarity") or "").strip()
        # UNSURE/SKIP 排除，否则"两边都说 UNSURE"会假装一致
        if a in ("UNSURE", "SKIP") or b in ("UNSURE", "SKIP"):
            continue
        if a and b:
            doc_pairs.append((a, b))

    k_doc = cohen_kappa(doc_pairs)
    print()
    print(f"文档级三分类  κ = {k_doc:.4f}" if k_doc is not None else "文档级  κ 无法计算",
          f" —— {kappa_level(k_doc)}" if k_doc is not None else "")

    # 各方面分别算 κ（决策记录 §9.8 明确要求 per-aspect，不能只报 micro）
    print()
    print("各方面 κ（per-aspect，§9.8 要求不能只报 micro）:")
    for col in ASPECT_COLS:
        pairs = []
        for r in common:
            a = (r.get(col) or "").strip()
            b = (by_id_b[r["id"]].get(col) or "").strip()
            if a and b:
                pairs.append((a, b))
        k = cohen_kappa(pairs)
        same = sum(1 for a, b in pairs if a == b)
        ratio = same / len(pairs) if pairs else 0
        print(f"  {ASPECT_CN[col]:6s}({col:9s})  n={len(pairs):3d}  "
              f"一致率={ratio:.3f}  κ=" + (f"{k:.4f}  {kappa_level(k)}" if k is not None else "N/A"))

    # 分歧条目
    print()
    print("分歧条目（用于回头细化规范）:")
    shown = 0
    for r in common:
        a = (r.get("doc_polarity") or "").strip()
        b = (by_id_b[r["id"]].get("doc_polarity") or "").strip()
        if a and b and a != b:
            print(f"  {r['id']}  文档级: {a} vs {b}")
            print(f"      «{r.get('text','')[:60]}»")
            shown += 1
            if shown >= 10:
                print("  ...（只显示前 10 条）")
                break
    if shown == 0:
        print("  无")


def report_coverage(rows):
    """各取值的分布统计。"""
    filled = [r for r in rows if is_filled(r.get("doc_polarity"))]
    print()
    print(f"已填写: {len(filled)}/{len(rows)}")

    if not filled:
        return

    print()
    print("文档级分布:")
    for k, v in Counter(r["doc_polarity"].strip() for r in filled).most_common():
        print(f"  {k:10s}: {v:3d}  ({v/len(filled)*100:5.1f}%)")

    print()
    print("各方面提及率（非 UNMENTIONED 的占比）:")
    for col in ASPECT_COLS:
        vals = [(r.get(col) or "").strip() for r in filled]
        mentioned = sum(1 for v in vals if v in ("POSITIVE", "NEUTRAL", "NEGATIVE"))
        ratio = mentioned / len(filled) if filled else 0
        flag = "  ← 覆盖率低，per-aspect F1 会很薄" if ratio < 0.05 else ""
        print(f"  {ASPECT_CN[col]:6s}: {mentioned:3d}/{len(filled):3d} = {ratio*100:5.1f}%{flag}")

    implicit = sum(1 for r in filled if (r.get("implicit_aspects") or "").strip())
    print()
    print(f"含隐式方面的条目: {implicit}/{len(filled)} = {implicit/len(filled)*100:.1f}%")
    print("  （这个数字就是「关键词锚定在构造上会漏掉的比例」的第一手证据）")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("path", type=Path, help="标注文件")
    ap.add_argument("--compare", type=Path, help="第二份标注，用于一致性检验")
    args = ap.parse_args()

    rows = read_csv(args.path)
    filled, errors, warnings, rows = validate(rows, args.path)

    print(f"文件: {args.path}")
    print(f"总行数: {len(rows)}，已填写: {filled}")
    print()

    if errors:
        print(f"❌ 发现 {len(errors)} 个格式错误:")
        for e in errors[:25]:
            print(f"   {e}")
        if len(errors) > 25:
            print(f"   ...（共 {len(errors)} 个）")
        print()
    else:
        print("✅ 格式校验通过")
        print()

    for w in warnings:
        print(f"⚠️ {w}")
        print()

    report_coverage(rows)

    if args.compare:
        print()
        print("=" * 60)
        print(f"一致性检验: {args.path.name} vs {args.compare.name}")
        print("=" * 60)
        compare(rows, read_csv(args.compare))

    # 有格式错误时以非零退出，方便在 CI / 脚本里卡住
    if errors:
        sys.exit(1)


if __name__ == "__main__":
    main()
