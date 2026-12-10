# Schedule Sharing Roadmap

Last verified: 2026-09-09 KST

Normative product rules: [`schedule-sharing-policy-v1.md`](schedule-sharing-policy-v1.md). When a
historical implementation note below conflicts with that policy, the v1 policy wins.

이 문서는 NoLate 일정 공유 기능의 현재 구현 상태와 고도화 계획을 정리한다.

공유는 **앱 ID/이메일 직접 공유**와 **링크 초대**를 함께 제공한다. 직접 공유는 이미 가입한 회원에게 즉시 권한과 푸시를 전달하고, 링크는 대상이 정해지지 않은 초대장으로 사용한다.

## Current Implementation

### Backend

- 1급 공유 캘린더: `schedule_calendars`, `schedule_calendar_members`
- 공유 캘린더 역할/상태: `OWNER`, `EDITOR`, `VIEWER` 및 `ACTIVE`, `LEFT`, `REMOVED`, `ARCHIVED`
- 일정에 `calendar_id`, `schedule_type`, 캘린더 공유 범위 override를 추가하고 카테고리와 공유 경계를 분리
- 개별 일정과 공유 캘린더 모두 `SCHEDULE_ONLY`, `SCHEDULE_AND_TRAVEL` 공유 범위 지원
- 직접 일정 공유, 카테고리 공유, 캘린더 멤버십을 합산하고 container 기준 resource
  owner를 계산하는 `ScheduleAccessPolicy` 적용
- 캘린더 생성/설정/멤버/탈퇴/강퇴/소유권 이전/보관 및 직접 공유·링크 초대 API 구현
- 캘린더 공유 push와 통합 inbox/outbox의 `CALENDAR` 리소스 노출 구현
- 캘린더 보관 또는 이동 권한 축소 시 기존 출발 PushJob 즉시 취소, worker 발송 직전 중앙 권한 재검사
- 경로 일정의 72시간 경계와 현재 개인 계획 fingerprint를 계산하는 동적 `routeSetupRequired` 구현
- `(schedule_id, member_id, schedule_fingerprint)`별 D-3 reminder outbox와 회원별 묶음 앱 알림/push 구현
- 개별 일정 공유: `schedule_shares`
- 카테고리 공유: `schedule_category_shares`
- 링크 초대: `schedule_share_invitations`
- 공유 일정 참가자별 출발 상태: `schedule_departure_statuses`
- 공유 일정 참가자별 개인 이동 계획: `schedule_travel_plans`
- 일정 제목/시각/공통 목적지는 resource owner가 관리하고, `schedules.member_id`는 작성자/감사
  식별자로 유지하며, 출발지/수단/경로/출발 알림은 `(schedule_id, member_id)`별로 분리
- 사용자에게 부여하는 공유 권한: `VIEWER`, `EDITOR` (`OWNER`는 파생 소유자 역할,
  `COMMENTER`는 조회 호환용 legacy 값)
- 공유 상태: `ACTIVE`, `REVOKED`
- 초대 상태: `PENDING`, `ACCEPTED`, `EXPIRED`, `REVOKED`
- 초대 토큰은 원문을 저장하지 않고 SHA-256 hash만 저장
- 초대 수락 시 `PESSIMISTIC_WRITE`로 invitation row를 잠가 단일 사용 링크 동시 수락을 방지
- 만료 시각을 지난 `PENDING` 링크는 API에서 `EXPIRED`로 계산하고 활성 링크 목록에서 제외
- 카테고리 공유는 해당 카테고리에 속한 일정 묶음을 공유하는 모델
- 카테고리는 identity·직접 grant·초대 수락 이력을 유지한 채 개인→공유 및 공유→공유
  캘린더로 이동하며, 동일 이름 category와 자동 병합하지 않음
- 카테고리 이동 미리보기는 category 직접 공유 유지 인원, schedule 직접 공유 grant 유지
  건수와 category audience의 실제 gained/lost 인원을 응답하고, 전체 출발/도착 캘린더 멤버
  수와 구분. schedule 직접 공유 대상은 category audience 증감에 포함하지 않음
