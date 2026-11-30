#!/usr/bin/env bash
# 앱을 정한 JVM 설정의 새 컨테이너로 띄운다 — GC 정지 실험(decisions/ 의 D0)용. 회차마다 새 JVM 에서 시작하게 한다.
# 대상: dev
# 바꾸는 것: 앱 서버의 /opt/wes-prod/docker-compose.jvm.yml · 앱 컨테이너 재생성(30~60초 응답 없음) · 그동안 ASG ReplaceUnhealthy 중지
#
#   scripts/load/app-jvm.sh dev A|B|C|D|D-G|D-H|D-S|D-C|D-M
#   A  지금 배포 설정과 같은 값 (GC 지정 없음 → Serial, 힙 상한 768MB)
#   B  -Xmx448m                                                    (main #274, 10-09)
#   C  -XX:+UseG1GC -Xmx448m                                       (main #286, 10-13)
#   D  G1 · -Xmx320m -Xss512k ReservedCodeCacheSize=128m · MALLOC_ARENA_MAX=2   (main #318, 10-16)
#   D 에서 하나 뺀 설정(어느 항목이 효과를 내는지):
#   D-G  G1 제거(Serial)   D-H  힙 상한 448m 로 되돌림   D-S  -Xss 제거(기본 약 2MB)
#   D-C  코드 캐시 상한 제거(기본 240MB)   D-M  MALLOC_ARENA_MAX 제거(기본 코어×8)
# 모든 설정의 GC 로그에 정지마다 'User · Sys · Real' 을 남긴다 — Real 이 CPU 시간보다 훨씬 길면 디스크를 기다린 것이다.
# 다음 배포는 덮어쓰기 파일을 쓰지 않아 원래 설정으로 돌아간다.
set -euo pipefail
case "${1:-}" in -h|--help) sed -n 2,16p "$0"; exit 0 ;; esac
source "$(dirname "$0")/../lib/env.sh"
cd "$(dirname "$0")/../.."
env_take "${1:-}" && shift || true
env_require
[ "$ENV_TARGET" = "dev" ] || { echo "dev 전용이다." >&2; exit 1; }
export AWS_PAGER=""
PRESET="${1:-}"

GC_LOG="-Xlog:gc,gc+cpu:file=/var/log/spring/gc.log:time,uptime,level,tags:filecount=5,filesize=5m"
OPTS=""; ARENA=""
case "$PRESET" in
  A) OPTS="-XX:MaxRAMPercentage=75" ;;
  B) OPTS="-Xmx448m" ;;
  C) OPTS="-XX:+UseG1GC -Xmx448m" ;;
  D) OPTS="-XX:+UseG1GC -Xmx320m -Xss512k -XX:ReservedCodeCacheSize=128m"; ARENA="2" ;;
  D-G) OPTS="-Xmx320m -Xss512k -XX:ReservedCodeCacheSize=128m"; ARENA="2" ;;
  D-H) OPTS="-XX:+UseG1GC -Xmx448m -Xss512k -XX:ReservedCodeCacheSize=128m"; ARENA="2" ;;
  D-S) OPTS="-XX:+UseG1GC -Xmx320m -XX:ReservedCodeCacheSize=128m"; ARENA="2" ;;
  D-C) OPTS="-XX:+UseG1GC -Xmx320m -Xss512k"; ARENA="2" ;;
  D-M) OPTS="-XX:+UseG1GC -Xmx320m -Xss512k -XX:ReservedCodeCacheSize=128m" ;;
  *) echo "설정은 A|B|C|D|D-G|D-H|D-S|D-C|D-M: ${PRESET:-(없음)}" >&2; exit 1 ;;
esac

OVERRIDE="services:
  wes-api:
    environment:
      - JAVA_TOOL_OPTIONS=$OPTS $GC_LOG"
[ -z "$ARENA" ] || OVERRIDE="$OVERRIDE
      - MALLOC_ARENA_MAX=$ARENA"
