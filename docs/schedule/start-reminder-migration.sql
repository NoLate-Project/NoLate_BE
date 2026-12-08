-- Apply before rolling out the new application version. No departure job migration is needed.
CREATE TABLE IF NOT EXISTS schedule_start_reminder_setting (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    schedule_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    lead_minutes INT NOT NULL DEFAULT 10,
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_start_reminder_schedule_member UNIQUE (schedule_id, member_id),
    INDEX idx_start_reminder_member (member_id)
);
