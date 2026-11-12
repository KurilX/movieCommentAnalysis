"""校验《实验数据汇总.md》里的数字与 experiment-data.json 是否一致。

手抄数字最容易出错，而论文里的错数字比没有数字更糟。
这个脚本把文档中的关键表格用正则抽出来，逐个与原始 JSON 比对。
"""
import io
import json
import re
import sys
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = Path(r'D:\Program Files\Projects\personal\movieCommentAnalysis')
MD = (ROOT / 'docs/实验数据汇总.md').read_text(encoding='utf-8')
D = json.loads((ROOT / 'docs/experiment-data.json').read_text(encoding='utf-8'))
S = D['sections']

problems = []


def check(label, expect, pattern, ndigits=4):
    """在文档里找 pattern 的第一个捕获组，与 expect 比对。"""
    m = re.search(pattern, MD)
    if not m:
        problems.append(f'{label}: 文档中找不到（pattern={pattern}）')
        return
    got = m.group(1)
    # expect 可能是已格式化的字符串
    if isinstance(expect, str):
        ok = got == expect
    else:
        try:
            ok = abs(float(got) - expect) < 10 ** (-ndigits)
        except ValueError:
            ok = False
    if not ok:
        problems.append(f'{label}: 文档={got} 实际={expect}')
    else:
        print(f'  ✓ {label}: {got}')


print('校验文档级指标...')
rows = []
for k in ['documentLevel', 'documentLevelL1']:
    v = S.get(k, {})
    if isinstance(v, dict) and 'models' in v:
        rows.extend(v['models'])
by = {m['model'].split('-')[0]: m for m in rows}

for key, pat, nd in [
    ('L0-rule', r'\|\s*L0-rule\s*\|\s*([\d.]+)\s*\|', 4),
]:
    pass

# 主表形如：| L0-rule | 0.5375 | 0.4711 | 0.4194 | 0.3973 | 3 ms |
# 注意 L1 那行带粗体（**L1-llm** / **0.6360**），正则必须容忍 ** 包裹，
# 否则会静默漏掉一整行 —— 第一版就漏了 L1，校验"通过"却没有检查它。
table = re.findall(
    r'\|\s*\*{0,2}(L0-rule|L2-onnx|L1-llm)\*{0,2}\s*\|\s*\*{0,2}([\d.]+)\*{0,2}\s*\|'
    r'\s*\*{0,2}([\d.]+)\*{0,2}\s*\|\s*\*{0,2}([\d.]+)\*{0,2}\s*\|\s*\*{0,2}([\d.]+)\*{0,2}\s*\|',
    MD)
print(f'  找到主表 {len(table)} 行（应为 3）')
if len(table) != 3:
    problems.append(f'主表应有 3 行，实际匹配到 {len(table)} 行')
for model, acc, p, r, f1 in table:
    key = model.split('-')[0]
    if key not in by:
        problems.append(f'主表多余行: {model}')
        continue
    m = by[key]
    for name, got, expect in [('Acc', acc, m['accuracy']), ('P', p, m['macroPrecision']),
                              ('R', r, m['macroRecall']), ('F1', f1, m['macroF1'])]:
        if abs(float(got) - expect) > 0.0001:
            problems.append(f'{model} {name}: 文档={got} 实际={expect:.4f}')
    print(f'  ✓ {model}: {acc}/{p}/{r}/{f1}')

print()
print('校验 θ 曲线...')
theta = S['theta']
curve = {round(p['theta'], 2): p for p in theta['curve']}
theta_rows = re.findall(
    r'\|\s*\*{0,2}([\d.]+)\*{0,2}\s*\|\s*\*{0,2}([\d.]+)\*{0,2}\s*\|'
    r'\s*\*{0,2}([\d.]+)\*{0,2}\s*\|\s*([\d.]+)%\s*\|', MD)
print(f'  找到 {len(theta_rows)} 行（应为 10）')
if len(theta_rows) != 10:
    problems.append(f'θ 表应有 10 行，实际 {len(theta_rows)} 行')
