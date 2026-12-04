$ErrorActionPreference = 'Stop'

if ($env:RUNNER_NAME -ne 'G28' -or [string]::IsNullOrWhiteSpace($env:DEV_COMPOSE_DIR) -or
    $env:DEV_COMPOSE_DIR.TrimEnd('\') -ne 'C:\Users\G28\Desktop\docker-compose') {
    throw '승인된 G28 실행기와 Compose 경로에서만 점검할 수 있습니다.'
}
$composeFile = Join-Path $env:DEV_COMPOSE_DIR 'docker-compose.yml'
if (-not (Test-Path -LiteralPath $composeFile)) {
    throw '배포 서버 Compose 파일을 확인할 수 없습니다.'
}

$ids = @(& docker compose -f $composeFile ps --all --quiet)
if ($LASTEXITCODE -ne 0 -or $ids.Count -eq 0) {
    throw 'Compose 컨테이너 목록을 확인할 수 없습니다.'
}
$services = @('eureka', 'gateway', 'auth-service', 'member-service', 'board-service',
    'pet-service', 'media-service', 'comment-service', 'notification-service')
$report = @()
foreach ($id in $ids) {
    $raw = & docker container inspect $id
    if ($LASTEXITCODE -ne 0) { throw '컨테이너 메타데이터 조회에 실패했습니다.' }
    try { $container = @($raw | ConvertFrom-Json -ErrorAction Stop)[0] }
    catch { throw '컨테이너 메타데이터를 해석할 수 없습니다.' }
    $service = $container.Config.Labels.'com.docker.compose.service'
    if ($service -notin $services) { continue }

    # 전체 Env는 출력하지 않고 승인된 공개 설정과 비밀값의 준비 여부만 선택한다.
    $values = @{}
    foreach ($entry in $container.Config.Env) {
        $pair = $entry.Split('=', 2)
        if ($pair.Count -eq 2) { $values[$pair[0]] = $pair[1] }
    }
    $settings = [ordered]@{}
    if ($service -eq 'gateway') {
        $settings.bffKeyConfigured = -not [string]::IsNullOrWhiteSpace($values.GATEWAY_BFF_INTERNAL_KEY)
        $settings.internalKeyConfigured = -not [string]::IsNullOrWhiteSpace($values.GATEWAY_INTERNAL_TOKEN_SECRET)
        $settings.allowedPeers = $values.GATEWAY_BFF_ALLOWED_PEERS
        $settings.jwksUri = $values.GATEWAY_AUTH_JWKS_URI
        $settings.issuer = $values.GATEWAY_AUTH_ISSUER
        $settings.audience = $values.GATEWAY_AUTH_AUDIENCE
    } elseif ($service -eq 'auth-service') {
        $settings.loginJwtEnabled = $values.AUTH_LOGIN_JWT_ENABLED -eq 'true'
        $settings.trustedPeers = $values.AUTH_LOGIN_TRUSTED_PEERS
    } elseif ($service -eq 'media-service') {
        $settings.internalKeyConfigured = -not [string]::IsNullOrWhiteSpace($values.MEDIA_INTERNAL_TOKEN_SECRET)
    }
    $digests = & docker image inspect --format '{{json .RepoDigests}}' $container.Image
    if ($LASTEXITCODE -ne 0) { throw '이미지 digest 조회에 실패했습니다.' }
    $report += [ordered]@{
        service = $service
        running = $container.State.Running
        image = $container.Config.Image
        imageId = $container.Image
        repoDigests = @($digests | ConvertFrom-Json)
        networks = @($container.NetworkSettings.Networks.PSObject.Properties | ForEach-Object {
            [ordered]@{ name = $_.Name; ip = $_.Value.IPAddress }
        })
        ports = $container.NetworkSettings.Ports
        settings = $settings
    }
}
if ($report.Count -eq 0) { throw '승인된 서비스 컨테이너가 없습니다.' }
$tlsReadiness = [ordered]@{
    tools = [ordered]@{}
    candidatePorts = @(443, 8443, 18443)
    listenerQuerySucceeded = $false
    listeners = @()
    iisState = 'not-found-or-unavailable'
    dockerProxies = @()
}
foreach ($tool in @('New-SelfSignedCertificate', 'Export-PfxCertificate', 'openssl', 'keytool', 'nginx', 'caddy')) {
    $tlsReadiness.tools[$tool] = [bool](Get-Command -Name $tool -ErrorAction SilentlyContinue)
}
try {
    $tlsReadiness.listeners = @(Get-NetTCPConnection -State Listen -ErrorAction Stop |
        Where-Object { $_.LocalPort -in $tlsReadiness.candidatePorts } |
        Select-Object LocalAddress, LocalPort)
    $tlsReadiness.listenerQuerySucceeded = $true
} catch { }
try {
    $tlsReadiness.iisState = (Get-Service -Name W3SVC -ErrorAction Stop).Status.ToString()
} catch { }
$proxyContainers = @(& docker ps --format '{{json .}}')
if ($LASTEXITCODE -ne 0) { throw '실행 중인 프록시 컨테이너 조회에 실패했습니다.' }
foreach ($entry in $proxyContainers) {
    try { $proxy = $entry | ConvertFrom-Json -ErrorAction Stop }
    catch { throw '프록시 컨테이너 메타데이터를 해석할 수 없습니다.' }
    if (($proxy.Image + ' ' + $proxy.Names) -match '(?i)nginx|caddy|traefik|haproxy|envoy|httpd') {
        $tlsReadiness.dockerProxies += $proxy | Select-Object Names, Image, Ports
    }
}
[ordered]@{
    timestampUtc = (Get-Date).ToUniversalTime().ToString('o')
    runner = $env:RUNNER_NAME
    inspectionOnly = $true
    tlsPathVerified = $false
    tlsReadiness = $tlsReadiness
    containers = $report
} | ConvertTo-Json -Depth 8
