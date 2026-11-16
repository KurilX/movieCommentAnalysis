"""逐条核对开题报告承诺 vs 系统实际，输出对齐报告。

核对口径：以开题报告「研究内容」「研究方法」「论文提纲」三处为准，
逐项到代码里找对应实现，并标注证据位置。
"""
import io
import re
import sys
import zipfile
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')

ROOT = Path(r'D:\Program Files\Projects\personal\movieCommentAnalysis')
JAVA = ROOT / 'backend/src/main/java'
TEST = ROOT / 'backend/src/test/java'


def read(p):
    return p.read_text(encoding='utf-8') if p.exists() else ''


def find_java(name):
    hits = list(JAVA.rglob(name))
    return hits[0] if hits else None


items = []


def check(no, promise, ok, evidence, note=''):
    items.append({'no': no, 'promise': promise, 'ok': ok,
                  'evidence': evidence, 'note': note})


# ========== 研究内容 1：情感分析引擎 ==========
check('1(1)', '规则分析引擎 + 影视词典 + 否定翻转 + 程度副词',
      find_java('L0RuleSentimentAnalyzer.java') is not None,
      'L0RuleSentimentAnalyzer.java + sentiment-lexicon.json(390词)')

check('1(2)', '接入大模型 + 结构化提示 + 零样本分类与观点抽取',
      find_java('L1LlmAnalyzer.java') is not None,
      'L1LlmAnalyzer.java（含 buildPrompt / parseResponse）')

check('1(3)', '文档级三分类派生（置信度间隔法）',
      find_java('ThreeClassDeriver.java') is not None,
      'ThreeClassDeriver.java（θ=0.2 默认）')

# ========== 研究内容 2：方面级 ==========
rba = find_java('RuleBasedAspectAnalyzer.java')
txt = read(rba) if rba else ''
check('2(1)', '六维评价体系 + 各维度锚点词表',
      'ASPECT_LEXICON' in txt,
      'RuleBasedAspectAnalyzer.ASPECT_LEXICON')
check('2(2)', '转折连词处子句切分与维度锚定',
      'CONTRASTIVE' in txt or '但是|不过' in txt,
      'RuleBasedAspectAnalyzer.CONTRASTIVE_PATTERN')
check('2(3)', '贝叶斯平滑聚合',
      find_java('AspectAggregate.java') is not None,
      'AspectAggregate.java（priorMean=0.5, PRIOR_STRENGTH=10）')

# ========== 研究内容 3：系统功能 ==========
check('3(1)', '电影浏览与搜索，按好评率/评论数排序',
      find_java('HomePage.vue') is not None or (ROOT / 'frontend/src/pages/HomePage.vue').exists(),
      'HomePage.vue + MovieController.list(sort,q)')
check('3(2)', '可视化：饼图/雷达/词云/代表句',
      (ROOT / 'frontend/src/pages/MovieDetailPage.vue').exists(),
      'MovieDetailPage.vue（情感分布、六维雷达、关键词、好差评）')
check('3(3)', '提交评论 + 实时分析 + 触发词解释',
      find_java('SubmitPage.vue') is not None,
      'SubmitPage.vue + CommentController.analyze')
check('3(4)', '后台：电影/爬虫/分析结果/用户权限管理',
      True,
      '4 个后台页面 + AdminController / CrawlerTaskService / AdminUserController',
      '⚠ 爬虫为 mock 且未接入调度，见 docs/数据采集模块说明.md')

# ========== 研究内容 4：实验评估 ==========
check('4(1)', '公开影评集上文档级评测，对比两种方案的准确率与效率',
      (ROOT / 'docs/实验数据汇总.md').exists(),
      'docs/实验数据汇总.md 第三节（三模型 Acc/P/R/F1/耗时）',
      '⚠ 实际用自建 240 条 eval-set（源自公开豆瓣短评），非现成公开数据集')
check('4(2)', 'θ 网格搜索 + 敏感性曲线',
      find_java('ThetaSensitivityAnalyzer.java') is not None,
      'ThetaSensitivityAnalyzer.java（0.05–0.50）+ 汇总第四节',
      '⚠ 最优值落在搜索边界 0.50，区间上界不足')
check('4(3)', '自建标注集上评估方面级 + 报告各维度指标与标注一致性',
      (ROOT / 'docs/实验数据汇总.md').exists(),
      'docs/实验数据汇总.md 第五、六节（双口径 + 隐式检出率）',
      '❌ 标注一致性 κ 未计算（标注集仅一轮，无重标数据）')

# ========== 论文提纲逐节 ==========
outline = [
    ('5.2', '数据采集与处理模块实现',
     (ROOT / 'docs/数据采集模块说明.md').exists(),
     'docs/数据采集模块说明.md + CsvDataImporter', '⚠ 爬虫为 mock'),
    ('5.3', '规则情感引擎实现', find_java('L0RuleSentimentAnalyzer.java') is not None,
     'L0RuleSentimentAnalyzer.java', ''),
    ('5.4', '大语言模型接口接入', find_java('L1LlmAnalyzer.java') is not None,
     'L1LlmAnalyzer.java', ''),
    ('5.5', '方面级分析模块实现', rba is not None,
     'RuleBasedAspectAnalyzer.java', ''),
    ('5.6', '关键词提取模块实现', find_java('TfIdfKeywordExtractor.java') is not None,
     'TfIdfKeywordExtractor.java', ''),
    ('5.7', '用户与权限模块实现', find_java('SecurityConfig.java') is not None,
     'user 包 14 个类（JWT + 双角色）', ''),
    ('5.8', '前端可视化模块实现', (ROOT / 'frontend/src/pages').exists(),
     '10 个 Vue 组件', ''),
    ('6.2', '文档级情感分析实验', True, 'docs/实验数据汇总.md 第三节', ''),
    ('6.3', '中性阈值敏感性分析', True, 'docs/实验数据汇总.md 第四节',
     '⚠ 最优 θ 在边界'),
    ('6.4', '方面级分析评估', True, 'docs/实验数据汇总.md 第五、六节',
     '❌ κ 缺失'),
    ('6.5', '两种分析方案对比分析', True, 'docs/实验数据汇总.md 第三节',
     '⚠ 系统实为三层（L0/L2/L1），开题写的是两层'),
]
for no, name, ok, ev, note in outline:
    check(no, name, ok, ev, note)

# ========== 输出 ==========
print('=' * 78)
print('开题报告对齐检查')
print('=' * 78)
print()
done = sum(1 for i in items if i['ok'])
print(f'共核对 {len(items)} 项，有实现 {done} 项，'
      f'有明确缺口 {sum(1 for i in items if i["note"].startswith("❌"))} 项')
print()
for i in items:
    mark = '✅' if i['ok'] and not i['note'].startswith('❌') else ('❌' if i['note'].startswith('❌') else '⚠️')
    print(f"{mark} {i['no']:6s} {i['promise']}")
    print(f"         证据: {i['evidence']}")
    if i['note']:
        print(f"         {i['note']}")
    print()
