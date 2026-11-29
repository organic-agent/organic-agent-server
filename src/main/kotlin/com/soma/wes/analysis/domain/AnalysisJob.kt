package com.soma.wes.analysis.domain

import com.soma.wes.global.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.ZonedDateTime
import org.hibernate.annotations.DynamicUpdate

/**
 * 갤러리 한 번의 "폴더 만들기" — ANALYZING → CATEGORIZING → DONE | FAILED. 행이 곧 큐 항목이다.
 *
 * 사진별 결과는 잡이 아니라 `photo_analysis` 행이 말한다. 작업을 어떻게 나눠 주고 진행을 어떻게 지켜볼지(D2)는 정하지 않아,
 * 잡에는 상태와 실패 이유만 둔다. 전이는 엔티티 메서드가 아니라 [com.soma.wes.analysis.repository.AnalysisJobRepository]의
 * 조건부 UPDATE다.
 *
 * 갤러리당 살아 있는 잡이 하나뿐이라는 규칙은 DB의 부분 유니크(`uk_analysis_jobs_active`)가 최종적으로 지킨다.
 */
@Entity
@DynamicUpdate
// [GLOSSARY-2 2026-09-27] 테이블 ai_analysis_jobs → analysis_jobs (V23, 용어집 D4)
@Table(name = "analysis_jobs")
class AnalysisJob(
    @Column(name = "gallery_id", nullable = false, updatable = false)
    val galleryId: Long,

    /** 사용자가 기억하는 컨셉 수(선택). categorize 가 촬영 시각 구간을 이 수의 1층으로 묶는다. null 이면 AI 가 정한다. */
    @Column(name = "concept_count", updatable = false)
    val conceptCount: Int? = null,
) : BaseEntity() {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    var status: AnalysisStatus = AnalysisStatus.ANALYZING
        protected set

    @Column(name = "finished_at")
    var finishedAt: ZonedDateTime? = null
        protected set

    @Column(name = "error")
    var error: String? = null
        protected set

    /** FAILED 로 닫힌 이유. 이 컬럼이 생기기 전에 닫힌 잡과 살아 있는 잡은 null 이다. */
    @Enumerated(EnumType.STRING)
    @Column(name = "error_code", length = 40)
    var errorCode: AnalysisFailureCode? = null
        protected set

    val requiredId: Long
        get() = id ?: kotlin.error("아직 저장되지 않은 AnalysisJob 이다")

    companion object {
        /** `error` 컬럼은 text지만 Lambda 쪽과 같은 길이로 자른다. */
        private const val MAX_ERROR_LENGTH = 4000

        /** 잡을 FAILED로 닫을 때 남길 오류 — 길이를 Lambda 쪽과 맞춘다. */
        fun trimError(error: String): String = error.take(MAX_ERROR_LENGTH)
    }
}
