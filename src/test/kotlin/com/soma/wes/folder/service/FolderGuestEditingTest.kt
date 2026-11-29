package com.soma.wes.folder.service

import com.soma.wes.folder.domain.FolderSource
import com.soma.wes.folder.dto.request.CreateConceptFolderRequest
import com.soma.wes.folder.dto.request.CreateDetailFolderRequest
import com.soma.wes.folder.dto.request.MergeDetailFolderRequest
import com.soma.wes.folder.dto.request.MoveFolderPhotosRequest
import com.soma.wes.folder.dto.request.RenameFolderRequest
import com.soma.wes.folder.exception.FolderErrorCode
import com.soma.wes.folder.exception.FolderException
import com.soma.wes.folder.repository.DetailFolderAssignmentRepository
import com.soma.wes.gallery.domain.GalleryStatus
import com.soma.wes.gallery.exception.GalleryErrorCode
import com.soma.wes.gallery.exception.GalleryException
import com.soma.wes.gallery.fixture.GalleryFixture
import com.soma.wes.gallery.repository.GalleryRepository
import com.soma.wes.gallery.repository.requireWithLockById
import com.soma.wes.photo.fixture.PhotoFixture
import com.soma.wes.photo.repository.PhotoRepository
import com.soma.wes.selection.dto.request.SelectPhotosRequest
import com.soma.wes.selection.exception.SelectionErrorCode
import com.soma.wes.selection.exception.SelectionException
import com.soma.wes.selection.service.PhotoSelectionService
import com.soma.wes.support.IntegrationTest
import com.soma.wes.user.fixture.UserFixture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