- 일정 조회는 내 일정, 직접 공유받은 일정, 공유 카테고리에 속한 일정을 포함
- 일정 조회는 FK 없는 DB durable revision과 `owned/shared` 범위별·월 단위 Redis payload 캐시를 사용하고 `GET /api/schedules/calendar-cache/revision`으로 클라이언트 동기화 지원
- 일정 생성·수정·삭제, 직접 일정/카테고리 공유, 캘린더 멤버·역할·설정·소유권·보관 변경은 transaction-local audience를 합쳐 terminal `BEFORE_COMMIT`에 revision row를 ID 오름차순 한 번만 잠가 원자 무효화
- 프로필의 숫자 회원 ID 또는 전체 이메일로 직접 공유
- 직접 공유 요청은 `targetAppId`, `targetEmail` 중 정확히 하나만 허용
- 받은 공유와 내가 공유한 리소스/활성 링크를 각각 inbox/outbox로 조회
- 일정·카테고리 공유 대상 조회, 권한 변경, 공유 해제 API 구현
- 신규 공유와 해제 후 재공유에만 수신자 push event 발행
- 동일 대상 동시 공유는 share row와 push event가 각각 한 건으로 수렴
- 실제 push 발송은 공유 트랜잭션 `AFTER_COMMIT` 이후 실행
- 일정 공유 push는 일정 상세, 카테고리 공유 push는 통합 공유함으로 이동
- 오너와 공유 대상자의 출발 상태를 분리하고, 공유 대상자의 출발 완료가 오너 PushJob을 취소하지 않도록 처리
- 일정 상세 응답에 `myDepartedAt`, `departureParticipants`를 포함
- 일정 목록/상세의 기존 평탄형 경로 필드는 로그인 사용자의 개인 계획으로 투영
- 공유 수신자에게 오너의 출발지, 경로 JSON, 알림 설정을 숨기고 경로 계산에 필요한 공통 목적지만 제공
- 오너와 `EDITOR`는 참가자 계획 상세를 조회할 수 있고, `VIEWER`/`COMMENTER`는 본인 상세와 타인의 설정 상태만 조회
- 개인 계획 수정은 권한과 관계없이 본인의 `/travel-plans/my` API로만 허용
- PushJob 유일키를 `(schedule_id, member_id)`로 분리해 참가자별 알림 등록/취소 지원
- 일정 시각 또는 공통 목적지가 바뀌면 계획을 `STALE`로 표시하고 해당 참가자의 오래된 PushJob을 취소
- Push worker에서도 계획 지문을 재검증해 배포 경합 중 오래된 경로 알림 발송 차단
- 캘린더 소유권 이전 시 포함 일정·카테고리의 직접 grant 관리 owner를 이전하고,
  세 공유 범위의 pending 링크를 회수하며 accepted-token 재요청 정합성은 보존
- 탈퇴하는 캘린더/카테고리 편집자의 작성 콘텐츠를 container에 보존하고, 활성
  캘린더 owner의 탈퇴는 소유권 이전 또는 보관 전까지 차단

### Frontend

- 공유 캘린더 생성, 색상, 기본 공유 범위, 내 경로 알림, 멤버 역할, 강퇴, 소유권 이전, 탈퇴/보관 관리 화면 구현
- 일정 생성·수정 화면에서 개인 일정 또는 쓰기 가능한 공유 캘린더 저장 위치 선택
- 공유 시트에서 일정/캘린더의 `일정만`, `일정 + 각자 경로` 선택 및 캘린더 전역 정책 연동
- 통합 공유함과 초대 수락 화면에서 `CALENDAR` 리소스 조회·해제·이동 지원
- `CALENDAR_SHARE_RECEIVED`는 통합 공유함, `ROUTE_SETUP_REMINDER`는 일정 상세로 이동
- 일정 상세와 카테고리 관리 화면에 공유 진입점 구현
- 앱 ID/이메일 직접 공유와 링크 초대를 segmented share sheet로 통합
- 링크 복사, OS share sheet, 앱 딥링크 수락 화면 구현
- 받은 공유, 내가 공유한 항목, 활성 링크를 한 공유함 화면에서 제공
- 메인 화면에 공유함 알림 배지와 프로필 진입점을 분리
- 공유받은 일정의 읽기 전용 상세 화면과 공유 범위 표시
- 오너/수신자 상세 화면에 참가자별 출발 현황과 현재 사용자 출발 액션 표시
- 지도 중심 일정 상세를 3단계 bottom sheet 구조로 재배치하고, 시트 뒤 지도 마커가 컨트롤처럼 비치지 않게 차폐
- 공유 일정에서 현재 사용자의 이동 경로를 생성/수정하고 저장 직후 최신 상세 상태로 동기화
- 일반 일정 상세에도 `내 이동 경로` 진입점과 접을 수 있는 참가자 계획 목록 제공
- 오너/`EDITOR`가 참가자 행을 선택하면 해당 사용자의 저장 경로를 지도와 타임라인에 읽기 전용으로 표시
- 카테고리 이동 확인 화면에서 유지되는 직접 공유 수와 category audience의 정확한
  실제 gained/lost 인원을 표시하고, 증감 필드가 없는 이전 응답은 전체 멤버 수로 라벨링

