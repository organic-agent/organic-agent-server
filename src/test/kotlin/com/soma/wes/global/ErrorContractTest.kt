package com.soma.wes.global

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import com.soma.wes.support.TestcontainersConfiguration
import org.hamcrest.Matchers
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/**
 * 실패 응답이 어디서 발생하든 `{code, message}` 한 형태로 나가는지 확인한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class)
class ErrorContractTest @Autowired constructor(
    private val mockMvc: MockMvc,
) {

    @Test
    fun `유효하지 않은 refresh token은 401과 토큰 에러 코드를 응답한다`() {
        mockMvc.post("/api/v1/auth/reissue") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"refreshToken":"garbage"}"""
        }.andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("AUTH_401_6") }
        }
    }

    @Test
    fun `토큰 없이 보호된 경로에 접근하면 토큰 문제가 아니라 인증 필요로 응답한다`() {
        // 토큰을 낸 적도 없는 요청에 "토큰이 비어 있습니다"라고 답해 원인을 오해하게 만들었다.
        mockMvc.get("/api/v1/anything")
            .andExpect {
                status { isUnauthorized() }
                jsonPath("$.code") { value("AUTHZ_401_1") }
            }
    }

    @Test
    fun `망가진 토큰으로 보호된 경로에 접근하면 401을 응답한다`() {
        mockMvc.get("/api/v1/anything") {
            header("Authorization", "Bearer not-a-jwt")
        }.andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("AUTH_401_2") }
        }
    }
}
