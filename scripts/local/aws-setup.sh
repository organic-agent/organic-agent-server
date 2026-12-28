#!/usr/bin/env bash
# 새 AWS 계정에 로컬 실행용 자원을 만든다: 사진 버킷(비공개 + localhost CORS)과 Parameter Store /wes/local/ 의 필수 키.
# 대상: local
# 바꾸는 것: AWS S3 버킷 하나 · SSM /wes/local/* (이미 있는 키는 건드리지 않는다)
#
#   scripts/local/aws-setup.sh            # 무엇을 만들지 보기만 한다
#   scripts/local/aws-setup.sh --apply    # 만든다
#
# OAuth 클라이언트는 자리만 채운 가짜 값이다 — 앱은 뜨지만 소셜 로그인은 안 된다. 실제 값은 SSM 에서 직접 바꾼다.
# 인프라 저장소(terraform)로 만든 계정이면 버킷은 module.storage_local 이 이미 만들었으니 빠진 키만 채워진다.
set -euo pipefail
WES_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# shellcheck source=scripts/local/lib/local-env.sh
. "$WES_ROOT/scripts/local/lib/local-env.sh"
local_env "$WES_ROOT"

APPLY=false
case "${1:-}" in
  "") ;;
  --apply) APPLY=true ;;
  -h|--help) sed -n 2,11p "$0"; exit 0 ;;
  *) echo "모르는 옵션: $1" >&2; exit 1 ;;
esac

ACCOUNT="$(aws sts get-caller-identity --query Account --output text)" || { echo "AWS 자격증명을 먼저 정할 것(local.env 의 AWS_PROFILE)." >&2; exit 1; }
echo "계정 $ACCOUNT · 리전 $AWS_REGION · $([ "$APPLY" = true ] && echo '만든다' || echo '보기만 한다(--apply 로 만든다)')"

param_exists() { aws ssm get-parameter --region "$AWS_REGION" --name "$LOCAL_SSM_PREFIX/$1" >/dev/null 2>&1; }
# 값은 임시 파일로 넘긴다 — 명령 줄(ps)과 화면에 비밀이 남지 않게.
put_param() {
  local key="$1" type="$2" value="$3" tmp
  if param_exists "$key"; then echo "  있음  $key"; return; fi
  echo "  만듦  $key ($type)"
  [ "$APPLY" = true ] || return 0
  tmp="$(mktemp)"; chmod 600 "$tmp"; printf '%s' "$value" > "$tmp"
  aws ssm put-parameter --region "$AWS_REGION" --name "$LOCAL_SSM_PREFIX/$key" --type "$type" --value "file://$tmp" >/dev/null
  rm -f "$tmp"
}

BUCKET="wes-local-photos-$ACCOUNT"
if param_exists app.storage.bucket; then
  BUCKET="$(aws ssm get-parameter --region "$AWS_REGION" --name "$LOCAL_BUCKET_PARAM" --query Parameter.Value --output text)"
fi
if aws s3api head-bucket --bucket "$BUCKET" >/dev/null 2>&1; then echo "  있음  버킷 $BUCKET"
else
  echo "  만듦  버킷 $BUCKET (공개 차단 · localhost CORS)"
  if [ "$APPLY" = true ]; then
    aws s3api create-bucket --region "$AWS_REGION" --bucket "$BUCKET" --create-bucket-configuration "LocationConstraint=$AWS_REGION" >/dev/null
    aws s3api put-public-access-block --bucket "$BUCKET" --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
    aws s3api put-bucket-cors --bucket "$BUCKET" --cors-configuration '{"CORSRules":[{"AllowedOrigins":["http://localhost:3000"],"AllowedMethods":["GET","PUT","HEAD"],"AllowedHeaders":["*"],"ExposeHeaders":["ETag"],"MaxAgeSeconds":3000}]}'
  fi
fi

put_param app.storage.bucket String "$BUCKET"
put_param jwt.secret SecureString "$(openssl rand -hex 48)"
R=spring.security.oauth2.client.registration
for provider in google kakao naver; do
  put_param "$R.$provider.client-id" String "local-placeholder"
  put_param "$R.$provider.client-secret" SecureString "local-placeholder"
  put_param "$R.$provider.redirect-uri" String "http://localhost:3000/login/oauth2/code/$provider"
  put_param "$R.$provider.authorization-grant-type" String authorization_code
done
put_param "$R.google.scope" String "profile,email"
put_param "$R.kakao.scope" String "profile_nickname,account_email"
put_param "$R.kakao.client-authentication-method" String client_secret_post
put_param "$R.naver.scope" String "nickname,email"
echo "끝. 폴더 이름 짓기에는 Bedrock(us-east-1)의 Claude Sonnet 4.6 사용 권한이 따로 필요하다."
