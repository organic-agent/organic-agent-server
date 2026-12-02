package com.soma.wes.analysis.config

import java.time.Duration
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 분석 파이프라인 설정 — 임베더 배정, 잡의 categorize 타임아웃, GPU 스위치. 운영·로컬 프로필의 서비스가 함께 읽는다.
 *
 * 어댑터 한쪽만 쓰는 값은 같은 prefix의 다른 클래스에 있다: Lambda 함수 이름은 [LambdaAiTaskProperties],
 * 로컬 대역 스크립트 자리는 [LocalProcessProperties]. 시간 상수는 전부 여기 있다 — Phase 4 실측 뒤 설정으로 조정한다.
 */
@ConfigurationProperties(prefix = "app.analysis")
data class AnalysisProperties(
    /** 임베더 EVENT 하나에 담는 사진 수. Lambda 15분 안에 넉넉히 끝나는 크기다. */
    val embedBatchSize: Int = 50,
    /** score Lambda 폴백 EVENT 하나에 담는 사진 수. GPU 워커가 못 낼 때만 쓰인다. */
    val scoreBatchSize: Int = 50,
    /** 동시에 떠 있는 임베더 배치 수 상한. 인프라의 embedder 예약 동시성이 이 값 이상이어야 한다. */
    val embedMaxInFlight: Int = 32,
    /** 배정한 뒤 이 시간이 지나도 벡터가 없으면 배정을 되돌려 다시 보낸다. 배치 하나의 실행 시간보다 길어야 한다. */
    val embedRedispatchAfter: Duration = Duration.ofMinutes(10),
    /** 사진 한 장을 이 횟수까지 배정한다. 넘으면 `photo_analysis.error`로 표시하고 기대 장수에서 뺀다. */
    val embedMaxAttempts: Int = 3,
    /** 이 시간 안에 발급된 PENDING 사진은 "아직 올라오는 중"으로 보고 점수 완료 판정을 미룬다. */
    val uploadQuietAfter: Duration = Duration.ofMinutes(2),
    /** categorize EVENT를 보낸 뒤 이 시간 안에 배정 행이 오지 않으면 다시 보낸다. 7천 장 categorize(약 70초)보다 넉넉하다. */
    val categorizeTimeout: Duration = Duration.ofMinutes(20),
    /** categorize를 이 횟수까지 부른다. 넘으면 잡을 FAILED로 닫는다. */
    val categorizeMaxAttempts: Int = 3,
    /**
     * categorize 를 점수(CLIP, GPU 1단계)가 다 찬 뒤에 보낼지. 끄면 DINOv3 벡터만 다 차면 보내고, categorize 는 점수 없는 사진도 읽는다 —
     * 폴더가 GPU 를 기다리지 않는다. 추천 순위는 그대로 화질 점수가 다 찬 뒤 rank 모드가 채운다. 두 갈래 구성 실험(decisions PIPE)용 스위치다.
     */
    val categorizeWaitsForScore: Boolean = true,
    /**
     * ANALYZING 잡의 진행(대상·임베딩·점수 장수)이 이 시간 동안 바뀌지 않으면 멈춘 것으로 본다. 임베더가 한 사진을 포기하기까지의
     * 시간([embedRedispatchAfter] × [embedMaxAttempts])보다 길어야 한다 — 짧으면 다시 배정돼 돌고 있는 배치를 멈춤으로 읽는다.
     */
    val analyzingStallAfter: Duration = Duration.ofMinutes(35),
    /**
     * 멈췄을 때 뒤처진 사진(점수 없는 대상)이 대상의 이 비율 이하면 그 사진만 떼어 내고 잡은 계속 간다. 넘으면 사진이 아니라
     * 실행기의 문제로 보고 잡을 닫는다. 대상이 적은 갤러리에서도 한 장은 떼어 낼 수 있다.
     */
    val stallDetachRatio: Double = 0.05,
    /** CATEGORIZING 에 들어간 뒤 이 시간이 지나면 잡을 닫는다. [categorizeTimeout] × [categorizeMaxAttempts]에 여유를 더한 값이다. */
    val categorizingDeadline: Duration = Duration.ofMinutes(70),
    /**
     * 분석 스윕 한 회차가 이 시간 동안 끝나지 않으면 하트비트가 운영 알림을 보낸다(#275). 평소 5초 주기이고, DB가 멈춰도 연결 안전망(120초)
     * 안에 회차가 끝나므로 그보다 길어야 한다 — 짧으면 DB가 잠깐 느린 것까지 멈춤으로 읽는다.
     */
    val sweepStallAfter: Duration = Duration.ofMinutes(3),
    /** 폴더 만들기가 예상 밖 예외로 이 횟수만큼 실패하면 잡을 닫는다. */
    val materializeMaxAttempts: Int = 3,
    /**
     * 폴더 단계가 동시에 물질화하는 잡 수. 다섯 갤러리의 categorize 가 같은 순간에 끝나면 한 줄로 1.2초씩 기다렸다(#274 R-2-2, 마지막 갤러리 5.6초).
     * 물질화 하나가 DB 연결 하나를 1~2초 쥐므로 API 풀(10)의 절반을 넘기지 않는다.
     */
    val folderParallelism: Int = 5,
    /** 한 갤러리에 score Lambda 폴백을 이 횟수까지 보낸다. 그 뒤에도 점수가 없으면 진행 감시가 처리한다. */
    val scoreFallbackMax: Int = 3,
    /**
     * 관리자 백오피스 주소. 실패 사진 알림이 그 갤러리를 여는 링크(`/resources?type=GALLERY&id=`)를 이 위에 만든다.
     * 비우면 링크를 싣지 않는다 — dev 처럼 관리자 서버가 없는 환경에서 운영 백오피스를 엉뚱한 id로 열지 않게.
     */
    val backofficeBaseUrl: String = "https://admin.easyselect.kr",
    val gpu: Gpu = Gpu(),
    val qualityStage: QualityStage = QualityStage(),
    val failureQueue: FailureQueue = FailureQueue(),
) {

    /** categorize 페이로드의 `requireScore` 값 — 점수를 기다리면 키를 싣지 않아 옛 계약 그대로다. */
    fun categorizeRequireScore(): Boolean? = if (categorizeWaitsForScore) null else false

    /** 백오피스에서 그 갤러리를 여는 주소. [backofficeBaseUrl]이 비어 있으면 null 이다. */
    fun backofficeGalleryUrl(galleryId: Long): String? =
        backofficeBaseUrl.trimEnd('/').takeIf { it.isNotBlank() }?.let { "$it/resources?type=GALLERY&id=$galleryId" }

    /**
     * GPU score 워커. [enabled]면 스윕이 backlog를 보고 EC2 인스턴스(태그 `Name`=[tag])를 켜고, 워커의 유휴 30초 자기 정지가
     * 실패했을 때 [idleStopAfter] 무진행이면 끈다. 워커가 [fallbackAfter] 동안 뜨지 않거나 점수가 멈추면 score Lambda 폴백을
     * 갤러리당 [fallbackInterval]마다 보낸다. 꺼져 있으면 폴백만 돈다(score는 UPSERT라 겹쳐도 같은 값을 덮을 뿐이다).
     */
    data class Gpu(
        val enabled: Boolean = false,
        /** 워커 인스턴스를 찾는 EC2 `Name` 태그 값. */
        val tag: String = "wes-score-gpu",
        /** 켠 뒤 이 시간 안에는 끄지도, 폴백을 보내지도 않는다 — 부팅·모델 로드 시간이다. */
        val startGrace: Duration = Duration.ofMinutes(5),
        /** backlog가 0인데 워커가 켜져 있고 이 시간 동안 점수 진행이 없으면 끈다. 워커 자기 정지(30초)가 1차이고 이것은 안전망이다. */
        val idleStopAfter: Duration = Duration.ofMinutes(2),
        /** backlog가 있는데 워커가 이 시간 동안 뜨지 않거나, 켜져 있는데 이 시간 동안 점수가 늘지 않으면 Lambda 폴백. */
        val fallbackAfter: Duration = Duration.ofMinutes(10),
        /** 같은 갤러리에 폴백을 다시 보내는 최소 간격. */
        val fallbackInterval: Duration = Duration.ofMinutes(10),
        /**
         * 이 시간 안에 업로드 URL이 발급된 사진(PENDING)이 있으면 점수 대기가 0이어도 켠다 — 첫 사진이 올라와 임베딩 배정까지 끝난 스윕을
         * 기다리지 않고 부팅·모델 로드(≈ 45초)를 업로드와 겹친다(#274 R-2-2: 업로드 시작 → 켜기 8초). 올리다 그만둔 사진은 이 창이
         * 지나면 켜는 이유가 되지 않고, 켰는데 일이 없으면 워커가 30초 뒤 스스로 꺼진다.
         */
        val startOnUploadWithin: Duration = Duration.ofMinutes(1),
        /** 동시에 켜 둘 워커 상한. 1이면 늘 한 대다. */
        val maxWorkers: Int = 1,
        /**
         * 워커가 켜져 있어도 1단계 점수 대기가 이만큼 쌓이면 한 대 더 켠다([maxWorkers]까지). 업로드 하나는 한 대가 도착 속도를 따라잡아
         * 대기가 수백 장에 머물고, 동시 업로드가 많을 때만 대기가 수천 장으로 쌓인다(#313 A-4b-10: 10개 동시에 GPU 한 대가 마지막 단계).
         */
        val scaleOutBacklog: Long = 3000,
    )

    /**
     * score 2단계(화질 점수)와 순위(#274 2물결, ADR 0002 B). [enabled]면 점수 대기에 2단계 대기(`quality_scored_at IS NULL`)도 세어
     * GPU를 켜 두고, DONE 잡의 갤러리에 2단계가 다 차면 categorize rank 모드를 보낸다([com.soma.wes.analysis.support.RankStep]).
     * 꺼 두는 이유: `quality_scored_at`을 쓰는 AI score 가 배포되기 전에 켜면 새 사진이 영원히 2단계 대기로 남아 GPU를 계속 켠다.
     */
    data class QualityStage(
        val enabled: Boolean = false,
        /** rank 모드를 보낸 뒤 이 시간 안에 백분위가 차지 않으면 다시 보낸다. 7천 장 rank(벡터 없이 점수만)는 수십 초다. */
        val rankTimeout: Duration = Duration.ofMinutes(10),
        /** rank 모드를 갤러리 잡 하나에 이 횟수까지 보낸다. 넘으면 오류 로그만 남긴다 — 폴더는 이미 있고 추천만 준비 중으로 남는다. */
        val rankMaxAttempts: Int = 3,
    )

    /**
     * 분석 Lambda 실패 큐(#286 (c) ②). Lambda 가 끝내 실패한 호출을 OnFailure 로 넣은 SQS 큐를 전용 스레드가 읽어, 그 작업의 재전송 대기를
     * 앞당기고 실패를 기록한다([com.soma.wes.analysis.listener.AiFailureListener]). [queueUrl]이 비어 있으면 읽지 않는다 — 로컬·테스트·큐가 없는
     * 환경은 지금처럼 시간 기반 재전송(임베더 [embedRedispatchAfter] · categorize [categorizeTimeout] · rank [QualityStage.rankTimeout])만 쓴다.
     * 큐 주소는 인프라가 Parameter Store(`app.analysis.failure-queue.queue-url`)에 둔다.
     */
    data class FailureQueue(
        val queueUrl: String = "",
        /** 한 번 읽을 때 메시지를 기다리는 시간(롱 폴링, SQS 상한 20초). 메시지가 오면 바로 돌아온다. */
        val waitTime: Duration = Duration.ofSeconds(10),
        /**
         * N번째 시도가 실패한 뒤 다시 보내기까지 기다리는 시간(N = 1, 2, …). 몇 분짜리 일시 장애(Bedrock 제한 등)에 시도를 한꺼번에
         * 다 쓰지 않게 점점 늘린다. 목록보다 시도가 많으면 마지막 값을 쓴다. 상한에 닿은 실패는 기다리지 않는다 — 곧바로 실패로 닫히게.
         */
        val retryDelays: List<Duration> = listOf(Duration.ZERO, Duration.ofMinutes(1), Duration.ofMinutes(5)),
    ) {

        val isEnabled: Boolean
            get() = queueUrl.isNotBlank()

        fun retryDelayAfter(failedAttempt: Int, maxAttempts: Int): Duration =
            if (failedAttempt >= maxAttempts) Duration.ZERO else retryDelays.getOrElse(failedAttempt - 1) { retryDelays.last() }
    }
}
