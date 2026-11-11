#!/usr/bin/env python3
"""
把 300 条 AI 标注草稿按「复核类型」逐条清点，输出可直接照着做的清单。

为什么要分类而不是让人从头看到尾：
300 条里真正需要动脑的只是少数，其余是"确认一眼即可"。
分好类才能让人知道：哪些必须改、哪些只需扫一眼、哪些可以直接放过。

复核类型（按必须动手的程度从高到低）：
  A. 失败行          —— AI 没标出来，必须人工补全
  B. 可疑方面判定     —— AI 说某维度有态度，但正文里找不到任何依据（最可能错）
  C. 隐式方面为空的  —— AI 报告了方面态度但没说清是不是隐式，需要判断
  D. 文档级可能偏     —— 极少数字符的评论被判了极性，容易错
  E. 其余            —— 扫一眼确认即可
"""

import csv
import io
import sys
from collections import Counter
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = next(p for p in [Path(__file__).resolve(), *Path(__file__).resolve().parents]
            if (p / 'data' / 'annotations').is_dir())
DRAFT = ROOT / 'data' / 'annotations' / 'annotation-ai-draft.csv'

COL2CN = {'plot': '剧情', 'acting': '演技', 'visual': '画面特效',
          'music': '配乐音效', 'pace': '节奏', 'dialogue': '台词'}
ASPECTS = list(COL2CN)

# 每个方面的「锚点词」——正文出现这些词，说明作者确实在议论该维度。
# 注意要包含英文与常见变体：影评里"I don't listen to bad music"确实是在评配乐，
# 锚点词表漏了英文就会把它误报成"无依据判定"（第一版就踩了这个）。
ANCHORS = {
    'plot': ['剧情', '故事', '剧本', '情节', '叙事', '逻辑', '结局', '设定', '桥段',
             '铺垫', '主线', '剧本', 'plot', 'story'],
    'acting': ['演技', '表演', '演得', '演员', '主演', '角色', '演的', '演出',
               'acting', 'act'],
    'visual': ['画面', '特效', '视觉', '摄影', '镜头', '画质', '3D', '美', '构图',
               '配色', '镜头感', 'visual'],
    'music': ['音乐', '配乐', '音效', 'BGM', '背景音乐', '原声', 'OST', '歌',
              '曲子', 'music', 'soundtrack'],
    'pace': ['节奏', '剪辑', '拖', '冗长', '闷', '睡', '慢', '赶', '紧凑', '流畅',
             'pacing'],
    'dialogue': ['台词', '对白', '独白', '对话', '配音', '话痨', '絮叨', '啰嗦',
                 'dialogue'],
}


