package com.soma.wes.security

import com.soma.wes.auth.service.AuthTokenProvider
import com.soma.wes.gallery.fixture.GalleryFixture
import com.soma.wes.gallery.repository.GalleryRepository
import com.soma.wes.photo.fixture.PhotoFixture
import com.soma.wes.selection.dto.request.SelectPhotosRequest
import com.soma.wes.selection.service.PhotoSelectionService
import com.soma.wes.support.IntegrationTest
import com.soma.wes.user.fixture.UserFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post

/** 실제 인증 필터와 JSON 직렬화를 지나 새 화면의 HTTP 계약을 검증한다. */
@IntegrationTest
class WireframeApiContractTest @Autowired constructor(
    private val mvc: MockMvc,
    private val tokens: AuthTokenProvider,
    private val users: UserFixture,
    private val galleries: GalleryRepository,
    private val galleryFixture: GalleryFixture,
    private val photos: PhotoFixture,
    private val selection: PhotoSelectionService,
) {

}
