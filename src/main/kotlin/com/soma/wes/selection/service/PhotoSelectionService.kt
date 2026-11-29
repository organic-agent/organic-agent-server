package com.soma.wes.selection.service

import com.soma.wes.activity.service.ActivityRecorder
import com.soma.wes.gallery.domain.Gallery
import com.soma.wes.gallery.domain.GalleryStage
import com.soma.wes.gallery.repository.GalleryRepository
import com.soma.wes.gallery.repository.requireWithLockById
import com.soma.wes.gallery.support.GalleryAccessPolicy
import com.soma.wes.photo.config.StorageProperties
import com.soma.wes.photo.domain.Photo
import com.soma.wes.photo.domain.PhotoStatus
import com.soma.wes.photo.repository.PhotoRepository
import com.soma.wes.photo.support.PhotoViewAssembler
import com.soma.wes.selection.domain.PhotoSelection
import com.soma.wes.selection.domain.PhotoSelectionItem
import com.soma.wes.selection.dto.request.DeselectPhotosRequest
import com.soma.wes.selection.dto.request.SelectPhotosRequest
import com.soma.wes.selection.dto.response.PhotoSelectionResponse
import com.soma.wes.selection.dto.response.SelectedPhotoResponse
import com.soma.wes.selection.exception.SelectionErrorCode
import com.soma.wes.selection.exception.SelectionException
import com.soma.wes.selection.repository.PhotoSelectionItemRepository
import com.soma.wes.selection.repository.PhotoSelectionRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 예비 부부가 최종적으로 고른 사진을 담는 선택 앨범.
 */
