package com.noLate.schedule.application.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.core.io.FileSystemResource
import org.springframework.jdbc.datasource.init.ScriptUtils
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.sql.DriverManager
import java.sql.SQLException

@Tag("mysql")
@Testcontainers(disabledWithoutDocker = false)
class SchedulePushJobMemberKeyMySqlTest {
    @Test
    fun `upgraded databases allow a second member only after the replacement key is verified`() {
        DriverManager.getConnection(mysql.jdbcUrl, mysql.username, mysql.password).use { db ->
            val migration = FileSystemResource("docs/schedule/migrations/2026-12-09-member-push-job-uniqueness.sql")
            db.createStatement().use { stmt ->
                fun insert(member: Int) {
                    stmt.executeUpdate("INSERT INTO schedule_push_job (schedule_id, member_id) VALUES (42, $member)")
                }
                fun assertDuplicate(member: Int) {
                    assertEquals(1062, assertThrows(SQLException::class.java) { insert(member) }.errorCode)
                }
                stmt.execute(
                    """CREATE TABLE schedule_push_job (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY, schedule_id BIGINT NOT NULL, member_id BIGINT NOT NULL,
                        UNIQUE KEY uk_schedule_push_job_schedule_id (schedule_id)
                    ) ENGINE=InnoDB"""
                )
                insert(1)
                ScriptUtils.executeSqlScript(db, migration)
                assertDuplicate(2) // No replacement yet. The existing protection stays in place.
                stmt.execute("ALTER TABLE schedule_push_job ADD UNIQUE KEY uk_schedule_push_job_schedule_member (schedule_id, member_id)")
                assertDuplicate(2) // Production upgrade state with both keys.
                repeat(2) { ScriptUtils.executeSqlScript(db, migration) }
                insert(2)
                assertDuplicate(1)
                assertDuplicate(2)
            }
        }
    }

    companion object {
        @Container
        @JvmStatic
        val mysql = NoLateMySqlContainer("mysql:8.4")
    }
}
