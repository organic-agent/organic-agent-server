package com.soma.wes.photo.support

import com.soma.wes.gallery.fixture.GalleryFixture
import com.soma.wes.photo.domain.PhotoAnalysis
import com.soma.wes.photo.fixture.PhotoFixture
import com.soma.wes.photo.repository.PhotoAnalysisRepository
import com.soma.wes.support.IntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

@IntegrationTest
class PgVectorBinaryTest @Autowired constructor(
    private val galleryFixture: GalleryFixture,
    private val photoFixture: PhotoFixture,
    private val photoAnalysisRepository: PhotoAnalysisRepository,
) {

    @Test
    fun `DB가 이진으로 준 벡터를 풀면 저장한 값과 비트까지 같다`() {
        // given — 정수가 아닌 값, 음수, 아주 작은 값, 0 이 섞인 벡터
        val galleryId = galleryFixture.멤버와_열린_갤러리().galleryId
        val vector = FloatArray(PhotoAnalysis.EMBEDDING_DIMENSION) { i -> ((i * 37 % 101) - 50) / 1234.5678f }
            .also { it[3] = 0f; it[7] = 1.0e-7f; it[11] = -0.99999994f }
        val photoId = photoFixture.업로드된_사진(galleryId, 1).single()
        photoFixture.벡터_적재(photoId, vector)

        // when
        val read = photoAnalysisRepository.findAllEmbeddingByPhotoIdIn(listOf(photoId)).single()

        // then
        assertThat(read.photoId).isEqualTo(photoId)
        assertThat(PgVectorBinary.decode(read.vectorBytes)).containsExactly(*vector)
    }

    @Test
    fun `벡터가 없는 사진은 빠진다`() {
        // given
        val galleryId = galleryFixture.멤버와_열린_갤러리().galleryId
        val (withVector, withoutVector) = photoFixture.업로드된_사진(galleryId, 2)
        photoFixture.벡터_적재(withVector, FloatArray(PhotoAnalysis.EMBEDDING_DIMENSION) { 0.5f })

        // when
        val read = photoAnalysisRepository.findAllEmbeddingByPhotoIdIn(listOf(withVector, withoutVector))

        // then
        assertThat(read.map { it.photoId }).containsExactly(withVector)
    }

    @Test
    fun `사진 id 가 없으면 빈 결과다`() {
        // when
        val read = photoAnalysisRepository.findAllEmbeddingByPhotoIdIn(emptyList())

        // then
        assertThat(read).isEmpty()
    }

    @Test
    fun `길이가 차원 수와 맞지 않으면 버그로 멈춘다`() {
        // given — 차원 수 2 인데 숫자는 하나뿐
        val broken = byteArrayOf(0, 2, 0, 0, 0x3f, 0x80.toByte(), 0, 0)

        // when & then
        assertThatThrownBy { PgVectorBinary.decode(broken) }
            .isInstanceOf(IllegalStateException::class.java)
    }
}
