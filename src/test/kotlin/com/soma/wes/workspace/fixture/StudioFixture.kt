package com.soma.wes.workspace.fixture

import com.soma.wes.user.domain.User
import com.soma.wes.user.fixture.UserFixture
import com.soma.wes.workspace.domain.Workspace
import com.soma.wes.workspace.domain.WorkspaceMember
import com.soma.wes.workspace.domain.WorkspaceRole
import com.soma.wes.workspace.domain.WorkspaceType
import com.soma.wes.workspace.repository.WorkspaceMemberRepository
import com.soma.wes.workspace.repository.WorkspaceRepository
import org.springframework.stereotype.Component

/** 스튜디오 작업공간. 스튜디오 API 는 없앴지만 권한 규칙의 STUDIO 분기는 남아 있어 테스트는 작업공간을 직접 만든다. */
data class StudioWorkspace(val workspaceId: Long, val name: String) {
    val id: Long get() = workspaceId
    val requiredId: Long get() = workspaceId
}

@Component
class StudioFixture(
    private val userFixture: UserFixture,
    private val workspaceRepository: WorkspaceRepository,
    private val workspaceMemberRepository: WorkspaceMemberRepository,
) {

    /** 스튜디오 작업공간을 가진 사용자. 작업공간을 지정하는 갤러리 생성 API 가 이것을 요구한다. */
    fun 작가(): User {
        val user = userFixture.사용자()
        스튜디오(user)
        return user
    }

    fun 스튜디오(owner: User): StudioWorkspace {
        val workspace = workspaceRepository.save(Workspace.studio("테스트 스튜디오"))
        workspaceMemberRepository.save(
            WorkspaceMember(
                workspaceId = workspace.requiredId,
                userId = owner.requiredId,
                role = WorkspaceRole.OWNER,
            ),
        )
        return StudioWorkspace(workspace.requiredId, workspace.name)
    }

    fun 소유_스튜디오(owner: User): StudioWorkspace = workspaceMemberRepository.findAllByUserId(owner.requiredId)
        .asSequence()
        .mapNotNull { workspaceRepository.findById(it.workspaceId).orElse(null) }
        .first { it.type == WorkspaceType.STUDIO }
        .let { StudioWorkspace(it.requiredId, it.name) }
}
