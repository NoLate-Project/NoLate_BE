# 2차 개발 · 모바일과 데스크톱의 회의·업무 일정 조율

2026년 12월 8일 제품 범위 결정 · **회의·업무 조율 핵심 8가지 확정** · 데스크톱 배포 방식은 검토 중

회사 캘린더에 회의가 잡히면 NoLate가 일정과 참가 링크를 가져온다. 화상회의는 입장 시각을, 방문 회의는 권장 출발 시각을 기준으로 겹치는 업무를 찾는다. 사용자가 대체 시간을 고르면 해당 업무를 옮긴다.

## 확정한 핵심 개발 범위

모바일과 데스크톱에서 같은 계정의 일정과 할 일을 관리한다. 두 기기에서 동일한 마감, 완료 상태, 권장 출발 시각과 재배치 결과를 확인할 수 있어야 한다. 아래 번호는 기능을 식별하며 구현 순서는 별도로 정한다.

| 번호 | 기능 | 완료 기준 |
| --- | --- | --- |
| 1 | Google·Outlook 캘린더 자동 동기화 | 두 서비스에서 사용자가 선택한 캘린더를 읽는다. 앱을 닫아도 서버가 추가·변경·취소를 반영하고 이전 알림을 정리한다. [동기화 계획](calendar-sync-phase-2.md) |
| 2 | 반복 일정 | NoLate에서 반복 일정을 만들고 한 회차 또는 전체를 수정·취소할 수 있다. 외부 회의 한 회차가 바뀌면 해당 회차만 갱신한다. |
| 3 | 화상회의 자동 인식 및 바로 입장 | Teams·Meet·Zoom 참가 링크를 인식하고 일정에서 연다. 링크가 바뀌면 최신 주소로 연결한다. |
| 4 | 할 일 및 완료 체크 | 시작 시각 없이도 할 일을 등록할 수 있다. 한 기기에서 완료하거나 다시 열면 다른 기기에도 반영한다. |
| 5 | 마감일 및 예상 소요 시간 | 마감과 작업에 필요한 시간을 따로 기록한다. 작업 시간을 옮겨도 마감은 유지한다. |
| 6 | 이동시간 자동 확보 | 권장 출발 시각부터 방문 일정 시작까지를 NoLate의 빈 시간 계산에서 제외한다. 방문 일정이 변경·취소되면 확보한 시간도 갱신한다. |
| 7 | 일정 충돌 감지 | 일정 자체가 겹치거나 준비·이동 때문에 충돌하면 어떤 일정과 몇 분이 겹치는지 표시한다. |
| 8 | 빈 시간 추천 및 업무 재배치 | 마감 전에 필요한 시간이 확보되는 구간을 제안한다. 사용자가 고른 업무만 이동하고, 가능한 구간이 없으면 그 이유를 알려준다. |

첫 연동은 외부 캘린더를 읽기 전용으로 연결하는 방향을 제안한다. 개인 업무와 이동시간은 NoLate에서 관리한다. 회사 캘린더에 ‘바쁨’을 쓰거나 참석자에게 초대를 보내는 기능은 후속 후보다.

## 데스크톱 제공 방식 검토

**제안은 웹 우선, 지원 환경에서 선택 설치 가능한 웹앱(PWA) 제공이다.** 데스크톱 배포 방식은 아직 결정하지 않았다. 회의 변경 감지와 충돌 계산은 공통 서버에서 처리하므로 사용자가 PC를 꺼도 동기화를 계속할 수 있다.

