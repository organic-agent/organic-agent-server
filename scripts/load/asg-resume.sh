#!/usr/bin/env bash
# 회차 동안 멈춘 ASG 의 ReplaceUnhealthy 를 다시 켠다. app-jvm.sh · run.sh 가 끝날 때 부른다.
# 대상: dev
# 바꾸는 것: ASG 인스턴스의 상태 표시와 ReplaceUnhealthy 프로세스
#
#   scripts/load/asg-resume.sh dev
#
# 앱을 다시 띄우는 동안 ASG 가 본 "비정상" 판정은 프로세스를 켜는 순간에도 남아 있을 수 있다. 2026-11-30 에 ALB 가 healthy 가 된
# 직후에 켰다가 멀쩡한 서버가 교체됐다. 그래서 ALB 가 healthy 면 ASG 에 Healthy 를 먼저 알리고 켠다.
# ALB 가 healthy 가 아니면 알리지 않고 켠다 — 정말 고장 난 서버는 ASG 가 바꿔야 한다.
set -euo pipefail
case "${1:-}" in -h|--help) sed -n 2,10p "$0"; exit 0 ;; esac
source "$(dirname "$0")/../lib/env.sh"
env_take "${1:-}" && shift || true
env_require
[ "$ENV_TARGET" = "dev" ] || { echo "dev 전용이다." >&2; exit 1; }
export AWS_PAGER=""
ASG="$RESOURCE_PREFIX-app"

TG=$(aws elbv2 describe-target-groups --region "$REGION" --names "$ASG" --query 'TargetGroups[0].TargetGroupArn' --output text)
IDS=$(aws autoscaling describe-auto-scaling-groups --region "$REGION" --auto-scaling-group-names "$ASG" \
  --query 'AutoScalingGroups[0].Instances[?LifecycleState==`InService`].InstanceId' --output text)
for id in $IDS; do
  state=$(aws elbv2 describe-target-health --region "$REGION" --target-group-arn "$TG" \
    --query "TargetHealthDescriptions[?Target.Id=='$id'].TargetHealth.State" --output text)
  if [ "$state" = "healthy" ]; then
    aws autoscaling set-instance-health --region "$REGION" --instance-id "$id" --health-status Healthy --no-should-respect-grace-period
  else
    echo "$id 가 ALB 에서 $state — 그대로 켠다(교체될 수 있다)" >&2
  fi
done
aws autoscaling resume-processes --region "$REGION" --auto-scaling-group-name "$ASG" --scaling-processes ReplaceUnhealthy
echo "ReplaceUnhealthy 재개"
