#!/usr/bin/env python3
"""
抓真实海报替换占位封面。

背景：`generate_posters.py` 生成的是「片名印在色块上」的占位图，
视觉上明确是伪造的。本脚本从豆瓣电影 subject_suggest 接口查到对应条目，
下载 m_ratio_poster（540×786）存成本地 JPG，并把 data/movies.csv 的
posterUrl 指向它。

为什么取 m 档而不是 l 档：详情页侧栏最宽 220px、收藏页 92px，
2x 屏最多也就 440px；l 档单张 ~290KB，20 部 5.8MB 进 Git 不划算。

三条硬约束（都是踩过的坑）：
1. **必须本地托管**。演示路径不许依赖实时网络，所以只抓一次、落盘到
   frontend/public/posters/，运行时不再请求豆瓣。
2. **图片必须带 Referer**。不带 Referer 请求 doubanio 图片会返回 418。
3. **必须校验是不是真 JPEG**。反爬有时返回 HTTP 200 + 1KB 的 JS 反爬页，
   只判断状态码会把脚本当图片存下来，页面里表现为「封面是碎的」。
4. **必须限速 + 重试**。连续快速请求 suggest 接口会静默返回 []（HTTP 仍是
   200），看起来像「豆瓣没有这部片」，实际是被限流。间隔 2s、空结果重试 3 次。

匹配策略：先按中文片名搜，再用返回的 title / sub_title 双重校验，
拿不准的片子（同名不同片、续集）宁可跳过并留 SVG 占位，也不贴错图。
查不到时跳过的那几部仍用 `generate_posters.py` 的 SVG，前端按扩展名
自动回退，不需要额外逻辑。

用法：
    python data/scripts/fetch_posters.py            # 只抓缺的
    python data/scripts/fetch_posters.py --force    # 全部重抓
    python data/scripts/fetch_posters.py --dry-run  # 只打印匹配结果
"""

import argparse
import csv
import io
import json
import re
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")

ROOT = Path(__file__).parent.parent.parent
CSV = ROOT / "data" / "movies.csv"
OUT_DIR = ROOT / "frontend" / "public" / "posters"

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
REFERER = "https://movie.douban.com/"
SUGGEST = "https://movie.douban.com/j/subject_suggest?q={q}"

# 下载哪一档：s=270×393 / m=540×786 / l=1080×1572。
# 详情页侧栏最宽 220px，收藏页 92px，2000px 屏 2x 也就 440px。
# 取 m 档：够清晰，单张 ~80KB，20 部共 1.6MB，进 Git 不肉。
POSTER_VARIANT = "m_ratio_poster"

# 图片 CDN 有多个等价域名。偶尔某个域会返回 1KB 的反爬 HTML
# （HTTP 200、Content-Type 却是 text/html），换个域再试通常就好。
IMG_HOSTS = ("img1", "img2", "img3", "img9")


CJK = r"\u4e00-\u9fff"
TITLE_SPLIT = re.compile(rf"^(?P<zh>[{CJK}·（）()0-9]+)\s+(?P<en>.+)$")


def split_title(full: str):
    """
    「少年派的奇幻漂流 Life of Pi」→ (中文名, 原名)。

    数据集的片名是「中文名 + 空格 + 原名」格式，但原名不一定是英文：
    《阳光姐妹淘》的原名是韩文「써니」，按 [A-Za-z] 切会把韩文留在中文名里，
    拿去搜豆瓣自然搜不到。所以按「中文字符 + 空格」来切。
    """
    m = TITLE_SPLIT.match(full.strip())
    if m:
        return m.group("zh").strip(), m.group("en").strip()
    return full.strip(), ""


