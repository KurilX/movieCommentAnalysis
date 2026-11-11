#!/usr/bin/env python3
"""
把低参考价值的草稿行标记出来，避免它们污染 per-aspect 指标。

背景：用户明确要求——「没有根据」与「极短文本」两类不作为可信标注，
它们不是错标，而是**信息本身不足以下结论**。这类样本如果混进评测，
会把指标拉向噪声（比如 5 个字的「太慢热了吧？！」被判节奏负面，
计进 per-aspect F1 只会让数字更难看，却说明不了方法好坏）。

做法：加一列 quality，取值：
  ok    —— 可用于评测
  low   —— 低参考价值，评测时排除（保留在文件里，可追溯）
  error —— AI 完全没产出，等待重跑

用法：
    python data/scripts/mark_low_quality.py            # 标记
    python data/scripts/mark_low_quality.py --dry-run  # 只看会标哪些
    python data/scripts/mark_low_quality.py --report   # 只看统计
"""

import argparse
import csv
import io
import sys
from collections import Counter
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = next(p for p in [Path(__file__).resolve(), *Path(__file__).resolve().parents]
            if (p / 'data' / 'annotations').is_dir())
DRAFT = ROOT / 'data' / 'annotations' / 'annotation-ai-draft.csv'

ASPECTS = ['plot', 'acting', 'visual', 'music', 'pace', 'dialogue']
COL2CN = {'plot': '剧情', 'acting': '演技', 'visual': '画面特效',
          'music': '配乐音效', 'pace': '节奏', 'dialogue': '台词'}

# 与 list_review_tasks.py 保持一致的词表。
# 这张表永远不可能穷尽（「镜头晃动」「配色」「打光」都算视觉评价），
# 所以它只用来"发现可疑"，不用于"判定对错"——最终排除与否还要人看。
# 正因如此，规则设得保守：只有**一个方面**可疑、且该方面没有任何核心词时才判 low，
# 有多个方面可疑反而可能是模型整体跑偏，那更该重跑而不是简单排除。
CORE = {
    'plot': ['剧情', '故事', '情节', '剧本', '叙事', '逻辑', '结局', '主题'],
    'acting': ['演技', '表演', '演员', '演的', '表演'],
    'visual': ['画面', '特效', '视觉', '镜头', '摄影', '画质', '构图', '3D',
               '晃动', '配色', '打光', '色调', '美术'],
    'music': ['配乐', '音乐', '音效', '配樂', 'OST', '歌', '原声'],
    'pace': ['节奏', '剪辑', '拖', '闷', '睡', '冗长', '慢', '漫长'],
    'dialogue': ['台词', '对白', '对话', '配音', '旁白'],
}

# 极短文本阈值：少于这个字数，情感判断基本靠猜
SHORT_TEXT_LEN = 6


def judge_quality(r):
    """返回 (quality, reason)。"""
    if (r.get('doc_polarity') or '') == 'ERROR':
        return 'error', 'AI 未产出'

    text = (r.get('text') or '').strip()
    reason = r.get('reason') or ''
    imp_set = {x.strip() for x in (r.get('implicit_aspects') or '').split(',') if x.strip()}

    # 规则 1：极短文本
    if len(text) < SHORT_TEXT_LEN:
        return 'low', f'极短文本({len(text)}字)，情感判断不可靠'

    # 规则 2：只有一个方面给了极性，但正文与 AI 依据里都找不到任何该方面痕迹
    #
    # 为什么限定"只有一个"：多个方面同时找不到依据，说明模型整体跑偏
    # （这类该重跑，而不是标记排除）；单个方面缺失更像局部误判，
    # 标成 low 最合适 —— 整条扔掉太浪费，把它的其他方面一起废掉更不划算。
    baseless = []
    for k, words in CORE.items():
        v = (r.get(k) or '')
        if v in ('UNMENTIONED', ''):
            continue
        if k in imp_set:
            continue
        if not any(w in text for w in words) and not any(w in reason for w in words):
            baseless.append(COL2CN[k])
    if len(baseless) == 1:
        return 'low', '无根据的方面判定：' + baseless[0]
    if len(baseless) >= 3:
        return 'low', f'{len(baseless)}个方面都无依据，疑似整体跑偏：' + '/'.join(baseless)

    # 规则 3：文本很短却判了很多方面（信息量不足以支撑细粒度判断）
    scored = [k for k in ASPECTS if (r.get(k) or '') not in ('UNMENTIONED', '')]
    if len(text) < 25 and len(scored) >= 4:
        return 'low', f'短文本({len(text)}字)判了{len(scored)}个方面'

    return 'ok', ''


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dry-run', action='store_true')
    ap.add_argument('--report', action='store_true')
    args = ap.parse_args()

    rows = list(csv.DictReader(open(DRAFT, encoding='utf-8-sig')))
    if not rows:
        raise SystemExit('草稿为空')

    changed = []
    for r in rows:
        q, why = judge_quality(r)
        old = (r.get('quality') or '').strip()
        r['quality'] = q
        r['quality_note'] = why
        if old != q:
            changed.append((r['id'], q, why))

    if args.report:
        print_usage(rows)
        return

    print(f'总条数: {len(rows)}')
    print(f'状态变化: {len(changed)} 条')
    print()
    print_usage(rows)

    if args.dry_run:
        print()
        print('（dry-run，未写入）')
        if changed:
            print('将被标记的:')
            for i, q, why in changed[:15]:
                print(f'  {i} → {q}: {why}')
        return

    fields = list(rows[0].keys())
    with DRAFT.open('w', encoding='utf-8', newline='\n') as f:
        w = csv.DictWriter(f, fieldnames=fields, quoting=csv.QUOTE_MINIMAL)
        w.writeheader()
        w.writerows(rows)
    print(f'\n已写回 {DRAFT}')


def print_usage(rows):
    cnt = Counter(r.get('quality') or '未标记' for r in rows)
    print('quality 分布:')
    for k, v in cnt.most_common():
        print(f'  {k:8s}: {v:4d}')
    print()
    low = [r for r in rows if r.get('quality') == 'low']
    if low:
        print(f'低参考价值样本（{len(low)} 条，评测时排除）:')
        for r in low[:12]:
            print(f"  {r['id']}  {r.get('quality_note','')}")
            print(f"      «{(r.get('text') or '')[:48]}»")
        if len(low) > 12:
            print(f'  ...共 {len(low)} 条')
        print()
    err = [r for r in rows if r.get('quality') == 'error']
    if err:
        print(f'AI 未产出（{len(err)} 条，待重跑）:')
        for r in err:
            print(f"  {r['id']}")


if __name__ == '__main__':
    main()
