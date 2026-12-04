$ErrorActionPreference = 'Stop'
$previousRunner = $env:RUNNER_NAME
$previousDirectory = $env:DEV_COMPOSE_DIR
$canary = 'TEST_ONLY_SECRET_MUST_NOT_APPEAR_IN_INSPECTION'

function Test-Path { param([string]$LiteralPath) return $true }
function docker {
    $global:LASTEXITCODE = 0
    switch ($args[0]) {
        'compose' { 'test-container' }
        'container' {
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
        'image' { '["example/gateway@sha256:test"]' }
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
    Write-Output 'PASS: secret redaction, readiness, runner and path boundaries'
} finally {
    $env:RUNNER_NAME = $previousRunner
    $env:DEV_COMPOSE_DIR = $previousDirectory
}
