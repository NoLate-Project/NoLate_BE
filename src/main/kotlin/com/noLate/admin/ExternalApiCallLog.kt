package com.noLate.admin

import jakarta.persistence.*
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.support.GeneratedKeyHolder
import java.sql.Statement
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime

@Entity
@Table(name = "external_api_call_log", indexes = [
    Index(name = "idx_external_call_started", columnList = "started_at, id"),
    Index(name = "idx_external_call_operation", columnList = "operation_name, started_at"),
])
class ExternalApiCallLog(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @Column(nullable = false, length = 64) var operationName: String,
    @Column(nullable = false) var startedAt: LocalDateTime,
    var completedAt: LocalDateTime? = null,
    var success: Boolean? = null,
    var httpStatus: Int? = null,
    var durationMs: Long? = null,
    @Column(length = 32) var failureType: String? = null,
)

// Each method commits on its own. No logging connection is held while waiting for the provider.
@Component
@Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 2)
class ExternalApiCallStore(
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
) {
    fun start(operation: ProviderCall): Long {
        val key = GeneratedKeyHolder()
        jdbc.update({ connection ->
            connection.prepareStatement(
                "INSERT INTO external_api_call_log (operation_name, started_at) VALUES (?, ?)",
                Statement.RETURN_GENERATED_KEYS,
            ).apply {
                setString(1, operation.name)
                setObject(2, LocalDateTime.ofInstant(clock.instant(), SEOUL))
            }
        }, key)
        return requireNotNull(key.key).toLong()
    }

    fun finish(id: Long, status: Int?, durationMs: Long, failure: String?) {
        check(jdbc.update(
            """UPDATE external_api_call_log
               SET completed_at = ?, success = ?, http_status = ?, duration_ms = ?, failure_type = ?
               WHERE id = ? AND completed_at IS NULL""",
            LocalDateTime.ofInstant(clock.instant(), SEOUL), failure == null, status, durationMs, failure, id,
        ) == 1)
    }
}
