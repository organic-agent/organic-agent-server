package com.soma.wes.gallery.dto.response

import com.soma.wes.gallery.domain.Gallery
import com.soma.wes.gallery.domain.GalleryStatus
import com.soma.wes.gallery.domain.GalleryStage
import com.soma.wes.gallery.domain.ShootType
import io.swagger.v3.oas.annotations.media.Schema
import java.time.ZonedDateTime

@Schema(description = "갤러리")
data class GalleryResponse(
    val id: Long,
    val workspaceId: Long,
    val createdByUserId: Long?,
    val title: String,
    val status: GalleryStatus,
    @field:Schema(description = "갤러리 화면의 6단계 진행 상태")
    val stage: GalleryStage,
    val selectionDeadline: ZonedDateTime?,

    @field:Schema(description = "부부가 최종적으로 고를 사진 장수. null이면 제한이 없다")
    val maxSelectablePhotoCount: Int?,


    @field:Schema(description = "촬영 종류. AI 폴더의 컨셉 목록이 이 값으로 갈린다.")
    val shootType: ShootType,

    val createdAt: ZonedDateTime?,
    val photoOrganizationRequired: Boolean = false,
    val foldersSavedAt: ZonedDateTime? = null,
) {

    companion object {
        fun from(gallery: Gallery) = GalleryResponse(
            id = gallery.requiredId,
            workspaceId = gallery.workspaceId,
            createdByUserId = gallery.createdByUserId,
            title = gallery.title,
            status = gallery.status,
            stage = gallery.stage,
            selectionDeadline = gallery.selectionDeadline,
            maxSelectablePhotoCount = gallery.maxSelectablePhotoCount,
            shootType = gallery.shootType,
            createdAt = gallery.createdAt,
            photoOrganizationRequired = gallery.photoOrganizationRequired,
            foldersSavedAt = gallery.foldersSavedAt,
        )
    }
}
