package com.soma.wes.selection.support

import com.soma.wes.selection.dto.SyncRevisionChangeDto
import org.springframework.http.HttpHeaders

/**
 * 별점 · 선택 쓰기 응답에 싣는 변경 번호 전후. 별점 응답 DTO는 전체 목록(GET photo-ratings)과 같은 모양이라
 * 본문에 필드를 늘리지 않고 헤더로 보낸다(지우기 204에도 실린다). 웹이 읽도록 CORS에 노출한다(SecurityConfig).
 */
object SyncRevisionHeaders {
    const val BEFORE = "Sync-Revision-Before"
    const val AFTER = "Sync-Revision-After"

    fun of(change: SyncRevisionChangeDto?): HttpHeaders = HttpHeaders().apply {
        if (change != null) {
            set(BEFORE, change.before.toString())
            set(AFTER, change.after.toString())
        }
    }
}
