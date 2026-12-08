CREATE TABLE IF NOT EXISTS schedule_calendars (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Shared calendar primary key',
    owner_member_id BIGINT NOT NULL COMMENT 'Current calendar owner member id',
    legacy_category_id BIGINT NULL COMMENT 'Legacy shared category id used during migration',
    title VARCHAR(80) NOT NULL COMMENT 'Shared calendar title',
    color VARCHAR(32) NOT NULL DEFAULT '#2F80FF' COMMENT 'Shared calendar display color',
    default_content_mode VARCHAR(30) NOT NULL DEFAULT 'SCHEDULE_ONLY' COMMENT 'Default shared content mode',
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT 'Calendar lifecycle status',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_calendars_legacy_category (legacy_category_id),
    INDEX idx_schedule_calendars_owner_status (owner_member_id, status, deleted)
) COMMENT='Shared schedule calendars';

CREATE TABLE IF NOT EXISTS schedule_calendar_members (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Shared calendar membership primary key',
    calendar_id BIGINT NOT NULL COMMENT 'Shared calendar id',
    member_id BIGINT NOT NULL COMMENT 'Member id',
    role VARCHAR(20) NOT NULL COMMENT 'OWNER, CO_OWNER, EDITOR, or VIEWER',
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT 'Membership lifecycle status',
    route_reminder_enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT 'Missing route reminder preference',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_calendar_members_calendar_member (calendar_id, member_id),
    INDEX idx_schedule_calendar_members_member_status (member_id, status, deleted),
    INDEX idx_schedule_calendar_members_calendar_status (calendar_id, status, deleted),
    CONSTRAINT fk_schedule_calendar_members_calendar
        FOREIGN KEY (calendar_id) REFERENCES schedule_calendars (id)
        ON DELETE CASCADE
) COMMENT='Shared calendar memberships';

CREATE TABLE IF NOT EXISTS schedules (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Schedule primary key',
    member_id BIGINT NOT NULL COMMENT 'Owner member id',
    category_id BIGINT NULL COMMENT 'Current schedule category id for share permission lookup',
    calendar_id BIGINT NULL COMMENT 'Shared calendar id',
    schedule_type VARCHAR(20) NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL or ROUTE schedule',
    calendar_content_mode_override VARCHAR(30) NULL COMMENT 'Per-schedule shared content override',
    external_source_key VARCHAR(64) NULL COMMENT 'Member-scoped external calendar occurrence idempotency key',
    title VARCHAR(120) NOT NULL COMMENT 'Schedule title',
    start_at DATETIME(6) NOT NULL COMMENT 'Schedule start time',
    end_at DATETIME(6) NOT NULL COMMENT 'Schedule end time',
    has_end_time BOOLEAN NOT NULL DEFAULT TRUE COMMENT 'End time input flag',
    all_day BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'All-day schedule flag',
    notes TEXT NULL COMMENT 'Schedule memo',
    route_setup_required BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'Whether route setup is still required after quick share',
    created_at DATETIME(6) NULL COMMENT 'BaseAt created time',
    updated_at DATETIME(6) NULL COMMENT 'BaseAt updated time',
    deleted_at DATETIME(6) NULL COMMENT 'Soft delete time',
    deleted BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'Soft delete flag',
    create_dt DATETIME(6) NULL COMMENT 'BaseEntity created time',
    update_dt DATETIME(6) NULL COMMENT 'BaseEntity updated time',
    PRIMARY KEY (id),
    INDEX idx_schedules_member_deleted_start (member_id, deleted, start_at),
    INDEX idx_schedules_category_deleted_start (category_id, deleted, start_at),
    INDEX idx_schedules_calendar_deleted_start (calendar_id, deleted, start_at),
    UNIQUE KEY uk_schedules_member_external_source (member_id, external_source_key),
    CONSTRAINT fk_schedules_calendar
        FOREIGN KEY (calendar_id) REFERENCES schedule_calendars (id)
        ON DELETE SET NULL
) COMMENT='Schedule core table';

CREATE TABLE IF NOT EXISTS schedule_category_snapshots (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Schedule category snapshot primary key',
    schedule_id BIGINT NOT NULL COMMENT 'Schedule id',
    category_id VARCHAR(64) NOT NULL COMMENT 'Selected category id',
    title VARCHAR(80) NOT NULL COMMENT 'Category display title',
    color VARCHAR(32) NOT NULL COMMENT 'Category display color',
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_category_snapshots_schedule (schedule_id),
    CONSTRAINT fk_schedule_category_snapshots_schedule
        FOREIGN KEY (schedule_id) REFERENCES schedules (id)
        ON DELETE CASCADE
) COMMENT='Category display snapshot for each schedule';

CREATE TABLE IF NOT EXISTS schedule_categories (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Schedule category primary key',
    member_id BIGINT NOT NULL COMMENT 'Owner member id',
    calendar_id BIGINT NULL COMMENT 'Owning shared calendar id; NULL for personal categories',
    title VARCHAR(80) NOT NULL COMMENT 'User-defined category title',
    color VARCHAR(32) NOT NULL DEFAULT '#5A96FF' COMMENT 'Category display color',
    icon_key VARCHAR(40) NULL COMMENT 'UI icon key',
    sort_order INT NOT NULL DEFAULT 0 COMMENT 'User-defined sort order',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    INDEX idx_schedule_categories_member_deleted_sort (member_id, deleted, sort_order),
    INDEX idx_schedule_categories_calendar_deleted_sort (calendar_id, deleted, sort_order),
    CONSTRAINT fk_schedule_categories_calendar
        FOREIGN KEY (calendar_id) REFERENCES schedule_calendars (id)
) COMMENT='User-defined schedule categories';

CREATE TABLE IF NOT EXISTS schedule_shares (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Schedule share primary key',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    schedule_id BIGINT NOT NULL COMMENT 'Shared schedule id',
    owner_member_id BIGINT NOT NULL COMMENT 'Schedule owner member id',
    target_member_id BIGINT NOT NULL COMMENT 'Shared target member id',
    permission VARCHAR(30) NOT NULL COMMENT 'Share permission',
    content_mode VARCHAR(30) NOT NULL DEFAULT 'SCHEDULE_AND_TRAVEL' COMMENT 'Shared content mode',
    status VARCHAR(30) NOT NULL COMMENT 'Share status',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_shares_schedule_target (schedule_id, target_member_id),
    INDEX idx_schedule_shares_target_status (target_member_id, status, deleted),
    INDEX idx_schedule_shares_owner_schedule (owner_member_id, schedule_id),
    CONSTRAINT fk_schedule_shares_schedule
        FOREIGN KEY (schedule_id) REFERENCES schedules (id)
        ON DELETE CASCADE
) COMMENT='Per-schedule share permissions';

CREATE TABLE IF NOT EXISTS schedule_category_shares (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Schedule category share primary key',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    category_id BIGINT NOT NULL COMMENT 'Shared schedule category id',
    owner_member_id BIGINT NOT NULL COMMENT 'Schedule category owner member id',
    target_member_id BIGINT NOT NULL COMMENT 'Shared target member id',
    permission VARCHAR(30) NOT NULL COMMENT 'Share permission',
    status VARCHAR(30) NOT NULL COMMENT 'Share status',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_category_shares_category_target (category_id, target_member_id),
    INDEX idx_schedule_category_shares_target_status (target_member_id, status, deleted),
    INDEX idx_schedule_category_shares_owner_category (owner_member_id, category_id),
    CONSTRAINT fk_schedule_category_shares_category
        FOREIGN KEY (category_id) REFERENCES schedule_categories (id)
        ON DELETE CASCADE
) COMMENT='Per-schedule-category share permissions';

CREATE TABLE IF NOT EXISTS schedule_share_invitations (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Share invitation primary key',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    resource_type VARCHAR(30) NOT NULL COMMENT 'SCHEDULE or CATEGORY',
    resource_id BIGINT NOT NULL COMMENT 'Schedule id or category id',
    owner_member_id BIGINT NOT NULL COMMENT 'Resource owner member id',
    permission VARCHAR(30) NOT NULL COMMENT 'Permission granted on accept',
    content_mode VARCHAR(30) NOT NULL DEFAULT 'SCHEDULE_AND_TRAVEL' COMMENT 'Content mode granted on accept',
    token_hash VARCHAR(128) NOT NULL COMMENT 'SHA-256 hash of invitation token',
    status VARCHAR(30) NOT NULL COMMENT 'Invitation status',
    expires_at DATETIME(6) NOT NULL COMMENT 'Invitation expiration datetime',
    max_accept_count INT NOT NULL DEFAULT 1 COMMENT 'Maximum accepted members',
    accepted_count INT NOT NULL DEFAULT 0 COMMENT 'Accepted members count',
    accepted_member_id BIGINT NULL COMMENT 'Last accepted member id for single-use links',
    accepted_at DATETIME(6) NULL COMMENT 'Last accepted datetime',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_share_invitations_token_hash (token_hash),
    INDEX idx_schedule_share_invitations_owner_resource (owner_member_id, resource_type, resource_id),
    INDEX idx_schedule_share_invitations_status_expires (status, expires_at)
) COMMENT='Link-based schedule and category share invitations';

CREATE TABLE IF NOT EXISTS schedule_share_invitation_acceptances (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Invitation acceptance primary key',
    invitation_id BIGINT NOT NULL COMMENT 'Accepted invitation id',
    member_id BIGINT NOT NULL COMMENT 'Member who accepted the invitation',
    accepted_at DATETIME(6) NOT NULL COMMENT 'First successful acceptance time',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_share_invitation_acceptance_member (invitation_id, member_id),
    INDEX idx_share_invitation_acceptance_member (member_id, accepted_at)
) COMMENT='Durable per-member idempotency ledger for invitation acceptance';

CREATE TABLE IF NOT EXISTS sharing_member_blocks (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Sharing block primary key',
    blocker_member_id BIGINT NOT NULL COMMENT 'Member who initiated the block',
    blocked_member_id BIGINT NOT NULL COMMENT 'Member hidden from sharing interactions',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sharing_member_blocks_pair (blocker_member_id, blocked_member_id),
    INDEX idx_sharing_member_blocks_blocker (blocker_member_id, deleted),
    INDEX idx_sharing_member_blocks_blocked (blocked_member_id, deleted),
    CONSTRAINT chk_sharing_member_blocks_not_self CHECK (blocker_member_id <> blocked_member_id)
) COMMENT='Recoverable member blocks enforced across schedule sharing';

CREATE TABLE IF NOT EXISTS sharing_reports (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Sharing report primary key',
    reporter_member_id BIGINT NOT NULL COMMENT 'Member submitting the report',
    reported_member_id BIGINT NOT NULL COMMENT 'Member whose shared content is reported',
    resource_type VARCHAR(30) NOT NULL COMMENT 'SCHEDULE, CATEGORY, or CALENDAR',
    resource_id BIGINT NOT NULL COMMENT 'Reported sharing resource id',
    reason VARCHAR(40) NOT NULL COMMENT 'Normalized report reason',
    details VARCHAR(500) NULL COMMENT 'Optional reporter-provided context',
    status VARCHAR(30) NOT NULL COMMENT 'Moderation lifecycle status',
    moderator_member_id BIGINT NULL COMMENT 'Last operator who changed moderation status',
    resolution_note VARCHAR(500) NULL COMMENT 'Operator moderation note',
    resolved_at DATETIME(6) NULL COMMENT 'Final moderation time',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    INDEX idx_sharing_reports_reporter_created (reporter_member_id, created_at),
    INDEX idx_sharing_reports_status_created (status, created_at),
    INDEX idx_sharing_reports_resource (resource_type, resource_id, reported_member_id),
    CONSTRAINT chk_sharing_reports_not_self CHECK (reporter_member_id <> reported_member_id)
) COMMENT='User reports for shared schedule content and senders';

