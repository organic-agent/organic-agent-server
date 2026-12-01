"""회차 판정표 — run.sh 가 받아 둔 폴더 하나를 읽는다. 표준 라이브러리만 쓴다.

    python3 scripts/load/report.py docs/experiments/load-runs/D4-A-1 [--p95-limit 500] [--error-limit 1] [--gc-limit 1000]

판정: 낮은 단계부터 보아 사진 목록 p95 ≤ 한계이고 오류율 < 한계인 마지막 단계의 사용자 수.
앱 CPU·스왑은 서버의 vmstat(10초), DB 는 CloudWatch(1분, 최댓값)를 각 단계의 유지 구간으로 자른다.
스왑이 계속 오가면 CPU 보다 메모리가 먼저 막힌 것일 수 있다.
GC 정지는 서버의 gc.log 에서 회차 구간에 시작한 것을 센다. 한계를 넘는 정지가 한 번이라도 있으면 미달이다.
요청에 phase 태그가 있는 회차(capacity 부터)는 단계의 유지 구간만으로 판정하고, 처리량(실제 요청 ÷ 대본 기대치)과
붕괴(오류율 ≥ 5% 또는 처리량 < 90%)가 처음 온 단계, procmem.log 의 서버 여유 메모리·java RSS 를 함께 낸다.
"""

import argparse
import datetime
import json
import pathlib
import re

STAMP = r"^\[(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d+[+-]\d{4})\].*?GC\((\d+)\) "
GC_LINE = re.compile(STAMP + r"Pause (.*?)(?: \d+M->\d+M\(\d+M\))? ([\d.]+)ms\s*$")
CPU_LINE = re.compile(STAMP + r"User=([\d.]+)s Sys=([\d.]+)s Real=([\d.]+)s")
KST = datetime.timezone(datetime.timedelta(hours=9))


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


def epoch(stamp):
    return datetime.datetime.strptime(stamp, "%Y-%m-%dT%H:%M:%S.%f%z").timestamp()


def gc_pauses(path):
    """gc.log 의 정지를 (시작 시각, ms, 종류와 원인, CPU 시간) 으로. 로그의 시각은 정지가 끝난 때다.
    CPU 시간은 gc+cpu 줄의 (User+Sys 초, Real 초) 이고 없으면 None."""
    if not path.exists():
        return None
    lines = path.read_text().split("\n")
    cpu = [(int(m.group(2)), epoch(m.group(1)), float(m.group(3)) + float(m.group(4)), float(m.group(5)))
           for m in map(CPU_LINE.match, lines) if m]
    pauses = []
    for m in filter(None, map(GC_LINE.match, lines)):
        gc_id, ended, duration = int(m.group(2)), epoch(m.group(1)), float(m.group(4))
        times = next(((used, real) for i, t, used, real in cpu if i == gc_id and abs(t - ended) < 2), None)
        pauses.append((ended - duration / 1000, duration, m.group(3), times))
    return pauses


def within(samples, start, end):
    return [s[1:] for s in samples if start <= s[0] <= end]


def procmem_samples(path):
    """procmem.log 한 줄 = epoch 사용MB 여유MB 스왑MB 이름=MB …(RSS 상위 5개).
    (시각, 사용, 여유, 스왑, java RSS) 로 돌려준다. 없으면 빈 목록."""
    samples = []
    if path.exists():
        for line in path.read_text().split("\n"):
            parts = line.split()
            if len(parts) >= 4 and all(p.isdigit() for p in parts[:4]):
                procs = dict(p.split("=", 1) for p in parts[4:] if "=" in p)
                java = int(procs["java"]) if procs.get("java", "").isdigit() else None
                samples.append((int(parts[0]), int(parts[1]), int(parts[2]), int(parts[3]), java))
    return samples


