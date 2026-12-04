param([ValidateSet('Prepare', 'Verify', 'Cleanup')][string]$Action = 'Verify')

$ErrorActionPreference = 'Stop'
$resourceDirectory = 'C:\Users\G28\AppData\Local\Temp\gateway-auth17-https'
$containerName = 'gateway-auth17-https'
$expectedImage = 'sha256:e1341721139882f1b8fa63d7dcd5fd167cda80f2460a272ebf07ef1201a0ef84'
$networkName = 'docker-compose_default'
$stateFile = Join-Path $resourceDirectory 'state.json'

function Invoke-HttpsDocker {
    param([string[]]$Arguments)
    try { $output = @(& docker @Arguments 2>&1) }
    catch { throw 'Docker 명령 실행에 실패했습니다. 원문은 비밀값 보호를 위해 출력하지 않습니다.' }
    if ($LASTEXITCODE -ne 0) { throw 'Docker 명령이 실패했습니다. 원문은 비밀값 보호를 위해 출력하지 않습니다.' }
    return $output
}

function Read-HttpsContainer {
    param([string]$Id)
    try { return @((Invoke-HttpsDocker @('container', 'inspect', $Id)) | ConvertFrom-Json)[0] }
    catch { throw '컨테이너 메타데이터를 확인할 수 없습니다.' }
}

function Assert-HttpsDirectory {
    if ([IO.Path]::GetFullPath($resourceDirectory) -ne
        'C:\Users\G28\AppData\Local\Temp\gateway-auth17-https') { throw '승인된 임시 경로가 아닙니다.' }
    $directory = $resourceDirectory
    while ($directory) {
        if ((Test-Path -LiteralPath $directory) -and
            ((Get-Item -LiteralPath $directory -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw '임시 경로에 링크가 있어 작업하지 않습니다.'
        }
        $directory = [IO.Path]::GetDirectoryName($directory)
    }
}

function Assert-HttpsState {
    param($State)
    if ($State.owner -notmatch '^[a-f0-9]{32}$' -or $State.sourceId -notmatch '^[a-f0-9]{64}$' -or
        $State.image -ne $expectedImage -or
        (($State.pin -or $State.thumbprint) -and ($State.pin -notmatch '^[A-Za-z0-9+/]{43}=$' -or
        $State.thumbprint -notmatch '^[A-Fa-f0-9]{40}$'))) { throw '임시 자원 소유 기록이 올바르지 않습니다.' }
}

function Assert-HttpsOwner {
    param($Container, $State)
    Assert-HttpsState $State
    if ($Container.Name -ne "/$containerName" -or $Container.Image -ne $State.image -or
        $Container.Id -eq $State.sourceId -or
        $Container.Config.Labels.'gateway.auth17.owner' -ne $State.owner) {
        throw '이 스크립트가 만든 임시 컨테이너로 확인되지 않습니다.'
    }
}

function Assert-HttpsSource {
    param($Source)
    if (-not $Source.State.Running -or $Source.Image -ne $expectedImage -or
        $Source.Id -notmatch '^[a-f0-9]{64}$' -or $null -eq $Source.NetworkSettings.Networks.$networkName) {
        throw '기존 Gateway의 실행 상태·승인 이미지·네트워크가 다릅니다.'
    }
}

function Assert-HttpsAuthDisabled {
    $ids = @(Invoke-HttpsDocker @('compose', '-f', (Join-Path $env:DEV_COMPOSE_DIR 'docker-compose.yml'),
        'ps', '--quiet', 'auth-service'))
    if ($ids.Count -ne 1) { throw 'Auth 하나를 확인해야 합니다.' }
    $auth = Read-HttpsContainer $ids[0]
    if (-not $auth.State.Running -or 'AUTH_LOGIN_JWT_ENABLED=false' -notin $auth.Config.Env) {
        throw 'Auth 로그인을 명시적으로 비활성 상태로 복구한 뒤 준비·정리해야 합니다.'
    }
}

function Get-HttpsEnvironment {
    param($Source, [string]$Password)
    $allowed = @('GATEWAY_INTERNAL_TOKEN_SECRET', 'GATEWAY_AUTH_ISSUER', 'GATEWAY_AUTH_AUDIENCE',
        'GATEWAY_AUTH_JWKS_URI', 'EUREKA_CLIENT_SERVICEURL_DEFAULTZONE', 'SPRING_DATA_REDIS_HOST',
        'SPRING_DATA_REDIS_PORT', 'SPRING_DATA_REDIS_USERNAME', 'SPRING_DATA_REDIS_PASSWORD')
    $environment = @($Source.Config.Env | Where-Object { ($_.Split('=', 2))[0] -in $allowed })
    $keys = @($environment | Where-Object { $_.StartsWith('GATEWAY_INTERNAL_TOKEN_SECRET=') })
    if (-not $Password -or $Password -match '[\r\n]' -or $keys.Count -ne 1 -or
        [Text.Encoding]::UTF8.GetByteCount(($keys[0].Split('=', 2))[1]) -lt 32 -or
        @($environment | Where-Object { $_ -match '[\r\n]' }).Count -ne 0 -or
        @($environment | Group-Object { ($_.Split('=', 2))[0] } | Where-Object { $_.Count -gt 1 }).Count -ne 0) {
        throw '기존 Gateway의 필수 설정을 안전하게 복사할 수 없습니다.'
    }
    return $environment + @('SERVER_PORT=8443', 'SERVER_SSL_ENABLED=true', 'SERVER_SSL_KEY_STORE_TYPE=PKCS12',
        'SERVER_SSL_KEY_STORE=file:/run/gateway-auth17/server.pfx', "SERVER_SSL_KEY_STORE_PASSWORD=$Password",
        'EUREKA_CLIENT_REGISTER_WITH_EUREKA=false', 'GATEWAY_BFF_INTERNAL_KEY=', 'GATEWAY_BFF_ALLOWED_PEERS=')
}

function Remove-HttpsCertificate {
    param($State)
    Assert-HttpsState $State
    $certificates = @(Get-ChildItem -LiteralPath 'Cert:\CurrentUser\My' |
        Where-Object { $_.FriendlyName -eq "gateway-auth17-$($State.owner)" })
    if ($certificates.Count -gt 1) { throw '임시 인증서를 하나로 식별할 수 없습니다.' }
    if ($certificates.Count -eq 1) {
        $certificate = $certificates[0]
        $hash = [Security.Cryptography.SHA256]::Create()
        try { $pin = [Convert]::ToBase64String($hash.ComputeHash($certificate.RawData)) }
        finally { $hash.Dispose() }
        if ($State.pin -and ($pin -ne $State.pin -or $certificate.Thumbprint -ne $State.thumbprint)) {
            throw '임시 인증서 소유 기록이 일치하지 않습니다.'
        }
        $certificatePath = 'Cert:\CurrentUser\My\' + $certificate.Thumbprint
        Remove-Item -LiteralPath $certificatePath -DeleteKey -Force -ErrorAction Stop
    }
}

function Remove-HttpsFiles {
    Assert-HttpsDirectory
    # 승인된 파일만 지우고, 알 수 없는 파일이 있으면 디렉터리를 보존한다.
    foreach ($name in @('container.env', 'server.pfx', 'state.json')) {
        $path = Join-Path $resourceDirectory $name
        if (Test-Path -LiteralPath $path) {
            $item = Get-Item -LiteralPath $path -Force
            if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
                throw '임시 파일이 일반 파일이 아니므로 삭제하지 않습니다.'
            }
        }
    }
    if (@(Get-ChildItem -LiteralPath $resourceDirectory -Force |
        Where-Object { $_.Name -notin @('container.env', 'server.pfx', 'state.json') }).Count -ne 0) {
        throw '알 수 없는 파일이 있어 임시 디렉터리를 보존합니다.'
    }
    foreach ($name in @('container.env', 'server.pfx', 'state.json')) {
        $path = Join-Path $resourceDirectory $name
        if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Force -ErrorAction Stop }
    }
    [IO.Directory]::Delete($resourceDirectory, $false)
}

