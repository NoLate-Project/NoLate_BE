-- MySQL 8. Run in one session after backing up schedule_push_job.
-- Some upgraded databases have BOTH unique keys. Never drop the old
-- protection unless the exact per-member replacement is already present.
SET SESSION lock_wait_timeout = 5;

SELECT COUNT(*) = 2 AND MAX(non_unique) = 0 AND COUNT(sub_part) = 0
       AND GROUP_CONCAT(column_name ORDER BY seq_in_index) = 'schedule_id,member_id'
INTO @member_key_ok
FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'schedule_push_job'
  AND index_name = 'uk_schedule_push_job_schedule_member';

SELECT COUNT(*) = 1 AND MAX(non_unique) = 0 AND MAX(column_name) = 'schedule_id'
       AND COUNT(sub_part) = 0
INTO @legacy_key_ok
FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'schedule_push_job'
  AND index_name = 'uk_schedule_push_job_schedule_id';

SET @ddl = IF(@member_key_ok AND @legacy_key_ok,
    'ALTER TABLE schedule_push_job DROP INDEX uk_schedule_push_job_schedule_id, ALGORITHM=INPLACE, LOCK=NONE',
    'DO 0');
PREPARE repair_push_job_key FROM @ddl;
EXECUTE repair_push_job_key;
DEALLOCATE PREPARE repair_push_job_key;

-- Expect 1. If 0, stop and inspect the keys before making any other change.
SELECT @member_key_ok AND NOT EXISTS (
    SELECT index_name FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'schedule_push_job'
    GROUP BY index_name
    HAVING index_name = 'uk_schedule_push_job_schedule_id'
        OR (MAX(non_unique) = 0 AND COUNT(*) = 1 AND MAX(column_name) = 'schedule_id')
) AS member_push_key_ready;
