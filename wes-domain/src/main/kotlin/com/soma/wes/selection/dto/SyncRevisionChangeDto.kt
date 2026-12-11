package com.soma.wes.selection.dto

/**
 * 쓰기 한 번이 올린 변경 번호의 전후. [before] 다음부터 [after]까지는 모두 그 쓰기의 것이다 —
 * 웹은 아는 번호가 [before]와 같을 때만 [after]로 옮겨, 자기 변경 때문에 목록을 다시 읽지 않는다.
 */
data class SyncRevisionChangeDto(
    val before: Long,
    val after: Long,
)
