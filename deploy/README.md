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

파일을 올려 바꾸려면 `deploy/dev.env` 또는 `deploy/prod.env` 를 수정하고 해당 브랜치에 푸시합니다. 비밀값은 적지 않습니다.

GitHub Actions 변수로 바꾸려면 저장소 Settings, Environments, `dev` 또는 `prod` 에서 변수 `SERVICE_ENV` 에 `KEY=VALUE` 줄을 넣습니다. 같은 키는 파일보다 이 값이 우선합니다. 한 키만 바꾸려면 변수 `SPRING_PROFILES_ACTIVE`, `GATEWAY_BFF_LOGIN_MODE` 를 같은 Environment 에 만듭니다. 개별 변수가 `SERVICE_ENV` 보다 우선합니다.

비밀값 이름은 `DATA_SERVER_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `JWT_SECRET`, `INTERNAL_AUTH_SECRET` 입니다. Environment secret 또는 같은 이름의 변수로 둡니다. 아직 없으면 개발 기계는 `DEV_SECRETS_FILE`, 없으면 `DEV_COMPOSE_DIR/.env` 에서 읽습니다. 운영 기계는 `PROD_SECRETS_FILE`, 없으면 `PROD_COMPOSE_DIR/.env` 입니다. 비어 있어도 되는 값은 없음 입니다.

배포 워크플로는 공용 `docker-compose.yml` 을 읽지 않습니다. 이 저장소의 `deploy/service.yml` 만 사용하고, 네트워크 `louiekury-network` 에 붙습니다. 프로젝트 이름은 `deploy-service` 입니다. 바꾸려면 변수 `COMPOSE_PROJECT_NAME`, `DOCKER_NETWORK` 를 둡니다.

## 배포 확인

Actions 에서 개발 PC 배포 또는 운영 EC2 배포가 성공했는지 확인합니다. 실패 로그에는 비어 있는 키 이름만 나오고 값은 나오지 않습니다.
