package com.soma.wes.photo.dto

import com.soma.wes.photo.dto.response.PhotoRatingResponse
import com.soma.wes.selection.dto.SyncRevisionChangeDto

/** 별점 쓰기의 응답과 그 쓰기가 올린 별점 변경 번호(행이 그대로면 null). */
data class RatedPhotoDto(
    val rating: PhotoRatingResponse,
    val revision: SyncRevisionChangeDto?,
)