CREATE TABLE IF NOT EXISTS schedule_routes (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Schedule route primary key',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    schedule_id BIGINT NOT NULL COMMENT 'Schedule id',
    travel_minutes INT NULL COMMENT 'Estimated travel minutes',
    depart_at DATETIME(6) NULL COMMENT 'Departure time',
    departed_at DATETIME(6) NULL COMMENT 'Departure completion time',
    travel_mode VARCHAR(20) NULL COMMENT 'Travel mode',
    location_name VARCHAR(255) NULL COMMENT 'Location or route summary',
    origin_name VARCHAR(255) NULL COMMENT 'Origin place name',
    origin_address VARCHAR(500) NULL COMMENT 'Origin address',
    origin_lat DOUBLE NULL COMMENT 'Origin latitude',
    origin_lng DOUBLE NULL COMMENT 'Origin longitude',
    destination_name VARCHAR(255) NULL COMMENT 'Destination place name',
    destination_address VARCHAR(500) NULL COMMENT 'Destination address',
    destination_lat DOUBLE NULL COMMENT 'Destination latitude',
    destination_lng DOUBLE NULL COMMENT 'Destination longitude',
    route_json LONGTEXT NULL COMMENT 'Selected route detail JSON',
    notification_enabled BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'Realtime departure notification flag',
    notification_lead_minutes INT NULL COMMENT 'Monitoring lead minutes',
    notification_interval_minutes INT NULL COMMENT 'Notification interval minutes',
    alert_mode VARCHAR(20) NOT NULL DEFAULT 'STANDARD' COMMENT 'STANDARD or ALARM departure alert mode',
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_routes_schedule (schedule_id),
    INDEX idx_schedule_routes_depart_at (depart_at),
    CONSTRAINT fk_schedule_routes_schedule
        FOREIGN KEY (schedule_id) REFERENCES schedules (id)
        ON DELETE CASCADE
) COMMENT='Travel and route detail for each schedule';

CREATE TABLE IF NOT EXISTS schedule_travel_plans (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Personal travel plan primary key',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    schedule_id BIGINT NOT NULL COMMENT 'Shared schedule id',
    member_id BIGINT NOT NULL COMMENT 'Travel plan owner member id',
    travel_minutes INT NULL COMMENT 'Estimated travel minutes',
    depart_at DATETIME(6) NULL COMMENT 'Member-specific departure time',
    travel_mode VARCHAR(20) NULL COMMENT 'Member-specific travel mode',
    origin_name VARCHAR(255) NULL COMMENT 'Personal origin name',
    origin_address VARCHAR(500) NULL COMMENT 'Personal origin address',
    origin_lat DOUBLE NULL COMMENT 'Personal origin latitude',
    origin_lng DOUBLE NULL COMMENT 'Personal origin longitude',
    route_json LONGTEXT NULL COMMENT 'Member-selected route detail JSON',
    notification_enabled BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'Member-specific departure notification flag',
    notification_lead_minutes INT NULL COMMENT 'Member-specific monitoring lead minutes',
    notification_interval_minutes INT NULL COMMENT 'Member-specific ETA refresh interval',
    alert_mode VARCHAR(20) NOT NULL DEFAULT 'STANDARD' COMMENT 'STANDARD or ALARM member alert mode',
    schedule_fingerprint VARCHAR(64) NOT NULL COMMENT 'Schedule time and destination fingerprint at save time',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_travel_plans_schedule_member (schedule_id, member_id),
    INDEX idx_schedule_travel_plans_schedule (schedule_id),
    INDEX idx_schedule_travel_plans_member (member_id),
    INDEX idx_schedule_travel_plans_member_depart_at (member_id, depart_at),
    CONSTRAINT fk_schedule_travel_plans_schedule
        FOREIGN KEY (schedule_id) REFERENCES schedules (id)
        ON DELETE CASCADE
) COMMENT='Per-member travel plans for shared schedules';

CREATE TABLE IF NOT EXISTS schedule_route_setup_reminders (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'D-3 route setup reminder primary key',
    schedule_id BIGINT NOT NULL COMMENT 'Route schedule id',
    member_id BIGINT NOT NULL COMMENT 'Reminder recipient member id',
    schedule_fingerprint VARCHAR(64) NOT NULL COMMENT 'Schedule condition fingerprint',
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING, SENT, CANCELLED, or FAILED',
    attempts INT NOT NULL DEFAULT 0 COMMENT 'Physical push attempt count',
    next_attempt_at DATETIME(6) NOT NULL COMMENT 'Next dispatch time',
    sent_at DATETIME(6) NULL COMMENT 'Logical dispatch completion time',
    last_error VARCHAR(500) NULL COMMENT 'Last dispatch error',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_route_setup_reminders_schedule_member_fingerprint
        (schedule_id, member_id, schedule_fingerprint),
    INDEX idx_route_setup_reminders_dispatch (status, next_attempt_at, id),
    INDEX idx_route_setup_reminders_member (member_id, id),
    CONSTRAINT fk_route_setup_reminders_schedule
        FOREIGN KEY (schedule_id) REFERENCES schedules (id)
        ON DELETE CASCADE
) COMMENT='D-3 per-member route setup reminder outbox';

CREATE TABLE IF NOT EXISTS schedule_push_job (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Push job primary key',
    version BIGINT NULL COMMENT 'Optimistic lock version',
    member_id BIGINT NOT NULL COMMENT 'Member id',
    schedule_id BIGINT NOT NULL COMMENT 'Schedule id',
    schedule_at DATETIME(6) NOT NULL COMMENT 'Schedule time',
    departure_at DATETIME(6) NOT NULL COMMENT 'Initial recommended departure time',
    monitor_start_at DATETIME(6) NOT NULL COMMENT 'Traffic monitoring start time',
    interval_minutes INT NOT NULL COMMENT 'Traffic check interval',
    status VARCHAR(30) NOT NULL COMMENT 'Job status',
    next_check_at DATETIME(6) NOT NULL COMMENT 'Next traffic check time',
    semantic_catch_up_pending BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'Whether immutable event completion needs a fresh ETA correction check',
    last_travel_minutes INT NULL COMMENT 'Last travel minutes',
    last_recommended_departure_at DATETIME(6) NULL COMMENT 'Last recommended departure time',
    last_notified_departure_at DATETIME(6) NULL COMMENT 'Last departure time notified to the user',
    last_reminder_boundary_at DATETIME(6) NULL COMMENT 'Last 5-minute reminder boundary time',
    last_handled_departure_at DATETIME(6) NULL COMMENT 'Last confirmed or uncertain logical departure time',
    last_handled_reminder_boundary_at DATETIME(6) NULL COMMENT 'Last confirmed or uncertain logical reminder boundary',
    last_checked_at DATETIME(6) NULL COMMENT 'Last checked time',
    last_eta_refresh_due_at DATETIME(6) NULL COMMENT 'Immutable next ETA refresh boundary recorded by the latest evaluation',
    last_live_fetched_at DATETIME(6) NULL COMMENT 'Last successful live provider fetch time',
    last_eta_provider_fetched_at DATETIME(6) NULL COMMENT 'Provider fetch time for the latest ETA, including timetable responses',
    last_live_travel_minutes INT NULL COMMENT 'Last trusted live provider travel minutes',
    last_eta_source VARCHAR(30) NULL COMMENT 'LIVE_PROVIDER, TIMETABLE_PROVIDER, SELECTED_ROUTE, or SAVED_FALLBACK',
    last_eta_stale BOOLEAN NULL COMMENT 'Whether the last ETA used a stale snapshot',
    last_eta_failure_reason VARCHAR(500) NULL COMMENT 'Stable fallback or provider failure code and safe message',
    last_predicted_arrival_at DATETIME(6) NULL COMMENT 'Latest provider/overlay absolute predicted arrival time',
    last_eta_travel_mode VARCHAR(20) NULL COMMENT 'Travel mode used by the latest ETA snapshot',
    last_eta_algorithm_version VARCHAR(40) NULL COMMENT 'Bounded ETA calculation algorithm version',
    last_eta_route_fingerprint VARCHAR(64) NULL COMMENT 'Route fingerprint used by the latest ETA snapshot',
    last_effective_transit_route_json LONGTEXT NULL COMMENT 'Latest transit route evaluation and timing provenance JSON',
    last_traffic_change_minutes INT NULL COMMENT 'Last comparable live-to-live ETA delta in minutes',
    last_changed_at DATETIME(6) NULL COMMENT 'Time of the last comparable live-to-live ETA change',
    last_pushed_at DATETIME(6) NULL COMMENT 'Last push sent time',
    departure_notice_sent_at DATETIME(6) NULL COMMENT 'First depart-now notification sent time',
    handled_departure_notice_at DATETIME(6) NULL COMMENT 'First confirmed or uncertain DEPART_NOW handling time',
    last_departure_reminder_stage VARCHAR(40) NULL COMMENT 'Last handled departure follow-up stage',
    last_departure_reminder_boundary_at DATETIME(6) NULL COMMENT 'Last handled departure follow-up boundary',
    last_handled_departure_reminder_stage VARCHAR(40) NULL COMMENT 'Last confirmed or uncertain follow-up stage',
    last_handled_departure_reminder_boundary_at DATETIME(6) NULL COMMENT 'Last confirmed or uncertain follow-up boundary',
    last_uncertain_at DATETIME(6) NULL COMMENT 'Most recent ambiguous delivery handling time',
    snoozed_until DATETIME(6) NULL COMMENT 'User requested reminder time',
    check_count INT NOT NULL DEFAULT 0 COMMENT 'Traffic check count',
    retry_count INT NOT NULL DEFAULT 0 COMMENT 'Retry count',
    departure_check_generation BIGINT NULL,
    next_departure_refresh_minutes INT NULL,
    notification_generation BIGINT NOT NULL DEFAULT 0 COMMENT 'Notification event generation incremented on schedule changes',
    notification_input_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Deterministic notification semantic input SHA-256',
    locked_by VARCHAR(100) NULL COMMENT 'Worker id',
    locked_at DATETIME(6) NULL COMMENT 'Locked time',
    failure_reason VARCHAR(500) NULL COMMENT 'Last failure reason',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_push_job_schedule_member (schedule_id, member_id),
    INDEX idx_schedule_push_job_status_next_check_at (status, next_check_at),
    INDEX idx_schedule_push_job_member_id (member_id),
    INDEX idx_schedule_push_job_schedule_id (schedule_id)
) COMMENT='Schedule push jobs';

-- A latest-state push job cannot reconstruct historical evaluations, so no backfill is performed.
-- IDs are evaluation snapshots without lifecycle foreign keys.
CREATE TABLE IF NOT EXISTS schedule_eta_evaluation_history (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'ETA evaluation history primary key',
    evaluation_id VARCHAR(36) NOT NULL COMMENT 'Canonical UUID reused only for the same evaluation save retry',
    push_job_id BIGINT NOT NULL COMMENT 'Evaluated push-job snapshot id without lifecycle FK coupling',
    schedule_id BIGINT NOT NULL COMMENT 'Evaluated schedule snapshot id',
    member_id BIGINT NOT NULL COMMENT 'Evaluated member snapshot id',
    evaluated_at DATETIME(6) NOT NULL COMMENT 'Calculation request reference time',
    eta_source VARCHAR(30) NOT NULL COMMENT 'Provider or fallback result source',
    eta_stale BOOLEAN NOT NULL COMMENT 'Result freshness or low-confidence diagnostic',
    failure_reason VARCHAR(500) NULL COMMENT 'Sanitized failure code or safe diagnostic; null on success',
    travel_minutes INT NOT NULL COMMENT 'Travel duration returned by this evaluation',
    recommended_departure_at DATETIME(6) NULL COMMENT 'Calculated departure; null when unavailable',
    predicted_arrival_at DATETIME(6) NULL COMMENT 'Calculated arrival; may exceed the target',
    target_arrival_at DATETIME(6) NOT NULL COMMENT 'Target arrival frozen at evaluation time',
    provider_fetched_at DATETIME(6) NULL COMMENT 'TrafficResult fetchedAt; null for stored-route fallback',
    PRIMARY KEY (id),
    UNIQUE KEY uk_eta_evaluation_id (evaluation_id),
    INDEX idx_eta_evaluation_schedule_member_time (schedule_id, member_id, evaluated_at, id),
    INDEX idx_eta_evaluation_job_time (push_job_id, evaluated_at, id),
    INDEX idx_eta_evaluation_time (evaluated_at, id)
) ENGINE=InnoDB COMMENT='Append-only successful and fallback ETA evaluation summaries';

