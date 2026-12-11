package com.soma.wes.photo.service

import com.soma.wes.gallery.exception.GalleryErrorCode
import com.soma.wes.gallery.exception.GalleryException
import com.soma.wes.gallery.fixture.GalleryFixture
import com.soma.wes.gallery.fixture.OpenGallery
import com.soma.wes.gallery.fixture.PersonalGalleryFixture
import com.soma.wes.photo.domain.PhotoStatus
import com.soma.wes.photo.dto.request.RatePhotoRequest
import com.soma.wes.photo.exception.PhotoErrorCode
import com.soma.wes.photo.exception.PhotoException
import com.soma.wes.photo.fixture.PhotoFixture
import com.soma.wes.photo.repository.PhotoRatingHistoryRepository
import com.soma.wes.photo.repository.PhotoRatingRepository
import com.soma.wes.user.service.UserService
import com.soma.wes.gallery.repository.GalleryRepository
import com.soma.wes.workspace.repository.WorkspaceMemberRepository
import com.soma.wes.workspace.domain.WorkspaceMember
import com.soma.wes.workspace.domain.WorkspaceRole
import org.springframework.jdbc.core.JdbcTemplate
import com.soma.wes.support.IntegrationTest
import com.soma.wes.user.fixture.UserFixture
import com.soma.wes.selection.dto.SyncRevisionChangeDto
import com.soma.wes.selection.repository.SelectionSyncRepository
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * 사진 별점을 서비스 경계에서 확인한다.
 *
 * 핵심은 "점수가 사진당 하나"라는 것이다 — 부부 두 사람이 같은 한 칸을 나눠 쓰고,
 * 누가 매겼는지로 행이 나뉘지 않는다.
 */
