package com.soma.wes.analysis.infrastructure

import com.soma.wes.analysis.repository.AnalysisJobRepository
import com.soma.wes.analysis.service.port.AnalysisRunner
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class AnalysisRunnerSelectionTest {
    private val context = ApplicationContextRunner()
        .withUserConfiguration(LoggingAnalysisRunner::class.java, FakeAnalysisRunner::class.java)
        .withBean(FakeAnalysisPipeline::class.java, { mock<FakeAnalysisPipeline>() })
        .withBean(AnalysisJobRepository::class.java, { mock<AnalysisJobRepository>() })

    @Test
    fun `설정이 없으면 기록만 하는 실행기를 쓴다`() {
        context.run { assertThat(it.getBean(AnalysisRunner::class.java)).isInstanceOf(LoggingAnalysisRunner::class.java) }
    }

    @Test
    fun `app_analysis_runner 가 fake 면 가짜 실행기 하나만 쓴다`() {
        context.withPropertyValues("app.analysis.runner=fake")
            .run { assertThat(it.getBean(AnalysisRunner::class.java)).isInstanceOf(FakeAnalysisRunner::class.java) }
    }
}
