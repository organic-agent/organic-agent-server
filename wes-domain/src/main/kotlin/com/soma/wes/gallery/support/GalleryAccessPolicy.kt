package com.soma.wes.gallery.support

import com.soma.wes.auth.dto.AccessCacheKeyDto
import com.soma.wes.auth.service.port.AccessCache
import com.soma.wes.gallery.domain.Gallery
import com.soma.wes.gallery.domain.GalleryMember
import com.soma.wes.gallery.domain.GalleryStatus
import com.soma.wes.gallery.exception.GalleryErrorCode
import com.soma.wes.gallery.exception.GalleryException
import com.soma.wes.gallery.repository.GalleryMemberRepository
import com.soma.wes.gallery.repository.GalleryRepository
import com.soma.wes.gallery.repository.requireById
import com.soma.wes.gallery.repository.requireWithLockById
import com.soma.wes.selection.repository.PhotoSelectionRepository
import com.soma.wes.studio.repository.StudioRepository
import com.soma.wes.workspace.domain.WorkspaceRole
import com.soma.wes.workspace.domain.WorkspaceType
import com.soma.wes.workspace.dto.WorkspaceAccessDto
import com.soma.wes.workspace.repository.WorkspaceMemberRepository
import com.soma.wes.workspace.repository.WorkspaceRepository
import org.springframework.stereotype.Service
import org.springframework.data.repository.findByIdOrNull
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.ZonedDateTime

/**
 * 갤러리에서 누가 무엇을 할 수 있는지.
 *
 * 작업공간 종류·소유자와 스튜디오 정지 여부는 [accessCache]가 있으면(wes-api) 거쳐 읽는다(#286 (k)) — 요청마다 같은 행을 다시 읽던 것이다.
 * 관리자의 스튜디오 정지는 최대 TTL(30초) 뒤에 반영된다. 갤러리 행과 멤버십은 캐시하지 않는다: 갤러리는 호출자가 그 행을 쓰고 잠그며
 * 상태·마감이 자주 바뀌고, 멤버십은 바뀌는 곳이 여럿이라 지울 곳을 하나 빠뜨리면 권한이 남는다.
 */