@IntegrationTest
class PhotoRatingServiceTest @Autowired constructor(
    private val photoRatingService: PhotoRatingService,
    private val photoService: PhotoService,
    private val galleryFixture: GalleryFixture,
    private val personalGalleryFixture: PersonalGalleryFixture,
    private val photoFixture: PhotoFixture,
    private val userFixture: UserFixture,
    private val photoRatingRepository: PhotoRatingRepository,
    private val galleries: GalleryRepository,
    private val workspaceMembers: WorkspaceMemberRepository,
    private val jdbc: JdbcTemplate,
    private val photoRatingHistoryRepository: PhotoRatingHistoryRepository,
    private val userService: UserService,
    private val selectionSyncRepository: SelectionSyncRepository,
) {

    private lateinit var fixture: OpenGallery

    @BeforeEach
    fun setUpBaseData() {
        fixture = galleryFixture.멤버와_열린_갤러리()
    }

    @Nested
    @DisplayName("별점을 매길 때")
    inner class Rate {

        @Test
        fun `부부가 매기면 상세에 실려 온다`() {
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).first()

            // when
            val result = photoRatingService.rate(
                fixture.galleryId, photoId, fixture.member.id!!, RatePhotoRequest(score = 4),
            )

            // then
            assertThat(result.score).isEqualTo(4)
            assertThat(result.ratedBy).isEqualTo(fixture.member.id!!)

            val detail = photoService.get(fixture.galleryId, photoId, fixture.member.id!!)
            assertThat(detail.score).isEqualTo(4)
        }

        @Test
        fun `STUDIO 관리자는 별점을 매길 수 없다`() {
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).first()

            assertThatThrownBy {
                photoRatingService.rate(
                    fixture.galleryId, photoId, fixture.photographer.id!!, RatePhotoRequest(score = 5),
                )
            }.isInstanceOf(GalleryException::class.java)
                .extracting("errorCode")
                .isEqualTo(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }

        @Test
        fun `다시 매기면 행이 늘지 않고 덮어써진다`() {
            // 사진당 한 행이 이 도메인의 전부다. 응답만 보면 행이 두 벌 쌓였는지 알 수 없다.
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).first()
            rate(photoId, score = 2)

            // when
            val result = photoRatingService.rate(
                fixture.galleryId, photoId, fixture.member.id!!, RatePhotoRequest(score = 5),
            )

            // then
            assertThat(result.score).isEqualTo(5)
            // 마지막에 매긴 사람으로 바뀐다.
            assertThat(result.ratedBy).isEqualTo(fixture.member.id!!)
            assertThat(photoRatingRepository.count()).isEqualTo(1L)
        }

        @Test
        fun `범위를 벗어난 점수는 거부한다`() {
            // HTTP 경계에서는 컨트롤러의 @Min·@Max가 먼저 걸러 GLOBAL 코드가 나간다. 서비스를
            // 직접 부르면 그 검증이 돌지 않으므로, 도메인의 두 번째 방어선(PhotoRating의
            // 점수 검증)이 PHOTO_400_4를 던지는 것을 여기서 확인한다.
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).first()

            // when & then
            listOf(0, 6).forEach { score ->
                assertThatThrownBy {
                    photoRatingService.rate(
                        fixture.galleryId, photoId, fixture.member.id!!, RatePhotoRequest(score = score),
                    )
                }
                    .isInstanceOf(PhotoException::class.java)
                    .extracting("errorCode")
                    .isEqualTo(PhotoErrorCode.INVALID_SCORE)
            }

            assertThat(photoRatingRepository.count()).isEqualTo(0L)
        }

        @Test
        fun `다른 갤러리의 사진에는 매길 수 없다`() {
            // 인가는 galleryId로 끝난다. 사진을 id만으로 찾으면 그 확인이 무의미해진다.
            // given
            val otherFixture = galleryFixture.멤버와_열린_갤러리()
            val otherPhotoId = photoFixture.업로드된_사진(otherFixture.galleryId, count = 1).first()

            // when & then
            assertThatThrownBy {
                photoRatingService.rate(
                    fixture.galleryId, otherPhotoId, fixture.member.id!!, RatePhotoRequest(score = 5),
                )
            }
                .isInstanceOf(PhotoException::class.java)
                .extracting("errorCode")
                .isEqualTo(PhotoErrorCode.PHOTO_NOT_FOUND)
        }

        @Test
        fun `갤러리와 무관한 사용자는 매길 수 없다`() {
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).first()
            val stranger = userFixture.사용자()

            // when & then
            assertThatThrownBy {
                photoRatingService.rate(
                    fixture.galleryId, photoId, stranger.id!!, RatePhotoRequest(score = 5),
                )
            }
                .isInstanceOf(GalleryException::class.java)
                .extracting("errorCode")
                .isEqualTo(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }

        @Test
        fun `마감이 지나면 초대 멤버는 매길 수 없다`() {
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).first()
            galleryFixture.마감_지남(fixture.galleryId)

            // when & then
            assertThatThrownBy {
                photoRatingService.rate(
                    fixture.galleryId, photoId, fixture.member.id!!, RatePhotoRequest(score = 5),
                )
            }
                .isInstanceOf(GalleryException::class.java)
                .extracting("errorCode")
                .isEqualTo(GalleryErrorCode.SELECTION_DEADLINE_PASSED)

            assertThat(photoRatingRepository.count()).isZero()
        }

        @Test
        fun `개인 갤러리는 목표일이 지나도 매기고 지울 수 있다`() {
            // given
            val personal = personalGalleryFixture.파트너와_개인_갤러리()
            val photoId = photoFixture.업로드된_사진(personal.galleryId, count = 1).first()
            galleryFixture.마감_지남(personal.galleryId)

            // when
            val result = photoRatingService.rate(personal.galleryId, photoId, personal.partnerId, RatePhotoRequest(score = 5))
            photoRatingService.clear(personal.galleryId, photoId, personal.ownerId)

            // then
            assertThat(result.score).isEqualTo(5)
            assertThat(photoRatingRepository.count()).isZero()
        }
    }

    @Nested
    @DisplayName("별점을 지울 때")
    inner class Remove {

        @Test
        fun `지우면 상세에서도 사라진다`() {
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).first()
            rate(photoId, score = 3)

            // when
            photoRatingService.clear(fixture.galleryId, photoId, fixture.member.id!!)

            // then
            assertThat(photoRatingRepository.count()).isEqualTo(0L)
            val detail = photoService.get(fixture.galleryId, photoId, fixture.member.id!!)
            assertThat(detail.score).isNull()
        }

        @Test
        fun `매긴 적 없어도 성공한다`() {
            // 만들려는 상태(점수 없음)가 이미 그것이라 다시 보내도 결과가 같다.
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).first()

            // when
            photoRatingService.clear(fixture.galleryId, photoId, fixture.member.id!!)

            // then
            assertThat(photoRatingRepository.count()).isEqualTo(0L)
        }
    }

    @Nested
    @DisplayName("목록에서 별점으로 거를 때")
    inner class FilterByScore {

        @Test
        fun `스튜디오는 고객 별점을 볼 수도 필터로 추론할 수도 없다`() {
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).single()
            rate(photoId, score = 5)

            val list = photoService.list(fixture.galleryId, fixture.photographer.requiredId, null, null, page = 0, size = 20)
            assertThat(list.contents.single().score).isNull()
            assertThat(photoService.get(fixture.galleryId, photoId, fixture.photographer.requiredId).score).isNull()
            assertThatThrownBy {
                photoService.list(fixture.galleryId, fixture.photographer.requiredId, null, 4, page = 0, size = 20)
            }.isInstanceOf(GalleryException::class.java)
                .extracting("errorCode").isEqualTo(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }

        @Test
        fun `목록에 별점이 함께 오고 최소 점수로 거를 수 있다`() {
            // given
            val photoIds = photoFixture.업로드된_사진(fixture.galleryId, count = 3)
            rate(photoIds[0], score = 5)
            rate(photoIds[1], score = 3)

            // when
            val all = list()
            val filtered = list(minScore = 4)

            // then
            assertSoftly { softly ->
                softly.assertThat(all.contents).hasSize(3)
                softly.assertThat(all.contents[0].score).isEqualTo(5)
                softly.assertThat(all.contents[1].score).isEqualTo(3)
                // 아무도 매기지 않은 사진은 null이다.
                softly.assertThat(all.contents[2].score).isNull()
            }
            assertSoftly { softly ->
                // 별점이 없는 사진도 함께 빠진다.
                softly.assertThat(filtered.contents).hasSize(1)
                softly.assertThat(filtered.contents[0].photoId).isEqualTo(photoIds[0])
                softly.assertThat(filtered.totalCount).isEqualTo(1L)
            }
        }

        @Test
        fun `범위를 벗어난 minScore는 거부한다`() {
            // 조용히 빈 목록을 주면 화면에는 "고른 사진이 없다"로 보인다.
            // when & then
            assertThatThrownBy { list(minScore = 9) }
                .isInstanceOf(PhotoException::class.java)
                .extracting("errorCode")
                .isEqualTo(PhotoErrorCode.INVALID_SCORE)
        }

        @Test
        fun `상태와 최소 점수를 함께 걸 수 있다`() {
            // given
            val uploadedIds = photoFixture.업로드된_사진(fixture.galleryId, count = 2)
            val pendingId = photoFixture.대기중_사진(fixture.galleryId, count = 1).first()
            rate(uploadedIds[0], score = 5)
            rate(pendingId, score = 5)

            // when
            val result = list(status = PhotoStatus.UPLOADED, minScore = 4)

            // then
            assertThat(result.contents).hasSize(1)
            assertThat(result.contents[0].photoId).isEqualTo(uploadedIds[0])
        }
    }

    @Test
    fun `고객이 스튜디오에 합류하면 중복 소속이나 운영 정지로 별점 권한이 되살아나지 않는다`() {
        val photoId = photoFixture.업로드된_사진(fixture.galleryId, 1).single()
        rate(photoId, 5)
        val gallery = galleries.findById(fixture.galleryId).orElseThrow()
        workspaceMembers.save(WorkspaceMember(gallery.workspaceId, fixture.member.requiredId, WorkspaceRole.MEMBER))

        fun verifyPrivacy() {
            assertThat(photoService.get(fixture.galleryId, photoId, fixture.member.requiredId).score).isNull()
            assertThatThrownBy { rate(photoId, 4) }
                .isInstanceOf(GalleryException::class.java)
                .extracting("errorCode").isEqualTo(GalleryErrorCode.GALLERY_ACCESS_DENIED)
        }
        verifyPrivacy()
        jdbc.update("update studios set suspended_at = now() where workspace_id = ?", gallery.workspaceId)
        verifyPrivacy()
    }

    @Nested
    @DisplayName("별점 기록을 남기고 읽을 때")
    inner class History {

        @Test
        fun `별점 행이 실제로 바뀐 때만 한 줄씩 최신순으로 남는다`() {
            // given
            val personal = personalGalleryFixture.파트너와_개인_갤러리()
            val photoId = photoFixture.업로드된_사진(personal.galleryId, count = 1).single()
            fun rateAs(userId: Long, score: Int) = photoRatingService.rate(personal.galleryId, photoId, userId, RatePhotoRequest(score = score))

            // when
            rateAs(personal.ownerId, 4) // 처음 매김 → 남김
            rateAs(personal.ownerId, 5) // 점수 변경 → 남김
            rateAs(personal.ownerId, 5) // 같은 사람 같은 점수 → 안 남김
            rateAs(personal.partnerId, 5) // 같은 점수, 사람만 바뀜 → 남김
            photoRatingService.clear(personal.galleryId, photoId, personal.ownerId) // 지움 → 남김(지운 사람)
            photoRatingService.clear(personal.galleryId, photoId, personal.ownerId) // 없는 별점 지움 → 안 남김
            val history = photoRatingService.history(personal.galleryId, photoId, personal.partnerId)

            // then
            assertThat(history.map { it.score to it.ratedBy }).containsExactly(
                null to personal.ownerId,
                5 to personal.partnerId,
                5 to personal.ownerId,
                4 to personal.ownerId,
            )
            assertThat(history.map { it.id }).isSortedAccordingTo(Comparator.reverseOrder())
        }

        @Test
        fun `기록 한 줄마다 별점 변경 번호가 하나 오르고 기록이 없으면 그대로다`() {
            // 웹은 ratingRevision이 바뀔 때만 열린 사진의 기록을 다시 읽는다. 둘이 어긋나면 기록을 놓친다.
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).single()
            val memberId = fixture.member.requiredId
            val steps: List<() -> Unit> = listOf(
                { rate(photoId, score = 3) },
                { rate(photoId, score = 3) },
                { rate(photoId, score = 1) },
                { photoRatingService.clear(fixture.galleryId, photoId, memberId) },
                { photoRatingService.clear(fixture.galleryId, photoId, memberId) },
            )

            // when
            val deltas = steps.map { step ->
                val revisionBefore = ratingRevision(fixture.galleryId)
                val historyBefore = photoRatingHistoryRepository.count()
                step()
                (ratingRevision(fixture.galleryId) - revisionBefore) to (photoRatingHistoryRepository.count() - historyBefore)
            }

            // then
            assertThat(deltas).containsExactly(1L to 1L, 0L to 0L, 1L to 1L, 1L to 1L, 0L to 0L)
        }

        @Test
        fun `최신 50건까지만 준다`() {
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).single()
            for (i in 0 until 51) rate(photoId, score = i % 5 + 1)

            // when
            val history = photoRatingService.history(fixture.galleryId, photoId, fixture.member.requiredId)

            // then
            assertThat(photoRatingHistoryRepository.count()).isEqualTo(51L)
            assertThat(history).hasSize(50)
            assertThat(history.first().score).isEqualTo(50 % 5 + 1)
        }

        @Test
        fun `사진을 영구 삭제하거나 매긴 사람이 탈퇴하면 기록도 사라진다`() {
            // given
            val personal = personalGalleryFixture.파트너와_개인_갤러리()
            val (deletedPhotoId, keptPhotoId) = photoFixture.업로드된_사진(personal.galleryId, count = 2)
            photoRatingService.rate(personal.galleryId, deletedPhotoId, personal.ownerId, RatePhotoRequest(score = 4))
            photoRatingService.rate(personal.galleryId, keptPhotoId, personal.ownerId, RatePhotoRequest(score = 2))
            photoRatingService.rate(personal.galleryId, keptPhotoId, personal.partnerId, RatePhotoRequest(score = 5))

            // when
            jdbc.update("delete from photos where id = ?", deletedPhotoId)
            userService.delete(personal.partnerId)

            // then
            val remaining = photoRatingHistoryRepository.findAll()
            assertThat(remaining.map { it.photoId to it.ratedBy }).containsExactly(keptPhotoId to personal.ownerId)
        }

        @Test
        fun `작가와 관계없는 사용자는 기록을 읽을 수 없다`() {
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).single()
            val stranger = userFixture.사용자()

            // when & then
            for (userId in listOf(fixture.photographer.requiredId, stranger.requiredId)) {
                assertThatThrownBy { photoRatingService.history(fixture.galleryId, photoId, userId) }
                    .isInstanceOf(GalleryException::class.java)
                    .extracting("errorCode").isEqualTo(GalleryErrorCode.GALLERY_ACCESS_DENIED)
            }
        }

        @Test
        fun `다른 갤러리의 사진과 휴지통 사진은 없는 사진이다`() {
            // given
            val trashedId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).single()
            rate(trashedId, score = 4)
            jdbc.update("update photos set deleted_at = current_timestamp where id = ?", trashedId)
            val other = galleryFixture.멤버와_열린_갤러리()
            val otherPhotoId = photoFixture.업로드된_사진(other.galleryId, count = 1).single()

            // when & then
            for (photoId in listOf(trashedId, otherPhotoId)) {
                assertThatThrownBy { photoRatingService.history(fixture.galleryId, photoId, fixture.member.requiredId) }
                    .isInstanceOf(PhotoException::class.java)
                    .extracting("errorCode").isEqualTo(PhotoErrorCode.PHOTO_NOT_FOUND)
            }
        }

        private fun ratingRevision(galleryId: Long): Long =
            jdbc.queryForList("select rating_revision from gallery_selection_sync where gallery_id = ?", Long::class.java, galleryId)
                .firstOrNull() ?: 0L
    }

    @Nested
    @DisplayName("공유 별점 전체를 읽을 때")
    inner class Snapshot {
        @Test
        fun `파트너가 같은 점수로 덮어써도 목록과 그리드에 마지막 사람이 남는다`() {
            // given
            val personal = personalGalleryFixture.파트너와_개인_갤러리()
            val photoId = photoFixture.업로드된_사진(personal.galleryId, count = 1).single()
            photoRatingService.rate(personal.galleryId, photoId, personal.ownerId, RatePhotoRequest(score = 5))

            // when
            val written = photoRatingService.rate(personal.galleryId, photoId, personal.partnerId, RatePhotoRequest(score = 5))
            val snapshot = photoRatingService.list(personal.galleryId, personal.ownerId).single()
            val grid = photoService.list(personal.galleryId, personal.ownerId, null, null, page = 0, size = 20).contents.single()

            // then
            assertSoftly { softly ->
                softly.assertThat(snapshot.ratedBy).isEqualTo(personal.partnerId)
                softly.assertThat(snapshot.updatedAt).isNotNull()
                softly.assertThat(written.updatedAt?.toInstant()).isEqualTo(snapshot.updatedAt?.toInstant())
                softly.assertThat(grid.ratedBy).isEqualTo(personal.partnerId)
                softly.assertThat(grid.ratedAt?.toInstant()).isEqualTo(snapshot.updatedAt?.toInstant())
                softly.assertThat(photoRatingRepository.count()).isEqualTo(1L)
            }
        }

        @Test
        fun `삭제한 별점과 다른 갤러리와 휴지통 사진을 제외한다`() {
            // given
            val ids = photoFixture.업로드된_사진(fixture.galleryId, count = 4)
            for (id in ids.take(3)) rate(id, score = 4)
            val other = galleryFixture.멤버와_열린_갤러리()
            val otherId = photoFixture.업로드된_사진(other.galleryId, count = 1).single()
            photoRatingService.rate(other.galleryId, otherId, other.member.requiredId, RatePhotoRequest(score = 5))

            // when
            photoRatingService.clear(fixture.galleryId, ids[0], fixture.member.requiredId)
            jdbc.update("update photos set deleted_at = current_timestamp where id = ?", ids[1])
            val snapshot = photoRatingService.list(fixture.galleryId, fixture.member.requiredId)

            // then
            assertThat(snapshot.map { it.photoId }).containsExactly(ids[2])
        }

        @Test
        fun `작가와 관계없는 사용자는 별점 목록을 읽을 수 없다`() {
            // given
            val stranger = userFixture.사용자()

            // when & then
            for (userId in listOf(fixture.photographer.requiredId, stranger.requiredId)) {
                assertThatThrownBy { photoRatingService.list(fixture.galleryId, userId) }
                    .isInstanceOf(GalleryException::class.java)
                    .extracting("errorCode").isEqualTo(GalleryErrorCode.GALLERY_ACCESS_DENIED)
            }
        }

        @Test
        fun `작가에게는 점수와 작업자 정보가 함께 숨겨진다`() {
            // given
            val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).single()
            rate(photoId, score = 4)

            // when
            val photo = photoService.list(fixture.galleryId, fixture.photographer.requiredId, null, null, page = 0, size = 20).contents.single()

            // then
            assertSoftly { softly ->
                softly.assertThat(photo.score).isNull()
                softly.assertThat(photo.ratedBy).isNull()
                softly.assertThat(photo.ratedAt).isNull()
            }
        }
    }

    // --- helpers ---

    private fun rate(photoId: Long, score: Int) {
        photoRatingService.rate(fixture.galleryId, photoId, fixture.member.id!!, RatePhotoRequest(score = score))
    }

    private fun list(status: PhotoStatus? = null, minScore: Int? = null) =
        photoService.list(fixture.galleryId, fixture.member.id!!, status, minScore, page = 0, size = 20)

    @Nested
    @DisplayName("내 쓰기가 올린 변경 번호를 돌려줄 때")
    inner class OwnChangeRevision {

        private fun ratingRevision(galleryId: Long): Long = selectionSyncRepository.findByGalleryId(galleryId).ratingRevision

        @Test
        fun `새로 매기기와 바꾸기와 지우기는 DB 변경 번호의 직전과 직후를 돌려준다`() {
            // given
            val gallery = personalGalleryFixture.파트너와_개인_갤러리()
            val photoId = photoFixture.업로드된_사진(gallery.galleryId, count = 1).single()
            val start = ratingRevision(gallery.galleryId)

            // when
            val rated = photoRatingService.rateTracked(gallery.galleryId, photoId, gallery.ownerId, RatePhotoRequest(score = 3))
            val afterRate = ratingRevision(gallery.galleryId)
            val changed = photoRatingService.rateTracked(gallery.galleryId, photoId, gallery.ownerId, RatePhotoRequest(score = 5))
            val afterChange = ratingRevision(gallery.galleryId)
            val cleared = photoRatingService.clearTracked(gallery.galleryId, photoId, gallery.ownerId)

            // then
            assertSoftly { softly ->
                softly.assertThat(afterRate).isEqualTo(start + 1)
                softly.assertThat(rated.revision).isEqualTo(SyncRevisionChangeDto(before = start, after = afterRate))
                softly.assertThat(rated.rating.score).isEqualTo(3)
                softly.assertThat(changed.revision).isEqualTo(SyncRevisionChangeDto(before = afterRate, after = afterChange))
                softly.assertThat(cleared).isEqualTo(SyncRevisionChangeDto(before = afterChange, after = ratingRevision(gallery.galleryId)))
            }
        }

        @Test
        fun `번호가 오르지 않는 쓰기는 전후를 주지 않는다`() {
            // given
            val gallery = personalGalleryFixture.파트너와_개인_갤러리()
            val photoId = photoFixture.업로드된_사진(gallery.galleryId, count = 1).single()
            photoRatingService.rate(gallery.galleryId, photoId, gallery.ownerId, RatePhotoRequest(score = 4))
            val rated = ratingRevision(gallery.galleryId)

            // when
            val same = photoRatingService.rateTracked(gallery.galleryId, photoId, gallery.ownerId, RatePhotoRequest(score = 4))
            val afterSame = ratingRevision(gallery.galleryId)
            photoRatingService.clear(gallery.galleryId, photoId, gallery.ownerId)
            val cleared = ratingRevision(gallery.galleryId)
            val clearedAgain = photoRatingService.clearTracked(gallery.galleryId, photoId, gallery.ownerId)

            // then
            assertSoftly { softly ->
                softly.assertThat(same.revision).isNull()
                softly.assertThat(afterSame).isEqualTo(rated)
                softly.assertThat(clearedAgain).isNull()
                softly.assertThat(ratingRevision(gallery.galleryId)).isEqualTo(cleared)
            }
        }

        @Test
        fun `상대가 매긴 점수와 같은 점수로 덮어써도 매긴 사람이 바뀌어 번호 하나를 돌려준다`() {
            // given
            val gallery = personalGalleryFixture.파트너와_개인_갤러리()
            val photoId = photoFixture.업로드된_사진(gallery.galleryId, count = 1).single()
            photoRatingService.rate(gallery.galleryId, photoId, gallery.partnerId, RatePhotoRequest(score = 4))
            val before = ratingRevision(gallery.galleryId)

            // when
            val overwritten = photoRatingService.rateTracked(gallery.galleryId, photoId, gallery.ownerId, RatePhotoRequest(score = 4))

            // then
            assertThat(overwritten.revision).isEqualTo(SyncRevisionChangeDto(before = before, after = before + 1))
            assertThat(ratingRevision(gallery.galleryId)).isEqualTo(before + 1)
        }

        @Test
        fun `부부가 동시에 매겨도 돌려준 전후 구간이 겹치지 않고 빈틈없이 이어진다`() {
            // given
            val gallery = personalGalleryFixture.파트너와_개인_갤러리()
            val photoIds = photoFixture.업로드된_사진(gallery.galleryId, count = 4)
            val start = ratingRevision(gallery.galleryId)

            // when
            val changes = Executors.newFixedThreadPool(4).use { executor ->
                photoIds.mapIndexed { index, photoId ->
                    val userId = if (index % 2 == 0) gallery.ownerId else gallery.partnerId
                    executor.submit(Callable {
                        listOf(2, 4).mapNotNull { score ->
                            photoRatingService.rateTracked(gallery.galleryId, photoId, userId, RatePhotoRequest(score = score)).revision
                        }
                    })
                }.flatMap { it.get(10, TimeUnit.SECONDS) }
            }

            // then
            val ordered = changes.sortedBy { it.before }
            assertSoftly { softly ->
                softly.assertThat(ordered.map { it.after - it.before }).hasSize(8).containsOnly(1L)
                softly.assertThat(ordered.map { it.before }).isEqualTo((start until start + 8).toList())
                softly.assertThat(ratingRevision(gallery.galleryId)).isEqualTo(start + 8)
            }
        }
    }
}
