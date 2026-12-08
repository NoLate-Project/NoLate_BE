# 2026-12-08 문서 정리 기록

2차 개발 전 전체 기능을 검토해 후보부터 정리하라는 요청에 따라 수행했다. 기능 구현·정책 변경·운영 배포는 하지 않았다.

## 변경 내용

- 비어 있던 BE README와 FE README에 개발·검증·문서 진입점을 마련했다. FE의 네이버 로그인 검수 절차와 기존 앵커는 보존했다.
- [통합 문서 안내](README.md), [현재 로드맵](roadmap.md), [전체 기능 현황](product/feature-inventory.md), [2차 후보 비교](product/phase-2-candidates.md)를 분리했다. 2차 후보의 순서·범위는 검토안이며 구현 착수 승인이 아니다.
- 과거 문서 83개(FE 73, BE 6, 작업공간 루트 4)를 보관 위치로 옮겼다. 문서·이미지 상대 링크를 함께 갱신했다. 루트의 기존 네 파일명은 최신 기준과 보관본을 안내하는 문서로 유지했다.
- 현재 문서처럼 보이던 초기 파싱·외부 캘린더·광고 전용 정책·출시 체크 문서에는 기준 날짜와 대체 문서 안내를 붙였다. 과거 체크박스와 실행 결과는 덮어쓰지 않았다.
- [문서 관리 규칙](documentation-policy.md)과 [전체 목록](document-catalog.md)을 추가했다.
- BE의 README 무시 규칙을 저장소 루트로 한정해 새 `docs/README.md`와 보관 안내가 Git에서 누락되지 않게 했다.

## 검증과 한계

문서 이동 전후의 상대 파일 링크를 비교했으며 새로 끊어진 파일 참조는 0건이다. 이동한 83개 파일이 모두 존재하며, 그중 Git에서 이전 본문을 비교할 수 있는 79개는 보관 표시와 링크 경로를 제외한 본문이 동일하다. 두 저장소의 `git diff --check`도 통과했다. 기존부터 없던 파일을 가리키는 참조 361건은 [누락 파일 목록](archive/missing-artifacts-2026-12-08.md)에 남겼다. 이 파일들을 복구한 것은 아니다. 문서 내 앵커는 이 파일 링크 검사에 포함하지 않았다.

문서 수정만 검증했으며 앱/서버 테스트, 실기기, 운영 서버, 스토어 상태와 외부 HTTP 링크는 재검증하지 않았다. 다른 작업의 미커밋 코드·화면 기준 변경은 보존했다. 루트는 Git 저장소가 아니며 BE/FE는 독립 저장소다. 이번 요청에서는 커밋·푸시·배포를 실행하지 않는다.

## 문서 이동 목록