def http_get(url: str, timeout: int = 20) -> bytes:
    req = urllib.request.Request(url, headers={
        "User-Agent": UA,
        "Referer": REFERER,
        "Accept": "*/*",
    })
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def search(title_zh: str, retries: int = 3, gap: float = 2.0):
    """
    查 suggest 接口。空结果是限流信号，不是「没有这部片」——必须重试。
    """
    url = SUGGEST.format(q=urllib.parse.quote(title_zh))
    last_err = None
    for attempt in range(retries):
        try:
            raw = http_get(url, timeout=20)
            data = json.loads(raw.decode("utf-8") or "[]")
            if data:
                return data
            # 空数组：大概率被限流，退避后重试
            time.sleep(gap * (attempt + 2))
        except Exception as e:  # noqa: BLE001 —— 网络异常统一走重试
            last_err = e
            time.sleep(gap * (attempt + 1))
    if last_err:
        print(f"    ! 查询失败：{last_err}")
    return []


def pick_best(candidates, title_zh: str, title_en: str):
    """
    从候选里挑最匹配的一条。

    判据（依次收紧）：
    1. type 必须是 movie（suggest 也会返回剧集、综艺）
    2. 中文名完全相同优先；没有则看 sub_title 与原名是否一致
    3. 都不中则放弃 —— 贴错海报比没有海报更糟

    ⚠️ 同名多部时必须用**原名**消歧，不能靠「取第一个」。实测《勇士》搜出
    2011 年那部（sub_title=Warrior，片单里要的）和 2016 年同名国产片；
    《阳光姐妹淘》同理（韩版 2011 / 日版 2018 / 国产翻拍 2021）。
    第一版没做消歧，把「勇士 第一季」的剧照贴了上去。
    """
    movies = [c for c in candidates if c.get("type") == "movie" and c.get("img")]

    exact = [c for c in movies if c.get("title", "").strip() == title_zh]
    if exact:
        if len(exact) == 1 and not title_en:
            return exact[0], "中文名精确匹配"
        # 同名多部（翻拍/续集/同名不同国）：用原名严格消歧
        if title_en:
            by_en = [c for c in exact
                     if c.get("sub_title", "").strip().lower() == title_en.lower()]
            if len(by_en) == 1:
                return by_en[0], "中英名同时匹配"
        if len(exact) == 1:
            return exact[0], "中文名精确匹配"
        return None, f"同名候选 {len(exact)} 部，原名无法消歧"

    if title_en:
        by_en = [c for c in movies
                 if c.get("sub_title", "").strip().lower() == title_en.lower()]
        if len(by_en) == 1:
            return by_en[0], "原名副标题匹配"
    return None, "无可靠匹配"


def download_poster(img_url: str) -> bytes:
    """
    下载 m 档海报。

    suggest 返回的是 s 档地址，把档位替换掉即可拿大图。

    ⚠️ 必须校验 Content-Type 与 JPEG 魔数：豆瓣的反爬对图片偶尔返回
    **HTTP 200 + 1KB 的 JS 反爬页**，只判断状态码会把一坨 script 当成
    .jpg 存下来 —— 页面里表现为「封面是碎的」。这里换域名重试。
    """
    last_err = None
    for hn in IMG_HOSTS:
        url = img_url.replace("s_ratio_poster", POSTER_VARIANT)
        url = re.sub(r"//img\d+\.doubanio\.com", f"//{hn}.doubanio.com", url)
        try:
            blob = http_get(url, timeout=30)
        except Exception as e:  # noqa: BLE001 —— 换域名重试
            last_err = e
            time.sleep(1.5)
            continue
        if not blob.startswith(b"\xff\xd8\xff"):
            last_err = f"{hn} 返回非 JPEG（{len(blob)} B，疑似反爬页）"
            time.sleep(1.5)
            continue
        return blob
    raise RuntimeError(last_err or "所有图片域名均失败")


def is_valid_jpeg(path: Path) -> bool:
    """已有文件是不是一张真图。反爬页/HTML 会以 .jpg 落盘，不能只看存在性。"""
    try:
        if path.stat().st_size < 5000:
            return False
        with path.open("rb") as f:
            return f.read(3) == b"\xff\xd8\xff"
    except OSError:
        return False


