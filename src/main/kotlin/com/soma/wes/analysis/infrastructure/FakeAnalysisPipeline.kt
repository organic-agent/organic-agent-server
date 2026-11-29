package com.soma.wes.analysis.infrastructure

import com.soma.wes.analysis.domain.AnalysisFailureCode
import com.soma.wes.analysis.domain.AnalysisJob
import com.soma.wes.analysis.domain.AnalysisJobEventType
import com.soma.wes.analysis.domain.ConceptAssignment
import com.soma.wes.analysis.repository.AnalysisJobRepository
import com.soma.wes.analysis.repository.ConceptAssignmentRepository
import com.soma.wes.analysis.support.AnalysisJobEventRecorder
import com.soma.wes.folder.exception.FolderErrorCode
import com.soma.wes.folder.exception.FolderException
import com.soma.wes.folder.support.AiFolderMaterializer
import com.soma.wes.photo.domain.PhotoAnalysis
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.ZonedDateTime
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * **가짜 분석 결과.** 새 사진을 올린 순서대로 [GROUP_SIZE]장씩 한 장면, [BURST_SIZE]장씩 한 연사로 묶고 점수와 벡터는 난수다.
 * 사진 내용을 보지 않으므로 추천·분류 품질을 평가하는 데 쓰면 안 된다. 행에는 `pipeline_version = 'fake-v1'`이 남는다.
 * 난수의 씨앗이 사진·장면 번호라 같은 사진은 다시 돌려도 같은 값이다.
 */
