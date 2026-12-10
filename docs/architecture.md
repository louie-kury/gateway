# Gateway 아키텍처

[요구사항](requirements.md)을 핵사고날 아키텍처로 구현한다. 이 문서는 패키지 배치·코드 의존 방향·조립을 다룬다.

## 패키지 구조

[만들면서 배우는 클린 아키텍처 개정판 예제](https://github.com/wikibook/clean-architecture-2nd/tree/f6ca95d9cc31b6d25059f4a5b91cdfdd8872a22e/src/main/java/io/reflectoring/buckpal)의 adapter, `application.port.in`·out, `application.domain.model`·service 배치를 따른다. 예제의 JPA·트랜잭션·사용자 정의 어노테이션은 가져오지 않는다.

인증 코드는 아래 구조로 분리했다. 필터는 입력 포트를 호출하고 서비스가 검증·폐기 조회·내부 토큰 발급을 조율한다. Access JWT는 RS256/JWKS로 검증하고 업무 서비스용 내부 HMAC 토큰 계약은 유지한다. Swagger 구성·컨트롤러·문서 조회는 기존 `config`에 유지한다.

현재 구조는 다음과 같다. 루트 패키지와 단일 Gradle 모듈을 유지한다.

```text
com.example.gateway
├── GatewayApplication
├── config
│   ├── GatewayBffProperties
│   ├── GatewayBffConfiguration
│   ├── GatewayAuthProperties
│   ├── GatewayAuthenticationConfiguration
│   ├── LoadBalancedWebClientConfig
│   ├── SwaggerUiConfiguration
│   ├── ServiceApiDocsCatalog
│   ├── ServiceApiDocsProxyController
│   └── SwaggerAggregationController
├── adapter
│   ├── in.web
│   │   ├── BffLoginGatewayFilter
│   │   └── AccessIdentityGatewayFilter
│   └── out
│       ├── http
│       │   └── AuthSessionCheckClient
│       ├── jwt
│       │   ├── JwksAccessTokenVerifier
│       │   ├── JwksPublicKeyProvider
│       │   └── HmacInternalTokenIssuer
│       └── redis
│           └── RedisRevokedAccessTokenLookup
└── application
    ├── port
    │   ├── in
    │   │   └── AuthenticateRequestUseCase
    │   └── out
    │       ├── VerifyAccessTokenPort
    │       ├── IssueInternalTokenPort
    │       ├── RevokedAccessTokenLookup
    │       └── CheckSessionPort
    └── domain
        ├── model
        │   ├── AccessIdentity
        │   ├── ForwardedIdentity
        │   ├── InvalidAccessTokenException
        │   └── AccessTokenVerificationUnavailableException
        └── service
            └── AuthenticateRequestService
```

폐기 조회 포트와 Redis 어댑터는 보존하며 jti 없는 RS256 토큰은 해당 조회를 건너뛴다. RS256 전환 시 jti 없는 토큰의 처리는 [승인된 운영 정책](requirements.md#인증-운영-정책)을 따른다. Swagger·문서 조회 전체 재배치는 이슈 #17의 필수 범위가 아니다.

## 책임과 의존 방향

| 위치 | 책임 |
| --- | --- |
| `adapter.in.web` | HTTP 입력·응답, 공개 경로 판단, Bearer 추출, 신원 헤더 변경. 입력 포트를 호출한다. |
| `application.port.in` | 호출자가 사용할 유스케이스 인터페이스 |
| `application.domain.service` | 입력 포트를 구현하고 검증·승인된 폐기 정책·내부 토큰 발급을 출력 포트로 조율 |
| `application.domain.model` | 검증된 신원과 전달 결과. JWT·WebFlux·Redis 객체를 포함하지 않는다. |
| `application.port.out` | JWT 검증·내부 토큰 발급·폐기 조회 등 외부 기능의 계약 |
| `adapter.out` | 출력 포트 구현. JWT 라이브러리·JWKS 조회/캐시·Redis·외부 HTTP·서비스 발견 처리 |
| `config` | 환경 설정 바인딩과 빈 조립, Gateway·WebClient·Swagger 구성 |

입력 어댑터 → 입력 포트 ← 서비스 → 출력 포트 ← 출력 어댑터 방향으로 의존한다. 모델·포트·서비스는 adapter·`config`를 참조하지 않으며 HTTP·Redis·JWT 라이브러리 자료형은 어댑터에서 변환한다.

- `AccessIdentity`는 accountId·선택적인 tokenId 검증 결과, `ForwardedIdentity`는 사용자 ID와 내부 토큰 전달 결과다.
- 인증 입력 포트·Access Token 검증 포트·폐기 조회 포트는 `Mono`로 결과를 반환한다. 애플리케이션은 Reactor에 의존하며 Spring WebFlux·JWT·Redis 자료형은 사용하지 않는다. 내부 토큰 발급은 동기 서명이다. WebFlux 실행 기준은 [인증 요구사항](requirements.md#인증-요구사항)을 따른다.
- 서비스명 기반 부하 분산용 WebClient와 고정 내부 JWKS 주소 조회용 구성을 구분한다.
- 사용하지 않는 포트·빈 패키지·단순 위임 서비스·`common`을 미리 만들지 않는다. 문서 조회를 분리할 때 필요한 HTTP·서비스 발견 책임을 `adapter.out`에 배치한다.

## 요청 흐름

업무 요청의 목표 흐름은 입력 필터 → 입력 포트 → 서비스 → 출력 포트/어댑터 → 필터의 전달 헤더 설정 → 기존 Gateway 라우트다. 입력 포트는 인증 처리를 담당하고, 실제 경로 매칭·접두사 제거·부하 분산은 Spring Cloud Gateway에 맡긴다. 기존 라우트를 유스케이스나 컨트롤러로 다시 구현하지 않는다.

`BffLoginGatewayFilter`는 신원 필터보다 먼저 실행한다. HTTP 경계에서 로그인 BFF의 직접 연결 피어·전용 비밀값·단일 클라이언트 IP를 검사하고 비밀 헤더를 제거한다. 설정 바인딩·조립과 잘못된 설정의 차단은 BFF 전용 config가 담당한다. 실제 BFF 구현과 TLS·Auth 피어 준비는 별도 배포 작업이며 [BFF 운영 정책](requirements.md#bff-인증과-배포-전-확인)을 따른다.

공개 요청·로그인 조건은 [요구사항](requirements.md#공개-요청)을 따른다. Swagger UI·문서 조회는 전용 WebFlux 구성·컨트롤러가 처리하므로 모든 요청이 GlobalFilter를 거친다고 가정하지 않는다.

## 전환과 테스트

- 변경하는 책임부터 옮기고 생성자 호출부·빈 등록·설정·중첩 타입·예외·테스트·문서를 함께 갱신한다. 기존 검증과 오류 처리를 보존한다.
- 테스트 패키지는 운영 코드 패키지를 따른다. 서비스는 포트 대체 구현, 어댑터는 기술 경계, 필터는 HTTP 상태·헤더·공개 경로를 검증한다.
- 컨텍스트·라우팅·Swagger 회귀 검사로 조립과 기존 경로를 확인한다. 구체적인 검사 항목은 요구사항의 검증 기준에 둔다.

JWKS 어댑터는 고정 주소 조회·키 선택·캐시·동시 조회 통합을 담당하고 검증기는 서명·클레임을 검증한다. 키 확인 장애는 도메인 예외로 전달하며 입력 필터가 인증 실패 401과 장애 503을 구분한다. 후속 서비스 실행은 인증 오류 변환 범위 밖에 둔다. 운영값은 [인증 운영 정책](requirements.md#인증-운영-정책)을 따른다.

인증 필터는 선택된 Gateway 라우트의 부하 분산 대상 서비스명을 입력 포트로 전달하고 인증 서비스가 내부 토큰 발급 포트까지 전달한다. 발급기는 고정 발급자와 해당 서비스 하나를 대상으로 서명한다. 도메인 서비스와 포트에는 Gateway Route·URI 자료형을 전달하지 않는다. 외부 헤더를 대상 선택 근거로 사용하지 않으며 상세 규격은 [내부 토큰 계약](requirements.md#내부-토큰)을 따른다.

## Auth 서비스 인증

`AccessIdentityGatewayFilter`가 Member 내부 요청을 사용자 인증보다 먼저 분기한다.
HTTP 경로·메서드·대상 라우트 검사와 헤더 제거는 필터가 맡는다.
`AuthenticateAuthServiceUseCase`를 구현한 `AuthenticateAuthService`는 전용 자격을 검증하고
`IssueAuthServiceTokenPort`로 토큰을 발급한다. 사용자 인증 포트와 구분하며
`HmacInternalTokenIssuer`가 같은 서명 키로 두 출력 포트를 구현한다.
`GatewayAuthServiceProperties`·`GatewayAuthServiceConfiguration`에서 설정 검증과 조립을 담당한다.
호출 자격 실패와 설정 부재는 각각 도메인 예외로 전달하고 필터에서 403·503으로 변환한다.
후속 서비스 오류는 이 예외 처리 범위 밖에서 전달한다.
세부 계약은 [Auth 서비스 인증](requirements.md#auth-서비스의-member-내부-api-호출-25)을 따른다.
