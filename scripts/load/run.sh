#!/usr/bin/env bash
# 부하 회차 — 토큰 서명 → k6(dev 는 부하 발생기 EC2) → 앱 CPU·RDS 지표 수집 → 판정표.
# 대상: local | dev
# 바꾸는 것: dev 부하 발생기 EC2 켜고 끄기 · 회차 동안 ASG 의 ReplaceUnhealthy 중지(끝나면 재개) · dev 버킷 load-results/<label>/ ·
#            seed 갤러리에 대한 API 쓰기(별점·담기·빼기)
#
#   scripts/load/run.sh dev --label D4-A-1 [--profile stairs|capacity|soak|steady|smoke] [--intensity 2] [--p95-limit 500] [--error-limit 1]
#   scripts/load/run.sh dev --label D0-A-1 --profile soak --jvm A  # 그 JVM 설정(app-jvm.sh)으로 앱을 새로 띄우고 잰다
#   scripts/load/run.sh dev --label D4-A-1 --report-only          # 받아 둔 결과로 판정표만 다시
#   scripts/load/run.sh local --label tool-check --profile smoke  # 노트북에서 띄운 서버로 도구 확인 (K6=… 로 바이너리 지정)
#
# 먼저 seed.sh 를 돌린다. 결과는 docs/experiments/load-runs/<label>/ (gitignore):
#   conditions.txt · summary.json · k6.log · start.txt · vmstat.log · procmem.log · gc.log · mem.txt · rds.json · report.txt
# 같은 라벨의 결과가 있으면 덮어쓰지 않는다.
set -euo pipefail
case "${1:-}" in -h|--help) sed -n 2,15p "$0"; exit 0 ;; esac
source "$(dirname "$0")/../lib/env.sh"
cd "$(dirname "$0")/../.."
env_take "${1:-}" && shift || true
env_require
[ "$ENV_TARGET" != "prod" ] || { echo "운영에는 부하를 넣지 않는다." >&2; exit 1; }
export AWS_PAGER=""

LABEL=""; PROFILE="stairs"; INTENSITY="2"; P95_LIMIT="500"; ERROR_LIMIT="1"; REPORT_ONLY="false"; JVM=""
while [ $# -gt 0 ]; do
  case "$1" in
    --label) LABEL="$2"; shift ;;
    --profile) PROFILE="$2"; shift ;;
    --intensity) INTENSITY="$2"; shift ;;
    --p95-limit) P95_LIMIT="$2"; shift ;;
    --error-limit) ERROR_LIMIT="$2"; shift ;;
    --report-only) REPORT_ONLY="true" ;;
    --jvm) JVM="$2"; shift ;;
    -h|--help) sed -n 2,15p "$0"; exit 0 ;;
    *) echo "알 수 없는 인자: $1" >&2; exit 1 ;;
  esac
  shift
done
[[ -z "$JVM" || "$JVM" =~ ^([A-D]|D-[GHSCM])$ ]] || { echo "--jvm 은 A|B|C|D|D-G|D-H|D-S|D-C|D-M" >&2; exit 1; }
[[ "$LABEL" =~ ^[A-Za-z0-9-]+$ ]] || { echo "--label 은 영문·숫자·하이픈 (예: D4-A-1)" >&2; exit 1; }
RUN_DIR="docs/experiments/load-runs/$LABEL"

report() {
  python3 scripts/load/report.py "$RUN_DIR" --p95-limit "$P95_LIMIT" --error-limit "$ERROR_LIMIT" | tee "$RUN_DIR/report.txt"
}
if [ "$REPORT_ONLY" = "true" ]; then report; exit 0; fi

[ ! -f "$RUN_DIR/summary.json" ] || { echo "이미 결과가 있다: $RUN_DIR — 다른 라벨을 쓸 것." >&2; exit 1; }
PAIRS="docs/experiments/load-seed/$ENV_NAME-pairs.txt"
[ -s "$PAIRS" ] || { echo "seed 가 없다: $PAIRS — scripts/load/seed.sh $ENV_TARGET 을 먼저." >&2; exit 1; }
mkdir -p "$RUN_DIR"

