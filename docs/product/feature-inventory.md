# 전체 기능 현황과 검토 범위

2026-12-08 · 2차 개발 전 코드 경로와 기존 문서 대조. 운영·스토어·실기기 재검증은 수행하지 않았다.

## 상태를 읽는 방법

‘구현 근거 있음’은 파일과 기존 검증 기록이 있다는 뜻이다. 현재 운영에서 제공 중이거나 모든 플랫폼이 동등하게 완료됐다는 뜻이 아니다. 세부 체크 상태가 오래된 문서는 참고로만 사용한다. 진행 중인 미커밋 FE 변경도 릴리스 완료에 포함하지 않는다.

## 기능별 현황

| 기능 | 현재 확인한 기반 | 남은 확인 또는 확장 후보 | 근거 |
| --- | --- | --- | --- |
| 일반·종일 일정 / 카테고리 / 캘린더 | 일정·카테고리·캘린더 API와 앱 편집 흐름 | 진행 중인 시간 편집 변경 반영 범위, 여러 날짜·오프라인 수정 회귀 | [일정 API](../../src/main/kotlin/com/noLate/schedule/controller/ScheduleController.kt), [앱 입력 기준](../../../NoLate_FE/docs/schedule-input-design.md) |
| 월간·일간·검색·일정 표시 | 앱 캘린더·검색·목록과 날짜별 화면 기록 | 실제 대량 일정·기기별 접근성·표시 성능 검증 | [앱 문서](../../../NoLate_FE/docs/README.md), [화면 변경 기록](../../../NoLate_FE/docs/design-changelog.md) |
| 출발시각 / 도착 여유 / 외부 지도 | TMAP 최초 계산·출발 전 제한 재조회·외부 지도 연결 정책 | 배포 이미지/DB/앱 버전 일치, 실기기 수신과 재예약, 실제 공급자 비용 확인 | [제품 기준](../schedule/departure-eta-goal.md), [TMAP 경계](../schedule/tmap-data-boundary.md) |
| 푸시 / 기기 출발 알람 / 다시 알림 | 발송·수신 결과·기기 예약 API와 구현 기록 | 권한·무음·재부팅·기기 변경·로그아웃·중복 수신을 최신 빌드에서 검증 | [전달·호환 정책](../schedule/PUSH_NOTIFICATION_STATUS.md), [예약 확인 API](../../src/main/kotlin/com/noLate/notification/controller/DepartureAlarmScheduleReceiptController.kt) |
| 경로 없는 일정의 일반 알림 | 미구현. 경로 없는 일정에만 단말 로컬 예약을 제공하는 설계 진행 | 출발 알림과 상호 배타 조건, 개인 설정·동기화·권한·예약 실패·실기기 오프라인 전달 검증 필요 | [설계 초안](../schedule/route-free-start-reminder-design.md) |
| 일정·캘린더 공유 / 참여자 | 공유 API, 권한 정책, 신고·차단 API, 참여자 출발 흐름 | 여러 계정·권한 변경·재공유의 실제 기기 검증; 협업 확장은 별도 후보 | [공유 정책](../schedule/schedule-sharing-policy-v1.md), [공유 API](../../src/main/kotlin/com/noLate/schedule/controller/ScheduleShareController.kt) |
| 텍스트·공유·음성·사진 빠른 입력 | 규칙 우선 → 필요한 항목만 AI → 근거 검증; 장소 없음·정정·예약 양식 지원 | 실제 STT/OCR 실패 문장, 여러 일정·변경/취소 의도, 모델별 평가 | [필드 계약](../schedule/parsing-field-evidence.md), [실제 AI 검증](../schedule/qa/2026-12-07-reservation-ai.md) |
| 기기·외부 캘린더 선택 가져오기 | 앱에서 원본 후보 조회·선택·등록하는 기반 | 서버가 앱 종료 중 원본 변경/취소를 계속 반영하는 기능과 구분 | [기기 가져오기](../onboarding/calendar-curation-onboarding-roadmap.md), [자동 동기화 검토](../schedule/calendar-sync-phase-2.md) |
| 승차권 정보 가져오기 | iOS 이미지/PDF/텍스트에서 운행 정보 추출·예매처 연결 기록 | 원본·공식 링크 보관, 실제 유효성, 출발 알림 연결은 2차 검토 | [승차권 계획](../schedule/ticket-wallet-phase-2.md), [기존 실험](../schedule/intercity-routing-and-ticket-roadmap.md) |
| 홈·잠금 화면 위젯 / 빠른 일정 진입 | iOS 위젯 소스와 기존 화면 기록 | 위젯 데이터 갱신·앱 재진입·잠금 상태를 최신 실기기 빌드에서 확인; 과거 이동 중 Live Activity와 구분 | [위젯 소스](../../../NoLate_FE/ios/NoLateWidget/NoLateWidget.swift), [화면 변경 기록](../../../NoLate_FE/docs/design-changelog.md) |
| 즐겨찾기 장소 / 최근 장소 | 장소 관리와 일정 입력 연결 기반 | 개인 별칭, 출발지 문맥 보조, 잘못된 자동 추정 방지 | [즐겨찾기 API](../../src/main/kotlin/com/noLate/favorite/controller/FavoritePlaceController.kt), [입력 정책](../schedule/parsing-field-evidence.md) |
| 계정 / SNS 로그인 / 프로필 / 탈퇴 | 회원·인증·계정 정리 코드와 운영·검수 문서 | 제공자 동의/해제와 최신 스토어 설정·실기기 경로 확인 | [계정 문서](../member/member-auth-profile-roadmap.md), [Apple 토큰 운영](../member/apple-token-lifecycle-runbook.md), [앱 검수 안내](../../../NoLate_FE/README.md) |
| 구독·광고 | FREE/PREMIUM 정책 코드와 광고 제어, 출시 요금제 문서 | 결제·영수증 검증·복원·갱신의 완료 근거는 별도 확인; 출시 정책과 과거 손익 가정을 구분 | [현재 정책 문서](../subscription/subscription-policy-roadmap.md), [현재 응답 코드](../../src/main/kotlin/com/noLate/subscription/application/SubscriptionPolicyService.kt) |
| 회원 문의 / 신고 처리 / 관리자 | 관리자 조회·문의·API 집계와 건별 호출 기록 | 운영 권한·보존/삭제·오류 대응·실사용 지표 정착 | [운영 문서](../operations/admin.md), [문의 코드](../../src/main/kotlin/com/noLate/admin/Inquiries.kt) |
| 성능 / 캐시 / 배포·관측 | 캘린더 캐시·health·공급자 호출 관측과 품질 기록 | 실제 비용/지연/실패 비율, 앱-서버 호환 배포와 장애 복구 확인 | [health 계약](../release/deployment-health-probes.md), [품질·운영 참고](../quality/quality-ops-developer-tools-roadmap.md) |
| 반복 일정 / 여러 시간대 | 일정 시각과 외부 원본 연결 기반은 있으나 독립 완성도를 이 정리에서 판정하지 않음 | 개별 회차 변경/취소·일광절약·종일 경계의 명세와 검증 | [자동 동기화의 반복·변경 범위](../schedule/calendar-sync-phase-2.md) |
| 모바일·데스크톱 회의·업무 조율 | 2026-12-08 제품 범위 결정으로 핵심 8개 기능 선정 | 데스크톱 제공 방식 결정, 공통 기능 구현과 기기 간 검증 필요 | [핵심 범위와 완료 기준](../schedule/meeting-calendar-phase-2.md) |
| 앱 내부 길안내 / 이동 중 추적 | 과거 코드·연구·현장 관측 기록 보존 | 현재 개발 종료 범위. 2차에 자동 재포함하지 않음 | [현행 목표](../schedule/departure-eta-goal.md), [보관 안내](../archive/README.md) |

## 지금 단정하지 않은 것

- App Store/Play 실제 심사·출시 상태, 현재 운영 서버·DB·활성 키, 제공자 청구량
- 최신 미커밋 화면의 실기기·접근성·Android 동등 기능 완료 여부
- 과거 테스트 횟수가 최신 코드에도 그대로 성립하는지 여부
- 문서에 적힌 모든 아이디어가 이번 2차 개발로 승인됐다는 해석

다음 선정은 [2차 개발 후보 비교](phase-2-candidates.md)에서 진행한다.