function Initialize-HttpsProbe {
    if ('GatewayAuth17Tls' -as [type]) { return }
    # PowerShell 스크립트 콜백은 TLS 작업 스레드에 runspace가 없어 C#의 요청별 콜백을 사용한다.
    Add-Type -TypeDefinition @'
using System;
using System.Net;
using System.Net.Security;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
public static class GatewayAuth17Tls {
    public static bool Accept(byte[] certificate, string pin, SslPolicyErrors errors, DateTime before, DateTime after) {
        if (certificate == null || (errors & ~SslPolicyErrors.RemoteCertificateChainErrors) != 0 ||
            DateTime.UtcNow < before || DateTime.UtcNow > after) return false;
        using (var hash = SHA256.Create()) {
            return String.Equals(Convert.ToBase64String(hash.ComputeHash(certificate)), pin, StringComparison.Ordinal);
        }
    }
    public static int Probe(string pin) {
        var request = (HttpWebRequest)WebRequest.Create("https://localhost:18443/actuator/health");
        request.Proxy = null;
        request.Timeout = 3000;
        request.AllowAutoRedirect = false;
        request.KeepAlive = false;
        request.ConnectionGroupName = Guid.NewGuid().ToString("N");
        request.ServerCertificateValidationCallback = (sender, cert, chain, errors) => {
            if (cert == null) return false;
            using (var leaf = new X509Certificate2(cert)) {
                return Accept(leaf.RawData, pin, errors, leaf.NotBefore.ToUniversalTime(), leaf.NotAfter.ToUniversalTime());
            }
        };
        try {
            using (var response = (HttpWebResponse)request.GetResponse()) return (int)response.StatusCode;
        } finally { request.ServicePoint.CloseConnectionGroup(request.ConnectionGroupName); }
    }
}
'@
}

