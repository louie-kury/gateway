# skill-up-gateway

기존 서비스 라우팅과 Swagger 집계를 제공하고, Auth JWT 검증 및 사용자 ID 전달을 연동하는 Gateway다. 라우팅·인증의 현재 상태와 목표는 [요구사항](docs/requirements.md)을 따른다.

## 문서

| 문서 | 담당 내용 |
| --- | --- |
| [작업 지침](AGENTS.md) | 승인·보안·문서 사용 규칙 |
| [요구사항](docs/requirements.md) | 서버별 라우트·인증 계약·운영 정책·완료 기준 |
| [아키텍처](docs/architecture.md) | 핵사고날 패키지·책임·의존 방향 |
| [코드 컨벤션](docs/conventions.md) | Java·Swagger 작성 규칙 |
| [개발 워크플로](docs/workflow.md) | 구현·검증·보고·개발 배포 흐름 |
| [Git 규칙](docs/git.md) | 이슈·브랜치·커밋·PR·리뷰 |

## 내 PC 실행

내 PC의 PowerShell에서 저장소 루트를 기준으로 실행한다. Spring 설정은 `src/main/resources/application.yaml`에 있다. 로컬 프로필은 저장소 루트의 `.env.local`을 Java 프로퍼티 형식으로 읽는다. 업무 서비스와 공유하는 `INTERNAL_JWT_SECRET`과 내 PC에서 접근 가능한 `GATEWAY_AUTH_JWKS_URI`는 환경변수 또는 이 파일에 설정한다. `issuer`와 `audience`는 Auth의 토큰 발급 설정과 일치해야 한다.

```powershell
.\gradlew.bat bootRun --no-daemon
```

내 PC에서 실행한 Swagger UI는 http://localhost:8080/swagger-ui/index.html이다. 개발 배포 흐름은 [개발 워크플로](docs/workflow.md#개발-배포), 외부 경로와 공개 조건은 [서버별 라우팅](docs/requirements.md#서버별-라우팅)을 따른다.

JWKS는 보호 요청에서 지연 조회한다. Auth 로그인·JWKS가 비활성 상태여도 Gateway는 기동하며, 필요한 키를 확인하지 못한 보호 요청은 503으로 차단한다. 기존 HMAC Access Token은 거부하므로 전환 후 재로그인이 필요하다. 내부 토큰은 기존 사용자 식별 클레임에 발급자·서비스 대상을 추가하며 상세 규격은 [내부 토큰 계약](docs/requirements.md#내부-토큰)을 따른다. Gateway 측 BFF 로그인 인증·IP 전달을 구현했다.

기본 프로필은 `local`이다. `local`·`dev`에서는 Swagger에서 BFF 없이 로그인할 수 있다.
Auth 연결·JWT·Redis 및 업무 서비스와 일치하는 내부 토큰 키는 준비해야 한다.
각 PC의 비밀값은 환경변수 또는 Git에서 제외된 로컬 설정으로 주입하며 저장소에 기록하지 않는다.

1. Gateway Swagger의 `auth-service`에서 `POST /api/auth/login`을 실행한다.
2. 응답의 `data.accessToken`을 복사한다.
3. `Authorize`의 `accessToken`에 토큰 문자열만 입력한다. `Bearer ` 접두사는 자동으로 붙는다. 이 값은 다른 서비스 문서로 바꿔도 유지된다.
4. 서비스 목록에서 대상 서비스를 선택하고 보호 API를 실행한다. 토큰은 페이지 메모리에서 공유되며 새로고침하거나 `Logout`하면 제거된다.

PC의 `dev` 배포도 같은 방식으로 원격 Swagger 테스트를 지원하며 루프백 주소로 제한하지 않는다.
직접 로그인 모드는 Swagger 전용 인증이 아니라 개발 환경의 로그인 정책이므로 같은 로그인 API를 일반 HTTP 클라이언트로도 호출할 수 있다.
로그인 실패와 JWT·권한 검사는 그대로 유지한다. 운영 계정을 개발 환경에서 사용하지 않는다.

BFF 연동 자체를 검증할 때는 내 PC Git Bash에서 다음처럼 실행하고,
`GATEWAY_BFF_INTERNAL_KEY`와 `GATEWAY_BFF_ALLOWED_PEERS`도 주입한다.

```bash
GATEWAY_BFF_LOGIN_MODE=bff ./gradlew.bat bootRun --no-daemon
```

기본 로그인 설정은 `bff`이며 `local`·`dev` 설정만 `direct`로 바꾼다.
개발 배포 워크플로는 `dev`·`direct`, EC2 운영 배포 워크플로는 `prod`·`bff`를 명시한다.
`prod`·`production`이 활성화된 상태에서 직접 로그인을 설정하면 기동을 거부한다.
환경 구분은 런타임 설정으로 수행하며 Git 브랜치명이나 요청의 Origin·Referer로 판단하지 않는다.
운영의 BFF 설정이 누락되면 로그인은 기존처럼 503으로 차단된다.
허용 피어·403/503·TLS 조건은 [BFF 운영 정책](docs/requirements.md#bff-인증과-배포-전-확인)을 따른다.

## 외부 JWKS 조회

비로그인 `GET /.well-known/jwks.json`은 Auth의 공개 JWKS를 전달한다.
Vercel의 Next.js 서버에는 `AUTH_JWKS_URL=https://api.pawintalk.com/.well-known/jwks.json`을 설정한다.
이 값은 Gateway 자체 검증용 `GATEWAY_AUTH_JWKS_URI`와 구분한다.
Auth 로그인 JWT 기능과 서비스 발견이 활성화되어야 한다.
오류·캐시 정책은 [서버별 라우팅](docs/requirements.md#서버별-라우팅)을 따른다.
배포 서버에 변경을 적용한 뒤 Vercel 서버에서 공개키 조회와 실제 로그인을 별도로 확인해야 한다.

## Auth의 Member 내부 API 호출

Auth 프로필 생성·닉네임 조회에는 `AUTH_GATEWAY_SHARED_SECRET`를 주입한다.
Auth는 `X-Auth-Service-Key`로 같은 전용 비밀값을 전달하며 Gateway가 경로별 권한의 60초 내부 JWT로 바꾼다.
키가 준비되지 않으면 해당 내부 API만 503으로 차단한다.
허용 경로·키 분리·오류와 Nginx HTTPS 배포 조건은 [서비스 인증 계약](docs/requirements.md#auth-서비스의-member-내부-api-호출-25)을 따른다.
Auth의 실제 가입 호출 전환은 Auth #40의 범위다.

내 PC의 Git Bash에서 JDK 17로 실행 JAR를 빌드한다.

```bash
export JAVA_HOME='C:/Program Files/Java/jdk-17'
./gradlew.bat clean bootJar --no-daemon
```