CREATE TABLE IF NOT EXISTS schedule_departure_statuses (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Per-member departure status primary key',
    schedule_id BIGINT NOT NULL COMMENT 'Schedule id',
    member_id BIGINT NOT NULL COMMENT 'Participant member id',
    departed_at DATETIME(6) NULL COMMENT 'First actual departure time',
    eta_snapshot_push_job_id BIGINT NULL COMMENT 'Frozen ETA job id without lifecycle FK coupling',
    eta_snapshot_evaluated_at DATETIME(6) NULL COMMENT 'Frozen ETA evaluation time',
    eta_snapshot_recommended_departure_at DATETIME(6) NULL COMMENT 'Frozen recommended departure time',
    eta_snapshot_predicted_arrival_at DATETIME(6) NULL COMMENT 'Frozen predicted destination arrival time',
    eta_snapshot_source VARCHAR(30) NULL COMMENT 'Frozen ETA source',
    eta_snapshot_stale BOOLEAN NULL COMMENT 'Frozen ETA stale flag',
    eta_snapshot_travel_minutes INT NULL COMMENT 'Frozen ETA travel minutes',
    eta_snapshot_prediction_basis VARCHAR(40) NULL COMMENT 'PROVIDER_ABSOLUTE or DEPARTURE_ANCHORED_DURATION',
    eta_snapshot_travel_mode VARCHAR(20) NULL COMMENT 'Frozen travel mode',
    eta_snapshot_provider_id VARCHAR(30) NULL COMMENT 'Bounded ETA provider id',
    eta_snapshot_target_arrival_at DATETIME(6) NULL COMMENT 'Frozen target arrival time',
    eta_snapshot_on_time_arrival_possible BOOLEAN NULL COMMENT 'Whether frozen prediction meets target arrival',
    eta_snapshot_algorithm_version VARCHAR(40) NULL COMMENT 'Bounded frozen ETA algorithm version',
    eta_snapshot_provider_fetched_at DATETIME(6) NULL COMMENT 'Frozen provider response fetch time',
    eta_observation_exposed_at DATETIME(6) NULL COMMENT 'First server-observed arrival-record UI exposure',
    eta_observation_exposed_client_app_version VARCHAR(64) NULL COMMENT 'App version frozen at first UI exposure',
    eta_observation_exposed_client_build_version VARCHAR(64) NULL COMMENT 'Build version frozen at first UI exposure',
    eta_observation_exposed_ux_variant VARCHAR(64) NULL COMMENT 'UX variant frozen at first UI exposure',
    eta_observation_prompted_at DATETIME(6) NULL COMMENT 'First server-observed arrival confirmation prompt',
    eta_observation_prompted_client_app_version VARCHAR(64) NULL COMMENT 'App version frozen at first prompt',
    eta_observation_prompted_client_build_version VARCHAR(64) NULL COMMENT 'Build version frozen at first prompt',
    eta_observation_prompted_ux_variant VARCHAR(64) NULL COMMENT 'UX variant frozen at first prompt',
    eta_observation_responded_at DATETIME(6) NULL COMMENT 'First persisted arrival observation receipt',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_departure_statuses_schedule_member (schedule_id, member_id),
    INDEX idx_schedule_departure_statuses_schedule (schedule_id),
    INDEX idx_schedule_departure_statuses_member (member_id),
    CONSTRAINT fk_schedule_departure_statuses_schedule
        FOREIGN KEY (schedule_id) REFERENCES schedules (id)
        ON DELETE CASCADE
) COMMENT='Per-member departure status and immutable departure ETA snapshot';

CREATE TABLE IF NOT EXISTS schedule_eta_accuracy_observations (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Authenticated arrival ground-truth sample id',
    schedule_id BIGINT NOT NULL COMMENT 'Measured schedule id',
    member_id BIGINT NOT NULL COMMENT 'Member who reported arrival',
    push_job_id BIGINT NULL COMMENT 'ETA job snapshot id; retained without FK coupling',
    departed_at DATETIME(6) NOT NULL COMMENT 'Recorded actual departure time',
    prediction_evaluated_at DATETIME(6) NOT NULL COMMENT 'Time the measured ETA prediction was calculated',
    predicted_arrival_at DATETIME(6) NOT NULL COMMENT 'Frozen predicted destination arrival time',
    recommended_departure_at DATETIME(6) NOT NULL COMMENT 'Frozen recommended departure time',
    target_arrival_at DATETIME(6) NOT NULL COMMENT 'Frozen target arrival time',
    actual_arrival_at DATETIME(6) NOT NULL COMMENT 'Validated client-observed actual arrival time',
    observation_verification VARCHAR(30) NOT NULL COMMENT 'Server-owned verification state',
    observation_source VARCHAR(30) NOT NULL COMMENT 'USER_NOW, USER_ADJUSTED, or GEOFENCE',
    precision_seconds INT NOT NULL COMMENT 'Temporal uncertainty of the arrival observation',
    adjustment_seconds INT NULL COMMENT 'Whole-minute correction for USER_ADJUSTED only',
    client_app_version VARCHAR(64) NULL COMMENT 'Bounded diagnostic app release cohort',
    client_build_version VARCHAR(64) NULL COMMENT 'Bounded diagnostic app build cohort',
    backend_cohort_version VARCHAR(64) NOT NULL COMMENT 'Operator-provided backend release cohort',
    eligibility_policy_version VARCHAR(50) NOT NULL COMMENT 'Bounded ground-truth eligibility policy',
    eta_source VARCHAR(30) NOT NULL COMMENT 'ETA source used by the measured prediction',
    eta_stale BOOLEAN NOT NULL COMMENT 'Whether the measured prediction was stale/fallback',
    travel_minutes INT NOT NULL COMMENT 'Travel minutes in the measured prediction',
    prediction_basis VARCHAR(40) NOT NULL COMMENT 'PROVIDER_ABSOLUTE or DEPARTURE_ANCHORED_DURATION',
    travel_mode VARCHAR(20) NOT NULL COMMENT 'Travel mode used by the measured prediction',
    provider_id VARCHAR(30) NOT NULL COMMENT 'Bounded ETA provider id',
    algorithm_version VARCHAR(40) NOT NULL COMMENT 'Bounded ETA calculation algorithm version',
    provider_fetched_at DATETIME(6) NULL COMMENT 'Provider response time for measured ETA',
    predicted_on_time BOOLEAN NOT NULL COMMENT 'Whether the prediction met target arrival',
    actual_on_time BOOLEAN NOT NULL COMMENT 'Whether actual arrival met target arrival',
    on_time_outcome VARCHAR(50) NOT NULL COMMENT 'Bounded predicted-versus-actual on-time outcome',
    departure_offset_seconds BIGINT NOT NULL COMMENT 'Actual departure minus recommended departure',
    actual_travel_seconds BIGINT NOT NULL COMMENT 'Actual arrival minus actual departure',
    report_delay_seconds BIGINT NOT NULL COMMENT 'Server receipt minus client capture, floored at zero',
    accuracy_eligible BOOLEAN NOT NULL COMMENT 'Whether this sample may enter ETA accuracy aggregates',
    accuracy_eligibility_reason VARCHAR(60) NOT NULL COMMENT 'Bounded primary inclusion or exclusion reason',
    signed_error_seconds BIGINT NOT NULL COMMENT 'Actual minus predicted; positive means late',
    absolute_error_seconds BIGINT NOT NULL COMMENT 'Absolute ETA error seconds',
    recorded_at DATETIME(6) NOT NULL COMMENT 'Server observation receipt time',
    PRIMARY KEY (id),
    UNIQUE KEY uk_eta_accuracy_schedule_member (schedule_id, member_id),
    INDEX idx_eta_accuracy_recorded_at (recorded_at),
    INDEX idx_eta_accuracy_source (eta_source, recorded_at),
    INDEX idx_eta_accuracy_observation_quality (accuracy_eligible, observation_source, precision_seconds, recorded_at),
    INDEX idx_eta_accuracy_provenance (algorithm_version, travel_mode, provider_id, prediction_basis, recorded_at),
    INDEX idx_eta_accuracy_cohort (backend_cohort_version, client_app_version, algorithm_version, recorded_at),
    INDEX idx_eta_accuracy_member (member_id, id),
    CONSTRAINT fk_eta_accuracy_schedule
        FOREIGN KEY (schedule_id) REFERENCES schedules (id)
        ON DELETE CASCADE,
    CONSTRAINT chk_eta_accuracy_travel_minutes CHECK (travel_minutes > 0),
    CONSTRAINT chk_eta_accuracy_observation_source
        CHECK (observation_source IN ('USER_NOW', 'USER_ADJUSTED', 'GEOFENCE')),
    CONSTRAINT chk_eta_accuracy_observation_verification
        CHECK (observation_verification IN ('UNVERIFIED_CLIENT', 'VERIFIED_GEOFENCE')),
    CONSTRAINT chk_eta_accuracy_precision_seconds
        CHECK (precision_seconds BETWEEN 1 AND 3600),
    CONSTRAINT chk_eta_accuracy_observation_shape CHECK (
        (
            observation_source = 'USER_ADJUSTED' AND
            adjustment_seconds IS NOT NULL AND
            adjustment_seconds BETWEEN 60 AND 3600 AND
            MOD(adjustment_seconds, 60) = 0 AND
            precision_seconds >= 60
        ) OR (
            observation_source IN ('USER_NOW', 'GEOFENCE') AND
            adjustment_seconds IS NULL
        )
    ),
    CONSTRAINT chk_eta_accuracy_client_cohort CHECK (
        (client_app_version IS NULL OR client_app_version REGEXP '^[A-Za-z0-9._+-]{1,64}$') AND
        (client_build_version IS NULL OR client_build_version REGEXP '^[A-Za-z0-9._+-]{1,64}$')
    ),
    CONSTRAINT chk_eta_accuracy_backend_cohort
        CHECK (backend_cohort_version REGEXP '^[A-Za-z0-9._+-]{1,64}$'),
    CONSTRAINT chk_eta_accuracy_eligibility_policy
        CHECK (eligibility_policy_version = 'SELF_REPORT_DIAGNOSTIC_V2'),
    CONSTRAINT chk_eta_accuracy_eligibility_reason CHECK (
        accuracy_eligibility_reason IN (
            'ELIGIBLE', 'UNVERIFIED_USER_NOW', 'UNVERIFIED_USER_ADJUSTED',
            'UNVERIFIED_GEOFENCE', 'MISSING_CLIENT_APP_VERSION',
            'MISSING_CLIENT_BUILD_VERSION', 'UNVERSIONED_BACKEND_COHORT',
            'UNKNOWN_ALGORITHM_VERSION', 'UNVERIFIED_DEPARTURE',
            'OBSERVATION_PRECISION_TOO_COARSE',
            'STALE_ETA', 'UNSUPPORTED_ETA_SOURCE', 'UNSUPPORTED_PROVIDER',
            'MISSING_PROVIDER_FETCH_TIME', 'PROVIDER_FETCH_AFTER_DEPARTURE',
            'PROVIDER_PREDICTION_TOO_OLD', 'PREDICTION_EVALUATED_AFTER_DEPARTURE',
            'PREDICTION_TOO_OLD', 'PROVIDER_ABSOLUTE_DEPARTURE_OFFSET_TOO_LARGE',
            'ACTUAL_TRAVEL_DURATION_IMPLAUSIBLE'
        )
    ),
    CONSTRAINT chk_eta_accuracy_eligibility_consistency
        CHECK (accuracy_eligible = (accuracy_eligibility_reason = 'ELIGIBLE')),
    CONSTRAINT chk_eta_accuracy_eligible_provenance CHECK (
        NOT accuracy_eligible OR (
            observation_verification = 'VERIFIED_GEOFENCE' AND
            observation_source = 'GEOFENCE' AND
            client_app_version IS NOT NULL AND
            client_build_version IS NOT NULL AND
            LOWER(backend_cohort_version) <> 'unversioned' AND
            algorithm_version <> 'UNKNOWN' AND
            prediction_basis = 'PROVIDER_ABSOLUTE'
        )
    ),
    CONSTRAINT chk_eta_accuracy_actual_after_departure
        CHECK (actual_arrival_at >= departed_at),
    CONSTRAINT chk_eta_accuracy_actual_travel
        CHECK (
            actual_travel_seconds >= 0 AND
            actual_travel_seconds = TIMESTAMPDIFF(SECOND, departed_at, actual_arrival_at)
        ),
    CONSTRAINT chk_eta_accuracy_report_delay CHECK (report_delay_seconds >= 0),
    CONSTRAINT chk_eta_accuracy_absolute_error CHECK (absolute_error_seconds >= 0),
    CONSTRAINT chk_eta_accuracy_predicted_on_time
        CHECK (predicted_on_time = (predicted_arrival_at <= target_arrival_at)),
    CONSTRAINT chk_eta_accuracy_actual_on_time
        CHECK (actual_on_time = (actual_arrival_at <= target_arrival_at)),
    CONSTRAINT chk_eta_accuracy_on_time_outcome CHECK (
        on_time_outcome = CASE
            WHEN predicted_on_time AND actual_on_time
                THEN 'PREDICTED_ON_TIME_ACTUAL_ON_TIME'
            WHEN predicted_on_time AND NOT actual_on_time
                THEN 'PREDICTED_ON_TIME_ACTUAL_LATE'
            WHEN NOT predicted_on_time AND actual_on_time
                THEN 'PREDICTED_LATE_ACTUAL_ON_TIME'
            ELSE 'PREDICTED_LATE_ACTUAL_LATE'
        END
    )
) COMMENT='Opt-in actual-arrival ground truth for ETA accuracy';

