#!/usr/bin/env python3
"""
生成自一致性 κ 的重标模板。

## 为什么需要它

`docs/标注规范.md` §6.2 要求：同一标注者间隔 ≥3 天后，对随机 120 条重新标注，
与原标注比对算 κ。这是本项目唯一可报的一致性指标
（L1 是被评测对象，不能当第二标注者）。

## 关键设计：必须打乱顺序 + 清空答案

- **清空答案**：若保留原标注，重标变成了"核对"，κ 会虚高到没有意义
- **打乱顺序**：按原文件顺序重标会形成位置记忆，同样虚高
- **种子固定**：保证这 120 条可复现，答辩时能解释是怎么抽的

## 用法

    python data/scripts/build_relabel_set.py

产出 `data/annotations/relabel-round2.csv`（120 行，答案列留空）。
标完后再跑：

    python data/scripts/compute_kappa.py
"""
import csv
import io
import random
import sys
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = next(p for p in [Path(__file__).resolve(), *Path(__file__).resolve().parents]
            if (p / 'data' / 'annotations').is_dir())
SRC = ROOT / 'data' / 'annotations' / 'annotation-ai-draft.csv'
OUT = ROOT / 'data' / 'annotations' / 'relabel-round2.csv'

SAMPLE_SIZE = 120
SEED = 20261116        # 重标当天日期，固定以保证可复现

ASPECTS = ['plot', 'acting', 'visual', 'music', 'pace', 'dialogue']

# 重标模板的列：保留 id/text 便于对照，答案列全部留空
COLUMNS = ['id', 'text', 'doc_polarity'] + ASPECTS + ['implicit_aspects', 'notes']


def main():
    rows = list(csv.DictReader(open(SRC, encoding='utf-8-sig')))

    # 只从 quality=ok 的样本里抽 —— 那 13 条已被排除，
    # 拿它们算 κ 没有意义（它们不参与评测）
    pool = [r for r in rows if r.get('quality') == 'ok']
    if len(pool) < SAMPLE_SIZE:
        raise SystemExit(f'可用样本只有 {len(pool)} 条，不足以抽 {SAMPLE_SIZE} 条')

    rng = random.Random(SEED)
    sample = rng.sample(pool, SAMPLE_SIZE)
    # 打乱输出顺序：防止靠"第几条"形成位置记忆
    rng.shuffle(sample)

    with OUT.open('w', encoding='utf-8', newline='\n') as f:
        w = csv.DictWriter(f, fieldnames=COLUMNS, quoting=csv.QUOTE_MINIMAL)
        w.writeheader()
        for r in sample:
            w.writerow({
                'id': r['id'],
                'text': r['text'],
                'doc_polarity': '',        # 留空，由你重新判断
                'plot': '', 'acting': '', 'visual': '',
                'music': '', 'pace': '', 'dialogue': '',
                'implicit_aspects': '',
                'notes': '',
            })

    print(f'✅ 已生成重标模板: {OUT}')
    print(f'   抽样 {len(sample)} 条 / 可用池 {len(pool)} 条')
    print(f'   随机种子 {SEED}（可复现）')
    print()
    print('填写说明：')
    print('  doc_polarity      POSITIVE / NEUTRAL / NEGATIVE')
    print('  plot..dialogue    POSITIVE / NEUTRAL / NEGATIVE / UNMENTIONED')
    print('  implicit_aspects  若有隐式方面，填英文名，逗号分隔，如 pace,plot')
    print('  notes             可选')
    print()
    print('⚠️ 重要：不要打开 annotation-ai-draft.csv 对照着标。')
    print('   那样算出的 κ 是"核对一致性"而不是"重标一致性"，虚高且无意义。')
    print()
    print('标完后运行：python data/scripts/compute_kappa.py')


if __name__ == '__main__':
    main()
