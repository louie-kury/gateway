$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\g28-https.ps1"
$previousRunner = $env:RUNNER_NAME
$previousDirectory = $env:DEV_COMPOSE_DIR
$canary = 'TEST_ONLY_SECRET_MUST_NOT_APPEAR'

function Assert-Check {
    param($Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}
function Assert-Rejected {
    param([scriptblock]$Call, [string]$Message)
    $rejected = $false
    try { & $Call | Out-Null } catch {
        if ($_ -match [regex]::Escape($canary)) { throw '오류에 비밀값이 노출됐습니다.' }
        $rejected = $true
    }
    Assert-Check $rejected $Message
}

try {
    Initialize-HttpsProbe
    $bytes = [byte[]]@(1, 2, 3)
    $hash = [Security.Cryptography.SHA256]::Create()
    try { $pin = [Convert]::ToBase64String($hash.ComputeHash($bytes)) } finally { $hash.Dispose() }
    $before = [DateTime]::UtcNow.AddHours(-1)
    $after = [DateTime]::UtcNow.AddHours(1)
    $chainError = [Net.Security.SslPolicyErrors]::RemoteCertificateChainErrors
    Assert-Check ([GatewayAuth17Tls]::Accept($bytes, $pin, $chainError, $before, $after)) '정확한 pin을 거부했습니다.'
    Assert-Check (-not [GatewayAuth17Tls]::Accept($bytes, 'wrong', $chainError, $before, $after)) '다른 pin을 수용했습니다.'
    foreach ($errors in @([Net.Security.SslPolicyErrors]::RemoteCertificateNameMismatch,
        [Net.Security.SslPolicyErrors]::RemoteCertificateNotAvailable)) {
        Assert-Check (-not [GatewayAuth17Tls]::Accept($bytes, $pin, $errors, $before, $after)) '호스트명/인증서 오류를 수용했습니다.'
    }
    Assert-Check (-not [GatewayAuth17Tls]::Accept($bytes, $pin, $chainError, $before.AddHours(2), $after)) '미발효 인증서를 수용했습니다.'
    Assert-Check (-not [GatewayAuth17Tls]::Accept($bytes, $pin, $chainError, $before, $after.AddHours(-2))) '만료 인증서를 수용했습니다.'
    Assert-Check (-not [GatewayAuth17Tls]::Accept($null, $pin, $chainError, $before, $after)) '인증서 누락을 수용했습니다.'

    $state = [pscustomobject]@{ owner = ('1' * 32); sourceId = ('a' * 64); image = $expectedImage;
        thumbprint = ('F' * 40); pin = $pin }
    $target = [pscustomobject]@{ Id = ('b' * 64); Name = "/$containerName"; Image = $expectedImage;
        State = @{ Running = $true }; Config = @{ Labels = @{ 'gateway.auth17.owner' = $state.owner };
            Env = @('EUREKA_CLIENT_REGISTER_WITH_EUREKA=false', 'GATEWAY_BFF_INTERNAL_KEY=',
                'GATEWAY_BFF_ALLOWED_PEERS=', "OTHER_SECRET=$canary") };
        HostConfig = @{ PortBindings = [pscustomobject]@{ '8443/tcp' = @(@{ HostIp = '127.0.0.1'; HostPort = '18443' }) } } }
    Assert-HttpsOwner $target $state
    $target.Id = $state.sourceId
    Assert-Rejected { Assert-HttpsOwner $target $state } '기존 Gateway를 삭제 대상으로 허용했습니다.'
    $target.Id = 'b' * 64
    $target.Config.Labels.'gateway.auth17.owner' = '2' * 32
    Assert-Rejected { Assert-HttpsOwner $target $state } '다른 소유자의 컨테이너를 허용했습니다.'
    $target.Config.Labels.'gateway.auth17.owner' = $state.owner
    $target.Image = 'sha256:other'
    Assert-Rejected { Assert-HttpsOwner $target $state } '다른 이미지를 허용했습니다.'
    $target.Image = $expectedImage
    $target.HostConfig.PortBindings.'8443/tcp'[0].HostIp = '0.0.0.0'
    Assert-Rejected { Test-HttpsGateway $target $state } '외부 공개 포트를 허용했습니다.'
    $target.HostConfig.PortBindings.'8443/tcp'[0].HostIp = '127.0.0.1'
    $savedEnv = $target.Config.Env
    $target.Config.Env = @('EUREKA_CLIENT_REGISTER_WITH_EUREKA=true')
    Assert-Rejected { Test-HttpsGateway $target $state } '등록/로그인 차단 설정 누락을 허용했습니다.'
    $target.Config.Env = $savedEnv
    $state.sourceId = '../../outside'
    Assert-Rejected { Assert-HttpsState $state } '잘못된 소유 기록을 허용했습니다.'
    $state.sourceId = 'a' * 64

    $source = [pscustomobject]@{ Id = $state.sourceId; Image = $expectedImage; State = @{ Running = $true };
        NetworkSettings = @{ Networks = @{ 'docker-compose_default' = @{} } };
        Config = @{ Env = @(('GATEWAY_INTERNAL_TOKEN_SECRET=' + ([string][char]0xD55C * 11)),
            'EUREKA_CLIENT_SERVICEURL_DEFAULTZONE=http://eureka:8761/eureka/', "UNRELATED_SECRET=$canary",
            "GATEWAY_BFF_INTERNAL_KEY=$canary") } }
    Assert-HttpsSource $source
    $source.Image = 'sha256:other'
    Assert-Rejected { Assert-HttpsSource $source } '다른 소스 이미지를 허용했습니다.'
    $source.Image = $expectedImage
    $source.State.Running = $false
    Assert-Rejected { Assert-HttpsSource $source } '중지된 소스를 허용했습니다.'
    $source.State.Running = $true
    $environment = @(Get-HttpsEnvironment $source 'test-only-password')
    Assert-Check ($environment -contains ('GATEWAY_INTERNAL_TOKEN_SECRET=' + ([string][char]0xD55C * 11))) '키의 UTF-8 문자열을 변경했습니다.'
    Assert-Check (($environment -join "`n") -notmatch [regex]::Escape($canary)) '관련 없는 비밀값을 복사했습니다.'
    Assert-Check ('GATEWAY_BFF_INTERNAL_KEY=' -in $environment -and
        'EUREKA_CLIENT_REGISTER_WITH_EUREKA=false' -in $environment) '로그인/등록 차단을 누락했습니다.'
    $source.Config.Env += "SPRING_DATA_REDIS_PASSWORD=value`nINJECTED=value"
    Assert-Rejected { Get-HttpsEnvironment $source 'test-only-password' } '환경변수 줄바꿈 삽입을 허용했습니다.'
    $source.Config.Env = @('GATEWAY_INTERNAL_TOKEN_SECRET=short')
    Assert-Rejected { Get-HttpsEnvironment $source 'test-only-password' } '짧은 내부 키를 허용했습니다.'
    $source.Config.Env = @(('GATEWAY_INTERNAL_TOKEN_SECRET=' + ('x' * 32)), ('GATEWAY_INTERNAL_TOKEN_SECRET=' + ('y' * 32)))
    Assert-Rejected { Get-HttpsEnvironment $source 'test-only-password' } '중복 환경변수를 허용했습니다.'

    $dockerFailed = $false; $absent = $false; $linked = $false; $removed = @(); $fileDeletes = @()
    $authEnabled = $false
    function docker {
        $global:LASTEXITCODE = 0
        if ($dockerFailed) { $global:LASTEXITCODE = 1; return $canary }
        switch ($args[0]) {
            'ps' { if (-not $absent) { return $target.Id } }
            'compose' { 'c' * 64 }
            'container' {
                if ($args[2] -eq ('c' * 64)) {
                    @{ State = @{ Running = $true }; Config = @{ Env = @("AUTH_LOGIN_JWT_ENABLED=$authEnabled") } } |
                        ConvertTo-Json -Depth 5 -Compress
                } else { $target | ConvertTo-Json -Depth 8 -Compress }
            }
            'rm' {
                if ($args.Count -ne 3 -or $args[1] -ne '--force' -or $args[2] -ne $target.Id) {
                    throw '소유한 임시 컨테이너 외 삭제 명령입니다.'
                }
                $script:removed += $args[2]
            }
            default { throw '자체검사에서 허용하지 않은 Docker 명령입니다.' }
        }
    }
    function Test-Path { param($LiteralPath) return -not $absent }
    function Get-Item {
        param($LiteralPath, [switch]$Force)
        if ($linked -and $LiteralPath -eq $resourceDirectory) { return @{ Attributes = [IO.FileAttributes]::ReparsePoint } }
        return @{ Attributes = [IO.FileAttributes]::Normal; PSIsContainer = $false }
    }
    function Get-Content { param($LiteralPath, [switch]$Raw) return ($state | ConvertTo-Json) }
    function Get-ChildItem { param($LiteralPath, [switch]$Force) return @{ Name = 'unknown-file' } }
    function Remove-Item { param($LiteralPath, [switch]$Force, $ErrorAction) $script:fileDeletes += $LiteralPath }

    $dockerFailed = $true
    Assert-Rejected { Invoke-HttpsDocker @('ps') } 'Docker 실패를 숨겼습니다.'
    $dockerFailed = $false
    Assert-Rejected { Remove-HttpsFiles } '알 수 없는 파일이 있는 디렉터리를 삭제했습니다.'
    Assert-Check ($fileDeletes.Count -eq 0) '알 수 없는 파일을 발견하기 전에 파일을 삭제했습니다.'
    $linked = $true
    Assert-Rejected { Assert-HttpsDirectory } '링크 경로를 허용했습니다.'
    $linked = $false
    $env:RUNNER_NAME = 'other-runner'; $env:DEV_COMPOSE_DIR = 'C:\Users\G28\Desktop\docker-compose'
    Assert-Rejected { Invoke-G28Https 'Prepare' } '다른 실행기를 허용했습니다.'
    $env:RUNNER_NAME = 'G28'; $env:DEV_COMPOSE_DIR = 'C:\outside'
    Assert-Rejected { Invoke-G28Https 'Prepare' } '다른 Compose 경로를 허용했습니다.'
    $env:DEV_COMPOSE_DIR = 'C:\Users\G28\Desktop\docker-compose'
    Assert-Rejected { Invoke-G28Https 'Prepare' } '기존 임시 자원 덮어쓰기를 허용했습니다.'

    $probeCalls = 0
    function Test-HttpsGateway { param($Container, $State) Assert-HttpsOwner $Container $State; $script:probeCalls++ }
    function Remove-HttpsCertificate { param($State) Assert-HttpsState $State }
    function Remove-HttpsFiles { $script:fileDeletes += 'owned-files-only' }
    $result = Invoke-G28Https 'Verify' | ConvertTo-Json
    Assert-Check ($probeCalls -eq 1 -and $result -notmatch [regex]::Escape($canary)) '검증/출력 필터가 올바르지 않습니다.'
    $target.Config.Labels.'gateway.auth17.owner' = '2' * 32
    Assert-Rejected { Invoke-G28Https 'Cleanup' } '소유자가 다른 컨테이너를 정리했습니다.'
    Assert-Check ($removed.Count -eq 0 -and $fileDeletes.Count -eq 0) '소유 확인 전에 정리했습니다.'
    $target.Config.Labels.'gateway.auth17.owner' = $state.owner
    $authEnabled = $true
    Assert-Rejected { Invoke-G28Https 'Cleanup' } 'Auth 로그인 활성 상태에서 정리했습니다.'
    Assert-Check ($removed.Count -eq 0) 'Auth 복구 전에 컨테이너를 삭제했습니다.'
    $authEnabled = $false
    Invoke-G28Https 'Cleanup' | Out-Null
    Assert-Check ($removed.Count -eq 1 -and $removed[0] -eq $target.Id) '임시 컨테이너만 정리하지 않았습니다.'
    $absent = $true
    Assert-Check ((Invoke-G28Https 'Cleanup').alreadyAbsent) '정리 재실행이 안전하지 않습니다.'
    Write-Output 'PASS: pin, hostname, validity, ownership, loopback, path, redaction and cleanup guards (no resources created)'
} finally {
    $env:RUNNER_NAME = $previousRunner
    $env:DEV_COMPOSE_DIR = $previousDirectory
}