| 판단 기준 | 웹·선택 설치형 웹앱 | Windows·macOS 설치 패키지 |
| --- | --- | --- |
| 회사 PC에서 시작 | 주소로 접속한다. 지원하는 환경에서는 독립 창으로 실행한다. [Edge](https://learn.microsoft.com/en-us/microsoft-edge/progressive-web-apps/ux) · [Safari](https://support.apple.com/en-sg/104996) | 운영체제별 설치 파일을 배포하고 회사의 설치 정책을 확인한다. |
| 회의 알림 | 사용자 허용 후 웹 푸시를 이용한다. 탭 닫기와 브라우저 완전 종료를 구분해 검증한다. [Push API](https://developer.mozilla.org/en-US/docs/Web/API/Push_API) | 창을 닫아도 앱을 실행 상태로 유지해 메뉴 막대나 시스템 트레이에서 다음 회의와 입장 동작을 제공할 수 있다. [상주 앱 예시](https://www.electronjs.org/docs/latest/tutorial/tray) |
| 배포와 업데이트 | 웹 배포 후 새 버전을 제공하며 캐시 갱신을 관리한다. | 운영체제별 패키징·서명·자동 업데이트를 관리한다. [배포 예시](https://www.electronjs.org/docs/latest/tutorial/tutorial-packaging) |

배포 방식 결정 전 Windows와 macOS에서 창 닫기, 브라우저 완전 종료, 절전 후 복귀, 알림 권한 거부를 각각 확인한다. 서버의 일정 반영과 기기의 알림 도착을 따로 기록한다. 브라우저 종료 후에도 PC에서 다음 회의를 항상 보고 바로 입장해야 한다면 설치 패키지를 우선 검토한다.

## 대표 사용자 흐름

1. **회사 캘린더 연결** — Google 캘린더 또는 Outlook에서 읽기 권한을 허용하고 동기화할 캘린더를 고른다. 월~금 시간표에서 회사 회의와 내 업무를 함께 확인한다.
2. **회의 자동 등록** — 선택한 캘린더에 들어온 초대를 한 번만 표시한다. 미응답 초대는 상태를 표시하고, 주최자가 시간·장소·참가 링크를 바꾸면 같은 회의를 갱신한다. 취소된 회의의 알림은 해제한다.
3. **회의 준비** — 화상회의는 시작 전 알림에서 Teams·Meet·Zoom을 연다. 방문 회의는 출발지와 목적지를 확인한 뒤 권장 출발 시각과 지도 앱을 연결한다. 둘 다 가능한 회의는 사용자가 참석 방식을 고른다.
4. **겹친 업무 조정** — 개인 업무에는 마감과 예상 소요 시간을 기록한다. 근무시간 안에서 회의·준비·이동 시간을 제외한 빈 구간을 찾고, 마감 전에 끝낼 수 있는 후보를 제안한다. 사용자가 선택해야 이동하며, 시간이 부족하면 부족한 시간을 알려준다.

예를 들어 오후 2~3시 고객 미팅과 오후 1시 30분~2시 견적서 작성이 있다. 방문하려면 1시 20분에 출발해야 하므로 두 일정은 실제로 겹친다. 견적서 마감이 5시이고 4시부터 30분이 비어 있으면 **‘견적서 작성을 오후 4시로 이동’**을 제안한다. 같은 미팅에 온라인으로 참석하고 준비 시간이 5분이면 오후 1시 55분부터 비워 둔다.

## 세 캘린더에서 참고할 회의 기능 10가지

아래는 12월 7일에 조사한 제품별 참고 기능과 당시의 우선순위 제안이다. 이번 개발 범위는 위의 8개 항목을 기준으로 한다. 외부 캘린더의 반복 규칙 편집과 NoLate 자체 반복 일정 편집은 별개다.

| 기능 | 참고할 제품과 동작 | NoLate 적용 방안과 조건 | 순서 |
| --- | --- | --- | --- |
| 회의 자동 등록·변경·취소 | [Outlook](https://learn.microsoft.com/en-us/graph/api/event-delta?view=graph-rest-1.0)과 [Google](https://developers.google.com/workspace/calendar/api/guides/sync)의 변경 조회, [Notion Calendar](https://www.notion.com/help/manage-your-calendars-and-events)의 여러 계정 통합 | Google 가져오기를 확장하고 Outlook을 연결한다. 브라우저를 닫은 동안에도 서버가 변경을 반영한다. | 우선 |
| 화상회의 바로 입장 | [Notion Calendar](https://www.notion.com/help/notion-calendar-connections)의 여러 화상회의 서비스 연결 | 초대의 회의 정보와 본문에서 Teams·Meet·Zoom 참가 링크를 확인한다. 메신저로만 받은 링크는 직접 붙여 넣을 수 있게 한다. | 우선 |
| 초대·참석 응답 | [Outlook](https://support.microsoft.com/en-us/outlook/calendar/schedule-a-meeting-or-event-in-outlook), [Google](https://developers.google.com/workspace/calendar/api/v3/reference/events), [Notion Calendar](https://www.notion.com/help/manage-your-calendars-and-events)의 필수·선택 참석자와 응답 관리 | 내 응답 상태부터 표시한다. 초대 발송과 수락·보류·거절에는 원본 쓰기 권한이 필요하다. Zoom 회의 생성은 Zoom 계정을 별도로 연결한다. | 조회 우선, 발송·응답 후속 |
| 반복 회의 | [Outlook](https://learn.microsoft.com/en-us/graph/api/resources/event?view=graph-rest-1.0)과 [Google](https://developers.google.com/workspace/calendar/api/v3/reference/events)의 회차별 변경·취소 | 이번 주만 바뀐 회의는 해당 회차와 알림만 갱신한다. 반복 규칙 생성과 일괄 편집은 쓰기 연동 때 추가한다. | 반영 우선, 편집 후속 |
| 회의 전 알림 | [Outlook](https://support.microsoft.com/en-us/outlook/calendar/add-or-delete-notifications-or-reminders-in-outlook)과 [Google](https://developers.google.com/workspace/calendar/api/concepts/reminders)의 사전 알림, [Notion Calendar](https://www.notion.com/help/guides/getting-started-with-notion-calendar)의 남은 시간 표시 | 기존 알림 설정과 [출발 알림 정책](departure-eta-goal.md)을 활용한다. 웹 알림 권한과 모바일 중복 수신을 확인한다. | 우선 |
| 참석자 공통 빈 시간 | Outlook의 [일정 정리](https://learn.microsoft.com/en-us/graph/api/calendar-getschedule?view=graph-rest-1.0), Google의 [시간 찾기](https://support.google.com/calendar/answer/6294878?hl=ko) | 조회가 허용된 참석자의 공통 빈 시간을 계산한다. Microsoft의 해당 조회는 회사·학교 계정에서 지원한다. 조회할 수 없는 참석자에게는 후보 시간 링크를 제공한다. | 후속 |
| 회의실 검색·예약 | [Outlook 회의실 찾기](https://support.microsoft.com/en-us/outlook/use-the-scheduling-assistant-and-room-finder-for-meetings-in-outlook)와 [Google 회의실 일정](https://support.google.com/calendar/answer/6294878?hl=ko) | 조직에 등록된 회의실의 가용 시간을 조회한다. 장소 입력, 예약 요청, 예약 수락을 구분한다. | 후속 |
| 외부 손님용 예약 링크 | [Microsoft Bookings](https://support.microsoft.com/en-gb/office/customize-your-booking-page), [Google 예약 페이지](https://support.google.com/google-workspace-individual/answer/11608416), [Notion Calendar 가능 시간 공유](https://www.notion.com/help/guides/getting-started-with-notion-calendar) | 기존 예약 링크로 확정된 회의를 동기화한다. 자체 예약 페이지를 제공할 때는 확정 직전 가용 시간을 다시 확인하고 이중 예약을 막는다. | 후속 |
| 다른 캘린더에 ‘바쁨’ 표시 | [Notion Calendar의 일정 차단](https://www.notion.com/help/blocking) | 사용자가 허용한 회사 캘린더에 개인 일정이나 이동 시간을 ‘바쁨’으로 기록한다. 제목·장소는 숨기고 원본 변경·취소 시 차단 시간도 조정한다. 쓰기 권한이 필요하다. | 후속 |
| 회의 자료와 업무 마감 | [Notion Calendar의 문서·데이터베이스 연결](https://www.notion.com/help/use-notion-calendar-with-notion) | 일정 메모에 안건·회의록 링크를 연결한다. 이후 권한을 받은 Notion 데이터베이스에서 마감일을 가져온다. 작업 시간을 옮겨도 마감일은 유지한다. | 링크 우선, 데이터베이스 후속 |

## 현재 구현과 추가 개발 범위

- **Google 캘린더** — 현재 [모바일 가져오기](../../../NoLate_FE/src/modules/onboarding/googleCalendarImport.ts)는 읽기 전용으로 반복 회의를 회차별로 조회한다. 캘린더별 첫 50건까지만 읽고 취소 건을 제외한다. 전체 페이지 조회, 취소 반영, 주최자·참석 응답·회의 링크 수집을 추가한다.
- **Outlook과 서버 동기화** — 현재 [가져오기 원본 목록](../../src/main/kotlin/com/noLate/schedule/domain/ScheduleImport.kt)은 기기 캘린더와 Google을 지원한다. 기존 중복 방지 로직을 활용하고 Microsoft 계정 연결을 추가한다. [Google 변경 알림](https://developers.google.com/workspace/calendar/api/guides/push)과 [Microsoft Graph 변경 알림](https://learn.microsoft.com/en-us/graph/change-notifications-overview)을 받으면 변경분을 조회한다. 구독 갱신, 누락 복구, 권한 만료와 재연결도 처리한다.
- **원본과 개인 설정** — [외부 캘린더 로드맵](../integrations/external-calendar-integration-roadmap.md)의 단방향 동기화를 기반으로 한다. 자동 반영에 동의한 회의는 원본의 시각·장소·링크를 갱신하고 [NoLate 일정](../../src/main/kotlin/com/noLate/schedule/domain/ScheduleDto.kt)의 개인 메모·알림 설정은 보존한다. 출발 시각과 겹치는 업무는 다시 계산한다.
- **Notion과 업무 관리** — [Notion Calendar의 공개 로컬 API](https://www.notion.com/help/notion-calendar-connections)는 특정 일정을 여는 용도다. 회의는 원본 Google·Outlook에서 동기화하고 Notion 업무와 문서는 별도로 연결한다. NoLate에는 업무 마감·소요 시간·이동 가능 여부와 빈 시간 추천 기능을 추가한다.

## 핵심 범위 검증

아래 항목은 공식 문서와 현재 소스 코드를 바탕으로 정한 검증 계획이다. 실제 회사 계정에서의 연동 결과는 개발 후 기록한다.

- [ ] Google과 Microsoft 365 각각에서 브라우저를 닫은 동안 받은 초대, 시간·장소 변경, 취소가 다시 열었을 때 정확히 반영된다.
- [ ] 50건을 넘는 캘린더, 같은 알림 재수신, 구독 만료 후 복구에서도 누락과 중복이 없다. 반복 회의 한 회차만 취소하면 나머지 회차는 유지된다.
- [ ] 참가 링크가 바뀌면 새 링크가 열리고, 회의가 취소되면 기존 입장·출발 알림이 발송되지 않는다.
- [ ] 방문·온라인 참석 방식을 바꾸면 필요한 준비·이동 시간과 업무 후보가 갱신된다. 사용자가 승인한 업무만 이동하며 마감은 유지된다.
- [ ] 모바일에서 시작 시각 없이 등록한 할 일을 데스크톱에서 배치한 뒤 모바일에서 완료하면 양쪽의 마감·소요 시간·완료 상태가 일치한다.
- [ ] NoLate 반복 일정의 한 회차와 전체를 각각 수정·취소하고 두 기기의 일정과 알림을 확인한다.
- [ ] 마감 전 빈 시간이 부족하면 업무를 임의로 옮기지 않는다. 회의 취소 후 이동시간이 다시 사용 가능해지는지 확인한다.
- [ ] 읽기 전용 연결에서는 원본 캘린더에 쓰지 않는다.

## 후속 기능을 선택할 때 확인할 항목

- [ ] ‘바쁨’ 공유 시 개인 일정의 제목·장소·회의 링크가 노출되지 않는다.
- [ ] 참석자 일정 조회 거부, 회의실 예약 거절, 외부 손님의 동시 예약을 각각 검증한다.
