#!/usr/bin/env bash
# 공개 API 를 로컬에서 AI 분석까지 켠 채로 띄운다: DB → 사전 점검 → bootRun(local 프로필, GPU 워커 대역 · 화질 단계 · LoRA 얼굴 값).
# 대상: local
# 바꾸는 것: 로컬 pg 컨테이너를 띄운다 · 앱이 뜨며 로컬 DB 스키마를 최신으로 올린다(Flyway)
#
#   scripts/local/run-api.sh            # 점검하고 띄운다
#   scripts/local/run-api.sh --check    # 점검만(아무것도 띄우지 않는다)
#
# 설정은 scripts/local/local.env (본보기 local.env.example). 새 AWS 계정이면 scripts/local/aws-setup.sh 를 먼저 돌린다.
set -euo pipefail
WES_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$WES_ROOT"

CHECK_ONLY=false
case "${1:-}" in
  "") ;;
  --check) CHECK_ONLY=true ;;
  -h|--help) sed -n 2,10p "$0"; exit 0 ;;
  *) echo "모르는 옵션: $1" >&2; exit 1 ;;
esac

# shellcheck source=scripts/local/lib/local-env.sh
. "$WES_ROOT/scripts/local/lib/local-env.sh"
local_env "$WES_ROOT"

FAILED=0
ok()   { echo "  [됨]   $1"; }
bad()  { echo "  [안 됨] $1"; FAILED=$((FAILED + 1)); }

echo "점검 (api :$SERVER_PORT · db :$WES_PG_PORT · AI $AI_ROOT)"
if docker info >/dev/null 2>&1; then ok "Docker"; else bad "Docker 가 꺼져 있다"; fi
if lsof -nP -iTCP:"$SERVER_PORT" -sTCP:LISTEN >/dev/null 2>&1; then
  bad "포트 $SERVER_PORT 를 다른 프로그램이 쓴다 — local.env 의 SERVER_PORT 를 바꿀 것"
else ok "포트 $SERVER_PORT"; fi
for mod in embedder score; do
  if [ -x "$AI_ROOT/$mod/.venv/bin/python" ]; then ok "AI $mod 가상환경"
  elif [ -d "$AI_ROOT/$mod" ]; then ok "AI $mod 가상환경 없음 — 첫 분석 때 만든다(수 GB)"
  else bad "AI repo 를 찾지 못했다: $AI_ROOT/$mod"; fi
done
if [ "$SCORE_FACE_SOURCE" = lora ] && [ -x "$AI_ROOT/score/.venv/bin/python" ]; then
  if (cd "$AI_ROOT/score" && HF_HUB_OFFLINE=1 .venv/bin/python -c "from score.infrastructure.runners.face_lora import FaceValueRunner; FaceValueRunner()") >/dev/null 2>&1; then
    ok "LoRA 얼굴 측정기"
  else bad "LoRA 얼굴 측정기를 못 올린다 — transformers 와 DINOv3 캐시(Hugging Face 로그인·승인)를 볼 것"; fi
fi
if ! aws sts get-caller-identity >/dev/null 2>&1; then
  bad "AWS 자격증명이 없거나 만료됐다 — aws configure --profile <이름> 뒤 local.env 의 AWS_PROFILE"
else
  ok "AWS 자격증명"
  NAMES="$(aws ssm get-parameters-by-path --region "$AWS_REGION" --path "$LOCAL_SSM_PREFIX/" --recursive --query 'Parameters[].Name' --output text 2>/dev/null | tr '\t' '\n' || true)"
  for key in $LOCAL_REQUIRED_PARAMS; do
    if printf '%s\n' "$NAMES" | grep -qx "$LOCAL_SSM_PREFIX/$key"; then ok "SSM $key"; else bad "SSM $LOCAL_SSM_PREFIX/$key 가 없다 — scripts/local/aws-setup.sh"; fi
  done
  BUCKET="$(aws ssm get-parameter --region "$AWS_REGION" --name "$LOCAL_BUCKET_PARAM" --query Parameter.Value --output text 2>/dev/null || true)"
  if [ -n "$BUCKET" ] && aws s3api head-bucket --bucket "$BUCKET" >/dev/null 2>&1; then ok "S3 버킷 $BUCKET"; else bad "S3 버킷에 닿지 못한다"; fi
fi

if [ "$FAILED" -gt 0 ]; then echo "$FAILED 개를 먼저 고칠 것." >&2; exit 1; fi
[ "$CHECK_ONLY" = true ] && { echo "모두 됨."; exit 0; }

docker compose -f docker-compose.local.yml up -d --wait postgres 2>/dev/null || docker compose -f docker-compose.local.yml up -d postgres
until docker exec "$WES_PG_CONTAINER" pg_isready -q -U wes -d wes; do sleep 1; done
exec ./gradlew :wes-api:bootRun