주요 API:

```http
GET  /api/shares/inbox
GET  /api/shares/outbox
GET  /api/schedules/{scheduleId}/shares
POST /api/schedules/{scheduleId}/shares/invitations
GET  /api/schedules/{scheduleId}/shares/invitations
POST /api/schedule-categories/{categoryId}/shares/invitations
GET  /api/schedule-categories/{categoryId}/shares/invitations
POST /api/schedules/{scheduleId}/shares
POST /api/schedule-categories/{categoryId}/shares
PATCH /api/schedules/{scheduleId}/shares/{shareId}
PATCH /api/schedule-categories/{categoryId}/shares/{shareId}
DELETE /api/schedules/{scheduleId}/shares/{shareId}
DELETE /api/schedule-categories/{categoryId}/shares/{shareId}
POST /api/share-invitations/{token}/accept
GET  /api/schedule-categories/{categoryId}/shares
GET  /api/schedules/{scheduleId}/travel-plans
GET  /api/schedules/{scheduleId}/travel-plans/{memberId}
PUT  /api/schedules/{scheduleId}/travel-plans/my
POST /api/schedule-calendars
GET  /api/schedule-calendars
GET  /api/schedule-calendars/{calendarId}
PATCH /api/schedule-calendars/{calendarId}
DELETE /api/schedule-calendars/{calendarId}
GET  /api/schedule-calendars/{calendarId}/members
POST /api/schedule-calendars/{calendarId}/members
PATCH /api/schedule-calendars/{calendarId}/members/{memberId}
DELETE /api/schedule-calendars/{calendarId}/members/{memberId}
PATCH /api/schedule-calendars/{calendarId}/preferences
POST /api/schedule-calendars/{calendarId}/ownership
POST /api/schedule-calendars/{calendarId}/leave
GET  /api/schedule-calendars/{calendarId}/invitations
POST /api/schedule-calendars/{calendarId}/invitations
```

관련 테스트:

- 링크 초대 생성/수락/만료 단위 테스트
- 단일 링크 동시 수락 통합 테스트
- 직접 일정 공유/카테고리 공유 동시성 테스트
- 동시 직접 공유 시 push event 1회 발행 테스트
- 일정/카테고리 공유 push payload 단위 테스트
- 직접 공유 및 카테고리 공유 일정 조회 통합 테스트
- 참가자별 출발 상태 생성, 최초 출발 시각 보존, 오너/공유 대상 분리 단위 테스트
- 공유 대상 출발 시 오너 PushJob 미취소 use case 테스트
- 동일 회원의 개인 계획 동시 최초 저장이 한 row로 수렴하는 비관적 잠금 통합 테스트
- 오너/`EDITOR`/일반 참여자의 참가자 경로 상세 권한 테스트
- 오너 경로 비노출과 공통 목적지 유지 회귀 테스트
- 같은 일정에서 서로 다른 회원 PushJob 저장 및 동일 회원 중복 차단 DB 테스트
- 일정 변경 후 오래된 개인 계획 PushJob 취소와 worker 이중 차단 테스트
- 만료 링크 활성 목록 제외 및 수락 거절 테스트
- 캘린더 생성 시 OWNER 멤버십 원자 생성과 제거 후 동일 row 재활성화 테스트
- 이메일/앱 ID 동시 직접 공유가 한 캘린더 멤버십으로 수렴하는 테스트
- 소유권 이전 후 활성 OWNER가 정확히 한 명인지 검증하는 테스트
- 캘린더 링크 수락, 통합 inbox/outbox, 보관 시 pending 초대 회수 테스트
- 소유권 이전 시 캘린더·포함 카테고리·일정 pending 초대 회수와 accepted-token
  idempotent 재요청 보존 테스트
