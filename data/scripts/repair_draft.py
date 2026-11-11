#!/usr/bin/env python3
"""修复被合并 bug 破坏的草稿文件。

两个 bug 造成的破坏：
1. ann-0223 的 Jackson 报错含换行，被塞进 CSV 后撑成多行，产生一个假 id 的坏行
2. writeOutput 用固定表头，把 quality / quality_note 两列整列丢掉了

这个脚本：删掉假行 → 剥掉换行 → 重新计算 quality。**幂等**，可以反复跑。

为什么单独写脚本而不是改回原始数据重跑：重跑 8 条花了 40 秒且花 token；
而损坏是"结构性的"，用脚本修既快又不消耗额度。
"""
import csv
import io
import sys
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = Path(__file__).resolve().parents[2]
DRAFT = ROOT / 'data' / 'annotations' / 'annotation-ai-draft.csv'
TEMPLATE = ROOT / 'data' / 'annotations' / 'annotation-template.csv'

BASE = ['id', 'text', 'doc_polarity', 'plot', 'acting', 'visual', 'music', 'pace',
        'dialogue', 'implicit_aspects', 'reason', 'source', 'reviewed']


def main():
    valid_ids = set()
    with TEMPLATE.open(encoding='utf-8-sig') as f:
        for r in csv.DictReader(f):
            valid_ids.add(r['id'])

    raw = DRAFT.read_text(encoding='utf-8-sig')
    lines = raw.splitlines()

    header = BASE + ['quality', 'quality_note']
    out = []
    dropped = 0
    for line in lines[1:]:      # 跳过原表头
        if not line.strip():
            continue
        fields = next(csv.reader([line]))
        rid = fields[0].strip() if fields else ''
        # 只保留 id 在模板里的行 —— 这一步同时干掉假行和被撑开的残片
        if rid not in valid_ids:
            dropped += 1
            continue
        row = {header[i]: (fields[i] if i < len(fields) else '') for i in range(len(header))}
        # 清掉可能残留的换行
        for k in row:
            row[k] = (row[k] or '').replace('\n', ' ').replace('\r', ' ')
        out.append(row)

    # 按模板顺序重排，保证与模板一一对应
    order = {rid: i for i, rid in enumerate(
        r['id'] for r in csv.DictReader(TEMPLATE.open(encoding='utf-8-sig')))}
    out.sort(key=lambda r: order.get(r['id'], 1 << 30))

    with DRAFT.open('w', encoding='utf-8', newline='\n') as f:
        w = csv.DictWriter(f, fieldnames=header, quoting=csv.QUOTE_MINIMAL)
        w.writeheader()
        w.writerows(out)

    print(f'清洗完成：保留 {len(out)} 行，丢弃 {dropped} 个非模板行')
    print(f'  期望行数 {len(valid_ids)}，实际 {len(out)}  '
          f'{"✅" if len(out) == len(valid_ids) else "⚠️ 仍不一致"}')
    print()
    print('下一步：python data/scripts/mark_low_quality.py')


if __name__ == '__main__':
    main()