WORK=$(mktemp -d -t load-run.XXXXXX)
CLEANUP=()
cleanup() {
  local i
  for ((i = ${#CLEANUP[@]} - 1; i >= 0; i--)); do eval "${CLEANUP[$i]}" || true; done
  rm -rf "$WORK"
}
trap cleanup EXIT

# 1. 토큰 서명(ACCESS, 3시간). 토큰은 임시 파일과 dev 버킷의 회차 입력에만 둔다.
if [ "$ENV_TARGET" = "local" ]; then
  SECRET="${LOCAL_JWT_SECRET:-test-secret-key-for-hs256-must-be-at-least-32-bytes}"
else
  SECRET=$(aws ssm get-parameter --region "$REGION" --name "$SSM_PREFIX/jwt.secret" --with-decryption --query Parameter.Value --output text)
fi
JWT_SECRET="$SECRET" python3 - "$PAIRS" > "$WORK/targets.json" <<'EOF'
import base64, hashlib, hmac, json, os, sys, time, uuid

def b64(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()

secret = os.environ["JWT_SECRET"].encode()
now = int(time.time())
targets = []
for line in open(sys.argv[1]):
    user_id, provider_id, gallery_id = line.split()
    header = b64(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
    payload = b64(json.dumps({"sub": user_id, "jti": str(uuid.uuid4()), "type": "ACCESS", "role": "USER",
                              "providerId": provider_id, "iat": now, "exp": now + 3 * 3600},
                             separators=(",", ":")).encode())
    signature = b64(hmac.new(secret, f"{header}.{payload}".encode(), hashlib.sha256).digest())
    targets.append({"userId": int(user_id), "galleryId": int(gallery_id), "token": f"{header}.{payload}.{signature}"})
json.dump(targets, sys.stdout)
EOF
unset SECRET
echo "가상 사용자 후보 $(wc -l < "$PAIRS" | tr -d ' ') 명 · profile $PROFILE · 강도 ${INTENSITY}× → $API_BASE"

# 2-L. 로컬: 도구 확인용. 서버 지표는 받지 않는다.
if [ "$ENV_TARGET" = "local" ]; then
  echo "local 도구 확인 (측정값 아님)" > "$RUN_DIR/conditions.txt"
  date +%s > "$RUN_DIR/start.txt"
  "${K6:-k6}" run --quiet -e API="$API_BASE" -e TARGETS="$WORK/targets.json" -e PROFILE="$PROFILE" -e INTENSITY="$INTENSITY" \
    -e SUMMARY="$RUN_DIR/summary.json" scripts/load/scenario.js > "$RUN_DIR/k6.log" 2>&1 || echo "k6 exit $?" >> "$RUN_DIR/k6.log"
  [ -f "$RUN_DIR/summary.json" ] || { tail -20 "$RUN_DIR/k6.log" >&2; exit 1; }
  report
  exit 0
fi

# 2-D. dev
BUCKET=$(aws ssm get-parameter --region "$REGION" --name "$BUCKET_PARAM" --query Parameter.Value --output text)
S3="s3://$BUCKET/load-results/$LABEL"
aws s3 cp --only-show-errors --region "$REGION" "$WORK/targets.json" "$S3/inputs/targets.json"
aws s3 cp --only-show-errors --region "$REGION" scripts/load/scenario.js "$S3/inputs/scenario.js"
CLEANUP+=("aws s3 rm --only-show-errors --region $REGION $S3/inputs/targets.json")

# 원격 명령 하나를 보내고 끝날 때까지 기다려 표준 출력을 돌려준다.
remote() {
  local instance="$1" script="$2" cid status
  cid=$(aws ssm send-command --region "$REGION" --instance-ids "$instance" --document-name AWS-RunShellScript \
    --timeout-seconds 600 --parameters "$(python3 -c 'import json,sys; print(json.dumps({"commands":[sys.argv[1]],"executionTimeout":["3600"]}))' "$script")" \
    --query Command.CommandId --output text)
  while true; do
    sleep 10
    status=$(aws ssm get-command-invocation --region "$REGION" --command-id "$cid" --instance-id "$instance" --query Status --output text 2>/dev/null || echo Pending)
    case "$status" in Success) break ;; Failed|Cancelled|TimedOut) echo "원격 명령 $status: $cid" >&2; return 1 ;; esac
  done
  aws ssm get-command-invocation --region "$REGION" --command-id "$cid" --instance-id "$instance" --query StandardOutputContent --output text
}

APP_ID=$(aws ec2 describe-instances --region "$REGION" \
  --filters "Name=tag:Name,Values=$INSTANCE_TAG" "Name=instance-state-name,Values=running" \
  --query 'Reservations[0].Instances[0].InstanceId' --output text)
LOADGEN_ID=$(aws ec2 describe-instances --region "$REGION" \
  --filters "Name=tag:Name,Values=$RESOURCE_PREFIX-loadgen" "Name=instance-state-name,Values=pending,running,stopping,stopped" \
  --query 'Reservations[0].Instances[0].InstanceId' --output text)
[ "$APP_ID" != "None" ] && [ "$LOADGEN_ID" != "None" ] || { echo "앱($APP_ID)이나 발생기($LOADGEN_ID)가 없다." >&2; exit 1; }

# 서버가 부하로 늦게 답하면 ASG 가 한 대뿐인 서버를 갈아치운다. 회차 동안만 멈춘다.
ASG="$RESOURCE_PREFIX-app"
aws autoscaling suspend-processes --region "$REGION" --auto-scaling-group-name "$ASG" --scaling-processes ReplaceUnhealthy
echo "ASG $ASG: ReplaceUnhealthy 중지 (끝나면 재개)"
CLEANUP+=("scripts/load/asg-resume.sh $ENV_TARGET")

# 발생기 — 직전 회차가 끄는 중이면 다 꺼진 뒤 켠다.
[ "$(aws ec2 describe-instances --region "$REGION" --instance-ids "$LOADGEN_ID" --query 'Reservations[0].Instances[0].State.Name' --output text)" != stopping ] \
  || aws ec2 wait instance-stopped --region "$REGION" --instance-ids "$LOADGEN_ID"
CLEANUP+=("aws ec2 stop-instances --region $REGION --instance-ids $LOADGEN_ID >/dev/null && echo '발생기 끔'")
aws ec2 start-instances --region "$REGION" --instance-ids "$LOADGEN_ID" >/dev/null
aws ec2 wait instance-running --region "$REGION" --instance-ids "$LOADGEN_ID"
for i in $(seq 1 60); do
  [ "$(aws ssm describe-instance-information --region "$REGION" --filters "Key=InstanceIds,Values=$LOADGEN_ID" \
    --query 'InstanceInformationList[0].PingStatus' --output text 2>/dev/null)" = "Online" ] && break
  [ "$i" -lt 60 ] || { echo "발생기가 SSM 에 붙지 않는다." >&2; exit 1; }
  sleep 5
done

# 회차마다 같은 상태에서 시작하도록 앱을 새로 띄운다(발생기를 켠 뒤라 띄우자마자 부하가 들어간다).
[ -z "$JVM" ] || scripts/load/app-jvm.sh dev "$JVM"
scripts/load/snapshot.sh dev | tee "$RUN_DIR/conditions.txt"

# 앱 서버 CPU 를 10초마다 직접 받는다. EC2 기본 모니터링은 5분 간격이라 2분짜리 단계를 가를 수 없다.
remote "$APP_ID" "setsid nohup sh -c 'while true; do echo \"\$(date +%s) \$(vmstat 10 2 | tail -1)\"; done' > /tmp/load-vmstat.log 2>&1 < /dev/null & echo \$! > /tmp/load-vmstat.pid" >/dev/null
CLEANUP+=("remote $APP_ID 'kill -- -\$(cat /tmp/load-vmstat.pid) 2>/dev/null; true' >/dev/null")
# 서버 전체 메모리를 30초마다: 시각 · 사용 MB · 바로 쓸 수 있는 MB · 스왑 사용 MB · RSS 상위 5개 프로세스(이름=MB).
# /proc 만 읽고 JVM 은 건드리지 않는다. 따옴표가 겹치지 않게 base64 로 넘긴다.
PROCMEM=$(printf '%s\n' 'while true; do' \
  '  m=$(free -m | awk '"'"'/^Mem/{printf "%s %s ", $3, $7} /^Swap/{printf "%s ", $3}'"'"')' \
  '  p=$(ps -eo rss=,comm= --sort=-rss | head -5 | awk '"'"'{printf "%s=%d ", $2, $1/1024}'"'"')' \
  '  echo "$(date +%s) $m$p"' \
  '  sleep 30' \
  'done' | base64 | tr -d '\n')
remote "$APP_ID" "echo $PROCMEM | base64 -d > /tmp/load-procmem.sh && setsid nohup sh /tmp/load-procmem.sh > /tmp/load-procmem.log 2>&1 < /dev/null & echo \$! > /tmp/load-procmem.pid" >/dev/null
CLEANUP+=("remote $APP_ID 'kill -- -\$(cat /tmp/load-procmem.pid) 2>/dev/null; true' >/dev/null")

echo "k6 시작 $(TZ=Asia/Seoul date '+%H:%M:%S')"
remote "$LOADGEN_ID" "set -e; ulimit -n 65535; rm -rf /opt/load && mkdir -p /opt/load && cd /opt/load
aws s3 cp --only-show-errors --region $REGION $S3/inputs/targets.json targets.json
aws s3 cp --only-show-errors --region $REGION $S3/inputs/scenario.js scenario.js
date +%s > start.txt
k6 run --quiet -e API=$API_BASE -e TARGETS=targets.json -e PROFILE=$PROFILE -e INTENSITY=$INTENSITY -e SUMMARY=summary.json scenario.js > k6.log 2>&1 || echo \"k6 exit \$?\" >> k6.log
for f in start.txt k6.log summary.json; do aws s3 cp --only-show-errors --region $REGION \$f $S3/\$f; done
rm -f targets.json" >/dev/null
END=$(date +%s)
echo "k6 끝 $(TZ=Asia/Seoul date '+%H:%M:%S')"
for f in start.txt k6.log summary.json; do aws s3 cp --only-show-errors --region "$REGION" "$S3/$f" "$RUN_DIR/$f"; done
# 부하가 끝난 직후의 java 메모리(RSS·스왑·스레드)와 컨테이너 메모리. JVM 을 새로 띄우지 않고 /proc 와 cgroup 을 읽는다.
remote "$APP_ID" 'P=$(pgrep -x java | head -1); grep -E "VmRSS|VmSwap|^Threads" /proc/$P/status; C=$(docker inspect --format "{{.Id}}" wes-app); for f in memory.current memory.swap.current; do echo "$f: $(cat /sys/fs/cgroup/system.slice/docker-$C.scope/$f)"; done' > "$RUN_DIR/mem.txt" || true
remote "$APP_ID" "cat /tmp/load-vmstat.log" > "$RUN_DIR/vmstat.log"
remote "$APP_ID" "cat /tmp/load-procmem.log" > "$RUN_DIR/procmem.log" || true
# GC 로그는 200ms 넘는 정지와 Full GC 만 가져온다(SSM 출력은 24,000자까지). 회전된 파일까지 읽고 report.py 가 시각으로 거른다 —
# 같은 컨테이너에서 JVM 을 하나 더 띄우면(java -version 등) 쓰던 로그가 gc.log.N 으로 밀린다.
remote "$APP_ID" 'cat /opt/wes-prod/logs/gc.log* | grep -E "Pause|Real=" | awk "/Pause Full/ || (/Pause/ && (\$NF+0) >= 200) || /Real=([1-9]|0[.][2-9])/" || true' > "$RUN_DIR/gc.log"

echo "RDS 지표가 CloudWatch 에 올라오기를 90초 기다린다."
sleep 90
python3 - "$REGION" "$DB_IDENTIFIER" "$(cat "$RUN_DIR/start.txt")" "$END" > "$RUN_DIR/rds.json" <<'EOF'
import json, subprocess, sys, datetime
region, db, start, end = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
iso = lambda t: datetime.datetime.fromtimestamp(t, datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
out = {}
for metric in ("CPUUtilization", "DatabaseConnections"):
    raw = subprocess.run(["aws", "cloudwatch", "get-metric-statistics", "--region", region, "--namespace", "AWS/RDS",
                          "--metric-name", metric, "--dimensions", f"Name=DBInstanceIdentifier,Value={db}",
                          "--start-time", iso(start - 60), "--end-time", iso(end + 60), "--period", "60",
                          "--statistics", "Maximum", "--output", "json"], check=True, capture_output=True, text=True).stdout
    out[metric] = [[datetime.datetime.fromisoformat(p["Timestamp"].replace("Z", "+00:00")).timestamp(), p["Maximum"]]
                   for p in json.loads(raw)["Datapoints"]]
json.dump(out, sys.stdout)
EOF
report
