$ErrorActionPreference = 'Stop'
$previousRunner = $env:RUNNER_NAME
$previousDirectory = $env:DEV_COMPOSE_DIR
$canary = 'TEST_ONLY_SECRET_MUST_NOT_APPEAR_IN_INSPECTION'
$listenerFails = $false
$iisMissing = $false
$proxyMalformed = $false

function Test-Path { param([string]$LiteralPath) return $true }
function Get-Command {
    param([string]$Name, $ErrorAction)
    if ($Name -in @('New-SelfSignedCertificate', 'Export-PfxCertificate', 'keytool')) {
        return @{ Source = $canary }
    }
}
function Get-NetTCPConnection {
    param([string]$State, $ErrorAction)
    if ($State -ne 'Listen') { throw '수신 포트만 조회해야 합니다.' }
    if ($listenerFails) { throw $canary }
    [pscustomobject]@{ LocalAddress = '127.0.0.1'; LocalPort = 18443; OwningProcess = $canary }
    [pscustomobject]@{ LocalAddress = '0.0.0.0'; LocalPort = 8080; OwningProcess = $canary }
}
function Get-Service {
    param([string]$Name, $ErrorAction)
    if ($Name -ne 'W3SVC') { throw 'IIS 상태만 조회해야 합니다.' }
    if ($iisMissing) { throw $canary }
    [pscustomobject]@{ Status = 'Running'; Extra = $canary }
}
function docker {
    $global:LASTEXITCODE = 0
    switch ($args[0]) {
        'compose' {
            if ($args.Count -ne 6 -or $args[1] -ne '-f' -or
                ($args[3..5] -join ' ') -ne 'ps --all --quiet') { throw 'Compose 조회 명령이 아닙니다.' }
            'test-container'
        }
        'container' {
            if ($args.Count -ne 3 -or $args[1] -ne 'inspect') { throw '컨테이너 조회 명령이 아닙니다.' }
            @{
                Config = @{
                    Image = 'example/gateway:latest'
                    Labels = @{ 'com.docker.compose.service' = 'gateway' }
                    Env = @("GATEWAY_BFF_INTERNAL_KEY=$canary", "DB_PASSWORD=$canary",
                        'GATEWAY_BFF_ALLOWED_PEERS=192.0.2.10')
                }
                Image = 'sha256:test-image'
                State = @{ Running = $true }
                NetworkSettings = @{ Networks = @{ test = @{ IPAddress = '192.0.2.20' } }; Ports = @{} }
            } | ConvertTo-Json -Depth 8
        }
        'image' {
            if ($args.Count -ne 5 -or $args[1] -ne 'inspect' -or
                $args[2] -ne '--format') { throw '이미지 조회 명령이 아닙니다.' }
            '["example/gateway@sha256:test"]'
        }
        'ps' {
            if ($args.Count -ne 3 -or $args[1] -ne '--format' -or
                $args[2] -ne '{{json .}}') { throw '프록시 조회 명령이 아닙니다.' }
            if ($proxyMalformed) { return $canary }
            @{ Names = 'test-proxy'; Image = 'nginx:test'; Ports = '127.0.0.1:18443->443/tcp';
                Command = $canary } | ConvertTo-Json -Compress
            @{ Names = 'test-app'; Image = 'example/app:test'; Ports = ''; Command = $canary } |
                ConvertTo-Json -Compress
        }
        default { throw '예상하지 않은 Docker 명령입니다.' }
    }
}

try {
    $env:RUNNER_NAME = 'G28'
    $env:DEV_COMPOSE_DIR = 'C:\Users\G28\Desktop\docker-compose'
    $output = & "$PSScriptRoot\inspect-dev.ps1"
    $result = $output | ConvertFrom-Json
    if ($output -match [regex]::Escape($canary)) { throw '비밀값이 점검 결과에 포함됐습니다.' }
    if (-not $result.inspectionOnly -or $result.tlsPathVerified -or
        -not $result.containers[0].settings.bffKeyConfigured -or
        $result.containers[0].settings.allowedPeers -ne '192.0.2.10') {
        throw '점검 결과의 공개 설정과 준비 여부가 올바르지 않습니다.'
    }
    $tls = $result.tlsReadiness
    if (-not $tls.tools.'New-SelfSignedCertificate' -or -not $tls.tools.'Export-PfxCertificate' -or
        -not $tls.tools.keytool -or $tls.tools.openssl -or $tls.tools.nginx -or $tls.tools.caddy -or
        -not $tls.listenerQuerySucceeded -or $tls.listeners.Count -ne 1 -or
        $tls.listeners[0].LocalPort -ne 18443 -or $tls.iisState -ne 'Running' -or
        $tls.dockerProxies.Count -ne 1 -or $tls.dockerProxies[0].Image -ne 'nginx:test') {
        throw 'TLS 준비 여부의 조회·필터 결과가 올바르지 않습니다.'
    }
    $listenerFails = $true
    $iisMissing = $true
    $output = & "$PSScriptRoot\inspect-dev.ps1"
    $result = $output | ConvertFrom-Json
    if ($output -match [regex]::Escape($canary) -or $result.tlsReadiness.listenerQuerySucceeded -or
        $result.tlsReadiness.listeners.Count -ne 0 -or
        $result.tlsReadiness.iisState -ne 'not-found-or-unavailable' -or $result.tlsPathVerified) {
        throw '조회 불가 상태를 구분하거나 비밀값을 숨기지 못했습니다.'
    }
    $proxyMalformed = $true
    $parseFailureHandled = $false
    try { & "$PSScriptRoot\inspect-dev.ps1" | Out-Null } catch {
        if ($_ -match [regex]::Escape($canary)) { throw '프록시 해석 오류에 비밀값이 포함됐습니다.' }
        $parseFailureHandled = $_.Exception.Message -eq '프록시 컨테이너 메타데이터를 해석할 수 없습니다.'
    }
    if (-not $parseFailureHandled) { throw '잘못된 프록시 조회 결과를 거부하지 않았습니다.' }
    $proxyMalformed = $false
    $env:RUNNER_NAME = 'other-runner'
    $rejected = $false
    try { & "$PSScriptRoot\inspect-dev.ps1" | Out-Null } catch { $rejected = $true }
    if (-not $rejected) { throw '다른 실행기에서의 점검을 거부하지 않았습니다.' }
    $env:RUNNER_NAME = 'G28'
    foreach ($directory in @('C:\not-approved', '')) {
        $env:DEV_COMPOSE_DIR = $directory
        $rejected = $false
        try { & "$PSScriptRoot\inspect-dev.ps1" | Out-Null } catch { $rejected = $true }
        if (-not $rejected) { throw '승인되지 않은 Compose 경로를 거부하지 않았습니다.' }
    }
    Write-Output 'PASS: secret redaction, TLS readiness, query failures, read-only commands, runner and path boundaries'
} finally {
    $env:RUNNER_NAME = $previousRunner
    $env:DEV_COMPOSE_DIR = $previousDirectory
}
