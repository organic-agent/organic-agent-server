package com.soma.wes.analysis.infrastructure

import com.soma.wes.analysis.domain.AnalysisJob
import com.soma.wes.analysis.domain.AnalysisStatus
import com.soma.wes.analysis.repository.AnalysisJobRepository
import com.soma.wes.analysis.service.port.AnalysisRunner
import jakarta.annotation.PreDestroy
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.concurrent.Executors

/**
 * **임시 실행기.** 모델을 돌리지 않고 [FakeAnalysisPipeline]이 만든 가짜 결과를 채워, 폴더·담기·추천 흐름을 눌러 볼 수 있게 한다.
 * `app.analysis.runner=fake`일 때만 켜진다. D1~D3 의 실제 구현이 생기면 지운다.
 */
@Component
@ConditionalOnProperty(prefix = "app.analysis", name = ["runner"], havingValue = "fake")
class FakeAnalysisRunner(
    private val pipeline: FakeAnalysisPipeline,
    private val analysisJobRepository: AnalysisJobRepository,
) : AnalysisRunner {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "fake-analysis").apply { isDaemon = true } }

    override fun start(job: AnalysisJob) {
        val jobId = job.requiredId
        val galleryId = job.galleryId
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                executor.execute { pipeline.run(jobId, galleryId) }
            }
        })
    }

    /** 재배포로 끊긴 잡이나 실행기를 켜기 전에 요청된 잡을 이어서 끝낸다 — 남으면 그 갤러리는 다시 요청할 수 없다. */
    @EventListener(ApplicationReadyEvent::class)
    fun resume() {
        AnalysisStatus.ACTIVE
            .flatMap { analysisJobRepository.findAllByStatusOrderByIdAsc(it) }
            .forEach { job -> executor.execute { pipeline.run(job.requiredId, job.galleryId) } }
    }

    @PreDestroy
    fun stop() = executor.shutdown()
}
