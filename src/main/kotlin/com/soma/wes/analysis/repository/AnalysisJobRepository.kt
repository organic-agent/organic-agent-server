package com.soma.wes.analysis.repository

import com.soma.wes.analysis.domain.AnalysisFailureCode
import com.soma.wes.analysis.domain.AnalysisJob
import com.soma.wes.analysis.domain.AnalysisStatus
import java.time.ZonedDateTime
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

/**
 * 분석 잡 저장소. 상태 전이는 전부 **조건부 UPDATE 한 문장**이다 — 기대한 상태일 때만 옮기고 영향 행 수(0|1)를 돌려준다.
 * 스윕 둘이 같은 잡을 봐도 1을 받은 쪽만 다음 일(EVENT·알림)을 한다. 문장마다 자기 트랜잭션이라 호출자는 트랜잭션을 열지 않는다.
 * `version`·`updated_at`을 함께 올려 관리자 API의 `expectedVersion` 검사가 이 변경도 보게 한다.
 * `error`는 categorize Lambda도 쓰는 컬럼이라 잡을 FAILED로 닫을 때만 쓴다.
 */
interface AnalysisJobRepository : JpaRepository<AnalysisJob, Long> {

    /** 갤러리의 가장 최근 잡. 이력이 쌓이므로 id가 큰 것이 최근이다. */
    fun findFirstByGalleryIdOrderByIdDesc(galleryId: Long): AnalysisJob?

    fun existsByGalleryIdAndStatusIn(galleryId: Long, statuses: Collection<AnalysisStatus>): Boolean

    /** 이 잡([id])보다 앞선 같은 갤러리의 [status] 잡 중 가장 최근 것. 실패 알림이 "이번 잡의 몫"을 세는 기준 시각(직전 DONE)을 준다. */
    fun findFirstByGalleryIdAndIdLessThanAndStatusOrderByIdDesc(galleryId: Long, id: Long, status: AnalysisStatus): AnalysisJob?

    /** 지금 돌고 있는 잡 수. 하트비트가 찍는 값이다. */
    fun countByStatusIn(statuses: Collection<AnalysisStatus>): Long

    /** 파이프라인 단계의 입력 — 한 상태의 잡 전부. 오래된 것부터 본다. */
    fun findAllByStatusOrderByIdAsc(status: AnalysisStatus): List<AnalysisJob>

    /** ANALYZING → CATEGORIZING. 0이면 이미 다른 쪽이 옮겼다. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE AnalysisJob j
        SET j.status = :categorizing, j.version = j.version + 1, j.updatedAt = :now
        WHERE j.id = :id AND j.status = :analyzing
        """,
    )
    fun startCategorizing(
        @Param("id") id: Long,
        @Param("now") now: ZonedDateTime,
        @Param("analyzing") analyzing: AnalysisStatus = AnalysisStatus.ANALYZING,
        @Param("categorizing") categorizing: AnalysisStatus = AnalysisStatus.CATEGORIZING,
    ): Int

    /** CATEGORIZING → DONE. 0이면 다른 스윕이 먼저 닫았다. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE AnalysisJob j
        SET j.status = :done, j.finishedAt = :now, j.version = j.version + 1, j.updatedAt = :now
        WHERE j.id = :id AND j.status = :categorizing
        """,
    )
    fun finish(
        @Param("id") id: Long,
        @Param("now") now: ZonedDateTime,
        @Param("categorizing") categorizing: AnalysisStatus = AnalysisStatus.CATEGORIZING,
        @Param("done") done: AnalysisStatus = AnalysisStatus.DONE,
    ): Int

    /**
     * 살아 있는 잡(ANALYZING·CATEGORIZING) → FAILED. [error]는 [AnalysisJob.trimError]로 자른 내부 문장이고 DB 에만 남는다.
     * 사용자와 운영 알림이 보는 것은 [errorCode]다.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE AnalysisJob j
        SET j.status = :failed, j.error = :error, j.errorCode = :errorCode, j.finishedAt = :now,
            j.version = j.version + 1, j.updatedAt = :now
        WHERE j.id = :id AND j.status IN :active
        """,
    )
    fun fail(
        @Param("id") id: Long,
        @Param("error") error: String,
        @Param("errorCode") errorCode: AnalysisFailureCode,
        @Param("now") now: ZonedDateTime,
        @Param("active") active: Collection<AnalysisStatus> = AnalysisStatus.ACTIVE,
        @Param("failed") failed: AnalysisStatus = AnalysisStatus.FAILED,
    ): Int
}
