package com.soma.wes.selection.dto.response

import com.soma.wes.photo.dto.response.PhotoResponse

/** 선택 앨범의 항목 하나. */
data class SelectedPhotoResponse(

    val itemId: Long,

    val galleryId: Long,

    val addedByUserId: Long?,

    val sortOrder: Int,

    val photo: PhotoResponse,
)
