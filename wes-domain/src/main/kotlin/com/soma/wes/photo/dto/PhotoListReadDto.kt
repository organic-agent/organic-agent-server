package com.soma.wes.photo.dto

import com.soma.wes.global.page.PageResponse
import com.soma.wes.photo.domain.Photo
import org.springframework.data.domain.Slice

/**
 * 사진 목록 한 페이지를 만드는 데 DB에서 읽은 것 전부. `PhotoService.list`가 읽기 트랜잭션 안에서 채우고, 보기 주소 서명은
 * 연결을 놓은 뒤 이것으로 한다(#286 (b)).
 */
data class PhotoListReadDto(
    val page: Slice<Photo>,
    /** 필터를 적용한 전체 개수. 보이는 사진 목록은 0쪽에서만 센다 — 다음 쪽은 [PageResponse.UNCOUNTED]. */
    val totalCount: Long,
    val viewData: PhotoViewDataDto,
    /** 작가(스튜디오 관리자)에게는 부부의 별점·메모를 숨긴다. */
    val studioViewer: Boolean,
)
