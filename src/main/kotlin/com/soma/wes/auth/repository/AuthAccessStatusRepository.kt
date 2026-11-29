package com.soma.wes.auth.repository

import com.soma.wes.auth.exception.AuthErrorCode
import com.soma.wes.auth.exception.TokenException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository

@Repository
class AuthAccessStatusRepository(
    private val jdbcClient: JdbcClient,
) {
    fun requireActive(userId: Long) {
        val exists = jdbcClient.sql("SELECT u.id FROM users u WHERE u.id = :userId")
            .param("userId", userId)
            .query(Long::class.javaObjectType)
            .optional()
            .isPresent
        if (!exists) throw TokenException(AuthErrorCode.TOKEN_OWNER_NOT_FOUND)
    }
}