@Service
class PhotoSelectionService(
    private val galleryAccessPolicy: GalleryAccessPolicy,
    private val galleryRepository: GalleryRepository,
    private val photoSelectionRepository: PhotoSelectionRepository,
    private val photoSelectionItemRepository: PhotoSelectionItemRepository,
    private val photoRepository: PhotoRepository,
    private val photoViewAssembler: PhotoViewAssembler,
    private val properties: StorageProperties,
    private val activityRecorder: ActivityRecorder,
) {

    /**
     * 앨범을 연다. 마감 뒤에도, 제출 뒤에도 보인다.
     */
    @Transactional(readOnly = true)
    fun get(galleryId: Long, userId: Long): PhotoSelectionResponse {
        val gallery = galleryAccessPolicy.requireViewer(galleryId, userId)

        val selection = photoSelectionRepository.findByGalleryId(galleryId)
        val response = responseOf(gallery, selection)
        if (galleryAccessPolicy.isStudioManager(galleryId, userId)) {
            if (selection?.isSubmitted != true) return response.copy(photos = emptyList())
            return response.copy(photos = response.photos.map { it.copy(photo = it.photo.copy(score = null)) })
        }
        return response
    }

    /**
     * 고른 사진을 담는다.
     */
    @Transactional
    fun select(galleryId: Long, userId: Long, request: SelectPhotosRequest): PhotoSelectionResponse {
        galleryAccessPolicy.requireSelectionEditor(galleryId, userId)

        val gallery = galleryRepository.requireWithLockById(galleryId)
        requireSelectionNotExported(gallery)
        if (gallery.photoOrganizationRequired && gallery.foldersSavedAt == null) {
            throw SelectionException(SelectionErrorCode.PHOTO_ORGANIZATION_REQUIRED)
        }
        val selection = loadOrCreate(galleryId)
        selection.requireEditable()

        val photos = loadSelectablePhotos(galleryId, request.photoIds)
        val alreadySelected = photoSelectionItemRepository.findAllBySelectionId(selection.requiredId)
        val alreadySelectedPhotoIds = alreadySelected.map { it.photoId }.toSet()

        // 중복이 먼저다. 겹친 채로 장수를 세면 "몇 장이 넘쳤다"가 실제와 다르고, 사용자는
        // 담기지도 않은 사진 때문에 계약 장수를 넘겼다는 말을 듣는다.
        selection.requireNotSelected(alreadySelectedPhotoIds, photos.map { it.requiredId })
        selection.requireWithinMax(gallery.maxSelectablePhotoCount, alreadySelectedPhotoIds.size + photos.size)

        val firstSortOrder = (alreadySelected.maxOfOrNull { it.sortOrder } ?: -1) + 1

        photoSelectionItemRepository.saveAll(
            photos.mapIndexed { index, photo ->
                PhotoSelectionItem(
                    galleryId = galleryId,
                    selectionId = selection.requiredId,
                    photoId = photo.requiredId,
                    addedByUserId = userId,
                    sortOrder = firstSortOrder + index,
                )
            },
        )

        activityRecorder.recordGallery(galleryId)
        return responseOf(gallery, selection)
    }

    /**
     * 여러 장을 한 번에 뺀다.
     */
    @Transactional
    fun deselect(galleryId: Long, userId: Long, request: DeselectPhotosRequest): PhotoSelectionResponse {
        galleryAccessPolicy.requireSelectionEditor(galleryId, userId)

        val gallery = galleryRepository.requireWithLockById(galleryId)
        requireSelectionNotExported(gallery)
        val selection = photoSelectionRepository.findByGalleryId(galleryId)
            ?: return responseOf(gallery, null)
        selection.requireEditable()

        photoSelectionItemRepository.deleteAllBySelectionIdAndPhotoIdIn(
            selection.requiredId,
            request.photoIds.toSet(),
        )

        activityRecorder.recordGallery(galleryId)
        return responseOf(gallery, selection)
    }

    /**
     * 한 장을 빼낸다. 앨범에 없으면 404다.
     */
    @Transactional
    fun deselectPhoto(galleryId: Long, photoId: Long, userId: Long) {
        galleryAccessPolicy.requireSelectionEditor(galleryId, userId)

        val gallery = galleryRepository.requireWithLockById(galleryId)
        requireSelectionNotExported(gallery)
        val selection = photoSelectionRepository.findByGalleryId(galleryId)
            ?: throw SelectionException(SelectionErrorCode.PHOTO_NOT_SELECTED)
        selection.requireEditable()

        if (photoSelectionItemRepository.deleteBySelectionIdAndPhotoId(selection.requiredId, photoId) == 0L) {
            throw SelectionException(SelectionErrorCode.PHOTO_NOT_SELECTED)
        }
        activityRecorder.recordGallery(galleryId)
    }

    /** V5 이전 갤러리까지 안전하게 읽기 위한 호환 경로다. 신규 갤러리는 생성 트랜잭션에서 함께 만든다. */
    private fun loadOrCreate(galleryId: Long): PhotoSelection =
        photoSelectionRepository.findByGalleryId(galleryId)
            ?: photoSelectionRepository.save(PhotoSelection(galleryId = galleryId))

    /**
     * 담을 수 있는 사진인지 확인하고 돌려준다.
     */
    private fun loadSelectablePhotos(galleryId: Long, photoIds: List<Long>): List<Photo> {
        // 빈 목록을 통과시키면 아무 일도 하지 않고 성공한다. 200을 받은 화면은 담긴 줄 안다.
        if (photoIds.isEmpty()) {
            throw SelectionException(SelectionErrorCode.EMPTY_PHOTO_IDS)
        }
        if (photoIds.size > properties.maxBatchSize) {
            throw SelectionException(SelectionErrorCode.TOO_MANY_PHOTOS)
        }

        val requested = photoIds.toSet()
        val photos = photoRepository.findAllByGalleryIdAndIdIn(galleryId, requested)
        if (photos.size != requested.size) {
            throw SelectionException(SelectionErrorCode.PHOTO_NOT_IN_GALLERY)
        }
        // 실체가 없는 사진이 납품 목록에 섞이면, 작가는 목록에는 있는데 열리지 않는 항목을 받는다.
        if (photos.any { it.status == PhotoStatus.PENDING }) {
            throw SelectionException(SelectionErrorCode.PHOTO_NOT_UPLOADED)
        }
        return photos
    }

    /**
     * `selection`이 null이면 아직 앨범 행이 없는 갤러리다 — 빈 앨범으로 응답한다.
     */
    private fun responseOf(gallery: Gallery, selection: PhotoSelection?): PhotoSelectionResponse {
        val items = selection?.let { photoSelectionItemRepository.findAllBySelectionId(it.requiredId) }.orEmpty()

        return PhotoSelectionResponse.of(
            selection = selection,
            maxSelectablePhotoCount = gallery.maxSelectablePhotoCount,
            photos = selectedPhotoResponses(gallery.requiredId, items),
            viewUrlTtlSeconds = properties.viewUrlTtl.seconds,
        )
    }

    /** 항목을 노출 순서대로 화면 응답으로 만든다. */
    private fun selectedPhotoResponses(
        galleryId: Long,
        items: List<PhotoSelectionItem>,
    ): List<SelectedPhotoResponse> {
        if (items.isEmpty()) {
            return emptyList()
        }

        val photos = photoRepository.findAllByGalleryIdAndIdIn(galleryId, items.map { it.photoId })
        val photoResponsesById = photoViewAssembler.toResponses(photos).associateBy { it.photoId }
        return items.sortedWith(compareBy({ it.sortOrder }, { it.requiredId })).mapNotNull { item ->
            photoResponsesById[item.photoId]?.let { photoResponse ->
                SelectedPhotoResponse(
                    itemId = item.requiredId,
                    galleryId = item.galleryId,
                    addedByUserId = item.addedByUserId,
                    sortOrder = item.sortOrder,
                    photo = photoResponse,
                )
            }
        }
    }
    private fun requireSelectionNotExported(gallery: Gallery) {
        if (galleryAccessPolicy.isPersonalGallery(gallery.requiredId) &&
            gallery.stage in setOf(GalleryStage.RETOUCH, GalleryStage.DELIVERY, GalleryStage.ARCHIVED)
        ) throw SelectionException(SelectionErrorCode.SELECTION_ALREADY_EXPORTED)
    }
}
