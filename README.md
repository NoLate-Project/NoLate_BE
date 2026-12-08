# NoLate BE

일정, 공유, 출발시각 계산과 알림을 처리하는 Kotlin / Spring Boot 서버다. 현재 제품 범위는 [출발 알림과 외부 지도 연결](docs/schedule/departure-eta-goal.md)이다.

## 개발·문서 시작점

- [문서 안내](docs/README.md) · [현재 로드맵](docs/roadmap.md)
- [전체 기능 현황](docs/product/feature-inventory.md) · [2차 개발 후보](docs/product/phase-2-candidates.md)
- [출발 알림 전달·구버전 처리](docs/schedule/PUSH_NOTIFICATION_STATUS.md)
- [관리자·문의·외부 API 관측](docs/operations/admin.md)

## 로컬 실행

JDK 21과 Gradle Wrapper를 사용한다. `env.local.properties.example`의 항목을 기준으로 MySQL·Redis와 필요한 공급자 설정을 준비한다. 실제 키는 Git 제외 파일인 `env.local.properties` 또는 환경변수에 둔다. 운영 Docker는 `/config/env.properties`를 별도로 읽으므로 로컬 실행과 운영 설정은 구분한다.

```sh
./gradlew bootRun
```

로컬 기본 포트와 Docker 공개 포트는 5522다. DB migration·실행 프로필·푸시 및 실제 공급자 활성화 상태는 실행 전에 개별 확인한다. 실행 명령만으로 운영 배포나 DB migration이 완료되지 않는다.

## 검증

```sh
./gradlew test
./gradlew quickScheduleReliabilityTest
```

일반 `test`는 테스트 프로필과 외부 API 태그 제외를 사용한다. MySQL 전용 테스트의 환경 조건과 비용을 수반하는 실제 공급자 검증은 각각 해당 문서를 따른다.

- [실제 Groq 예약 양식 검증](docs/schedule/qa/2026-12-07-reservation-ai.md)
- [배포 health 계약](docs/release/deployment-health-probes.md)
- [문서 관리 규칙](docs/documentation-policy.md)
