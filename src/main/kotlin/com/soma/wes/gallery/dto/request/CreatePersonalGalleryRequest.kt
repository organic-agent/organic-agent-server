package com.soma.wes.gallery.dto.request

import com.soma.wes.gallery.domain.Gallery
import com.soma.wes.gallery.domain.ShootType
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.ZonedDateTime

data class CreatePersonalGalleryRequest(
    @field:NotBlank @field:Size(max = Gallery.MAX_TITLE_LENGTH) val title: String,
    @field:Schema(description = "선택 목표일. 비우면 목표일 없음") val selectionDeadline: ZonedDateTime? = null,
    @field:Min(1) val maxSelectablePhotoCount: Int? = null,
    val shootType: ShootType = ShootType.REHEARSAL,
)
