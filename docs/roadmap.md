# NoLate Project Roadmap


Last verified: 2026-07-24 KST (Push-driven share and notification badges)

Last verified: 2026-07-24 KST (Redis calendar query cache and metadata cache)


이 문서는 NoLate 문서의 상위 인덱스다. 세부 구현, 검증 절차, 테스트 목록은 분야별 문서에서 관리하고, 이 파일에는 현재 제품 상태와 우선순위만 둔다.

## Current Focus

MVP 1차 목표는 **일정 기반 출발 알림 엔진의 신뢰성 검증**이다.

**2차 개발로 분리한 항목** · 2026년 12월 7일 결정에 따라 [승차권 보관함과 출발 알림 연결](schedule/ticket-wallet-phase-2.md)은 1차 출시 조건에서 제외한다. 기차와 시외·고속버스를 우선하고 항공권은 그다음에 검토한다. 기존 승차권 정보 가져오기는 유지한다.

[외부 캘린더 자동 동기화와 출발 알림](schedule/calendar-sync-phase-2.md)도 2차 개발로 분리한다. Google Calendar를 먼저 연결해 앱 종료 중에도 서버가 일정 추가·변경·취소를 반영하도록 한다.

사용자가 일정, 목적지, 도착 시간을 등록하면 NoLate가 경로와 ETA를 기준으로 추천 출발 시각을 계산하고, 교통 상황이나 일정 정보가 바뀌어도 올바른 사용자와 기기에만 출발 알림을 보내야 한다.

MVP 1차 완료 조건:

- 실제 일정 기반 push 3종을 실기기에서 수신한다.
- 알림 터치가 정확한 일정 상세로 이동한다.
- `departNow=true` 출발 완료 액션이 운영 BE까지 성공하고 PushJob을 취소한다.
- 일정 변경, 교통 변경, 기기 변경 상황에서 중복 발송이나 잘못된 사용자 발송이 없다.

병행 트랙인 일정 공유는 BE/FE 기능 연결과 시뮬레이터 시나리오 검증까지 완료했다. 운영 반영 전에는 DB migration, 권한별 쓰기 차단, 실기기 공유 push, 공개 handle/친구 검색을 순서대로 마무리한다.


FE 메인 캘린더의 공유함·알림 배지는 2026-07-24부터 45초 polling 대신 push 수신 이벤트로 갱신한다. 화면 최초 진입과 앱 foreground 복귀 시 서버 동기화를 보완하고, 실제 APNs/FCM 수신 시 두 배지가 즉시 갱신되는지는 TestFlight에서 최종 검증한다.
월 이동 조회 성능 개선도 완료했다. FK 없는 DB durable revision과 `owned/shared` 범위별·월 단위 Redis payload 캐시, 전 사용자 공용 음력/공휴일 월 캐시를 적용했다. 일정 생성·수정·삭제와 일정/카테고리/캘린더 공유 변경은 같은 transaction의 terminal `BEFORE_COMMIT`에서 합친 영향 회원 revision을 원자적으로 올린다. 실제 Redis 검증에서 warm metadata 조회는 회원·달력 SQL 없이 반환됐다.

App Store와 Google Play 동시 출시 준비는 별도 릴리스 트랙으로 관리한다. 제출 전 P0는 영구 앱 ID와 서명 산출물 확정, Apple 탈퇴 토큰 철회, Play 외부 탈퇴 웹 경로, 일정 공유 UGC 신고·차단 방향, Google Calendar OAuth 검증, 개인정보 선언 일치다.

## Area Index