for t, acc, f1, neu in theta_rows:
    tv = round(float(t), 2)
    if tv not in curve:
        problems.append(f'θ 表多余行: {t}')
        continue
    c = curve[tv]
    if abs(float(acc) - c['accuracy']) > 0.0001:
        problems.append(f'θ={t} Acc: 文档={acc} 实际={c["accuracy"]:.4f}')
    if abs(float(f1) - c['macroF1']) > 0.0001:
        problems.append(f'θ={t} F1: 文档={f1} 实际={c["macroF1"]:.4f}')
    if abs(float(neu) / 100 - c['neutralRatio']) > 0.01:
        problems.append(f'θ={t} 中性: 文档={neu}% 实际={c["neutralRatio"]*100:.1f}%')
print(f'  θ 曲线校验完成')

print()
print('校验方面级 withUnmentioned...')
for model in ['L0', 'L2']:
    r = S['aspectLevel'].get(model, {})
    if 'error' in r:
        continue
    for row in r['withUnmentioned']:
        # 在文档里找该方面在该模型表格中的行
        span = MD.split(f'**{model}-rule**' if model == 'L0' else '**L2-onnx**')[-1][:900]
        m = re.search(re.escape(row['aspect']) +
                      r'\s*\|\s*287\s*\|\s*([\d.]+)\s*\|\s*([\d.]+)\s*\|\s*([\d.]+)\s*\|\s*([\d.]+)', span)
        if not m:
            problems.append(f'{model} {row["aspect"]}: 文档中找不到该行')
            continue
        acc, p, rec, f1 = m.groups()
        for name, got, expect in [('Acc', acc, row['accuracy']), ('P', p, row['precision']),
                                  ('R', rec, row['recall']), ('F1', f1, row['f1'])]:
            if abs(float(got) - expect) > 0.0001:
                problems.append(f'{model} {row["aspect"]} {name}: 文档={got} 实际={expect:.4f}')
        print(f'  ✓ {model} {row["aspect"]}')

print()
print('校验隐式方面与提及召回...')
imp = S['aspectLevel']['L0']['implicit']
check('隐式漏检数', str(imp['missed']), r'系统漏检数\s*\|\s*\*{0,2}(\d+)\*{0,2}')
check('隐式检出率', str(round(imp['detectionRate'] * 100, 1)) + '%',
      r'隐式检出率\*{0,2}\s*\|\s*\*{0,2}([\d.]+%)')
mb = S['aspectLevel']['L0']['mentionBehavior']
check('提及召回率', str(mb['mentionRecall']), r'\|\s*\*{0,2}提及召回率\*{0,2}\s*\|\s*\*{0,2}([\d.]+)\*{0,2}')
check('标注提及数', str(mb['goldMentionedInstances']),
      r'标注认定「有态度」的方面实例\s*\|\s*(\d+)')

print()
print('校验标注集分布...')
ann = S['annotation']
check('可用条数', str(ann['usable']), r'可用条数（`quality=ok`）\s*\|\s*\*{0,2}(\d+)\*{0,2}')
for k, cn in [('plot', '剧情'), ('acting', '演技'), ('visual', '画面特效'),
              ('music', '配乐音效'), ('pace', '节奏'), ('dialogue', '台词')]:
    a = ann['perAspect'][k]
    m = re.search(r'\|\s*' + cn + r'\s*\|\s*(\d+)\s*\|\s*(\d+)\s*\|\s*(\d+)\s*\|\s*(\d+)\s*\|\s*(\d+)', MD)
    if not m:
        problems.append(f'标注表 {cn}: 找不到')
        continue
    got = [int(x) for x in m.groups()]
    exp = [a['mentioned'], a['POSITIVE'], a['NEUTRAL'], a['NEGATIVE'], a['UNMENTIONED']]
    if got != exp:
        problems.append(f'标注表 {cn}: 文档={got} 实际={exp}')
    else:
        print(f'  ✓ {cn}: {got}')

print()
print('=' * 66)
if problems:
    print(f'❌ 发现 {len(problems)} 处不一致：')
    for p in problems:
        print('  -', p)
    sys.exit(1)
else:
    print('✅ 全部数字与原始 JSON 一致')