@Component
class FakeAnalysisPipeline(
    private val jdbcTemplate: JdbcTemplate,
    private val analysisJobRepository: AnalysisJobRepository,
    private val conceptAssignmentRepository: ConceptAssignmentRepository,
    private val folderMaterializer: AiFolderMaterializer,
    private val eventRecorder: AnalysisJobEventRecorder,
    private val transaction: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun run(jobId: Long, galleryId: Long) {
        try {
            transaction.executeWithoutResult {
                val job = analysisJobRepository.findById(jobId).orElse(null) ?: return@executeWithoutResult
                if (!job.status.isActive) return@executeWithoutResult
                writeResults(job)
                analysisJobRepository.startCategorizing(jobId, now())
            }
            materialize(galleryId)
            transaction.executeWithoutResult {
                if (analysisJobRepository.finish(jobId, now()) == 1) {
                    eventRecorder.record(jobId, galleryId, AnalysisJobEventType.DONE)
                    log.info("event=analysis.done job={} gallery={} runner=fake", jobId, galleryId)
                }
            }
        } catch (e: Exception) {
            log.error("event=analysis.failed job={} gallery={} runner=fake", jobId, galleryId, e)
            analysisJobRepository.fail(jobId, AnalysisJob.trimError(e.toString()), AnalysisFailureCode.FOLDER_FAILED, now())
        }
    }

    /** 새 사진 없이 다시 분석하면 담을 사진이 없다 — 폴더는 그대로 두고 잡만 끝낸다. */
    private fun materialize(galleryId: Long) {
        try {
            folderMaterializer.materialize(galleryId)
        } catch (e: FolderException) {
            if (e.errorCode != FolderErrorCode.NO_PHOTOS_TO_ORGANIZE) throw e
        }
    }

    private fun writeResults(job: AnalysisJob) {
        val newPhotoIds = jdbcTemplate.queryForList(
            """
            SELECT p.id FROM photos p LEFT JOIN photo_analysis a ON a.photo_id = p.id
            WHERE p.gallery_id = ? AND p.status = 'UPLOADED' AND p.deleted_at IS NULL
              AND a.technical_pct IS NULL AND a.error IS NULL
            ORDER BY p.id
            """.trimIndent(),
            Long::class.java,
            job.galleryId,
        ).filterNotNull()
        // 새 사진의 장면·연사 번호는 기존 번호 다음부터 매긴다 — 겹치면 이미 정리한 폴더에 섞여 들어간다.
        val firstGroup = nextNumber("embed_group_id", job.galleryId)
        val firstBurst = nextNumber("burst_id", job.galleryId)
        newPhotoIds.withIndex().chunked(WRITE_CHUNK).forEach { chunk ->
            jdbcTemplate.batchUpdate(
                UPSERT,
                chunk.map { (index, photoId) ->
                    rowOf(photoId, group = firstGroup + index / GROUP_SIZE, burst = firstBurst + index / BURST_SIZE, rank = index % BURST_SIZE)
                },
            )
        }

        val conceptCount = (job.conceptCount ?: CONCEPTS.size).coerceIn(1, CONCEPTS.size)
        conceptAssignmentRepository.saveAll(
            (0 until nextNumber("embed_group_id", job.galleryId)).map { group ->
                ConceptAssignment(
                    jobId = job.requiredId,
                    galleryId = job.galleryId,
                    embedGroupId = group,
                    conceptName = CONCEPTS[group % conceptCount],
                    detailName = "임시 장면 ${group + 1}",
                    confidence = 0.5f,
                    assignedBy = "nearest",
                )
            },
        )
    }

    /** 이 갤러리에서 아직 안 쓴 첫 번호. [column]은 코드 안의 상수만 넘긴다. */
    private fun nextNumber(column: String, galleryId: Long): Int = checkNotNull(
        jdbcTemplate.queryForObject(
            "SELECT COALESCE(MAX(a.$column) + 1, 0) FROM photo_analysis a JOIN photos p ON p.id = a.photo_id WHERE p.gallery_id = ?",
            Int::class.java,
            galleryId,
        ),
    )

    private fun rowOf(photoId: Long, group: Int, burst: Int, rank: Int): Array<Any> {
        val random = Random(photoId)
        val vector = vectorOf(group, random)
        val technical = random.nextDouble(20.0, 100.0)
        val aesthetic = random.nextDouble(20.0, 100.0)
        val subScores = """{"sharpness": ${random.nextDouble(40.0, 300.0)}, "sharpness_pct": $technical, """ +
            """"technical_score": $technical, "aesthetic_score": $aesthetic, "highlight_clip": 0.0, "shadow_clip": 0.0}"""
        return arrayOf(photoId, vector, MODEL, vector, group, SUBJECTS[group % SUBJECTS.size], technical, aesthetic, burst, rank, subScores, MODEL)
    }

    /** 같은 장면의 사진은 가깝게, 장면이 다르면 멀게 — 추천의 다양성 고르기가 의미 있게 돌도록. */
    private fun vectorOf(group: Int, random: Random): String {
        val scene = Random(-1L - group)
        val values = DoubleArray(PhotoAnalysis.EMBEDDING_DIMENSION) {
            (scene.nextDouble() - 0.5) + NOISE * (random.nextDouble() - 0.5)
        }
        val norm = sqrt(values.sumOf { it * it })
        return values.joinToString(",", "[", "]") { (it / norm).toFloat().toString() }
    }

    private fun now(): ZonedDateTime = ZonedDateTime.now(clock)

    private companion object {
        const val MODEL = "fake-v1"
        const val GROUP_SIZE = 8
        const val BURST_SIZE = 2
        const val WRITE_CHUNK = 200
        const val NOISE = 0.3
        val CONCEPTS = listOf("임시 컨셉 1", "임시 컨셉 2", "임시 컨셉 3", "임시 컨셉 4")
        val SUBJECTS = listOf("couple", "bride", "groom")
        val UPSERT = """
            INSERT INTO photo_analysis (photo_id, embedding, embedding_model, clip_embedding, embed_group_id, subjects,
                technical_pct, aesthetic_pct, burst_id, burst_rank, sub_scores, pipeline_version,
                analyzed_at, created_at, updated_at)
            VALUES (?, ?::vector, ?, ?::vector, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, now(), now(), now())
            ON CONFLICT (photo_id) DO UPDATE SET
                embedding = EXCLUDED.embedding, embedding_model = EXCLUDED.embedding_model,
                clip_embedding = EXCLUDED.clip_embedding, embed_group_id = EXCLUDED.embed_group_id,
                subjects = EXCLUDED.subjects, technical_pct = EXCLUDED.technical_pct,
                aesthetic_pct = EXCLUDED.aesthetic_pct, burst_id = EXCLUDED.burst_id, burst_rank = EXCLUDED.burst_rank,
                sub_scores = EXCLUDED.sub_scores, pipeline_version = EXCLUDED.pipeline_version,
                analyzed_at = now(), updated_at = now()
        """.trimIndent()
    }
}