def rewrite_poster_urls(url_by_id: dict):
    """
    只替换 posterUrl 那一列，其余字节原样保留。

    为什么不 csv.DictWriter 整表重写：那会把原先「标题带引号」的写法
    统统去掉引号，diff 里 20 行全是噪音，看不出真正改了什么。
    """
    text = CSV.read_text(encoding="utf-8")
    lines = text.splitlines()
    out = [lines[0]]
    for line in lines[1:]:
        if not line.strip():
            out.append(line)
            continue
        movie_id = line.split(",", 1)[0].strip()
        new_url = url_by_id.get(movie_id)
        if not new_url:
            out.append(line)
            continue
        # 从右往左定位：synopsis 为空时行尾是 ".../posters/xxx.svg,"
        # 直接对旧 URL 做子串替换最稳，不解析 CSV
        m = re.search(r"/posters/[^,\"]+", line)
        out.append(line[:m.start()] + new_url + line[m.end():] if m else line)
    CSV.write_text("\n".join(out) + "\n", encoding="utf-8")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--force", action="store_true", help="已存在的海报也重抓")
    ap.add_argument("--dry-run", action="store_true", help="只打印匹配，不下载不写 CSV")
    args = ap.parse_args()

    OUT_DIR.mkdir(parents=True, exist_ok=True)

    with CSV.open(encoding="utf-8", newline="") as f:
        rows = list(csv.DictReader(f))

    ok, skipped, failed = 0, [], []
    url_by_id = {}

    for i, row in enumerate(rows, 1):
        movie_id = row["movieId"].strip()
        full_title = row["title"].strip()
        title_zh, title_en = split_title(full_title)
        out = OUT_DIR / f"{movie_id}.jpg"

        if not args.force and is_valid_jpeg(out):
            url_by_id[movie_id] = f"/posters/{movie_id}.jpg"
            print(f"[{i:02d}] {title_zh} —— 已有有效海报，跳过")
            ok += 1
            continue

        if out.exists():
            print(f"[{i:02d}] {title_zh} —— 已有文件不是有效 JPEG，重抓")
            out.unlink()

        print(f"[{i:02d}] {title_zh} …", end=" ", flush=True)
        cands = search(title_zh)
        if not cands and title_en:
            # 中文搜不到时用英文副标题再试一次：数据集里有几部片豆瓣只认英文名
            print("中文无结果，改用英文名 …", end=" ", flush=True)
            cands = search(title_en)
        if not cands:
            print("查询无结果（限流或片名不符），保留占位图")
            failed.append((title_zh, "查询无结果"))
            time.sleep(3)
            continue

        best, why = pick_best(cands, title_zh, title_en)
        if not best:
            print(f"跳过：{why}")
            skipped.append((title_zh, why, [c.get("title") for c in cands[:3]]))
            time.sleep(2)
            continue

        print(f"命中「{best['title']}」({best.get('year')}) · {why}", end=" ")
        if args.dry_run:
            print()
            ok += 1
            time.sleep(2)
            continue

        try:
            blob = download_poster(best["img"])
        except Exception as e:  # noqa: BLE001
            print(f"下载失败：{e}")
            failed.append((title_zh, f"下载失败 {e}"))
            time.sleep(2)
            continue

        out.write_bytes(blob)
        size_kb = len(blob) / 1024
        print(f"→ {out.name} ({size_kb:.0f} KB)")
        url_by_id[movie_id] = f"/posters/{movie_id}.jpg"
        ok += 1
        time.sleep(2)   # 限速：不给豆瓣添麻烦，也避免被 418

    if not args.dry_run:
        rewrite_poster_urls(url_by_id)
        print(f"\n✅ 更新 {CSV} 的 posterUrl 列（{len(url_by_id)} 行）")

    print(f"\n成功 {ok} / 共 {len(rows)}")
    if skipped:
        print("⚠️  跳过（同名歧义，保留占位图）：")
        for t, why, names in skipped:
            print(f"  - {t}: {why} · 候选 {names}")
    if failed:
        print("⚠️  失败（保留占位图）：")
        for t, why in failed:
            print(f"  - {t}: {why}")


if __name__ == "__main__":
    main()
