# 앱 서버만 바꾼다. Lambda·GPU 는 아무도 부르지 않으므로 그대로 둔다.
# db 두 줄은 지금 dev 실제값(없으면 apply 때 small 로 올라감).
app_instance_type = "t4g.small"  # 11-30 실험 E 로 micro → small (D0 결정 기록)
db_instance_class = "db.t4g.micro"
db_shared_buffers = 5770
health_check_path = "/actuator/health"
health_check_port = null
