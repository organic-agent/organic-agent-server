"""회차 판정표 — run.sh 가 받아 둔 폴더 하나를 읽는다. 표준 라이브러리만 쓴다.

    python3 scripts/load/report.py docs/experiments/load-runs/D4-A-1 [--p95-limit 500] [--error-limit 1]

판정: 낮은 단계부터 보아 사진 목록 p95 ≤ 한계이고 오류율 < 한계인 마지막 단계의 사용자 수.
앱 CPU·스왑은 서버의 vmstat(10초), DB 는 CloudWatch(1분, 최댓값)를 각 단계의 유지 구간으로 자른다.
스왑이 계속 오가면 CPU 보다 메모리가 먼저 막힌 것일 수 있다.
"""

import argparse
import json
import pathlib


def values(metrics, name):
    """k6 버전에 따라 값이 metrics.<이름>.values 나 metrics.<이름> 바로 아래에 있다."""
    metric = metrics.get(name)
    if metric is None:
        return None
    return metric.get("values", metric)


def tagged(metrics, base, **tags):
    """태그 순서와 상관없이 'base{a:1,b:2}' 지표를 찾는다."""
    want = {f"{k}:{v}" for k, v in tags.items()}
    for name in metrics:
        if name.startswith(base + "{") and set(name[len(base) + 1:-1].split(",")) == want:
            return values(metrics, name)
    return None


def ms(x):
    return "—" if x is None else f"{x:,.0f}"


def num(x, digits=0):
    return "—" if x is None else f"{x:.{digits}f}"


def table(rows):
    widths = [max(len(str(r[i])) for r in rows) for i in range(len(rows[0]))]
    lines = ["  " + "  ".join(str(c).rjust(widths[i]) for i, c in enumerate(r)) for r in rows]
    lines.insert(1, "  " + "  ".join("-" * w for w in widths))
    return "\n".join(lines)


def vmstat_samples(path):
    """vmstat.log 한 줄 = epoch + vmstat 열(r b swpd free buff cache si so bi bo in cs us sy id …).
    (시각, CPU 사용 %, 스왑 in+out KB/s) 로 돌려준다."""
    samples = []
    if path.exists():
        for line in path.read_text().split("\n"):
            parts = line.split()
            if len(parts) >= 16 and parts[0].isdigit() and parts[15].isdigit():
                samples.append((int(parts[0]), 100 - int(parts[15]), int(parts[7]) + int(parts[8])))
    return samples


def within(samples, start, end):
    return [s[1:] for s in samples if start <= s[0] <= end]


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("run_dir", type=pathlib.Path)
    parser.add_argument("--p95-limit", type=float, default=500.0)
    parser.add_argument("--error-limit", type=float, default=1.0)
    args = parser.parse_args()

    summary = json.loads((args.run_dir / "summary.json").read_text())
    metrics = summary["metrics"]
    windows = summary["windows"]
    start_file = args.run_dir / "start.txt"
    started = int(start_file.read_text().strip()) if start_file.exists() else None
    host = vmstat_samples(args.run_dir / "vmstat.log")
    rds_file = args.run_dir / "rds.json"
    rds = json.loads(rds_file.read_text()) if rds_file.exists() else {}

    print(f"회차 {args.run_dir.name}  ·  profile {summary.get('profile')}  ·  강도 {summary.get('intensity')}×")
    print(f"한계: 사진 목록 p95 ≤ {args.p95_limit:.0f}ms, 오류율 < {args.error_limit}%")
    print()

    rows = [("사용자", "요청", "전체 p95", "목록 p95", "오류율", "앱 CPU 평균", "최대", "스왑 KB/s", "DB CPU 최대", "DB 연결 최대")]
    best, broken = None, False
    for w in windows:
        stage = w["stage"]
        overall = tagged(metrics, "http_req_duration", stage=stage) or {}
        listing = tagged(metrics, "http_req_duration", stage=stage, action="list") or {}
        failed = tagged(metrics, "http_req_failed", stage=stage) or {}
        count = failed.get("passes", 0) + failed.get("fails", 0)
        error = failed.get("rate", failed.get("value"))
        app, swap, db_cpu, db_conn = [], [], [], []
        if started is not None:
            hold_start, hold_end = started + w["hold"], started + w["end"]
            for cpu, swapped in within(host, hold_start, hold_end):
                app.append(cpu)
                swap.append(swapped)
            # CloudWatch 1분 값의 시각은 그 1분의 시작이다.
            db_cpu = [v for (v,) in within(rds.get("CPUUtilization", []), hold_start - 30, hold_end - 30)]
            db_conn = [v for (v,) in within(rds.get("DatabaseConnections", []), hold_start - 30, hold_end - 30)]
        list_p95 = listing.get("p(95)")
        rows.append((
            stage, f"{count:,}", ms(overall.get("p(95)")), ms(list_p95),
            "—" if error is None else f"{error * 100:.2f}%",
            num(sum(app) / len(app)) + "%" if app else "—", num(max(app)) + "%" if app else "—",
            num(sum(swap) / len(swap)) if swap else "—",
            num(max(db_cpu)) + "%" if db_cpu else "—", num(max(db_conn)) if db_conn else "—",
        ))
        ok = count > 0 and list_p95 is not None and list_p95 <= args.p95_limit and error * 100 < args.error_limit
        if ok and not broken:
            best = stage
        else:
            broken = True
    print(table(rows))
    print()

    actions = [("동작", "p50", "p95", "p99", "최대")]
    for action in ["open", "list", "watch", "detail", "rating", "select", "deselect"]:
        v = tagged(metrics, "http_req_duration", action=action)
        if v and v.get("max"):
            actions.append((action, ms(v.get("p(50)")), ms(v.get("p(95)")), ms(v.get("p(99)")), ms(v.get("max"))))
    print(table(actions))
    print()
    print(f"판정: 한계 안에서 버틴 마지막 단계 = {best + '명' if best else '없음(첫 단계부터 넘음)'}")
    if best == windows[-1]["stage"]:
        print("      마지막 단계까지 버텼다. 천장을 보려면 더 높은 단계가 필요하다.")


if __name__ == "__main__":
    main()
