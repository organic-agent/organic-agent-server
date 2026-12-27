plugins {
    kotlin("jvm")
    kotlin("plugin.spring")
    id("org.springframework.boot")
    id("io.spring.dependency-management")
}

description = "WES public API application"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

dependencyManagement {
    imports {
        mavenBom("org.testcontainers:testcontainers-bom:1.21.4")
        mavenBom("io.awspring.cloud:spring-cloud-aws-dependencies:4.0.2")
    }
}

dependencies {
    implementation(project(":wes-domain"))
    implementation("org.springframework.boot:spring-boot-flyway")
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")

    testImplementation(testFixtures(project(":wes-domain")))
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-data-jpa-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.mockito.kotlin:mockito-kotlin:5.4.0")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 관리자 통합 테스트가 운영과 같은 SQL을 사용하도록 마이그레이션 원본만 제공한다.
val migrationResourcesJar by tasks.registering(Jar::class) {
    archiveClassifier.set("migration-resources")
    from(layout.projectDirectory.dir("src/main/resources")) {
        include("db/migration/**")
    }
}

configurations.create("migrationResources") {
    isCanBeConsumed = true
    isCanBeResolved = false
    outgoing.artifact(migrationResourcesJar)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xjsr305=strict",
            "-Xannotation-default-target=param-property",
            // enum·sealed `when`에서 모든 경우를 나열하고도 남은 `else`는 새 상태를 삼킨다(KT-16) — 경고가 아니라 오류로.
            "-Xwarning-level=REDUNDANT_ELSE_IN_WHEN:error",
        )
    }
}

tasks.jar {
    enabled = false
}

tasks.withType<Test> {
    useJUnitPlatform()
    testLogging {
        showStandardStreams = true
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// 로컬 AI 대역의 경로(app.analysis.local-script-dir = scripts/local/lambda)는 저장소 루트 기준이다. 기본값(모듈 폴더)이면
// 스크립트를 찾지 못해 "AI 분석"이 오류 없이 시작되지 않는다.
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    workingDir = rootDir
}
