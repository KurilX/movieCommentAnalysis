#!/usr/bin/env python3
"""
计算自一致性 κ（intra-annotator），并产出论文可引用的表格。

## 前置条件

1. 已有原标注 `data/annotations/annotation-ai-draft.csv`（第一轮）
2. 已用 `build_relabel_set.py` 生成 `relabel-round2.csv` 并完成重标
3. 两轮标注的间隔 ≥3 天（规范要求）

## 为什么用自一致性 κ 而不是标注者间 κ

L1 大模型本身是被评测对象之一。用它当第二标注者算 κ，
等于让被考的人给自己出考题，构成循环论证（AGENTS.md 第 18 条）。

自一致性 κ 衡量的是「同一个人的判断稳不稳定」，是可真实报告的指标。
但**它不等价于标注者间 κ**，论文里不能混为一谈 —— 本脚本的输出已写明这一点。

## 用法

    python data/scripts/compute_kappa.py
    python data/scripts/compute_kappa.py --allow-early   # 不足 3 天时强制运行
"""
import argparse
import csv
import io
import json
import sys
from datetime import datetime
from pathlib import Path

ROOT = next(p for p in [Path(__file__).resolve(), *Path(__file__).resolve().parents]
            if (p / 'data' / 'annotations').is_dir())
ROUND1 = ROOT / 'data' / 'annotations' / 'annotation-ai-draft.csv'
ROUND2 = ROOT / 'data' / 'annotations' / 'relabel-round2.csv'
OUT_JSON = ROOT / 'docs' / 'kappa-result.json'

# ⚠️ stdout 的 UTF-8 包装只在「被当作脚本运行」时做。
# 如果在模块级无条件执行，任何人 import 这个文件都会把调用方的 stdout 替换掉，
# 导致调用方原有的 stdout 被关闭（实测踩过：测试脚本 import 后 print 报
# "I/O operation on closed file"）。所以放进 main()。
def _setup_stdout():
    if sys.platform == 'win32':
        sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ASPECTS = ['plot', 'acting', 'visual', 'music', 'pace', 'dialogue']
ASPECT_CN = {'plot': '剧情', 'acting': '演技', 'visual': '画面特效',
             'music': '配乐音效', 'pace': '节奏', 'dialogue': '台词'}


def cohen_kappa(pairs):
    """Cohen's κ = (Po - Pe) / (1 - Pe)。与 validate_annotations.py 同一实现。"""
    n = len(pairs)
    if n == 0:
        return None
    po = sum(1 for a, b in pairs if a == b) / n
    from collections import Counter
    ca = Counter(a for a, _ in pairs)
    cb = Counter(b for _, b in pairs)
    pe = sum((ca[k] / n) * (cb[k] / n) for k in set(ca) | set(cb))
    if pe >= 1.0:
        return 1.0
    return (po - pe) / (1 - pe)


def kappa_level(k):
    """Landis & Koch 常用分档，但本项目不因分档低就改标注。"""
    if k is None:
        return '无法计算'
    if k > 0.8:
        return 'almost perfect'
    if k >= 0.6:
        return 'substantial'
    if k >= 0.4:
        return 'moderate'
    if k >= 0.2:
        return 'fair'
    return 'slight'


def load(path):
    return list(csv.DictReader(open(path, encoding='utf-8-sig')))


def days_between(a, b):
    return (b - a).days


