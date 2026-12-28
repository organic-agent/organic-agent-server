#!/usr/bin/env bash
# scripts/local/local.env 를 읽어 로컬 실행 값을 export 한다. run-api.sh · aws-setup.sh 가 source 한다.
# 대상: local
# 바꾸는 것: 없음(환경변수만 정한다)
#
#   . scripts/local/lib/local-env.sh && local_env "$WES_ROOT"

# 앱이 뜨려면 Parameter Store /wes/local/ 에 있어야 하는 키. DB 접속 정보는 아래에서 환경변수로 넘겨 여기 없다.
# shellcheck disable=SC2034
LOCAL_REQUIRED_PARAMS="app.storage.bucket jwt.secret \
spring.security.oauth2.client.registration.google.client-id \
spring.security.oauth2.client.registration.kakao.client-id \
spring.security.oauth2.client.registration.naver.client-id"

local_env() {
  local wes_root="$1" line key
  # 환경별 이름은 scripts/lib/env.sh 에만 적는다.
  LOCAL_SSM_PREFIX="$(source "$1/scripts/lib/env.sh" && env_value_of local SSM_PREFIX)"
  LOCAL_BUCKET_PARAM="$(source "$1/scripts/lib/env.sh" && env_value_of local BUCKET_PARAM)"
  local file="$wes_root/scripts/local/local.env"
  if [ -f "$file" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in ''|\#*) continue ;; esac
      key="${line%%=*}"
      # 이미 있는 환경변수가 이긴다.
      if [ -z "${!key:-}" ]; then export "$key=${line#*=}"; fi
    done < "$file"
  fi
  export AWS_REGION="${AWS_REGION:-ap-northeast-2}"
  export AI_ROOT="${AI_ROOT:-$wes_root/../../organic-agent-ai}"
  export SERVER_PORT="${SERVER_PORT:-8080}"
  export WES_PG_PORT="${WES_PG_PORT:-5432}"
  export WES_PG_CONTAINER="${WES_PG_CONTAINER:-wes-postgres-local}"
  export SCORE_FACE_SOURCE="${SCORE_FACE_SOURCE:-lora}"

  # 로그 · pid · 내려받은 사진을 작업 폴더마다 따로 둔다. 공용 임시 폴더를 쓰면 나란히 띄운 다른 서버의 pid 를 보고
  # "아직 돈다"며 분석을 띄우지 않거나, 같은 갤러리 번호의 사진을 섞는다.
  export WES_LOCAL_TMP="${WES_LOCAL_TMP:-$wes_root/build/local-run}"
  mkdir -p "$WES_LOCAL_TMP"
  export SCORE_WORK="${SCORE_WORK:-$WES_LOCAL_TMP/score}"
  export CATEGORIZE_WORK="${CATEGORIZE_WORK:-$WES_LOCAL_TMP/categorize}"
  export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Djava.io.tmpdir=$WES_LOCAL_TMP"

  # 앱(Spring)이 읽는 값 — 환경변수가 Parameter Store 와 yml 을 이긴다.
  export SPRING_PROFILES_ACTIVE=local
  export SPRING_DATASOURCE_URL="jdbc:postgresql://localhost:$WES_PG_PORT/wes"
  export SPRING_DATASOURCE_USERNAME=wes
  export SPRING_DATASOURCE_PASSWORD=wes
  # 운영처럼 GPU 워커 대역(scripts/local/gpu)이 점수를 내고, 다 차면 순위까지 간다. 끄면 폴백 score.sh 만 돈다.
  export APP_ANALYSIS_GPU_ENABLED="${APP_ANALYSIS_GPU_ENABLED:-true}"
  export APP_ANALYSIS_QUALITYSTAGE_ENABLED="${APP_ANALYSIS_QUALITYSTAGE_ENABLED:-true}"
}