def stage_metric(metrics, base, stage, **tags):
    """유지 구간(phase:hold) 지표가 있으면 그것을, 없으면(예전 회차) 단계 전체 지표를."""
    return tagged(metrics, base, stage=stage, phase="hold", **tags) or tagged(metrics, base, stage=stage, **tags)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("run_dir", type=pathlib.Path)
    parser.add_argument("--p95-limit", type=float, default=500.0)
    parser.add_argument("--error-limit", type=float, default=1.0)
    parser.add_argument("--gc-limit", type=float, default=1000.0)
    args = parser.parse_args()

    summary = json.loads((args.run_dir / "summary.json").read_text())
    metrics = summary["metrics"]
    windows = summary["windows"]
    start_file = args.run_dir / "start.txt"
    started = int(start_file.read_text().strip()) if start_file.exists() else None
    host = vmstat_samples(args.run_dir / "vmstat.log")
    rds_file = args.run_dir / "rds.json"
    rds = json.loads(rds_file.read_text()) if rds_file.exists() else {}
    pauses = gc_pauses(args.run_dir / "gc.log")
    if pauses is not None and started is not None:
        run_end = started + windows[-1]["end"] + 15
        pauses = [p for p in pauses if p[0] < run_end and p[0] + p[1] / 1000 > started]

    print(f"회차 {args.run_dir.name}  ·  profile {summary.get('profile')}  ·  강도 {summary.get('intensity')}×")
    print(f"한계: 사진 목록 p95 ≤ {args.p95_limit:.0f}ms, 오류율 < {args.error_limit}%")
    print()

    procmem = procmem_samples(args.run_dir / "procmem.log")
    # 1인 분당 호출 수(강도 반영). 예전 summary 에는 ratePerUser 가 없다.
    per_user = summary.get("ratePerUser", 9.37) * float(summary.get("intensity") or 1)

    rows = [("사용자", "요청", "전체 p95", "목록 p95", "목록 p99", "오류율", "처리량", "앱 CPU 평균", "최대", "스왑 KB/s", "GC 최대 ms",
             f"{args.gc_limit / 1000:g}초+ 정지", "DB CPU 최대", "DB 연결 최대", "여유 MB 최소", "java MB 최대")]
    best, broken, collapse, first_problem = None, False, None, None
    # 부하 시작 60초 안의 정지는 '기동 직후'로 따로 센다(앱을 새로 띄운 직후라 단계의 부하와 섞지 않는다).
    warmup_end = started + 60 if started is not None else None
    for w in windows:
        stage = w["stage"]
        overall = stage_metric(metrics, "http_req_duration", stage) or {}
        listing = stage_metric(metrics, "http_req_duration", stage, action="list") or {}
        failed = stage_metric(metrics, "http_req_failed", stage) or {}
        count = failed.get("passes", 0) + failed.get("fails", 0)
        error = failed.get("rate", failed.get("value"))
        # 처리량: 유지 구간의 실제 요청 수 ÷ 대본이 기대하는 수(사용자 × 1인 분당 호출 × 유지 분).
        reqs = tagged(metrics, "http_reqs", stage=stage, phase="hold")
        ratio = None
        if reqs and stage.isdigit():
            expected = int(stage) * per_user * (w["end"] - w["hold"]) / 60
            ratio = reqs.get("count", 0) / expected if expected else None
        app, swap, db_cpu, db_conn, mem = [], [], [], [], []
        if started is not None:
            hold_start, hold_end = started + w["hold"], started + w["end"]
            for cpu, swapped in within(host, hold_start, hold_end):
                app.append(cpu)
                swap.append(swapped)
            # CloudWatch 1분 값의 시각은 그 1분의 시작이다.
            db_cpu = [v for (v,) in within(rds.get("CPUUtilization", []), hold_start - 30, hold_end - 30)]
            db_conn = [v for (v,) in within(rds.get("DatabaseConnections", []), hold_start - 30, hold_end - 30)]
            mem = within(procmem, hold_start, hold_end)
        list_p95 = listing.get("p(95)")
        stage_gc = "—"
        if pauses is not None and started is not None:
            inside = [p[1] for p in pauses if started + w["start"] <= p[0] < started + w["end"]]
            stage_gc = f"{max(inside):,.0f}" if inside else "<200"
        long_count = None
        if pauses is not None and started is not None:
            lo = max(started + w["start"], warmup_end)
            long_count = len([p for p in pauses if p[1] > args.gc_limit and lo <= p[0] < started + w["end"]])
        javas = [m[3] for m in mem if m[3] is not None]
        rows.append((
            stage, f"{count:,}", ms(overall.get("p(95)")), ms(list_p95), ms(listing.get("p(99)")),
            "—" if error is None else f"{error * 100:.2f}%",
            "—" if ratio is None else f"{ratio * 100:.0f}%",
            num(sum(app) / len(app)) + "%" if app else "—", num(max(app)) + "%" if app else "—",
            num(sum(swap) / len(swap)) if swap else "—", stage_gc, "—" if long_count is None else str(long_count),
            num(max(db_cpu)) + "%" if db_cpu else "—", num(max(db_conn)) if db_conn else "—",
            f"{min(m[1] for m in mem):,}" if mem else "—", f"{max(javas):,}" if javas else "—",
        ))
        ok = count > 0 and list_p95 is not None and list_p95 <= args.p95_limit and error * 100 < args.error_limit
        if ok and not broken:
            best = stage
        else:
            broken = True
        problem = (long_count or 0) > 0 or not ok
        if first_problem is None and problem:
            first_problem = stage
        if collapse is None and count > 0 and ((error or 0) * 100 >= 5 or (ratio is not None and ratio < 0.9)):
            collapse = stage
    print(table(rows))
    print("  (유지 구간 기준. 처리량 = 실제 요청 ÷ 대본 기대치, 여유 = free 의 available)" if procmem or any("phase:hold" in k for k in metrics) else "")
    print()

    actions = [("동작", "p50", "p95", "p99", "최대")]
    for action in ["open", "list", "watch", "detail", "rating", "select", "deselect"]:
        v = tagged(metrics, "http_req_duration", action=action)
        if v and v.get("max"):
            actions.append((action, ms(v.get("p(50)")), ms(v.get("p(95)")), ms(v.get("p(99)")), ms(v.get("max"))))
    print(table(actions))
    print()
    mem_file = args.run_dir / "mem.txt"
    if mem_file.exists():
        mem = dict(re.findall(r"^([\w.]+):\s+(\d+)", mem_file.read_text(), re.M))
        if "VmRSS" in mem:
            print(f"회차 끝 java: 메모리 {int(mem['VmRSS']) / 1024:,.0f}MB + 스왑 {int(mem.get('VmSwap', 0)) / 1024:,.0f}MB · 스레드 {mem.get('Threads', '—')}"
                  + (f" · 컨테이너 {int(mem['memory.current']) / 2**20:,.0f}MB + 스왑 {int(mem['memory.swap.current']) / 2**20:,.0f}MB" if "memory.current" in mem else ""))
    if pauses is None:
        print("GC: 로그 없음")
    else:
        long = [p for p in pauses if p[1] > args.gc_limit]
        worst = max((p[1] for p in pauses), default=0)
        print(f"GC: {args.gc_limit:,.0f}ms 넘는 정지 {len(long)}회 · 가장 긴 정지 {worst:,.0f}ms → {'미달' if long else '통과'}")
        for start, duration, kind, times in long[:10]:
            when = datetime.datetime.fromtimestamp(start, KST).strftime("%H:%M:%S")
            offset = f"+{start - started:.0f}초" if started is not None else ""
            waited = f"  (CPU {times[0]:.2f}s / 실제 {times[1]:.2f}s)" if times else ""
            print(f"      {when} {offset:>6}  {duration:>7,.0f}ms  {kind}{waited}")
    print()
    print(f"판정(목록 p95·오류율): 한계 안에서 버틴 마지막 단계 = {best + '명' if best else '없음(첫 단계부터 넘음)'}")
    print(f"붕괴(오류율 ≥ 5% 또는 처리량 < 90%)가 처음 온 단계 = {collapse + '명' if collapse else '없음'}")
    if pauses is not None and started is not None:
        warm = [p for p in pauses if p[1] > args.gc_limit and p[0] < warmup_end]
        print(f"문제({args.gc_limit:,.0f}ms 넘는 정지 · 목록 p95 · 오류율)가 처음 난 단계 = {first_problem + '명' if first_problem else '없음'}"
              f"  ·  기동 직후(부하 시작 60초 안) {args.gc_limit:,.0f}ms 넘는 정지 {len(warm)}회")
    if pauses is not None and any(p[1] > args.gc_limit for p in pauses):
        print("      긴 GC 정지가 있었다. p95 는 짧게 몰린 지연을 가리니 p99·최대를 함께 본다.")
    if best == windows[-1]["stage"]:
        print("      마지막 단계까지 버텼다. 천장을 보려면 더 높은 단계가 필요하다.")


if __name__ == "__main__":
    main()
