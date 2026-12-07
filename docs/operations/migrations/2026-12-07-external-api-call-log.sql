CREATE TABLE IF NOT EXISTS external_api_call_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_name VARCHAR(64) NOT NULL,
    started_at DATETIME(6) NOT NULL,
    completed_at DATETIME(6) NULL,
    success BIT(1) NULL,
    http_status INT NULL,
    duration_ms BIGINT NULL,
    failure_type VARCHAR(32) NULL,
    INDEX idx_external_call_started (started_at, id),
    INDEX idx_external_call_operation (operation_name, started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
