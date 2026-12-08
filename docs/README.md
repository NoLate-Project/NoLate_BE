# NoLate 문서 안내

2026-12-08 정리 · 이 문서는 진입점이며 제품 상태 자체는 아래 분야별 기준 문서와 실행 증거를 따른다.

## 현재 개발에 사용할 문서

| 목적 | 기준 문서 | 읽는 범위 |
| --- | --- | --- |
| 전체 방향 | [현재 로드맵](roadmap.md) | 현재 제품과 2차 후보의 경계 |
| 전체 기능 검토 | [기능 현황](product/feature-inventory.md) | 기존 구현·근거·미검증 범위 |
| 다음 개발 선정 | [2차 후보 비교](product/phase-2-candidates.md) | 우선순위 제안, 의존성, 수락 기준 |
| 출발 알림 | [제품 목표](schedule/departure-eta-goal.md) · [TMAP 경계](schedule/tmap-data-boundary.md) | 계산·재조회·외부 지도 정책 |
| 푸시·기기 알람 | [전달 상태](schedule/PUSH_NOTIFICATION_STATUS.md) | 기기 동기화·구버전 처리·날짜별 검증 |
| 빠른 입력 | [필드 근거 계약](schedule/parsing-field-evidence.md) · [실제 AI 검증](schedule/qa/2026-12-07-reservation-ai.md) | 규칙 우선, 선택 장소, 날짜·시간 정정, 예약 양식 |
| 일정 공유 | [공유 정책](schedule/schedule-sharing-policy-v1.md) · [공유 구조](schedule/shared-calendar-design.md) | 권한·참가자·캘린더 공유 |
| 앱 화면 | [FE 문서 안내](../../NoLate_FE/docs/README.md) | 현재 화면 기준과 과거 검증 기록 구분 |
| 구독·광고 | [출시 정책과 손익 가정](subscription/subscription-policy-roadmap.md) | 정책·구현·실제 청구를 구분 |
| 운영 | [관리자·문의·API 기록](operations/admin.md) · [배포 health](release/deployment-health-probes.md) | 운영 도구와 배포 점검 절차 |
| 출시 점검 | [스토어 준비](release/store-release-roadmap.md) · [수락 검사 참고](quality/mvp-acceptance-checklist.md) | 과거 체크 상태를 현재 완료 판정으로 사용하지 않음 |

## 진행 중인 기본 기능 설계

- [경로 없는 일정의 일반 알림 설계](schedule/route-free-start-reminder-design.md) — 경로 없는 일정 전용·오프라인 로컬 예약으로 설계 중. 미구현.

## 2차 개발 범위와 검토 문서

- [승차권 보관함](schedule/ticket-wallet-phase-2.md)
- [외부 캘린더 자동 동기화](schedule/calendar-sync-phase-2.md)
- [모바일·데스크톱 회의·업무 조율](schedule/meeting-calendar-phase-2.md) — 확정한 핵심 기능과 완료 기준, 데스크톱 제공 방식 비교

2026년 12월 8일에 회의·업무 조율의 핵심 범위를 선정했다. 나머지 제안과 구현 순서는 [후보 비교표](product/phase-2-candidates.md)에서 검토한다.

## 기록과 전체 목록

- [전체 문서 목록](document-catalog.md) — BE/FE의 문서별 분류와 경로
- [보관 안내](archive/README.md) — 종료된 내장 길안내와 이전 정책
- [이번 정리·링크 점검](documentation-cleanup-2026-12-08.md)
- [문서 관리 규칙](documentation-policy.md)

검증 문서의 날짜·커밋·환경·모의/실제 공급자·실기기 범위를 함께 읽는다. 예전 체크박스의 완료/미완료를 최신 운영에 그대로 적용하지 않는다.