- 카테고리 이동 시 실제 audience 증감, id/grant/pending·accepted token 보존 테스트
- 캘린더/카테고리 편집자 및 이전 owner 탈퇴 후 container 콘텐츠 보존 테스트
- 직접/캘린더/카테고리 grant 합산과 100개 일정 batch 권한 조회 테스트
- D-3 정확한 72시간 경계, stale plan, 회원별 묶음 발송, 동시 marker 생성 테스트
- 공유 범위 축소 시 PushJob 즉시 취소와 worker 발송 직전 권한 재검사 테스트
- 일정 캐시 HIT/MISS, 연속 월 partial miss, revision 변경 중 적재 재시도, Redis 장애 fallback 단위 테스트
- 일정 생성·수정과 공유 변경 시 오너/수신자 cache revision 무효화 테스트
- Docker 사용 가능 환경에서만 실행되는 MySQL 8 Testcontainers 멤버십/marker 동시성 테스트

2026-07-15 검증 기록:

- BE 공유/초대/출발 상태 관련 34개 테스트 통과
- 격리된 전체 BE 테스트는 191개 중 21개가 기본 프로필의 외부 MySQL host 의존으로 context load 실패; 공유 관련 테스트 실패는 없음
- FE Jest 전체 31 suites, 200 tests 및 TypeScript 검사 통과 기록 보유
- iOS 시뮬레이터에서 오너/수신자 계정, 3명 이상 직접 공유, 일정/카테고리 공유, 공유함, 상세 진입, 출발 상태 확인
- APNs/FCM 실기기 수신은 아직 acceptance 대상이며 완료로 보지 않음

2026-07-19 검증 기록:

- BE 전체 309개 테스트 통과: 참가자별 이동 계획 단위/권한/동시성, PushJob 저장/취소/worker 방어 포함
- FE 전체 106 suites, 713 tests 및 TypeScript 검사 통과; lint 오류 0건(기존 warning 144건)
- 운영 반영 SQL: `docs/schedule/migrations/2026-07-19-member-travel-plans.sql`
- 반복 가능한 로컬 수용 테스트: `scripts/qa/member-travel-plan-acceptance.sh`
- 실제 API 수용 시나리오 통과
  - 오너 1명과 신규 참여자 3명으로 일정 생성
  - 이메일 `EDITOR` 일정 공유, 앱 ID `VIEWER` 일정 공유, 앱 ID `VIEWER` 카테고리 공유
  - 네 계정의 출발지/수단/소요 시간/경로를 각각 저장하고 받은 공유함 노출 확인
  - 오너와 `EDITOR`의 전체 계획 조회, `VIEWER`의 본인 계획 전용 조회, 오너 경로 비노출 확인
- 신규 iPhone 17 Pro / iOS 26.5 시뮬레이터 Release 빌드 및 화면 수용 테스트 통과
  - 오너: 서울역 출발, 자동차 30분 경로와 공통 강남 도착지 표시
  - 공유 수신자: 홍대입구역 출발, 자동차 35분 개인 경로와 같은 공통 도착지 표시
- APNs/FCM 실기기 push 수신과 알림 탭 이동은 아직 별도 acceptance가 필요

2026-07-23 구현/검증 기록:

