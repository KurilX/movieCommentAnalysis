"""方面级评测评测：在标注集上跑三个模型，输出论文可用的 per-aspect 表。"""
import io
import json
import sys
import urllib.error
import urllib.request

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
BASE = 'http://127.0.0.1:8081'


def login():
    req = urllib.request.Request(
        BASE + '/api/auth/login',
        data=json.dumps({'username': 'admin', 'password': 'admin123'}).encode(),
        method='POST')
    req.add_header('Content-Type', 'application/json')
    return json.loads(urllib.request.urlopen(req, timeout=20).read())['token']


def evaluate(token, model, limit=0):
    req = urllib.request.Request(
        BASE + '/api/admin/evaluation/aspect',
        data=json.dumps({'model': model, 'limit': limit}).encode(),
        method='POST')
    req.add_header('Content-Type', 'application/json')
    req.add_header('Authorization', 'Bearer ' + token)
    try:
        return json.loads(urllib.request.urlopen(req, timeout=600).read().decode('utf-8'))
    except urllib.error.HTTPError as e:
        body = e.read().decode('utf-8')
        try:
            return {'error': json.loads(body).get('error', body)}
        except Exception:
            return {'error': body}


def fmt(v, digits=3):
    if v is None:
        return '  -  '
    return f'{v:.{digits}f}'


def print_table(rows, title):
    print(title)
    print(f'  {"方面":8s} {"n":>5s} {"Acc":>7s} {"P":>7s} {"R":>7s} {"F1":>7s}  备注')
    for row in rows:
        note = row.get('note') or ''
        flag = '' if row.get('reliable', True) else ' ⚠'
        print(f'  {row["aspect"]:8s} {row["n"]:5d} {fmt(row["accuracy"]):>7s} '
              f'{fmt(row["precision"]):>7s} {fmt(row["recall"]):>7s} {fmt(row["f1"]):>7s}'
              f'  {flag}{note}')


token = login()

models = ['L0', 'L2']
results = {}
for m in models:
    print(f'评测 {m} ...')
    r = evaluate(token, m)
    if 'error' in r:
        print(f'  ❌ {r["error"][:150]}')
        continue
    results[m] = r
    print(f'  样本 {r["sampleCount"]} 条，耗时 {r["elapsedMs"]} ms')

if not results:
    raise SystemExit('所有模型评测失败')

for m, r in results.items():
    print()
    print('=' * 78)
    print(f'{m}  ({r["model"]})  —  {r["sampleCount"]} 条标注')
    print('=' * 78)
    print()
    print_table(r['strict'],
                '口径 A：strict（只算双方都提及的样本，比较极性）')
    print()
    print_table(r['withUnmentioned'],
                '口径 B：withUnmentioned（「未提及」当第四类，全量对比）')
    print()
    b = r['mentionBehavior']
    print(f'检出行为: 标注提及 {b["goldMentionedInstances"]} 次，'
          f'系统提及 {b["predMentionedInstances"]} 次，'
          f'交集 {b["bothMentioned"]} 次')
    print(f'  提及召回率 mentionRecall = {b["mentionRecall"]}'
          f'（系统抓到的提及 / 标注的全部提及）')
    print(f'  开口率: 标注 {b["goldMentionRate"]:.3f} vs 系统 {b["predMentionRate"]:.3f}')
    print()
    imp = r['implicit']
    print(f'隐式方面检测率: {imp["missed"]}/{imp["total"]} 漏检，'
          f'检出率 {imp["detectionRate"]}')
    for row in imp['perAspect']:
        print(f'  {row["aspect"]:8s} 隐式 {row["implicitCount"]:3d} 条，'
              f'漏检 {row["missed"]:3d}，检出率 {row["detectionRate"]}')

# 保存原始 JSON
out = r'D:\Program Files\Projects\personal\movieCommentAnalysis\docs\aspect-eval-report.json'
with open(out, 'w', encoding='utf-8') as f:
    json.dump(results, f, ensure_ascii=False, indent=2)
print()
print(f'原始结果已保存: {out}')
