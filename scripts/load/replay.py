"""부하 재생 — 실제 업로드 기록(도착 시각표)대로 dev 갤러리 N개에 사진을 "도착"시킨다.

브라우저가 하는 세 단계를 그대로 따른다. 다만 S3 PUT 대신 씨앗 폴더의 사진을 서버 쪽 복사(CopyObject)한다 —
노트북 한 대의 회선으로 5명의 업로드를 흉내 낼 수 없기 때문이다(계획: docs/plans/2026-10-08/upload-5x-10min/02-baseline.md 2.2).

    ① POST /api/v1/galleries/{id}/photos/upload-urls  → PENDING 행, 저장 키
    ② S3 CopyObject  load-seed/<원본>/<파일> → 발급된 키 (시각표의 uploaded_at 오프셋에)
    ③ POST /api/v1/galleries/{id}/photos/complete     → UPLOADED
    마지막 사진 뒤 POST /api/v1/galleries/{id}/ai-analysis (웹의 "업로드 큐가 비면 잡 요청" 자리)

dev 전용이다. 운영 API·버킷에는 쓰지 않는다. scripts/load/replay.sh 가 부른다.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import json
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
from urllib.parse import urlparse
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field

import boto3
from botocore.config import Config

REGION = "ap-northeast-2"
ISSUE_BATCH = 100          # 웹이 업로드 URL을 받는 묶음 크기
COMPLETE_FLUSH_SECONDS = 1.0
COMPLETE_MAX_BATCH = 100



def require_dev_prefix(ssm_prefix: str) -> None:
    """dev 전용 가드 — SSM 경로의 마지막 이름이 정확히 dev 인지 본다(부분 문자열 아님).
    값 자체는 부르는 bash 가 scripts/lib/env.sh 에서 정해 넘긴다."""
    if ssm_prefix.rstrip("/").rsplit("/", 1)[-1] != "dev":
        sys.exit(f"dev 전용이다 — SSM 경로가 dev 여야 한다: {ssm_prefix}")


def require_dev(api: str, ssm_prefix: str) -> None:
    """dev 전용 가드 — 위에 더해 API 호스트의 첫 이름이 정확히 dev 인지(쿼리·조각에 dev 를 붙여 통과하지 못하게)."""
    require_dev_prefix(ssm_prefix)
    host = urlparse(api).hostname or ""
    if host.split(".")[0] != "dev":
        sys.exit(f"dev 전용이다 — API 호스트가 dev 여야 한다: {api}")


def log(msg: str) -> None:
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


def ssm(name: str, decrypt: bool = False) -> str:
    client = boto3.client("ssm", region_name=REGION)
    return client.get_parameter(Name=name, WithDecryption=decrypt)["Parameter"]["Value"]


def s3_client():
    return boto3.client("s3", region_name=REGION,
                        config=Config(max_pool_connections=128, retries={"max_attempts": 6, "mode": "standard"}))


# ─────────────────────────────── run ───────────────────────────────

def mint_jwt(secret: str, user_id: int, role: str, provider_id: str, ttl_seconds: int) -> str:
    def b64(data: bytes) -> str:
        return base64.urlsafe_b64encode(data).rstrip(b"=").decode()

    now = int(time.time())
    header = b64(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
    payload = b64(json.dumps({
        "sub": str(user_id), "jti": str(uuid.uuid4()), "type": "ACCESS", "role": role,
        "providerId": provider_id, "iat": now, "exp": now + ttl_seconds,
    }, separators=(",", ":")).encode())
    signing = f"{header}.{payload}".encode()
    sig = b64(hmac.new(secret.encode(), signing, hashlib.sha256).digest())
    return f"{header}.{payload}.{sig}"


class Api:
    def __init__(self, base: str, token: str):
        self.base, self.token = base.rstrip("/"), token

    def post(self, path: str, body: dict | None, attempts: int = 4) -> tuple[int, dict]:
        data = json.dumps(body if body is not None else {}).encode()
        for i in range(attempts):
            req = urllib.request.Request(self.base + path, data=data, method="POST", headers={
                "Authorization": f"Bearer {self.token}", "Content-Type": "application/json"})
            try:
                with urllib.request.urlopen(req, timeout=30) as res:
                    raw = res.read()
                    return res.status, (json.loads(raw) if raw else {})
            except urllib.error.HTTPError as e:
                detail = e.read().decode(errors="replace")[:300]
                if e.code < 500 or i == attempts - 1:
                    raise RuntimeError(f"POST {path} → {e.code} {detail}") from None
            except (urllib.error.URLError, TimeoutError) as e:
                if i == attempts - 1:
                    raise RuntimeError(f"POST {path} → {e}") from None
            time.sleep(0.5 * (2 ** i))
        raise AssertionError


@dataclass
class Slot:
    """시각표의 사진 한 장이 한 갤러리에서 거치는 상태."""
    photo: dict
    key_ready: threading.Event = field(default_factory=threading.Event)
    photo_id: int | None = None
    storage_key: str | None = None
    copy_late: float = 0.0


@dataclass
class GalleryRun:
    index: int
    gallery_id: int
    t0: float                       # 이 갤러리 시계의 0초 (epoch)
    slots: list[Slot]
    completed: int = 0
    copy_errors: int = 0
    issue_errors: int = 0
    issue_late_max: float = 0.0
    job: dict | None = None
    finished_at: float | None = None
    lock: threading.Lock = field(default_factory=threading.Lock)
    pending_complete: list[int] = field(default_factory=list)
    issue_done: threading.Event = field(default_factory=threading.Event)    # 발급을 다 돌았다 — 이때도 키가 없으면 발급 실패한 장


def cmd_run(args: argparse.Namespace) -> None:
    with open(args.timetable, encoding="utf-8") as f:
        tt = json.load(f)
    photos = tt["photos"][: args.limit] if args.limit else tt["photos"]
    bucket = tt["bucket"]
    require_dev(args.api, args.ssm_prefix)
    if "dev" not in bucket:
        sys.exit(f"dev 전용이다 — 시각표의 버킷이 dev 가 아니다: {bucket}")
    speed = args.speed

    secret = ssm(f"{args.ssm_prefix}/jwt.secret", decrypt=True)
    api = Api(args.api, mint_jwt(secret, args.user_id, args.role, args.provider_id, ttl_seconds=4 * 3600))
    s3 = s3_client()

    span = max(p["upload_offset"] for p in photos) / speed
    log(f"재생 {args.label} · 갤러리 {args.count}개 · 간격 {args.stagger:.0f}초 · {speed}배속 · 갤러리당 {len(photos)}장 · "
        f"업로드 {span:.0f}초 · {args.api}")

    # 갤러리 만들기 (개인 갤러리 — 사진 수 한도 없음)
    runs: list[GalleryRun] = []
    for k in range(args.count):
        _, body = api.post("/api/v1/galleries/personal", {
            "title": f"[부하 {args.label}] {k + 1}/{args.count}",
            "shootType": "REHEARSAL",
        })
        gid = body.get("id") or body.get("galleryId")
        if not gid:
            sys.exit(f"갤러리 id를 응답에서 찾지 못했다: {list(body)[:10]}")
        runs.append(GalleryRun(index=k, gallery_id=int(gid), t0=0.0, slots=[Slot(p) for p in photos]))
        log(f"갤러리 {k + 1}/{args.count} 만듦 → id {gid}")

    start = time.time() + args.start_delay
    for r in runs:
        r.t0 = start + r.index * args.stagger
    log(f"시작 {time.strftime('%H:%M:%S', time.localtime(start))} — 갤러리 ids: {','.join(str(r.gallery_id) for r in runs)}")

    copy_pool = ThreadPoolExecutor(max_workers=args.copy_workers)
    stop = threading.Event()

    def sleep_until(t: float) -> None:
        while not stop.is_set():
            d = t - time.time()
            if d <= 0:
                return
            time.sleep(min(d, 0.2))

    def issue_loop(r: GalleryRun) -> None:
        # 사진은 시각표에 issue_offset(created_at) 순서가 있다 — 그 순서로 100장씩 묶어, 묶음 첫 장의 시각에 URL을 받는다.
        order = sorted(r.slots, key=lambda s: s.photo["issue_offset"])
        for i in range(0, len(order), ISSUE_BATCH):
            batch = order[i:i + ISSUE_BATCH]
            due = r.t0 + batch[0].photo["issue_offset"] / speed
            sleep_until(due)
            r.issue_late_max = max(r.issue_late_max, time.time() - due)
            # 웹(useUploadRun.ts)처럼 발급은 다시 요청하지 않고 그 묶음을 실패로 둔다 — 응답만 사라진 재요청은 서버에
            # 빈 PENDING 행을 남겼다(#286 R-3-a: 100장씩 3번). 남은 행은 서버의 PendingUploadSweeper가 24시간 뒤 휴지통으로 보낸다.
            try:
                _, body = api.post(f"/api/v1/galleries/{r.gallery_id}/photos/upload-urls", {"files": [{
                    "fileName": s.photo["file_name"], "contentType": s.photo["content_type"],
                    "contentLength": s.photo["size"], "crc32c": s.photo["crc32c"]} for s in batch]}, attempts=1)
            except RuntimeError as e:
                with r.lock:
                    r.issue_errors += len(batch)
                log(f"URL 발급 실패 갤러리 {r.gallery_id} {len(batch)}장 — 다시 요청하지 않는다: {e}")
                continue
            for s, up in zip(batch, body["uploads"]):
                s.photo_id, s.storage_key = up["photoId"], up["storageKey"]
                s.key_ready.set()
        r.issue_done.set()

    def copy_one(r: GalleryRun, s: Slot) -> None:
        # URL 발급이 실패해 키가 영영 안 올 수 있다 — stop 을 보며 기다려야 풀 종료가 끝없이 기다리지 않는다.
        while not s.key_ready.wait(1.0):
            if stop.is_set() or r.issue_done.is_set():
                return
        s.copy_late = time.time() - (r.t0 + s.photo["upload_offset"] / speed)
        try:
            s3.copy_object(CopySource={"Bucket": bucket, "Key": s.photo["seed_key"]}, Bucket=bucket,
                           Key=s.storage_key, ContentType=s.photo["content_type"],
                           MetadataDirective="REPLACE", ChecksumAlgorithm="CRC32C")
        except Exception as e:  # noqa: BLE001 — 한 장 실패가 재생 전체를 멈추지 않게
            with r.lock:
                r.copy_errors += 1
            log(f"복사 실패 갤러리 {r.gallery_id} 사진 {s.photo_id}: {e}")
            return
        with r.lock:
            r.pending_complete.append(s.photo_id)

    def upload_loop(r: GalleryRun) -> None:
        for s in sorted(r.slots, key=lambda s: s.photo["upload_offset"]):
            sleep_until(r.t0 + s.photo["upload_offset"] / speed)
            if stop.is_set():
                return
            copy_pool.submit(copy_one, r, s)

    def complete_loop(r: GalleryRun) -> None:
        total = len(r.slots)
        while r.completed + r.copy_errors + r.issue_errors < total and not stop.is_set():
            time.sleep(COMPLETE_FLUSH_SECONDS)
            with r.lock:
                ids, r.pending_complete = r.pending_complete[:COMPLETE_MAX_BATCH], r.pending_complete[COMPLETE_MAX_BATCH:]
            if ids:
                api.post(f"/api/v1/galleries/{r.gallery_id}/photos/complete", {"photoIds": ids})
                r.completed += len(ids)
        r.finished_at = time.time()
        if stop.is_set():
            log(f"갤러리 {r.gallery_id} 중단 — 분석 요청을 보내지 않는다 (완료 {r.completed})")
            return
        body = {"conceptCount": args.concept_count} if args.concept_count else None
        _, r.job = api.post(f"/api/v1/galleries/{r.gallery_id}/ai-analysis", body)
        log(f"갤러리 {r.gallery_id} 업로드 끝 {r.finished_at - r.t0:.0f}초 · 완료 {r.completed} · 복사 실패 {r.copy_errors} · 발급 실패 {r.issue_errors} · "
            f"잡 {r.job.get('jobId')} 요청")

    def guarded(fn):
        # 한 루프가 예외로 죽으면 나머지가 그 결과(키·완료)를 끝없이 기다린다 — 전체를 멈추게 알리고 예외는 그대로 남긴다.
        def run(r: GalleryRun) -> None:
            try:
                fn(r)
            except Exception as e:  # noqa: BLE001
                stop.set()
                log(f"{fn.__name__} 실패 갤러리 {r.gallery_id}: {e} — 재생을 멈춘다")
                raise
        return run

    threads = []
    for r in runs:
        for fn in (issue_loop, upload_loop, complete_loop):
            t = threading.Thread(target=guarded(fn), args=(r,), daemon=True, name=f"{fn.__name__}-{r.gallery_id}")
            t.start()
            threads.append(t)

    try:
        last = 0.0
        while any(t.is_alive() for t in threads):
            time.sleep(1)
            if time.time() - last >= 30:
                last = time.time()
                log("진행 " + " · ".join(f"{r.gallery_id}:{r.completed}/{len(r.slots)}" for r in runs))
    except KeyboardInterrupt:
        stop.set()
        log("중단 — 이미 나간 복사·완료 호출은 끝까지 간다. 남은 갤러리는 관리자 삭제로 멈춘다.")
    copy_pool.shutdown(wait=True)

    # 재생 정확도 — 복사가 시각표보다 얼마나 늦었나. 크면 노트북·S3 쪽이 병목이라 회차를 믿을 수 없다.
    print()
    print(f"재생 결과 {args.label}")
    print(f"{'갤러리':>8} {'사진':>6} {'완료':>6} {'실패':>4} {'발급실패':>8} {'업로드끝(초)':>12} {'복사지연 p95':>12} {'최대':>8} {'URL지연 최대':>12} {'잡':>6}")
    for r in runs:
        late = sorted(s.copy_late for s in r.slots)
        p95 = late[int(len(late) * 0.95) - 1] if late else 0.0
        print(f"{r.gallery_id:>8} {len(r.slots):>6} {r.completed:>6} {r.copy_errors:>4} {r.issue_errors:>8} "
              f"{(r.finished_at or time.time()) - r.t0:>12.0f} {p95:>12.2f} {late[-1] if late else 0:>8.2f} "
              f"{r.issue_late_max:>12.2f} {str((r.job or {}).get('jobId')):>6}")
    print(f"\n갤러리 ids: {','.join(str(r.gallery_id) for r in runs)}")


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--timetable", required=True)
    p.add_argument("--label", required=True, help="회차 ID (U-1 등)")
    p.add_argument("--count", type=int, default=1)
    p.add_argument("--stagger", type=float, default=0.0, help="갤러리 사이 시작 간격(초)")
    p.add_argument("--speed", type=float, default=1.0, help="재생 배속 (2 = 회선 2배)")
    p.add_argument("--user-id", type=int, required=True, help="갤러리를 갖게 될 dev 사용자")
    p.add_argument("--role", default="USER")
    p.add_argument("--provider-id", default="load-replay")
    p.add_argument("--concept-count", type=int, default=None)
    p.add_argument("--api", required=True, help="API 주소 — 부르는 bash 가 scripts/lib/env.sh 의 API_BASE 로 넘긴다")
    p.add_argument("--ssm-prefix", required=True, help="JWT 비밀을 읽을 SSM 프리픽스(env.sh 의 SSM_PREFIX)")
    p.add_argument("--start-delay", type=float, default=10.0, help="갤러리를 만든 뒤 시작까지(초)")
    p.add_argument("--copy-workers", type=int, default=96)
    p.add_argument("--limit", type=int, default=None, help="갤러리당 앞에서 N장만 (스모크용)")
    cmd_run(p.parse_args())


if __name__ == "__main__":
    main()
