-- Apply before starting the new worker. NULL preserves legacy jobs.
ALTER TABLE schedule_push_job ADD COLUMN next_departure_refresh_minutes INT NULL;
