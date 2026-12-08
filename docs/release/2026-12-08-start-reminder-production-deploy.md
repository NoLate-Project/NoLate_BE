# 일반 일정 알림 운영 배포

2026-12-08 19:20:50 KST · **운영 배포 완료**. TestFlight **1.4.2 (69)**가 사용하는 운영 API에 반영했다.

## 배포 대상

- 소스: `main` / `41b39b167508a63ad49197d3519a71f89d7980bb` (origin 푸시 완료).
- 이미지: `sha256:2d8d12ba32d2cfc7da2bcabc4cb48c52a2212692f64208f45dbac74b620dfaec`.
- 컨테이너: `nolate-app` / `053294fe9573`. 이미지 revision 라벨과 배포 커밋의 일치를 확인했다.
- 경로 없는 일정의 개인 알림 설정 저장·snapshot API, 일정 저장과의 원자적 처리, 탈퇴 정리를 포함한다. 같은 커밋의 사진 일정 파싱 수정도 포함한다.
- [SQL 마이그레이션](../schedule/start-reminder-migration.sql)으로 `schedule_start_reminder_setting`을 추가했다. 기존 테이블·데이터를 변경하지 않았다. 7개 컬럼 및 기본키·개인별 유일키·회원 조회 인덱스를 확인했다.

## 검증

- 로컬 전체 서버 검사: 430개 스위트, 3,409건, 실패 0건, 기존 제외 6건. MySQL 검사도 실행했다.
- 운영 이미지 빌드: `clean test bootWar` 성공. Docker 빌드 내부에서는 MySQL 검사만 제외했으며 위 호스트 검사로 별도 확인했다.
- 운영 프로필의 Hibernate 스키마 검증과 서버 시작 성공. 컨테이너 `healthy`, 재시작 0회.
- 내부 주소와 외부 HTTPS `nolate.jinuk.dev`에서 `/health`, `/health/liveness`, `/health/readiness` 모두 HTTP 200.
- 미인증 `/api/schedule-start-reminders/snapshot`, `/api/admin/overview`는 내부·외부 모두 HTTP 401. 이는 인증 보호 확인이며 로그인한 사용자의 운영 알림 저장 검증을 대신하지 않는다.
- 기존 MySQL·Redis 컨테이너 ID, 운영 환경 변수, 읽기 전용 설정 파일 마운트와 설정 파일 해시 유지 확인. 출발 알림 작업이 실행 중이거나 3분 안에 예정된 경우를 피해서 교체했다.
- 실제 로그인한 TestFlight 앱에서 알림 설정 저장·동기화·전달하는 운영 종단 검사는 이번 배포에서 수행하지 않았다. 기존 iOS 시뮬레이터의 실제 예약·오프라인 전달 검증은 [앱 기록](../../../NoLate_FE/docs/qa/2026-12-08-start-reminders/README.md)을 따른다.

## 백업과 복구

- 서버 전용 보호 디렉터리: `~/.local/state/nolate-deploy/20261208-start-reminder-41b39b1/` (0700).
- 교체 전 DB 전체를 일관된 트랜잭션으로 백업했다. `database-before.sql.gz`는 3,619,030바이트 / 0600이며 `gzip -t`를 통과했다. 개인정보가 포함된 백업은 운영 서버에만 보관했다.
- 백업 SHA-256: `c252fc0987da09aa31e0bf1b92d026af1fe96dcf392c52d0bed11606b9121793`.
- 이전 이미지: `sha256:45179e5fc0eda32a39260f1e4ea8f4ab6e8a2ef7d9f2509b23dd597fa85e27b1`. 보존 태그: `nolate_be-app:rollback-20261208-45179e5fc0ed`.
- 같은 디렉터리에 교체 전 컨테이너 설정과 `rollback.json`, 배포 메타데이터를 비공개로 보관했다. 복구 Compose 정의의 `config --quiet` 검사를 통과했다.
- 새 이미지 검증 실패 시 이전 이미지로 복원하도록 실행했다. 이번 배포에서는 복원이 필요하지 않았다. 앱 복원 시 추가한 테이블은 보존하며 DB 전체를 임의로 과거 시점으로 되돌리지 않는다.

## 배포 중 처리한 문제

- 첫 백업 시도는 `mysql` 전용 `--connect-timeout` 옵션을 `mysqldump`에도 전달해 실패했다. DB 변경·서버 교체 전에 중단됐으며, 해당 옵션을 제거한 뒤 백업부터 다시 성공했다.
- 저장된 SSH DDNS 주소가 오래된 주소를 가리켜 운영 API의 현재 IP로 접속했다. 기존 고정 호스트 키 검증을 유지했으며 사용자 SSH 설정은 변경하지 않았다. DDNS 갱신은 별도 운영 점검 항목이다.

App Store 공개 버전 출시는 이 서버 배포에 포함하지 않는다.
