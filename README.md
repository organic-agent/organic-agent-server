# 이지 셀렉 서버 — 설계 결정 실험용 상태

`develop` 에 올려 dev 환경에서 선택마다 근거를 만드는 브랜치다. 원본 서비스 코드는 `main` 에 있다.
출발점은 2026-10-08 커밋 `96c59e52`(첫 성능 개선 직전)이고, 거기서 실험과 무관한 기능을 덜어냈다.

## 남은 것

- OAuth 로그인(카카오·구글·네이버, test.easyselect.kr 테스트 웹용) · 사용자 · 작업공간 · 갤러리 · 멤버 초대 · 사진 업로드/목록/상세 · 별점 · 셀렉(담기·빼기)
- **개인 갤러리가 대상이다.** 요금제·쿠폰 없이 만든다(`POST /api/v1/galleries/personal`). 스튜디오 코드는 남아 있지만 테스트 웹에서 쓰지 않는다
- 폴더 · 추천 (분석 결과를 읽는 쪽)
- 분석 요청 API 와 `AnalysisRunner` 인터페이스 — 실제 실행 방식은 비어 있다
- **임시 실행기**(`FakeAnalysisRunner`): dev 는 `APP_ANALYSIS_RUNNER=fake` 로 가짜 결과를 채워 폴더·담기·추천까지 눌러 볼 수 있다.
  사진 내용을 보지 않으므로 품질 평가에 쓰지 않는다. 가짜 행은 `photo_analysis.pipeline_version = 'fake-v1'`

## 뺀 것

관리자 앱, 보정, 하객 협업, 휴지통, 요금제·쿠폰, 알림, 개인 갤러리, 셀렉 제출·내보내기, 사진 댓글·메모,
분석 실행 코드(배정·스윕·Lambda·GPU 호출), 추천의 LLM 클라이언트.

## 분석 결과 규격

`AnalysisRunner` 구현은 아래를 채운다. 폴더 화면과 추천은 이것만 읽는다.

- `photo_analysis` — 임베딩(`embedding`, `clip_embedding`), 화질·미학 백분위, 피사체, 세부 점수, 연사 번호·순위, 오류
- `concept_assignments` — 사진별 컨셉 배정(폴더를 만드는 재료)
- `photos.taken_at`

## 스키마

`V1__bench_baseline.sql` 하나다(26 테이블). 분석 작업 상태를 어디에 둘지는 정하지 않았다 —
`photos.dispatched_at` · `embed_attempts` 를 뺐고, 결정 뒤에 마이그레이션으로 더한다.

## 결정할 것

| ID | 선택 | 대안 |
|---|---|---|
| D1 | 임베딩을 어디서 돌릴까 | 서버 · Lambda · GPU |
| D2 | 작업을 어떻게 나눠 줄까 | 서버가 DB 에서 배정 · SQS |
| D3 | 결과를 어떻게 쓸까 | 직접 · 동시성 제한 · RDS Proxy · 큐 + writer |
| D4 | 사진을 어떻게 내줄까 | presigned URL · CDN |
| D5 | 대표 컷을 무엇으로 고를까 | 화질·미학 · 눈·웃음 · 별점 반응 |

결정마다 판단 기준을 먼저 적고 실험한 뒤 `decisions/` 에 남긴다(`docs/` 는 개인 노트라 커밋되지 않는다).

## 실행

단일 Gradle 모듈이다. 코드는 루트 `src/` 에 있다(`main` 은 모듈 3개).

```bash
./gradlew test                   # Docker 필요 (Testcontainers pgvector)
```

`develop` 에 push 하면 GitHub Actions 가 dev 에 배포한다(`.github/workflows/cd-dev.yml`). 측정 중에는 `main` 에 push 하지 않는다 —
원본 저장소의 `sync-develop` 이 `develop` 을 `main` 위로 rebase 해 force push 할 수 있다. dev 인프라 값(Terraform)과 전환 전 값은 `bench/` 에 있다.