| Area | Source Of Truth | Status | Next Focus |
| --- | --- | --- | --- |
| Store Release | [`release/store-release-roadmap.md`](release/store-release-roadmap.md) | 소스·빌드·스토어 콘솔 영향 항목과 release gate 정리 | 영구 앱 ID, 서명 AAB/Archive, 탈퇴·UGC 정책 구현 |
| Schedule / Push | [`schedule/PUSH_NOTIFICATION_STATUS.md`](schedule/PUSH_NOTIFICATION_STATUS.md) | 코드와 자동 테스트 기준 4단계 완료, 5단계 acceptance 진행 중 | iPhone TestFlight, 운영 BE, 중복 발송 방지 |
| Schedule / Push Implementation | [`schedule/schedule-push-implementation-guide.md`](schedule/schedule-push-implementation-guide.md) | 구현/검증 가이드 | 최신 남은 작업과 실행 절차 유지 |
| Push Scenario Runner | [`schedule/push-scenario-runner.md`](schedule/push-scenario-runner.md) | 수동 E2E 도구 완료 | 실제 일정 기반 Runner 결과 기록 |
| Quick Schedule | [`schedule/quick-schedule-creation-roadmap.md`](schedule/quick-schedule-creation-roadmap.md) | 자연어 일정 생성 기반 완료, 확장 설계 진행 | 입력 채널 확장, OCR/share |
| 승차권 보관함 | [2차 개발 계획](schedule/ticket-wallet-phase-2.md) | 2차 개발 예정 · 구현 보류 | 기차와 시외·고속버스의 공식 승차권 연결과 원본 보관 검증 |
| 데스크톱 회의·업무 일정 | [2차 개발 검토안](schedule/meeting-calendar-phase-2.md) | Outlook·Google 캘린더·Notion Calendar 기능 비교 | 회의 자동 등록·변경·취소, 화상회의 입장, 이동 시간을 고려한 업무 조정 |
| 외부 캘린더 자동 동기화 | [2차 개발 계획](schedule/calendar-sync-phase-2.md) | 선택 가져오기 구현 · 자동 동기화 계획 | Google 서버 연동, 변경 감지와 누락 복구, 출발 알림 재설정 |
| Calendar Query Cache | [`quality/quality-ops-developer-tools-roadmap.md`](quality/quality-ops-developer-tools-roadmap.md) | 일정/공유 변경 revision 캐시와 공용 메타데이터 월 캐시 구현·실 Redis 검증 완료 | 운영 hit ratio/p95, 다중 BE 인스턴스 single-flight |
| Schedule Sharing | [`schedule/schedule-sharing-roadmap.md`](schedule/schedule-sharing-roadmap.md) | 앱 ID/이메일·링크 공유, 통합 공유함, 참가자별 이동/출발 상태, 첫 출발 자동 push, 오너 지정 push 구현 | 운영 migration, 권한 집행, 실기기 push, handle/친구 검색 |
| Notification / FCM / App Push | [`notification/notification-fcm-app-push-roadmap.md`](notification/notification-fcm-app-push-roadmap.md) | 기존 일정 알림과 공유 참가자 출발/지정 알림 payload, 상세 이동, 발송 이력, push 기반 공유함·알림 배지 갱신 구현 | 실기기 수신·클릭·액션과 무 polling 배지 갱신 검증 |
| FE App / Route UX | [`frontend/fe-app-route-ux-roadmap.md`](frontend/fe-app-route-ux-roadmap.md) | 로그인, 일정, 경로, 알림 UX 기반 완료 | 실기기 UX 검증, 오류/빈 상태 정리 |
| MVP Acceptance | [`quality/mvp-acceptance-checklist.md`](quality/mvp-acceptance-checklist.md) | 남은 BE/FE 검증 항목 정리 | 체크리스트 실행 결과 기록 |
| Quality / Ops | [`quality/quality-ops-developer-tools-roadmap.md`](quality/quality-ops-developer-tools-roadmap.md) | BE/FE 테스트 일부, TestFlight 업로드 경로 확인 | CI, 환경변수, 관측성, 운영 배포 절차 |
| Member / Auth / Profile | [`member/member-auth-profile-roadmap.md`](member/member-auth-profile-roadmap.md) | 회원가입, 로그인, refresh, 프로필, 비밀번호, 탈퇴 완료 | 이메일 인증, 비밀번호 재설정, SNS 토큰 검증 |
| Onboarding / Calendar Curation | [`onboarding/calendar-curation-onboarding-roadmap.md`](onboarding/calendar-curation-onboarding-roadmap.md) | device calendar import 1차 구현 | 온보딩 상태 영구 저장, 외부 event link |
| Subscription / Policy | [개인 구독 출시 정책과 월 손익](subscription/subscription-policy-roadmap.md) | Free와 월 2,900원 Plus. 자차 추가 조회는 Plus만 허용하고 대중교통은 공통으로 1회 확인 | [TMAP 등록 및 재조회 검증](schedule/tmap-data-boundary.md), 실제 비용 확인, 결제·복원과 광고 정책 반영 |
| External Calendar | [`integrations/external-calendar-integration-roadmap.md`](integrations/external-calendar-integration-roadmap.md) | 로드맵 정의 | Google/Apple import MVP 설계 |

