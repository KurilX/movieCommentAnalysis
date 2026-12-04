#!/usr/bin/env python3
"""
耐心重试抓不到的海报。

豆瓣 `/j/subject_suggest` 对高频请求会**整体限流**：HTTP 200 但返回 `[]`，
连确定存在的片名也查不到。这个脚本就是为这种情况准备的 —— 按片逐条重试，
每次失败后退避，直到拿全或超时退出。

与 `fetch_posters.py` 的分工：
- `fetch_posters.py` 负责正常抓取（含匹配、校验、写 CSV）
- 本脚本只是「在限流恢复后补抓漏掉的那几张」，不含任何新逻辑

用法：
    python data/scripts/retry_missing_posters.py            # 默认最多等 30 分钟
    python data/scripts/retry_missing_posters.py --minutes 60
"""

import argparse
import subprocess
import sys
import time
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8")

ROOT = Path(__file__).parent.parent.parent
FETCH = ROOT / "data" / "scripts" / "fetch_posters.py"
CSV = ROOT / "data" / "movies.csv"
POSTER_DIR = ROOT / "frontend" / "public" / "posters"


def missing_ids():
    """CSV 里仍指向 .svg 的影片 —— 就是没抓到海报的。"""
    out = []
    for line in CSV.read_text(encoding="utf-8").splitlines()[1:]:
        if not line.strip():
            continue
        if ".svg" in line:
            out.append(line.split(",", 1)[0].strip())
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--minutes", type=int, default=30, help="最多等多久")
    ap.add_argument("--interval", type=int, default=180, help="每次重试间隔（秒）")
    args = ap.parse_args()

    deadline = time.time() + args.minutes * 60
    attempt = 0

    while time.time() < deadline:
        ids = missing_ids()
        if not ids:
            print("✅ 全部影片都有真实海报了")
            return 0

        attempt += 1
        print(f"\n第 {attempt} 次尝试 · 仍缺 {len(ids)} 部：{', '.join(ids)}")

        # 只跑主脚本，它会跳过已有效的那 19 张，只补缺的
        result = subprocess.run([sys.executable, str(FETCH)], cwd=str(ROOT))
        if result.returncode != 0:
            print("主脚本异常退出，继续等下一轮")

        if not missing_ids():
            print("\n✅ 补抓完成")
            return 0

        wait = min(args.interval, max(0, int(deadline - time.time())))
        if wait <= 0:
            break
        print(f"— 等待 {wait}s 后重试（限流通常需要几分钟才恢复）")
        time.sleep(wait)

    ids = missing_ids()
    print(f"\n⏱ 超时退出，仍缺 {len(ids)} 部：{', '.join(ids)}")
    print("这些片子保留 SVG 占位图，前端会自动回退，页面不会缺图。")
    return 1


if __name__ == "__main__":
    sys.exit(main())
