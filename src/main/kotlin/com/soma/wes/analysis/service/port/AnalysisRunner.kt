package com.soma.wes.analysis.service.port

import com.soma.wes.analysis.domain.AnalysisJob

/**
 * 분석을 실제로 실행하는 쪽. 어디서(서버 · Lambda · GPU), 어떻게 나눠, 결과를 어떻게 쓸지는 아직 정하지 않았다 —
 * 결정 D1~D3의 대안이 이 인터페이스를 구현한다.
 *
 * 구현이 지킬 결과 규격: `photo_analysis`(임베딩 · 점수 · 연사 번호 · 피사체)와 `concept_assignments`를 채운다.
 * 폴더 화면과 추천은 그 결과만 읽는다.
 */
interface AnalysisRunner {

    /** 잡 행이 저장된 트랜잭션 안에서 불린다. 오래 걸리는 일은 커밋 뒤로 넘겨야 한다. */
    fun start(job: AnalysisJob)
}
