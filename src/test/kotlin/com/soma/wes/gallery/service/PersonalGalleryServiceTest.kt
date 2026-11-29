package com.soma.wes.gallery.service

import com.soma.wes.gallery.domain.GalleryStage
import com.soma.wes.gallery.domain.GalleryStatus
import com.soma.wes.gallery.dto.request.CreatePersonalGalleryRequest
import com.soma.wes.gallery.dto.request.UpdatePersonalGalleryRequest
import com.soma.wes.gallery.exception.GalleryErrorCode
import com.soma.wes.gallery.exception.GalleryException
import com.soma.wes.gallery.support.GalleryAccessPolicy
import com.soma.wes.support.IntegrationTest
import com.soma.wes.user.fixture.UserFixture
import com.soma.wes.workspace.domain.WorkspaceMember
import com.soma.wes.workspace.domain.WorkspaceRole
import com.soma.wes.workspace.repository.WorkspaceMemberRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.ZonedDateTime

@IntegrationTest
class PersonalGalleryServiceTest @Autowired constructor(
    private val target: PersonalGalleryService,
    private val userFixture: UserFixture,
    private val members: WorkspaceMemberRepository,
    private val policy: GalleryAccessPolicy,
    private val clock: Clock,
) {
    @Test
    fun `요금제 없이 바로 접근 가능한 개인 갤러리를 만든다`() {
        // given
        val user = userFixture.사용자()

        // when
        val result = target.create(user.requiredId, CreatePersonalGalleryRequest(title = "우리 사진", maxSelectablePhotoCount = 20))

        // then
        assertSoftly { softly ->
            softly.assertThat(result.status).isEqualTo(GalleryStatus.OPEN)
            softly.assertThat(result.stage).isEqualTo(GalleryStage.UPLOAD)
            softly.assertThat(result.photoOrganizationRequired).isTrue()
            softly.assertThat(result.planId).isNull()
            softly.assertThat(result.planMaxPhotoCount).isNull()
            softly.assertThat(result.planExpiresAt).isNull()
            softly.assertThat(result.selectionDeadline).isNull()
        }
    }

    @Test
    fun `한 사람이 여러 갤러리를 같은 개인 작업공간에 만든다`() {
        // given
        val user = userFixture.사용자()

        // when
        val first = target.create(user.requiredId, CreatePersonalGalleryRequest(title = "첫 갤러리"))
        val second = target.create(user.requiredId, CreatePersonalGalleryRequest(title = "두 번째"))

        // then
        assertThat(second.workspaceId).isEqualTo(first.workspaceId)
        assertThat(second.id).isNotEqualTo(first.id)
    }

    @Test
    fun `파트너는 업로드와 담기를 함께 하고 갤러리 정보도 고친다`() {
        // given
        val owner = userFixture.사용자()
        val partner = userFixture.사용자()
        val gallery = target.create(owner.requiredId, CreatePersonalGalleryRequest(title = "함께 고르기"))
        members.save(WorkspaceMember(workspaceId = gallery.workspaceId, userId = partner.requiredId, role = WorkspaceRole.MEMBER))
        val deadline = ZonedDateTime.now(clock).plusDays(7)

        // when
        val result = target.update(gallery.id, partner.requiredId, UpdatePersonalGalleryRequest(
            title = "파트너가 바꾼 이름", selectionDeadline = deadline, maxSelectablePhotoCount = 30,
        ))

        // then
        assertThat(policy.requireUploader(gallery.id, partner.requiredId).requiredId).isEqualTo(gallery.id)
        assertThat(policy.requireSelectionEditor(gallery.id, partner.requiredId).requiredId).isEqualTo(gallery.id)
        assertThat(result.title).isEqualTo("파트너가 바꾼 이름")
        assertThat(result.maxSelectablePhotoCount).isEqualTo(30)
    }

    @Test
    fun `참여자가 아니면 고칠 수 없고 지난 날짜는 목표일이 될 수 없다`() {
        // given
        val owner = userFixture.사용자()
        val stranger = userFixture.사용자()
        val gallery = target.create(owner.requiredId, CreatePersonalGalleryRequest(title = "우리 갤러리"))

        // when & then
        assertThatThrownBy { target.update(gallery.id, stranger.requiredId, UpdatePersonalGalleryRequest("남이 바꾼 이름")) }
            .isInstanceOf(GalleryException::class.java)
            .extracting("errorCode").isEqualTo(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        assertThatThrownBy {
            target.update(gallery.id, owner.requiredId, UpdatePersonalGalleryRequest(
                title = "지난 날", selectionDeadline = ZonedDateTime.now(clock).minusDays(1),
            ))
        }.isInstanceOf(GalleryException::class.java)
            .extracting("errorCode").isEqualTo(GalleryErrorCode.INVALID_SELECTION_DEADLINE)
    }
}
