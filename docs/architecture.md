# Gateway 아키텍처

[요구사항](requirements.md)을 핵사고날 아키텍처로 구현한다. 이 문서는 패키지 배치·코드 의존 방향·조립을 다룬다.

## 패키지 구조

[만들면서 배우는 클린 아키텍처 개정판 예제](https://github.com/wikibook/clean-architecture-2nd/tree/f6ca95d9cc31b6d25059f4a5b91cdfdd8872a22e/src/main/java/io/reflectoring/buckpal)의 adapter, `application.port.in`·out, `application.domain.model`·service 배치를 따른다. 예제의 JPA·트랜잭션·사용자 정의 어노테이션은 가져오지 않는다.

현재 소스는 src/main/java/com/example/gateway 아래 `config`와 `security`에 있다. `config`에는 구성·Swagger 컨트롤러·문서 조회가, `security`에는 인증 필터·토큰 검증/발급·Redis 폐기 조회가 함께 있다.

아래는 **목표 구조 예시**다. 루트 패키지와 단일 Gradle 모듈은 유지하며, 클래스명과 실제 이동 범위는 구현 전에 확정한다.

```text
com.example.gateway
├── GatewayApplication
├── config
│   ├── GatewayAuthProperties
│   ├── GatewayAuthenticationConfiguration
│   ├── LoadBalancedWebClientConfig
│   └── SwaggerUiConfiguration
├── adapter
│   ├── in.web
│   │   ├── AccessIdentityGatewayFilter
│   │   ├── ServiceApiDocsProxyController
│   │   └── SwaggerAggregationController
│   └── out
│       ├── jwt
│       │   ├── JwksAccessTokenVerifier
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
    │       └── RevokedAccessTokenLookup
    └── domain
        ├── model
        │   ├── AccessIdentity
        │   └── ForwardedIdentity
        └── service
            └── AuthenticateRequestService
```

폐기 조회 포트와 Redis 어댑터는 기존 책임의 배치 예시이며 유지·제거를 확정하지 않는다. [미정 정책](requirements.md#구현-전-결정할-정책)을 먼저 결정한다. Swagger·문서 조회 전체 재배치는 이슈 #17의 필수 범위가 아니다.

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

- `AccessIdentity`는 검증 결과, `ForwardedIdentity`는 사용자 ID와 내부 토큰을 전달하는 결과의 예시다. 실제 필드와 타입 수는 사용처에 맞춘다.
- 비동기 포트의 `Mono` 사용 여부와 Reactor 의존은 구현 시 명시한다. WebFlux 실행 기준은 [인증 요구사항](requirements.md#인증-요구사항)을 따른다.
- 서비스명 기반 부하 분산용 WebClient와 고정 내부 JWKS 주소 조회용 구성을 구분한다.
- 사용하지 않는 포트·빈 패키지·단순 위임 서비스·`common`을 미리 만들지 않는다. 문서 조회를 분리할 때 필요한 HTTP·서비스 발견 책임을 `adapter.out`에 배치한다.

## 요청 흐름

업무 요청의 목표 흐름은 입력 필터 → 입력 포트 → 서비스 → 출력 포트/어댑터 → 필터의 전달 헤더 설정 → 기존 Gateway 라우트다. 입력 포트는 인증 처리를 담당하고, 실제 경로 매칭·접두사 제거·부하 분산은 Spring Cloud Gateway에 맡긴다. 기존 라우트를 유스케이스나 컨트롤러로 다시 구현하지 않는다.

공개 요청·로그인 조건은 [요구사항](requirements.md#공개-요청)을 따른다. Swagger UI·문서 조회는 전용 WebFlux 구성·컨트롤러가 처리하므로 모든 요청이 GlobalFilter를 거친다고 가정하지 않는다.

## 전환과 테스트

- 변경하는 책임부터 옮기고 생성자 호출부·빈 등록·설정·중첩 타입·예외·테스트·문서를 함께 갱신한다. 기존 검증과 오류 처리를 보존한다.
- 테스트 패키지는 운영 코드 패키지를 따른다. 서비스는 포트 대체 구현, 어댑터는 기술 경계, 필터는 HTTP 상태·헤더·공개 경로를 검증한다.
- 컨텍스트·라우팅·Swagger 회귀 검사로 조립과 기존 경로를 확인한다. 구체적인 검사 항목은 요구사항의 검증 기준에 둔다.