CREATE TABLE IF NOT EXISTS quick_schedule_parse_telemetry (
    analysis_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Opaque parse UUID returned to the authenticated client',
    member_id BIGINT NOT NULL COMMENT 'Owner used only for feedback authorization and account cleanup',
    input_type VARCHAR(30) NOT NULL COMMENT 'Bounded parser input channel',
    client_platform VARCHAR(20) NOT NULL COMMENT 'IOS, ANDROID, or UNKNOWN',
    parse_source VARCHAR(30) NOT NULL COMMENT 'RULE, AI_ASSISTED, or RULE_FALLBACK',
    confidence_level VARCHAR(20) NULL COMMENT 'HIGH, MEDIUM, REVIEW, or null when scoring failed',
    overall_confidence DOUBLE NULL,
    recognition_confidence DOUBLE NULL,
    date_confidence DOUBLE NULL,
    time_confidence DOUBLE NULL,
    destination_confidence DOUBLE NULL,
    needs_review BOOLEAN NOT NULL,
    confidence_version VARCHAR(40) NOT NULL,
    outcome VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING, SAVED, or CANCELLED',
    date_verification VARCHAR(30) NOT NULL DEFAULT 'UNTOUCHED',
    time_verification VARCHAR(30) NOT NULL DEFAULT 'UNTOUCHED',
    destination_verification VARCHAR(30) NOT NULL DEFAULT 'UNTOUCHED',
    global_confirmed BOOLEAN NOT NULL DEFAULT FALSE,
    feedback_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (analysis_id),
    INDEX idx_quick_parse_member (member_id, created_at),
    INDEX idx_quick_parse_calibration (input_type, confidence_level, outcome, created_at),
    INDEX idx_quick_parse_expiry (expires_at),
    CONSTRAINT chk_quick_parse_outcome CHECK (outcome IN ('PENDING', 'SAVED', 'CANCELLED')),
    CONSTRAINT chk_quick_parse_score_range CHECK (
        (overall_confidence IS NULL OR overall_confidence BETWEEN 0 AND 1) AND
        (recognition_confidence IS NULL OR recognition_confidence BETWEEN 0 AND 1) AND
        (date_confidence IS NULL OR date_confidence BETWEEN 0 AND 1) AND
        (time_confidence IS NULL OR time_confidence BETWEEN 0 AND 1) AND
        (destination_confidence IS NULL OR destination_confidence BETWEEN 0 AND 1)
    )
) COMMENT='Content-free 90-day quick schedule confidence calibration telemetry';

CREATE TABLE IF NOT EXISTS navigation_performance_events (
    event_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Client-generated UUID for idempotent batch retry',
    member_id BIGINT NOT NULL COMMENT 'Owner used for authorization and account cleanup',
    from_route VARCHAR(80) NOT NULL COMMENT 'Identifier-free normalized source route template',
    to_route VARCHAR(80) NOT NULL COMMENT 'Identifier-free normalized destination route template',
    navigation_action VARCHAR(30) NOT NULL COMMENT 'Bounded React Navigation action',
    route_ready_ms INT NOT NULL COMMENT 'Dispatch to destination route render in milliseconds',
    total_ms INT NOT NULL COMMENT 'Dispatch to transition completion in milliseconds',
    completion_kind VARCHAR(24) NOT NULL COMMENT 'TRANSITION, FRAME, or NEXT_NAVIGATION',
    client_platform VARCHAR(16) NOT NULL COMMENT 'IOS, ANDROID, or WEB',
    app_version VARCHAR(32) NULL,
    build_version VARCHAR(32) NULL,
    occurred_at DATETIME(6) NOT NULL COMMENT 'Client-observed navigation start',
    received_at DATETIME(6) NOT NULL COMMENT 'Server batch receipt time',
    expires_at DATETIME(6) NOT NULL COMMENT 'Automatic 90-day retention boundary',
    PRIMARY KEY (event_id),
    INDEX idx_nav_perf_screen (to_route, occurred_at),
    INDEX idx_nav_perf_slow (total_ms, occurred_at),
    INDEX idx_nav_perf_member_expiry (member_id, expires_at),
    CONSTRAINT chk_nav_perf_route_ready CHECK (route_ready_ms BETWEEN 0 AND 120000),
    CONSTRAINT chk_nav_perf_total CHECK (total_ms BETWEEN route_ready_ms AND 120000),
    CONSTRAINT chk_nav_perf_completion CHECK (
        completion_kind IN ('TRANSITION', 'FRAME', 'NEXT_NAVIGATION')
    ),
    CONSTRAINT chk_nav_perf_platform CHECK (client_platform IN ('IOS', 'ANDROID', 'WEB'))
) COMMENT='Identifier-free 90-day authenticated screen navigation performance telemetry';

CREATE TABLE IF NOT EXISTS interaction_performance_events (
    event_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Client-generated UUID for idempotent batch retry',
    member_id BIGINT NOT NULL COMMENT 'Owner used for authorization and account cleanup',
    route VARCHAR(80) NOT NULL COMMENT 'Identifier-free normalized route template',
    operation_name VARCHAR(80) NOT NULL COMMENT 'Stable content-ready, interaction, or network operation name',
    performance_kind VARCHAR(24) NOT NULL COMMENT 'CONTENT_READY, INTERACTION, or NETWORK',
    outcome VARCHAR(16) NOT NULL COMMENT 'SUCCESS, ERROR, or CANCELLED',
    duration_ms INT NOT NULL COMMENT 'Operation duration in milliseconds',
    client_platform VARCHAR(16) NOT NULL COMMENT 'IOS, ANDROID, or WEB',
    app_version VARCHAR(32) NULL,
    build_version VARCHAR(32) NULL,
    occurred_at DATETIME(6) NOT NULL COMMENT 'Client-observed operation start',
    received_at DATETIME(6) NOT NULL COMMENT 'Server batch receipt time',
    expires_at DATETIME(6) NOT NULL COMMENT 'Automatic 90-day retention boundary',
    PRIMARY KEY (event_id),
    INDEX idx_interaction_perf_operation (operation_name, occurred_at),
    INDEX idx_interaction_perf_route (route, occurred_at),
    INDEX idx_interaction_perf_slow (duration_ms, occurred_at),
    INDEX idx_interaction_perf_member_expiry (member_id, expires_at),
    CONSTRAINT chk_interaction_perf_duration CHECK (duration_ms BETWEEN 0 AND 120000),
    CONSTRAINT chk_interaction_perf_operation CHECK (
        operation_name IN (
            'schedule.content_ready', 'schedule.range_load', 'schedule.range_refresh',
            'schedule.revision_sync', 'schedule.calendar_metadata_load',
            'schedule.detail_load', 'schedule.detail_content_ready',
            'calendar.settings_content_ready', 'calendar.list_load',
            'calendar.members_load', 'category.settings_content_ready',
            'category.list_load', 'quick_schedule.analyze', 'route.search',
            'alarm.content_ready', 'alarm.preview_schedule_load',
            'alarm.complete_departure'
        )
    ),
    CONSTRAINT chk_interaction_perf_kind CHECK (
        performance_kind IN ('CONTENT_READY', 'INTERACTION', 'NETWORK')
    ),
    CONSTRAINT chk_interaction_perf_outcome CHECK (
        outcome IN ('SUCCESS', 'ERROR', 'CANCELLED')
    ),
    CONSTRAINT chk_interaction_perf_platform CHECK (
        client_platform IN ('IOS', 'ANDROID', 'WEB')
    )
) COMMENT='Identifier-free 90-day authenticated content and interaction performance telemetry';

CREATE TABLE IF NOT EXISTS departure_alarm_sync_state (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Departure alarm desired-state primary key',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    member_id BIGINT NOT NULL COMMENT 'Alarm recipient member id',
    schedule_id BIGINT NOT NULL COMMENT 'Schedule id; deliberately no FK so tombstones survive deletion',
    alarm_id VARCHAR(100) NOT NULL COMMENT 'Stable client alarm identifier',
    generation BIGINT NOT NULL DEFAULT 0 COMMENT 'Monotonic command generation per alarm id',
    operation VARCHAR(16) NOT NULL COMMENT 'UPSERT or CANCEL',
    cancellation_reason VARCHAR(40) NULL COMMENT 'Server-only cancellation cause; NULL legacy reasons never auto-resume',
    trigger_at DATETIME(6) NULL COMMENT 'Native alarm trigger time for UPSERT',
    title VARCHAR(100) NULL COMMENT 'Native alarm title for UPSERT',
    snooze_minutes INT NULL COMMENT 'Native alarm default snooze minutes for UPSERT',
    alarm_plan_schema_version VARCHAR(8) NULL COMMENT 'Complete occurrence plan schema; 2 for v2',
    alarm_occurrences_json LONGTEXT NULL COMMENT 'Canonical M0 plan JSON (legacy M15/M10/M5/M0)',
    validation_requested_at DATETIME(6) NULL COMMENT 'Latest capability refresh request',
    validation_revision BIGINT NOT NULL DEFAULT 0 COMMENT 'Same-generation validation command nonce',
    command_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Canonical latest-command SHA-256',
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_departure_alarm_sync_member_schedule (member_id, schedule_id),
    UNIQUE KEY uk_departure_alarm_sync_alarm_id (alarm_id),
    INDEX idx_departure_alarm_sync_member_id (member_id, id),
    INDEX idx_departure_alarm_sync_expiry (operation, trigger_at, id),
    INDEX idx_departure_alarm_sync_validation
        (operation, alarm_plan_schema_version, validation_requested_at, trigger_at, id),
    CONSTRAINT chk_departure_alarm_sync_generation
        CHECK (generation BETWEEN 0 AND 9007199254740991),
    CONSTRAINT chk_departure_alarm_sync_validation_revision
        CHECK (validation_revision BETWEEN 0 AND 9007199254740991),
    CONSTRAINT chk_departure_alarm_sync_operation
        CHECK (operation IN ('UPSERT', 'CANCEL')),
    CONSTRAINT chk_departure_alarm_cancellation_reason CHECK (
        cancellation_reason IS NULL OR (operation = 'CANCEL' AND cancellation_reason IN
            ('EXPLICIT_OR_TERMINAL', 'PAST_CONFIGURED_ESTIMATE', 'TRANSIT_TRANSFER_FAILURE'))
    ),
    CONSTRAINT chk_departure_alarm_sync_plan CHECK (
        (alarm_plan_schema_version IS NULL AND alarm_occurrences_json IS NULL) OR
        (operation = 'UPSERT' AND alarm_plan_schema_version = '2' AND
            alarm_occurrences_json IS NOT NULL)
    ),
    CONSTRAINT chk_departure_alarm_sync_shape
        CHECK (
            (
                operation = 'UPSERT' AND
                trigger_at IS NOT NULL AND
                title IS NOT NULL AND
                snooze_minutes BETWEEN 1 AND 60
            ) OR (
                operation = 'CANCEL' AND
                trigger_at IS NULL AND
                title IS NULL AND
                snooze_minutes IS NULL
            )
        )
) COMMENT='Latest native departure alarm desired state and CANCEL tombstones';

