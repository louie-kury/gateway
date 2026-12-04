# skill-up-gateway

통과 순서는 [게이트웨이 동작](../docs/architecture/gateway-flow.md)에 정리했다.

Swagger UI는 t3large Compose에서 `http://localhost:8080/swagger-ui/index.html`로 연다. Eureka에 등록된 서비스의 문서는 Gateway에서 `GET /{서비스명}/api/docs`, 서비스에서 `GET /api/docs`로 조회한다. 예를 들어 `GET /board-service/api/docs`는 게시판 명세를 반환하고, Swagger UI에서 실행하는 요청에는 `/board-service` 접두사가 붙는다. 각 문서의 인증은 `accessToken` 하나로 맞추고, Authorize에 넣은 값은 다른 서비스로 바꿔도 유지된다. 인증이 필요한 API를 실행하면 그 토큰이 `Authorization`으로 전달된다. 문서 조회와 `/swagger-ui/**`, `/actuator/health`는 로그인 없이 열린다.

업무 API의 외부 경로는 `/{서비스명}/api/...`이며 로컬 Gateway 주소는 `http://localhost:8080`이다. 예를 들어 `GET /board-service/api/boards`는 `lb://board-service`의 `GET /api/boards`로 전달한다. 모든 업무 서비스에서 첫 번째 서비스명만 제거한다. 인증 요청 `POST /auth-service/api/auth/login`은 컨트롤러의 `POST /api/auth/login`으로 전달한다. Eureka 관리 화면은 `http://localhost:8761`이다.

토큰 없이 허용하는 요청은 `POST /auth-service/api/auth/sign-up`, `POST /auth-service/api/auth/login`, `GET /board-service/api/boards`, `GET /board-service/api/posts`, `GET /board-service/api/posts/{postId}`다. 다른 업무 요청은 액세스 토큰을 검증한다.

게이트웨이는 서명, 만료, `type=access`, Redis 키 `auth:revoked:{jti}`를 확인한다. 폐기된 토큰은 거절한다. 클라이언트가 보낸 `X-Account-Id`와 `X-Internal-Token`은 버리고, 토큰의 `sub`(account uuid)로 다시 넣는다. `X-Internal-Token`은 액세스 토큰 비밀과 다른 HS256 비밀로 서명하며 claim은 `accountId`, `jti`, `iat`, `exp`(약 60초)다. 다운스트림은 이 서명이 맞을 때만 `X-Account-Id`를 신뢰한다. 평문 헤더만으로 회원을 조회하지 않게 하려는 것이다. 직접 호출로 식별 키를 바꿀 수 없기 때문이다.

비밀키는 `application-local.yaml`에 둔다. 저장소에는 `application-local.example.yaml`만 있고, 그 값은 로컬 개발 전용(dev-only)이다.

```powershell
copy application-local.example.yaml application-local.yaml
.\gradlew.bat bootRun
```

서비스별 경로는 application.yaml의 routes에 명시한다. 도메인 서비스가 해당 ID로 Eureka에 등록되면 Gateway가 인스턴스를 찾는다. Swagger UI의 요청도 같은 서비스 접두사를 사용한다. 서비스 간 직접 호출은 각 서비스의 내부 경로를 사용한다.