@Service
class GalleryAccessPolicy(
    private val galleryRepository: GalleryRepository,
    private val galleryMemberRepository: GalleryMemberRepository,
    private val studioRepository: StudioRepository,
    private val photoSelectionRepository: PhotoSelectionRepository,
    private val workspaceRepository: WorkspaceRepository,
    private val workspaceMemberRepository: WorkspaceMemberRepository,
    private val clock: Clock,
    private val accessCache: AccessCache?,
) {

    companion object {
        private val ACTIVE_WORKSPACE_ROLES = WorkspaceRole.entries
    }

    /** 갤러리 상태 전이·계약 장수·업로드 URL 발급·임베딩 실행·초대 발급/폐기·제출 철회. */
    @Transactional(readOnly = true)
    fun requireManager(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireById(galleryId)
        if (!isManager(gallery, userId)) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
        return gallery
    }

    /**
     * 초대 고객도 선택 중에는 분류를 정리한다. 제출과 같은 갤러리 잠금을 잡은 뒤 상태를
     * 확인해야 제출이 끝난 뒤 대기 중이던 이동이 저장되는 일을 막을 수 있다.
     * 작업공간 관리자는 제출 이후에도 기존 관리 권한을 유지한다.
     *
     * 컨셉·세부 폴더 만들기·이름 바꾸기·지우기, 세부 폴더 합치기·되돌리기, 사진 이동(`FolderService`).
     */
    @Transactional
    fun requireFolderEditor(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireWithLockById(galleryId)
        gallery.requireWritable(ZonedDateTime.now(clock))
        if (isManager(gallery, userId) || isPersonalParticipant(gallery, userId)) {
            return gallery
        }

        findMember(galleryId, userId)
        requireSelectable(gallery, personal = false)
        photoSelectionRepository.findByGalleryId(galleryId)?.requireEditable()
        return gallery
    }

    /**
     * 개인 갤러리의 두 참여자는 업로드를 함께 하되, 계약 설정은 소유자만 바꾼다.
     *
     * 업로드 URL 발급·재발급·업로드 완료·사진 휴지통 이동(`PhotoService`), AI 분석 요청·최근 잡 조회(`AnalysisService`),
     * AI로 폴더 만들기(`FolderService.createFromAnalysis`).
     */
    @Transactional(readOnly = true)
    fun requireUploader(galleryId: Long, userId: Long, lockGallery: Boolean = false): Gallery {
        val gallery = findGallery(galleryId, lockGallery)
        if (!isManager(gallery, userId) && !isPersonalParticipant(gallery, userId)) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
        gallery.requireWritable(ZonedDateTime.now(clock))
        return gallery
    }

    /**
     * 개인 갤러리 정보(이름·목표일·고를 장수) 수정. 소유자와 파트너 모두 연다.
     * 초대 갤러리는 작가가 계약으로 정하는 값이라 여기를 지나지 않는다.
     */
    @Transactional(readOnly = true)
    fun requirePersonalParticipant(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireById(galleryId)
        if (!isPersonalParticipant(gallery, userId)) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
        return gallery
    }

    /**
     * 보정 결과를 올리고 회차를 끝내는 쪽 — 작업공간 관리자(작가)와 개인 갤러리 참여자. 쓰기가 막힌 갤러리에서는 거절한다.
     *
     * 결과 업로드 URL 발급·결과 확정·파일명 매칭·회차 완료(`RetouchService.issueResultUploadUrls`·`completeResults`·
     * `matchResults`·`completeRound`).
     */
    @Transactional(readOnly = true)
    fun requireRetouchProcessor(galleryId: Long, userId: Long, lockGallery: Boolean = false): Gallery {
        val gallery = findGallery(galleryId, lockGallery)
        if (!isManager(gallery, userId) && !isPersonalParticipant(gallery, userId)) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
        gallery.requireWritable(ZonedDateTime.now(clock))
        return gallery
    }

    /**
     * 선택 마감 후에도 보정 요청은 계속되지만 종료된 갤러리에는 추가할 수 없다.
     *
     * 보정 항목 추가·사진별 요청·회차 요청 작성·요청 제출·최종 확정(`RetouchService.addPhotos`·`updatePhoto`·`updateRoundRequest`·
     * `submitRequests`·`confirm`), 보정 요청 정제(`RetouchRefinementService.refine`), 개인 갤러리 요청서 내보내기에서
     * 1차 회차를 제출할 때(`PhotoSelectionExportService.export`).
     */
    @Transactional(readOnly = true)
    fun requireRetouchRequester(galleryId: Long, userId: Long, lockGallery: Boolean = false): Gallery {
        val gallery = findGallery(galleryId, lockGallery)
        requireParticipant(gallery, userId)
        gallery.requireWritable(ZonedDateTime.now(clock))
        return gallery
    }

    /** 스튜디오 앨범을 읽는 사람은 운영 중인 스튜디오의 구성원 또는 초대 고객이다. */
    @Transactional(readOnly = true)
    fun requireStudioAlbumViewer(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireById(galleryId)
        requireStudioWorkspace(gallery)
        if (!isManager(gallery, userId)) requireParticipant(gallery, userId)
        return gallery
    }

    /** 초안 저장·발송·확정과 보정 확정을 직렬화하기 위해 갤러리부터 잠근다. */
    @Transactional
    fun requireStudioAlbumManager(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireWithLockById(galleryId)
        requireStudioWorkspace(gallery)
        if (!isManager(gallery, userId)) throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        return gallery
    }

    /** 발송 후 고객 사본을 저장하고 제출한다. 발송과 같은 잠금을 사용한다. */
    @Transactional
    fun requireStudioAlbumClient(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireWithLockById(galleryId)
        requireStudioWorkspace(gallery)
        requireParticipant(gallery, userId)
        return gallery
    }

    private fun requireStudioWorkspace(gallery: Gallery) {
        if (findWorkspace(gallery.workspaceId)?.type != WorkspaceType.STUDIO) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
    }

    /**
     * [requireRetouchProcessor]와 같은 조건을 막지 않고 묻는다(쓰기 가능 여부는 보지 않는다).
     * 보정 회차 상세·PDF가 완료 전 결과물(초안)을 함께 보여 줄지 정할 때 쓴다.
     */
    @Transactional(readOnly = true)
    fun isRetouchProcessor(galleryId: Long, userId: Long): Boolean {
        val gallery = galleryRepository.requireById(galleryId)
        return isManager(gallery, userId) || isPersonalParticipant(gallery, userId)
    }

    @Transactional(readOnly = true)
    fun isStudioManager(galleryId: Long, userId: Long): Boolean {
        val gallery = galleryRepository.requireById(galleryId)
        return findWorkspace(gallery.workspaceId)?.type == WorkspaceType.STUDIO &&
            workspaceMemberRepository.findByWorkspaceIdAndUserId(gallery.workspaceId, userId) != null
    }

    @Transactional(readOnly = true)
    fun isPersonalGallery(galleryId: Long): Boolean {
        val gallery = galleryRepository.requireById(galleryId)
        return findWorkspace(gallery.workspaceId)?.type == WorkspaceType.PERSONAL
    }

    /** 대기 화면에는 메타데이터만 공개하고 사진 조회는 기존 viewer 정책을 유지한다. */
    @Transactional(readOnly = true)
    fun requireMetadataViewer(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireById(galleryId)
        if (!hasMetadataAccess(gallery, userId)) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
        return gallery
    }

    /**
     * [requireMetadataViewer]와 같은 조건을 막지 않고 묻는다. 갤러리가 없으면 false.
     * 쿠폰 목록이 사용된 쿠폰을 갤러리 상세로 연결할지 정할 때 쓴다 — 삭제·권한 없음은 등록 화면으로 돌린다.
     */
    @Transactional(readOnly = true)
    fun isMetadataViewer(galleryId: Long, userId: Long): Boolean {
        val gallery = galleryRepository.findByIdOrNull(galleryId) ?: return false
        return hasMetadataAccess(gallery, userId)
    }

    private fun hasMetadataAccess(gallery: Gallery, userId: Long): Boolean =
        isManager(gallery, userId) || isPersonalParticipant(gallery, userId) ||
            galleryMemberRepository.findByGalleryIdAndUserId(gallery.requiredId, userId) != null

    /**
     * 초대 수락.
     */
    @Transactional(readOnly = true)
    fun requireNotManager(galleryId: Long, userId: Long) {
        val gallery = galleryRepository.requireById(galleryId)
        if (isManager(gallery, userId)) {
            throw GalleryException(GalleryErrorCode.MANAGER_CANNOT_ACCEPT_INVITE)
        }
    }

    /**
     * 선택 앨범의 담기·빼기·제출, 협업 세션 개설과 큐레이션.
     */
    @Transactional(readOnly = true)
    fun requireSelectionEditor(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireById(galleryId)
        val workspace = findWorkspace(gallery.workspaceId)
            ?: throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        val studioMember = workspace.type == WorkspaceType.STUDIO &&
            workspaceMemberRepository.findByWorkspaceIdAndUserId(gallery.workspaceId, userId) != null
        val invited = galleryMemberRepository.findByGalleryIdAndUserId(galleryId, userId) != null
        val personalParticipant = workspace.type == WorkspaceType.PERSONAL && isPersonalParticipant(gallery, userId)
        if (studioMember || (!invited && !personalParticipant)) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }

        requireSelectable(gallery, personal = workspace.type == WorkspaceType.PERSONAL)
        return gallery
    }

    /**
     * 부부의 내부 대화는 작가에게 공개하지 않는다. 마감 이후에도 대화 조회와 본인 삭제는 남긴다.
     *
     * 사진 댓글 목록·삭제(`PhotoCommentService`), 별점 목록(`PhotoRatingService.list`), 선택 동기화 번호(`SelectionSyncService.get`),
     * 요청서 내보내기(`PhotoSelectionExportService.export`), 협업 세션 목록·상세·참여자·사진·댓글 조회(`CollabSessionQueryService`).
     */
    @Transactional(readOnly = true)
    fun requireParticipantViewer(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireById(galleryId)
        requireParticipant(gallery, userId)
        return gallery
    }

    /**
     * 댓글은 선택 결과를 바꾸지 않으므로 제출 여부와 무관하지만, 갤러리의 의견 작성 기한은 지킨다.
     *
     * 사진 댓글 쓰기(`PhotoCommentService.write`).
     */
    @Transactional
    fun requireParticipantWriter(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireWithLockById(galleryId)
        val workspace = requireParticipant(gallery, userId)
        requireSelectable(gallery, personal = workspace.type == WorkspaceType.PERSONAL)
        return gallery
    }

    /**
     * 이 갤러리의 부부 참여자 — [requireParticipant]와 같은 기준이다(개인 갤러리는 작업공간 소유자·초대된 MEMBER, 스튜디오 갤러리는 초대 멤버).
     *
     * 셀렉 도우미가 "배우자"를 나를 뺀 참여자로 푼다(`AgentGalleryLoader`).
     */
    @Transactional(readOnly = true)
    fun findParticipantUserIds(galleryId: Long): Set<Long> {
        val gallery = galleryRepository.requireById(galleryId)
        val workspace = findWorkspace(gallery.workspaceId) ?: return emptySet()

        if (workspace.type == WorkspaceType.PERSONAL) {
            return workspaceMemberRepository.findAllByWorkspaceId(gallery.workspaceId)
                .filter { it.role == WorkspaceRole.MEMBER || it.userId == workspace.personalOwnerUserId }
                .map { it.userId }
                .toSet()
        }
        return galleryMemberRepository.findAllByGalleryId(galleryId).map { it.userId }.toSet()
    }

    /** 부부(초대 고객·개인 갤러리 참여자)인지 확인하고, 판단에 쓴 작업공간을 돌려준다. */
    private fun requireParticipant(gallery: Gallery, userId: Long): WorkspaceAccessDto {
        val workspace = findWorkspace(gallery.workspaceId)
            ?: throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        val membership = workspaceMemberRepository.findByWorkspaceIdAndUserId(gallery.workspaceId, userId)
        // PERSONAL_PARTNER 초대 수락은 gallery_members가 아니라 작업공간 MEMBER를 만든다.
        val personalParticipant = workspace.type == WorkspaceType.PERSONAL && membership != null &&
            (membership.role == WorkspaceRole.MEMBER || workspace.personalOwnerUserId == userId)
        val invited = galleryMemberRepository.findByGalleryIdAndUserId(gallery.requiredId, userId) != null
        // 운영 정지로 관리 기능이 막혀도 직원의 신분이 부부로 바뀌지는 않는다.
        val studioManager = workspace.type == WorkspaceType.STUDIO && membership != null
        if (studioManager || (!personalParticipant && !invited) || !gallery.isVisibleToMember) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
        return workspace
    }

    /**
     * 게스트 의견과 링크는 클라이언트의 사적 협업 정보다. 작가에게는 공개하지 않는다.
     *
     * 협업 세션 열기·사진 추가·빼기·이름 바꾸기·링크 재발급(writable = true), 링크 폐기·댓글 삭제(writable = false)
     * (`CollabSessionService`).
     */
    @Transactional
    fun requireCollabManager(galleryId: Long, userId: Long, writable: Boolean): Gallery {
        val gallery = galleryRepository.requireWithLockById(galleryId)
        requireParticipant(gallery, userId)
        if (writable) gallery.requireWritable(ZonedDateTime.now(clock))
        return gallery
    }

    /**
     * 갤러리 상세, 사진 목록, 선택 앨범 조회, 협업 결과 조회.
     */
    @Transactional(readOnly = true)
    fun requireViewer(galleryId: Long, userId: Long): Gallery {
        val gallery = galleryRepository.requireById(galleryId)
        if (isManager(gallery, userId) || isPersonalParticipant(gallery, userId)) {
            return gallery
        }

        findMember(galleryId, userId)
        // DRAFT는 아직 초대받은 사람에게 보이지 않는다.
        if (!gallery.isVisibleToMember) {
            throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
        return gallery
    }

    /**
     * 내가 관리자인 작업공간들. 휴지통의 갤러리는 숨어 있어 갤러리 관문([requireManager])을 지날 수 없으므로,
     * 휴지통 목록 · 복원 · 영구 삭제는 이 집합으로 인가한다 — 휴지통으로 보내는 것과 같은 규칙([isWorkspaceManager])이다.
     */
    @Transactional(readOnly = true)
    fun managedWorkspaceIds(userId: Long): Set<Long> =
        workspaceMemberRepository.findAllByUserId(userId)
            .map { it.workspaceId }
            .filter { isWorkspaceManager(it, userId) }
            .toSet()

    private fun isManager(gallery: Gallery, userId: Long): Boolean = isWorkspaceManager(gallery.workspaceId, userId)

    /** 개인 작업공간은 소유자만, 스튜디오는 정지되지 않은 동안 멤버 모두. */
    private fun isWorkspaceManager(workspaceId: Long, userId: Long): Boolean {
        val workspace = findWorkspace(workspaceId) ?: return false
        if (workspace.type == WorkspaceType.STUDIO &&
            !isStudioActive(workspaceId)
        ) return false
        if (workspace.type == WorkspaceType.PERSONAL) return workspace.personalOwnerUserId == userId &&
            workspaceMemberRepository.existsByWorkspaceIdAndUserIdAndRoleIn(workspaceId, userId, listOf(WorkspaceRole.OWNER))
        return workspaceMemberRepository.existsByWorkspaceIdAndUserIdAndRoleIn(
                workspaceId,
                userId,
                ACTIVE_WORKSPACE_ROLES,
            )
    }

    private fun isStudioActive(workspaceId: Long): Boolean {
        val cache = accessCache ?: return studioRepository.existsByIdAndSuspendedAtIsNull(workspaceId)
        return cache.get(AccessCacheKeyDto.studioActive(workspaceId)) { studioRepository.existsByIdAndSuspendedAtIsNull(workspaceId) }
    }

    private fun isPersonalParticipant(gallery: Gallery, userId: Long): Boolean {
        val workspace = findWorkspace(gallery.workspaceId) ?: return false
        return workspace.type == WorkspaceType.PERSONAL &&
            workspaceMemberRepository.existsByWorkspaceIdAndUserIdAndRoleIn(gallery.workspaceId, userId, ACTIVE_WORKSPACE_ROLES)
    }

    /** 쓰기 트랜잭션은 단계 전이와 순서를 맞추기 위해 첫 조회부터 잠글 수 있다. */
    private fun findGallery(galleryId: Long, lockGallery: Boolean): Gallery =
        if (lockGallery) galleryRepository.requireWithLockById(galleryId) else galleryRepository.requireById(galleryId)

    private fun findWorkspace(workspaceId: Long): WorkspaceAccessDto? {
        val cache = accessCache ?: return loadWorkspace(workspaceId)
        return cache.get(AccessCacheKeyDto.workspace(workspaceId)) { loadWorkspace(workspaceId) }
    }

    private fun loadWorkspace(workspaceId: Long): WorkspaceAccessDto? =
        workspaceRepository.findByIdOrNull(workspaceId)?.let(WorkspaceAccessDto::from)

    private fun findMember(galleryId: Long, userId: Long): GalleryMember =
        galleryMemberRepository.findByGalleryIdAndUserId(galleryId, userId)
            ?: throw GalleryException(GalleryErrorCode.GALLERY_ACCESS_DENIED)

    /**
     * 개인 갤러리의 `selectionDeadline`은 부부가 스스로 정한 목표일이라 D-day를 셀 뿐 고르기를 막지 않는다.
     * 개인 갤러리가 닫히는 때는 이용 기간 만료와 갤러리 마무리(보관)뿐이고, 둘 다 [Gallery.requireWritable]이 본다.
     */
    private fun requireSelectable(gallery: Gallery, personal: Boolean) {
        gallery.requireWritable(ZonedDateTime.now(clock))
        if (!personal && gallery.isDeadlinePassed(ZonedDateTime.now(clock))) {
            throw GalleryException(GalleryErrorCode.SELECTION_DEADLINE_PASSED)
        }
        if (gallery.status != GalleryStatus.OPEN) {
            throw GalleryException(GalleryErrorCode.GALLERY_NOT_OPEN)
        }
    }
}