CREATE TABLE IF NOT EXISTS departure_alarm_fire_events (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Native alarm fire evidence primary key',
    member_id BIGINT NOT NULL COMMENT 'Authenticated alarm recipient member id',
    client_event_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Canonical native UUID retained for at-least-once idempotency',
    device_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'SHA-256 of the opaque installation id; raw device id is never stored',
    alarm_id VARCHAR(100) NOT NULL COMMENT 'Stable native alarm identifier',
    schedule_id BIGINT NOT NULL COMMENT 'Schedule id; deliberately no lifecycle FK',
    generation BIGINT NOT NULL COMMENT 'Native desired-state generation that actually fired',
    desired_generation_at_receipt BIGINT NOT NULL
        COMMENT 'Latest server generation when the evidence was received',
    desired_operation_at_receipt VARCHAR(16) NOT NULL
        COMMENT 'Latest UPSERT or CANCEL operation when evidence arrived',
    generation_relation VARCHAR(16) NOT NULL COMMENT 'CURRENT or STALE fire evidence',
    occurrence_id VARCHAR(16) NULL COMMENT 'M15/M10/M5/M0; null for legacy fire evidence',
    scheduled_for DATETIME(6) NOT NULL COMMENT 'Effective native trigger, including local snooze',
    source_trigger_at DATETIME(6) NULL COMMENT 'Original server trigger when preserved by native OS',
    client_occurred_at DATETIME(6) NOT NULL COMMENT 'Diagnostic device callback time',
    timing_basis VARCHAR(24) NOT NULL COMMENT 'Exact, observed alerting, or inferred OS delivery evidence quality',
    fire_delay_seconds BIGINT NOT NULL COMMENT 'Signed occurred minus scheduled delay in seconds',
    server_recorded_at DATETIME(6) NOT NULL COMMENT 'Authoritative server receipt time',
    PRIMARY KEY (id),
    UNIQUE KEY uk_departure_alarm_fire_member_event (member_id, client_event_id),
    UNIQUE KEY uk_departure_alarm_fire_member_device_occurrence_trigger
        (member_id, device_fingerprint, alarm_id, generation, occurrence_id, scheduled_for),
    INDEX idx_departure_alarm_fire_recorded_at (server_recorded_at, id),
    INDEX idx_departure_alarm_fire_member (member_id, id),
    INDEX idx_departure_alarm_fire_schedule (schedule_id, server_recorded_at),
    CONSTRAINT chk_departure_alarm_fire_generation
        CHECK (generation BETWEEN 0 AND 9007199254740991),
    CONSTRAINT chk_departure_alarm_fire_desired_generation
        CHECK (desired_generation_at_receipt BETWEEN generation AND 9007199254740991),
    CONSTRAINT chk_departure_alarm_fire_operation
        CHECK (desired_operation_at_receipt IN ('UPSERT', 'CANCEL')),
    CONSTRAINT chk_departure_alarm_fire_timing_basis
        CHECK (timing_basis IN ('EXACT_CALLBACK', 'OBSERVED_ALERTING', 'INFERRED_OS_DELIVERY')),
    CONSTRAINT chk_departure_alarm_fire_occurrence
        CHECK (occurrence_id IS NULL OR occurrence_id IN ('M15', 'M10', 'M5', 'M0')),
    CONSTRAINT chk_departure_alarm_fire_relation
        CHECK (
            (generation_relation = 'CURRENT' AND generation = desired_generation_at_receipt) OR
            (generation_relation = 'STALE' AND generation < desired_generation_at_receipt)
        )
) COMMENT='Authenticated durable evidence of actual native departure-alarm execution';

CREATE TABLE IF NOT EXISTS departure_alarm_schedule_receipts (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Native alarm command receipt primary key',
    member_id BIGINT NOT NULL COMMENT 'Authenticated alarm recipient member id',
    client_receipt_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    device_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    device_token_id BIGINT NULL COMMENT 'Server-frozen token row id; null only for legacy receipts',
    token_ownership_version BIGINT NULL COMMENT 'Server-frozen token ownership epoch',
    command_receipt_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    alarm_id VARCHAR(100) NOT NULL,
    schedule_id BIGINT NOT NULL COMMENT 'Deliberately no lifecycle FK',
    generation BIGINT NOT NULL,
    desired_generation_at_receipt BIGINT NOT NULL,
    desired_operation_at_receipt VARCHAR(16) NOT NULL,
    generation_relation VARCHAR(16) NOT NULL,
    operation VARCHAR(16) NOT NULL,
    trigger_at DATETIME(6) NULL,
    occurrence_id VARCHAR(16) NULL COMMENT 'M15/M10/M5/M0; null for legacy single-M0 receipt',
    mutation_sequence BIGINT NULL COMMENT 'Monotonic native apply revision for v2 occurrence',
    outcome VARCHAR(16) NOT NULL,
    applied BOOLEAN NOT NULL,
    scheduled BOOLEAN NOT NULL,
    platform VARCHAR(20) NOT NULL,
    delivery_mode VARCHAR(24) NOT NULL,
    source VARCHAR(16) NOT NULL,
    failure_reason VARCHAR(64) NULL,
    client_occurred_at DATETIME(6) NOT NULL,
    server_recorded_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_departure_alarm_receipt_member_client (member_id, client_receipt_id),
    UNIQUE KEY uk_departure_alarm_receipt_member_device_command
        (member_id, device_fingerprint, command_receipt_key),
    INDEX idx_departure_alarm_receipt_cohort
        (outcome, trigger_at, platform, delivery_mode, server_recorded_at),
    INDEX idx_departure_alarm_receipt_schedule (schedule_id, server_recorded_at),
    INDEX idx_departure_alarm_receipt_member (member_id, id),
    INDEX idx_departure_alarm_receipt_coverage
        (member_id, schedule_id, generation, occurrence_id, trigger_at,
            device_token_id, token_ownership_version, mutation_sequence),
    CONSTRAINT chk_departure_alarm_receipt_generation
        CHECK (generation BETWEEN 0 AND 9007199254740991),
    CONSTRAINT chk_departure_alarm_receipt_desired_generation
        CHECK (desired_generation_at_receipt BETWEEN generation AND 9007199254740991),
    CONSTRAINT chk_departure_alarm_receipt_relation CHECK (
        (generation_relation = 'CURRENT' AND generation = desired_generation_at_receipt) OR
        (generation_relation = 'STALE' AND generation < desired_generation_at_receipt)
    ),
    CONSTRAINT chk_departure_alarm_receipt_ownership CHECK (
        (device_token_id IS NULL AND token_ownership_version IS NULL) OR
        (device_token_id > 0 AND token_ownership_version >= 0)
    ),
    CONSTRAINT chk_departure_alarm_receipt_occurrence CHECK (
        (occurrence_id IS NULL AND mutation_sequence IS NULL) OR
        (occurrence_id IN ('M15', 'M10', 'M5', 'M0') AND mutation_sequence > 0)
    ),
    CONSTRAINT chk_departure_alarm_receipt_enums CHECK (
        desired_operation_at_receipt IN ('UPSERT', 'CANCEL') AND
        operation IN ('UPSERT', 'CANCEL') AND
        outcome IN ('SCHEDULED', 'CANCELED', 'FAILED') AND
        platform IN ('ANDROID', 'IOS') AND
        delivery_mode IN (
            'ANDROID_EXACT', 'ANDROID_INEXACT', 'IOS_ALARM_KIT',
            'IOS_TIME_SENSITIVE', 'UNKNOWN'
        ) AND
        source IN ('PUSH', 'SNAPSHOT')
    ),
    CONSTRAINT chk_departure_alarm_receipt_shape CHECK (
        (outcome = 'SCHEDULED' AND operation = 'UPSERT' AND trigger_at IS NOT NULL
            AND scheduled = TRUE) OR
        (outcome = 'CANCELED' AND operation = 'CANCEL' AND trigger_at IS NULL
            AND applied = TRUE AND scheduled = FALSE AND failure_reason IS NULL) OR
        (outcome = 'FAILED' AND scheduled = FALSE AND failure_reason IS NOT NULL
            AND NOT (operation = 'CANCEL' AND applied = TRUE))
    )
) COMMENT='Authenticated append-only native alarm scheduling denominator';

CREATE TABLE IF NOT EXISTS departure_alarm_presentation_assignments (
    id BIGINT NOT NULL AUTO_INCREMENT,
    member_id BIGINT NOT NULL,
    logical_event_key VARCHAR(100) NOT NULL,
    schedule_id BIGINT NOT NULL,
    alarm_generation BIGINT NULL,
    occurrence_id VARCHAR(16) NOT NULL,
    trigger_at DATETIME(6) NOT NULL,
    device_token_id BIGINT NOT NULL,
    token_ownership_version BIGINT NOT NULL,
    device_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    platform VARCHAR(20) NOT NULL,
    presentation_mode VARCHAR(24) NOT NULL,
    semantic_warning_visible BOOLEAN NOT NULL DEFAULT FALSE
        COMMENT 'Visible safety/traffic warning is expected in addition to the reminder assignment',
    assigned_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_departure_alarm_assignment_event_ownership
        (member_id, logical_event_key, device_token_id, token_ownership_version),
    INDEX idx_departure_alarm_assignment_occurrence
        (schedule_id, alarm_generation, occurrence_id, trigger_at, assigned_at),
    INDEX idx_departure_alarm_assignment_member (member_id, id),
    INDEX idx_departure_alarm_assignment_measurement
        (trigger_at, platform, occurrence_id, presentation_mode, semantic_warning_visible, id),
    CONSTRAINT chk_departure_alarm_assignment_generation
        CHECK (alarm_generation IS NULL OR alarm_generation BETWEEN 0 AND 9007199254740991),
    CONSTRAINT chk_departure_alarm_assignment_occurrence
        CHECK (occurrence_id IN ('M15', 'M10', 'M5', 'M0')),
    CONSTRAINT chk_departure_alarm_assignment_ownership
        CHECK (device_token_id > 0 AND token_ownership_version >= 0),
    CONSTRAINT chk_departure_alarm_assignment_mode
        CHECK (presentation_mode IN ('NATIVE_ALARM', 'VISIBLE_FALLBACK')),
    CONSTRAINT chk_departure_alarm_assignment_platform
        CHECK (platform IN ('ANDROID', 'IOS', 'WEB', 'UNKNOWN')),
    CONSTRAINT chk_departure_alarm_assignment_semantic_warning
        CHECK (semantic_warning_visible IN (FALSE, TRUE))
) COMMENT='Immutable per-device native-alarm versus visible-fallback presentation assignment';

CREATE TABLE IF NOT EXISTS schedule_notification_action_receipts (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Action receipt primary key',
    key_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Case-sensitive SHA-256 of the unpersisted Idempotency-Key',
    member_id BIGINT NOT NULL COMMENT 'Authenticated action member id',
    schedule_id BIGINT NOT NULL COMMENT 'Bound schedule id',
    action_type VARCHAR(24) NOT NULL COMMENT 'DEPART_NOW or SNOOZE',
    result_departed_at DATETIME(6) NULL COMMENT 'Authoritative first departure time',
    result_snoozed_until DATETIME(6) NULL COMMENT 'Snooze time returned by the one mutation',
    completed_at DATETIME(6) NULL COMMENT 'Completion time committed atomically with mutation',
    created_at DATETIME(6) NOT NULL COMMENT 'Receipt creation time',
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_notification_action_key_fingerprint (key_fingerprint),
    INDEX idx_schedule_notification_action_scope (member_id, schedule_id, action_type)
) COMMENT='Durable idempotency receipts for schedule notification actions';

CREATE TABLE IF NOT EXISTS push_device_token (
    id BIGINT NOT NULL AUTO_INCREMENT,
    member_id BIGINT NOT NULL,
    device_id VARCHAR(100) NULL,
    platform VARCHAR(20) NOT NULL,
    token VARCHAR(500) NOT NULL,
    token_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    device_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ownership_version BIGINT NOT NULL DEFAULT 0,
    dispatch_lease_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    dispatch_lease_until DATETIME(6) NULL,
    retirement_requested BOOLEAN NOT NULL DEFAULT FALSE,
    delivery_ack_capability_version INT NULL
        COMMENT 'Null for legacy clients; 1 promises authenticated per-delivery ACK upload',
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_push_device_token_token_fingerprint (token_fingerprint),
    UNIQUE KEY uk_push_device_token_device_fingerprint (device_fingerprint),
    INDEX idx_push_device_token_dispatch_lease (dispatch_lease_until, id),
    CONSTRAINT chk_push_device_token_ack_capability
        CHECK (delivery_ack_capability_version IS NULL OR delivery_ack_capability_version = 1)
) COMMENT='Current global byte-exact installation ownership; raw opaque values are never indexed';

