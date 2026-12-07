CREATE TABLE IF NOT EXISTS admin_api_daily (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    usage_day DATE NOT NULL,
    operation_name VARCHAR(240) NOT NULL,
    calls BIGINT NOT NULL,
    failures BIGINT NOT NULL,
    UNIQUE KEY uk_admin_api_day (usage_day, operation_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS support_inquiries (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    member_id BIGINT NOT NULL,
    body VARCHAR(2000) NOT NULL,
    submitted_at DATETIME(6) NOT NULL,
    answer VARCHAR(2000),
    answered_by BIGINT,
    answered_at DATETIME(6),
    INDEX idx_inquiry_member (member_id, id),
    INDEX idx_inquiry_queue (answered_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
