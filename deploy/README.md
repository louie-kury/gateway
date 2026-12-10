# gateway 배포 가이드

외부 요청을 인증 서비스와 업무 서비스로 넘기는 입구입니다. 로그인 방식은 이 서비스의 환경이 결정합니다.

공통 절차는 [서비스별 배포 가이드](https://github.com/louie-kury/louie-kury-document/blob/dev/docs/deploy/서비스별-배포-가이드.md)에 있습니다.

## 이 서비스

| 항목 | 값 |
| --- | --- |
| 저장소 | `gateway` |
| Compose 서비스 이름 | `gateway` |
| 컨테이너 이름 | `gateway` |
| 이미지 | `DOCKER_USERNAME/gateway` 또는 변수 `IMAGE_REPOSITORY` |
| 포트 | 8080:8080 |
| 개발 배포 | `dev` 브랜치 push, Environment `dev` |
| 운영 배포 | `main` 브랜치 push, Environment `prod` |

## 설정을 바꾸는 방법

`deploy/service.yml` 에 컨테이너로 넣을 키를 적습니다. 값 자리는 `${변수이름}` 입니다. 배포할 때 GitHub Actions Environment `dev` 또는 `prod` 의 같은 이름 변수나 secret 이 그 자리에 들어갑니다. 비밀번호는 secret 으로 둡니다.

로컬 테스트는 저장소 루트의 `.env` 를 사용합니다. `.env.example` 을 `.env` 로 복사한 뒤 값을 채우고, 저장소 루트에서 다음을 실행합니다.

```bash
docker compose --env-file .env -f deploy/service.yml up
```

`.env` 는 커밋하지 않습니다. yml 에 `:-기본값` 이 있는 키는 `.env` 와 Actions 변수가 모두 없으면 그 기본값을 씁니다. `:?` 인 키는 값이 없으면 배포가 멈춥니다.

이 서비스의 필수 변수는 `SPRING_PROFILES_ACTIVE`, `GATEWAY_BFF_LOGIN_MODE`, `REDIS_PORT` 입니다. 개발 워크플로는 Environment Variables의 `REDIS_PORT`를 읽고, 운영은 Variables를 우선하며 기존 Secret도 지원합니다. 비밀값은 `DATA_SERVER_HOST`, `REDIS_PASSWORD`, `JWT_SECRET`, `AUTH_GATEWAY_SHARED_SECRET`, `INTERNAL_JWT_SECRET`으로 등록합니다.

`AUTH_GATEWAY_SHARED_SECRET`은 같은 환경의 Auth 설정과 같아야 합니다. `INTERNAL_JWT_SECRET`은 Gateway 내부 JWT를 검증하는 서비스의 키와 같아야 하며, 기존 `INTERNAL_AUTH_SECRET`을 대체합니다. 애플리케이션은 `INTERNAL_JWT_SECRET`이 없으면 기존 컨테이너 입력 `GATEWAY_INTERNAL_TOKEN_SECRET`도 읽어 팀 Compose와의 호환성을 유지합니다. 새 이름이 있으면 새 값을 우선합니다. Secret 등록만으로 실행 중인 컨테이너가 바뀌지 않으므로 배포 후 적용 여부를 확인합니다. 개발·운영 키는 분리하고, 운영 배포 전에도 `prod`에 두 Secret을 등록합니다. `AUTH_SESSION_INTERNAL_KEY`는 Gateway–Auth 세션 확인 전용 비밀값으로 같은 환경의 Auth 값과 같아야 하며, 없으면 배포가 실패합니다. 세션 확인 주소는 선택 변수 `GATEWAY_AUTH_SESSION_CHECK_URI`(기본 `http://auth-service:8080/internal/auth/sessions/check`)로 바꿀 수 있습니다. 운영에서 `http://` 주소는 Compose의 Auth 서비스인 `http://auth-service:8080`만 허용하며, 그 밖의 주소는 `https://`여야 합니다. 아니면 Gateway가 기동하지 않습니다. 운영 워크플로는 기존 컨테이너를 교체하기 전에 `prod`의 `AUTH_SESSION_INTERNAL_KEY`와 `GATEWAY_AUTH_SESSION_CHECK_URI`가 애플리케이션과 같은 조건(`https` 또는 `http://auth-service:8080`, 호스트 존재, userinfo·fragment 없음, 비어 있으면 기본 주소)인지 `.github/scripts/SessionCheckUriProbe.java`로 검사하고, 없으면 배포를 중단합니다.

선택 변수 `AUTH_LOGIN_JWT_ISSUER`, `AUTH_LOGIN_JWT_AUDIENCE`는 Auth의 발급값과 맞춥니다. 기본값은 각각 `https://auth.dev.pawintok.com`, `pawintok-gateway-dev`이며 운영에서는 운영 Auth 값으로 지정합니다. `GATEWAY_AUTH_JWKS_URI`의 기본값은 `http://auth-service:8080/.well-known/jwks.json`입니다.

배포는 이 저장소의 `deploy/service.yml` 만 사용하고, 네트워크 `louiekury-network` 에 붙습니다. 프로젝트 이름은 `deploy-service` 입니다. 바꾸려면 변수 `COMPOSE_PROJECT_NAME`, `DOCKER_NETWORK` 를 둡니다.

## 배포 확인

Actions 에서 개발 PC 배포 또는 운영 EC2 배포가 성공했는지 확인합니다. 실패 로그에는 비어 있는 키 이름만 나오고 값은 나오지 않습니다.
