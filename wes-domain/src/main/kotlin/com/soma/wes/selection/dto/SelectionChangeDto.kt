package com.soma.wes.selection.dto

import com.soma.wes.selection.dto.response.PhotoSelectionResponse

/** 담기 · 빼기의 응답(처리 뒤 앨범 전체)과 그 쓰기가 올린 선택 변경 번호(바뀐 행이 없으면 null). */
data class SelectionChangeDto(
    val selection: PhotoSelectionResponse,
    val revision: SyncRevisionChangeDto?,
)
