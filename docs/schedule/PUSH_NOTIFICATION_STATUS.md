# Schedule Push Notification Status

2026년 12월 7일 · [제품 목표와 시각 예시](departure-eta-goal.md) · [구현 가이드](schedule-push-implementation-guide.md)

## 현행 전송 규칙

- 미래 일정의 출발 알림을 켜면 개인별 작업을 만든다. 일정을 삭제하거나 알림을 끄거나 출발을 기록하면 남은 예약을 취소한다.
- 등록 시 TMAP을 1회 조회한다. 대중교통은 15분 전 1회, Plus 자차는 60·30·10분 전 최대 3회, 무료 자차는 0회 재조회한다. 조회 결과는 상태 API와 예약에 반영하며 별도 준비 푸시를 보내지 않는다.
- 두 모드 모두 출발 5분 전에는 `SCHEDULE_DEPARTURE_REMINDER`와 `ADVANCE_NOTICE`, `departNow=false`로 지도 확인 푸시를 한 번 보낸다. 출발 완료와 미루기 액션을 표시하지 않는다. 지도 확인이 실패해도 출발 알림은 남긴다.
- 출발 시각에는 `DEPART_NOW`와 `departNow=true`를 사용한다. `STANDARD`는 푸시로, `ALARM`은 기기의 출발 알람으로 전달한다. 예약 성공을 확인한 기기에는 같은 푸시를 중복 전송하지 않는다. 출발 후에는 사용자가 직접 미룬 경우만 다시 알린다.

## 업데이트 순서

1. FE는 v2의 출발 단독 예약과 기존 네 건 전체를 읽는다. 마지막 출발 알람(M0)만 유지하고 동기화할 때 이전 M15·M10·M5와 구형 단일 ID를 취소한다. M5도 기기 알람으로 예약하면 서버의 지도 확인 푸시와 겹친다.
2. 이전 앱은 v2의 네 건 전체를 요구한다. 새 앱을 먼저 배포하고 기존 기기가 동기화된 뒤 BE를 전환한다. 이전 앱이거나 동기화가 끝나지 않은 기기에는 과거 예약이 남을 수 있다. 구형 알람의 전달 영수증은 계속 수신한다.
3. 새 서버를 시작하기 전에 [교통 재조회 단계 열](migrations/2026-12-07-departure-refresh.sql)과 [관리자·문의·API 기록 테이블](../operations/admin.md)의 적용 여부를 확인하고 누락된 항목을 추가한다. Docker 이미지 빌드만으로는 DB와 실행 중인 서버가 바뀌지 않는다.
4. 새 서버의 `DepartureAlarmPlanFactory`는 M0만 만든다. 알람 예약 형식 변경에는 별도 DB 변경이 필요 없다. 준비 알림 시작과 반복 간격의 기존 환경변수는 사용하지 않는다.

## 2026년 12월 7일 로컬 검증

- `DepartureAlarmOnlyIntegrationTest`에서 일주일 뒤 일정과 메모 변경, 도착 여유 10분, 동작역에서 신림역까지의 교통 재조회와 출발시각 갱신을 확인했다. 모의 응답을 사용했고 등록부터 출발까지 대중교통은 두 요금제 모두 총 2회, 자차는 무료 1회와 Plus 4회였다.
- `SchedulePushJobDeliveryIntegrationTest`에서 두 알림 방식의 5분 전 푸시, 중복 실행, 출발 알림, 기기 토큰이 없는 상태에서 출발 직전 새로 등록한 경우를 검증했다. `FirebaseDepartureAlarmPayloadTest`에서 지도 확인 푸시의 지도 연결 정보가 유지되고 출발 완료 액션이 없는지 확인했다.
- BE는 외부 연동과 MySQL 테스트를 제외한 실행에서 3,342건 통과, 6건 건너뜀이다. FE는 Jest 4,374건과 TypeScript 검사를 통과했다. Android SDK가 없어 Android 앱 빌드는 검증하지 못했다. Android 알림 처리 소스는 별도 JVM에서 Android API·AndroidX 라이브러리와 테스트용 리소스 ID로 컴파일해 정책 테스트 12건을 통과했다.
- iOS 시뮬레이터에서 화면 컴포넌트와 예시 데이터를 확인했다. 운영 배포, 실제 교통 API 요청, 실제 FCM·APNs 수신과 실기기 알람은 이번 검증 범위에서 제외했다.

## 이전 버전 검증 기록 · 2026년 6월 26일

자동 테스트 기준:

- 미래 일정 + 알림 ON일 때 PushJob 생성/갱신
- 과거 일정 또는 알림 OFF일 때 PushJob 미생성
- 일정 수정/삭제/출발 완료 시 PushJob 재등록 또는 취소
- ETA 재조회와 routeJson 선택 경로 ETA fallback
- ETA 증가, 감소, 동일 시 정책 분기
- 출발 준비, 교통 변화, 지금 출발 payload 생성
- 최종 push 실패 재시도와 FAILED 처리
- `PROCESSING` timeout 복구
- 여러 회원의 일정과 payload 격리
- 토큰 없음, 무효 토큰, 성공/실패 발송 이력 기록
- APNs `schedule_depart_now` category 설정
- FE `depart-now` API wrapper와 payload route 생성 규칙

런타임 검증 기준:

- 실제 one-minute scheduler가 due job을 처리했다.
- ETA-only job은 푸시 없이 ETA와 다음 체크 시각을 갱신했다.
- Android emulator에서 실제 FCM 일정 push 3종을 수신했다.
- TestFlight build 24 업로드와 production APS entitlement를 확인했다.
- Delivery UUID: `0d9b768b-cf18-4869-afad-b7e8f2729603`
- build status: `VALID`, `APP_STORE_ELIGIBLE`

## Remaining Acceptance

1. 운영 BE에 최신 `depart-now` API 포함 commit이 배포됐는지 확인한다.
2. iPhone TestFlight 최신 빌드에서 로그인 후 FCM/APNs token 재등록을 확인한다.
3. iPhone 실기기에서 5분 전 지도 확인과 출발 시각 알림을 확인한다.
4. background 상태에서 알림 터치가 정확한 일정 상세로 이동하는지 확인한다.
5. terminated 상태에서 알림 터치가 정확한 일정 상세로 이동하는지 확인한다.
6. `departNow=true` 출발 완료 액션이 운영 BE API까지 성공하는지 확인한다.
7. 출발 완료 액션 후 `notificationEnabled=false`와 PushJob 취소가 DB에 반영되는지 확인한다.
8. 동일 사용자의 여러 기기와 같은 기기 계정 전환 상황에서 토큰 소유권을 확인한다.
9. 실제 TMAP 재조회로 예상 출발이 바뀌면 준비 알림 없이 새 시각에 지도 확인과 출발 알림이 오는지 확인한다.
10. 서버 다중 인스턴스, 재시도, DB 반영 실패 상황에서 중복 발송 위험을 검증한다.

## Main Code

Backend:

- `src/main/kotlin/com/noLate/schedule/application/useCase/ScheduleUseCase.kt`
- `src/main/kotlin/com/noLate/schedule/application/service/SchedulePushJobService.kt`
- `src/main/kotlin/com/noLate/schedule/application/service/SchedulePushJobWorker.kt`
- `src/main/kotlin/com/noLate/schedule/application/service/policy/DepartureReminderPolicy.kt`
- `src/main/kotlin/com/noLate/schedule/application/service/policy/PeriodicPushPolicy.kt`
- `src/main/kotlin/com/noLate/schedule/application/service/policy/TrafficChangePolicy.kt`
- `src/main/kotlin/com/noLate/notification/application/useCase/NotificationUseCase.kt`
- `src/main/kotlin/com/noLate/notification/application/service/PushSendHistoryService.kt`

Frontend:

- `NoLate_FE/src/modules/notification/foregroundPush.ts`
- `NoLate_FE/src/modules/notification/pushNavigation.ts`
- `NoLate_FE/src/modules/notification/pushRegistration.ts`
- `NoLate_FE/src/api/schedule.ts`
- `NoLate_FE/app/_layout.tsx`

## Verification Commands

BE selected tests:

```powershell
cd D:\DevSpace\application\no-late\NoLate_BE
.\gradlew.bat --no-daemon test `
  --tests "com.noLate.schedule.application.service.SchedulePushJobWorkerTest" `
  --tests "com.noLate.notification.application.NotificationUseCaseUnitTest" `
  --tests "com.noLate.notification.application.NotificationTokenServiceIntegrationTest" `
  --tests "com.noLate.schedule.infrastructure.SchedulePushJobRepositoryIntegrationTest"
```

FE selected tests:

```powershell
cd D:\DevSpace\application\no-late\NoLate_FE
npm test -- --runInBand
npx tsc --noEmit
```

## Time Zone Warning

MySQL `DATETIME`에 `Instant` 값을 직접 넣을 때는 `UTC_TIMESTAMP()`를 사용한다. KST session에서 `NOW()`를 사용하면 runtime 해석이 9시간 밀릴 수 있다.
