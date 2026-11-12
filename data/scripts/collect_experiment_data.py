"""一次性采集论文需要的全部实验数据，输出 JSON 供汇总文档使用。

设计原则：**所有数字现场重测，不读旧文档**。
理由：项目状态审计.md 里的数字是历次对话累积的，
其中部分是在不同代码版本、不同数据集上测的，直接照抄会自相矛盾。
"""
import io
import json
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

BASE = 'http://127.0.0.1:8081'
ROOT = Path(r'D:\Program Files\Projects\personal\movieCommentAnalysis')
OUT = ROOT / 'docs' / 'experiment-data.json'

results = {'generatedAt': time.strftime('%Y-%m-%d %H:%M:%S'), 'sections': {}}


def post(path, body, token=None, timeout=900):
    data = json.dumps(body, ensure_ascii=False).encode('utf-8')
    req = urllib.request.Request(BASE + path, data=data, method='POST')
    req.add_header('Content-Type', 'application/json; charset=utf-8')
    if token:
        req.add_header('Authorization', 'Bearer ' + token)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read().decode('utf-8'))
    except urllib.error.HTTPError as e:
        body = e.read().decode('utf-8', errors='replace')
        raise RuntimeError(f'HTTP {e.code}: {body[:300]}')


def get(path, token=None, timeout=120):
    req = urllib.request.Request(BASE + path)
    if token:
        req.add_header('Authorization', 'Bearer ' + token)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode('utf-8'))


print('登录...')
token = post('/api/auth/login', {'username': 'admin', 'password': 'admin123'})['token']

# ========== 1. 模型能力 ==========
print('采集模型能力...')
caps = get('/api/models/capabilities')
results['sections']['capabilities'] = caps
print(f"  可用模型: {[m['key'] for m in caps.get('models', []) if m.get('available')]}")

# ========== 2. 评测集信息 ==========
print('采集评测集信息...')
ev = get('/api/admin/evaluation/eval-set', token)
results['sections']['evalSet'] = ev
print(f"  评测集 {ev.get('sampleCount')} 条")

# ========== 3. 文档级三模型对比 ==========
# L1 单条约 3.6 秒 × 240 条 = 14 分钟，同步接口会被后端拒绝（needsAsync），
# 所以 L0/L2 走同步，L1 走异步并轮询。
print('跑文档级对比 L0 + L2（同步）...')
try:
    t0 = time.time()
    cmp_l02 = post('/api/admin/evaluation/compare', {'models': ['L0', 'L2'], 'limit': 0}, token)
    cmp_l02['_elapsedSeconds'] = round(time.time() - t0, 1)
    results['sections']['documentLevel'] = cmp_l02
    print(f"  {len(cmp_l02.get('models', []))} 个模型完成")
except Exception as e:
    print(f'  失败: {e}')
    results['sections']['documentLevel'] = {'error': str(e)}

print('跑文档级对比 L1（异步，预计 15 分钟）...')
try:
    sub = post('/api/admin/evaluation/compare-async', {'models': ['L1'], 'limit': 0}, token)
    task_id = sub.get('taskId')
    print(f'  已提交 task={task_id}')
    l1_result = None
    for i in range(120):          # 最多等 20 分钟
        time.sleep(10)
        job = get(f'/api/admin/evaluation/job/{task_id}', token)
        state = job.get('state')
        if state not in ('RUNNING', 'PENDING'):
            print(f'  {state}  done={job.get("done")}/{job.get("total")}')
            l1_result = job.get('result') or job
            break
        if i % 6 == 0:
            print(f'    进度 {job.get("done")}/{job.get("total")}')
    results['sections']['documentLevelL1'] = l1_result or {'error': '超时未完成'}
except Exception as e:
    print(f'  失败: {e}')
    results['sections']['documentLevelL1'] = {'error': str(e)}

# ========== 4. θ 敏感性 ==========
print('跑 θ 敏感性曲线...')
try:
    theta = post('/api/admin/evaluation/theta', {}, token)
    results['sections']['theta'] = theta
    print(f"  最优 θ = {theta.get('bestTheta')} macroF1={theta.get('bestMacroF1')}")
except Exception as e:
    print(f'  θ 失败: {e}')
    results['sections']['theta'] = {'error': str(e)}

# ========== 5. 方面级双口径 ==========
print('跑方面级评测（L0 / L2）...')
aspects = {}
for m in ['L0', 'L2']:
    try:
        t0 = time.time()
        r = post('/api/admin/evaluation/aspect', {'model': m, 'limit': 0}, token)
        r['_elapsedSeconds'] = round(time.time() - t0, 1)
        aspects[m] = r
        print(f"  {m}: {r.get('sampleCount')} 条，隐式检出率 "
              f"{r.get('implicit', {}).get('detectionRate')}")
    except Exception as e:
        print(f'  {m} 失败: {e}')
        aspects[m] = {'error': str(e)}
results['sections']['aspectLevel'] = aspects

# ========== 6. 数据规模 ==========
print('采集数据规模...')
movies = get('/api/movies')['movies']
results['sections']['dataset'] = {
    'movieCount': len(movies),
    'commentCount': sum(m['commentCount'] for m in movies),
    'movies': [{'id': m['id'], 'title': m['title'],
                'commentCount': m['commentCount'],
                'positiveRate': round(m['positiveRate'], 4)} for m in movies]
}
print(f"  {len(movies)} 部影片，{results['sections']['dataset']['commentCount']} 条评论")

# ========== 7. 标注集统计 ==========
print('统计标注集...')
import csv
from collections import Counter

ann = list(csv.DictReader(open(ROOT / 'data/annotations/annotation-ai-draft.csv',
                               encoding='utf-8-sig')))
ok = [r for r in ann if r['quality'] == 'ok']
ASPECTS = ['plot', 'acting', 'visual', 'music', 'pace', 'dialogue']
per_aspect = {}
for a in ASPECTS:
    c = Counter(r[a] for r in ok)
    per_aspect[a] = {
        'mentioned': len(ok) - c.get('UNMENTIONED', 0),
        'POSITIVE': c.get('POSITIVE', 0),
        'NEUTRAL': c.get('NEUTRAL', 0),
        'NEGATIVE': c.get('NEGATIVE', 0),
        'UNMENTIONED': c.get('UNMENTIONED', 0)
    }
results['sections']['annotation'] = {
    'total': len(ann),
    'usable': len(ok),
    'lowQuality': len(ann) - len(ok),
    'docPolarity': dict(Counter(r['doc_polarity'] for r in ok)),
    'implicitCount': sum(1 for r in ok if r['implicit_aspects'].strip()),
    'perAspect': per_aspect
}
print(f"  标注 {len(ann)} 条，可用 {len(ok)} 条")

OUT.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding='utf-8')
print()
print(f'✅ 已保存: {OUT}')
print(f'   大小 {OUT.stat().st_size // 1024} KB')
