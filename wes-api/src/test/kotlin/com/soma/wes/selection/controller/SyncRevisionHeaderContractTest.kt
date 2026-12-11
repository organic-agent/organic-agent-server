package com.soma.wes.selection.controller

import com.soma.wes.auth.service.AuthTokenProvider
import com.soma.wes.gallery.fixture.GalleryFixture
import com.soma.wes.photo.fixture.PhotoFixture
import com.soma.wes.selection.support.SyncRevisionHeaders
import com.soma.wes.support.IntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put

/**
 * 별점 · 담기 응답이 내 쓰기가 올린 변경 번호 전후를 헤더로 싣는지, 웹이 다른 출처에서 그 헤더를 읽을 수 있게
 * CORS로 드러내는지 본다. 전후 값의 정확성은 서비스 테스트(`PhotoRatingServiceTest` · `PhotoSelectionServiceTest`)가 본다.
 */
@IntegrationTest
class SyncRevisionHeaderContractTest @Autowired constructor(
    private val mvc: MockMvc,
    private val tokens: AuthTokenProvider,
    private val galleryFixture: GalleryFixture,
    private val photoFixture: PhotoFixture,
) {
    @Test
    fun `별점을 바꾸면 전후를 헤더로 싣고 번호가 그대로면 싣지 않는다`() {
        // given
        val fixture = galleryFixture.멤버와_열린_갤러리()
        val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).single()
        val token = tokens.generateAccessToken(fixture.member).value
        val path = "/api/v1/galleries/${fixture.galleryId}/photos/$photoId/rating"

        // when
        val rated = mvc.put(path) {
            header("Authorization", "Bearer $token")
            header("Origin", WEB_ORIGIN)
            contentType = MediaType.APPLICATION_JSON
            content = """{"score":4}"""
        }.andExpect {
            status { isOk() }
            header { string("Access-Control-Expose-Headers", containsString(SyncRevisionHeaders.BEFORE)) }
            header { string("Access-Control-Expose-Headers", containsString(SyncRevisionHeaders.AFTER)) }
        }.andReturn().response
        val unchanged = mvc.put(path) {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"score":4}"""
        }.andExpect { status { isOk() } }.andReturn().response
        val cleared = mvc.delete(path) {
            header("Authorization", "Bearer $token")
        }.andExpect { status { isNoContent() } }.andReturn().response

        // then
        val ratedAfter = rated.getHeader(SyncRevisionHeaders.AFTER)?.toLong()
        assertThat(ratedAfter).isNotNull()
        assertThat(rated.getHeader(SyncRevisionHeaders.BEFORE)?.toLong()).isEqualTo(ratedAfter?.minus(1))
        assertThat(unchanged.getHeader(SyncRevisionHeaders.BEFORE)).isNull()
        assertThat(unchanged.getHeader(SyncRevisionHeaders.AFTER)).isNull()
        assertThat(cleared.getHeader(SyncRevisionHeaders.BEFORE)?.toLong()).isEqualTo(ratedAfter)
        assertThat(cleared.getHeader(SyncRevisionHeaders.AFTER)?.toLong()).isEqualTo(ratedAfter?.plus(1))
    }

    @Test
    fun `사진을 담고 빼면 전후를 헤더로 싣는다`() {
        // given
        val fixture = galleryFixture.멤버와_열린_갤러리()
        val photoId = photoFixture.업로드된_사진(fixture.galleryId, count = 1).single()
        val token = tokens.generateAccessToken(fixture.member).value
        val path = "/api/v1/galleries/${fixture.galleryId}/photo-selection/photos"
        val body = """{"photoIds":[$photoId]}"""

        // when
        val selected = mvc.post(path) {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andExpect { status { isOk() } }.andReturn().response
        val deselected = mvc.delete(path) {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andExpect { status { isOk() } }.andReturn().response

        // then
        val selectedAfter = selected.getHeader(SyncRevisionHeaders.AFTER)?.toLong()
        assertThat(selectedAfter).isNotNull()
        assertThat(selected.getHeader(SyncRevisionHeaders.BEFORE)?.toLong()).isEqualTo(selectedAfter?.minus(2))
        assertThat(deselected.getHeader(SyncRevisionHeaders.BEFORE)?.toLong()).isEqualTo(selectedAfter)
        assertThat(deselected.getHeader(SyncRevisionHeaders.AFTER)?.toLong()).isEqualTo(selectedAfter?.plus(1))
    }

    private companion object {
        /** `wes-test-common.yml`의 `cors.allowed-origins`. */
        const val WEB_ORIGIN = "http://localhost:3000"
    }
}
