param([switch]$DockerTransport)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\g28-login.ps1" -Operation Run
Assert-LoginCheck ($Operation -ceq 'Run') 'requested-operation-preserved'

if ($DockerTransport) {
    foreach ($password in @('TEST_ONLY_REDIS_CANARY', 'zzzz TEST_ONLY_REDIS_CANARY',
        ('  ' + [char]0xD55C + ' zzzz TEST_ONLY trailing  '))) {
        $transportName = 'gateway-auth17-redis-transport-' + [guid]::NewGuid().ToString('N')
        $transportId = & docker run --detach --rm --pull=never --network none --name $transportName `
            redis:8.2.11 redis-server --requirepass $password --appendonly no
        Assert-LoginCheck ($LASTEXITCODE -eq 0 -and $transportId -match '^[a-f0-9]{64}$') 'test-container'
        try {
            $ready = $false
            for ($attempt = 0; $attempt -lt 20; $attempt++) {
                try {
                    $ping = @(Invoke-LoginRedis $transportId @{ REDIS_PASSWORD = $password } @('PING'))
                    $ready = $ping.Count -eq 1 -and $ping[0] -ceq 'PONG'
                } catch { }
                if ($ready) { break }; Start-Sleep -Milliseconds 100
            }
            Assert-LoginCheck $ready 'real-redis-transport'
            $withTransportPrefix = [char]0xFEFF + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($password)) + "`r`n"
            $ping = @(Invoke-AccountDocker @('exec', '-i', $transportId, 'sh', '-c', $redisPasswordRead, 'sh', 'PING') $withTransportPrefix)
            Assert-LoginCheck ($ping.Count -eq 1 -and $ping[0] -ceq 'PONG') 'real-redis-transport-prefix'
        } finally { & docker rm --force $transportId | Out-Null }
    }
    Write-Output 'PASS: real Redis transport preserves base64 r/n, whitespace, UTF-8 and trailing spaces (fake passwords, network disabled, automatic cleanup)'
}

function Assert-LoginRejected {
    param([scriptblock]$Call)
    $rejected = $false
    try { & $Call | Out-Null } catch { $rejected = $true }
    Assert-LoginCheck $rejected 'must-reject'
}
function ConvertTo-TestBase64Url {
    param([byte[]]$Value)
    return [Convert]::ToBase64String($Value).TrimEnd('=').Replace('+','-').Replace('/','_')
}
function New-TestJwt {
    param($Header, $Claims, [string]$Secret)
    $signed = (ConvertTo-TestBase64Url ([Text.Encoding]::UTF8.GetBytes(($Header | ConvertTo-Json -Compress)))) + '.' +
        (ConvertTo-TestBase64Url ([Text.Encoding]::UTF8.GetBytes(($Claims | ConvertTo-Json -Compress))))
    $hmac = New-Object ("Security.Cryptography.HMACSHA" + $Header.alg.Substring(2))
    try { $hmac.Key = [Text.Encoding]::UTF8.GetBytes($Secret); $signature = $hmac.ComputeHash([Text.Encoding]::ASCII.GetBytes($signed)) }
    finally { $hmac.Dispose() }
    return $signed + '.' + (ConvertTo-TestBase64Url $signature)
}

$uuid = '11111111-1111-1111-1111-111111111111'
$now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$claims = @{ iss = 'gateway'; aud = @('gateway-auth17-probe'); sub = $uuid; accountId = $uuid;
    iat = $now; exp = $now + 60; jti = $uuid }
foreach ($case in @(@{ secret = ('x' * 32); alg = 'HS256' }, @{ secret = ('x' * 48); alg = 'HS384' },
    @{ secret = ('x' * 64); alg = 'HS512' }, @{ secret = ('A' * 63) + '='; alg = 'HS512' },
    @{ secret = ' ' + ('x' * 30) + ' '; alg = 'HS256' },
    @{ secret = (([string][char]0xD55C) * 16); alg = 'HS384' })) {
    $token = New-TestJwt @{ alg = $case.alg } $claims $case.secret
    Assert-LoginInternalToken $token $case.secret $uuid
    Assert-LoginRejected { Assert-LoginInternalToken $token ('wrong' * 13) $uuid }
    $claims.aud = @('other-service')
    $wrongAudience = New-TestJwt @{ alg = $case.alg } $claims $case.secret
    Assert-LoginRejected { Assert-LoginInternalToken $wrongAudience $case.secret $uuid }
    $claims.aud = @('gateway-auth17-probe')
}
$claims.exp = $now - 60
$expired = New-TestJwt @{ alg = 'HS256' } $claims ('x' * 32)
Assert-LoginRejected { Assert-LoginInternalToken $expired ('x' * 32) $uuid }
Assert-LoginRejected { Read-LoginJwt 'invalid.token' }
Assert-LoginRejected { ConvertFrom-LoginBase64Url 'invalid=' }

$rsa = New-Object Security.Cryptography.RSACryptoServiceProvider(2048)
$rsa.PersistKeyInCsp = $false
try {
    $public = $rsa.ExportParameters($false)
    $jwks = @{ keys = @(@{ kid = 'test-key'; kty = 'RSA'; alg = 'RS256'; use = 'sig';
        n = (ConvertTo-TestBase64Url $public.Modulus); e = (ConvertTo-TestBase64Url $public.Exponent) }) }
    $accessClaims = @{ iss = 'https://auth.dev.example.invalid'; aud = @('gateway-dev'); sub = $uuid; iat = $now; exp = $now + 900 }
    $signed = (ConvertTo-TestBase64Url ([Text.Encoding]::UTF8.GetBytes('{"alg":"RS256","kid":"test-key"}'))) + '.' +
        (ConvertTo-TestBase64Url ([Text.Encoding]::UTF8.GetBytes(($accessClaims | ConvertTo-Json -Compress))))
    $signature = $rsa.SignData([Text.Encoding]::ASCII.GetBytes($signed), [Security.Cryptography.HashAlgorithmName]::SHA256,
        [Security.Cryptography.RSASignaturePadding]::Pkcs1)
    $token = $signed + '.' + (ConvertTo-TestBase64Url $signature)
    Assert-LoginAccessToken $token $jwks $uuid 'https://auth.dev.example.invalid' 'gateway-dev'
    $signature[0] = $signature[0] -bxor 1
    Assert-LoginRejected { Assert-LoginAccessToken ($signed + '.' + (ConvertTo-TestBase64Url $signature)) $jwks $uuid 'https://auth.dev.example.invalid' 'gateway-dev' }
    Assert-LoginRejected { Assert-LoginAccessToken $token $jwks $uuid 'https://wrong.invalid' 'gateway-dev' }
} finally { $rsa.Dispose() }

$script:capturedArguments = $null
$script:capturedInput = $null
function Invoke-AccountDocker {
    param($Arguments, $InputText)
    $script:capturedArguments = $Arguments; $script:capturedInput = $InputText
    return @('HTTP/1.1 200 OK', 'Cache-Control: no-store', '', '{"data":{}}')
}
$response = Invoke-LoginRequest '/auth-service/api/auth/login' @('X-BFF-Internal-Key: TEST_ONLY_CANARY') @{ password = 'TEST_ONLY_PASSWORD' }
Assert-LoginCheck ($response.status -eq 200 -and $response.headers['cache-control'] -ceq 'no-store') 'http-parse'
Assert-LoginCheck (($capturedArguments -join ' ') -notmatch 'TEST_ONLY' -and $capturedInput -match 'TEST_ONLY_CANARY' -and
    $capturedInput -match 'cacert' -and $capturedInput -notmatch 'insecure') 'stdin-tls'
Assert-LoginRejected { Invoke-LoginRequest '/test' @("X-Injected: value`r`nOther: bad") }
$redisPassword = '  ' + ([string][char]0xD55C) + ' TEST_ONLY_REDIS  '
Invoke-LoginRedis 'test-container' @{ REDIS_PASSWORD = $redisPassword } @('PING') | Out-Null
Assert-LoginCheck (($capturedArguments -join ' ') -notmatch 'TEST_ONLY_REDIS' -and
    $capturedInput -ceq ([Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($redisPassword)) + "`n")) 'redis-stdin-utf8'

$script:testRedis = @{ Id = ('b' * 64); Config = @{ Image = 'redis:8' }; State = @{ Running = $true };
    NetworkSettings = @{ Networks = @{ 'docker-compose_default' = @{ Aliases = @('redis-auth') } };
        Ports = @{ '6379/tcp' = @(@{ HostIp = '0.0.0.0'; HostPort = '6380' }) } } }
function Invoke-HttpsDocker { param($Arguments) return @($script:testRedis.Id) }
function Read-HttpsContainer { param($Id) return $script:testRedis }
function Get-NetIPAddress { param($IPAddress, $ErrorAction) return @{ IPAddress = $IPAddress } }
Assert-LoginCheck ((Get-LoginRedis @{ REDIS_HOST = 'redis-auth' }).Id -eq $testRedis.Id) 'redis-alias'
Assert-LoginCheck ((Get-LoginRedis @{ REDIS_HOST = '192.168.10.137'; REDIS_PORT = '6380' }).Id -eq $testRedis.Id) 'redis-g28-published'
Assert-LoginRejected { Get-LoginRedis @{ REDIS_HOST = 'outside.invalid' } }
Assert-LoginRejected { Get-LoginRedis @{ REDIS_HOST = 'redis-auth'; SPRING_DATA_REDIS_DATABASE = '1' } }

$script:authContainer = [pscustomobject]@{ Image = 'sha256:test'; Config = @{ Env = @('AUTH_LOGIN_JWT_ENABLED=false',
    'AUTH_LOGIN_TRUSTED_PEERS=', 'OTHER=TEST_ONLY_CANARY'); Labels = @{ 'com.docker.compose.project' = 'test' } };
    Mounts = @(); HostConfig = @{ PortBindings = @{} }; NetworkSettings = @{ Networks = @{ test = @{} } } }
$script:loginState = [pscustomobject]@{ authImage = $authContainer.Image; project = 'test'; composeHash = 'TEST-HASH';
    authEnvironment = [pscustomobject](Get-LoginEnvironment $authContainer); authShape = (Get-LoginShape $authContainer);
    gatewayPeer = '172.22.0.123' }
function Get-LoginAuth { return $script:authContainer }
function Get-FileHash { param($LiteralPath, $Algorithm) return @{ Hash = 'TEST-HASH' } }
function Set-Content {
    param($LiteralPath, $Encoding, [Parameter(ValueFromPipeline)]$Value)
    process { $script:overrideBody = $Value | ConvertFrom-Json }
}
function Invoke-HttpsDocker {
    param($Arguments)
    $script:authContainer.Config.Env = @($script:overrideBody.services.'auth-service'.environment.PSObject.Properties |
        ForEach-Object { "$($_.Name)=$($_.Value)" })
}
$previousCompose = $env:DEV_COMPOSE_DIR
try {
    $env:DEV_COMPOSE_DIR = 'C:\Users\G28\Desktop\docker-compose'
    Set-LoginAuth $true
    Assert-LoginCheck ($overrideBody.services.'auth-service'.environment.AUTH_LOGIN_JWT_ENABLED -ceq 'true' -and
        $overrideBody.services.'auth-service'.environment.AUTH_LOGIN_TRUSTED_PEERS -ceq '172.22.0.123') 'enable-exact-peer'
    Set-LoginAuth $false
    Assert-LoginCheck ((Get-LoginShape $authContainer) -ceq $loginState.authShape) 'restore-original-environment'
    $authContainer.Image = 'sha256:changed'
    Assert-LoginRejected { Set-LoginAuth $false }
} finally { $env:DEV_COMPOSE_DIR = $previousCompose }
$requestFunction = ${function:Invoke-LoginRequest}
function Invoke-AccountDocker {
    param($Arguments, $InputText)
    $script:curlConfig = $InputText
    if ($script:failCurl) { $script:accountNativeExit = 60; throw 'TEST ONLY: certificate rejected' }
    return "HTTP/1.1 200 OK`r`nContent-Type: application/json`r`n`r`n{}"
}
Invoke-LoginRequest '/actuator/health' | Out-Null
Assert-LoginCheck ($curlConfig -match 'https://localhost:8443' -and
    $curlConfig -match 'connect-to =' -and $curlConfig -match 'cacert =' -and
    $curlConfig -notmatch 'insecure') 'request-keeps-tls-verification'
Invoke-LoginRequest '/api/media/test' @('Authorization: Bearer invalid') -DirectMedia | Out-Null
Assert-LoginCheck ($curlConfig -match 'http://media-service:8080' -and
    $curlConfig -notmatch 'connect-to =|cacert =') 'direct-media-control'
Assert-LoginRejected { Invoke-LoginRequest '/actuator/health' @("X-Test: invalid`r`nInjected: value") }
$script:failCurl = $true
Assert-LoginRejected { Invoke-LoginRequest '/actuator/health' }
Assert-LoginCheck ($script:loginCurlExit -eq 60 -and $null -eq $script:loginHttpStatus) 'retain-curl-failure'

function Invoke-LoginRequest {
    param($Path, $Headers, $Body, $Caller, [switch]$PlainAuth, [switch]$DirectMedia)
    $script:mediaCalls++
    if ($DirectMedia) { return @{ status = $script:directMediaStatus } }
    if (-not $Headers) { return @{ status = 401 } }
    if ($Headers[0] -ceq 'Authorization: Bearer e30.e30.AA') {
        Assert-LoginCheck ($Headers.Count -eq 5) 'forged-headers-tested'
        return @{ status = $script:mediaStatus; body = $script:mediaBody }
    }
    return @{ status = 401 }
}
try {
    $script:directMediaStatus = 401
    $script:mediaStatus = 404
    $script:mediaBody = '{"code":"NOT_FOUND"}'
    $script:mediaCalls = 0
    Assert-LoginMedia 'e30.e30.AA'
    Assert-LoginCheck ($mediaCalls -eq 4) 'four-media-requests-only'
    $script:mediaBody = '{"code":"UNAUTHORIZED"}'
    Assert-LoginRejected { Assert-LoginMedia 'e30.e30.AA' }
    $script:mediaBody = '{"code":"NOT_FOUND"}'
    $script:mediaStatus = 401
    Assert-LoginRejected { Assert-LoginMedia 'e30.e30.AA' }
    $script:mediaStatus = 404
    $script:directMediaStatus = 404
    Assert-LoginRejected { Assert-LoginMedia 'e30.e30.AA' }
} finally { ${function:Invoke-LoginRequest} = $requestFunction }
$cleanupFunctions = @('Assert-LoginPath', 'Test-Path', 'Get-Content', 'Get-ChildItem', 'Remove-Item',
    'Save-LoginState', 'Remove-LoginRefresh', 'Set-LoginAuth', 'Assert-HttpsAuthDisabled', 'Get-LoginAuth',
    'Invoke-AccountDocker', 'Invoke-HttpsDocker', 'Read-HttpsContainer', 'Assert-HttpsOwner',
    'Invoke-G28Https', 'Assert-LoginOriginalGateway')
$cleanupOriginals = @{}
foreach ($name in $cleanupFunctions) {
    $function = Get-Item -LiteralPath "Function:\$name" -ErrorAction SilentlyContinue
    if ($function) { $cleanupOriginals[$name] = $function.ScriptBlock }
}
try {
    $script:cleanupTrace = @()
    $script:cleanupFiles = @('state.json', 'auth-override.json', 'gateway.env', 'server.pem', 'Auth17Probe.class')
    $script:cleanupDirectoryExists = $true
    $script:failRefreshCleanup = $true
    $script:cleanupState = [pscustomobject]@{ owner = ('a' * 32); authTouched = $true; originalGatewayId = 'original';
        uuid = $uuid; refreshHash = ('b' * 64); redisId = 'redis'; redisImage = 'sha256:redis'; redisName = '/redis';
        authEnvironment = [pscustomobject]@{ REDIS_PASSWORD = 'TEST_ONLY_REDIS'; MYSQL_PASSWORD = 'TEST_ONLY_DB' } }
    function Assert-LoginPath { }
    function Test-Path {
        param($LiteralPath)
        if ($LiteralPath -eq $loginStateFile) { return 'state.json' -in $script:cleanupFiles }
        return $script:cleanupDirectoryExists
    }
    function Get-Content {
        param($LiteralPath, [switch]$Raw, $Encoding)
        if ($LiteralPath -eq $loginStateFile) { return $script:cleanupState | ConvertTo-Json -Depth 12 }
        return '{}'
    }
    function Get-ChildItem {
        param($LiteralPath, [switch]$Force)
        foreach ($name in $script:cleanupFiles) {
            [pscustomobject]@{ Name = $name; FullName = (Join-Path $loginDirectory $name);
                PSIsContainer = $false; Attributes = [IO.FileAttributes]::Normal }
        }
    }
    function Remove-Item {
        param($LiteralPath, [switch]$Force)
        if ($LiteralPath -eq $loginDirectory) { $script:cleanupDirectoryExists = $false; return }
        $script:cleanupFiles = @($script:cleanupFiles | Where-Object { $_ -ne [IO.Path]::GetFileName($LiteralPath) })
    }
    function Save-LoginState { $script:cleanupState = $script:loginState }
    function Remove-LoginRefresh {
        $script:cleanupTrace += 'refresh'
        if ($script:failRefreshCleanup) { throw 'TEST ONLY: Redis unavailable' }
    }
    function Set-LoginAuth {
        param([bool]$Enabled)
        Assert-LoginCheck (-not $Enabled) 'cleanup-restores-auth'
        $script:cleanupTrace += 'auth-restored'
    }
    function Assert-HttpsAuthDisabled { }
    function Get-LoginAuth { return @{ Id = 'auth' } }
    function Invoke-AccountDocker {
        param($Arguments, $InputText)
        if ($Arguments[-1] -like '*/.well-known/jwks.json') { return '404' }
        return '200'
    }
    function Invoke-HttpsDocker {
        param($Arguments)
        if ($Arguments[0] -eq 'ps') { return 'owned-resource' }
        $script:cleanupTrace += 'container-removed'
    }
    function Read-HttpsContainer {
        param($Id)
        return @{ Id = $Id; Config = @{ Labels = @{ 'gateway.auth17.login-owner' = ('a' * 32) } } }
    }
    function Assert-HttpsOwner { param($Container, $State) }
    function Invoke-G28Https { param($ActionName) $script:cleanupTrace += 'https-cleaned' }
    function Assert-LoginOriginalGateway { $script:cleanupTrace += 'original-healthy' }

    Assert-LoginRejected { Remove-LoginResources }
    Assert-LoginCheck ($cleanupTrace[0] -eq 'auth-restored' -and
        @($cleanupTrace | Where-Object { $_ -eq 'container-removed' }).Count -eq 4 -and
        'https-cleaned' -in $cleanupTrace -and 'original-healthy' -in $cleanupTrace) 'redis-failure-does-not-block-resources'
    Assert-LoginCheck ($cleanupFiles.Count -eq 1 -and $cleanupFiles[0] -eq 'state.json' -and
        $cleanupState.refreshCleanupPending -and $cleanupState.authEnvironment.REDIS_PASSWORD -ceq 'TEST_ONLY_REDIS' -and
        'MYSQL_PASSWORD' -notin $cleanupState.authEnvironment.PSObject.Properties.Name -and
        'authTouched' -notin $cleanupState.PSObject.Properties.Name) 'only-refresh-retry-state-remains'
    $script:cleanupTrace = @()
    Assert-LoginRejected { Remove-LoginResources }
    Assert-LoginCheck ($cleanupTrace.Count -eq 1 -and $cleanupTrace[0] -eq 'refresh' -and
        $cleanupDirectoryExists) 'pending-retry-does-not-repeat-resource-cleanup'
    $script:failRefreshCleanup = $false
    Remove-LoginResources
    Assert-LoginCheck (-not $cleanupDirectoryExists -and $cleanupFiles.Count -eq 0) 'successful-retry-removes-state'
} finally {
    foreach ($name in $cleanupFunctions) {
        if ($cleanupOriginals.ContainsKey($name)) { Set-Item -LiteralPath "Function:\$name" -Value $cleanupOriginals[$name] }
        else { Microsoft.PowerShell.Management\Remove-Item -LiteralPath "Function:\$name" -Force }
    }
}
Write-Output 'PASS: token contracts, Auth restore, TLS diagnostics, Media checks and Redis-failure cleanup/retry (no resources created)'
