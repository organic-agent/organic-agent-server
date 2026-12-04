package com.soma.wes.photo.fixture

import com.soma.wes.photo.domain.Photo
import com.soma.wes.photo.domain.PhotoAnalysis
import com.soma.wes.photo.domain.PhotoRating
import com.soma.wes.photo.repository.PhotoAnalysisRepository
import com.soma.wes.photo.repository.PhotoRatingRepository
import com.soma.wes.photo.repository.PhotoRepository
import com.soma.wes.support.TestSequence
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZonedDateTime
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

@Component
class PhotoFixture(
    private val photoRepository: PhotoRepository,
    private val photoAnalysisRepository: PhotoAnalysisRepository,
    private val photoRatingRepository: PhotoRatingRepository,
    private val jdbcTemplate: JdbcTemplate,
    private val clock: Clock,
) {

    fun 업로드된_사진(galleryId: Long, count: Int): List<Long> = 사진(galleryId, count, uploaded = true)

    /** 업로드 URL만 발급된 PENDING 상태. 완료 통보가 오지 않은 사진이다. */
    fun 대기중_사진(galleryId: Long, count: Int): List<Long> = 사진(galleryId, count, uploaded = false)

    /**
     * 벡터까지 적재된 사진. 벡터 값은 의미가 없다(전부 같은 방향) — 클러스터 결과를
     * 보는 테스트는 [벡터_적재]로 원하는 벡터를 직접 넣는다.
     */
    fun 임베딩된_사진(galleryId: Long, count: Int): List<Long> =
        업로드된_사진(galleryId, count).onEach { photoId ->
            벡터_적재(photoId, FloatArray(PhotoAnalysis.EMBEDDING_DIMENSION).also { it[0] = 1f })
        }

    /** 사진에 별점을 매긴 상태. 사진당 하나다 — 매긴 사람은 감사용이라 테스트에 의미가 없다. */
    fun 별점(photoId: Long, score: Int, ratedBy: Long): PhotoRating =
        photoRatingRepository.save(PhotoRating.of(photoId = photoId, score = score, ratedBy = ratedBy))

    /** 사진에 벡터를 싣는다. 임베더 Lambda가 분석 행을 UPSERT 하는 것을 흉내 낸다 — 사진 상태는 건드리지 않는다. */
    fun 벡터_적재(photoId: Long, vector: FloatArray): PhotoAnalysis =
        photoAnalysisRepository.saveAndFlush(
            PhotoAnalysis.embeddedBy(photoId = photoId, vector = vector, model = EMBEDDING_MODEL),
        )

    /** score 1단계(GPU 워커·Lambda 폴백)가 피사체·점수를 적재한 것을 흉내 낸다 — 벡터가 이미 있는 사진에만. CLIP 벡터는 쓰지 않는다(V54). */
    fun 점수_적재(photoId: Long) {
        jdbcTemplate.update(
            """
            UPDATE photo_analysis
            SET subjects = 'couple', pipeline_version = 'score-test', analyzed_at = now(), updated_at = now()
            WHERE photo_id = ? AND embedding IS NOT NULL
            """.trimIndent(),
            photoId,
        )
    }

    /** categorize 가 백분위·연사·임베딩 그룹을 적재한 것을 흉내 낸다 — 점수가 이미 있는 사진에만. */
    fun 백분위_적재(photoId: Long, embedGroupId: Int = 1) {
        jdbcTemplate.update(
            """
            UPDATE photo_analysis
            SET technical_pct = 80.0, aesthetic_pct = 70.0, burst_id = 1, burst_rank = 0, embed_group_id = ?, updated_at = now()
            WHERE photo_id = ? AND pipeline_version IS NOT NULL
            """.trimIndent(),
            embedGroupId,
            photoId,
        )
    }

    /**
     * categorize 가 화질 점수 없이 돈 것을 흉내 낸다(#274 2물결) — 폴더용 그룹·연사 묶음만 있고 백분위·순위는 비어 있다.
     * 화질 점수가 다 찬 뒤 rank 모드가 [백분위_적재]처럼 나머지를 채운다.
     */
    fun 그룹만_적재(photoId: Long, embedGroupId: Int = 1) {
        jdbcTemplate.update(
            """
            UPDATE photo_analysis
            SET burst_id = 1, embed_group_id = ?, updated_at = now()
            WHERE photo_id = ? AND pipeline_version IS NOT NULL
            """.trimIndent(),
            embedGroupId,
            photoId,
        )
    }

    /**
     * 점수 없이 폴더에 든 사진 — 폴더가 GPU 점수를 기다리지 않을 때(`categorize-waits-for-score=false`) score 가 아직 집지 않은 상태.
     * 한 번에 계산하는 score(`SCORE_SPLIT=0`)는 1단계 끝 표시와 화질 끝을 함께 쓰므로 둘 다 비어 있다.
     */
    fun 점수_없이_그룹_적재(photoId: Long, embedGroupId: Int = 1) {
        jdbcTemplate.update(
            "UPDATE photo_analysis SET burst_id = 1, embed_group_id = ?, updated_at = now() WHERE photo_id = ? AND pipeline_version IS NULL",
            embedGroupId,
            photoId,
        )
    }

    /** score 2단계(화질 점수)가 끝난 것을 흉내 낸다 — 1단계가 끝난 사진에만. */
    fun 화질점수_적재(photoId: Long) {
        jdbcTemplate.update(
            "UPDATE photo_analysis SET quality_scored_at = now(), updated_at = now() WHERE photo_id = ? AND pipeline_version IS NOT NULL",
            photoId,
        )
    }

    /**
     * 미리보기까지 만들어진 사진. 임베더가 `previews/`를 올리고 키를 적은 상태라 AI 호출 재료가 있다.
     *
     * 미리보기 키를 쓰는 테스트(보정 요청 정제, 비교샷)는 이 사진을 쓴다 — [업로드된_사진]은 아직 키가 없다.
     */
    fun 미리보기_있는_사진(galleryId: Long): Photo {
        val photoId = 업로드된_사진(galleryId, 1).first()
        미리보기_붙이기(photoId)
        return photoRepository.findById(photoId).orElseThrow()
    }

    /**
     * 임베더가 미리보기를 올리고 키를 적은 상태로 만들고 그 키를 돌려준다. 운영에서는 Lambda가 DB에 직접 쓰는
     * 값이라 서버 엔티티에는 쓰는 메서드가 없다. 키를 주지 않으면 Lambda 규칙(`previews/{원본 키}`)을 따른다.
     */
    fun 미리보기_붙이기(photoId: Long, previewKey: String? = null): String {
        jdbcTemplate.update(
            "UPDATE photos SET preview_key = COALESCE(?, 'previews/' || storage_key), version = version + 1, updated_at = now() " +
                "WHERE id = ?",
            previewKey, photoId,
        )
        return checkNotNull(photoRepository.findById(photoId).orElseThrow().previewKey)
    }

    /**
     * score·categorize 가 피사체와 연사 묶음을 적재한 것을 흉내 낸다. 벡터 없이 분석 행만 만든다.
     * categorize 는 모든 사진에 연사 묶음을 매긴다 — 혼자인 사진은 자기 묶음의 대표(순위 0)다. 백분위·그룹도 함께 채운다
     * (`ck_photo_analysis_grouped`·`ck_photo_analysis_ranked`).
     */
    fun 피사체_적재(photoId: Long, subjects: String, burstId: Int, burstRank: Int = 0) {
        jdbcTemplate.update(
            """
            INSERT INTO photo_analysis (photo_id, subjects, technical_pct, aesthetic_pct, burst_id, burst_rank, embed_group_id, created_at, updated_at)
            VALUES (?, ?, 50.0, 50.0, ?, ?, 1, now(), now())
            ON CONFLICT (photo_id) DO UPDATE SET subjects = EXCLUDED.subjects, burst_id = EXCLUDED.burst_id,
                burst_rank = EXCLUDED.burst_rank,
                technical_pct = COALESCE(photo_analysis.technical_pct, EXCLUDED.technical_pct),
                aesthetic_pct = COALESCE(photo_analysis.aesthetic_pct, EXCLUDED.aesthetic_pct),
                embed_group_id = COALESCE(photo_analysis.embed_group_id, EXCLUDED.embed_group_id), updated_at = now()
            """.trimIndent(),
            photoId,
            subjects,
            burstId,
            burstRank,
        )
    }

    /** 메모를 표에 직접 둔다 — `PhotoMemoService.write` 는 개인 갤러리 참여자만 허용해 스튜디오 갤러리 장면에서는 못 쓴다. */
    fun 메모_적재(photoId: Long, userId: Long, content: String = "메모") {
        jdbcTemplate.update(
            "INSERT INTO photo_memos (photo_id, content, updated_by, created_at, updated_at) VALUES (?, ?, ?, now(), now())",
            photoId,
            content,
            userId,
        )
    }

    /** 업로드 완료 통보가 EXIF를 실은 것을 흉내 낸다 — 크기(가로·세로)와 찍은 시각. */
    fun 메타데이터_적재(photoId: Long, width: Int, height: Int, takenAt: LocalDateTime? = null) {
        jdbcTemplate.update("UPDATE photos SET width = ?, height = ?, taken_at = ? WHERE id = ?", width, height, takenAt, photoId)
    }

    /** 임베더·score 가 사진 단위 결정적 실패를 남긴 것을 흉내 낸다. 이 사진은 기대 장수에서 빠진다. */
    fun 분석_실패(photoId: Long, error: String = "DECODE_FAILED") {
        jdbcTemplate.update(
            """
            INSERT INTO photo_analysis (photo_id, error, created_at, updated_at) VALUES (?, ?, now(), now())
            ON CONFLICT (photo_id) DO UPDATE SET error = EXCLUDED.error, updated_at = now()
            """.trimIndent(),
            photoId,
            error,
        )
    }

    private fun 사진(galleryId: Long, count: Int, uploaded: Boolean): List<Long> =
        (1..count).map { index ->
            val photo = Photo(
                galleryId = galleryId,
                storageKey = "galleries/$galleryId/${TestSequence.next()}.jpg",
                originalFileName = "$index.jpg",
                contentType = "image/jpeg",
                displayOrder = index,
            )
            if (uploaded) {
                photo.markUploaded(ZonedDateTime.now(clock))
            }
            photoRepository.save(photo).requiredId
        }

    /** 사진 한도 경계의 대량 배경 데이터. 분석 행 없이 실제 업로드된 사진만 만든다. */
    fun 대량_업로드된_사진(galleryId: Long, count: Int) {
        val sequence = TestSequence.next()
        jdbcTemplate.update(
            """
            INSERT INTO photos (gallery_id, storage_key, original_file_name, content_type, display_order, status, version, created_at, updated_at)
            SELECT ?, 'galleries/' || ? || '/quota-' || ? || '-' || n || '.jpg', n || '.jpg', 'image/jpeg', n, 'UPLOADED', 0, now(), now()
            FROM generate_series(1, ?) AS n
            """.trimIndent(),
            galleryId, galleryId, sequence, count,
        )
    }

    companion object {
        const val EMBEDDING_MODEL = "facebook/dinov3-vitb16-pretrain-lvd1689m"
    }
}
