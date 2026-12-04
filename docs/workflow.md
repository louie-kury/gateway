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
