package com.soma.wes.global.page

import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.data.domain.Page
import org.springframework.data.domain.Slice

/**
 * 목록 한 페이지. 페이징이 있는 모든 응답이 이 모양을 쓴다.
 */
@Schema(description = "목록 한 페이지")
data class PageResponse<T>(

    @field:Schema(description = "0부터 시작한다. 요청의 page 파라미터와 같은 기준이다.")
    val page: Int,

    val size: Int,

    @field:Schema(description = "필터를 적용한 전체 개수. 현재 페이지의 개수가 아니다. 걸러 보기 없는 사진 목록은 0쪽에서만 세고 다음 쪽은 -1이다. 상태 · 최소 점수로 걸러 보면 다음 쪽에도 전체 개수를 준다.")
    val totalCount: Long,

    val hasNext: Boolean,

    val contents: List<T>,
) {

    companion object {

        fun <T> of(found: Page<*>, contents: List<T>): PageResponse<T> = PageResponse(
            page = found.number,
            size = found.size,
            totalCount = found.totalElements,
            hasNext = found.hasNext(),
            contents = contents,
        )

        /** 개수를 따로 센(또는 세지 않은 — [UNCOUNTED]) 한 쪽. */
        fun <T> of(found: Slice<*>, totalCount: Long, contents: List<T>): PageResponse<T> = PageResponse(
            page = found.number,
            size = found.size,
            totalCount = totalCount,
            hasNext = found.hasNext(),
            contents = contents,
        )

        /** 이 쪽에서는 전체 개수를 세지 않았다. */
        const val UNCOUNTED = -1L
    }
}
