# dev 전환 전 값 (2026-11-29 15:34)
infra 기준 커밋: b751acf (origin/main)
app.deploy.image-tag: 379207a61530f2cc6c161180adfc7c72c678ba96
spring.datasource.hikari.maximum-pool-size: 6
app.analysis.gpu.enabled: true
RDS: db.t4g.micro, shared_buffers 5770, DB 이름 wes_db
앱: t4g.small 2대(on-demand 1 + spot 1), 헬스 8090 /actuator/health/liveness
Lambda 동시 실행: embedder 108, categorize 10 (naming parallel 8)
ECR: score gpu 태그 = gpu-c60bcaa 와 같은 이미지

## 2026-11-29 전환 기록
- RDS: `wes_db` → `wes_db_full`(1.8GB, 이전 데이터 그대로) 로 이름 변경, 빈 `wes_db` 생성. 새 DB 에는 AI 역할(embedder 등) 권한이 없다.
- SSM: `spring.datasource.hikari.maximum-pool-size` 6 → 10, `app.deploy.image-tag` → `bench-state-1`.
- 배포 묶음: 새 docker-compose.yml(10-08 JVM, 8090 없음). 이전 release.env 는 `infra/release.env.before`.
- Terraform: `infra/dev-bench.patch` + `infra/bench.tfvars` 를 infra b751acf 에 apply(4 changed, 30 destroyed) — 앱 t4g.micro 1대, dev 관리자 스택 삭제.
- 되돌리기: DB 이름을 되돌리고, image-tag·pool·배포 묶음을 이전 값으로, infra origin/main 을 `db_instance_class=db.t4g.micro` 로 apply.
- 스모크 데이터: 새 DB 에 사용자 `bench-smoke`·`bench-couple`, 갤러리 1(사진 3장)이 남아 있다.
