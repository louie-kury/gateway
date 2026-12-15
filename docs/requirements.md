# Gateway 요구사항

## 목표와 범위

**기존 서비스 라우팅과 Swagger 집계를 유지하면서, Auth JWT를 검증하고 검증된 사용자 ID를 업무 서비스에 전달한다.** Auth는 자격 증명 검증과 토큰 발급, 업무 서비스는 업무별 인가를 담당한다.

연동 작업은 [이슈 #17](https://github.com/louie-kury/gateway/issues/17)에서 관리한다. BFF 구현·Redis 세션·쿠키와 실제 브라우저부터의 전체 연동은 [frontend #6](https://github.com/louie-kury/frontend/issues/6)에서 별도로 진행한다. Gateway #17의 서버 간 검증은 실제 BFF 없이 합의된 테스트 호출자로 진행할 수 있다. Gateway의 로그아웃·갱신 전달 계약은 아래 #78·#81 절을 따른다. 실제 BFF 갱신·로그아웃 연동은 후속 작업이다. 아래 운영 정책은 사용자 승인 사항이며, 구현 반영 여부는 현재 상태와 구분한다.

## 현재 상태

2026-12-14 로컬 코드 기준이다. 개발 배포 서버의 실제 적용 상태는 별도 검증한다.

| 항목 | 확인한 상태 |
| --- | --- |
| 라우팅·Swagger | 아래 7개 업무 라우트와 서비스 문서 집계 구현 |
| Access JWT | `JwksAccessTokenVerifier`가 고정 JWKS의 RSA 공개키로 RS256·kid·서명·issuer·audience·sub·sid·iat·exp를 검증. 기존 HMAC 토큰은 거부 |
| 폐기 | jti 없는 Auth 토큰은 폐기 조회를 건너뜀. 기존 jti 조회 포트·Redis 어댑터는 보존 |
| 세션 확인 | 보호 요청마다 `AuthSessionCheckClient`가 Auth `POST /internal/auth/sessions/check`로 sub·sid 세션을 확인. 비활성 401, 확인 불가 503. 상세는 아래 세션 상태 확인 절 |
| 신원 전달 | `AccessIdentityGatewayFilter`가 외부 신원 헤더를 제거하고 sub와 별도 내부 토큰을 설정. `Authorization`도 업무 서비스에 전달 |
| 로그인 | 사용자 Access Token 예외 유지. local·dev는 직접 로그인, 기본·운영은 BFF 인증·IP 검사. 상세 정책은 아래 #27 절 참고 |
| 토큰 갱신 | 정확한 POST만 BFF 키·실제 연결 피어를 검증하고 Refresh Token 본문과 `Idempotency-Key`를 Auth에 전달. 상세는 아래 #81 절 참고 |
| 로그아웃 | 정확한 POST만 BFF 키·실제 연결 피어를 검증하고 Refresh Token 본문을 Auth에 전달. 사용자 Access Token·세션 검사와 Auth 내부 키 주입 없음. 상세는 아래 #78 절 참고 |
| 오류 | 잘못된 토큰은 401, JWKS 확인 장애·조회 제한은 503. 후속 서비스 응답·오류는 기존 처리로 전달 |

인증 패키지 분리와 포트 기반 조립, RS256/JWKS 검증과 jti 없는 토큰 처리를 구현했다. 내부 HMAC 키·TTL과 JWKS 설정의 유효성 검사는 `GatewayAuthenticationConfiguration`에서 수행한다. Gateway 측 BFF 로그인 인증·IP 검증/재설정을 구현했다. 실제 Auth·업무 서비스 연동과 배포 적용 상태는 별도 검증한다.

## 서버별 라우팅

기준은 `src/main/resources/application.yaml`이다. 기존 경로·서비스 대상·접두사 제거 동작을 인증 변경 후에도 보존한다.

| 서비스 | 외부 경로 | 전달 대상 | 서비스 내부 경로 |
| --- | --- | --- | --- |
| Auth | `/auth-service/api/auth/**` | `lb://auth-service` | `/api/auth/**` |
| Auth JWKS | `GET /.well-known/jwks.json` | `lb://auth-service` | `/.well-known/jwks.json` |
| Member | `/member-service/api/**` | `lb://member-service` | `/api/**` |
| Board | `/board-service/api/**` | `lb://board-service` | `/api/**` |
| Pet | `/pet-service/api/**` | `lb://pet-service` | `/api/**` |
| Media | `/media-service/api/**` | `lb://media-service` | `/api/**` |
| Comment | `/comment-service/api/**` | `lb://comment-service` | `/api/**` |
| Notification | `/notification-service/api/**` | `lb://notification-service` | `/api/**` |

- `StripPrefix=1`로 첫 서비스명만 제거하고 Eureka를 통해 대상을 찾는다. HTTP 메서드·나머지 경로·쿼리·본문을 보존한다.
- discovery locator는 비활성화한다. 주석 처리된 Moderation·Matching·Clinic은 활성 라우트가 아니다.
- 라우트 존재와 익명 접근 허용은 별개다. 아래 예외 외 업무 요청은 인증한다.

Auth JWKS 전용 라우트는 전역 `StripPrefix=1` 이후 `SetPath`로 원래 경로를 복원한다.
정확한 GET 경로만 매칭하며 마지막 슬래시·하위 경로·다른 메서드는 라우팅하지 않는다.
Auth 내부 API나 `/auth-service/.well-known/jwks.json`을 추가로 공개하지 않는다.
Auth의 상태·본문·Content-Type·Cache-Control을 그대로 전달하며 Gateway 캐시나 성공 대체 응답은 만들지 않는다.
Auth의 오류 상태·잘못된 JSON도 그대로 전달하므로 호출자는 성공 상태와 JWKS 구조를 모두 검증해야 한다.
서비스 발견 실패·연결 장애는 기존 Gateway 오류 처리에 따른 5xx이며 정상 JWKS로 변환하지 않는다.
Gateway 내부 JWT 검증용 키 캐시와 이 공개 프록시는 별개다.

### 공개 요청

인증 예외는 메서드와 접두사 제거 전 외부 경로를 함께 비교한다. 새 Auth API나 다른 서비스의 같은 이름 경로를 자동으로 공개하지 않는다.

| 메서드 | 경로 |
| --- | --- |
| GET | `/.well-known/jwks.json` |
| POST | `/auth-service/api/auth/sign-up` |
| POST | `/auth-service/api/auth/login` |
| POST | `/auth-service/api/auth/social/login` |
| POST | `/auth-service/api/auth/logout` (사용자 Access Token 예외, BFF 인증 필수) |
| POST | `/auth-service/api/auth/refresh` (사용자 Access Token 예외, BFF 인증 필수) |
| POST | `/auth-service/api/auth/signup/caregiver` |
| POST | `/auth-service/api/auth/signup/login-id/check` |
| POST | `/auth-service/api/auth/signup/nickname/check` |
| POST | `/auth-service/api/auth/signup/email/code` |
| POST | `/auth-service/api/auth/signup/email/verify` |
| POST | `/auth-service/api/auth/signup/email/proof/revoke` |
| POST | `/auth-service/api/auth/find-login-id` |
| POST | `/auth-service/api/auth/password-reset/code` |
| POST | `/auth-service/api/auth/password-reset/verify` |
| POST | `/auth-service/api/auth/password-reset/confirm` |
| GET | `/board-service/api/boards` |
| GET | `/board-service/api/categories` |
| GET | `/board-service/api/posts` |
| GET | `/board-service/api/posts/{postId}` |
| GET | `/member-service/api/members/{handle}` (선택 인증) |
| GET | `/member-service/api/members/{handle}/followers` (선택 인증) |
| GET | `/member-service/api/members/{handle}/following` (선택 인증) |
| GET | `/member-service/api/members/{handle}/follow-counts` (선택 인증) |
| GET | `/comment-service/api/**` (선택 인증) |
| GET | `/media-service/api/media/attachments` (선택 인증) |
| GET | `/media-service/api/media/{mediaId}/file` (UUID, 선택 인증) |

미디어 서비스가 게시글과 첨부 파일의 공개 여부를 확인한다.

소셜 로그인은 Auth가 공급자 토큰을 검증한다. 정확한 POST 경로만 사용자 Access Token 없이 허용하며,
일반 로그인 전용 BFF 인증·IP 정책의 적용 범위는 변경하지 않는다.

회원 공개 프로필·팔로워·팔로잉 목록·수는 비회원도 조회할 수 있다(Member #61). Bearer 토큰을 보내면 검증하고, 외부 신원 헤더는 제거한다.
`/member-service/api/members/me`, 프로필 수정, 팔로우·취소와 내부 API는 계속 보호한다. 인코딩·행렬 파라미터, 마지막 슬래시와 추가 하위 경로는 공개 예외가 아니다.

댓글 서비스 GET 요청은 비회원도 이용할 수 있다. Swagger에는 인증이 필수가 아닌 조회로 표시한다. Bearer 토큰을 보내면 보호 요청과 동일하게 검증한 뒤 사용자 신원을 전달한다. 유효하지 않은 토큰에는 인증 오류를 반환한다.

공개 업무 요청도 외부 `X-Account-Id`·`X-Internal-Token`을 제거한다. 로그인은 사용자 Access Token의 예외다. BFF 모드의 인증·IP 요구사항과 local·dev 직접 로그인 예외는 [환경별 로그인 정책](#개발-환경-직접-로그인-27)을 따른다. Swagger UI·서비스 문서·health 조회도 공개한다.

### Swagger 집계

- `/swagger-ui/index.html`에서 UI, GET `/swagger-services-config`에서 서비스 문서 목록을 제공한다.
- GET `/{serviceId}/api/docs`는 문서 카탈로그가 허용한 Eureka 서비스의 GET `/api/docs`를 조회한다. 임의 호스트로 프록시하지 않는다.
- OpenAPI의 `servers`를 `/{serviceId}`로 설정해 UI 요청도 기존 업무 라우트를 사용하게 한다. 서비스 명세를 Gateway에 중복 정의하지 않는다.
- 문서 공개는 업무 API나 Auth 내부 JWKS의 외부 공개를 의미하지 않는다.

## Auth의 현재 개발 계약

| 항목 | 계약 |
| --- | --- |
| 로그인 | 내부 POST `/api/auth/login`, JSON loginId·password |
| 응답 | 200, `Cache-Control: no-store`, `data.accessToken`·`data.refreshToken` |
| 서명·kid | RS256, 현재 auth-dev-01. 헤더 kid로 신뢰한 JWKS의 공개 RSA 키 선택 |
| issuer | https://auth.dev.example.invalid |
| audience | `gateway-dev`, 현재 aud 배열로 발급 |
| 사용자·시간 | sub는 `account.uuid` 문자열, iat·exp 포함, 수명 900초 |
| 없는 클레임 | type·loginId·jti |
| sid | Auth 세션 ID. Gateway 필수 클레임이며 세션 상태 확인에 사용 |
| 내부 JWKS | http://auth-service:8080/.well-known/jwks.json |
| 활성화 | `AUTH_LOGIN_JWT_ENABLED=true`일 때 로그인과 JWKS를 함께 등록 |

위 값은 개발 전용이며 EC2 설정은 별도로 정한다. issuer는 식별값으로 JWKS 주소와 다르다. Gateway는 개인키를 보관하지 않는다. 현재 비활성화 상태에서 JWKS를 조회할 수 있다고 가정하지 않는다.

Auth 기준 문서는 [API](https://github.com/louie-kury/KJH-auth-service/blob/dev/docs/api.md#gateway-로그인jwks-인계-35)·[보안](https://github.com/louie-kury/KJH-auth-service/blob/dev/docs/security.md)·[검증](https://github.com/louie-kury/KJH-auth-service/blob/dev/docs/testing.md)·[배포](https://github.com/louie-kury/KJH-auth-service/blob/dev/README.md#개발-서버-pc-적용)다. `dev` 문서는 바뀔 수 있으므로 적용 커밋을 기록한다.

## 인증 요구사항

### JWT와 사용자 ID

- 설정된 JWKS의 공개키로 RS256·kid·서명·issuer·audience·sub·iat·exp·만료를 검증한다. JWT가 제시한 임의 키 URL을 조회하지 않는다.
- Auth에 없는 클레임을 필수화하거나 Gateway에 맞춰 발급 계약을 임의로 바꾸지 않는다. 검증 불가능한 요청은 업무 서비스에 전달하지 않는다.
- 외부 신원 헤더를 제거하고 검증된 sub만 `X-Account-Id`로 전달한다. 중복 헤더도 제거하고 Gateway가 만든 값 하나로 재설정한다.
- WebFlux 이벤트 루프에서 동기 네트워크 호출이나 `block()`을 실행하지 않는다.

### 내부 토큰

**기준: Gateway의 현재 구현과 사용자 승인 사항.** Auth·Gateway가 정의한 공통 인증 계약에 업무 서비스가 맞춘다. Media의 기존 검증 구현에 맞추려고 Gateway의 키 해석·알고리즘·TTL을 바꾸지 않는다. 이 절이 Gateway→업무 서비스 내부 토큰의 단일 계약이며 Auth가 발급하는 RS256 Access Token, BFF 전용 비밀값, 향후 Gateway–Auth 전용 비밀값과 구분한다.

#### 전달 헤더와 발급 설정

| 항목 | 공통 규격 |
| --- | --- |
| 사용자 ID | 검증한 Auth JWT의 sub 문자열을 `X-Account-Id` 하나로 전달한다. 현재 Auth 발급값은 account.uuid다. |
| 내부 토큰 | `X-Internal-Token` 하나에 서명한 compact JWT를 전달한다. Bearer 접두사를 붙이지 않는다. |
| 외부 입력 | 외부 `X-Account-Id`·`X-Internal-Token`은 중복을 포함해 제거한다. 인증된 요청과 토큰을 검증한 선택 인증 요청에만 Gateway 신원 헤더를 설정한다. |
| 키 설정 | Gateway의 `gateway.auth.internal-token-secret`, 배포 환경변수 `INTERNAL_JWT_SECRET`을 사용한다. 수신 서비스도 동일한 키 바이트로 검증한다. 실제 비밀값은 승인된 서버 설정으로 주입하고 문서·이슈·로그에 기록하지 않는다. |
| 키 해석 | 설정 문자열을 그대로 UTF-8 바이트로 변환한다. Base64 디코딩이나 trim을 하지 않는다. Base64처럼 보이는 문자열도 문자열 자체의 UTF-8 바이트를 사용한다. |
| 키 길이 | UTF-8 변환 후 최소 32바이트다. 글자 수가 아닌 바이트 수이며 길이만으로 난수 품질을 보장하지 않는다. 안전하게 생성한 전용 비밀값을 사용한다. |
| TTL | `gateway.auth.internal-token-ttl`의 기본값과 현재 운영 기준은 60초다. 현재 설정 검증 범위는 양수·최대 5분(300초)이며 null이면 60초를 사용한다. JWT 시각은 초 단위이고 소수초 설정은 별도로 제한하지 않으므로 운영 인계 값은 현재의 60초를 유지한다. 임의로 수명을 늘리지 않는다. |
| 대상 결정 | Gateway가 실제 선택한 `lb://서비스명` 라우트의 서비스명을 사용한다. 외부 Host·헤더·경로 접두사로 추측하지 않는다. 보호 요청에서 대상을 확인할 수 없으면 발급·전달 전에 503으로 차단한다. |
| Authorization | 기존 Auth Access Token 전달을 유지한다. 내부 HMAC 토큰과 혼용하지 않으며 각 서비스의 실제 소비 코드를 확인한다. |

#### 서명 알고리즘

현재 구현은 `Keys.hmacShaKeyFor(UTF-8 바이트)`와 JJWT 0.12.6의 `signWith(key)`를 사용한다. 키 길이에 따른 발급 알고리즘은 다음과 같으며 HS256으로 고정하지 않는다.

| UTF-8 키 바이트 수 | 발급 알고리즘 |
| --- | --- |
| 32 미만 | 설정 오류로 기동 거부 |
| 32 이상 48 미만 | HS256 |
| 48 이상 64 미만 | HS384 |
| 64 이상 | HS512 |

수신 서비스는 동일한 키 해석과 위 선택 규칙에 맞춰 서명을 검증한다. JWT 헤더가 제시한 알고리즘만 믿고 허용 범위를 넓히거나 임의의 키·키 URL을 선택하지 않는다. none·RS256 등 이 내부 계약 밖의 알고리즘은 허용하지 않는다. 키 또는 JWT 라이브러리를 변경할 때는 발급 알고리즘과 수신 검증의 호환성을 다시 확인한다.

#### 필수 클레임

2026-12-04 승인으로 기존 사용자 식별·시간 클레임에 발급자·서비스별 대상을 추가했다.

| 클레임 | 발급값·의미 |
| --- | --- |
| iss | 고정 문자열 `gateway` |
| aud | 실제 대상 서비스 하나를 담은 배열. 예: `["media-service"]`. 서비스명은 위 서버별 라우팅 표의 전달 대상과 일치한다. |
| sub | 검증된 Auth 사용자 ID 문자열 |
| accountId | sub와 같은 사용자 ID 문자열 |
| jti | 내부 토큰 발급마다 새로 생성한 UUID |
| iat | Gateway가 발급한 UTC 시각, JWT NumericDate(Unix 초) |
| exp | iat에 설정 TTL을 더한 만료 시각, JWT NumericDate(Unix 초) |

Auth가 현재 발급하지 않는 type·loginId·sid를 내부 토큰의 필수 조건으로 추가하지 않는다. 내부 jti는 Auth Access Token 폐기 키나 Auth/BFF 세션 ID를 대체하지 않는다.

#### 수신 서비스 검증과 인수 기준

- 외부가 보낸 사용자 ID를 그대로 신뢰하지 않는다. 허용된 호출 경로와 네트워크 접근 제한을 확인한다.
- 두 신원 헤더가 각각 하나인지 확인하고, 동일한 키 해석·알고리즘으로 서명을 검증한다.
- 필수 클레임, `iss=gateway`, 자신의 서비스 하나와 일치하는 aud, 만료와 올바른 시간 순서를 검증한다. 현재 기본 발급 수명 60초와 설정상 최대 300초를 구분하며 허용된 발급 범위를 수신 측 임의의 상한으로 축소하지 않는다.
- sub·accountId·`X-Account-Id`가 같은 사용자 ID인지 검증한다. 다른 서비스용 토큰·위조/만료 토큰·누락/중복 헤더·신원 불일치를 거부한다.
- 인증된 사용자 ID를 실제 업무 인가에 사용한다. 로그인 여부만으로 리소스 소유권을 허용하지 않는다.
- 정상 발급 토큰 수용과 위 거부 조건을 테스트한다. 실제 업무 서비스 수신 검증과 직접 접근 제한을 확인하기 전에는 Gateway의 발급·전달 테스트만으로 전체 연동 완료를 선언하지 않는다.

#### Media에 전달할 차이

아래는 2026-12-03에 확인한 Media dev `ea5c49d`와의 비교다. Media 코드·설정은 수정하지 않으며 담당자에게 이 공통 계약에 맞춘 반영을 요청한다.

| 항목 | Gateway 공통 계약 | 확인한 Media 요구와의 차이 |
| --- | --- | --- |
| 키 해석 | 문자열 그대로 UTF-8, 최소 32바이트 | Base64 디코딩한 정확히 32바이트를 요구하므로 수정 요청 대상 |
| 알고리즘 | 키 길이에 따라 HS256·HS384·HS512 | HS256만 허용하므로 수정 요청 대상 |
| TTL | 기본 60초, 설정상 최대 300초 | 기본 60초는 일치한다. Media의 최대 60초 제한은 공통 허용 범위와 다르므로 수정 요청 대상 |
| iss·aud | gateway·대상 서비스 하나 | Gateway의 승인된 클레임 추가로 Media의 기존 발급자·대상 요구와 일치 |
| 사용자 ID | sub·accountId·X-Account-Id 일치 | 기존 Media의 일치 검사를 유지 |

구현 근거는 [키·TTL 검증](../src/main/java/com/example/gateway/config/GatewayAuthenticationConfiguration.java), [토큰 발급](../src/main/java/com/example/gateway/adapter/out/jwt/HmacInternalTokenIssuer.java), [라우트·헤더 처리](../src/main/java/com/example/gateway/adapter/in/web/AccessIdentityGatewayFilter.java)다. Media의 실제 반영·배포·수신 호환성은 별도 확인한다.

### 로그인과 IP 전달

운영 목표 경로는 BFF → Gateway → Auth다. local·dev 직접 로그인은 [개발 환경 예외](#개발-환경-직접-로그인-27)를 따른다.

1. BFF는 외부 `X-Client-IP`를 제거하고 신뢰한 접속 경로에서 확인한 IP 하나를 전달한다. 토큰은 서버에 보관하고 브라우저에 반환하지 않는다.
2. Gateway는 BFF를 인증하고 중복 없는 IPv4·IPv6 리터럴 하나인지 검증한 뒤 `X-Client-IP`를 다시 설정한다. 임의의 `X-Forwarded-For`나 외부 헤더를 원본 IP 근거로 삼지 않는다.
3. Auth의 `AUTH_LOGIN_TRUSTED_PEERS`에는 실제로 직접 연결하는 Gateway 피어의 IP 또는 최소 CIDR을 지정한다. 호스트 이름·공유 네트워크 전체·/0을 사용하지 않는다.

Auth는 미신뢰 피어·누락/중복/잘못된 IP를 403으로 거부하며 로그인에서 실제 연결 IP로 대체하지 않는다. 신뢰 경로 준비 후에만 로그인을 활성화한다. Auth 피어 검증을 해제하거나 브라우저에 서버 비밀값을 전달해 우회하지 않으며 `X-Internal-Token`을 BFF 인증에 재사용하지 않는다.

## Auth 서비스의 Member 내부 API 호출 (#25)

Member `29344e1`의 [API 계약](https://github.com/louie-kury/KJH-member-service/blob/29344e1/docs/api.md)에 맞춘다.
Auth #40의 가입 연동은 후속 작업이며, 사용자 프로필 GET·PATCH 인증과 구분한다.

| 메서드·외부 경로 | 내부 JWT scope |
| --- | --- |
| `POST /member-service/api/internal/profiles/{accountId}` | `profiles:create` |
| `DELETE /member-service/api/internal/profiles/{accountId}` | `profiles:withdraw` (#48) |
| `GET /member-service/api/internal/nicknames/availability?nickname=Hello` | `nicknames:read` |

- Auth는 각 요청의 `X-Auth-Service-Key`에 전용 비밀값 하나를 전달한다. Gateway 설정은
  `gateway.auth-service.key`, 환경변수는 `AUTH_GATEWAY_SHARED_SECRET`다.
- 비밀값은 공백·쉼표 없는 출력 가능한 ASCII 32바이트 이상으로 정하며 BFF 키·내부 JWT 서명 키와 분리한다.
  설정이 없거나 빈 문자열이면 기동을 유지하고 허용된 내부 요청만 503으로 거부한다.
  주입한 값의 형식이 잘못됐거나 다른 키를 재사용하면 기동을 거부한다.
- 설정이 준비됐지만 요청 키가 누락·불일치·중복이면 403이다. 일반 사용자 Access JWT는 이 자격을 대신하지 못한다.
- 생성·탈퇴 정리 accountId는 표준 UUID 형식이어야 한다. 허용하지 않은 내부 경로·메서드·UUID 형식과
  인코딩·matrix parameter·점 경로·중복/끝 슬래시 등 경로 변형은 403으로 거부한다.
- 실제 선택된 라우트가 `lb://member-service`가 아니거나 확인할 수 없으면 503이다.
  서비스 자격으로 다른 서비스나 사용자 `/members/me`에 접근할 수 없다.
- 서비스 키는 모든 업무 요청에서 제거한다. 서비스 요청의 외부 `X-Account-Id`, `X-Internal-Token`,
  `Authorization`을 제거하고 Gateway가 서명한 `X-Internal-Token` 하나만 설정한다.
  HTTP 메서드·쿼리·본문, 기존 `StripPrefix=1`과 Member의 응답 상태·본문은 유지한다.
  탈퇴 정리는 본문 없는 요청이며 Member 응답(`204`·`400`·`401`·`403`·`503`)을 그대로 Auth에 전달한다.
  Auth는 `204`만 정리 완료로 판단한다.

서비스 JWT는 기존 내부 HMAC 서명 키의 UTF-8 바이트와 JJWT 알고리즘 선택을 그대로 사용한다.
`iss=gateway`, `sub=auth-service`, `aud=["member-service"]`, 새 UUID인 `jti`, 현재 UTC 시각인 `iat`,
`exp=iat+60초`와 경로별 scope 하나를 담는다. `accountId` 클레임은 넣지 않는다.
서비스 JWT 수명은 사용자 `internal-token-ttl` 설정과 무관하게 60초로 고정한다.
Gateway가 요청마다 발급하며 별도 저장·토큰 발급 API는 두지 않는다. 토큰과 실제 비밀값은 기록하지 않는다.

### 전송 보호와 배포 인계

Auth는 Nginx의 HTTPS 주소로 호출하며 HTTPS는 기존 Nginx에서 종료한다.
Gateway는 HTTP로 전달됐다는 이유만으로 거부하거나 외부 `Forwarded`·`X-Forwarded-Proto`를 신뢰해
HTTPS 여부를 판정하지 않는다. 로컬 HTTP 검증과 배포 HTTPS 검증을 구분한다.
배포 담당자는 Nginx→Gateway 구간의 보호 방식과 Gateway 직접 접근 제한을 확인해야 한다.
이 구현에 Nginx·Compose·배포 설정 변경은 포함하지 않는다.

### 검증 항목

서비스 키 정상·누락·불일치·중복·미설정, 두 경로의 최소 scope·60초 수명·HMAC 호환성,
외부 신원 헤더 제거, 잘못된 대상 라우트·경로 변형 차단을 검사한다.
실제 Gateway 라우트를 거쳐 생성 본문·닉네임 쿼리·접두사 제거와 응답 전달을 확인하며,
기존 RS256 사용자 인증의 GET·PATCH와 서비스 자격의 상호 접근 거부를 회귀 검사한다.
실제 Member·MongoDB 검사와 모의 후속 HTTP 서버 검사는 구분한다.
Auth #40의 실제 가입 호출, 배포 Nginx HTTPS와 직접 접근 제한은 별도 확인한다.

## 인증 운영 정책

**승인 완료.** 토큰·JWKS·인증 오류 구분과 Gateway 측 BFF 로그인 인증·IP 전달을 구현했다. 실제 BFF·TLS 경로 준비와 배포 검증은 별도다. Auth의 현재 발급 계약을 따르며, 일시 장애를 잘못된 로그인으로 처리하지 않는다. 다음 값은 개발 환경의 초기 운영 기준이다.

### 토큰과 JWKS

| 항목 | 적용 정책 |
| --- | --- |
| 기존 HMAC 토큰 | RS256 전환 후 거부한다. 두 검증 방식을 병행하지 않으며 기존 사용자는 한 번 재로그인한다. |
| jti 없는 토큰 | 현재 Auth 계약대로 서명·클레임·만료로 검증한다. 기존 jti 조회는 이 토큰에 적용하지 않으며 Redis 코드의 삭제·정리는 별도 수정 범위에서 다룬다. |
| 시계 오차 | 30초를 허용한다. iat·exp는 필수이며 시간 순서와 미래 발급 시각도 검사한다. |
| JWKS 캐시 | 성공적으로 조회한 키를 5분간 사용한다. 유효한 캐시에 해당 kid가 있으면 JWKS 장애 중에도 검증한다. 캐시 만료 후 조회에 실패하면 오래된 키로 허용하지 않는다. |
| 키 재조회 | 캐시에 없는 kid는 새 JWKS 조회 후 판단한다. 동시에 들어온 조회는 합치며, Gateway 인스턴스별 전체 조회를 30초에 최대 1회로 제한한다. |
| 조회 제한시간 | 연결 1초, 조회 전체 2초. 자동 재시도는 하지 않는다. |
| 초기 기동 | Auth 로그인·JWKS가 비활성화돼도 Gateway의 라우팅·Swagger는 기동한다. 필요한 키가 없는 보호 요청은 503으로 차단한다. |

정상 키 교체는 **새 공개키 추가 → Gateway 반영 확인 → Auth 서명 키 전환 → 이전 토큰 수명·시계 오차·전파 시간 경과 후 이전 키 제거** 순서다. active kid 하나만 고정하지 않는다.

캐시 때문에 Auth에서 제거한 키가 최대 5분간 Gateway에 남을 수 있다. 긴급 폐기 때는 캐시를 비우는 운영 절차가 필요하다. 이는 서명 키 폐기이며 개별 사용자 토큰의 즉시 차단과는 다르다.

### 오류와 사용자 경험

| 상황 | Gateway 동작 | 사용자 영향 |
| --- | --- | --- |
| Access Token 없음 | 401 LOGIN_REQUIRED | 로그인이 필요합니다. |
| 서명·필수 클레임이 유효한 만료 토큰 | 401 ACCESS_TOKEN_EXPIRED | 로그인이 만료되었습니다. 다시 로그인해 주세요. |
| 잘못된 서명·클레임·헤더 형식, 기존 HMAC 토큰 | 401 ACCESS_TOKEN_INVALID | 로그인 정보를 확인할 수 없습니다. 다시 로그인해 주세요. |
| jti 폐기 조회에서 폐기 확인 | 401 ACCESS_TOKEN_REVOKED | 종료된 로그인입니다. 다시 로그인해 주세요. |
| 세션 확인 active=false, 새 로그인으로 종료 | 401 SESSION_REPLACED | 다른 곳에서 새로 로그인해 현재 로그인이 종료되었습니다. |
| 세션 확인 active=false, 로그아웃·회원탈퇴로 종료 | 401 SESSION_LOGGED_OUT | 로그아웃된 로그인입니다. 다시 로그인해 주세요. |
| 세션 확인 active=false, Refresh Token 재사용 탐지 | 401 SESSION_COMPROMISED | 보안을 위해 로그인이 종료되었습니다. 다시 로그인해 주세요. |
| 세션 확인 active=false, 세션 절대 만료 | 401 SESSION_EXPIRED | 로그인 유지 기간이 끝났습니다. 다시 로그인해 주세요. |
| 세션 확인 active=false, 부재·불일치·알 수 없는 사유 | 401 SESSION_INVALID | 로그인 상태를 확인할 수 없습니다. 다시 로그인해 주세요. |
| 새 JWKS 조회 성공 후에도 kid가 없음 | 401 | 신뢰할 수 없는 키의 토큰으로 판단한다. |
| 조회 제한·조회 장애로 최신 키를 확인하지 못함 | 503 | 잘못된 토큰으로 단정하지 않는다. BFF는 이 장애만으로 로그인 상태를 삭제하지 않는다. |
| JWKS 장애지만 유효한 캐시에 키가 있음 | 캐시로 검증 계속 | 서명·클레임이 유효하면 요청을 처리한다. |
| 후속 업무 서비스 오류 | 업무 서비스 응답 유지 | 일괄 401로 바꾸지 않는다. |

Gateway가 직접 거부하는 인증·접근 요청은 `Content-Type: application/json`과
`{"code":"오류 코드","message":"안내 문구"}`를 반환한다. 업무 서비스의 오류 본문은 변경하지 않는다.
토큰 없음과 잘못된 Authorization 형식·중복은 구분한다. 만료 예외에서도 서명 검증된 클레임의
issuer·audience·sub·iat·exp·nbf 조건을 확인하며, 변조나 클레임 오류를 단순 만료로 안내하지 않는다.

| 상황 | 상태 / code | message |
| --- | --- | --- |
| 로그인 경로 변형·직접 피어 확인 불가 | 403 LOGIN_REQUEST_NOT_ALLOWED | 허용된 로그인 경로와 요청 환경을 확인해 주세요. |
| BFF 자격·피어·IP 검증 실패 | 403 BFF_ACCESS_DENIED | 허용된 로그인 요청이 아닙니다. 서비스 관리자에게 문의해 주세요. |
| 내부 서비스 자격 검증 실패 | 403 SERVICE_ACCESS_DENIED | 서비스 간 인증에 실패했습니다. 연동 설정을 확인해 주세요. |
| 내부 API 경로·메서드 거부 | 403 INTERNAL_API_ACCESS_DENIED | 이 경로 또는 요청 방식으로는 내부 API에 접근할 수 없습니다. |
| BFF·내부 서비스 인증 설정 미준비 | 503 SERVICE_AUTH_UNAVAILABLE | 서비스 인증 설정이 준비되지 않아 요청을 처리할 수 없습니다. |
| JWKS 인증 확인 장애·재조회 제한, Redis 폐기 조회 연결·시간 초과, 세션 확인 장애(비밀값 미설정·Auth 비정상 응답·연결 실패·시간 초과·해석 불가) | 503 AUTH_SERVICE_UNAVAILABLE | 로그인 상태를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요. |
| 내부 토큰 발급 대상 라우트 확인 불가 | 503 SERVICE_ROUTING_UNAVAILABLE | 요청을 처리할 서비스 정보를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요. |

서버 간 접근 거부 응답에는 실제 키·토큰·허용 IP 목록을 노출하지 않는다.
일반 사용자의 업무 권한·소유권 인가는 업무 서비스에서 수행한다.
Redis 폐기 조회의 연결·시간 초과만 인증 확인 장애로 변환한다. 조회 실패를 미폐기로 간주하지 않으며,
프로그래밍 오류·후속 서비스 오류는 이 변환 범위에 포함하지 않는다. jti 없는 토큰은 Redis를 조회하지 않는다.

BFF 인증과 IP 검증은 서버 간 처리로 사용자에게 추가 입력을 요구하지 않는다. 503에서 로그인 상태를 유지하는 동작은 별도 BFF 구현·연동 시에도 지켜야 한다.

서비스 문서 중계도 같은 JSON 오류 형식을 사용한다. 발견된 서비스 목록에 없는 대상과 실제 문서 부재는
404로 구분하고, 조회 전체에 5초 제한을 적용한다. 연결·서비스 사용 불가는 503,
후속 비정상 응답·빈 성공 본문·본문 크기 제한 초과·본문 수신 중 연결 종료는 502,
연결·읽기·전체 조회 시간 초과는 504다.
후속 응답의 오류 본문과 내부 연결 주소는 노출하지 않는다. 문서 본문 보정 실패 시 원문을 전달하는
기존 동작은 유지하며, 예상하지 못한 프로그래밍 오류를 문서 부재로 바꾸지 않는다.

| 상태 / code | message |
| --- | --- |
| 404 API_DOCS_NOT_FOUND | 요청한 서비스의 API 문서를 찾을 수 없습니다. |
| 502 API_DOCS_BAD_GATEWAY | API 문서 서비스에서 정상적인 응답을 받지 못했습니다. |
| 503 API_DOCS_UNAVAILABLE | API 문서 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요. |
| 504 API_DOCS_TIMEOUT | API 문서 조회 시간이 초과되었습니다. 잠시 후 다시 시도해 주세요. |

Access Token 수명은 Auth 발급 계약을 따른다. Gateway의 갱신 전달은 아래 #81 절을 따르며, NextAuth 갱신 호출과 Access Token 수명 15분 복원은 프런트엔드·Auth 후속 작업이다. Gateway 변경만으로 전체 갱신 연동 완료를 선언하지 않는다. 로그아웃·회원탈퇴·새 로그인으로 종료된 세션은 아래 세션 상태 확인으로 즉시 차단한다.

### 세션 상태 확인

계약 원문은 KJH-auth-service `docs/api.md`의 "세션 상태 확인 API"다. Gateway 구현은 다음과 같다([어댑터](../src/main/java/com/example/gateway/adapter/out/http/AuthSessionCheckClient.java)).

| 항목 | 구현 |
| --- | --- |
| 호출 시점 | JWT 검증과 jti 폐기 조회 통과 뒤, 내부 토큰 발급 전. 공개 경로·Swagger·health는 호출하지 않음 |
| 요청 | `POST` `gateway.auth.session-check-uri`(기본 `http://auth-service:8080/internal/auth/sessions/check`), JSON `accountId`=sub·`sessionId`=sid |
| 호출 인증 | `X-Auth-Internal-Key`에 `AUTH_SESSION_INTERNAL_KEY`. BFF–Gateway 비밀값과 분리 |
| 시간 제한 | 연결 200ms, 전체 500ms. 자동 재시도 없음, 연결 재사용 |
| 캐시 | 사용하지 않음. 매 보호 요청에서 확인 |
| 응답 처리 | 200 active=true 통과, 200 active=false 401(reason을 code로 사용), 그 밖의 결과 503 |

Gateway와 Auth는 같은 호스트의 내부 Docker 네트워크로 통신하므로 운영에서는 Compose의 Auth 서비스 주소 `http://auth-service:8080`만 HTTP로 허용하고, 그 밖의 주소는 HTTPS여야 한다. 다른 HTTP 주소(`localhost` 포함)는 Gateway가 기동하지 않는다. local·dev·docker 프로필은 내 PC 실행을 위해 HTTP 주소를 제한하지 않는다. 운영 워크플로도 컨테이너 교체 전에 같은 조건으로 검사한다. 같은 호스트 여부와 Auth 포트 비공개는 Compose 배포 설정으로 보장하며 애플리케이션은 확인하지 않는다. Auth는 포트를 외부에 공개하지 않고, 같은 네트워크의 다른 호출자는 전용 비밀값으로 거부한다. Auth를 다른 호스트로 분리하면 이 구간에 TLS를 적용해야 한다(#53).

### BFF 인증과 배포 전 확인

BFF 모드는 **전용 비밀값 + 허용 피어 + TLS로 보호된 경로**를 사용한다. 헤더는 `X-BFF-Internal-Key`로 하고, 업무 서비스 내부 토큰과 향후 Gateway–Auth 비밀값을 재사용하지 않는다. 비밀값은 승인된 서버 설정으로 주입하고 브라우저에 전달하지 않는다.

#### 개발 환경 직접 로그인 (#27)

로그인 정책은 `gateway.bff.login-mode`(`GATEWAY_BFF_LOGIN_MODE`)로 선택한다.
기본값은 `bff`이며 공통 `local`·`dev` 프로필에서만 기본값을 `direct`로 바꾼다.
로컬 실행은 기본 프로필 `local`을 사용한다. PC 개발 배포는 `dev`·`direct`, EC2 운영 배포는
`prod`·`bff`를 배포 워크플로에서 명시한다. 브랜치명으로 런타임 정책을 추측하지 않는다.

`direct`는 실제 활성·기본 프로필에 `local` 또는 `dev`가 있어야 한다.
`prod` 또는 `production` 프로필이 함께 있으면 설정 오류로 기동을 거부한다.
알 수 없는 모드도 기동을 거부한다. 운영 기본 정책과 BFF 인증 실패 응답은 유지한다.

개발 직접 로그인은 각 PC의 로컬 실행과 PC 개발 배포에 대한 원격 테스트를 모두 지원한다.
정확한 `POST /auth-service/api/auth/login`에서만 BFF 비밀값·허용 피어 검사를 생략하고,
Auth의 계정·비밀번호 검증과 응답을 그대로 전달한다. 경로 변형 차단은 유지한다.
직접 연결 피어가 없거나 확인되지 않으면 403이다. `X-Client-IP`는 실제 피어 주소 하나로 덮어쓰며,
외부의 중복 IP·BFF 키·Forwarded 계열 헤더로 원본 IP를 선택하지 않는다. BFF 비밀 헤더는 제거한다.
개발 프록시를 거치면 해당 프록시가 직접 피어로 관찰된다. 이 정책으로 실제 BFF의 IP 전달을 검증했다고 보지 않는다.

이 모드는 Swagger 여부를 검사하지 않으며 일반 HTTP 클라이언트도 로그인할 수 있다.
개발 환경에서 토큰을 받아 다른 서비스 API를 검증하기 위한 승인된 예외다.
실제 BFF의 세션·쿠키·토큰 보관과 운영 TLS 검증을 대체하지 않는다.

Gateway는 중계한 서비스 문서에 공통 HTTP Bearer 스키마 `accessToken`을 추가하고,
기존 사용자 Access Token 보호 정책과 같은 메서드·경로에 적용한다. 공개 로그인·가입 경로는
Bearer를 요구하지 않으며 Member 내부 서비스 인증 계약은 변경하지 않는다.
Swagger의 Authorize에 Access Token 문자열을 입력하면 같은 Gateway의 서비스 API 요청에서 공유한다.
토큰은 페이지 메모리에만 보관하고 외부 호스트·API 문서·로그인 요청에는 공유 토큰을 추가하지 않는다.
새로고침·Logout 시 공유 토큰을 제거하며 실제 비밀값·토큰을 문서·로그에 기록하지 않는다.

#### BFF 모드의 검증

Gateway의 적용 대상은 정확한 `POST /auth-service/api/auth/login`이다. Auth가 같은 로그인으로 해석할 수 있는 인코딩·matrix parameter·점 경로·중복/끝 슬래시 변형은 403으로 차단한다. 다른 공개/보호 경로의 Access JWT 정책은 유지한다.

Gateway는 `GATEWAY_BFF_INTERNAL_KEY`와 `GATEWAY_BFF_ALLOWED_PEERS`를 주입받는다. 전용 비밀값은 공백·쉼표 없는 출력 가능한 ASCII 32바이트 이상이며 업무 서비스 내부 토큰 키와 달라야 한다. 허용 피어는 쉼표로 구분한 정확한 IPv4·IPv6 목록으로 제한하며 호스트명·CIDR·포트·zone ID는 받지 않는다. 비밀값이나 피어 목록이 누락되면 Gateway 기동을 유지하고 로그인만 503으로 차단한다. 값이 주입됐지만 형식이 잘못되거나 내부 토큰 키를 재사용하면 기동 시 설정 오류로 거부한다.

`server.forward-headers-strategy=none`으로 직접 연결 피어를 유지하며 `native`·`framework` 재설정은 기동 시 거부한다. 직접 연결 주소를 바꾸는 별도 프록시 처리기를 추가하지 않는다. `X-BFF-Internal-Key`·`X-Client-IP`는 각각 값 하나만 허용한다. 클라이언트 IP는 DNS 조회 없이 IPv4·IPv6 리터럴로 검증하며 쉼표 목록·포트·CIDR·zone ID·괄호·공백은 거부한다. 검증한 IP만 하나로 재설정하고 BFF 비밀 헤더는 모든 업무 라우트에서 제거한다.

| 상황 | Gateway 응답 |
| --- | --- |
| BFF 비밀값 또는 허용 피어 목록 미준비 | 로그인 503, 다른 라우트·Swagger 유지 |
| 미허용/확인 불가 피어, 비밀값 오류, 헤더 누락·중복, 잘못된 IP | 403, 상세 실패 원인 미노출 |
| 정상 BFF 로그인 | 검증한 IP와 기존 경로·본문으로 Auth에 전달하고 Auth 응답 유지 |

### BFF Refresh Token 갱신 전달 (#81)

정확한 `POST /auth-service/api/auth/refresh`만 BFF 비밀값과 실제 연결 피어 IP로 인증한다. `gateway.bff.login-mode=direct`에서도 필수이며, 사용자 Access Token 검증과 세션 상태 확인을 요구하지 않는다. 누락·만료·잘못된 형식의 `Authorization`은 정상 BFF 요청을 막지 않는다.

| 항목 | 계약 |
| --- | --- |
| 전달 | 기존 `auth-service` 라우트와 `StripPrefix=1`로 Auth `POST /api/auth/refresh`에 JSON 본문 `{"refreshToken":"…"}`과 `Idempotency-Key` 헤더를 그대로 전달 |
| BFF 검증 | 키 누락·불일치·중복과 미허용·확인 불가 피어는 403 `SERVICE_ACCESS_DENIED`, BFF 키·허용 피어 설정 미준비는 503 `SERVICE_AUTH_UNAVAILABLE`. 전달된 IP 헤더로 피어를 판정하지 않음 |
| 경로·라우트 | 원본 경로가 정확히 일치해야 하며 경로 변형은 403. 정확한 경로의 다른 메서드는 Access Token 예외가 아님. `lb://auth-service`가 아니거나 라우트가 없으면 503 `SERVICE_ROUTING_UNAVAILABLE` |
| 헤더 | 외부 `X-BFF-Internal-Key`·`X-Auth-Internal-Key`·`Authorization`·`X-Account-Id`·`X-Internal-Token`·`X-Auth-Service-Key`·`X-Client-IP` 제거. Auth 내부 키를 주입하지 않으며 `AUTH_SESSION_INTERNAL_KEY`도 갱신의 준비 조건이 아님 |
| 응답·실패 | Auth의 200 새 토큰, 401 세션 종료 사유와 400·413·415·503 등의 상태·본문·응답 헤더를 그대로 전달. 연결 실패·응답 유실은 5xx로 처리하며 자동 재시도하지 않음 |
| 상태·동시 요청 | 토큰 검증·Rotation·재사용 탐지와 동시 요청 처리는 Auth가 담당. Gateway는 상태를 저장하거나 요청을 합치지 않음 |
| 비밀값 | Refresh Token·Access Token·BFF 및 Auth 비밀키를 로그에 남기지 않음 |

Auth의 [갱신 계약](https://github.com/louie-kury/KJH-auth-service/blob/dev/docs/api.md)을 따른다. 같은 토큰의 재시도는 재사용으로 판정되어 세션이 종료될 수 있다. 같은 작업 키의 60초 재응답은 Auth 후속 작업이며, `Idempotency-Key` 전달만으로 안전한 재시도를 보장하지 않는다. NextAuth 갱신 호출과 Access Token 수명 15분 복원도 별도 후속 작업이다.

### BFF Refresh Token 로그아웃 전달 (#78)

정확한 `POST /auth-service/api/auth/logout`만 BFF 비밀값과 실제 연결 피어 IP로 인증한다. `gateway.bff.login-mode=direct`에서도 생략하지 않으며 전달된 IP 헤더는 피어 판정에 사용하지 않는다. 사용자 Access Token과 세션 상태 확인은 요구하지 않는다. `Authorization`이 누락·만료·잘못된 형식이어도 정상 BFF 요청의 전달을 막지 않는다.

| 항목 | 계약 |
| --- | --- |
| 전달 | 기존 `auth-service` 라우트와 `StripPrefix=1`로 Auth `POST /api/auth/logout` 호출. JSON 본문 `{"refreshToken":"…"}`을 그대로 전달 |
| 책임 | Refresh Token의 형식·유효성 검증과 해당 세션 종료는 Auth가 담당. Gateway는 세션 저장·삭제와 자동 재시도를 추가하지 않음 |
| 헤더 | 외부 `X-BFF-Internal-Key`·`X-Auth-Internal-Key`·`Authorization`·`X-Account-Id`·`X-Internal-Token`·`X-Auth-Service-Key`·`X-Client-IP` 제거. Auth 내부 키를 주입하지 않으며 `AUTH_SESSION_INTERNAL_KEY`도 로그아웃의 준비 조건이 아님 |
| 응답 | Auth의 상태·본문·`Cache-Control` 유지. 연결 실패·응답 유실은 기존 Gateway 오류 처리의 5xx이며 성공으로 변환하지 않음 |
| 비밀값 | Refresh Token·Access Token·BFF 및 Auth 비밀키를 로그에 남기지 않음 |

| 상황 | Gateway 응답 |
| --- | --- |
| BFF 비밀값 또는 허용 피어 목록 미준비 | 503 `SERVICE_AUTH_UNAVAILABLE` |
| BFF 키 누락·불일치·중복, 미허용·확인 불가 피어 | 403 `SERVICE_ACCESS_DENIED` |
| 정규화하면 로그아웃이 되는 경로 변형(마지막 슬래시·행렬 파라미터·중복 슬래시·인코딩·점 경로 등) | 403 `SERVICE_ACCESS_DENIED` |
| 일치한 라우트가 `lb://auth-service`가 아님 | 503 `SERVICE_ROUTING_UNAVAILABLE` |
| 다른 메서드·유사 경로 | 로그아웃의 Access Token 예외를 적용하지 않고 기존 인증 규칙 유지 |

Auth의 로그아웃 내부 키 검사 제외는 [Auth #97](https://github.com/louie-kury/KJH-auth-service/issues/97), NextAuth의 Refresh Token·BFF 키 전송과 Auth 호출 실패 시 세션 처리 정책은 프런트엔드 후속 작업이다. Auth 검사 제거 전에 실제 배포 환경의 직접 접근 제한을 확인해야 한다. 기존 BFF 세션 API와 내부 세션 확인의 Auth 내부 키 계약은 유지하며, 이 Gateway 변경만으로 전체 로그아웃 연동 완료를 선언하지 않는다. Auth의 중복 로그아웃·새 세션 보존 동작은 변경하지 않는다.

### BFF 세션 보관 API

계약 원문은 KJH-auth-service `docs/api.md`의 "BFF 서버 세션 보관 API"다. 프런트 서버가 사설 Redis 대신 Gateway를 거쳐 Auth에 세션을 저장·조회·삭제한다.

| 항목 | 규칙 |
| --- | --- |
| 대상 | `POST` `/auth-service/api/auth/bff-sessions`, `/bff-sessions/read`, `/bff-sessions/delete` 세 경로만. 기존 `auth-service` 라우트와 `StripPrefix=1`을 재사용 |
| 호출자 인증 | 로그인과 같은 BFF 비밀값·허용 피어 검사. 사용자 Access Token은 요구하지 않으며 `login-mode`가 `direct`여도 검사를 생략하지 않음 |
| Auth 호출 인증 | 외부 `X-Auth-Internal-Key`는 모든 요청에서 제거. 인증된 세 요청이 `auth-service` 라우트로 갈 때만 `AUTH_SESSION_INTERNAL_KEY`를 설정 |
| 그 밖의 헤더 | `X-BFF-Internal-Key`와 신원 헤더 제거. `X-Client-IP`는 전달하지 않음 |
| 응답 | Auth의 상태·본문·`Cache-Control`을 바꾸지 않음 |

| 상황 | Gateway 응답 |
| --- | --- |
| BFF 비밀값·허용 피어·Auth 내부 키 중 하나라도 미준비 | 503 `SERVICE_AUTH_UNAVAILABLE` |
| 미허용 피어, 비밀값 오류·누락·중복, 정규화 전후가 다른 경로(`//`, `%2F` 등) | 403 `SERVICE_ACCESS_DENIED` |
| 일치한 라우트가 `lb://auth-service`가 아님 | 503 `SERVICE_ROUTING_UNAVAILABLE`, Auth 내부 키 미전달 |
| 세 경로 이외의 메서드·경로 | 기존 인증 규칙 적용 |

BFF 비밀값은 Auth 내부 키와 달라야 하며, 같으면 기동 시 설정 오류로 거부한다.

TLS로 보호된 경로는 배포에서 확인한다. `Forwarded`나 `X-Forwarded-Proto`를 근거로 TLS 보호가 준비됐다고 판단하지 않는다.

배포 전 다음 입력과 절차를 확인한다. 준비되지 않은 로그인 경로를 먼저 활성화하지 않는다.

- 실제 BFF 피어·원본 IP 전달 경로·TLS 종료 위치
- Auth가 직접 관찰하는 Gateway 피어와 `AUTH_LOGIN_TRUSTED_PEERS`
- BFF 비밀값의 주입·교체 절차와 위 403/503 응답 계약의 실제 BFF 반영
- 긴급 키 폐기 시 Gateway 캐시 초기화 절차
- 업무 서비스의 내부 토큰 검증과 `Authorization` 소비 여부

## 검증 기준

아래는 완료 기준이며 현재 통과 기록이 아니다. 실행 명령과 결과 형식은 [개발 워크플로](workflow.md)를 따른다.

### 기능별 기준

| 검사 | 완료 조건 |
| --- | --- |
| 공개 JWKS | 익명 GET의 경로·JSON·캐시 헤더 전달, 위조 신원 헤더 제거, 다른 메서드·유사 경로 미공개, Auth 오류·연결 종료·잘못된 JSON의 성공 대체 없음 |
| 7개 라우트 | 각 서비스의 대표 요청이 올바른 대상·내부 경로로 전달되고 메서드·쿼리·본문과 공개/보호 구분이 유지됨 |
| Swagger | 목록·문서 중계·`servers` 접두사·UI 요청 경로 유지. 미등록 서비스·문서 하위 경로를 임의 공개하지 않음 |
| JWT | 생성한 RSA 키·모의 JWKS로 정상 계약 수용. 서명 변조·잘못된 알고리즘/kid/issuer/audience·누락/잘못된 필수 클레임·만료·시간 경계 거부 |
| 정책·장애 | 위 운영값의 시간 경계·동시 조회·재조회 제한·캐시 만료·키 교체를 검증. 키 확인 불가 503과 조회 후 미등록 kid 401을 구분하고, 유효한 캐시는 장애 중에도 사용 |
| 신원 | 위조/중복 헤더 제거·검증된 sub 전달·내부 토큰 호환성 확인 |
| 로그인 | 테스트 호출자로 BFF 인증 실패와 누락/중복/잘못된 IP 거부, 정상 신뢰 경로에서 IP 재설정. 실제 BFF 연동과 503 시 세션 유지 검증은 frontend #6에서 수행 |
| 로그아웃 | Access Token 누락·만료와 무관한 정상 BFF 전달, direct 모드의 동일 검증, 키 누락·불일치·중복·미허용 피어 403, BFF 설정 미준비 503, 경로 변형·다른 메서드의 예외 우회 차단, JSON 본문·헤더 제거·Auth 내부 키 미주입, Auth 응답 유지·연결 실패·응답 유실의 성공 대체 및 재시도 없음. 로그인·BFF 세션·보호 API 회귀 유지 |

### 배포 환경 연동

인증 연동 변경 시 기존 배포 경로에서 정상 로그인 200·no-store, 잘못된 비밀번호 401, 보호 API의 토큰 누락·변조 거부와 정상 토큰의 사용자 ID 전달을 확인한다. Auth의 IP별 10초/3회 제한이 적용되는 요청은 429와 인증 실패를 구분한다. 라우팅·Swagger 변경 시 영향받는 서비스의 대표 요청과 문서 중계를 확인한다.

토큰은 외부 분석 사이트에 보내지 않는다. 서비스 미기동·연결 실패와 인증 실패를 구분하고, 확인하지 못한 서비스는 미검증으로 남긴다. Auth 단독 검증·Gateway 연동·실제 BFF 흐름을 구분하며, 테스트 호출자로 검사한 결과를 실제 BFF 연동 완료로 보고하지 않는다. 외부 연동에 사용한 계정·발급 토큰·임시 접근은 합의된 범위에서 정리한다.
