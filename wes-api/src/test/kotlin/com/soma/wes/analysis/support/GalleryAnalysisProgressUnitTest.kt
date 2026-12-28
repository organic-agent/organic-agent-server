package com.soma.wes.analysis.support

import com.soma.wes.photo.repository.projection.GalleryAnalysisProgress
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.junit.jupiter.api.Test

class GalleryAnalysisProgressUnitTest {

    @Test
    fun `점수를 기다리면 CLIP 이 다 차야 categorize 를 보내고, 기다리지 않으면 벡터만 다 차면 보낸다`() {
        // given
        val embeddedOnly = progress(embedded = 100, scored = 40)
        val fullyScored = progress(embedded = 100, scored = 100)
        val stillUploading = progress(embedded = 100, scored = 100, livePending = 3)

        // when & then
        assertSoftly { softly ->
            softly.assertThat(embeddedOnly.isReadyToCategorize(waitForScore = true)).isFalse()
            softly.assertThat(embeddedOnly.isReadyToCategorize(waitForScore = false)).isTrue()
            softly.assertThat(fullyScored.isReadyToCategorize(waitForScore = true)).isTrue()
            softly.assertThat(stillUploading.isReadyToCategorize(waitForScore = false)).isFalse()
        }
    }

    @Test
    fun `뒤처진 사진은 기다리는 단계 기준으로 센다`() {
        // given
        val progress = progress(embedded = 90, scored = 40)

        // when & then
        assertSoftly { softly ->
            softly.assertThat(progress.lagging(waitForScore = true)).isEqualTo(60)
            softly.assertThat(progress.lagging(waitForScore = false)).isEqualTo(10)
        }
    }

    private fun progress(embedded: Long, scored: Long, livePending: Long = 0) = GalleryAnalysisProgress(
        total = 100,
        pending = livePending,
        livePending = livePending,
        failed = 0,
        expected = 100,
        embedded = embedded,
        scored = scored,
        categorized = 0,
    )
}
