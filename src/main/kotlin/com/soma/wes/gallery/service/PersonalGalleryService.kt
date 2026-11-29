package com.soma.wes.gallery.service

import com.soma.wes.activity.service.ActivityRecorder
import com.soma.wes.gallery.domain.Gallery
import com.soma.wes.gallery.domain.GalleryStatus
import com.soma.wes.gallery.dto.request.CreatePersonalGalleryRequest
import com.soma.wes.gallery.dto.request.UpdatePersonalGalleryRequest
import com.soma.wes.gallery.dto.response.GalleryResponse
import com.soma.wes.gallery.repository.GalleryRepository
import com.soma.wes.gallery.repository.requireWithLockById
import com.soma.wes.gallery.support.GalleryAccessPolicy
import com.soma.wes.selection.domain.PhotoSelection
import com.soma.wes.selection.repository.PhotoSelectionRepository
import com.soma.wes.user.repository.UserRepository
import com.soma.wes.user.repository.requireWithLockById
import com.soma.wes.workspace.service.WorkspaceService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.ZonedDateTime

/** 개인 갤러리. 요금제·쿠폰이 없어 개수·사진 수·이용 기간 제한을 두지 않는다. */
@Service
class PersonalGalleryService(
    private val userRepository: UserRepository,
    private val workspaceService: WorkspaceService,
    private val galleryRepository: GalleryRepository,
    private val selectionRepository: PhotoSelectionRepository,
    private val accessPolicy: GalleryAccessPolicy,
    private val activityRecorder: ActivityRecorder,
    private val clock: Clock,
) {
    @Transactional
    fun create(userId: Long, request: CreatePersonalGalleryRequest): GalleryResponse {
        // 사용자 행을 잠가 개인 작업공간이 동시에 두 개 생기지 않게 한다.
        val user = userRepository.requireWithLockById(userId)
        val workspace = workspaceService.ensurePersonalWorkspace(user)
        val gallery = Gallery.create(
            workspaceId = workspace.requiredId, createdByUserId = userId, title = request.title,
            selectionDeadline = request.selectionDeadline, maxSelectablePhotoCount = request.maxSelectablePhotoCount,
            maxRetouchRoundCount = null, shootType = request.shootType, at = ZonedDateTime.now(clock),
        )
        // open() 은 단계를 선택 중으로 넘긴다. 개인 갤러리는 업로드 단계에서 시작해야 해 상태만 공개한다.
        gallery.status = GalleryStatus.OPEN
        galleryRepository.save(gallery)
        selectionRepository.save(PhotoSelection(galleryId = gallery.requiredId))
        activityRecorder.recordGallery(gallery.requiredId)
        return GalleryResponse.from(gallery)
    }

    /** 이름·목표일·고를 장수는 두 사람이 함께 쓰는 갤러리 정보라 파트너도 고친다. */
    @Transactional
    fun update(galleryId: Long, userId: Long, request: UpdatePersonalGalleryRequest): GalleryResponse {
        accessPolicy.requirePersonalParticipant(galleryId, userId)
        val gallery = galleryRepository.requireWithLockById(galleryId)
        val now = ZonedDateTime.now(clock)
        gallery.requireWritable(now)
        gallery.rename(request.title)
        gallery.changeSelectionDeadline(request.selectionDeadline, now)
        gallery.changeMaxSelectablePhotoCount(request.maxSelectablePhotoCount)
        activityRecorder.recordGallery(galleryId)
        return GalleryResponse.from(gallery)
    }
}