B64=$(printf '%s' "$OVERRIDE" | base64 | tr -d '\n')

APP_ID=$(aws ec2 describe-instances --region "$REGION" \
  --filters "Name=tag:Name,Values=$INSTANCE_TAG" "Name=instance-state-name,Values=running" \
  --query 'Reservations[0].Instances[0].InstanceId' --output text)
ASG="$RESOURCE_PREFIX-app"

# 재시작하는 동안 ALB 가 비정상으로 보면 ASG 가 서버를 갈아치운다. 부르는 쪽이 이미 멈춰 두었으면 건드리지 않는다.
SUSPENDED=$(aws autoscaling describe-auto-scaling-groups --region "$REGION" --auto-scaling-group-names "$ASG" \
  --query "AutoScalingGroups[0].SuspendedProcesses[?ProcessName=='ReplaceUnhealthy'].ProcessName" --output text)
if [ -z "$SUSPENDED" ]; then
  aws autoscaling suspend-processes --region "$REGION" --auto-scaling-group-name "$ASG" --scaling-processes ReplaceUnhealthy
  trap 'scripts/load/asg-resume.sh "$ENV_TARGET"' EXIT
fi

REMOTE="set -eu
cd /opt/wes-prod
IMG=\$(docker inspect wes-app --format '{{.Config.Image}}')
export IMAGE_REPOSITORY=\${IMG%:*} IMAGE_TAG=\${IMG##*:} LOKI_URL=unused
rm -f docker-compose.jvm.yml
FILES='-f docker-compose.prod.yml'
if [ -n '$B64' ]; then echo '$B64' | base64 -d > docker-compose.jvm.yml; FILES=\"\$FILES -f docker-compose.jvm.yml\"; fi
docker compose -p wes-prod \$FILES up -d --no-deps --force-recreate --pull never wes-api 2>&1 | tail -2
i=0
until curl -fsS -m 3 http://localhost:8080/actuator/health >/dev/null 2>&1; do
  i=\$((i+1)); [ \$i -lt 60 ] || { echo '앱이 3분 안에 올라오지 않는다'; docker logs --tail 20 wes-app; exit 1; }
  sleep 3
done
docker inspect wes-app --format '{{range .Config.Env}}{{println .}}{{end}}' | grep -E '^(JAVA_TOOL_OPTIONS|MALLOC_ARENA_MAX)='"

CID=$(aws ssm send-command --region "$REGION" --instance-ids "$APP_ID" --document-name AWS-RunShellScript \
  --parameters "$(python3 -c 'import json,sys; print(json.dumps({"commands":[sys.argv[1]]}))' "$REMOTE")" \
  --query Command.CommandId --output text)
aws ssm wait command-executed --region "$REGION" --command-id "$CID" --instance-id "$APP_ID" || true
STATUS=$(aws ssm get-command-invocation --region "$REGION" --command-id "$CID" --instance-id "$APP_ID" --query Status --output text)
aws ssm get-command-invocation --region "$REGION" --command-id "$CID" --instance-id "$APP_ID" --query StandardOutputContent --output text
[ "$STATUS" = "Success" ] || { echo "재시작 실패($STATUS)" >&2; exit 1; }

TG=$(aws elbv2 describe-target-groups --region "$REGION" --names "$ASG" --query 'TargetGroups[0].TargetGroupArn' --output text)
for i in $(seq 1 60); do
  STATE=$(aws elbv2 describe-target-health --region "$REGION" --target-group-arn "$TG" \
    --query "TargetHealthDescriptions[?Target.Id=='$APP_ID'].TargetHealth.State" --output text)
  [ "$STATE" = "healthy" ] && break
  [ "$i" -lt 60 ] || { echo "ALB 에서 healthy 가 되지 않는다($STATE)" >&2; exit 1; }
  sleep 3
done
echo "설정 $PRESET 로 새로 띄웠고 ALB 에서 healthy"
