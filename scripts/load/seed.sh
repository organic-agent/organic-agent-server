#!/usr/bin/env bash
# 측정용 데이터 — 개인 갤러리·사진 행·부부 사용자를 DB에 직접 만든다. 운영 데이터도 실제 사진도 쓰지 않는다(S3 객체 없음).
# 대상: local | dev
# 바꾸는 것: DB 의 seed 행(provider_id 가 'load-seed-' 인 사용자와 그 작업공간·갤러리) · docs/experiments/load-seed/<env>-pairs.txt
#
#   scripts/load/seed.sh dev [--galleries 200] [--photos 500] [--selected 30]
#   scripts/load/seed.sh dev --reset          # seed 행만 지우고 끝
#
#   dev 는 다른 터미널에서 scripts/dev-tools/db-tunnel.sh dev 를 먼저 띄운다.
#   --galleries  갤러리 수. 갤러리마다 사용자 2명(소유자·파트너)이라 가상 사용자는 2 × 갤러리까지 겹치지 않는다
#   --photos     갤러리당 사진 수. 500 이면 사진 목록(200장씩)이 3페이지
#   --selected   갤러리당 미리 담아 둘 장수(셀렉 조회가 서명 주소를 만드는 장수). 측정 근거가 없는 가정값
set -euo pipefail
case "${1:-}" in -h|--help) sed -n 2,13p "$0"; exit 0 ;; esac
source "$(dirname "$0")/../lib/env.sh"
cd "$(dirname "$0")/../.."
env_take "${1:-}" && shift || true
env_require
[ "$ENV_TARGET" != "prod" ] || { echo "운영에는 쓰지 않는다." >&2; exit 1; }

GALLERIES=200; PHOTOS=500; SELECTED=30; RESET="false"
while [ $# -gt 0 ]; do
  case "$1" in
    --galleries) GALLERIES="$2"; shift ;;
    --photos) PHOTOS="$2"; shift ;;
    --selected) SELECTED="$2"; shift ;;
    --reset) RESET="true" ;;
    -h|--help) sed -n 2,13p "$0"; exit 0 ;;
    *) echo "알 수 없는 인자: $1" >&2; exit 1 ;;
  esac
  shift
done
for n in "$GALLERIES" "$PHOTOS" "$SELECTED"; do
  [[ "$n" =~ ^[0-9]+$ ]] || { echo "숫자가 아니다: $n" >&2; exit 1; }
done
[ "$GALLERIES" -ge 1 ] && [ "$GALLERIES" -le 4999 ] || { echo "--galleries 는 1~4999" >&2; exit 1; }
[ "$SELECTED" -le "$PHOTOS" ] || { echo "--selected 는 --photos 이하" >&2; exit 1; }
env_db_connect

db() {
  PGPASSWORD="$DB_PASSWORD" docker run --rm -i -e PGPASSWORD -e PGCLIENTENCODING=UTF8 pgvector/pgvector:pg16 \
    psql -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$DB_NAME" -v ON_ERROR_STOP=1 -q -X -At "$@"
}

PAIRS="docs/experiments/load-seed/$ENV_NAME-pairs.txt"
EXISTING=$(db -c "SELECT count(*) FROM users WHERE provider_id LIKE 'load-seed-%'")

if [ "$RESET" = "true" ]; then
  echo "$ENV_NAME/$DB_NAME 의 seed 사용자 $EXISTING 명과 그 갤러리를 지운다."
  db <<'SQL'
