"""验证观影建议接口的输出是否合理、是否可追溯。"""
import io
import json
import sys
import urllib.request

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
BASE = 'http://127.0.0.1:8081'


def get(path, token=None):
    req = urllib.request.Request(BASE + path)
    if token:
        req.add_header('Authorization', 'Bearer ' + token)
    return json.loads(urllib.request.urlopen(req, timeout=60).read().decode('utf-8'))


movies = get('/api/movies')['movies']
print(f'共 {len(movies)} 部电影\n')

# 抽三部不同口碑的看
sample = movies[0:1] + [m for m in movies if '布达佩斯' in m['title']][:1]
for m in sample:
    a = get(f"/api/movies/{m['id']}/advice")
    print('=' * 72)
    print(f"{m['title']}   ({a['sampleCount']} 条评论)")
    print('=' * 72)
    print(f"结论    : [{a['verdict']}] {a['headline']}")
    print(f"可信度  : [{a['confidence']}] {a['confidenceNote']}")
    print('依据    :')
    for r in a['reasons']:
        print(f"   - {r}")
    print(f"均分    : {a.get('aspectAverage')}")
    if a['highlights']:
        print('亮点    :')
        for h in a['highlights']:
            print(f"   + {h['aspect']}: {h['score']} 分 ({h['samples']} 条)")
    if a['weakPoints']:
        print('短板    :')
        for w in a['weakPoints']:
            print(f"   - {w['aspect']}: {w['score']} 分 ({w['samples']} 条)")
    print('适合人群:')
    for x in a['audience']:
        print(f"   · {x}")
    print(f"来源声明: {a['dataSource']}")
    print()

# 一致性检查：结论与好评率是否矛盾
print('=' * 72)
print('一致性检查（结论 vs 好评率）')
print('=' * 72)
bad = 0
for m in movies:
    d = get(f"/api/movies/{m['id']}")['movie']['sentimentDistribution']
    tot = sum(d.values())
    if tot == 0:
        continue
    pr = d['positive'] / tot
    a = get(f"/api/movies/{m['id']}/advice")
    v = a['verdict']
    expect = ('RECOMMENDED' if pr >= 0.75 else
              'MIXED' if pr >= 0.55 else 'NOT_RECOMMENDED')
    if tot < 10:
        expect = 'INSUFFICIENT'
    if v != expect:
        bad += 1
        print(f"  ✗ {m['title'][:20]}: 好评率 {pr:.2%} 期望 {expect} 实际 {v}")
print(f'检查 {len(movies)} 部，不一致 {bad} 部')
