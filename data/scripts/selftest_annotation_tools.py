"""标注工具链自检：κ 边界 + 模板确定性 + 校验器能抓错。

为什么要有这个文件：
`validate_annotations.py` 是判断「标注可不可信」的唯一工具。如果它自己算错了，
后面的 κ、per-aspect P/R/F1 全都是错的，而且**看起来一切正常**——
这种错最难发现，所以要有边界测试钉住。

三个检查：
1. **κ 边界**：完全一致必须 1.0、完全对立必须 -1.0、对半必须 0.0、空输入 None。
   只算出一个中间值无法证明公式对，边界才能。
2. **模板确定性**：同一随机种子必须生成逐字节相同的模板，否则论文数字不可复现。
3. **校验器能抓错**：故意造非法数据，校验器必须报错而非放行。

用法：
    python data/scripts/selftest_annotation_tools.py
退出码 0 = 全通过；1 = 有失败（可挂到 CI / 提交前检查）
"""

import csv
import io
import random
import sys
import tempfile
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

from validate_annotations import cohen_kappa, validate  # noqa: E402

FAILED = []


def check(name, ok, detail=''):
    status = 'OK' if ok else 'FAIL'
    if not ok:
        FAILED.append(name)
    print(f'  [{status:4s}] {name}' + (f'  {detail}' if detail else ''))


# ---------- 1. κ 边界 ----------
print('1. Cohen\'s κ 边界')
KAPPA_CASES = [
    ('完全相同 → 1.0', [('A', 'A')] * 10 + [('B', 'B')] * 10, 1.0),
    ('完全对立 → -1.0', [('A', 'B'), ('B', 'A')] * 10, -1.0),
    ('两两对半 → 0.0', [('A', 'A'), ('B', 'B'), ('A', 'B'), ('B', 'A')], 0.0),
    ('单标签全同 → 1.0', [('A', 'A')] * 5, 1.0),
    ('空输入 → None', [], None),
]
for name, pairs, expect in KAPPA_CASES:
    k = cohen_kappa(pairs)
    if expect is None:
        check(name, k is None, f'实得 {k}')
    else:
        check(name, k is not None and abs(k - expect) < 1e-9, f'实得 {k:.4f}' if k is not None else 'None')

# 手算核对：4/6 一致 → κ 应约 0.5385（这是文档里引用过的数字）
manual_pairs = [
    ('NEG', 'NEG'), ('NEG', 'NEU'), ('POS', 'POS'),
    ('NEU', 'NEU'), ('NEG', 'NEU'), ('POS', 'POS'),
]
k_manual = cohen_kappa(manual_pairs)
check('手算样本 κ≈0.5385', abs(k_manual - 0.5385) < 1e-3, f'实得 {k_manual:.4f}')


# ---------- 2. 模板确定性 ----------
print()
print('2. 模板生成确定性（同种子 → 同文件）')


def gen_template(seed, path):
    """复现 build_annotation_set 的核心逻辑，最小版本。"""
    import csv as _csv
    # 向上找仓库根（含 data/comments.csv 的那一层）。
    # 不要用固定的 parents[N] —— 脚本在 data/scripts/ 下，多一层少一层都会拼成 data/data/。
    root = next(p for p in [HERE, *HERE.parents] if (p / 'data' / 'comments.csv').exists())
    src = root / 'data' / 'comments.csv'
    pool = {}
    with src.open(encoding='utf-8') as f:
        r = _csv.reader(f)
        next(r, None)
        for row in r:
            if len(row) < 6:
                continue
            txt = row[1].strip()
            rt = row[-1].strip()
            if not txt or not rt.isdigit():
                continue
            s = int(rt)
            pol = 'POSITIVE' if s >= 4 else ('NEUTRAL' if s == 3 else 'NEGATIVE')
            pool.setdefault(pol, []).append(txt)
    rng = random.Random(seed)
    rows = []
    for pol, n in (('POSITIVE', 40), ('NEUTRAL', 30), ('NEGATIVE', 20)):
        avail = pool.get(pol, [])
        take = min(n, len(avail))
        if take:
            rows.extend((pol, t) for t in rng.sample(avail, take))
    rng.shuffle(rows)
    with path.open('w', encoding='utf-8', newline='\n') as f:
        for i, (pol, t) in enumerate(rows, 1):
            escaped = t.replace('"', '""')
            f.write(f'ann-{i:04d},"{escaped}",{pol}\n')


with tempfile.TemporaryDirectory() as td:
    p1, p2 = Path(td) / 'a.csv', Path(td) / 'b.csv'
    gen_template(20261110, p1)
    gen_template(20261110, p2)
    check('同种子两次生成逐字节相同', p1.read_bytes() == p2.read_bytes())

    p3 = Path(td) / 'c.csv'
    gen_template(999, p3)
    check('不同种子生成不同内容（随机确实生效）', p1.read_bytes() != p3.read_bytes())


# ---------- 3. 校验器能抓错 ----------
print()
print('3. 校验器能抓到违规数据')


def make_rows(items):
    """items: [(id, doc, aspects dict, implicit, notes)]"""
    cols = ['plot', 'acting', 'visual', 'music', 'pace', 'dialogue']
    out = []
    for rid, doc, aspects, implicit, notes in items:
        r = {'id': rid, 'text': 'x', 'doc_polarity': doc,
             'implicit_aspects': implicit, 'notes': notes}
        for c in cols:
            r[c] = aspects.get(c, 'UNMENTIONED')
        out.append(r)
    return out


def errs_of(items):
    _, errors, _, _ = validate(make_rows(items), Path('x.csv'))
    return errors


good = make_rows([('a1', 'NEGATIVE', {'plot': 'NEGATIVE'}, '', '')])
check('合法数据不报错', len(errs_of([('a1', 'NEGATIVE', {'plot': 'NEGATIVE'}, '', '')])) == 0)

bad_cases = [
    ('非法文档级标签', [('a1', 'MAYBE', {}, '', '')]),
    ('方面非法值', [('a1', 'POSITIVE', {'plot': 'GOOD'}, '', '')]),
    ('方面未填', [('a1', 'POSITIVE', {'plot': ''}, '', '')]),
    ('UNSURE 缺原因', [('a1', 'UNSURE', {}, '', '')]),
    ('隐式与 UNMENTIONED 矛盾', [('a1', 'NEGATIVE', {'pace': 'UNMENTIONED'}, 'pace', '')]),
    ('隐式含未知列名', [('a1', 'POSITIVE', {}, 'soundtrack', '')]),
]
for name, items in bad_cases:
    e = errs_of(items)
    check(f'抓到：{name}', len(e) >= 1, f'{len(e)} 个错误' if e else '竟然放行了')

# 空行（未填写）不该报错——"还没标"和"标错"是两回事
unfilled = make_rows([('a1', '', {}, '', '')])
_, errors_unfilled, _, _ = validate(unfilled, Path('x.csv'))
check('未填写的行不报错（区分"没标"与"标错"）', len(errors_unfilled) == 0)


# ---------- 汇总 ----------
print()
if FAILED:
    print(f'{len(FAILED)} 项失败：')
    for f in FAILED:
        print(f'  - {f}')
    sys.exit(1)
print('全部通过')
sys.exit(0)