function Test-HttpsGateway {
    param($Container, $State)
    Assert-HttpsOwner $Container $State
    if (-not $State.pin -or -not $State.thumbprint) { throw '인증서 생성 기록이 없습니다.' }
    $bindings = @($Container.HostConfig.PortBindings.'8443/tcp')
    $published = @($Container.HostConfig.PortBindings.PSObject.Properties | Where-Object { $_.Value })
    if (-not $Container.State.Running -or $published.Count -ne 1 -or $bindings.Count -ne 1 -or
        $bindings[0].HostIp -ne '127.0.0.1' -or $bindings[0].HostPort -ne '18443' -or
        'EUREKA_CLIENT_REGISTER_WITH_EUREKA=false' -notin $Container.Config.Env -or
        'GATEWAY_BFF_INTERNAL_KEY=' -notin $Container.Config.Env -or
        'GATEWAY_BFF_ALLOWED_PEERS=' -notin $Container.Config.Env) {
        throw '임시 Gateway의 로컬 포트·등록 차단·로그인 차단 조건이 다릅니다.'
    }
    Initialize-HttpsProbe
    $ready = $false
    for ($attempt = 0; $attempt -lt 20; $attempt++) {
        try { $ready = [GatewayAuth17Tls]::Probe($State.pin) -eq 200 } catch { }
        if ($ready) { break }
        Start-Sleep -Seconds 2
    }
    if (-not $ready) { throw '인증서와 호스트명을 확인한 HTTPS health 요청이 성공하지 않았습니다.' }
    $wrongPinRejected = $false
    try { [GatewayAuth17Tls]::Probe([Convert]::ToBase64String((New-Object byte[] 32))) | Out-Null }
    catch {
        $failure = $_.Exception
        while ($failure -and $failure -isnot [Net.WebException]) { $failure = $failure.InnerException }
        $wrongPinRejected = $failure -and $failure.Status -eq [Net.WebExceptionStatus]::TrustFailure
    }
    if (-not $wrongPinRejected) { throw '다른 인증서를 거부하지 않았습니다.' }
}