CREATE TABLE IF NOT EXISTS push_send_history (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Provider attempt history primary key',
    member_id BIGINT NOT NULL COMMENT 'Notification recipient member id',
    device_token_id BIGINT NULL COMMENT 'Token row id at send time',
    device_id VARCHAR(100) NULL COMMENT 'Legacy operational device label; never indexed',
    platform VARCHAR(20) NOT NULL COMMENT 'Push platform',
    schedule_id BIGINT NULL COMMENT 'Immutable schedule resource id when applicable',
    logical_event_key VARCHAR(100) NULL COMMENT 'Canonical durable outbox/source event key',
    category_id BIGINT NULL COMMENT 'Immutable category resource id when applicable',
    calendar_id BIGINT NULL COMMENT 'Immutable shared-calendar resource id when applicable',
    payload_type VARCHAR(80) NULL COMMENT 'Canonical push payload type',
    title VARCHAR(200) NOT NULL COMMENT 'Provider payload title',
    body VARCHAR(1000) NOT NULL COMMENT 'Provider payload body',
    data_json LONGTEXT NOT NULL COMMENT 'Canonical provider data payload',
    status VARCHAR(30) NOT NULL COMMENT 'SUCCESS, FAILED, UNKNOWN, INVALID_TOKEN, or NO_TOKEN',
    fcm_message_id VARCHAR(300) NULL COMMENT 'Provider acceptance message id',
    error_code VARCHAR(120) NULL COMMENT 'Sanitized provider/local error class or code',
    error_message VARCHAR(1000) NULL COMMENT 'Sanitized failure detail',
    sent_at DATETIME(6) NOT NULL COMMENT 'Provider result/history time',
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    INDEX idx_push_send_history_member_event (member_id, logical_event_key),
    INDEX idx_push_send_history_category_member (category_id, member_id),
    INDEX idx_push_send_history_calendar_member (calendar_id, member_id)
) COMMENT='Per-attempt push provider history with durable source identity';

CREATE TABLE IF NOT EXISTS app_notifications (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'In-app notification primary key',
    member_id BIGINT NOT NULL COMMENT 'Notification recipient member id',
    deduplication_key VARCHAR(180) NULL COMMENT 'Logical event key used to merge concurrent delivery attempts',
    logical_event_key VARCHAR(100) NOT NULL COMMENT 'Durable logical push/outbox event key',
    type VARCHAR(80) NOT NULL COMMENT 'Client navigation and presentation type',
    schedule_id BIGINT NULL COMMENT 'Related schedule id when applicable',
    category_id BIGINT NULL COMMENT 'Related category id when applicable',
    calendar_id BIGINT NULL COMMENT 'Immutable shared-calendar authorization resource id',
    title VARCHAR(200) NOT NULL COMMENT 'Notification title',
    body VARCHAR(1000) NOT NULL COMMENT 'Notification body',
    data_json LONGTEXT NOT NULL COMMENT 'Original navigation payload as JSON',
    created_at DATETIME(6) NOT NULL COMMENT 'Logical notification creation time',
    inbox_visible BOOLEAN NOT NULL DEFAULT TRUE
        COMMENT 'Whether this durable row appears in the user inbox and unread count',
    read_at DATETIME(6) NULL COMMENT 'First read time',
    manifest_state VARCHAR(24) NOT NULL DEFAULT 'INBOX_ONLY'
        COMMENT 'INBOX_ONLY, OPEN, or immutable FROZEN recipient snapshot',
    manifest_recipient_count INT NOT NULL DEFAULT 0
        COMMENT 'Frozen delivery row count, including zero-device events',
    native_alarm_covered_recipient_count INT NOT NULL DEFAULT 0
        COMMENT 'Recipients intentionally served by current native alarm evidence',
    manifest_frozen_at DATETIME(6) NULL COMMENT 'Recipient snapshot linearization time',
    dispatch_status VARCHAR(24) NOT NULL DEFAULT 'NOT_REQUIRED'
        COMMENT 'NOT_REQUIRED, PENDING, PROCESSING, COMPLETED, or FAILED',
    dispatch_attempt_count INT NOT NULL DEFAULT 0 COMMENT 'Durable outbox drainer claims',
    dispatch_failure_count INT NOT NULL DEFAULT 0
        COMMENT 'Actual retry-budget failures; expected deferrals do not increment',
    next_dispatch_at DATETIME(6) NULL COMMENT 'Next bounded drainer eligibility time',
    dispatch_locked_by VARCHAR(100) NULL COMMENT 'Outbox drainer lease owner',
    dispatch_locked_at DATETIME(6) NULL COMMENT 'Outbox drainer lease time',
    dispatch_completed_at DATETIME(6) NULL COMMENT 'Terminal drainer time',
    dispatch_failure_reason VARCHAR(500) NULL COMMENT 'Sanitized last drainer outcome',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    PRIMARY KEY (id),
    UNIQUE KEY uk_app_notifications_member_deduplication (member_id, deduplication_key),
    UNIQUE KEY uk_app_notifications_member_logical_event (member_id, logical_event_key),
    INDEX idx_app_notifications_member_id_id (member_id, id),
    INDEX idx_app_notifications_member_read_at (member_id, read_at),
    INDEX idx_app_notifications_calendar_id (calendar_id),
    INDEX idx_app_notifications_dispatch_due (dispatch_status, next_dispatch_at, id),
    INDEX idx_app_notifications_dispatch_lease (dispatch_status, dispatch_locked_at, id),
    CONSTRAINT chk_app_notifications_native_alarm_covered_count
        CHECK (native_alarm_covered_recipient_count >= 0)
) COMMENT='Durable push outbox source with optional user-facing inbox visibility';

-- Existing environments may have created data_json with a smaller text type while the
-- entity mapping was being introduced. Keep the executable bootstrap schema corrective.
ALTER TABLE app_notifications
    MODIFY COLUMN data_json LONGTEXT NOT NULL COMMENT 'Original navigation payload as JSON';

ALTER TABLE push_send_history
    MODIFY COLUMN data_json LONGTEXT NOT NULL COMMENT 'Canonical provider data payload';

CREATE TABLE IF NOT EXISTS push_deliveries (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Per-device logical push delivery primary key',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    member_id BIGINT NOT NULL COMMENT 'Notification recipient member id',
    event_key VARCHAR(100) NOT NULL COMMENT 'Durable logical event identifier',
    device_key VARCHAR(100) NOT NULL COMMENT 'Stable device id or one-way token fingerprint',
    device_token_id BIGINT NULL COMMENT 'Token row id at dispatch time; no foreign key so invalid-token removal keeps evidence',
    token_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Case-sensitive token ownership snapshot',
    token_ownership_version BIGINT NOT NULL COMMENT 'Token ownership version snapshot',
    device_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'One-way client device fingerprint',
    platform VARCHAR(20) NOT NULL COMMENT 'Push platform',
    schedule_id BIGINT NULL COMMENT 'Related schedule id when applicable',
    calendar_id BIGINT NULL COMMENT 'Frozen shared-calendar authorization resource id',
    payload_type VARCHAR(80) NULL COMMENT 'Push payload type',
    delivery_ack_capability_version INT NULL
        COMMENT 'Frozen ACK protocol version from the token manifest',
    status VARCHAR(30) NOT NULL COMMENT 'PENDING, DISPATCHING, SUCCESS, FAILED, INVALID_TOKEN, or SUPERSEDED',
    attempt_count INT NOT NULL DEFAULT 0 COMMENT 'Provider call attempt count',
    first_attempted_at DATETIME(6) NULL COMMENT 'First provider call boundary creation time',
    last_attempted_at DATETIME(6) NULL COMMENT 'Most recent provider call boundary time',
    delivered_at DATETIME(6) NULL COMMENT 'Provider success response time',
    provider_message_id VARCHAR(300) NULL COMMENT 'Provider message id after confirmed success',
    error_code VARCHAR(120) NULL COMMENT 'Provider or local transition failure class/code',
    error_message VARCHAR(1000) NULL COMMENT 'Sanitized failure detail without raw push token',
    client_received_at DATETIME(6) NULL COMMENT 'Server receipt time of authenticated client RECEIVED ACK',
    client_presented_at DATETIME(6) NULL COMMENT 'Server receipt time of authenticated client PRESENTED ACK',
    alarm_scheduled_at DATETIME(6) NULL COMMENT 'Server receipt time of authenticated client ALARM_SCHEDULED ACK',
    alarm_fired_at DATETIME(6) NULL COMMENT 'Server receipt time of authenticated client ALARM_FIRED ACK',
    client_actioned_at DATETIME(6) NULL COMMENT 'Server receipt time of authenticated client ACTIONED ACK',
    client_ack_recorded_at DATETIME(6) NULL COMMENT 'Server receipt time of latest first-seen client ACK',
    PRIMARY KEY (id),
    UNIQUE KEY uk_push_deliveries_member_event_device (member_id, event_key, device_key),
    INDEX idx_push_deliveries_member_event (member_id, event_key),
    INDEX idx_push_deliveries_status_attempted_at (status, last_attempted_at),
    INDEX idx_push_deliveries_reliability_cohort
        (status, delivered_at, delivery_ack_capability_version, client_received_at),
    INDEX idx_push_deliveries_schedule_id (schedule_id),
    INDEX idx_push_deliveries_calendar_id (calendar_id),
    CONSTRAINT chk_push_deliveries_ack_capability
        CHECK (delivery_ack_capability_version IS NULL OR delivery_ack_capability_version = 1)
) COMMENT='Durable at-most-once per-device push delivery boundary';

CREATE TABLE IF NOT EXISTS live_activity_lifecycle_intents (
    id BIGINT NOT NULL AUTO_INCREMENT,
    scope_type VARCHAR(30) NOT NULL,
    member_id BIGINT NULL,
    schedule_id BIGINT NULL,
    reason VARCHAR(80) NOT NULL,
    completed_at DATETIME(6) NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    available_at DATETIME(6) NOT NULL DEFAULT '1970-01-01 00:00:00.000000',
    last_attempted_at DATETIME(6) NULL,
    last_error_code VARCHAR(120) NULL,
    dead_lettered_at DATETIME(6) NULL,
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    INDEX idx_live_activity_lifecycle_intent_pending
        (completed_at, dead_lettered_at, available_at, id),
    CONSTRAINT chk_live_activity_lifecycle_intent_scope CHECK (
        (scope_type = 'MEMBER_SCHEDULE' AND member_id IS NOT NULL AND schedule_id IS NOT NULL) OR
        (scope_type = 'SCHEDULE' AND member_id IS NULL AND schedule_id IS NOT NULL) OR
        (scope_type = 'MEMBER' AND member_id IS NOT NULL AND schedule_id IS NULL)
    )
) COMMENT='Durable source-transaction lifecycle intents for Live Activity terminal projection';


CREATE TABLE IF NOT EXISTS live_activity_start_tokens (
    id BIGINT NOT NULL AUTO_INCREMENT,
    member_id BIGINT NOT NULL,
    push_device_token_id BIGINT NOT NULL,
    device_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    activity_type VARCHAR(120) NOT NULL,
    push_to_start_token VARCHAR(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Sensitive ActivityKit credential; never log or expose',
    token_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    token_generation BIGINT NOT NULL DEFAULT 1,
    appearance VARCHAR(10) NULL
        COMMENT 'Device-scoped ActivityKit appearance snapshot: LIGHT or DARK',
    active BOOLEAN NOT NULL DEFAULT TRUE,
    last_seen_at DATETIME(6) NOT NULL,
    dispatch_lease_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    dispatch_lease_until DATETIME(6) NULL,
    retirement_requested BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_live_activity_start_token_device_type
        (member_id, device_fingerprint, activity_type),
    UNIQUE KEY uk_live_activity_start_token_fingerprint (token_fingerprint),
    INDEX idx_live_activity_start_token_device (push_device_token_id, active, id),
    INDEX idx_live_activity_start_token_lease (dispatch_lease_until, id),
    CONSTRAINT chk_live_activity_start_token_generation CHECK (token_generation >= 1),
    CONSTRAINT chk_live_activity_start_token_appearance CHECK (
        appearance IS NULL OR appearance IN ('LIGHT', 'DARK')
    )
) COMMENT='Per-device ActivityKit push-to-start credentials and ownership leases';

CREATE TABLE IF NOT EXISTS schedule_live_activities (
    id BIGINT NOT NULL AUTO_INCREMENT,
    version BIGINT NOT NULL DEFAULT 0,
    member_id BIGINT NOT NULL,
    schedule_id BIGINT NOT NULL,
    push_device_token_id BIGINT NOT NULL,
    bound_fcm_ownership_version BIGINT NOT NULL DEFAULT 0,
    device_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    activity_type VARCHAR(120) NOT NULL,
    start_token_id BIGINT NULL,
    start_token_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    start_token_generation BIGINT NULL,
    activity_id VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NULL,
    update_token VARCHAR(500) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT 'Sensitive per-activity ActivityKit credential; never log or expose',
    update_token_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    update_token_generation BIGINT NOT NULL DEFAULT 0,
    state VARCHAR(30) NOT NULL,
    source_notification_generation BIGINT NOT NULL,
    source_check_count INT NOT NULL,
    content_revision BIGINT NOT NULL,
    content_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attributes_json TEXT NOT NULL,
    content_state_json TEXT NOT NULL,
    last_apns_timestamp BIGINT NOT NULL DEFAULT 0,
    stale_at DATETIME(6) NULL,
    expires_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6) NULL,
    end_reason VARCHAR(80) NULL,
    late_end_ack_session_generation BIGINT NULL,
    late_end_ack_push_device_token_id BIGINT NULL,
    late_end_ack_fcm_ownership_version BIGINT NULL
        COMMENT 'Frozen retired-session and FCM ownership epoch allowed to ACK this exact END',
    dispatch_lease_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    dispatch_lease_until DATETIME(6) NULL,
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_live_activity_schedule_member_device
        (schedule_id, member_id, device_fingerprint),
    UNIQUE KEY uk_schedule_live_activity_update_token_fingerprint (update_token_fingerprint),
    INDEX idx_schedule_live_activity_member_state (member_id, state, id),
    INDEX idx_schedule_live_activity_expiry (state, expires_at, id),
    INDEX idx_schedule_live_activity_terminal_retention (state, ended_at, id),
    INDEX idx_schedule_live_activity_lease (dispatch_lease_until, id),
    CONSTRAINT chk_schedule_live_activity_state CHECK (
        state IN (
            'START_PENDING', 'START_SENT', 'ACTIVE', 'TOKEN_PENDING',
            'END_PENDING', 'ENDED', 'INVALID'
        )
    ),
    CONSTRAINT chk_schedule_live_activity_revision CHECK (
        source_notification_generation >= 0 AND source_check_count >= 0 AND content_revision >= 1
        AND update_token_generation >= 0 AND last_apns_timestamp >= 0
    )
) COMMENT='Per-schedule/device Live Activity desired state and monotonic projection fence';

