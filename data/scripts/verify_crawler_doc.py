"""校验《数据采集模块说明.md》里引用的代码事实是否仍然成立。

为什么需要：这份文档要给论文当依据，一旦代码变了而文档没改，
论文就会写出与系统不符的描述 —— 那正是这份文档要防的问题。
"""
import io
import re
import sys
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = Path(r'D:\Program Files\Projects\personal\movieCommentAnalysis')
DOC = ROOT / 'docs/数据采集模块说明.md'
JAVA = ROOT / 'backend/src/main/java'
TEST = ROOT / 'backend/src/test/java'

problems = []


def ok(label, cond, detail=''):
    if cond:
        print(f'  ✓ {label} {detail}')
    else:
        problems.append(f'{label} {detail}')
        print(f'  ✗ {label} {detail}')


print('检查文件是否都存在...')
files = {
    'ReviewCrawler': JAVA / 'com/moviereview/crawler/ReviewCrawler.java',
    'MockReviewCrawler': JAVA / 'com/moviereview/crawler/MockReviewCrawler.java',
    'Comment': JAVA / 'com/moviereview/crawler/Comment.java',
    'CrawlerTaskService': JAVA / 'com/moviereview/movie/CrawlerTaskService.java',
    'CrawlerTask': JAVA / 'com/moviereview/movie/CrawlerTask.java',
    'CrawlerTaskMapper': JAVA / 'com/moviereview/movie/CrawlerTaskMapper.java',
    'CrawlerPage': ROOT / 'frontend/src/pages/admin/CrawlerPage.vue',
    'MockReviewCrawlerTest': TEST / 'com/moviereview/crawler/MockReviewCrawlerTest.java',
}
for name, p in files.items():
    ok(f'{name}.java/.vue 存在', p.exists(), str(p.relative_to(ROOT)) if p.exists() else '')

print()
print('检查接口方法与行为...')
rc = files['ReviewCrawler'].read_text(encoding='utf-8')
for m in ['crawl', 'name', 'respectRobots']:
    ok(f'接口含 {m}()', m in rc)

mock = files['MockReviewCrawler'].read_text(encoding='utf-8')
ok('Mock 返回 name()="mock"', '"mock"' in mock)

svc = files['CrawlerTaskService'].read_text(encoding='utf-8')
ok('trigger 里有 PENDING', 'PENDING' in svc)
ok('不调用 crawl()', 'crawl(' not in svc)
ok('消息文案含「演示模式」', '演示模式' in svc)

# 文档说的行号必须真的对得上。
# ⚠️ 只在「代码现状对照表」那一节里找，否则会误匹配正文里
# 「第 17 行的注释提到它」这类描述性引用（第一版就误报了）。
lines = svc.splitlines()
msg_line = next((i + 1 for i, l in enumerate(lines) if '演示模式' in l), None)
doc_text = DOC.read_text(encoding='utf-8')
check_section = doc_text.split('## 六、代码现状与文档的一致性检查')
if len(check_section) < 2:
    problems.append('文档缺少「六、代码现状与文档的一致性检查」一节')
else:
    m = re.search(r'`CrawlerTaskService\.java` 第 (\d+) 行', check_section[1])
    if m:
        ok('文档标注的行号正确', int(m.group(1)) == msg_line,
           f'文档={m.group(1)} 实际={msg_line}')
    else:
        problems.append('对照表里找不到行号引用')

print()
print('检查「Mock 没有业务调用」这一关键论断...')
others = []
for f in JAVA.rglob('*.java'):
    if f.name in ('MockReviewCrawler.java', 'ReviewCrawler.java'):
        continue
    txt = f.read_text(encoding='utf-8')
    if 'MockReviewCrawler' in txt:
        # 只允许出现在注释里
        for i, line in enumerate(txt.splitlines(), 1):
            if 'MockReviewCrawler' in line:
                is_comment = line.strip().startswith(('*', '//', '/*'))
                others.append((f.relative_to(JAVA), i, line.strip(), is_comment))
ok('业务代码中无 MockReviewCrawler 的实际调用',
   all(c[3] for c in others),
   f'共 {len(others)} 处引用，全部在注释中' if others else '无引用')

print()
print('检查测试用例数...')
test_txt = files['MockReviewCrawlerTest'].read_text(encoding='utf-8')
n_test = len(re.findall(r'@Test', test_txt))
m = re.search(r'7 个用例', doc_text)
ok('文档写「7 个用例」与实际一致', n_test == 7 and bool(m),
   f'实际 @Test {n_test} 个')

print()
print('检查数据文件...')
ok('comments.csv 存在', (ROOT / 'data/comments.csv').exists())
import csv as _csv
with open(ROOT / 'data/comments.csv', encoding='utf-8-sig') as f:
    n_csv = sum(1 for _ in _csv.DictReader(f))
ok('文档写「4000 条」与 CSV 实际一致', n_csv == 4000, f'CSV 实际 {n_csv} 条')
ok('文档不再出现「4058」（那是含测试数据的库内计数）',
   '4058 条，存于' not in doc_text and '数据集 4058' not in doc_text)

print()
print('=' * 60)
if problems:
    print(f'❌ {len(problems)} 处不一致：')
    for p in problems:
        print('  -', p)
    sys.exit(1)
print('✅ 文档描述与代码一致')
