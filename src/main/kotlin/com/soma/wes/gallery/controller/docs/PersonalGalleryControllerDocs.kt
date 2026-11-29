package com.soma.wes.gallery.controller.docs

import com.soma.wes.auth.domain.LoginUser
import com.soma.wes.gallery.dto.request.CreatePersonalGalleryRequest
import com.soma.wes.gallery.dto.request.UpdatePersonalGalleryRequest
import com.soma.wes.gallery.dto.response.GalleryResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity

@Tag(name = "Personal Gallery")
interface PersonalGalleryControllerDocs {
    @Operation(summary = "개인 갤러리 개설", description = "요금제·쿠폰 없이 바로 공개 상태로 만든다. 개수·사진 수·이용 기간 제한이 없다.")
    fun create(loginUser: LoginUser, request: CreatePersonalGalleryRequest): ResponseEntity<GalleryResponse>

    @Operation(summary = "개인 갤러리 설정 저장", description = "개설자와 파트너가 이름, 목표일, 목표 장수를 고친다. 지난 날짜는 400 GALLERY_400_2다.")
    fun update(loginUser: LoginUser, galleryId: Long, request: UpdatePersonalGalleryRequest): ResponseEntity<GalleryResponse>
}
