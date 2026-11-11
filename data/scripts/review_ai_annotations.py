#!/usr/bin/env python3
"""
AI 标注草稿的复核辅助工具。

解决的问题：AI 出了 300 条草稿，人工要逐条确认。直接开 Excel 改 CSV 有两个麻烦：
1. 不知道哪些条值得重点看（AI 自己没把握的）
2. 改完忘了把 reviewed 改成 true，结果这批数据进不了评测

这个脚本做三件事：
- **优先复核顺序**：把"AI 标了 UNSURE / reason 为空 / 隐式方面可疑"的排前面
- **批量标记**：把已确认的行 reviewed 置 true
- **复核进度**：还剩多少条

用法：
    # 1. 看复核工作量与优先级
    python data/scripts/review_ai_annotations.py --todo

    # 2. 标记某些行为已复核
    python data/scripts/review_ai_annotations.py --mark ann-0001,ann-0002

    # 3. 把整个文件标为已复核（确认无误后用）
    python data/scripts/review_ai_annotations.py --mark-all

    # 4. 看进度
    python data/scripts/review_ai_annotations.py --status
"""

import argparse
import csv
import io
import sys
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = next(p for p in [Path(__file__).resolve(), *Path(__file__).resolve().parents]
            if (p / 'data' / 'annotations').is_dir())
DEFAULT = ROOT / 'data' / 'annotations' / 'annotation-ai-draft.csv'

ASPECTS = ['plot', 'acting', 'visual', 'music', 'pace', 'dialogue']
ASPECT_CN = {'plot': '剧情', 'acting': '演技', 'visual': '画面特效',
             'music': '配乐音效', 'pace': '节奏', 'dialogue': '台词'}


def load(path):
    with path.open(encoding='utf-8-sig') as f:
        return list(csv.DictReader(f))


def save(path, rows):
    fields = list(rows[0].keys())
    with path.open('w', encoding='utf-8', newline='\n') as f:
        w = csv.DictWriter(f, fieldnames=fields, quoting=csv.QUOTE_MINIMAL)
        w.writeheader()
        w.writerows(rows)


def needs_attention(r):
    """返回这条是否需要重点复核，以及原因。"""
    reasons = []
    doc = (r.get('doc_polarity') or '').strip()
    if doc == 'UNSURE':
        reasons.append('AI 标了 UNSURE')
    if doc == 'ERROR':
        reasons.append('AI 标注失败')
    if not (r.get('reason') or '').strip():
        reasons.append('无判断依据')
    # 隐式方面与方面值矛盾：标了隐式但该维度是 UNMENTIONED
    imp = (r.get('implicit_aspects') or '').strip()
    if imp:
        for k in [x.strip() for x in imp.split(',') if x.strip()]:
            if k in ASPECTS and (r.get(k) or '').strip() == 'UNMENTIONED':
                reasons.append(f'隐式矛盾:{k}')
    # 文本过短（少于 6 字）的评论，AI 容易判成 UNMENTIONED
    if len((r.get('text') or '').strip()) < 6 and doc not in ('', 'ERROR'):
        reasons.append('文本极短')
    return reasons


def cmd_status(path):
    rows = load(path)
    total = len(rows)
    reviewed = sum(1 for r in rows if (r.get('reviewed') or '').lower() == 'true')
    attention = [r for r in rows if needs_attention(r)]

    print(f'文件: {path}')
    print(f'总条数: {total}')
    print(f'已复核: {reviewed} ({reviewed/total*100:.1f}%)' if total else '已复核: 0')
    print(f'待复核: {total - reviewed}')
    print(f'需重点看: {len(attention)}')
    print()

    if attention:
        print('建议优先复核（AI 自己没把握或存在矛盾）:')
        for r in attention[:15]:
            why = '、'.join(needs_attention(r))
            print(f"  {r['id']}  [{r.get('doc_polarity','?'):8s}] {why}")
            print(f"      «{(r.get('text') or '')[:50]}»")
        if len(attention) > 15:
            print(f'  ...（共 {len(attention)} 条）')


def cmd_todo(path):
    """只看需要重点复核的，方便逐条处理。"""
    rows = load(path)
    attention = [r for r in rows if needs_attention(r) and (r.get('reviewed') or '').lower() != 'true']
    if not attention:
        print('没有需要重点复核的条目')
        return

    print(f'需重点复核 {len(attention)} 条：')
    print()
    for r in attention:
        why = '、'.join(needs_attention(r))
        print(f"{r['id']}  [{r.get('doc_polarity','?')}]  {why}")
        print(f"  正文: {(r.get('text') or '')[:70]}")
        asp = {ASPECT_CN[k]: r[k] for k in ASPECTS if (r.get(k) or '') != 'UNMENTIONED'}
        print(f"  方面: {asp if asp else '全未提及'}")
        if (r.get('implicit_aspects') or '').strip():
            print(f"  隐式: {r['implicit_aspects']}")
        print(f"  依据: {(r.get('reason') or '')[:80]}")
        print()


def cmd_mark(path, ids, all_flag):
    rows = load(path)
    if not rows:
        print('文件为空')
        return
    if all_flag:
        for r in rows:
            r['reviewed'] = 'true'
        save(path, rows)
        print(f'已把全部 {len(rows)} 条标记为已复核')
        return

    target = {x.strip() for x in ids}
    hit = 0
    for r in rows:
        if r['id'] in target:
            r['reviewed'] = 'true'
            hit += 1
    if hit:
        save(path, rows)
        print(f'已标记 {hit} 条为已复核')
        missing = target - {r['id'] for r in rows}
        if missing:
            print(f'⚠️ 这些 id 不存在: {sorted(missing)}')
    else:
        print('没有 id 命中，未修改文件')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--file', type=Path, default=DEFAULT)
    ap.add_argument('--status', action='store_true', help='看复核进度')
    ap.add_argument('--todo', action='store_true', help='列出需重点复核的条目')
    ap.add_argument('--mark', help='逗号分隔的 id，标记为已复核')
    ap.add_argument('--mark-all', action='store_true', help='全部标记为已复核')
    args = ap.parse_args()

    if not args.file.exists():
        raise SystemExit(f'文件不存在: {args.file}\n先跑 AI 批量标注：'
                         f'POST /api/admin/annotation/batch')

    if args.mark_all:
        cmd_mark(args.file, set(), True)
    elif args.mark:
        cmd_mark(args.file, args.mark.split(','), False)
    elif args.todo:
        cmd_todo(args.file)
    else:
        cmd_status(args.file)


if __name__ == '__main__':
    main()
