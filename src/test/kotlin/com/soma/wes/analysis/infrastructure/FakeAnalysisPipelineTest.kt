package com.soma.wes.analysis.infrastructure

import com.soma.wes.analysis.domain.AnalysisStatus
import com.soma.wes.analysis.service.AnalysisService
import com.soma.wes.folder.service.FolderConfirmationService
import com.soma.wes.folder.service.FolderService
import com.soma.wes.gallery.dto.request.CreatePersonalGalleryRequest
import com.soma.wes.gallery.service.PersonalGalleryService
import com.soma.wes.photo.fixture.PhotoFixture
import com.soma.wes.recommendation.domain.AiJobStatus
import com.soma.wes.recommendation.dto.request.AiRecommendationRequest
import com.soma.wes.recommendation.service.AiRecommendationService
import com.soma.wes.selection.dto.request.SelectPhotosRequest
import com.soma.wes.selection.service.PhotoSelectionService
import com.soma.wes.support.IntegrationTest
import com.soma.wes.support.ManualAiJobExecutor
import com.soma.wes.user.fixture.UserFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/** 개인 갤러리에서 업로드 뒤 가짜 분석 → 폴더 → 담기 → 추천까지 이어지는지 본다. */
@IntegrationTest
class FakeAnalysisPipelineTest @Autowired constructor(
    private val target: FakeAnalysisPipeline,
    private val personalGalleryService: PersonalGalleryService,
    private val analysisService: AnalysisService,
    private val folderService: FolderService,
    private val folderConfirmationService: FolderConfirmationService,
    private val selectionService: PhotoSelectionService,
    private val recommendationService: AiRecommendationService,
    private val aiJobExecutor: ManualAiJobExecutor,
    private val userFixture: UserFixture,
    private val photoFixture: PhotoFixture,
) {
    private fun analyze(galleryId: Long, userId: Long) {
        val job = analysisService.request(galleryId, userId)
        target.run(job.jobId, galleryId)
    }

    @Test
    fun `가짜 결과로 잡이 끝나고 모든 사진이 폴더에 놓이며 담기와 추천까지 된다`() {
        // given
        val owner = userFixture.사용자()
        val gallery = personalGalleryService.create(
            owner.requiredId, CreatePersonalGalleryRequest(title = "흐름", maxSelectablePhotoCount = 10),
        )
        val photoIds = photoFixture.업로드된_사진(gallery.id, 30)

        // when
        analyze(gallery.id, owner.requiredId)

        // then
        val latest = analysisService.latest(gallery.id, owner.requiredId)
        assertThat(latest.status).isEqualTo(AnalysisStatus.DONE)
        assertThat(latest.progress.categorized).isEqualTo(30)
        val placed = folderService.list(gallery.id, owner.requiredId).flatMap { concept -> concept.details.flatMap { it.photoIds } }
        assertThat(placed).containsExactlyInAnyOrderElementsOf(photoIds)

        // 폴더를 저장해야 담을 수 있다
        folderConfirmationService.confirm(gallery.id, owner.requiredId)
        selectionService.select(gallery.id, owner.requiredId, SelectPhotosRequest(photoIds.take(2)))
        recommendationService.request(gallery.id, owner.requiredId, AiRecommendationRequest())
        aiJobExecutor.runAll()

        val recommendations = recommendationService.list(gallery.id, owner.requiredId, null)
        assertThat(recommendations.job?.status).isEqualTo(AiJobStatus.DONE)
        assertThat(recommendations.photos).isNotEmpty()
    }

    @Test
    fun `사진을 더 올려 다시 분석해도, 새 사진 없이 다시 분석해도 잡이 끝난다`() {
        // given
        val owner = userFixture.사용자()
        val gallery = personalGalleryService.create(owner.requiredId, CreatePersonalGalleryRequest(title = "다시 분석"))
        // 다시 정리할 때 5장 미만인 새 폴더는 만들지 않으므로 장면(8장) 단위로 올린다
        val first = photoFixture.업로드된_사진(gallery.id, 16)
        analyze(gallery.id, owner.requiredId)
        val more = photoFixture.업로드된_사진(gallery.id, 16)

        // when
        analyze(gallery.id, owner.requiredId)
        val afterMore = analysisService.latest(gallery.id, owner.requiredId).status
        analyze(gallery.id, owner.requiredId)

        // then
        assertThat(afterMore).isEqualTo(AnalysisStatus.DONE)
        assertThat(analysisService.latest(gallery.id, owner.requiredId).status).isEqualTo(AnalysisStatus.DONE)
        val placed = folderService.list(gallery.id, owner.requiredId).flatMap { concept -> concept.details.flatMap { it.photoIds } }
        assertThat(placed).containsAll(first + more).doesNotHaveDuplicates()
    }
}
