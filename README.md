# skill-up-gateway

기존 서비스 라우팅과 Swagger 집계를 제공하고, Auth JWT 검증 및 사용자 ID 전달을 연동하는 Gateway다. 라우팅·인증의 현재 상태와 목표는 [요구사항](docs/requirements.md)을 따른다.

## 문서

| 문서 | 담당 내용 |
| --- | --- |
| [작업 지침](AGENTS.md) | 승인·보안·문서 사용 규칙 |
| [요구사항](docs/requirements.md) | 서버별 라우트·인증 계약·미정 정책·완료 기준 |
| [아키텍처](docs/architecture.md) | 핵사고날 패키지·책임·의존 방향 |
| [코드 컨벤션](docs/conventions.md) | Java·Swagger 작성 규칙 |
| [개발 워크플로](docs/workflow.md) | 구현·검증·보고·개발 배포 환경 |
| [Git 규칙](docs/git.md) | 이슈·브랜치·커밋·PR·리뷰 |

## 내 PC 실행

내 PC(G24)의 PowerShell에서 실행한다. Java toolchain과 의존성은 `build.gradle`, Gradle 실행 환경은 Wrapper를 확인한다. 예시 설정은 현재 HMAC 구현용 로컬 개발 값이며 Auth RS256 연동 설정이 아니다.

```powershell
Set-Location -LiteralPath 'C:\Users\G24\Desktop\dev\gateway'
Copy-Item application-local.example.yaml application-local.yaml
.\gradlew.bat bootRun
```

내 PC에서 실행한 Swagger UI는 http://localhost:8080/swagger-ui/index.html이다. G28 주소와 Compose 경로는 [개발 배포 환경](docs/workflow.md#환경과-개발-배포), 외부 경로와 공개 조건은 [서버별 라우팅](docs/requirements.md#서버별-라우팅)을 따른다.
