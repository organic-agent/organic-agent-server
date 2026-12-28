package com.soma.wes.analysis.support

import com.soma.wes.analysis.config.AnalysisProperties
import com.soma.wes.analysis.domain.AnalysisFailureCode
import com.soma.wes.analysis.domain.AnalysisJob
import com.soma.wes.analysis.domain.AnalysisStatus
import com.soma.wes.analysis.repository.AnalysisJobRepository
import com.soma.wes.analysis.service.AnalysisService
import com.soma.wes.gallery.fixture.GalleryFixture
import com.soma.wes.gallery.fixture.OpenGallery
import com.soma.wes.photo.fixture.PhotoFixture
import com.soma.wes.photo.repository.PhotoPipelineRepository
import com.soma.wes.support.FakeAiTaskSender
import com.soma.wes.support.IntegrationTest
import com.soma.wes.support.TestClock
import java.time.Clock
import java.time.Duration
import java.time.ZonedDateTime
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * categorize 가 점수를 기다리는지(`categorize-waits-for-score`)에 따라 보내는 때와 "뒤처진 사진"이 달라지는 것을 본다.
 * 기본 컨텍스트는 기다리는 쪽이라 두 설정으로 단계를 직접 만든다. 그 밖의 판정은 `AnalysisPipelineServiceTest`가 본다.
 */
@IntegrationTest
class CategorizeStepTest @Autowired constructor(
    private val analysisService: AnalysisService,
    private val analysisJobRepository: AnalysisJobRepository,
    private val photoPipelineRepository: PhotoPipelineRepository,
    private val eventRecorder: AnalysisJobEventRecorder,
    private val galleryFixture: GalleryFixture,
    private val photoFixture: PhotoFixture,
    private val aiTaskSender: FakeAiTaskSender,
    private val systemClock: Clock,
) {

    private lateinit var fixture: OpenGallery
    private lateinit var clock: TestClock

    @BeforeEach
    fun setUpBaseData() {
        aiTaskSender.reset()
        fixture = galleryFixture.멤버와_열린_갤러리()
        clock = TestClock(ZonedDateTime.now(systemClock))
    }

    @Nested
    @DisplayName("categorize 를 보낼 때")
    inner class Send {

        @Test
        fun `점수를 기다리면 벡터만 찬 갤러리에는 보내지 않고 점수까지 차면 보낸다`() {
            // given
            val photos = photoFixture.임베딩된_사진(fixture.galleryId, count = 2)
            val jobId = requestJob()
            val step = step(waitsForScore = true)

            // when
            step.advance()
            val embeddedOnly = job(jobId).status
            photos.forEach { photoFixture.점수_적재(it) }
            step.advance()

            // then
            assertSoftly { softly ->
                softly.assertThat(embeddedOnly).isEqualTo(AnalysisStatus.ANALYZING)
                softly.assertThat(job(jobId).status).isEqualTo(AnalysisStatus.CATEGORIZING)
                softly.assertThat(aiTaskSender.categorizeTasks.single().requireScore).isNull()
            }
        }

        @Test
        fun `점수를 기다리지 않으면 벡터만 다 차도 점수 없이 돌라고 보낸다`() {
            // given
            photoFixture.임베딩된_사진(fixture.galleryId, count = 2)
            val jobId = requestJob()

            // when
            step(waitsForScore = false).advance()

            // then
            assertSoftly { softly ->
                softly.assertThat(job(jobId).status).isEqualTo(AnalysisStatus.CATEGORIZING)
                softly.assertThat(aiTaskSender.categorizeTasks.single().requireScore).isFalse()
            }
        }

        @Test
        fun `점수를 기다리지 않아도 올라오는 중인 사진이 있으면 보내지 않는다`() {
            // given
            photoFixture.임베딩된_사진(fixture.galleryId, count = 2)
            photoFixture.대기중_사진(fixture.galleryId, count = 1)
            val jobId = requestJob()

            // when
            step(waitsForScore = false).advance()

            // then
            assertSoftly { softly ->
                softly.assertThat(job(jobId).status).isEqualTo(AnalysisStatus.ANALYZING)
                softly.assertThat(aiTaskSender.categorizeTasks).isEmpty()
            }
        }
    }

    @Nested
    @DisplayName("진행이 멈췄을 때")
    inner class Stall {

        @Test
        fun `점수를 기다리면 점수 없는 사진을 뒤처진 것으로 세어 많으면 잡을 닫는다`() {
            // given — 벡터 없는 사진 1장, 점수 없는 사진 3장
            stallingGallery()
            val jobId = requestJob()

            // when
            advanceUntilStalled(step(waitsForScore = true))

            // then
            assertSoftly { softly ->
                softly.assertThat(job(jobId).status).isEqualTo(AnalysisStatus.FAILED)
                softly.assertThat(job(jobId).errorCode).isEqualTo(AnalysisFailureCode.SCORE_STAGE_DOWN)
            }
        }

        @Test
        fun `점수를 기다리지 않으면 벡터 없는 사진만 뒤처진 것으로 세어 그 한 장을 떼고 보낸다`() {
            // given — 벡터 없는 사진 1장, 점수 없는 사진 3장
            stallingGallery()
            val jobId = requestJob()
            val step = step(waitsForScore = false)

            // when — 멈춘 한 장을 뗀 다음 회차에 나머지로 나간다
            advanceUntilStalled(step)
            step.advance()

            // then
            assertSoftly { softly ->
                softly.assertThat(job(jobId).status).isEqualTo(AnalysisStatus.CATEGORIZING)
                softly.assertThat(aiTaskSender.categorizeTasks).hasSize(1)
            }
        }

        private fun stallingGallery() {
            photoFixture.임베딩된_사진(fixture.galleryId, count = 2)
            photoFixture.업로드된_사진(fixture.galleryId, count = 1)
        }

        /** 첫 걸음이 진행 값을 적고, 그 값 그대로 기다리는 시간이 지난 뒤의 걸음이 멈춤을 판정한다. */
        private fun advanceUntilStalled(step: CategorizeStep) {
            step.advance()
            clock.advance(STALL_AFTER.plusSeconds(1))
            step.advance()
        }
    }

    private fun step(waitsForScore: Boolean) = CategorizeStep(
        analysisJobRepository,
        photoPipelineRepository,
        aiTaskSender,
        eventRecorder,
        AnalysisProperties(categorizeWaitsForScore = waitsForScore, analyzingStallAfter = STALL_AFTER),
        clock,
    )

    private fun requestJob(): Long = analysisService.request(fixture.galleryId, fixture.photographer.requiredId).jobId

    private fun job(jobId: Long): AnalysisJob = analysisJobRepository.findById(jobId).orElseThrow()

    companion object {
        private val STALL_AFTER: Duration = Duration.ofMinutes(10)
    }
}
