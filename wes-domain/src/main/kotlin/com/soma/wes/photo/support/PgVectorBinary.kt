package com.soma.wes.photo.support

import java.nio.ByteBuffer

/**
 * pgvector `vector`의 이진 표현(`vector_send`) 풀기. 형식은 pgvector `src/vector.c`의 `vector_send`다 —
 * 2바이트 차원 수, 2바이트 예비(0), 그 뒤 float4가 차원 수만큼, 모두 빅엔디언(네트워크 순서).
 * 엔티티 매핑이 쓰는 글자 표현보다 세 배 작고 파싱이 없다([com.soma.wes.photo.repository.PhotoAnalysisRepository.findAllEmbeddingByPhotoIdIn]).
 */
object PgVectorBinary {

    /** 차원 수(int16) + 예비(int16). */
    private const val HEADER_BYTES = 4

    fun decode(bytes: ByteArray): FloatArray {
        val buffer = ByteBuffer.wrap(bytes)
        val dimension = buffer.short.toInt()
        buffer.short
        if (bytes.size != HEADER_BYTES + dimension * Float.SIZE_BYTES) {
            error("pgvector 이진 표현의 길이(${bytes.size})가 차원 수($dimension)와 맞지 않는다 — vector_send 가 아닌 값을 읽었다")
        }
        return FloatArray(dimension).also { buffer.asFloatBuffer().get(it) }
    }
}
