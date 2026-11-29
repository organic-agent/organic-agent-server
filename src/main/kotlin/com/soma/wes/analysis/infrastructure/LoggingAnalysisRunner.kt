package com.soma.wes.analysis.infrastructure

import com.soma.wes.analysis.domain.AnalysisJob
import com.soma.wes.analysis.service.port.AnalysisRunner
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

/** 실행 방식이 정해지기 전의 자리 채움. 요청을 기록만 한다 — 잡은 ANALYZING 에 머문다. */
@Component
@ConditionalOnProperty(prefix = "app.analysis", name = ["runner"], havingValue = "none", matchIfMissing = true)
class LoggingAnalysisRunner : AnalysisRunner {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun start(job: AnalysisJob) {
        log.info("event=analysis.requested job={} gallery={} runner=none", job.requiredId, job.galleryId)
    }
}
