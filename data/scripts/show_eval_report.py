import json
import io
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

# utf-8-sig：PowerShell 的 `Out-File/Set-Content -Encoding UTF8` 会写 BOM，
# 用 utf-8 读会在第 1 列就报 "Unexpected UTF-8 BOM"。
d = json.load(open('docs/eval-report.json', encoding='utf-8-sig'))
print('样本数:', d['sampleCount'])
print('分布:', d['distribution'])
print()

header = '{:<10} {:>8} {:>8} {:>8} {:>8} {:>9} {:>5} {:>5}'.format(
    '模型', 'Acc', 'macroF1', 'macroP', 'macroR', '耗时s', '失败', '计入')
print(header)
print('-' * len(header))
for m in d['models']:
    print('{:<10} {:>8.4f} {:>8.4f} {:>8.4f} {:>8.4f} {:>9.1f} {:>5d} {:>5d}'.format(
        m['model'], m['accuracy'], m['macroF1'], m['macroPrecision'],
        m['macroRecall'], m['elapsedMs'] / 1000.0, m['failedCount'], m['evaluatedCount']))

print()
print('两两一致率:')
for a in d['agreements']:
    print('  {} vs {}: {:.4f}  (可比 {} 条)'.format(
        a['modelA'], a['modelB'], a['agreement'], a['comparableCount']))

print()
for m in d['models']:
    print('--- {} 混淆矩阵 ---'.format(m['model']))
    for actual in ('POSITIVE', 'NEUTRAL', 'NEGATIVE'):
        row = [m['confusionMatrix']['{}-{}'.format(actual, p)]
               for p in ('POSITIVE', 'NEUTRAL', 'NEGATIVE')]
        print('  真实{:<8s} 预测正={:3d} 中={:3d} 负={:3d}'.format(actual, row[0], row[1], row[2]))