def main():
    _setup_stdout()
    ap = argparse.ArgumentParser()
    ap.add_argument('--allow-early', action='store_true',
                    help='不足 3 天也强行运行（不推荐，κ 会虚高）')
    args = ap.parse_args()

    if not ROUND2.exists():
        raise SystemExit(
            f'找不到重标文件: {ROUND2}\n'
            f'先运行: python data/scripts/build_relabel_set.py')

    r1 = {r['id']: r for r in load(ROUND1)}
    r2 = load(ROUND2)

    # 检查是否真的标了
    filled = [r for r in r2 if (r.get('doc_polarity') or '').strip()]
    if not filled:
        raise SystemExit(
            f'重标文件里 doc_polarity 全部为空 —— 还没开始标。\n'
            f'文件: {ROUND2}\n'
            f'请先完成 {len(r2)} 条的重新标注。')
    print(f'重标进度: {len(filled)}/{len(r2)} 条已填 doc_polarity')
    print()

    # 检查时间间隔
    mtime1 = datetime.fromtimestamp(ROUND1.stat().st_mtime)
    mtime2 = datetime.fromtimestamp(ROUND2.stat().st_mtime)
    gap = days_between(mtime1, mtime2)
    print(f'两轮文件时间间隔: {gap} 天（规范要求 ≥3 天）')
    if gap < 3 and not args.allow_early:
        raise SystemExit(
            f'间隔不足 3 天，自一致性 κ 会虚高（你还记得上一轮标的内容）。\n'
            f'建议等到满 3 天再重标。\n'
            f'如确有特殊情况，加 --allow-early 强制运行，但论文里必须声明实际间隔。')
    print()

    # ===== 文档级 κ =====
    doc_pairs = []
    for r in r2:
        rid = r['id']
        if rid not in r1:
            continue
        a = (r1[rid].get('doc_polarity') or '').strip()
        b = (r.get('doc_polarity') or '').strip()
        if a in ('UNSURE', 'SKIP', '') or b in ('UNSURE', 'SKIP', ''):
            continue
        doc_pairs.append((a, b))

    k_doc = cohen_kappa(doc_pairs)
    agree_doc = sum(1 for a, b in doc_pairs if a == b)

    result = {
        'generatedAt': datetime.now().strftime('%Y-%m-%d %H:%M:%S'),
        'gapDays': gap,
        'sampleSize': len(doc_pairs),
        'documentLevel': {
            'n': len(doc_pairs),
            'agree': agree_doc,
            'agreementRate': round(agree_doc / len(doc_pairs), 4) if doc_pairs else None,
            'kappa': round(k_doc, 4) if k_doc is not None else None,
            'level': kappa_level(k_doc)
        },
        'perAspect': {},
        'disagreements': []
    }

    print('=' * 72)
    print('自一致性 κ（intra-annotator）')
    print('=' * 72)
    print()
    print(f"文档级三分类: n={len(doc_pairs)}  一致={agree_doc}  "
          f"一致率={agree_doc/len(doc_pairs):.3f}  "
          f"κ={k_doc:.4f} ({kappa_level(k_doc)})" if doc_pairs else '文档级: 无有效样本')
    print()

    # ===== 各方面 κ =====
    print('各方面 κ（per-aspect，不能只报 micro）:')
    print(f"  {'方面':8s} {'n':>4s} {'一致率':>8s} {'κ':>8s}  分档")
    print('  ' + '-' * 46)
    for col in ASPECTS:
        pairs = []
        for r in r2:
            rid = r['id']
            if rid not in r1:
                continue
            a = (r1[rid].get(col) or '').strip()
            b = (r.get(col) or '').strip()
            if a and b:
                pairs.append((a, b))
        if not pairs:
            continue
        k = cohen_kappa(pairs)
        agree = sum(1 for a, b in pairs if a == b)
        rate = agree / len(pairs)
        result['perAspect'][ASPECT_CN[col]] = {
            'n': len(pairs), 'agree': agree,
            'agreementRate': round(rate, 4),
            'kappa': round(k, 4) if k is not None else None,
            'level': kappa_level(k)
        }
        print(f"  {ASPECT_CN[col]:8s} {len(pairs):4d} {rate:8.3f} "
              f"{k:8.4f}  {kappa_level(k)}" if k is not None
              else f"  {ASPECT_CN[col]:8s} {len(pairs):4d} {rate:8.3f}     N/A")

    # ===== 分歧条目（误差分析素材）=====
    print()
    print('分歧条目（前 10 条，用于误差分析）:')
    shown = 0
    for r in r2:
        rid = r['id']
        if rid not in r1:
            continue
        a = (r1[rid].get('doc_polarity') or '').strip()
        b = (r.get('doc_polarity') or '').strip()
        if a and b and a != b and a not in ('UNSURE',) and b not in ('UNSURE',):
            shown += 1
            if shown <= 10:
                print(f"  {rid}: 第一轮={a} 第二轮={b}")
                print(f"      {(r1[rid].get('text') or '')[:60]}")
            result['disagreements'].append({
                'id': rid, 'round1': a, 'round2': b,
                'text': (r1[rid].get('text') or '')[:120]
            })
    if shown == 0:
        print('  无分歧')
    else:
        print(f'  共 {shown} 条分歧')

    result['disagreementCount'] = shown

    OUT_JSON.parent.mkdir(parents=True, exist_ok=True)
    OUT_JSON.write_text(json.dumps(result, ensure_ascii=False, indent=2),
                        encoding='utf-8')

    print()
    print('=' * 72)
    print(f'结果已保存: {OUT_JSON}')
    print()
    print('论文表述建议：')
    print(f'  「同一标注者间隔 {gap} 天的重标一致性 κ = {k_doc:.4f}'
          f'（{len(doc_pairs)} 条重标样本）」' if doc_pairs else '')
    print()
    print('⚠️ 必须同时声明：')
    print('  1. 这是自一致性 κ，不等价于标注者间 κ')
    print('  2. 受人力限制未做独立双标注')
    print('  3. 它检验的是规范的可复现性，不是不同人对规范理解的一致性')


if __name__ == '__main__':
    main()