CREATE TABLE IF NOT EXISTS live_activity_deliveries (
    id BIGINT NOT NULL AUTO_INCREMENT,
    version BIGINT NOT NULL DEFAULT 0,
    event_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    live_activity_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    schedule_id BIGINT NOT NULL,
    push_device_token_id BIGINT NOT NULL,
    fcm_token_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fcm_ownership_version BIGINT NOT NULL,
    device_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    activity_token VARCHAR(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Frozen sensitive ActivityKit route; never log or expose',
    activity_token_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    start_token_id BIGINT NULL,
    start_token_generation BIGINT NULL,
    update_token_generation BIGINT NULL,
    target_activity_id VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NULL,
    operation VARCHAR(20) NOT NULL,
    revision BIGINT NOT NULL,
    source_notification_generation BIGINT NOT NULL,
    apns_timestamp BIGINT NOT NULL,
    activity_type VARCHAR(120) NOT NULL,
    attributes_json TEXT NULL,
    content_state_json TEXT NOT NULL,
    alert_title VARCHAR(100) NULL,
    alert_body VARCHAR(300) NULL,
    stale_at DATETIME(6) NULL,
    dismissal_at DATETIME(6) NULL,
    expiration_at DATETIME(6) NOT NULL,
    status VARCHAR(30) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    available_at DATETIME(6) NOT NULL,
    first_attempted_at DATETIME(6) NULL,
    last_attempted_at DATETIME(6) NULL,
    provider_message_id VARCHAR(300) NULL,
    error_code VARCHAR(120) NULL,
    error_message VARCHAR(500) NULL,
    dispatch_lease_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    dispatch_lease_until DATETIME(6) NULL,
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_live_activity_delivery_event_key (event_key),
    INDEX idx_live_activity_delivery_due (status, available_at, id),
    INDEX idx_live_activity_delivery_activity (live_activity_id, revision, id),
    INDEX idx_live_activity_delivery_member (member_id, schedule_id, id),
    CONSTRAINT chk_live_activity_delivery_operation CHECK (operation IN ('START', 'UPDATE', 'END')),
    CONSTRAINT chk_live_activity_delivery_status CHECK (
        status IN ('PENDING', 'DISPATCHING', 'SUCCESS', 'FAILED', 'UNCERTAIN',
                   'INVALID', 'EXHAUSTED', 'SUPERSEDED')
    ),
    CONSTRAINT chk_live_activity_delivery_counters CHECK (
        revision >= 1 AND source_notification_generation >= 0
        AND apns_timestamp >= 1 AND attempt_count >= 0
        AND (update_token_generation IS NULL OR update_token_generation >= 1)
    )
) COMMENT='Immutable per-device Live Activity provider outbox with at-most-once ambiguity boundary';

CREATE TABLE IF NOT EXISTS apple_authorization_code_receipts (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Immutable authorization-code receipt primary key',
    receipt_key VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Random non-secret receipt identifier',
    authorization_code_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Single-use authorization-code replay fingerprint',
    expected_subject_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Expected Apple subject fingerprint at reservation time',
    client_id VARCHAR(255) NOT NULL COMMENT 'Expected Apple audience at reservation time',
    reserved_at DATETIME(6) NOT NULL COMMENT 'Committed reservation time before provider I/O',
    PRIMARY KEY (id),
    UNIQUE KEY uk_apple_authorization_receipts_receipt_key (receipt_key),
    UNIQUE KEY uk_apple_authorization_receipts_code_hash (authorization_code_hash)
) COMMENT='Immutable Apple authorization-code consume receipts';

CREATE TABLE IF NOT EXISTS apple_provider_credentials (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Encrypted Apple provider credential primary key',
    credential_key VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Random envelope AAD identifier',
    source_receipt_key VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT 'First immutable authorization-code receipt that captured this token',
    member_id BIGINT NULL COMMENT 'Local account id retained only until provider revocation succeeds',
    apple_subject_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT 'One-way Apple subject fingerprint',
    refresh_token_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT 'One-way refresh-token deduplication fingerprint',
    client_id VARCHAR(255) NOT NULL COMMENT 'Apple client id that issued this token',
    encryption_key_id VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT 'Environment-owned envelope key id',
    initialization_vector VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT 'Base64 AES-GCM initialization vector',
    encrypted_refresh_token VARCHAR(16384) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT 'Base64 AES-256-GCM ciphertext; never plaintext',
    status VARCHAR(20) NOT NULL DEFAULT 'CAPTURED'
        COMMENT 'CAPTURED, ACTIVE, PENDING, PROCESSING, BLOCKED, MANUAL_ACTION, or REVOKED',
    capture_expires_at DATETIME(6) NULL COMMENT 'Deadline for binding or compensation',
    attempt_count INT NOT NULL DEFAULT 0 COMMENT 'Physical Apple revoke attempts',
    next_attempt_at DATETIME(6) NULL COMMENT 'Next revocation eligibility time',
    locked_at DATETIME(6) NULL COMMENT 'Current revocation lease time',
    locked_by VARCHAR(80) NULL COMMENT 'Current revocation worker id',
    last_failure_code VARCHAR(120) NULL COMMENT 'Sanitized provider/local failure code',
    revoked_at DATETIME(6) NULL COMMENT 'Provider-confirmed token deletion time',
    version BIGINT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_apple_provider_credentials_credential_key (credential_key),
    UNIQUE KEY uk_apple_provider_credentials_refresh_token_hash (refresh_token_hash),
    INDEX idx_apple_provider_credentials_member_status (member_id, status, id),
    INDEX idx_apple_provider_credentials_due (status, next_attempt_at, id),
    INDEX idx_apple_provider_credentials_capture (status, capture_expires_at, id),
    INDEX idx_apple_provider_credentials_stale (status, locked_at, id),
    CONSTRAINT ck_apple_provider_credentials_status CHECK (
        status IN (
            'CAPTURED', 'ACTIVE', 'PENDING', 'PROCESSING',
            'BLOCKED', 'MANUAL_ACTION', 'REVOKED'
        )
        AND attempt_count >= 0
        AND (
            (
                status = 'CAPTURED'
                AND source_receipt_key IS NOT NULL
                AND member_id IS NULL
                AND apple_subject_hash IS NOT NULL
                AND refresh_token_hash IS NOT NULL
                AND encryption_key_id IS NOT NULL
                AND initialization_vector IS NOT NULL
                AND encrypted_refresh_token IS NOT NULL
                AND capture_expires_at IS NOT NULL
                AND next_attempt_at IS NULL
                AND locked_at IS NULL
                AND locked_by IS NULL
                AND revoked_at IS NULL
            )
            OR (
                status = 'ACTIVE'
                AND source_receipt_key IS NOT NULL
                AND member_id IS NOT NULL
                AND apple_subject_hash IS NOT NULL
                AND refresh_token_hash IS NOT NULL
                AND encryption_key_id IS NOT NULL
                AND initialization_vector IS NOT NULL
                AND encrypted_refresh_token IS NOT NULL
                AND capture_expires_at IS NULL
                AND next_attempt_at IS NULL
                AND locked_at IS NULL
                AND locked_by IS NULL
                AND revoked_at IS NULL
            )
            OR (
                status = 'PENDING'
                AND source_receipt_key IS NOT NULL
                AND apple_subject_hash IS NOT NULL
                AND refresh_token_hash IS NOT NULL
                AND encryption_key_id IS NOT NULL
                AND initialization_vector IS NOT NULL
                AND encrypted_refresh_token IS NOT NULL
                AND capture_expires_at IS NULL
                AND next_attempt_at IS NOT NULL
                AND locked_at IS NULL
                AND locked_by IS NULL
                AND revoked_at IS NULL
            )
            OR (
                status = 'PROCESSING'
                AND source_receipt_key IS NOT NULL
                AND apple_subject_hash IS NOT NULL
                AND refresh_token_hash IS NOT NULL
                AND encryption_key_id IS NOT NULL
                AND initialization_vector IS NOT NULL
                AND encrypted_refresh_token IS NOT NULL
                AND capture_expires_at IS NULL
                AND next_attempt_at IS NOT NULL
                AND locked_at IS NOT NULL
                AND locked_by IS NOT NULL
                AND revoked_at IS NULL
            )
            OR (
                status = 'BLOCKED'
                AND capture_expires_at IS NULL
                AND next_attempt_at IS NULL
                AND locked_at IS NULL
                AND locked_by IS NULL
                AND revoked_at IS NULL
            )
            OR (
                status = 'MANUAL_ACTION'
                AND source_receipt_key IS NULL
                AND member_id IS NULL
                AND apple_subject_hash IS NULL
                AND refresh_token_hash IS NULL
                AND encryption_key_id IS NULL
                AND initialization_vector IS NULL
                AND encrypted_refresh_token IS NULL
                AND capture_expires_at IS NULL
                AND next_attempt_at IS NULL
                AND locked_at IS NULL
                AND locked_by IS NULL
                AND last_failure_code IS NOT NULL
                AND revoked_at IS NULL
            )
            OR (
                status = 'REVOKED'
                AND source_receipt_key IS NULL
                AND member_id IS NULL
                AND apple_subject_hash IS NULL
                AND refresh_token_hash IS NULL
                AND encryption_key_id IS NULL
                AND initialization_vector IS NULL
                AND encrypted_refresh_token IS NULL
                AND capture_expires_at IS NULL
                AND next_attempt_at IS NULL
                AND locked_at IS NULL
                AND locked_by IS NULL
                AND revoked_at IS NOT NULL
            )
        )
    )
) COMMENT='Encrypted Sign in with Apple credentials and durable revoke leases';

-- Production never runs schema.sql, but keeping the marker table in the executable
-- development schema lets local schema inspection match the manual production DDL.
-- The production marker row itself is inserted only by the final verified migration.
CREATE TABLE IF NOT EXISTS application_schema_migrations (
    version VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    description VARCHAR(255) NOT NULL,
    applied_at DATETIME(6) NOT NULL,
    PRIMARY KEY (version)
) COMMENT='Manually verified production schema versions';

CREATE TABLE IF NOT EXISTS schedule_calendar_cache_revisions (
    member_id BIGINT NOT NULL COMMENT 'Member-scoped cache authority without a member FK',
    revision BIGINT NOT NULL DEFAULT 0 COMMENT 'Durable monthly schedule cache generation',
    PRIMARY KEY (member_id),
    CONSTRAINT chk_schedule_calendar_cache_revision_nonnegative CHECK (revision >= 0)
) COMMENT='Independent lock rows for durable schedule calendar cache generations';

-- Production backfills every existing member through the reviewed migration below. This
-- bootstrap table intentionally has no member FK, so cache lock ordering cannot acquire a member
-- row through referential actions.
-- docs/schedule/migrations/2026-07-27-schedule-calendar-cache-revision.sql

CREATE TABLE IF NOT EXISTS favorite_place_categories (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Favorite place category primary key',
    member_id BIGINT NOT NULL COMMENT 'Owner member id',
    name VARCHAR(80) NOT NULL COMMENT 'User-defined category name',
    color VARCHAR(32) NOT NULL DEFAULT '#5A96FF' COMMENT 'Category display color',
    icon_key VARCHAR(40) NULL COMMENT 'Category icon key',
    sort_order INT NOT NULL DEFAULT 0 COMMENT 'User-defined sort order',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    INDEX idx_favorite_place_categories_member_deleted_sort (member_id, deleted, sort_order)
) COMMENT='User-defined favorite place categories';

CREATE TABLE IF NOT EXISTS favorite_places (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Favorite place primary key',
    member_id BIGINT NOT NULL COMMENT 'Owner member id',
    category_id BIGINT NULL COMMENT 'Favorite place category id',
    label VARCHAR(120) NOT NULL COMMENT 'User-defined place label',
    place_name VARCHAR(255) NULL COMMENT 'Provider place name',
    address VARCHAR(500) NULL COMMENT 'Place address',
    lat DOUBLE NOT NULL COMMENT 'Latitude',
    lng DOUBLE NOT NULL COMMENT 'Longitude',
    provider VARCHAR(30) NULL COMMENT 'Place provider',
    provider_place_id VARCHAR(128) NULL COMMENT 'Provider place id',
    is_default_origin BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'Default origin flag',
    sort_order INT NOT NULL DEFAULT 0 COMMENT 'User-defined sort order',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    INDEX idx_favorite_places_member_deleted_sort (member_id, deleted, sort_order),
    INDEX idx_favorite_places_member_default_origin (member_id, deleted, is_default_origin),
    INDEX idx_favorite_places_category (category_id),
    CONSTRAINT fk_favorite_places_category
        FOREIGN KEY (category_id) REFERENCES favorite_place_categories (id)
        ON DELETE SET NULL
) COMMENT='User favorite places';

CREATE TABLE IF NOT EXISTS recent_route_places (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Recent route place primary key',
    member_id BIGINT NOT NULL COMMENT 'Owner member id',
    label VARCHAR(120) NOT NULL COMMENT 'Display place label',
    place_name VARCHAR(255) NULL COMMENT 'Provider place name',
    address VARCHAR(500) NULL COMMENT 'Place address',
    lat DOUBLE NOT NULL COMMENT 'Latitude',
    lng DOUBLE NOT NULL COMMENT 'Longitude',
    provider VARCHAR(30) NULL COMMENT 'Place provider',
    provider_place_id VARCHAR(128) NULL COMMENT 'Provider place id',
    last_used_at DATETIME(6) NOT NULL COMMENT 'Last selected datetime',
    created_at DATETIME(6) NULL,
    updated_at DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    create_dt DATETIME(6) NULL,
    update_dt DATETIME(6) NULL,
    PRIMARY KEY (id),
    INDEX idx_recent_route_places_member_deleted_used (member_id, deleted, last_used_at),
    INDEX idx_recent_route_places_member_provider (member_id, deleted, provider, provider_place_id),
    INDEX idx_recent_route_places_member_coords (member_id, deleted, lat, lng)
) COMMENT='User recent route search places';

CREATE TABLE IF NOT EXISTS member_consents (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Consent audit primary key',
    member_id BIGINT NOT NULL COMMENT 'Member who accepted the document',
    consent_type VARCHAR(40) NOT NULL COMMENT 'Accepted consent document type',
    document_version VARCHAR(40) NOT NULL COMMENT 'Accepted document version',
    agreed_at DATETIME(6) NOT NULL COMMENT 'Acceptance datetime',
    withdrawn_at DATETIME(6) NULL COMMENT 'Withdrawal datetime when applicable',
    source VARCHAR(30) NOT NULL COMMENT 'Signup channel that collected consent',
    PRIMARY KEY (id),
    UNIQUE KEY uk_member_consents_member_type_version (member_id, consent_type, document_version),
    INDEX idx_member_consents_member_agreed_at (member_id, agreed_at)
) COMMENT='Versioned member signup consent audit';

CREATE TABLE IF NOT EXISTS calendar_day_cache (
    solar_date DATE NOT NULL COMMENT 'Gregorian date in the Asia/Seoul calendar',
    lunar_year INT NULL COMMENT 'Corresponding lunar calendar year',
    lunar_month INT NULL COMMENT 'Corresponding lunar calendar month',
    lunar_day INT NULL COMMENT 'Corresponding lunar calendar day',
    leap_month BOOLEAN NULL COMMENT 'Whether the lunar date belongs to a leap month',
    lunar_synced_at DATETIME(6) NULL COMMENT 'Last successful KASI lunar synchronization time in KST',
    holidays_synced_at DATETIME(6) NULL COMMENT 'Last successful KASI holiday synchronization time in KST',
    updated_at DATETIME(6) NOT NULL COMMENT 'Last cache update time in KST',
    PRIMARY KEY (solar_date),
    INDEX idx_calendar_day_cache_lunar_synced (lunar_synced_at),
    INDEX idx_calendar_day_cache_holidays_synced (holidays_synced_at)
) COMMENT='KASI Gregorian-to-lunar and holiday synchronization cache';

CREATE TABLE IF NOT EXISTS public_holidays (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'Public holiday cache primary key',
    holiday_date DATE NOT NULL COMMENT 'Holiday date in the Asia/Seoul calendar',
    name VARCHAR(100) NOT NULL COMMENT 'Korean holiday display name',
    holiday_type VARCHAR(30) NOT NULL COMMENT 'Calendar metadata holiday type',
    source VARCHAR(30) NOT NULL COMMENT 'Calendar data provider',
    updated_at DATETIME(6) NOT NULL COMMENT 'Last successful cache update time in KST',
    PRIMARY KEY (id),
    UNIQUE KEY uk_public_holidays_date_name_type (holiday_date, name, holiday_type),
    INDEX idx_public_holidays_date (holiday_date)
) COMMENT='Shared Republic of Korea public holiday cache';

CREATE TABLE IF NOT EXISTS journey_walking_snapshots (
    id BIGINT NOT NULL AUTO_INCREMENT,
    version BIGINT NOT NULL DEFAULT 0,
    member_id BIGINT NOT NULL,
    schedule_id BIGINT NOT NULL,
    snapshot_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at_ms BIGINT NOT NULL,
    contract_json LONGTEXT NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_walking_owner_schedule (member_id, schedule_id),
    UNIQUE KEY uk_walking_snapshot_id (snapshot_id),
    INDEX idx_walking_expiry (expires_at_ms)
) COMMENT='Server-owned short-lived planned walking paths, not GPS or admission tokens';

CREATE TABLE IF NOT EXISTS journey_guidance_sessions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    version BIGINT NOT NULL DEFAULT 0,
    session_id VARCHAR(36) NOT NULL,
    member_id BIGINT NOT NULL,
    schedule_id BIGINT NOT NULL,
    login_session_generation BIGINT NOT NULL,
    device_fingerprint VARCHAR(64) NULL,
    generation BIGINT NOT NULL,
    route_revision BIGINT NOT NULL DEFAULT 1,
    route_fingerprint VARCHAR(64) NOT NULL,
    route_snapshot_json LONGTEXT NOT NULL,
    route_legs_json LONGTEXT NOT NULL,
    sequence BIGINT NOT NULL DEFAULT 0,
    phase VARCHAR(30) NOT NULL,
    active_leg_index INT NOT NULL DEFAULT 0,
    current_stop_index INT NULL,
    remaining_stops INT NULL,
    leg_progress DOUBLE NOT NULL DEFAULT 0,
    next_instruction VARCHAR(120) NOT NULL,
    started_at DATETIME(6) NOT NULL,
    observed_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6) NULL,
    end_reason VARCHAR(80) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_journey_session_id (session_id),
    INDEX idx_journey_member_schedule (member_id, schedule_id, generation),
    INDEX idx_journey_terminal_expiry (ended_at, expires_at)
) COMMENT='Opt-in manual personal transit journey sessions; raw GPS is not collected';