@IntegrationTest
class FolderGuestEditingTest @Autowired constructor(
    private val folderService: FolderService,
    private val selectionService: PhotoSelectionService,
    private val galleryFixture: GalleryFixture,
    private val photoFixture: PhotoFixture,
    private val userFixture: UserFixture,
    private val galleryRepository: GalleryRepository,
    private val assignmentRepository: DetailFolderAssignmentRepository,
    private val photoRepository: PhotoRepository,
    private val transactionManager: PlatformTransactionManager,
) {
    @Nested
    @DisplayName("초대 고객이 카테고리를 편집할 때")
    inner class Editing {
        @Test
        fun `컨셉과 세부폴더를 만들고 사진을 다른 컨셉과 미분류로 옮기며 폴더를 삭제한다`() {
            // given
            val fixture = galleryFixture.멤버와_열린_갤러리()
            val photoIds = photoFixture.업로드된_사진(fixture.galleryId, 2)
            val userId = fixture.member.requiredId
            val first = folderService.createConcept(fixture.galleryId, userId, CreateConceptFolderRequest("실내"))
            val second = folderService.createConcept(fixture.galleryId, userId, CreateConceptFolderRequest("야외"))
            val firstDetail = folderService.createDetail(
                fixture.galleryId, first.id, userId, CreateDetailFolderRequest("함께"),
            )
            val secondDetail = folderService.createDetail(
                fixture.galleryId, second.id, userId, CreateDetailFolderRequest("걷는 순간"),
            )

            // when
            folderService.movePhotos(fixture.galleryId, userId, MoveFolderPhotosRequest(photoIds, firstDetail.id))
            folderService.movePhotos(fixture.galleryId, userId, MoveFolderPhotosRequest(photoIds, secondDetail.id))

            // then
            val assigned = assignmentRepository.findById(photoIds.first()).orElseThrow()
            assertThat(assigned.detailFolderId).isEqualTo(secondDetail.id)
            assertThat(assigned.assignedSource).isEqualTo(FolderSource.USER)
            assertThat(assigned.assignedByUserId).isEqualTo(userId)

            // when
            folderService.movePhotos(fixture.galleryId, userId, MoveFolderPhotosRequest(photoIds, null))
            folderService.deleteDetail(fixture.galleryId, first.id, firstDetail.id, userId)
            folderService.deleteConcept(fixture.galleryId, second.id, userId)

            // then
            assertThat(assignmentRepository.findAllByPhotoIdIn(photoIds)).isEmpty()
            assertThat(photoRepository.findAllById(photoIds)).hasSize(2)
            assertThat(folderService.list(fixture.galleryId, userId).single().details).isEmpty()
        }

        @Test
        fun `다른 갤러리 사진과 목적지 폴더는 허용하지 않는다`() {
            // given
            val fixture = galleryFixture.멤버와_열린_갤러리()
            val other = galleryFixture.멤버와_열린_갤러리()
            val photoIds = photoFixture.업로드된_사진(fixture.galleryId, 1)
            val otherPhotos = photoFixture.업로드된_사진(other.galleryId, 1)
            val concept = folderService.createConcept(other.galleryId, other.member.requiredId, CreateConceptFolderRequest("다른 갤러리"))
            val detail = folderService.createDetail(other.galleryId, concept.id, other.member.requiredId, CreateDetailFolderRequest("다른 사진"))

            // when & then
            assertThatThrownBy {
                folderService.movePhotos(fixture.galleryId, fixture.member.requiredId, MoveFolderPhotosRequest(otherPhotos, null))
            }.isInstanceOf(FolderException::class.java).extracting("errorCode").isEqualTo(FolderErrorCode.PHOTO_NOT_FOUND)
            assertThatThrownBy {
                folderService.movePhotos(fixture.galleryId, fixture.member.requiredId, MoveFolderPhotosRequest(photoIds, detail.id))
            }.isInstanceOf(FolderException::class.java).extracting("errorCode").isEqualTo(FolderErrorCode.DETAIL_NOT_FOUND)
            assertThat(assignmentRepository.findAllByPhotoIdIn(photoIds + otherPhotos)).isEmpty()
        }
    }

    @Nested
    @DisplayName("고객 카테고리 변경을 잠글 때")
    inner class AccessBoundary {
        @Test
        fun `비회원과 다른 갤러리 고객은 모든 변경을 할 수 없다`() {
            // given
            val fixture = galleryFixture.멤버와_열린_갤러리()
            val other = galleryFixture.멤버와_열린_갤러리()
            val stranger = userFixture.사용자()

            // when & then
            listOf(stranger.requiredId, other.member.requiredId).forEach { userId ->
                assertAllMutationsDenied(fixture.galleryId, userId, GalleryException::class.java, GalleryErrorCode.GALLERY_ACCESS_DENIED)
            }
        }

        @ParameterizedTest
        @EnumSource(value = GalleryStatus::class, names = ["DRAFT", "CLOSED"])
        fun `열리지 않은 갤러리 고객은 모든 변경을 할 수 없다`(status: GalleryStatus) {
            // given
            val fixture = galleryFixture.멤버와_열린_갤러리()
            val gallery = galleryRepository.findById(fixture.galleryId).orElseThrow()
            gallery.status = status
            galleryRepository.saveAndFlush(gallery)

            // when & then
            assertAllMutationsDenied(fixture.galleryId, fixture.member.requiredId, GalleryException::class.java, GalleryErrorCode.GALLERY_NOT_OPEN)
        }

        @Test
        fun `마감이 지난 고객은 모든 변경을 할 수 없다`() {
            // given
            val fixture = galleryFixture.멤버와_열린_갤러리()
            galleryFixture.마감_지남(fixture.galleryId)

            // when & then
            assertAllMutationsDenied(fixture.galleryId, fixture.member.requiredId, GalleryException::class.java, GalleryErrorCode.SELECTION_DEADLINE_PASSED)
        }


    }

    private fun assertAllMutationsDenied(galleryId: Long, userId: Long, type: Class<out Throwable>, errorCode: Any) {
        val mutations: List<() -> Any?> = listOf(
            { folderService.createConcept(galleryId, userId, CreateConceptFolderRequest("금지")) },
            { folderService.createDetail(galleryId, -1L, userId, CreateDetailFolderRequest("금지")) },
            { folderService.movePhotos(galleryId, userId, MoveFolderPhotosRequest(listOf(-1L), null)) },
            { folderService.deleteDetail(galleryId, -1L, -1L, userId) },
            { folderService.mergeDetail(galleryId, -1L, -1L, userId, MergeDetailFolderRequest(-2L)) },
            { folderService.undoMerge(galleryId, -1L, userId) },
            { folderService.deleteConcept(galleryId, -1L, userId) },
            { folderService.renameConcept(galleryId, -1L, userId, RenameFolderRequest("금지")) },
            { folderService.renameDetail(galleryId, -1L, -1L, userId, RenameFolderRequest("금지")) },
        )
        mutations.forEach { mutation ->
            assertThatThrownBy { mutation() }.isInstanceOf(type).extracting("errorCode").isEqualTo(errorCode)
        }
    }
}
