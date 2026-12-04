# Gateway 개발 워크플로

코드·문서·설정 변경에 적용한다. 수정 범위와 보안 규칙은 [AGENTS.md](../AGENTS.md), Git 명명·게시·머지 절차는 [Git 규칙](git.md)을 따른다.

## 작업 순서

1. 저장소 루트·원격·브랜치·작업 트리를 확인하고 이슈를 지정한다. 새 작업은 로컬 `dev`를 원격과 동기화한 뒤 최신 `dev`에서 작업 브랜치를 만든다. 같은 이슈는 기존 브랜치에서 이어간다.
2. 이슈 번호·프로젝트 절대 경로·브랜치·전체 수정 범위·예상 커밋 단위·검증 방법을 보고하고 승인받는다. 수정 직전에 이슈 작업 브랜치인지 확인하며 `dev`·`main`에서는 직접 수정하지 않는다.
3. 관련 코드·호출부·테스트·설정을 확인하고 구현한다. 중요한 미정 정책은 결정 후 진행하며, 동작 변경과 관련 테스트·fixture·문서를 함께 맞춘다.
4. [리뷰 기준](git.md#pr-리뷰)으로 자체 검토하고 [완료 기준](requirements.md#검증-기준)을 검사한다. 실패 원인을 구분하고 수정한 검사를 다시 실행한다.
5. 커밋 단위로 결과를 보고한다. 구현 계획은 먼저 JWT 검증·신원 전달과 라우팅 회귀 검사, 다음으로 계약이 확정된 Gateway 측 BFF 인증·IP 전달을 나눠 검토한다. BFF 전체 구현은 포함하지 않는다.

조회·설계만 할 때는 이슈·브랜치 준비를 생략할 수 있다. 그 외 절차 예외는 사용자의 명시적 요청과 근거를 남긴다. 수정 범위 승인은 준비 절차 생략 승인이 아니다. 분기·충돌은 강제 초기화하지 않고 처리 방안을 확인한다.

## 커밋과 보고

커밋은 독립적으로 검토·되돌릴 수 있게 나누고 동작 변경과 해당 테스트를 함께 담는다. **사용자 요청 전에는 커밋하지 않는다.** 실행 전 대상·메시지·검증 결과를 보고하고 실행 후 실제 메시지와 범위를 확인한다.

결과는 검사 / 환경·이미지 digest·시각 / 기대 결과 / 관찰 결과 / 통과·실패·미실행 / 미실행 사유로 기록한다. 커밋 해시·연결 경로·남은 범위를 함께 보고하며 민감정보는 기록하지 않는다.

## 내 PC 검증

내 PC(G24)의 PowerShell에서 실행한다. Java toolchain과 현재 CI는 JDK 17 기준이며 Gradle 실행 환경은 저장소 Wrapper 요구사항도 확인한다.

```powershell
Set-Location -LiteralPath 'C:\Users\G24\Desktop\dev\gateway'
.\gradlew.bat test
```

패키징까지 검사할 때는 내 PC의 같은 위치에서 실행한다. 현재 CI와 같은 검사 범위다.

```powershell
.\gradlew.bat clean test bootJar --no-daemon
```

새 비단순 로직에는 테스트나 자체 검사를 남긴다. 문서만 변경하면 링크·내용·diff를 검사한다. 외부 연동 검사는 연결 대상을 먼저 확인하고 단위 검사와 구분한다. 배포 DB에 fixture를 넣거나 기존 데이터를 임의로 삭제하지 않는다.

## 환경과 개발 배포

| 구분 | 위치 |
| --- | --- |
| 내 PC G24 | `C:\Users\G24\Desktop\dev\gateway` |
| 내 PC 참고 Compose | `C:\Users\G24\Desktop\dev\compose\compose\docker-compose.yml` |
| 배포 서버 G28 Compose | `C:\Users\G28\Desktop\docker-compose` |
| 개발 Eureka | http://192.168.10.137:8761/ |
| 개발 Gateway Swagger | http://192.168.10.137:8080/swagger-ui/index.html |

작업 브랜치 → 검증·커밋 → `dev` PR·머지 → G28 검증 순서다. `main` 머지와 EC2 배포는 별도 단계다. 현재 CI는 `dev` push 후 개발 배포를 호출하므로 머지 전에 실제 워크플로·Runner·이미지·Compose 대상을 확인한다. 내 PC 참고 Compose로 배포 서버 적용 상태를 단정하지 않는다.

Auth 설정 변경은 해당 저장소 지침과 별도 승인을 따른다. 검증 전 임시 계정·발급 토큰·접근 정리와 설정 복구 절차를 정하고, [배포 서버 검사](requirements.md#배포-서버-g28)로 연동을 확인한다.

G28 관리 접속이 없을 때는 `inspect-dev.yml`의 읽기 전용 점검을 사용한다. #17 작업 브랜치에서 이 워크플로나 점검 스크립트를 push하면 기존 G28 실행기가 이미지 digest·네트워크·공개 설정과 비밀값의 준비 여부만 출력한다. 실행기 이름과 Compose 경로를 제한하며 컨테이너 재시작·이미지 갱신·로그인 활성화는 하지 않는다. 이 결과는 TLS 경로나 실제 로그인·업무 연동 검증을 대신하지 않는다. 내 PC에서는 `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .github/scripts/inspect-dev.tests.ps1`로 비밀값 비노출과 실행기 제한을 검사한다.

## G28 임시 HTTPS Gateway

`g28-https.ps1`은 #17의 별도 승인된 검증 경로를 준비한다. 현재는 스크립트 작성·자체검사 단계이며 **G28 실제 실행은 별도 승인 후** 수행한다. Auth 활성화·계정 생성·BFF 신뢰 설정은 이 스크립트의 범위가 아니다.

- `Prepare`: 현재 G28 Gateway의 승인 이미지 `sha256:e1341721139882f1b8fa63d7dcd5fd167cda80f2460a272ebf07ef1201a0ef84`만 재사용한다. 이미지·실행 상태·네트워크가 다르거나 기존 임시 자원이 있으면 중단한다. 이미지를 새로 빌드하거나 pull하지 않는다.
- 임시 컨테이너는 `gateway-auth17-https`, 호스트 주소는 `https://localhost:18443`이다. Docker 포트는 IPv4 루프백에만 게시한다. 같은 호스트의 프로세스는 접속할 수 있으므로 이 주소만으로 호출자를 신뢰하지 않는다. Eureka 등록과 BFF 로그인 설정은 비활성 상태로 고정한다.
- 파일은 `C:\Users\G28\AppData\Local\Temp\gateway-auth17-https`의 `server.pfx`, `state.json`, 생성 중의 `container.env`에 한정한다. 현재 실행 사용자와 SYSTEM만 접근하도록 ACL을 설정하고, 비밀값이 들어 있는 env 파일은 컨테이너 생성 직후 삭제한다. 기존 내부 토큰 키 등 필요한 설정만 메모리에서 복사하며 출력하지 않는다.
- 인증서는 유효기간 4시간의 localhost 전용 인증서다. CurrentUser\My에서 생성·내보낸 뒤 개인키와 함께 저장소에서 제거한다. 신뢰 루트 저장소는 수정하지 않는다. 요청별 콜백이 SHA-256 인증서 pin·호스트명·유효기간을 검사하고 다른 pin 거부도 확인한다. 시스템 전역 인증서 검증 생략은 사용하지 않는다.
- `Verify`: 소유 기록·이미지·포트·Eureka/BFF 차단 설정과 HTTPS health를 다시 확인한다. 계정 로그인이나 보호 API 성공을 검증하는 명령은 아니다.
- `Prepare`와 `Cleanup`은 Auth가 실행 중이고 `AUTH_LOGIN_JWT_ENABLED=false`가 명시돼 있어야 한다. 후속 로그인 검증에서 Auth를 활성화했다면 먼저 Auth 설정을 복구하고 이 작업을 수행한다. 임시 피어 IP가 다른 컨테이너에 재사용되는 동안 로그인 신뢰 설정이 남지 않게 하기 위한 순서다.
- `Cleanup`: 소유 라벨과 기록이 일치하는 임시 컨테이너·인증서·승인된 파일만 정리한다. 링크·알 수 없는 파일·소유 불일치가 있으면 삭제하지 않는다. 원래 Gateway·Auth·Compose·Media·EC2는 변경하지 않는다. 정상 완료한 정리는 재실행할 수 있다.
- `Prepare` 실패 시 자동 정리를 시도한다. 강제 종료·Docker/파일 접근 실패로 정리가 남을 수 있으므로 실패 여부와 무관하게 `Cleanup` 결과를 확인한다. 임시 환경을 보존할 경우에도 인증서 만료 전후에 정리한다. 소유 기록이 없거나 손상됐으면 자동 삭제하지 않고 수동 확인한다.

**내 PC G24** 저장소 루트에서 자원 생성 없는 자체검사를 실행한다.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .github/scripts/g28-https.tests.ps1
```

`g28-https.yml`의 push/PR 실행은 자원 없는 자체검사와 G28 지침 조회만 수행한다. 수동 실행은 별도 실행 승인을 받은 뒤 action과 `execution_approved`를 명시해야 한다. 이 저장소에서는 등록된 워크플로 ID와 작업 브랜치 ref를 지정한 API 실행을 확인했다. UI에 표시되지 않는다고 main 반영이나 EC2 배포를 진행하지 않는다. 수동 실행 후에는 후속 가입 준비용 Auth 컨테이너의 curl/wget 존재 여부만 조회한다.

**내 PC G24**에서 승인된 소스 ref를 대상으로 검증을 요청하는 예시는 다음과 같다. `Prepare`와 `Cleanup`도 같은 방법으로 명시적으로 선택한다.

```powershell
gh workflow run 440450912 --repo louie-kury/gateway --ref feat/17-auth-jwks-validation -f action=Verify -F execution_approved=true
```

수동 워크플로를 사용할 수 없으면 **배포 서버 G28**에서 승인된 커밋이 체크아웃된 Gateway 실행기 작업 디렉터리(`C:\Users\G28\Desktop\actions-runner\_work\gateway\gateway`)를 확인한 뒤 아래처럼 실행할 수 있다. 소스의 신뢰성과 G28 상위 경로·배포 지침도 먼저 확인한다. `RUNNER_NAME=G28`, `DEV_COMPOSE_DIR=C:\Users\G28\Desktop\docker-compose`는 실제 G28 환경에서만 설정하며 기존 값은 작업 후 복구한다. 다음은 실행 승인 전에는 실행하지 않는다.

```powershell
.\.github\scripts\g28-https.ps1 -Action Prepare
.\.github\scripts\g28-https.ps1 -Action Verify
.\.github\scripts\g28-https.ps1 -Action Cleanup
```

기존 Gateway를 바꾸지 않으므로 서비스 설정 롤백 대신 임시 자원 정리로 복구한다. 남은 컨테이너가 없고 해당 임시 디렉터리·인증서가 정리됐는지 확인한 후, 별도로 기존 Gateway의 이미지·기동·공개 경로가 유지되는지 점검한다.

## G28 테스트 계정

`g28-account.ps1`은 승인된 #17 격리 계정을 공식 Auth 가입 API로 생성한다. Auth 소스·설정·로그인 활성화와 EC2·Media는 변경하지 않는다. Auth의 DB 주소는 같은 Compose 네트워크의 MySQL 별칭, 또는 G28 자체 IP 192.168.10.137:3306에 게시된 실제 MySQL 컨테이너/Windows mysqld로 확인돼야 한다. 다른 Compose의 DB 컨테이너도 이미지·실제 게시 포트로 대조하며 설정은 바꾸지 않는다. SSH 등의 포트 전달·외부 DB는 거부한다. 설치된 클라이언트만 사용하고 기본 로그인 파일·불필요한 환경을 읽지 않으며, 자격증명은 표준입력 또는 자식 프로세스 전용 환경에 전달한다. 배포의 SPRING_DATASOURCE_* 우선순위를 보존한다. 각 작업 전 `WHERE 1=0`인 세 테이블의 삭제문을 트랜잭션에서 실행 후 롤백해 실제 행을 바꾸지 않고 정리 권한을 확인한다.

- `Inspect`는 로컬 DB 접속·정리 권한과 메일 설정 존재 여부를 확인한다. 주소·DB 자격증명은 출력하지 않는다.
- `SendCode`는 `GATEWAY17_SIGNUP_EMAIL` 임시 GitHub Secret으로 전달받은 주소에 공식 가입 인증메일을 보낸다. 주소가 이미 등록돼 있거나 발송 제한에 걸리면 중단하며, 기존 계정을 덮어쓰지 않는다. 인증번호는 5분 유효하다.
- `Signup`은 `GATEWAY17_SIGNUP_CODE` 임시 Secret의 6자리 번호를 검증한 뒤 공식 가입 API를 호출한다. Secret 값은 입력/로그에 노출하지 않고 요청은 Auth 컨테이너 내부 127.0.0.1의 curl 표준입력으로 전달한다. 테스트용 이름·주소·전화번호·생일·성별과 난수 로그인 ID·비밀번호를 사용한다. 생성 결과가 소유 기록과 맞아야 완료한다.
- 계정 기록은 `C:\Users\G28\AppData\Local\Temp\gateway-auth17-account\account.json`에 두며 현재 사용자와 SYSTEM만 접근한다. 이메일·비밀번호·계정 UUID는 이 파일에서만 관리하고 이슈/PR/로그에 출력하지 않는다.
- `Cleanup`은 Auth 비활성 확인 후 기록된 G28 DB·난수 로그인 ID·이메일·가능하면 가입 응답 UUID가 모두 일치하는 계정 한 개만 트랜잭션에서 정리한다. user_profile, login_credential, account 순서이며 다른 행은 건드리지 않는다. 가입 응답이 유실됐어도 요청 전 저장한 난수 로그인 ID와 이메일로 확인한다. 소유 기록 누락·대상 불명확·알 수 없는 파일은 자동 삭제하지 않는다. 발송한 인증번호는 TTL로 만료되며, 가입 증명은 사용 후 폐기한다.
- 가입 완료 또는 실패 정리 후 임시 GitHub Secret 두 개도 삭제한다. 후속 로그인 검증에서 발급된 Refresh Token은 해당 토큰의 해시 키만 별도로 정리해야 하며, Access Token의 즉시 폐기는 현재 구현 범위가 아니다.

## G28 실제 로그인 검증

`g28-login.ps1`은 #17의 승인된 격리 계정·기존 배포 이미지를 사용한다. **내 PC G24**에서 `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .github/scripts/g28-login.tests.ps1`로 자원 없는 자체검사를 실행한다. 로그인·계정·HTTPS 워크플로의 자체검사는 GitHub 호스팅 `windows-latest` 잡에서 실행한다. 배포 호스트의 self-hosted 잡은 이 검사가 성공하고 `workflow_dispatch`에서 `execution_approved=true`인 경우에만 실행한다. 실제 작업은 **배포 서버 G28**의 `g28-login.yml` 수동 실행에서 승인된 작업 브랜치 ref, `operation=Inspect|Run|Recover`로 선택한다.

- `Inspect`는 Auth 로그인 비활성·생성 계정 소유·실제 Compose와 유효 환경 일치·Refresh 기록을 지울 동일 Redis DB/접속·컴파일러를 확인한다. 이 단계는 로그인과 설정을 변경하지 않는다.
- `Run` 전에 임시 HTTPS의 `Verify`가 성공해야 한다. 만료·자원 부재는 기존 HTTPS `Cleanup` → `Prepare`로 처리한다. 로그인의 전용 BFF 비밀값은 실행 때 생성하며 테스트 호출자 컨테이너의 정확한 직접 연결 IP만 허용한다. 인증서·호스트명·유효기간을 확인하는 TLS와 잘못된 비밀값·누락/중복/잘못된 IP·미허용 피어의 403을 먼저 확인한다.
- 신뢰 경로 확인 후에만 기존 Auth를 같은 이미지로 재생성하여 `AUTH_LOGIN_JWT_ENABLED=true`, `AUTH_LOGIN_TRUSTED_PEERS=임시 Gateway의 실제 IP`를 적용한다. 기존 Compose 파일은 수정하지 않는다. 원래 유효 환경·이미지·마운트·포트·네트워크와 Compose 해시는 현재 사용자/SYSTEM 전용 `C:\Users\G28\AppData\Local\Temp\gateway-auth17-login`에 보관한다. 다른 설정의 동시 변경이 발견되면 덮어쓰지 않는다.
- 실행 전에 실제 Media 컨테이너의 실행·네트워크와 Gateway/Media 내부 키의 일치를 메모리에서 확인한다. 키 값은 출력하지 않는다. 임시 수신기나 별도 라우트를 추가하지 않고 배포 이미지의 기존 7개 라우트를 사용한다.
- 공식 로그인 200·no-store, 잘못된 비밀번호 401과 내부 JWKS 공개키의 RS256 서명·클레임을 검사한다. 실제 Media에 잘못된 신원으로 직접 조회하면 401, Gateway에 토큰 없이 또는 변조 토큰으로 조회하면 401인지 확인한다. 정상 Access Token과 위조·중복 신원 헤더로 임의 Media UUID를 조회하면 Media의 `404 NOT_FOUND`를 요구한다. 이는 인증 후 업무 조회 도달을 확인하며 데이터는 생성하지 않는다. 실제 리소스 조회 200·업무 인가 전체·다른 서비스 호환성 성공을 뜻하지 않는다. 이 호출자는 실제 BFF 구현도 아니다.
- TLS health 실패 시 마지막 HTTP 상태와 curl 종료 코드만 출력한다. curl 오류 원문·토큰·설정 전체는 출력하지 않는다. 실제 실행이 실패하면 원인을 확인한 뒤 재시도 여부를 정하며 같은 검사를 무작정 반복하지 않는다.
- `finally`와 워크플로의 후속 `Recover`는 Auth의 원래 비활성 환경·이미지·마운트·포트·네트워크 복구, 이번 Refresh Token 해시 키의 UUID 소유 확인 후 삭제, 소유 라벨로 확인한 호출자·수신기·HTTPS 컨테이너와 인증서/임시 파일 정리를 수행한다. 강제 실행기 종료 등으로 남으면 같은 ref의 `Recover`를 실행한다. 복구 파일이 없거나 소유권·상태가 다르면 자동 삭제하지 않는다. 응답 유실로 발급 토큰을 확인하지 못한 경우는 정리 완료로 판정하지 않는다.
- Auth 복구 후 Redis 토큰 정리가 실패해도 나머지 임시 자원·파일 정리를 계속한다. 전체 성공으로 보고하지 않으며, 보호된 `state.json`에 소유자·발급 기록·Redis 대상과 필요한 Redis 자격증명만 남긴다. 이후 `Recover`는 이 Redis 정리만 재시도하고 성공하면 상태 파일·빈 디렉터리를 삭제한다. 다른 Auth 자격증명·환경과 임시 인증서 파일은 보존하지 않는다.
- 성공 후 기존 계정 workflow의 `Cleanup`으로 격리 계정을 삭제한다. 정상/실패 및 기존 서비스 복구를 확인한 뒤 실제 업무 서비스 미검증 범위와 함께 이슈에 기록한다. EC2·Media 설정/배포·BFF 구현은 변경하지 않는다.

**내 PC G24**에서는 `powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .github/scripts/g28-account.tests.ps1`로 자원 없는 자체검사를 수행한다. `g28-account.yml`의 push/PR도 자체검사만 실행한다. 실제 작업은 승인된 소스 ref를 지정한 수동 API 실행으로 operation과 execution_approved를 명시한다. 인증번호를 채팅·커밋·워크플로 입력에 적지 않고 임시 Secret으로만 입력한다.
