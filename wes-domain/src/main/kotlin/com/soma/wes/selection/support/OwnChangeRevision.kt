package com.soma.wes.selection.support

import com.soma.wes.selection.dto.SyncRevisionChangeDto
import com.soma.wes.selection.repository.SelectionSyncRepository
import org.springframework.stereotype.Component

/**
 * 내 쓰기가 올린 변경 번호의 전후를 읽는다. 호출자는 쓰기를 DB에 내보낸(flush) 뒤 같은 트랜잭션에서 부른다.
 *
 * 트리거가 변경 번호 행을 올리면 그 행 잠금은 커밋까지 이 트랜잭션의 것이라, 지금 읽은 번호 = 내 첫 쓰기 직전에 커밋된 번호 + 내가 올린 수다.
 * 그래서 잠금을 새로 잡지 않는다 — 쓰기 전에 변경 번호 행을 먼저 잠그면 사진 행 → 변경 번호 행 순서가 바뀌어 별점과 담기가 서로를 기다릴 수 있다.
 * 올린 수([bumps])는 트리거가 실제로 센 행 수와 같아야 한다. 실제보다 크게 세면 상대 변경이 내 것으로 보여 화면이 놓친다
 * (작게 세면 웹이 목록을 한 번 더 읽을 뿐이다).
 */
@Component
class OwnChangeRevision(
    private val selectionSyncRepository: SelectionSyncRepository,
) {
    fun rating(galleryId: Long, bumps: Long): SyncRevisionChangeDto? {
        if (bumps == 0L) return null
        val after = selectionSyncRepository.findByGalleryId(galleryId).ratingRevision
        return SyncRevisionChangeDto(before = after - bumps, after = after)
    }

    fun selection(galleryId: Long, bumps: Long): SyncRevisionChangeDto? {
        if (bumps == 0L) return null
        val after = selectionSyncRepository.findByGalleryId(galleryId).selectionRevision
        return SyncRevisionChangeDto(before = after - bumps, after = after)
    }
}
