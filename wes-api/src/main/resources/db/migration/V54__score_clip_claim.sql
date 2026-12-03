-- score 1단계(CLIP · 미학 · 피사체)도 계산하는 동안 행 잠금을 쥐지 않게 하고(2단계 V41 과 같은 찜 방식), 1단계의 끝 표시를
-- clip_embedding(벡터)에서 pipeline_version 으로 옮긴다. score 는 이제 CLIP 벡터를 저장하지 않는다.
--
-- 잠금: GPU 워커는 1단계 사진 32장을 FOR UPDATE 로 잠근 채 내려받고 계산했다. 폴더가 1단계 끝을 기다릴 때는 categorize 와
-- 겹치지 않았지만, 폴더를 DINOv3 뒤 바로 만들면(categorize-waits-for-score=false) categorize 의 폴더 묶음 쓰기가 그 잠금을 기다린다 —
-- dev GPU 1대 · 갤러리 5개 동시 측정에서 7,189행 쓰기가 1~2초 → 5~40초였다(#274 R-2-1 에서 2단계가 겪은 일과 같다).
--
--   clip_claimed_at : 1단계를 계산하려고 워커가 집은 시각. score 가 찍고 결과를 쓸 때 지운다. 이 시각이 오래되면(워커가 죽음)
--                     다른 워커가 다시 집는다. 이 서버는 읽지 않는다.
--
-- 끝 표시: 저장된 CLIP 벡터를 읽는 기능이 남아 있지 않다 — 라벨 다시 계산(photo_labels)은 V50, 선호 가중치(preference_models)는
-- V33 에서 지웠고, 벡터는 "1단계 끝" 표시로만 쓰였다. pipeline_version 은 score 1단계만 쓰는 칸이고 지금까지 벡터와 같은 문장에서
-- 함께 쓰였다 — 두 칸의 NULL 여부가 같으므로 백필하지 않는다(배포 전 확인 쿼리는 PR 본문).
--
-- 옛 score(벡터를 쓰고 clip_embedding 으로 집는다)와 함께 돌아도 맞는 파일이다 — 칸과 인덱스를 더하기만 한다. 배포 순서는
-- 이 서버 → AI score · categorize. clip_embedding 칸과 옛 인덱스 둘(idx_photo_analysis_unscored ·
-- idx_photo_analysis_quality_unscored)은 새 score 가 돈 뒤 따로 지운다.

ALTER TABLE photo_analysis ADD COLUMN clip_claimed_at TIMESTAMP(6) WITH TIME ZONE;

-- 1단계 대기 — GPU 워커의 1단계 집기, 이 서버의 대기 수 세기 · score 폴백 대상 찾기가 여기서 출발한다(V15 idx_photo_analysis_unscored 를 대신한다).
CREATE INDEX idx_photo_analysis_score_pending ON photo_analysis (photo_id)
    WHERE pipeline_version IS NULL AND error IS NULL;

-- 2단계 대기 — V40 idx_photo_analysis_quality_unscored 를 대신한다.
CREATE INDEX idx_photo_analysis_quality_pending ON photo_analysis (photo_id)
    WHERE pipeline_version IS NOT NULL AND quality_scored_at IS NULL AND error IS NULL;
