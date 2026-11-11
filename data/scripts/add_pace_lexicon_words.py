#!/usr/bin/env python3
"""
向情感词典补充与「节奏」相关、但词表里缺失的负面词。

为什么需要这个：实测发现「太闷」被判成 POSITIVE —— 不是方面分析的问题，
而是情感词典里根本没有「闷」。于是该子句无信号，L0 按"无信号默认正面"兜底。
这类洞会让节奏维度的极性完全反转，比覆盖率不足更严重。

补词原则：
- 只补**脱离语境也成立**的负面词（闷、催眠、睡着），不补歧义词
- strength=2 用于语气强烈、单独出现即定性负面的词
- 带 note 字段说明来源与判断依据，便于论文附录与实际效果追溯

用法：python data/scripts/add_pace_lexicon_words.py
幂等：已存在的词会跳过，不会重复添加。
"""

import io
import json
import sys
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = next(p for p in [Path(__file__).resolve(), *Path(__file__).resolve().parents]
            if (p / 'backend' / 'src' / 'main' / 'resources' / 'sentiment-lexicon.json').exists())
PATH = ROOT / 'backend' / 'src' / 'main' / 'resources' / 'sentiment-lexicon.json'

# 要补的词：(词, 极性, 强度, 备注)
ADDITIONS = [
    ('闷', -1, 1, '影视评论里指观影感受沉闷，属节奏问题'),
    ('太闷', -1, 2, '「闷」的强调形式，豆瓣短评高频'),
    ('催眠', -1, 2, '「看得想催眠」= 节奏拖沓到让人困'),
    ('睡着', -1, 2, '「看睡着了」是节奏差最典型的表达'),
    ('冗长', -1, 2, '铺垫过长，明确负面'),
    ('磨叽', -1, 1, '拖泥带水'),
    ('拖戏', -1, 2, '注水拉长'),
    ('注水', -1, 1, '内容不够靠填充'),
    ('慢热', 0, 1, '中性：可能是缺点也可能是特点，让子句情感决定'),
    ('拖', -1, 1, '单字较泛，但影视语境里多指拖沓'),
]


def main():
    data = json.load(PATH.open(encoding='utf-8'))
    entries = data['entries'] if isinstance(data, dict) else data
    existing = {e['word'] for e in entries}

    added = []
    for word, pol, strength, note in ADDITIONS:
        if word in existing:
            print(f'  跳过（已存在）: {word}')
            continue
        entry = {'word': word, 'polarity': pol, 'strength': strength,
                 'domain': 'film'}
        if note:
            entry['note'] = note
        entries.append(entry)
        added.append(word)

    if not added:
        print('没有需要新增的词')
        return

    # 保持一个词条一行的可读格式（便于 review 与论文附录引用）
    meta = data.get('_meta') if isinstance(data, dict) else None
    lines = ['{']
    if meta is not None:
        lines.append('  "_meta": ' + json.dumps(meta, ensure_ascii=False, indent=2)
                     .replace('\n', '\n  ') + ',')
    lines.append('  "entries": [')
    for i, e in enumerate(entries):
        comma = ',' if i < len(entries) - 1 else ''
        lines.append('    ' + json.dumps(e, ensure_ascii=False) + comma)
    lines.append('  ]')
    lines.append('}')
    PATH.write_text('\n'.join(lines) + '\n', encoding='utf-8')

    print(f'已新增 {len(added)} 个词: {", ".join(added)}')
    print(f'词典总词数: {len(entries)}')
    print(f'写回: {PATH}')


if __name__ == '__main__':
    main()
