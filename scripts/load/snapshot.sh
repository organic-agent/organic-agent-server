#!/usr/bin/env bash
# 회차 조건 — 어떤 코드·기계·설정으로 쟀는지 찍는다. run.sh 가 회차마다 불러 conditions.txt 로 남긴다.
# 대상: dev
# 바꾸는 것: 없음(읽기 전용)
#
#   scripts/load/snapshot.sh dev
set -euo pipefail
case "${1:-}" in -h|--help) sed -n 2,6p "$0"; exit 0 ;; esac
source "$(dirname "$0")/../lib/env.sh"
env_take "${1:-}" || true
env_require
[ "$ENV_TARGET" = "dev" ] || { echo "dev 전용이다." >&2; exit 1; }
export AWS_PAGER=""

param() {
  aws ssm get-parameter --region "$REGION" --name "$SSM_PREFIX/$1" --query Parameter.Value --output text 2>/dev/null || echo "(없음)"
}

echo "시각        $(TZ=Asia/Seoul date '+%Y-%m-%d %H:%M:%S KST')"
echo "배포 이미지 $(param app.deploy.image-tag)"
echo "로컬 코드   $(git -C "$(dirname "$0")" rev-parse --short HEAD) (대본의 버전. 서버 코드는 배포 이미지가 기준)"
echo
echo "[앱]"
aws autoscaling describe-auto-scaling-groups --region "$REGION" --auto-scaling-group-names "$RESOURCE_PREFIX-app" \
  --query 'AutoScalingGroups[0].{min:MinSize,max:MaxSize,desired:DesiredCapacity}' --output text \
  | awk '{print "  ASG desired/max/min  " $0}'
IDS=$(aws ec2 describe-instances --region "$REGION" \
  --filters "Name=tag:Name,Values=$INSTANCE_TAG" "Name=instance-state-name,Values=running" \
  --query 'Reservations[].Instances[].InstanceId' --output text)
for id in $IDS; do
  type=$(aws ec2 describe-instances --region "$REGION" --instance-ids "$id" --query 'Reservations[0].Instances[0].InstanceType' --output text)
  credit=$(aws ec2 describe-instance-credit-specifications --region "$REGION" --instance-ids "$id" --query 'InstanceCreditSpecifications[0].CpuCredits' --output text)
  echo "  $id  $type  CPU 크레딧 $credit"
done
APP_ID=${IDS%%[[:space:]]*}
CID=$(aws ssm send-command --region "$REGION" --instance-ids "$APP_ID" --document-name AWS-RunShellScript \
  --parameters "$(python3 -c 'import json,sys; print(json.dumps({"commands":[sys.argv[1]]}))' "docker inspect wes-app --format '{{range .Config.Env}}{{println .}}{{end}}' | grep -E '^(JAVA_TOOL_OPTIONS|MALLOC_ARENA_MAX)=' | sed 's/ -Xlog:[^ ]*//'; docker inspect wes-app --format '앱 시작 {{.State.StartedAt}}'")" \
  --query Command.CommandId --output text)
aws ssm wait command-executed --region "$REGION" --command-id "$CID" --instance-id "$APP_ID"
aws ssm get-command-invocation --region "$REGION" --command-id "$CID" --instance-id "$APP_ID" --query StandardOutputContent --output text | sed '/^$/d; s/^/  /'
echo
echo "[DB]"
aws rds describe-db-instances --region "$REGION" --db-instance-identifier "$DB_IDENTIFIER" \
  --query 'DBInstances[0].[DBInstanceClass,EngineVersion,DBInstanceStatus]' --output text | awk '{print "  " $0}'
echo
echo "[설정]"
for name in spring.datasource.hikari.maximum-pool-size app.storage.preview-cdn.enabled; do
  echo "  $name = $(param "$name")"
done
