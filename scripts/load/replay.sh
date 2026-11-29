#!/usr/bin/env bash
# 업로드 재생 — 실제 업로드 기록의 도착 시각표대로 dev 개인 갤러리 N개에 사진을 도착시키고, 끝나면 분석을 요청한다.
# 대상: dev
# 바꾸는 것: dev DB(갤러리·사진 행) · dev 버킷 사진 복사본 · 분석 실행기가 붙어 있으면 그 과금
#
#   scripts/load/replay.sh dev --label U-1 --user-id U                          # 단건
#   scripts/load/replay.sh dev --label U-2 --count 5 --user-id U                # 5개 동시
#   scripts/load/replay.sh dev --label U-3 --count 5 --stagger 60 --user-id U   # 1분 간격
#   scripts/load/replay.sh dev --label smoke --limit 200 --user-id U            # 앞 200장만 (도구 확인)
#
#   --timetable  기본 docs/experiments/load-seed/48-timetable.json (gitignore — 이 노트북에만 있다)
#   U = 갤러리를 갖게 될 dev 사용자. seed.sh 를 돌렸다면 docs/experiments/load-seed/dev-pairs.txt 의 첫 열
#   시각표의 사진은 dev 버킷 load-seed/48/ 에 있어야 한다. 새로 만드는 도구는 main 의 scripts/load/upload/seed-dev.sh 다.
set -euo pipefail
case "${1:-}" in -h|--help) sed -n 2,14p "$0"; exit 0 ;; esac
source "$(dirname "$0")/../lib/env.sh"
cd "$(dirname "$0")/../.."
env_take "${1:-}" && shift || true
env_require
[ "$ENV_TARGET" = "dev" ] || { echo "dev 전용이다(쓰기)." >&2; exit 1; }
TT="docs/experiments/load-seed/48-timetable.json"
ARGS=()
while [ $# -gt 0 ]; do
  case "$1" in
    --timetable) TT="$2"; shift ;;
    -h|--help) sed -n 2,14p "$0"; exit 0 ;;
    *) ARGS+=("$1") ;;
  esac
  shift
done
[ -f "$TT" ] || { echo "시각표가 없다: $TT" >&2; exit 1; }
source scripts/load/lib/venv.sh
exec "$REPLAY_PY" scripts/load/replay.py --timetable "$TT" --api "$API_BASE" --ssm-prefix "$SSM_PREFIX" "${ARGS[@]+"${ARGS[@]}"}"