- BE 공유 캘린더 도메인, 중앙 권한, D-3 reminder outbox, PushJob 권한 축소 방어 구현
- BE 전체 Gradle test 388개 중 385개 통과, 실패 0개; MySQL Testcontainers 3개는 로컬 Docker daemon 부재로 명시적 skip
- 일정 생성 응답의 `calendarId`, `scheduleType`, `calendarContentModeOverride` 누락을 수용 테스트에서 발견해 DTO 회귀 테스트와 함께 수정
- 캘린더 오너의 경로 알림 opt-out을 단건·100건 batch 정책에 반영하고, 타인의 개인 알림 설정은 멤버 권한 API에서 제거
- 소유권 이전 시 이전 오너의 pending 링크를 회수하고 캘린더 링크 수락·보관 잠금 순서를 통일
- 낙관적/비관적 잠금 충돌을 `409 / C003`으로 정규화하고 MySQL 수락·보관 경합 테스트 추가
- D-3 알림함 dedupe 뒤 물리 push 중복은 억제하되, provider 실패 이력이 있는 marker는 재시도하도록 검증
- FE 공유 캘린더 관리, 일정 폼 연결, 공유함/초대/푸시 이동 및 API 계약 구현
- FE Jest 131 suites, 885 tests와 TypeScript 검사 통과; ESLint 오류 0건, 기존 포함 warning 163건
- 운영 반영 SQL: `docs/schedule/migrations/2026-07-23-shared-calendars.sql`
- 격리 H2 API 수용 테스트 통과
  - 오너 `test@test.com`과 수신자 3명으로 공유 캘린더 생성
  - 이메일 `EDITOR`, 앱 ID `VIEWER`, 1회 링크 `VIEWER` 초대와 총 4명 멤버십 확인
  - 경로 일정과 `SCHEDULE_ONLY` 예외 일정 생성, 네 계정의 개인 이동 계획 저장
  - 오너 경로 수정 후 수신자 3명의 출발지/수단/소요 시간이 유지되는지 확인
  - 오너/`EDITOR` 전체 이동 계획 조회, `VIEWER` 본인 계획 전용 조회와 편집 거부 확인
- 신규 iPhone 17 Pro / iOS 26.5 시뮬레이터 수용 테스트 통과
  - 오너, `EDITOR`, `VIEWER`에서 동일 캘린더의 역할·4명 멤버·`일정 + 각자 경로` 표시 확인
  - 동일 일정 상세에서 `EDITOR`는 본인 대중교통 42분, `VIEWER`는 본인 자동차 35분으로 분리 표시 확인
- staging MySQL migration 실행, Docker 기반 동시성 실행, APNs/FCM 실기기 수신은 아직 완료 전

2026-07-24 최초 캐시 및 2026-07-27 durable revision 전환 기록:

- Redis는 범위별 월 payload와 15분 data TTL만 담당하고, FK 없는 `schedule_calendar_cache_revisions`가 재시작·eviction에도 유지되는 authority를 담당
- 일정/카테고리/캘린더 공유 및 초대 수락, 역할·설정·소유권·보관 변경의 영향 회원을 transaction 단위로 합쳐 동일 commit에서 durable revision 증가
- 운영은 old writer 전부 중단 후 migration/backfill/marker를 적용하는 atomic cutover이며 mixed-version rolling과 legacy v1 cache-on binary rollback 금지
- 공유 `EDITOR` 일정 수정 시 기존 오너의 카테고리 snapshot과 PushJob/개인 이동 계획 동기화 주체를 보존하도록 회귀 수정
- 전 사용자 공용 음력/공휴일 월 캐시를 별도 적용해 일정 공유 변경과 독립적으로 24시간 유지
- FE 최대 메타데이터 프리패치 범위와 BE 제한을 98일로 일치시키고 cold 5개 월을 2개 DB 범위로 묶어 적재
- BE 전체 413개 테스트 실패 0개, FE 메타데이터 계약 6개 테스트와 TypeScript 검사 통과
- 실제 Redis에서 첫 메타데이터 요청 `MISS/STORE`, 같은 범위와 다음 월 재조회 `HIT`, warm 회원·메타데이터 SQL 0건 확인

2026-12-09 공유 일정 수정과 출발 알림 검증 기록

- 운영 DB에는 일정 단독 고유 키와 일정·회원 복합 고유 키가 모두 남아 있었다. 이 상태에서는 같은 일정에 두 번째 회원의 출발 알림을 저장할 때 MySQL 1062가 발생한다. 기존 7월 SQL의 마지막 검증은 복합 키에서 열마다 한 행씩 반환하는 `information_schema.statistics`를 단순 집계하므로 1건 기준으로 판단할 수 없다.
- [보정 SQL](migrations/2026-12-09-member-push-job-uniqueness.sql)은 열 순서와 고유성까지 확인해 대체 키가 있을 때만 예전 키를 제거한다. 테이블 백업 후 한 세션에서 실행하고 마지막 결과 `member_push_key_ready = 1`을 확인한다. 0이면 인덱스 정의를 먼저 조사한다.
- 운영에서 백업을 검증하고 예전 키만 제거했다. 적용 전후 57건의 작업 ID와 일정·회원 연결이 일치했다. 앱 컨테이너는 유지했고 상태 검사 세 곳은 모두 HTTP 200이었다. 운영 사용자 일정에 시험 데이터를 쓰지 않았다.
- 로컬 MySQL의 `SchedulePushJobMemberKeyMySqlTest`에서 대체 키가 없을 때의 보호 동작, 두 키가 공존할 때의 실패, 보정 반복 실행, 다른 회원 저장과 동일 회원 중복 차단을 확인했다.

