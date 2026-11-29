-- 2026-11-29 dev 실험 전 정리. 코드가 쓰지 않거나, 뺀 기능(스튜디오·요금제·보정·제출·관리자)만 쓰던 것을 없앤다.
-- 지운 컬럼에만 걸린 인덱스·CHECK·FK 는 PostgreSQL 이 함께 지운다.

DROP TABLE studio_invites;
DROP TABLE studios;

-- 목록의 "최근 활동순" 정렬 하나를 위해 별점·담기·업로드마다 갱신하던 행. 쓰기 측정에 섞이지 않게 없앤다.
DROP TABLE gallery_activity;
DROP TABLE workspace_activity;

ALTER TABLE ai_recommendations
    DROP COLUMN accepted_at,
    DROP COLUMN unselected_at,
    DROP COLUMN accept_mode;

ALTER TABLE photo_analysis
    DROP COLUMN face_boxes;

ALTER TABLE galleries
    DROP COLUMN plan_type,
    DROP COLUMN plan_max_photo_count,
    DROP COLUMN plan_expires_at,
    DROP COLUMN max_retouch_round_count,
    DROP COLUMN retouch_confirmed_at,
    DROP COLUMN archived_until,
    DROP COLUMN workflow_status;

ALTER TABLE photo_selections
    DROP COLUMN submitted_at,
    DROP COLUMN submitted_by_user_id,
    DROP COLUMN deleted_at;

ALTER TABLE users
    DROP COLUMN suspended_at,
    DROP COLUMN deleted_at;

-- 아래 표들은 행을 바로 지우므로 deleted_at 이 채워진 적이 없다.
ALTER TABLE workspaces DROP COLUMN deleted_at;
ALTER TABLE workspace_members DROP COLUMN deleted_at;
ALTER TABLE gallery_members DROP COLUMN deleted_at;
ALTER TABLE concept_folders DROP COLUMN deleted_at;

-- 작업을 나눠 주는 방식(D2)은 정하지 않았다. 정한 뒤 필요한 컬럼을 새 마이그레이션으로 더한다.
ALTER TABLE analysis_jobs
    DROP COLUMN dispatched_at,
    DROP COLUMN attempts,
    DROP COLUMN progress_count,
    DROP COLUMN progress_at,
    DROP COLUMN categorizing_at,
    DROP COLUMN materialize_attempts;