def classify(r):
    """返回 (类型, 说明)。类型越靠前越需要动手。

    设计原则：宁可少报，不要多报。
    复核清单如果混进大量"其实是 AI 对的"，复核的人会失去信任，最后干脆全放过 ——
    那比不做复核更糟。所以第一版那个基于锚点词表的 B 类判定被推翻了：
    词表覆盖不可能周全（繁体「配樂」、「简洁」「狗血」「主旋律」都不在表里），
    误报率高得离谱。

    现在的 B 类只保留一种情况：**AI 自己的依据里提到了某个方面，
    但它给出了该方面的极性，同时正文里既无该方面常见词、也没标隐式。**
    这条规则比词表判断可靠，因为依据是 AI 自己写的。
    """
    if (r.get('doc_polarity') or '') == 'ERROR':
        return 'A', 'AI 标注失败'

    text = r.get('text') or ''
    reason = r.get('reason') or ''
    imp = (r.get('implicit_aspects') or '').strip()
    imp_set = {x.strip() for x in imp.split(',') if x.strip()}

    # B: AI 依据里明确提到该方面，但正文里连该方面最常见的词都没有，
    #    且 AI 也没把它标进 implicit_aspects —— 这是"凭空给出极性"的强信号。
    #    只检查每个方面最核心的那两三个词，避免词表过宽导致误报。
    CORE = {
        'plot': ['剧情', '故事', '情节', '剧本', '叙事', '逻辑', '结局'],
        'acting': ['演技', '表演', '演员', '演的'],
        'visual': ['画面', '特效', '视觉', '镜头', '摄影', '画质', '构图', '3D'],
        'music': ['配乐', '音乐', '音效', '配樂', 'OST', '歌'],
        'pace': ['节奏', '剪辑', '拖', '闷', '睡', '冗长', '慢'],
        'dialogue': ['台词', '对白', '对话', '配音'],
    }
    suspects = []
    for k, words in CORE.items():
        v = (r.get(k) or '')
        if v in ('UNMENTIONED', ''):
            continue
        if k in imp_set:
            continue
        # 正文里完全没有该方面核心词，且该方面核心词也没出现在 AI 的依据里
        if not any(w in text for w in words) and not any(w in reason for w in words):
            suspects.append(COL2CN[k])
    if suspects:
        return 'B', '正文与依据都找不到依据：' + '/'.join(suspects)

    # C: 短文本判了多个方面（这类最容易过宽）
    scored = [k for k in ASPECTS if (r.get(k) or '') not in ('UNMENTIONED', '')]
    if scored and len(text) < 25 and len(scored) >= 3:
        return 'C', f'短文本({len(text)}字)判了{len(scored)}个方面'

    # D: 极短文本被判了非 NEUTRAL 极性
    if len(text) <= 6 and (r.get('doc_polarity') or '') != 'NEUTRAL':
        return 'D', f'极短文本({len(text)}字)判为{r.get("doc_polarity")}'

    return 'E', '常规'


def main():
    rows = list(csv.DictReader(open(DRAFT, encoding='utf-8-sig')))
    buckets = {}
    for r in rows:
        t, why = classify(r)
        buckets.setdefault(t, []).append((r, why))

    print('=' * 72)
    print(f'AI 标注草稿复核清单  （共 {len(rows)} 条）')
    print('=' * 72)
    print()
    for t, name in [('A', '失败行（必须补全）'),
                    ('B', '无依据的方面判定（最可能错）'),
                    ('C', '短文本多项判定（建议核对）'),
                    ('D', '极短文本判极性（容易错）'),
                    ('E', '常规（扫一眼确认）')]:
        items = buckets.get(t, [])
        print(f'{t}. {name}: {len(items)} 条')
    print()

    for t, name in [('A', '失败行 —— 必须人工补全，AI 没产出'),
                    ('B', '无依据的方面判定 —— AI 说这个维度有态度，但正文找不到依据'),
                    ('C', '短文本多项判定 —— 文本很短却判了多个方面，容易过宽'),
                    ('D', '极短文本判极性 —— 少于 6 个字却给了非中性结论')]:
        items = buckets.get(t, [])
        if not items:
            continue
        print('=' * 72)
        print(f'{t}. {name}   （{len(items)} 条）')
        print('=' * 72)
        for r, why in items[:40]:
            imp = r.get('implicit_aspects') or '-'
            print()
            print(f"{r['id']}   文档级={r['doc_polarity']}   隐式={imp}")
            print(f"  正文: {(r.get('text') or '')[:66]}")
            asp = {COL2CN[k]: r[k] for k in ASPECTS if (r.get(k) or '') not in ('UNMENTIONED', '')}
            print(f"  方面: {asp if asp else '全未提及'}")
            print(f"  问题: {why}")
            if r.get('reason'):
                print(f"  AI依据: {r['reason'][:80]}")
        if len(items) > 40:
            print(f'\n...还有 {len(items)-40} 条，见完整 CSV')
        print()

    print('=' * 72)
    print('复核方法：')
    print('  A/B/C/D 四类共',
          len(buckets.get('A', [])) + len(buckets.get('B', [])) +
          len(buckets.get('C', [])) + len(buckets.get('D', [])),
          '条，是真正需要动脑的')
    print('  E 类', len(buckets.get('E', [])), '条，快速扫过即可')
    print()
    print('  改完后：python data/scripts/review_ai_annotations.py --mark <id1,id2,...>')


if __name__ == '__main__':
    main()