function Invoke-G28Https {
    param([string]$Operation)
    if ($env:RUNNER_NAME -ne 'G28' -or $env:DEV_COMPOSE_DIR -ne 'C:\Users\G28\Desktop\docker-compose') {
        throw '승인된 G28 실행기와 Compose 경로에서만 작업할 수 있습니다.'
    }
    Assert-HttpsDirectory
    $existing = @(Invoke-HttpsDocker @('ps', '--all', '--quiet', '--filter', "name=^/$containerName`$"))
    if ($Operation -eq 'Cleanup' -and -not (Test-Path -LiteralPath $resourceDirectory) -and $existing.Count -eq 0) {
        return [pscustomobject]@{ action = 'Cleanup'; alreadyAbsent = $true }
    }
    if ($Operation -ne 'Prepare') {
        try { $state = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json }
        catch { throw '소유 기록을 읽을 수 없어 작업하지 않습니다.' }
        Assert-HttpsState $state
        if ($existing.Count -gt 1) { throw '임시 컨테이너를 하나로 식별할 수 없습니다.' }
        if ($existing.Count -eq 1) {
            $container = Read-HttpsContainer $existing[0]
            Assert-HttpsOwner $container $state
        }
        if ($Operation -eq 'Cleanup') {
            Assert-HttpsAuthDisabled
            if ($existing.Count -eq 1) { Invoke-HttpsDocker @('rm', '--force', $container.Id) | Out-Null }
            Remove-HttpsCertificate $state
            Remove-HttpsFiles
            return [pscustomobject]@{ action = 'Cleanup'; removed = $true }
        }
        if ($existing.Count -ne 1) { throw '검증할 임시 컨테이너가 없습니다.' }
        Test-HttpsGateway $container $state
        return [pscustomobject]@{ action = 'Verify'; httpsHealth = 200; loopbackOnly = $true; wrongPinRejected = $true }
    }
    if ($existing.Count -ne 0 -or (Test-Path -LiteralPath $resourceDirectory)) {
        throw '기존 임시 자원이 있습니다. 소유 기록을 확인하고 Cleanup 후 다시 실행하세요.'
    }
    $sourceIds = @(Invoke-HttpsDocker @('compose', '-f', (Join-Path $env:DEV_COMPOSE_DIR 'docker-compose.yml'),
        'ps', '--quiet', 'gateway'))
    if ($sourceIds.Count -ne 1) { throw '기존 Gateway 하나를 확인해야 합니다.' }
    $source = Read-HttpsContainer $sourceIds[0]
    Assert-HttpsSource $source
    Assert-HttpsAuthDisabled
    if (@(Get-NetTCPConnection -State Listen -ErrorAction Stop | Where-Object { $_.LocalPort -eq 18443 }).Count) {
        throw '18443 포트가 사용 중입니다.'
    }
    $state = [ordered]@{ owner = [guid]::NewGuid().ToString('N'); sourceId = $source.Id; image = $source.Image }
    $phase = 'private-directory'
    try {
        New-Item -ItemType Directory -Path $resourceDirectory -ErrorAction Stop | Out-Null
        $acl = New-Object Security.AccessControl.DirectorySecurity
        $acl.SetAccessRuleProtection($true, $false)
        foreach ($sid in @([Security.Principal.WindowsIdentity]::GetCurrent().User,
            (New-Object Security.Principal.SecurityIdentifier('S-1-5-18')))) {
            $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule(
                $sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
        }
        Set-Acl -LiteralPath $resourceDirectory -AclObject $acl -ErrorAction Stop
        $state | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8
        $phase = 'certificate'
        $certificate = New-SelfSignedCertificate -DnsName localhost -Type SSLServerAuthentication -KeyAlgorithm RSA `
            -KeyLength 2048 -HashAlgorithm SHA256 -KeyExportPolicy Exportable -CertStoreLocation 'Cert:\CurrentUser\My' `
            -FriendlyName "gateway-auth17-$($state.owner)" -NotAfter (Get-Date).AddHours(4)
        $state.thumbprint = $certificate.Thumbprint
        $hash = [Security.Cryptography.SHA256]::Create()
        try { $state.pin = [Convert]::ToBase64String($hash.ComputeHash($certificate.RawData)) }
        finally { $hash.Dispose() }
        $state | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8
        $random = New-Object byte[] 32
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($random) } finally { $rng.Dispose() }
        $password = [Convert]::ToBase64String($random)
        Export-PfxCertificate -Cert $certificate -FilePath (Join-Path $resourceDirectory 'server.pfx') `
            -Password (ConvertTo-SecureString $password -AsPlainText -Force) -ChainOption EndEntityCertOnly | Out-Null
        Remove-HttpsCertificate $state
        $phase = 'container'
        $environment = @(Get-HttpsEnvironment $source $password)
        $environmentFile = Join-Path $resourceDirectory 'container.env'
        [IO.File]::WriteAllLines($environmentFile, $environment, (New-Object Text.UTF8Encoding($false)))
        try {
            Invoke-HttpsDocker @('run', '--detach', '--pull=never', '--name', $containerName,
                '--label', "gateway.auth17.owner=$($state.owner)", '--network', $networkName,
                '--publish', '127.0.0.1:18443:8443', '--env-file', $environmentFile, '--mount',
                "type=bind,source=$resourceDirectory\server.pfx,target=/run/gateway-auth17/server.pfx,readonly",
                $source.Image) | Out-Null
        } finally {
            if (Test-Path -LiteralPath $environmentFile) { Remove-Item -LiteralPath $environmentFile -Force }
        }
        $phase = 'https-verification'
        Test-HttpsGateway (Read-HttpsContainer $containerName) $state
        $unchanged = Read-HttpsContainer $source.Id
        if (-not $unchanged.State.Running -or $unchanged.Image -ne $source.Image) {
            throw '기존 Gateway의 상태가 변경됐습니다.'
        }
        return [pscustomobject]@{ action = 'Prepare'; httpsHealth = 200; loopbackOnly = $true;
            wrongPinRejected = $true; loginConfigured = $false; originalGatewayRunning = $true; image = $source.Image }
    } catch {
        $cleaned = $false
        try {
            if (Test-Path -LiteralPath $stateFile) { Invoke-G28Https 'Cleanup' | Out-Null }
            elseif ((Test-Path -LiteralPath $resourceDirectory) -and
                @(Get-ChildItem -LiteralPath $resourceDirectory -Force).Count -eq 0) {
                [IO.Directory]::Delete($resourceDirectory, $false)
            }
            $cleaned = $true
        } catch { }
        throw "임시 HTTPS 준비에 실패했습니다. 단계=$phase, 자동정리=$cleaned. 정리 실패 시 Cleanup을 실행하세요."
    }
}

if ($MyInvocation.InvocationName -ne '.') {
    try { Invoke-G28Https $Action | ConvertTo-Json -Depth 4 }
    catch { Write-Error 'G28 HTTPS 작업이 실패했습니다. 비밀값 보호를 위해 오류 원문은 출력하지 않습니다.'; exit 1 }
}