BEGIN;
CREATE TEMP TABLE su ON COMMIT DROP AS SELECT id FROM users WHERE provider_id LIKE 'load-seed-%';
CREATE TEMP TABLE sw ON COMMIT DROP AS SELECT id FROM workspaces WHERE personal_owner_user_id IN (SELECT id FROM su);
CREATE TEMP TABLE sg ON COMMIT DROP AS SELECT id FROM galleries WHERE workspace_id IN (SELECT id FROM sw);
CREATE TEMP TABLE sp ON COMMIT DROP AS SELECT id FROM photos WHERE gallery_id IN (SELECT id FROM sg);
CREATE TEMP TABLE ss ON COMMIT DROP AS SELECT id FROM photo_selections WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM photo_ratings WHERE photo_id IN (SELECT id FROM sp);
DELETE FROM ai_recommendations WHERE selection_id IN (SELECT id FROM ss);
DELETE FROM ai_selection_jobs WHERE selection_id IN (SELECT id FROM ss);
DELETE FROM photo_selection_items WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM detail_folder_assignments WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM detail_folder_merge_photos WHERE merge_id IN (SELECT id FROM detail_folder_merges WHERE gallery_id IN (SELECT id FROM sg));
DELETE FROM detail_folder_merges WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM detail_folders WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM concept_folders WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM concept_assignments WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM analysis_job_events WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM analysis_jobs WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM photo_analysis WHERE photo_id IN (SELECT id FROM sp);
DELETE FROM photos WHERE id IN (SELECT id FROM sp);
DELETE FROM photo_selections WHERE id IN (SELECT id FROM ss);
DELETE FROM gallery_invites WHERE gallery_id IN (SELECT id FROM sg);
DELETE FROM gallery_members WHERE gallery_id IN (SELECT id FROM sg) OR user_id IN (SELECT id FROM su);
DELETE FROM galleries WHERE id IN (SELECT id FROM sg);
DELETE FROM workspace_members WHERE workspace_id IN (SELECT id FROM sw) OR user_id IN (SELECT id FROM su);
DELETE FROM workspaces WHERE id IN (SELECT id FROM sw);
DELETE FROM refresh_tokens WHERE user_id IN (SELECT id FROM su);
DELETE FROM users WHERE id IN (SELECT id FROM su);
COMMIT;
VACUUM ANALYZE;
SQL
  rm -f "$PAIRS"
  echo "지움."
  exit 0
fi

[ "$EXISTING" = "0" ] || { echo "seed 데이터가 이미 있다(사용자 $EXISTING 명). 다시 만들려면 먼저 --reset." >&2; exit 1; }
echo "$ENV_NAME/$DB_NAME 에 갤러리 $GALLERIES 개 × 사진 $PHOTOS 장, 사용자 $((GALLERIES * 2)) 명을 만든다."

db -v galleries="$GALLERIES" -v photos="$PHOTOS" -v selected="$SELECTED" <<'SQL'
BEGIN;
INSERT INTO users (provider, provider_id, nickname, role, version, created_at, updated_at)
SELECT 'GOOGLE', 'load-seed-' || lpad(n::text, 4, '0'), '부하 ' || n, 'USER', 0, now(), now()
FROM generate_series(1, :galleries * 2) n;

-- k 번째 갤러리의 소유자는 2k-1 번, 파트너는 2k 번 사용자다.
CREATE TEMP TABLE seed ON COMMIT DROP AS
SELECT (n + 1) / 2 AS k, u.id AS user_id, n % 2 = 1 AS is_owner
FROM generate_series(1, :galleries * 2) n
JOIN users u ON u.provider = 'GOOGLE' AND u.provider_id = 'load-seed-' || lpad(n::text, 4, '0');

INSERT INTO workspaces (type, name, personal_owner_user_id, version, created_at, updated_at)
SELECT 'PERSONAL', '부하 ' || k, user_id, 0, now(), now() FROM seed WHERE is_owner ORDER BY k;

INSERT INTO workspace_members (workspace_id, user_id, role, version, created_at, updated_at)
SELECT w.id, s.user_id, CASE WHEN s.is_owner THEN 'OWNER' ELSE 'MEMBER' END, 0, now(), now()
FROM seed s
JOIN seed o ON o.k = s.k AND o.is_owner
JOIN workspaces w ON w.personal_owner_user_id = o.user_id;

INSERT INTO galleries (workspace_id, created_by_user_id, title, status, stage, shoot_type,
                       photo_organization_required, folders_saved_at, version, created_at, updated_at)
SELECT w.id, o.user_id, '[부하] ' || o.k, 'OPEN', 'SELECTION_IN_PROGRESS', 'CEREMONY', true, now(), 0, now(), now()
FROM seed o JOIN workspaces w ON w.personal_owner_user_id = o.user_id
WHERE o.is_owner ORDER BY o.k;