| 이전 경로 | 보관 경로 |
| --- | --- |
| `CODEX_MVP_MASTER_BOARD.md` | [docs/archive/release/CODEX_MVP_MASTER_BOARD.md](../../docs/archive/release/CODEX_MVP_MASTER_BOARD.md) |
| `JOURNEY_GUIDANCE_ROADMAP.md` | [docs/archive/journey/JOURNEY_GUIDANCE_ROADMAP.md](../../docs/archive/journey/JOURNEY_GUIDANCE_ROADMAP.md) |
| `NoLate_BE/docs/schedule/journey-engine-p0-transit-capabilities.md` | [NoLate_BE/docs/archive/journey/journey-engine-p0-transit-capabilities.md](archive/journey/journey-engine-p0-transit-capabilities.md) |
| `NoLate_BE/docs/schedule/journey-engine-p1-3-automatic-departure.md` | [NoLate_BE/docs/archive/journey/journey-engine-p1-3-automatic-departure.md](archive/journey/journey-engine-p1-3-automatic-departure.md) |
| `NoLate_BE/docs/schedule/journey-engine-p2-1-transit-observation.md` | [NoLate_BE/docs/archive/journey/journey-engine-p2-1-transit-observation.md](archive/journey/journey-engine-p2-1-transit-observation.md) |
| `NoLate_BE/docs/schedule/journey-engine-p2-2-bus-observation.md` | [NoLate_BE/docs/archive/journey/journey-engine-p2-2-bus-observation.md](archive/journey/journey-engine-p2-2-bus-observation.md) |
| `NoLate_BE/docs/schedule/journey-engine-p2-3-saved-guidance.md` | [NoLate_BE/docs/archive/journey/journey-engine-p2-3-saved-guidance.md](archive/journey/journey-engine-p2-3-saved-guidance.md) |
| `NoLate_BE/docs/schedule/journey-guidance-v1.md` | [NoLate_BE/docs/archive/journey/journey-guidance-v1.md](archive/journey/journey-guidance-v1.md) |
| `NoLate_FE/docs/journey-apns-connected-validation-20261006.md` | [NoLate_FE/docs/archive/journey/journey-apns-connected-validation-20261006.md](../../NoLate_FE/docs/archive/journey/journey-apns-connected-validation-20261006.md) |
| `NoLate_FE/docs/journey-apns-end-validation-20261006.md` | [NoLate_FE/docs/archive/journey/journey-apns-end-validation-20261006.md](../../NoLate_FE/docs/archive/journey/journey-apns-end-validation-20261006.md) |
| `NoLate_FE/docs/journey-apns-revalidation-20261008.md` | [NoLate_FE/docs/archive/journey/journey-apns-revalidation-20261008.md](../../NoLate_FE/docs/archive/journey/journey-apns-revalidation-20261008.md) |
| `NoLate_FE/docs/journey-apns-sandbox-validation-20261006.md` | [NoLate_FE/docs/archive/journey/journey-apns-sandbox-validation-20261006.md](../../NoLate_FE/docs/archive/journey/journey-apns-sandbox-validation-20261006.md) |
| `NoLate_FE/docs/journey-checkpoint-reconciliation-validation-20261006.md` | [NoLate_FE/docs/archive/journey/journey-checkpoint-reconciliation-validation-20261006.md](../../NoLate_FE/docs/archive/journey/journey-checkpoint-reconciliation-validation-20261006.md) |
| `NoLate_FE/docs/journey-device-validation-runbook.md` | [NoLate_FE/docs/archive/journey/journey-device-validation-runbook.md](../../NoLate_FE/docs/archive/journey/journey-device-validation-runbook.md) |
| `NoLate_FE/docs/journey-durable-end-validation-20261007.md` | [NoLate_FE/docs/archive/journey/journey-durable-end-validation-20261007.md](../../NoLate_FE/docs/archive/journey/journey-durable-end-validation-20261007.md) |
| `NoLate_FE/docs/journey-engine-p0-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p0-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p0-validation.md) |
| `NoLate_FE/docs/journey-engine-p1-2-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p1-2-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p1-2-validation.md) |
| `NoLate_FE/docs/journey-engine-p1-3-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p1-3-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p1-3-validation.md) |
| `NoLate_FE/docs/journey-engine-p1-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p1-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p1-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-1-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-1-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-1-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-2-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-2-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-2-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-2b-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-2b-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-2b-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3a-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3a-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3a-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3b1-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3b1-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3b1-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3b2a-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3b2a-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3b2a-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3b2b1-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3b2b1-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3b2b1-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3b2b2a-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3b2b2a-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3b2b2a-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3b2b2b1-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3b2b2b1-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3b2b2b1-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3b2b2b2-apns-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3b2b2b2-apns-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3b2b2b2-apns-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3c1-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3c1-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3c1-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3c2a-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3c2a-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3c2a-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3c2b-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3c2b-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3c2b-validation.md) |
| `NoLate_FE/docs/journey-engine-p2-3c2b2-validation.md` | [NoLate_FE/docs/archive/journey/journey-engine-p2-3c2b2-validation.md](../../NoLate_FE/docs/archive/journey/journey-engine-p2-3c2b2-validation.md) |
| `NoLate_FE/docs/journey-expiry-auto-end-validation-20261006.md` | [NoLate_FE/docs/archive/journey/journey-expiry-auto-end-validation-20261006.md](../../NoLate_FE/docs/archive/journey/journey-expiry-auto-end-validation-20261006.md) |
| `NoLate_FE/docs/journey-extended-navigation-validation-20261013.md` | [NoLate_FE/docs/archive/journey/journey-extended-navigation-validation-20261013.md](../../NoLate_FE/docs/archive/journey/journey-extended-navigation-validation-20261013.md) |
| `NoLate_FE/docs/journey-guidance-roadmap-history-through-20261013.md` | [NoLate_FE/docs/archive/journey/journey-guidance-roadmap-history-through-20261013.md](../../NoLate_FE/docs/archive/journey/journey-guidance-roadmap-history-through-20261013.md) |
| `NoLate_FE/docs/journey-guidance-roadmap.md` | [NoLate_FE/docs/archive/journey/journey-guidance-roadmap.md](../../NoLate_FE/docs/archive/journey/journey-guidance-roadmap.md) |
| `NoLate_FE/docs/journey-guidance-v1.md` | [NoLate_FE/docs/archive/journey/journey-guidance-v1.md](../../NoLate_FE/docs/archive/journey/journey-guidance-v1.md) |
| `NoLate_FE/docs/journey-live-activity-design-validation.md` | [NoLate_FE/docs/archive/journey/journey-live-activity-design-validation.md](../../NoLate_FE/docs/archive/journey/journey-live-activity-design-validation.md) |
| `NoLate_FE/docs/journey-mixed-activity-offline-validation-20261013.md` | [NoLate_FE/docs/archive/journey/journey-mixed-activity-offline-validation-20261013.md](../../NoLate_FE/docs/archive/journey/journey-mixed-activity-offline-validation-20261013.md) |
| `NoLate_FE/docs/journey-navigation-status-20261012.md` | [NoLate_FE/docs/archive/journey/journey-navigation-status-20261012.md](../../NoLate_FE/docs/archive/journey/journey-navigation-status-20261012.md) |
| `NoLate_FE/docs/journey-navigation-status-history-through-20261013.md` | [NoLate_FE/docs/archive/journey/journey-navigation-status-history-through-20261013.md](../../NoLate_FE/docs/archive/journey/journey-navigation-status-history-through-20261013.md) |
| `NoLate_FE/docs/journey-owned-subway-observation-validation-20261013.md` | [NoLate_FE/docs/archive/journey/journey-owned-subway-observation-validation-20261013.md](../../NoLate_FE/docs/archive/journey/journey-owned-subway-observation-validation-20261013.md) |
| `NoLate_FE/docs/journey-product-detail-validation-20261013.md` | [NoLate_FE/docs/archive/journey/journey-product-detail-validation-20261013.md](../../NoLate_FE/docs/archive/journey/journey-product-detail-validation-20261013.md) |
| `NoLate_FE/docs/journey-product-notice-controls-validation-20261013.md` | [NoLate_FE/docs/archive/journey/journey-product-notice-controls-validation-20261013.md](../../NoLate_FE/docs/archive/journey/journey-product-notice-controls-validation-20261013.md) |
| `NoLate_FE/docs/journey-production-migration-20261013.md` | [NoLate_FE/docs/archive/journey/journey-production-migration-20261013.md](../../NoLate_FE/docs/archive/journey/journey-production-migration-20261013.md) |
| `NoLate_FE/docs/journey-r1-catalog-diagnostics-validation-20261008.md` | [NoLate_FE/docs/archive/journey/journey-r1-catalog-diagnostics-validation-20261008.md](../../NoLate_FE/docs/archive/journey/journey-r1-catalog-diagnostics-validation-20261008.md) |
| `NoLate_FE/docs/journey-r1-catalog-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r1-catalog-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r1-catalog-validation-20261012.md) |
| `NoLate_FE/docs/journey-r1-r6-test-validation-20261008.md` | [NoLate_FE/docs/archive/journey/journey-r1-r6-test-validation-20261008.md](../../NoLate_FE/docs/archive/journey/journey-r1-r6-test-validation-20261008.md) |
| `NoLate_FE/docs/journey-r1-stop-shape-validation-20261008.md` | [NoLate_FE/docs/archive/journey/journey-r1-stop-shape-validation-20261008.md](../../NoLate_FE/docs/archive/journey/journey-r1-stop-shape-validation-20261008.md) |
| `NoLate_FE/docs/journey-r1-vehicle-contract-validation-20261007.md` | [NoLate_FE/docs/archive/journey/journey-r1-vehicle-contract-validation-20261007.md](../../NoLate_FE/docs/archive/journey/journey-r1-vehicle-contract-validation-20261007.md) |
| `NoLate_FE/docs/journey-r2-bus-ride-core-validation-20261007.md` | [NoLate_FE/docs/archive/journey/journey-r2-bus-ride-core-validation-20261007.md](../../NoLate_FE/docs/archive/journey/journey-r2-bus-ride-core-validation-20261007.md) |
| `NoLate_FE/docs/journey-r2-ride-adapter-validation-20261008.md` | [NoLate_FE/docs/archive/journey/journey-r2-ride-adapter-validation-20261008.md](../../NoLate_FE/docs/archive/journey/journey-r2-ride-adapter-validation-20261008.md) |
| `NoLate_FE/docs/journey-r2-riding-ui-validation-20261008.md` | [NoLate_FE/docs/archive/journey/journey-r2-riding-ui-validation-20261008.md](../../NoLate_FE/docs/archive/journey/journey-r2-riding-ui-validation-20261008.md) |
| `NoLate_FE/docs/journey-r2-session-integration-20261008.md` | [NoLate_FE/docs/archive/journey/journey-r2-session-integration-20261008.md](../../NoLate_FE/docs/archive/journey/journey-r2-session-integration-20261008.md) |
| `NoLate_FE/docs/journey-r3-alighting-approach-validation-20261008.md` | [NoLate_FE/docs/archive/journey/journey-r3-alighting-approach-validation-20261008.md](../../NoLate_FE/docs/archive/journey/journey-r3-alighting-approach-validation-20261008.md) |
| `NoLate_FE/docs/journey-r3-final-walk-validation-20261009.md` | [NoLate_FE/docs/archive/journey/journey-r3-final-walk-validation-20261009.md](../../NoLate_FE/docs/archive/journey/journey-r3-final-walk-validation-20261009.md) |
| `NoLate_FE/docs/journey-r3-separation-evidence-validation-20261008.md` | [NoLate_FE/docs/archive/journey/journey-r3-separation-evidence-validation-20261008.md](../../NoLate_FE/docs/archive/journey/journey-r3-separation-evidence-validation-20261008.md) |
| `NoLate_FE/docs/journey-r34-destination-validation-20261009.md` | [NoLate_FE/docs/archive/journey/journey-r34-destination-validation-20261009.md](../../NoLate_FE/docs/archive/journey/journey-r34-destination-validation-20261009.md) |
| `NoLate_FE/docs/journey-r41-detail-validation-20261009.md` | [NoLate_FE/docs/archive/journey/journey-r41-detail-validation-20261009.md](../../NoLate_FE/docs/archive/journey/journey-r41-detail-validation-20261009.md) |
| `NoLate_FE/docs/journey-r42-apns-matrix-validation-20261011.md` | [NoLate_FE/docs/archive/journey/journey-r42-apns-matrix-validation-20261011.md](../../NoLate_FE/docs/archive/journey/journey-r42-apns-matrix-validation-20261011.md) |
| `NoLate_FE/docs/journey-r43-provider-preflight-validation-20261011.md` | [NoLate_FE/docs/archive/journey/journey-r43-provider-preflight-validation-20261011.md](../../NoLate_FE/docs/archive/journey/journey-r43-provider-preflight-validation-20261011.md) |
| `NoLate_FE/docs/journey-r44-walk-adapter-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r44-walk-adapter-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r44-walk-adapter-validation-20261012.md) |
| `NoLate_FE/docs/journey-r44b-server-contract-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r44b-server-contract-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r44b-server-contract-validation-20261012.md) |
| `NoLate_FE/docs/journey-r44b2-http-authority-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r44b2-http-authority-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r44b2-http-authority-validation-20261012.md) |
| `NoLate_FE/docs/journey-r44b3-snapshot-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r44b3-snapshot-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r44b3-snapshot-validation-20261012.md) |
| `NoLate_FE/docs/journey-r44b4-mixed-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r44b4-mixed-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r44b4-mixed-validation-20261012.md) |
| `NoLate_FE/docs/journey-r5-notices-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r5-notices-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r5-notices-validation-20261012.md) |
| `NoLate_FE/docs/journey-r52-loader-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r52-loader-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r52-loader-validation-20261012.md) |
| `NoLate_FE/docs/journey-r6-subway-observation-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-r6-subway-observation-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-r6-subway-observation-validation-20261012.md) |
| `NoLate_FE/docs/journey-readiness-validation-20261006.md` | [NoLate_FE/docs/archive/journey/journey-readiness-validation-20261006.md](../../NoLate_FE/docs/archive/journey/journey-readiness-validation-20261006.md) |
| `NoLate_FE/docs/journey-real-bus-gps-e2e-20261117.md` | [NoLate_FE/docs/archive/journey/journey-real-bus-gps-e2e-20261117.md](../../NoLate_FE/docs/archive/journey/journey-real-bus-gps-e2e-20261117.md) |
| `NoLate_FE/docs/journey-reroute-contract.md` | [NoLate_FE/docs/archive/journey/journey-reroute-contract.md](../../NoLate_FE/docs/archive/journey/journey-reroute-contract.md) |
| `NoLate_FE/docs/journey-seoul-7016-validation-20261007.md` | [NoLate_FE/docs/archive/journey/journey-seoul-7016-validation-20261007.md](../../NoLate_FE/docs/archive/journey/journey-seoul-7016-validation-20261007.md) |
| `NoLate_FE/docs/journey-server-expiry-validation-20261006.md` | [NoLate_FE/docs/archive/journey/journey-server-expiry-validation-20261006.md](../../NoLate_FE/docs/archive/journey/journey-server-expiry-validation-20261006.md) |
| `NoLate_FE/docs/journey-subway-catalog-validation-20261013.md` | [NoLate_FE/docs/archive/journey/journey-subway-catalog-validation-20261013.md](../../NoLate_FE/docs/archive/journey/journey-subway-catalog-validation-20261013.md) |
| `NoLate_FE/docs/journey-subway-final-walk-lock-validation-20261116.md` | [NoLate_FE/docs/archive/journey/journey-subway-final-walk-lock-validation-20261116.md](../../NoLate_FE/docs/archive/journey/journey-subway-final-walk-lock-validation-20261116.md) |
| `NoLate_FE/docs/journey-transfer-walk-validation-20261012.md` | [NoLate_FE/docs/archive/journey/journey-transfer-walk-validation-20261012.md](../../NoLate_FE/docs/archive/journey/journey-transfer-walk-validation-20261012.md) |
| `NoLate_FE/docs/production-ui-page-audit-20260717.md` | [NoLate_FE/docs/archive/legacy-ui/production-ui-page-audit-20260717.md](../../NoLate_FE/docs/archive/legacy-ui/production-ui-page-audit-20260717.md) |
| `NoLate_FE/docs/routing-iterative-validation-20260713.md` | [NoLate_FE/docs/archive/journey/routing-iterative-validation-20260713.md](../../NoLate_FE/docs/archive/journey/routing-iterative-validation-20260713.md) |
| `NoLate_FE/docs/routing-parity-audit.md` | [NoLate_FE/docs/archive/journey/routing-parity-audit.md](../../NoLate_FE/docs/archive/journey/routing-parity-audit.md) |
| `PUSH_NOTIFICATION_STATUS.md` | [docs/archive/release/PUSH_NOTIFICATION_STATUS.md](../../docs/archive/release/PUSH_NOTIFICATION_STATUS.md) |
| `SCHEDULE_MVP_ROADMAP.md` | [docs/archive/release/SCHEDULE_MVP_ROADMAP.md](../../docs/archive/release/SCHEDULE_MVP_ROADMAP.md) |
