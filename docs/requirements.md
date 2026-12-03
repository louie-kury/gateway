# Gateway 요구사항

## 목표와 범위

**기존 서비스 라우팅과 Swagger 집계를 유지하면서, Auth JWT를 검증하고 검증된 사용자 ID를 업무 서비스에 전달한다.** Auth는 자격 증명 검증과 토큰 발급, 업무 서비스는 업무별 인가를 담당한다.

연동 작업은 [이슈 #17](https://github.com/louie-kury/gateway/issues/17)에서 관리한다. BFF 전체 구현·토큰 갱신·로그아웃·세션 관리는 별도 작업이다. 문서 수정은 코드·설정 변경이나 미정 정책의 승인이 아니다.

## 현재 상태

2026-12-03 로컬 코드 기준이다. 개발 배포 서버의 실제 적용 상태는 별도 검증한다.

| 항목 | 확인한 상태 |
| --- | --- |
| 라우팅·Swagger | 아래 6개 업무 라우트와 서비스 문서 집계 구현 |
| Access JWT | `HmacAccessTokenVerifier`가 HMAC으로 검증. sub·loginId·jti·`type=access`·exp를 요구하며 issuer·audience·iat는 필수 검사하지 않음 |
| 폐기 | `RedisRevokedAccessTokenLookup`이 `auth:revoked:{jti}` 조회 |
| 신원 전달 | `AccessIdentityGatewayFilter`가 외부 신원 헤더를 제거하고 sub와 별도 내부 토큰을 설정. `Authorization`도 업무 서비스에 전달 |
| 로그인 | Access Token 없이 통과. Gateway의 BFF 인증·IP 검증/재설정 미구현 |
| 오류 | 폐기 조회부터 후속 필터까지의 오류를 일괄 401로 변환 |

Auth #35와 PR #36·#37은 `dev` 반영을 마쳤다. 사용자 확인 결과 G28에서 로그인 200/401·내부 JWKS·JWT 서명/클레임 검증을 통과한 뒤 `AUTH_LOGIN_JWT_ENABLED=false`로 복구했다. 이는 Auth 단독 검증이며 Gateway/BFF 연동 완료를 뜻하지 않는다.

인증 패키지 분리와 포트 기반 조립은 완료했으며 위 동작은 유지한다. HMAC 키 검증·키 분리·내부 TTL 검사는 `GatewayAuthenticationConfiguration`에서 수행한다. RS256·폐기 정책 변경·BFF 인증 구현은 아직 진행하지 않았다.

## 서버별 라우팅

기준은 `src/main/resources/application.yaml`이다. 기존 경로·서비스 대상·접두사 제거 동작을 인증 변경 후에도 보존한다.

| 서비스 | 외부 경로 | 전달 대상 | 서비스 내부 경로 |
| --- | --- | --- | --- |
| Auth | `/auth-service/api/auth/**` | `lb://auth-service` | `/api/auth/**` |
| Member | `/member-service/api/**` | `lb://member-service` | `/api/**` |
| Board | `/board-service/api/**` | `lb://board-service` | `/api/**` |
| Pet | `/pet-service/api/**` | `lb://pet-service` | `/api/**` |
| Media | `/media-service/api/**` | `lb://media-service` | `/api/**` |
| Comment | `/comment-service/api/**` | `lb://comment-service` | `/api/**` |

- `StripPrefix=1`로 첫 서비스명만 제거하고 Eureka를 통해 대상을 찾는다. HTTP 메서드·나머지 경로·쿼리·본문을 보존한다.
- discovery locator는 비활성화한다. 주석 처리된 Moderation·Notification·Matching·Clinic은 활성 라우트가 아니다.
- 라우트 존재와 익명 접근 허용은 별개다. 아래 예외 외 업무 요청은 인증한다.

### 공개 요청

인증 예외는 메서드와 접두사 제거 전 외부 경로를 함께 비교한다. 새 Auth API나 다른 서비스의 같은 이름 경로를 자동으로 공개하지 않는다.

| 메서드 | 경로 |
| --- | --- |
| POST | `/auth-service/api/auth/sign-up` |
| POST | `/auth-service/api/auth/login` |
| GET | `/board-service/api/boards` |
| GET | `/board-service/api/posts` |
| GET | `/board-service/api/posts/{postId}` |

공개 업무 요청도 외부 `X-Account-Id`·`X-Internal-Token`을 제거한다. 로그인은 사용자 Access Token의 예외이며 BFF 인증·IP 전달 요구사항까지 면제하는 것은 아니다. Swagger UI·서비스 문서·health 조회도 공개한다.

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
| 없는 클레임 | type·loginId·jti·sid |
| 내부 JWKS | http://auth-service:8080/.well-known/jwks.json |
| 활성화 | `AUTH_LOGIN_JWT_ENABLED=true`일 때 로그인과 JWKS를 함께 등록 |

위 값은 개발 전용이며 EC2 설정은 별도로 정한다. issuer는 식별값으로 JWKS 주소와 다르다. Gateway는 개인키를 보관하지 않는다. 현재 비활성화 상태에서 JWKS를 조회할 수 있다고 가정하지 않는다.

Auth 기준 문서는 [API](https://github.com/louie-kury/KJH-auth-service/blob/dev/docs/api.md#gateway-로그인jwks-인계-35)·[보안](https://github.com/louie-kury/KJH-auth-service/blob/dev/docs/security.md)·[검증](https://github.com/louie-kury/KJH-auth-service/blob/dev/docs/testing.md)·[배포](https://github.com/louie-kury/KJH-auth-service/blob/dev/README.md#개발-서버-pc-적용)다. 내 PC 경로는 `C:\Users\G24\Desktop\dev\KJH-auth-service`다. `dev` 문서는 바뀔 수 있으므로 적용 커밋을 기록한다.

## 인증 요구사항

### JWT와 사용자 ID

- 설정된 JWKS의 공개키로 RS256·kid·서명·issuer·audience·sub·iat·exp·만료를 검증한다. JWT가 제시한 임의 키 URL을 조회하지 않는다.
- Auth에 없는 클레임을 필수화하거나 Gateway에 맞춰 발급 계약을 임의로 바꾸지 않는다. 검증 불가능한 요청은 업무 서비스에 전달하지 않는다.
- 외부 신원 헤더를 제거하고 검증된 sub만 `X-Account-Id`로 전달한다. 중복 헤더도 제거하고 Gateway가 만든 값 하나로 재설정한다.
- WebFlux 이벤트 루프에서 동기 네트워크 호출이나 `block()`을 실행하지 않는다.

### 내부 토큰

`X-Internal-Token`은 Gateway→업무 서비스의 별도 계약이다. 현재 별도 HMAC 키로 sub·accountId·새 jti·iat·exp를 발급하며 TTL 기본값은 60초다. Access JWT 전환과 함께 키·서명·클레임·TTL을 임의로 변경하지 않는다.

업무 서비스의 실제 내부 토큰 검증·사용자 ID 일치 확인·직접 접근 제한과 `Authorization` 소비 코드를 확인한다. 내부 jti를 Auth 토큰 폐기 키로 대체하지 않는다.

### 로그인과 IP 전달

목표 경로는 BFF → Gateway → Auth다.

1. BFF는 외부 `X-Client-IP`를 제거하고 신뢰한 접속 경로에서 확인한 IP 하나를 전달한다. 토큰은 서버에 보관하고 브라우저에 반환하지 않는다.
2. Gateway는 BFF를 인증하고 중복 없는 IPv4·IPv6 리터럴 하나인지 검증한 뒤 `X-Client-IP`를 다시 설정한다. 임의의 `X-Forwarded-For`나 외부 헤더를 원본 IP 근거로 삼지 않는다.
3. Auth의 `AUTH_LOGIN_TRUSTED_PEERS`에는 실제로 직접 연결하는 Gateway 피어의 IP 또는 최소 CIDR을 지정한다. 호스트 이름·공유 네트워크 전체·/0을 사용하지 않는다.

Auth는 미신뢰 피어·누락/중복/잘못된 IP를 403으로 거부하며 로그인에서 실제 연결 IP로 대체하지 않는다. 신뢰 경로 준비 후에만 로그인을 활성화한다. Auth 피어 검증을 해제하거나 브라우저에 서버 비밀값을 전달해 우회하지 않으며 `X-Internal-Token`을 BFF 인증에 재사용하지 않는다.

## 구현 전 결정할 정책

다음 항목은 **미승인**이다. 영향받는 구현은 결정 후 진행한다.

| 항목 | 결정할 내용 |
| --- | --- |
| 폐기 | jti 없는 JWT와 기존 Redis 조회의 처리. 만료 기반 수용은 제안이며 즉시 차단을 보장하지 못한다. 조회를 임의로 제거하거나 sub·내부 jti로 대체하지 않는다. |
| HMAC 전환 | 기존 토큰 거부 또는 전환 기간과 호출자 영향. HMAC 거부도 아직 제안이다. |
| JWKS | 캐시 수명·알 수 없는 kid 재조회·동시 요청/조회 폭주 제한·연결/응답 제한시간·장애 시 기존 키 사용 여부 |
| 시간·클레임 | sub 형식·aud 수용 형식·iat/exp 형식과 관계·미래 발급 시각·허용 시계 오차 |
| 키 교체·폐기 | 신구 키 공존·캐시 전파·긴급 무효화의 허용 지연. active kid 하나로 고정하지 않는다. |
| 오류 | 토큰 오류 401·검증 의존 서비스 장애 503은 제안이다. 후속 업무 오류를 일괄 401로 바꾸지 않는다. |
| BFF | 인증 수단·헤더·전송 보호·허용 피어·비밀값 교체·실패 응답·원본 IP 신뢰 경로 |

정상 키 교체는 새 공개키 추가 → Gateway 반영 확인 → Auth 서명 키 전환 → 이전 토큰 수명·시계 오차·전파 시간 경과 후 이전 공개키 제거 순서다. Auth의 sid·세션 상태 확인은 후속 계약이며 현재 토큰에 적용하지 않는다.

## 검증 기준

아래는 완료 기준이며 현재 통과 기록이 아니다. 실행 명령과 결과 형식은 [개발 워크플로](workflow.md)를 따른다.

### 내 PC

| 검사 | 완료 조건 |
| --- | --- |
| 6개 라우트 | 각 서비스의 대표 요청이 올바른 대상·내부 경로로 전달되고 메서드·쿼리·본문과 공개/보호 구분이 유지됨 |
| Swagger | 목록·문서 중계·`servers` 접두사·UI 요청 경로 유지. 미등록 서비스·문서 하위 경로를 임의 공개하지 않음 |
| JWT | 생성한 RSA 키·모의 JWKS로 정상 계약 수용. 서명 변조·잘못된 알고리즘/kid/issuer/audience·누락/잘못된 필수 클레임·만료·시간 경계 거부 |
| 정책·장애 | 승인된 폐기·HMAC 전환·캐시·재조회·키 교체·JWKS 장애 정책 검증. 의존 서비스·후속 업무 오류가 인증 실패로 바뀌지 않음 |
| 신원 | 위조/중복 헤더 제거·검증된 sub 전달·내부 토큰 호환성 확인 |
| 로그인 | BFF 인증 실패와 누락/중복/잘못된 IP 거부, 정상 신뢰 경로에서 IP 재설정 |

### 배포 서버 G28

1. 실제 이미지·네트워크·설정과 Gateway의 직접 연결 피어를 확인한다. 신뢰 경로 준비와 Auth 측 승인 후 로그인을 활성화한다.
2. Gateway 내부 네트워크에서 공개 JWKS·kid를 확인하고, 합의한 격리 계정으로 정상 로그인 200·no-store와 잘못된 비밀번호 401을 확인한다. IP별 10초/3회 제한의 429를 구분한다.
3. 토큰은 외부 분석 사이트에 보내지 않고 메모리에서 검증한다. 보호 API의 사용자 ID·내부 토큰과 헤더 위조·미신뢰 피어/IP 거부를 확인한다.
4. 6개 서비스의 대표 API와 Swagger 중계를 확인한다. 서비스 미기동·연결 실패와 인증 실패를 구분하며 확인하지 못한 서비스는 미검증으로 남긴다.
5. 합의한 계정·발급 토큰·임시 접근 정리와 설정 복구를 수행한다.

Auth 단독 검증·Gateway 연동·실제 BFF 흐름을 구분한다. BFF가 없으면 합의된 테스트 호출자의 서버 간 검사로 기록하며 실제 BFF 연동 완료로 보고하지 않는다.