CREATE TEMP TABLE g ON COMMIT DROP AS
SELECT ga.id FROM galleries ga JOIN seed o ON o.user_id = ga.created_by_user_id AND o.is_owner;

INSERT INTO photo_selections (gallery_id, status, version, created_at, updated_at)
SELECT id, 'SELECTING', 0, now(), now() FROM g;

-- 주소는 미리보기 키로 서명한다(previewKey ?: storageKey). CDN 쿠키가 갤러리 경로만 열도록 경로에 갤러리 번호를 둔다.
INSERT INTO photos (gallery_id, storage_key, original_file_name, display_order, status, content_type, preview_key,
                    taken_at, width, height, uploaded_at, version, created_at, updated_at)
SELECT g.id, 'galleries/' || g.id || '/load-' || n || '.jpg', 'load-' || n || '.jpg', n, 'UPLOADED', 'image/jpeg',
       'previews/galleries/' || g.id || '/load-' || n || '.jpg',
       timestamp '2026-10-01 10:00' + n * interval '1 second', 2048, 1365, now(), 0, now(), now()
FROM g CROSS JOIN generate_series(1, :photos) n;

INSERT INTO photo_selection_items (gallery_id, selection_id, photo_id, sort_order, version, created_at, updated_at)
SELECT p.gallery_id, s.id, p.id, p.display_order, 0, now(), now()
FROM photos p
JOIN g ON g.id = p.gallery_id
JOIN photo_selections s ON s.gallery_id = p.gallery_id
WHERE p.display_order <= :selected;

-- 컨셉 4 × 장면 4. 갤러리를 열 때 부르는 폴더 조회가 빈 응답이 되지 않게 한다.
INSERT INTO concept_folders (gallery_id, name, sort_order, created_source, version, created_at, updated_at)
SELECT g.id, '컨셉 ' || c, c, 'AI', 0, now(), now() FROM g CROSS JOIN generate_series(1, 4) c;

INSERT INTO detail_folders (gallery_id, concept_folder_id, name, sort_order, created_source, version, created_at, updated_at)
SELECT cf.gallery_id, cf.id, '장면 ' || d, d, 'AI', 0, now(), now()
FROM concept_folders cf JOIN g ON g.id = cf.gallery_id CROSS JOIN generate_series(1, 4) d;

CREATE TEMP TABLE slot ON COMMIT DROP AS
SELECT df.gallery_id, df.id AS detail_id,
       row_number() OVER (PARTITION BY df.gallery_id ORDER BY cf.sort_order, df.sort_order) - 1 AS n
FROM detail_folders df JOIN concept_folders cf ON cf.id = df.concept_folder_id JOIN g ON g.id = df.gallery_id;

INSERT INTO detail_folder_assignments (gallery_id, photo_id, detail_folder_id, assigned_source, assigned_at,
                                       version, created_at, updated_at)
SELECT p.gallery_id, p.id, slot.detail_id, 'AI', now(), 0, now(), now()
FROM photos p JOIN slot ON slot.gallery_id = p.gallery_id AND slot.n = (p.display_order - 1) % 16;
COMMIT;
ANALYZE;
SQL

mkdir -p "$(dirname "$PAIRS")"
# 갤러리 순으로 늘어놓는다 — k6 가 차례대로 사람을 넣으므로 부부 두 사람이 같이 들어온다.
db -c "
  SELECT u.id || ' ' || u.provider_id || ' ' || g.id
  FROM galleries g
  JOIN workspace_members m ON m.workspace_id = g.workspace_id
  JOIN users u ON u.id = m.user_id AND u.provider_id LIKE 'load-seed-%'
  ORDER BY g.id, u.id" > "$PAIRS"

db -F' ' -c "
  SELECT '갤러리', count(*) FROM galleries WHERE title LIKE '[부하] %'
  UNION ALL SELECT '사진', count(*) FROM photos p JOIN galleries g ON g.id = p.gallery_id WHERE g.title LIKE '[부하] %'
  UNION ALL SELECT '담긴 사진', count(*) FROM photo_selection_items i JOIN galleries g ON g.id = i.gallery_id WHERE g.title LIKE '[부하] %'"
echo "사용자 $(wc -l < "$PAIRS" | tr -d ' ') 명 → $PAIRS"