## Product Principles

- 링크는 접근 권한 자체가 아니라 권한을 받을 계정으로 이어지는 초대장이다.
- 로그인하지 않은 익명 사용자는 개인 일정 데이터에 접근하지 못한다.
- 공유 수락 이후에는 링크가 아니라 계정 기반 공유 row가 권한의 기준이 된다.
- 일정, 카테고리, 캘린더는 각각 독립적인 1급 공유 범위다.
- 카테고리는 분류 단위이면서 현재·향후 포함 일정을 공유하는 접근 경계다.
- 카테고리 직접 grant와 캘린더 멤버십이 겹치면 가장 강한 유효 권한을 적용한다.
- 카테고리 이동은 identity와 직접 grant 및 유효 링크를 보존하고, 캘린더 경유 audience만
  출발 범위에서 도착 범위로 바꾼다.
- 단일 일정과 공유 캘린더 모두 `일정만` 또는 `이동까지 함께`를 선택할 수 있다.
- `이동까지 함께`는 오너 경로 복사가 아니라 회원별 `myTravelPlan` 사용 권한을 의미한다.
- 별도 참석 여부를 묻지 않고, 활성 캘린더 멤버는 캘린더의 모든 일정을 공유받는다.
- 이동 공유된 경로 일정은 시작 72시간 전부터 개인 계획이 없을 때 `경로 미설정`으로 안내한다.
- 이메일 직접 공유는 보조 수단으로 남길 수 있지만, 기본 UX는 링크 공유와 앱 ID/핸들 기반 공유를 우선한다.

## Enhancement Roadmap

### 0. Shared Calendar Domain

- 설계 결정 및 잠금 순서 작성 완료: `docs/schedule/shared-calendar-design.md`
- `schedule_calendars`, `schedule_calendar_members` 도입 완료
- `schedules.calendar_id`, 일정 타입, 공유 콘텐츠 모드 도입 완료
- 직접 공유와 캘린더 멤버십을 합산하는 중앙 접근 정책 도입 완료
- 과거 category-to-calendar backfill의 중복 grant를 read-only inventory 후 명시적으로 조정
- 캘린더 소유권 이전, 탈퇴, 강퇴, 보관 상태 구현 완료
- D-3 경로 미설정 계산과 묶음 알림 outbox 구현 완료
- MySQL Testcontainers 멤버 추가, reminder marker, 링크 수락·보관 동시성 테스트 추가 완료; Docker 환경에서 실제 통과 확인 필요

### 1. Link UX and Deep Link

- 앱 scheme 딥링크와 초대 수락 화면 구현 완료
- Universal Link 설계 및 Associated Domains 구성
- 설치 전 사용자를 위한 fallback landing route 설계
- 수락 전 초대 링크 미리보기 API/화면 추가
  - 일정 제목, 날짜, 소유자 표시
  - 카테고리 공유인 경우 카테고리명과 공유 범위 표시
  - 로그인 전에는 민감한 위치/메모/경로 상세 숨김
- 이미 수락한 링크 재클릭 시 기존 공유 화면으로 이동
- 만료/회수/수락 완료 링크의 사용자 메시지 표준화

### 2. App ID or Handle Sharing

- 숫자 회원 ID 기반 정확 일치 직접 공유 구현 완료
- 이메일 정확 일치 직접 공유 구현 완료
- 이메일 대신 사람이 읽기 쉬운 앱 내부 식별자로 사용자 검색 고도화
  - 예: `@nolate_minsu`
  - 또는 랜덤 초대 코드: `NL-7KQ2-MA9P`
- 회원 프로필에 고유 handle 필드 추가
- handle 변경 정책, 예약어, 금칙어, 중복 검증 추가
- 공개 handle을 도입하면 내부 PK 기반 숫자 ID 노출을 단계적으로 제거
- 앱 ID 직접 공유와 링크 초대가 같은 share row 생성 로직을 재사용하도록 정리