## Current Phase

전체 진행은 **4단계 완료, 5단계 진행 중**이다.

1. PushJob 생성/취소 안정화: 완료
2. ETA fallback, PROCESSING 복구, 재시도 안정화: 완료
3. 실제 FCM 발송과 발송 이력 관리: 완료
4. FE payload 라우팅, 상세 이동 규칙, `depart-now` 액션: 완료
5. 실기기 acceptance와 운영 안정화: 진행 중

## Recommended Work Order

1. 운영 BE에 `POST /api/schedules/{scheduleId}/depart-now` 포함 최신 commit 배포 확인
2. iPhone TestFlight 최신 빌드에서 token 재등록 확인
3. 실제 일정 기반 push 3종 수신 확인
4. background/terminated 상태 알림 터치 상세 이동 확인
5. `departNow=true` 알림 액션 후 PushJob 취소 확인
6. 서버 다중 인스턴스 또는 재시도 상황의 중복 발송 방지 검증
7. 실제 Tmap ETA 변화 시나리오 검증
8. CI에 BE test, FE test, FE typecheck 추가
9. 공유 참가자 첫 출발 자동 push와 오너 지정 출발 확인 push를 실기기 2대에서 수신·클릭 검증
10. 포그라운드 push 직후 공유함·알림 배지가 갱신되고 유휴 상태에서 45초 반복 요청이 발생하지 않는지 TestFlight에서 확인
11. 후속 외부 연동: 서울 지하철 실시간 도착 인증키는 2026-08-04 로컬 비밀 설정에 연결했고,
    강남역 실서버 조회에서 `INFO-000`과 도착정보 5건을 확인했다. 별도의
    `서울특별시_정류소정보조회 서비스` 개발키도 로컬 비밀 설정에 연결했으며 Encoding/Decoding
    키를 모두 정확히 한 번 인코딩하도록 버스 클라이언트를 보강했다.
    다만 실서버는 현재 `SERVICE KEY IS NOT REGISTERED`(headerCd 7)를 반환하므로 공공데이터포털
    활용 승인 전파를 확인한 뒤 서울 버스 실시간 도착정보를 활성화한다. 운영 완료 조건은
    비밀 저장소를 통한 `SEOUL_BUS_API_KEY` 주입, 신뢰된 HTTPS egress 경계,
    `getStationByName -> getStationByUid` 실서버 성공, provider `mkTm` freshness 검증,
    첫 승차 대기시간을 별도로 표시할 경우 실제 승차 관측과 비교하는 E2E 검증이다.
    새 출발 알림에는 TMAP의 이동시간을 사용한다. 서울 도착정보 없이
    `schedule.push.enabled=true` 운영 배포를 허용하도록 readiness guard를 우회하지 않는다.

## Verification Commands

자세한 검증 명령과 운영 체크리스트는 [`quality/quality-ops-developer-tools-roadmap.md`](quality/quality-ops-developer-tools-roadmap.md)에서 관리한다.

BE:

```powershell
cd D:\DevSpace\application\no-late\NoLate_BE
.\gradlew.bat --no-daemon test
```

FE:

```powershell
cd D:\DevSpace\application\no-late\NoLate_FE
npm test -- --runInBand
npx tsc --noEmit
```
