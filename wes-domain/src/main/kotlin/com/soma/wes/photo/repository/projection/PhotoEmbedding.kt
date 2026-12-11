package com.soma.wes.photo.repository.projection

/**
 * 사진 하나의 DINOv3 벡터를 pgvector 이진 표현([vectorBytes])째 담는다. 벡터가 정말 필요한 사진(추천 범위 폴더)만 골라 읽을 때 쓴다.
 * 숫자로 푸는 것은 [com.soma.wes.photo.support.PgVectorBinary.decode].
 */
interface PhotoEmbedding {
    val photoId: Long
    val vectorBytes: ByteArray
}