### 3. Permission Model Hardening

- 신규 공유 선택지는 `VIEWER`, `EDITOR` 두 개로 고정한다.
- `VIEWER`
  - 일정/카테고리 조회만 가능
  - 본인 이동 계획 생성/수정 및 본인 상세 조회 가능
  - 다른 참가자는 이동 계획 설정 상태만 확인 가능
- `COMMENTER`
  - 기존 저장값/응답은 `VIEWER`로 표시하고 신규 grant는 만들지 않음
- `EDITOR`
  - 공유 카테고리에 일정 추가/수정/삭제 가능
  - 참가자별 저장 이동 계획 상세 읽기 가능
  - 다른 참가자의 이동 계획 수정은 불가
  - 공유 관리, 권한 변경, 리소스 이동은 불가
- `OWNER`
  - 공유 row로 직접 부여하지 않고 소유자 표현 또는 소유권 이전 플로우에서만 사용
- 수정, 삭제, 알림 설정, 멤버 초대 권한을 별도 정책 함수로 분리
- 카테고리 `EDITOR`가 만든 일정은 작성자 표시는 보존하되 카테고리 콘텐츠로 남기고,
  grant 해제 뒤 작성자에게 영구 owner 우회를 주지 않음

### 4. Invitation Lifecycle

- 만료 시각 기반 유효 상태 계산과 활성 목록 제외 구현 완료
- 동일 회원의 `ACCEPTED` token 재요청은 기존 grant/멤버십으로 idempotent 응답 구현 완료
- 캘린더 소유권 이전은 세 범위의 `PENDING`을 회수하고 `ACCEPTED` 초대 owner를 이전해
  재요청 유효성을 보존
- 초대 링크 회수 API 추가
- 초대 재발급 API 추가
- 만료된 초대의 DB 상태를 `EXPIRED`로 영속화하는 배치 추가
- 초대 목록에서 `PENDING`, `ACCEPTED`, `EXPIRED`, `REVOKED` 필터 지원
- 다중 수락 링크의 수락자 목록 조회

### 5. Security and Abuse Prevention

- 초대 생성 rate limit
- 초대 수락 rate limit
- 너무 짧거나 비정상 토큰 요청에 대한 로그/차단
- token hash에 server-side pepper 적용 검토
- 공유 링크 생성/수락/회수 감사 로그 추가
- 의심스러운 다중 수락 실패 관측 지표 추가
- 카테고리 공유 시 새로 생성되는 일정이 자동 공유된다는 안내와 서버 정책 검증

### 6. Notifications

- 앱 ID/이메일 직접 공유 수신 push 구현 완료
- 일정 공유 push의 일정 상세 deep link 구현 완료
- 카테고리 공유 push의 통합 공유함 deep link 구현 완료
- push payload 및 공급자 실패 격리 단위 테스트 완료
- TestFlight/실기기에서 foreground, background, terminated 수신 및 탭 이동 검증
- push 공급자 장애 시 재전송 가능한 outbox/worker 도입
- 링크 초대 생성은 대상 회원이 없으므로 push 대신 OS share sheet 유지
- 초대 수락 시 소유자에게 알림
- 공유 일정 변경 시 공유 대상에게 알림할지 정책화
- 공유받은 일정의 출발 알림 개인별 설정/PushJob 분리 구현 완료
- 캘린더/직접 공유 범위 축소 시 개인 PushJob 정리 및 worker 최종 권한 방어 구현 완료
- D-3 경로 미설정 앱 알림 저장, 회원별 push 묶음, 실패 재시도 구현 완료
- 공유 카테고리 일정의 알림 기본값 정책 설계

### 7. Frontend Integration

- 일정 상세 화면 공유 버튼 구현 완료
- 카테고리 관리 화면 공유 버튼 구현 완료
- 직접 공유/링크 초대 segmented share sheet 구현 완료
- 앱 ID/이메일 입력 검증 및 직접 공유 API 연동 완료
- 링크 복사/share sheet 연동 완료
- 초대 수락 화면 구현 완료
- 통합 받은 공유/내가 공유/활성 링크 화면 구현 완료
- 공유 알림 배지와 공유받은 일정 표시 구현 완료
- 공유받은 일정 읽기 전용 상세 상태 구현 완료
- 참가자별 출발 상태와 출발 액션 구현 완료
- 참가자별 개인 이동 계획 생성/수정과 오너/`EDITOR` 조회 UI 구현 완료
- 공유 캘린더 관리와 일정 생성/수정 저장 위치 선택 구현 완료
- 공유 캘린더 멤버 목록, 권한 변경, 공유 해제, 소유권 이전 UI 구현 완료
- 링크 만료/회수/이미 수락 상태 UX

