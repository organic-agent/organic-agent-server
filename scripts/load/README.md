# 부하 측정

`develop` 의 설계 결정 실험용 도구다. 지금 서버에 있는 API 만 부른다.
Lambda·GPU·리더 선출을 전제한 예전 도구는 `main` 의 `scripts/load/` 에 있다.

| 파일 | 하는 일 | 쓰기 |
|---|---|---|
| `seed.sh` | 개인 갤러리·사진 행·부부 사용자를 DB 에 직접 만든다. `--reset` 으로 seed 행만 지운다 | DB |
| `scenario.js` | k6 대본 — 부부가 갤러리를 열고 보고 별점 주고 담는다 | API (별점·담기·빼기) |
| `run.sh` | 토큰 서명 → 부하 발생기에서 k6 → 앱 CPU·스왑·DB 지표 수집 → 판정표 | 발생기 켜고 끄기, ASG `ReplaceUnhealthy` 잠깐 중지 |
| `report.py` | 받아 둔 결과로 판정표를 만든다 | 없음 |
| `snapshot.sh` | 회차 조건(배포 이미지·인스턴스·JVM·설정) 기록. `run.sh` 가 부른다 | 없음 |
| `app-jvm.sh` | 앱을 정한 JVM 설정(A~D)의 새 컨테이너로 띄운다. `run.sh --jvm` 이 부른다 | 앱 재시작 |
| `asg-resume.sh` | 회차 동안 멈춘 서버 교체를 다시 켠다. `run.sh` · `app-jvm.sh` 가 부른다 | ASG 상태 |
| `replay.sh` · `replay.py` | 실제 업로드 도착 시각표를 재생한다 (D1~D3 용) | DB, dev 버킷 |

결과는 `docs/experiments/load-runs/<라벨>/` 에 남는다. **git 에 없고 이 노트북에만 있으니 따로 백업한다.**

## 회차 순서

```bash
scripts/dev-tools/db-tunnel.sh dev                 # 다른 터미널. DB 비밀번호를 화면에 찍는다
scripts/load/seed.sh dev                           # 한 번. 갤러리 200 × 사진 500, 사용자 400
scripts/load/run.sh dev --label tool-check --profile smoke    # 첫 회차 전에 도구 확인
scripts/load/run.sh dev --label D4-A-1             # 50 → 100 → 200 → 300 → 400명, 약 13분
scripts/load/seed.sh dev --reset                   # 실험이 끝나면
```

노트북에서 도구만 확인할 때는 서버를 8080, DB 를 5432(`wes`/`wes`/`wes`)로 띄우고 `seed.sh local`, `run.sh local --label x --profile smoke`.

## GC 정지 실험 (D0)

```bash
scripts/load/run.sh dev --label D0-A-1 --profile soak --jvm A     # 설정 A~D, D-G~D-M(D 에서 하나씩 뺌). 회차당 약 15분
scripts/load/app-jvm.sh dev A                                    # 끝나면 원래 설정으로
```

판정 기준과 설정은 `decisions/2026-11-29-D0-gc-pause.md`. 판정표에 1초 넘는 GC 정지 횟수와 시각이 나온다.

## 비교하는 법

- 판정 기준을 돌리기 전에 `decisions/` 에 적는다. `--p95-limit 500` · `--error-limit 1` 은 기본값일 뿐 확정한 기준이 아니다.
- 비교할 설정은 같은 날, 하나만 바꿔, 번갈아 3번씩 잰다(A B C A B C A B C). 중앙값과 범위를 적는다.
- 회차 사이에 seed 를 다시 만들지 않는다. 별점은 쌓이지만 담은 사진 수는 늘지 않는다.

## 결과를 읽을 때

- **스왑:** 앱 서버는 11-30 부터 `t4g.small`(메모리 1,834MB)이고 회차 중 스왑이 0 이었다. 그 전 `t4g.micro`(904MB)에서는 쉬는 중에도
  스왑을 600MB 쯤 썼고 GC 가 스왑을 기다리며 수 초씩 멈췄다(D0). 스왑 열이 0 이 아니면 그 회차의 응답 시간을 따로 본다.
- **서명이 드는 호출:** 목록 · 상세 · 셀렉 조회 · 추천 조회. 폴더 조회는 사진 번호만 준다.
- **동작 비율:** 초대 갤러리 부부 한 쌍의 일주일 로그다. 대표성이 약하다.
- **미리 담은 30장:** 측정 근거가 없는 가정값이다.
- **사진 파일 없음:** S3 객체를 만들지 않아 API 응답만 잰다. 브라우저가 사진을 다시 받는지(D4)는 아직 재는 도구가 없다.
- **DB 지표:** CloudWatch 1분 값의 최댓값이라 앱 CPU(10초)보다 성기다.
- 대본과 환경이 다르므로 `main` 도구로 잰 예전 숫자와 이어서 전후 비교하지 않는다.

## 업로드 재생

```bash
scripts/load/replay.sh dev --label smoke --limit 200 --user-id U
```

시각표(`docs/experiments/load-seed/48-timetable.json`)와 dev 버킷 `load-seed/48/` 의 사진 7,189장을 쓴다.
이 사진은 예전에 운영 갤러리에서 복사한 것이다. 밖으로 내보내지 않는다.