CREATE TABLE IF NOT EXISTS automatic_journey_preparations (
    id BIGINT NOT NULL AUTO_INCREMENT,
    version BIGINT NOT NULL DEFAULT 0,
    session_id VARCHAR(36) NOT NULL,
    member_id BIGINT NOT NULL,
    schedule_id BIGINT NOT NULL,
    login_session_generation BIGINT NOT NULL,
    client_owner_id VARCHAR(36) NOT NULL,
    route_input_digest VARCHAR(64) NOT NULL,
    route_fingerprint VARCHAR(64) NOT NULL,
    generation BIGINT NOT NULL,
    route_revision BIGINT NOT NULL DEFAULT 1,
    parent_session_id VARCHAR(36) NULL,
    source_route_fingerprint VARCHAR(64) NULL,
    reroute_snapshot_json LONGTEXT NULL,
    reroute_input_json LONGTEXT NULL,
    reroute_bus_admission_json VARCHAR(1000) NULL,
    execution VARCHAR(12) NOT NULL,
    state VARCHAR(12) NOT NULL,
    sequence BIGINT NOT NULL DEFAULT 0,
    prepared_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    event_key VARCHAR(120) NULL,
    occurred_at DATETIME(6) NULL,
    departed_at DATETIME(6) NULL,
    ended_at DATETIME(6) NULL,
    retention_expires_at DATETIME(6) NOT NULL,
    walking_snapshot_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_auto_journey_session (session_id),
    UNIQUE KEY uk_auto_journey_generation (member_id, schedule_id, generation),
    UNIQUE KEY uk_auto_journey_parent_session (parent_session_id),
    INDEX idx_auto_journey_expiry (state, expires_at),
    INDEX idx_auto_journey_retention (retention_expires_at)
) COMMENT='Opt-in automatic departure and versioned reroute receipts; no raw GPS';

CREATE TABLE IF NOT EXISTS journey_activity_lanes (
    id BIGINT NOT NULL AUTO_INCREMENT,
    version BIGINT NOT NULL DEFAULT 0,
    session_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_id BIGINT NOT NULL,
    schedule_id BIGINT NOT NULL,
    login_generation BIGINT NOT NULL,
    client_owner_id VARCHAR(36) NOT NULL,
    route_input_digest VARCHAR(64) NOT NULL,
    generation BIGINT NOT NULL,
    route_revision BIGINT NOT NULL,
    activity_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    token_fingerprint VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fcm_fingerprint VARCHAR(64) NOT NULL,
    push_token_id BIGINT NOT NULL,
    fcm_ownership_version BIGINT NOT NULL,
    device_fingerprint VARCHAR(64) NOT NULL,
    encrypted_credentials VARCHAR(12000) NOT NULL,
    last_timestamp BIGINT NOT NULL,
    content_json TEXT NOT NULL,
    end_state VARCHAR(16) NOT NULL,
    terminal_reason VARCHAR(12) NULL,
    terminal_at DATETIME(6) NULL,
    claimed_at DATETIME(6) NULL,
    failure_code VARCHAR(48) NOT NULL,
    retention_expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_journey_activity_session (session_id),
    UNIQUE KEY uk_journey_activity_token (token_fingerprint),
    UNIQUE KEY uk_journey_activity_id (activity_id),
    INDEX idx_journey_activity_terminal (end_state, id),
    INDEX idx_journey_activity_retention (retention_expires_at)
) ENGINE=InnoDB COMMENT='Journey-only encrypted Activity credentials and durable END intent; no raw GPS';

CREATE TABLE IF NOT EXISTS account_deletion_requests (
    id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Opaque public request UUID',
    identifier_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Domain-separated keyed digest of normalized account email',
    requester_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Domain-separated keyed digest of requester network address',
    member_id BIGINT NULL
        COMMENT 'Internal binding; cleared after terminal processing and never exposed publicly',
    observed_session_generation BIGINT NULL
        COMMENT 'Session generation captured before external verification',
    manual_review_required BOOLEAN NOT NULL DEFAULT FALSE
        COMMENT 'Provider-aware support is required; this row cannot authorize cleanup',
    status VARCHAR(40) NOT NULL,
    verification_token_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    verification_attempt_count INT NOT NULL DEFAULT 0,
    verification_expires_at DATETIME(6) NULL,
    deletion_grant_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    deletion_grant_expires_at DATETIME(6) NULL,
    processing_started_at DATETIME(6) NULL,
    completed_at DATETIME(6) NULL,
    failure_code VARCHAR(40) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    retention_expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    INDEX idx_account_deletion_requests_status_expiry (status, verification_expires_at),
    INDEX idx_account_deletion_requests_retention (retention_expires_at),
    INDEX idx_account_deletion_requests_processing (status, processing_started_at)
) COMMENT='Login-free account deletion verification and single-use grant state';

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