### 8. Data Migration and Backfill

- 기존 일정의 `schedules.category_id` backfill
- `schedule_category_snapshots.category_id`가 숫자가 아닌 값인 경우 처리 정책
- 운영 DB에 공유 테이블 추가 migration 작성
- 개인 이동 계획 테이블 및 PushJob 복합 유일키 운영 migration 작성 완료
- 공유 캘린더/멤버십/일정 공유 범위/D-3 outbox 운영 migration 작성 완료
- 과거 legacy 카테고리 공유를 캘린더 멤버십으로 복제한 SQL은 현재 정책과 충돌하므로 재실행
  금지 및 generated calendar 분류 필요
- `category-sharing-reconciliation-runbook.md`의 중복 grant, pending token, scope mismatch,
  author/owner inventory를 staging과 production snapshot에서 실행
- staging에서 `2026-07-19-member-travel-plans.sql` 실행, index/외래키/rollback 절차 검증
- `schema.sql`와 실제 migration 도구의 책임 분리 검토

### 9. Testing and CI

- 공유 API controller test 추가
- invitation controller test 추가
- 권한별 수정/삭제 차단 테스트 추가
- 카테고리 공유 후 새 일정 생성 시 자동 노출 테스트 추가
- 다중 수락 링크 동시성 테스트 추가
- 참가자별 출발 완료 DB 동시성 통합 테스트 추가
- 참가자별 개인 이동 계획 동시 최초 저장 통합 테스트 완료
- 캘린더 멤버십, 소유권, 초대 수락, D-3 marker H2 동시성 테스트 완료
- MySQL 8 Testcontainers 조건부 동시성 suite 추가 완료
- 오너/공유 대상/권한별 일정 수정·삭제 API 통합 테스트 추가
- 로컬 `SpringBootTest`가 MySQL env에 의존하지 않도록 test profile 정리
- CI에서 공유 관련 단위/통합 테스트 고정 실행

### 10. Observability

- invitation created/accepted/expired/revoked metric
- share created/reactivated/revoked metric
- token accept failure reason metric
- 공유 일정 조회 쿼리 latency 추적
- 공유 카테고리 일정 수가 많을 때 쿼리 성능 측정
- 공유 변경 cache invalidation 수와 일정 cache hit/miss/fallback/p95 latency 추적

## Open Decisions

- 링크 기본 만료 기간: 현재 기본 7일, 최대 30일
- 기본 링크 수락 횟수: 현재 1회
- 다중 수락 링크를 일반 사용자에게 노출할지 여부
- `EDITOR`에게 참가자 이동 계획의 출발지까지 공개할지, 시간/상태 요약만 공개할지
- 저장 경로 공유와 별개로 실시간 현재 위치를 공유할지 여부와 명시적 동의/만료 정책
- 공유 해제 후 개인 이동 계획 보관 기간과 재공유 시 복원 정책
- 앱 ID/handle 공개 범위와 변경 가능 횟수

## Recommended Next Work

1. Docker 환경에서 MySQL Testcontainers 3개 동시성 테스트 실제 통과 확인
2. staging/production snapshot에서 `category-sharing-reconciliation-runbook.md`를 실행해 기존 backfill을
   분류하고, 승인된 새 reconciliation migration만 적용·검증
3. TestFlight 실기기에서 캘린더 공유와 D-3 push의 foreground/background/terminated 수신 및 탭 이동 검증
4. 직접 초대·링크 수락·역할 변경·일정/개인 경로 분리를 반복 실행하는 모바일 E2E suite 구성
5. 일정·카테고리·캘린더 공유의 `VIEWER`/`EDITOR` 계약과 카테고리 이동 audience를 두 계정
   E2E로 검증
6. 캘린더 일정 100/1,000개, 멤버 10/100명 조합의 조회·D-3 scan query 성능 측정
7. 공개 `@handle`, 회원 검색 API, 친구/최근 공유 대상 모델 설계
