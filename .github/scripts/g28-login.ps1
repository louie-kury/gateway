param([ValidateSet('Inspect', 'Run', 'Recover')][string]$Operation = 'Inspect')

$ErrorActionPreference = 'Stop'
$requestedLoginOperation = $Operation
. "$PSScriptRoot\g28-account.ps1"
$Operation = $requestedLoginOperation
$loginDirectory = 'C:\Users\G28\AppData\Local\Temp\gateway-auth17-login'
$loginStateFile = Join-Path $loginDirectory 'state.json'
$callerName = 'gateway-auth17-caller'
$probeName = 'gateway-auth17-probe'
$untrustedName = 'gateway-auth17-untrusted'
$redisPasswordRead = 'IFS= read -r AUTH17_REDIS64 || exit 91; if [ -n "$AUTH17_REDIS64" ]; then REDISCLI_AUTH=$(printf %s "$AUTH17_REDIS64" | base64 --decode --ignore-garbage) || exit 92; export REDISCLI_AUTH; else unset REDISCLI_AUTH; fi; command -v redis-cli >/dev/null 2>&1 || exit 93; exec redis-cli --no-auth-warning "$@"'

function Assert-LoginCheck {
    param($Condition, [string]$Check)
    if (-not $Condition) { throw "Login verification check failed: $Check." }
}

function Get-LoginEnvironment {
    param($Container)
    $values = @{}
    foreach ($entry in $Container.Config.Env) {
        $pair = $entry.Split('=', 2)
        Assert-LoginCheck ($pair.Count -eq 2 -and -not $values.ContainsKey($pair[0])) 'environment'
        $values[$pair[0]] = $pair[1]
    }
    return $values
}

function Assert-LoginPath {
    Assert-LoginCheck ([IO.Path]::GetFullPath($loginDirectory) -ceq
        'C:\Users\G28\AppData\Local\Temp\gateway-auth17-login') 'private-path'
    $path = $loginDirectory
    while ($path) {
        if (Test-Path -LiteralPath $path) {
            Assert-LoginCheck (-not ((Get-Item -LiteralPath $path -Force).Attributes -band
                [IO.FileAttributes]::ReparsePoint)) 'path-link'
        }
        $path = [IO.Path]::GetDirectoryName($path)
    }
    if (Test-Path -LiteralPath $loginStateFile) {
        Assert-LoginCheck (-not ((Get-Item -LiteralPath $loginStateFile -Force).Attributes -band
            [IO.FileAttributes]::ReparsePoint)) 'state-link'
    }
}

function Save-LoginState {
    $script:loginState | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $loginStateFile -Encoding UTF8
}

function Get-LoginAuth {
    $ids = @(Invoke-HttpsDocker @('compose', '-f', (Join-Path $env:DEV_COMPOSE_DIR 'docker-compose.yml'),
        'ps', '--quiet', 'auth-service'))
    Assert-LoginCheck ($ids.Count -eq 1) 'auth-container'
    return Read-HttpsContainer $ids[0]
}

function Get-LoginRedis {
    param($AuthEnvironment)
    $hostName = if ($AuthEnvironment.SPRING_DATA_REDIS_HOST) { $AuthEnvironment.SPRING_DATA_REDIS_HOST } else { $AuthEnvironment.REDIS_HOST }
    $port = if ($AuthEnvironment.SPRING_DATA_REDIS_PORT) { $AuthEnvironment.SPRING_DATA_REDIS_PORT } elseif (
        $AuthEnvironment.REDIS_PORT) { $AuthEnvironment.REDIS_PORT } else { '6379' }
    Assert-LoginCheck ($port -match '^\d{1,5}$' -and [int]$port -ge 1 -and [int]$port -le 65535 -and
        (-not $AuthEnvironment.SPRING_DATA_REDIS_DATABASE -or $AuthEnvironment.SPRING_DATA_REDIS_DATABASE -eq '0') -and
        -not $AuthEnvironment.SPRING_DATA_REDIS_URL) 'redis-database-boundary'
    $ids = @(Invoke-HttpsDocker @('ps', '--quiet'))
    $matches = @($ids | ForEach-Object { Read-HttpsContainer $_ } | Where-Object {
        if ($_.Config.Image -notmatch '(^|/)redis(:|@)' -or -not $_.State.Running) { return $false }
        $sameNetwork = $hostName -in $_.NetworkSettings.Networks.$networkName.Aliases -and $port -eq '6379'
        $published = @($_.NetworkSettings.Ports.'6379/tcp' | Where-Object {
            $_.HostPort -eq $port -and $_.HostIp -in @('0.0.0.0', '::', '192.168.10.137') })
        return $sameNetwork -or ($hostName -eq '192.168.10.137' -and $published.Count -gt 0 -and
            @(Get-NetIPAddress -IPAddress $hostName -ErrorAction Stop).Count -gt 0)
    })
    Assert-LoginCheck ($matches.Count -eq 1) 'redis-provider'
    return $matches[0]
}

function Invoke-LoginRedis {
    param([string]$Id, $AuthEnvironment, [string[]]$Arguments)
    $password = if ($AuthEnvironment.ContainsKey('SPRING_DATA_REDIS_PASSWORD')) {
        $AuthEnvironment.SPRING_DATA_REDIS_PASSWORD } else { $AuthEnvironment.REDIS_PASSWORD }
    $username = if ($AuthEnvironment.SPRING_DATA_REDIS_USERNAME) { $AuthEnvironment.SPRING_DATA_REDIS_USERNAME } else { $AuthEnvironment.REDIS_USERNAME }
    Assert-LoginCheck ($password -notmatch '[\r\n]' -and (-not $username -or $username -cmatch '^[A-Za-z0-9_-]+$')) 'redis-credential-shape'
    $cliArguments = @('exec', '-i', $Id, 'sh', '-c', $redisPasswordRead, 'sh')
    if ($username) { $cliArguments += @('--user', $username) }
    $inputText = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes([string]$password)) + "`n"
    return Invoke-AccountDocker ($cliArguments + $Arguments) $inputText
}

function Get-LoginShape {
    param($Container)
    return [ordered]@{ image = $Container.Image; environment = @($Container.Config.Env | Sort-Object);
        mounts = @($Container.Mounts | ForEach-Object { "$($_.Type)|$($_.Source)|$($_.Destination)|$($_.RW)" } | Sort-Object);
        ports = ($Container.HostConfig.PortBindings | ConvertTo-Json -Compress -Depth 5);
        networks = @($Container.NetworkSettings.Networks.PSObject.Properties.Name | Sort-Object) } |
        ConvertTo-Json -Compress -Depth 6
}

function Set-LoginAuth {
    param([bool]$Enabled)
    $composeFile = Join-Path $env:DEV_COMPOSE_DIR 'docker-compose.yml'
    Assert-LoginCheck ((Get-FileHash -LiteralPath $composeFile -Algorithm SHA256).Hash -ceq
        $script:loginState.composeHash) 'compose-unchanged'
    $current = Get-LoginAuth
    Assert-LoginCheck ($current.Image -ceq $script:loginState.authImage -and
        $current.Config.Labels.'com.docker.compose.project' -ceq $script:loginState.project) 'auth-ownership'
    $currentValues = Get-LoginEnvironment $current
    $unchangedEnvironment = @($current.Config.Env | Where-Object { $_ -notmatch '^AUTH_LOGIN_(JWT_ENABLED|TRUSTED_PEERS)=' } | Sort-Object)
    $baselineEnvironment = @($script:loginState.authEnvironment.PSObject.Properties | ForEach-Object {
        "$($_.Name)=$($_.Value)" } | Where-Object { $_ -notmatch '^AUTH_LOGIN_(JWT_ENABLED|TRUSTED_PEERS)=' } | Sort-Object)
    Assert-LoginCheck (($unchangedEnvironment -join "`n") -ceq ($baselineEnvironment -join "`n")) 'auth-concurrent-environment'
    Assert-LoginCheck (($currentValues.AUTH_LOGIN_JWT_ENABLED -ceq 'false' -and
        $currentValues.AUTH_LOGIN_TRUSTED_PEERS -ceq $script:loginState.authEnvironment.AUTH_LOGIN_TRUSTED_PEERS) -or
        ($currentValues.AUTH_LOGIN_JWT_ENABLED -ceq 'true' -and
        $currentValues.AUTH_LOGIN_TRUSTED_PEERS -ceq $script:loginState.gatewayPeer)) 'auth-concurrent-trust'
    $current.Config.Env = @($script:loginState.authEnvironment.PSObject.Properties | ForEach-Object { "$($_.Name)=$($_.Value)" })
    Assert-LoginCheck ((Get-LoginShape $current) -ceq $script:loginState.authShape) 'auth-concurrent-shape'
    $values = @{}
    foreach ($property in $script:loginState.authEnvironment.PSObject.Properties) { $values[$property.Name] = $property.Value }
    $values.AUTH_LOGIN_JWT_ENABLED = if ($Enabled) { 'true' } else { 'false' }
    $values.AUTH_LOGIN_TRUSTED_PEERS = if ($Enabled) { $script:loginState.gatewayPeer } else {
        $script:loginState.authEnvironment.AUTH_LOGIN_TRUSTED_PEERS }
    $override = Join-Path $loginDirectory 'auth-override.json'
    @{ services = @{ 'auth-service' = @{ image = $script:loginState.authImage; environment = $values } } } |
        ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $override -Encoding UTF8
    Invoke-HttpsDocker @('compose', '--project-directory', $env:DEV_COMPOSE_DIR, '-f', $composeFile,
        '-f', $override, 'up', '--detach', '--no-deps', '--no-build', '--pull', 'never', 'auth-service') | Out-Null
    $restored = Get-LoginAuth
    $actual = Get-LoginEnvironment $restored
    Assert-LoginCheck ($actual.AUTH_LOGIN_JWT_ENABLED -ceq $values.AUTH_LOGIN_JWT_ENABLED -and
        $actual.AUTH_LOGIN_TRUSTED_PEERS -ceq $values.AUTH_LOGIN_TRUSTED_PEERS) 'auth-setting'
    if (-not $Enabled) {
        Assert-LoginCheck ((Get-LoginShape $restored) -ceq $script:loginState.authShape) 'auth-restored'
    }
}

function ConvertFrom-LoginBase64Url {
    param([string]$Value)
    Assert-LoginCheck ($Value -cmatch '^[A-Za-z0-9_-]+$') 'base64url'
    $padded = $Value.Replace('-', '+').Replace('_', '/')
    return ,([Convert]::FromBase64String($padded.PadRight($padded.Length + ((4 - $padded.Length % 4) % 4), '=')))
}

function Read-LoginJwt {
    param([string]$Token)
    $parts = $Token.Split('.')
    Assert-LoginCheck ($parts.Count -eq 3) 'jwt-shape'
    return @{ header = ([Text.Encoding]::UTF8.GetString((ConvertFrom-LoginBase64Url $parts[0])) | ConvertFrom-Json);
        claims = ([Text.Encoding]::UTF8.GetString((ConvertFrom-LoginBase64Url $parts[1])) | ConvertFrom-Json);
        signature = (ConvertFrom-LoginBase64Url $parts[2]);
        signed = [Text.Encoding]::ASCII.GetBytes($parts[0] + '.' + $parts[1]) }
}

function Assert-LoginClaims {
    param($Claims, [string]$Issuer, [string]$Audience, [string]$Uuid)
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    Assert-LoginCheck ($Claims.iss -ceq $Issuer -and @($Claims.aud).Count -eq 1 -and
        @($Claims.aud)[0] -ceq $Audience -and $Claims.sub -ceq $Uuid -and
        $Claims.iat -is [ValueType] -and $Claims.exp -is [ValueType] -and
        $Claims.iat -le ($now + 30) -and $Claims.exp -gt ($now - 30) -and
        $Claims.exp -gt $Claims.iat) 'jwt-claims'
}

function Assert-LoginAccessToken {
    param([string]$Token, $Jwks, [string]$Uuid, [string]$Issuer, [string]$Audience)
    $jwt = Read-LoginJwt $Token
    $keys = @($Jwks.keys | Where-Object { $_.kid -ceq $jwt.header.kid -and $_.kty -ceq 'RSA' -and
        $_.alg -ceq 'RS256' -and $_.use -ceq 'sig' })
    Assert-LoginCheck ($jwt.header.alg -ceq 'RS256' -and $keys.Count -eq 1) 'access-key'
    $parameters = New-Object Security.Cryptography.RSAParameters
    $parameters.Modulus = ConvertFrom-LoginBase64Url $keys[0].n
    $parameters.Exponent = ConvertFrom-LoginBase64Url $keys[0].e
    $rsa = [Security.Cryptography.RSA]::Create()
    try {
        $rsa.ImportParameters($parameters)
        Assert-LoginCheck ($rsa.KeySize -ge 2048 -and $rsa.VerifyData($jwt.signed, $jwt.signature,
            [Security.Cryptography.HashAlgorithmName]::SHA256, [Security.Cryptography.RSASignaturePadding]::Pkcs1)) 'access-signature'
    } finally { $rsa.Dispose() }
    Assert-LoginClaims $jwt.claims $Issuer $Audience $Uuid
    Assert-LoginCheck (($jwt.claims.exp - $jwt.claims.iat) -eq 900) 'access-ttl'
}

function Assert-LoginInternalToken {
    param([string]$Token, [string]$Secret, [string]$Uuid)
    $jwt = Read-LoginJwt $Token
    $key = [Text.Encoding]::UTF8.GetBytes($Secret)
    Assert-LoginCheck ($key.Length -ge 32) 'internal-key-length'
    $algorithm = if ($key.Length -ge 64) { '512' } elseif ($key.Length -ge 48) { '384' } else { '256' }
    Assert-LoginCheck ($jwt.header.alg -ceq ('HS' + $algorithm)) 'internal-algorithm'
    $hmac = New-Object ("Security.Cryptography.HMACSHA$algorithm")
    try { $hmac.Key = $key; $expected = $hmac.ComputeHash($jwt.signed) } finally { $hmac.Dispose() }
    $difference = $expected.Length -bxor $jwt.signature.Length
    for ($i = 0; $i -lt [Math]::Min($expected.Length, $jwt.signature.Length); $i++) {
        $difference = $difference -bor ($expected[$i] -bxor $jwt.signature[$i])
    }
    Assert-LoginCheck ($difference -eq 0) 'internal-signature'
    Assert-LoginClaims $jwt.claims 'gateway' $probeName $Uuid
    Assert-LoginCheck ($jwt.claims.accountId -ceq $Uuid -and ($jwt.claims.exp - $jwt.claims.iat) -eq 60 -and
        $jwt.claims.jti -match '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') 'internal-identity'
}

function Invoke-LoginRequest {
    param([string]$Path, [string[]]$Headers = @(), $Body = $null, [string]$Caller = $callerName,
        [switch]$PlainAuth, [switch]$DirectMedia)
    Assert-LoginCheck ($Path -match '^/[A-Za-z0-9/._-]+$') 'request-path'
    $url = if ($PlainAuth) { "http://auth-service:8080$Path" } elseif ($DirectMedia) {
        "http://media-service:8080$Path" } else { "https://localhost:8443$Path" }
    $config = @('silent', 'show-error', 'max-time = 12', 'noproxy = "*"', 'include', ('url = "' + $url + '"'))
    if (-not ($PlainAuth -or $DirectMedia)) {
        $config += @('connect-to = "localhost:8443:gateway-auth17-https:8443"', 'cacert = "/run/auth17/server.pem"')
    }
    foreach ($header in $Headers) {
        Assert-LoginCheck ($header -notmatch '[\r\n]') 'header-line'
        $config += 'header = "' + $header.Replace('\', '\\').Replace('"', '\"') + '"'
    }
    if ($null -ne $Body) {
        $json = $Body | ConvertTo-Json -Compress
        $config += @('header = "Content-Type: application/json"',
            ('data-binary = "' + $json.Replace('\', '\\').Replace('"', '\"') + '"'))
    }
    $script:loginHttpStatus = $null
    $script:loginCurlExit = $null
    try { $raw = @(Invoke-AccountDocker @('exec', '-i', $Caller, 'curl', '--config', '-') ($config -join "`n")) }
    catch { $script:loginCurlExit = $script:accountNativeExit; throw }
    $text = $raw -join "`n"
    Assert-LoginCheck ($text -match '^HTTP/\S+ (\d{3})[^\n]*\n') 'http-response'
    $status = [int]$Matches[1]
    $script:loginHttpStatus = $status
    $split = $text -split '\r?\n\r?\n', 2
    $responseHeaders = @{}
    foreach ($line in ($split[0] -split '\r?\n' | Select-Object -Skip 1)) {
        $pair = $line.Split(':', 2)
        if ($pair.Count -eq 2) { $responseHeaders[$pair[0].ToLowerInvariant()] = $pair[1].Trim() }
    }
    return @{ status = $status; headers = $responseHeaders; body = if ($split.Count -gt 1) { $split[1] } else { '' } }
}

function Assert-LoginMedia {
    param([string]$AccessToken)
    $mediaId = [guid]::NewGuid().ToString()
    $path = "/media-service/api/media/$mediaId"
    $direct = Invoke-LoginRequest "/api/media/$mediaId" @('Authorization: Bearer invalid') -DirectMedia
    Assert-LoginCheck ($direct.status -eq 401) 'media-receiver-rejects-invalid-identity'
    Assert-LoginCheck ((Invoke-LoginRequest $path).status -eq 401) 'media-missing-access'
    $response = Invoke-LoginRequest $path @("Authorization: Bearer $AccessToken",
        'X-Account-Id: attacker', 'X-Account-Id: duplicate',
        'X-Internal-Token: attacker', 'X-Internal-Token: duplicate')
    # A missing resource proves authentication reached Media without creating business data.
    Assert-LoginCheck ($response.status -eq 404 -and
        ($response.body | ConvertFrom-Json).code -ceq 'NOT_FOUND') 'media-authenticated-not-found'
    $parts = $AccessToken.Split('.')
    $signature = ConvertFrom-LoginBase64Url $parts[2]
    $signature[0] = $signature[0] -bxor 1
    $tampered = $parts[0] + '.' + $parts[1] + '.' + [Convert]::ToBase64String($signature).TrimEnd('=').Replace('+','-').Replace('/','_')
    Assert-LoginCheck ((Invoke-LoginRequest $path @("Authorization: Bearer $tampered")).status -eq 401) 'media-tampered-access'
}

function Remove-LoginRefresh {
    if (-not $script:loginState.refreshHash) { return }
    Assert-LoginCheck ($script:loginState.refreshHash -cmatch '^[a-f0-9]{64}$' -and
        $script:loginState.uuid -cmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') 'refresh-owner'
    $redis = Read-HttpsContainer $script:loginState.redisId
    Assert-LoginCheck ($redis.State.Running -and $redis.Image -ceq $script:loginState.redisImage -and
        $redis.Name -ceq $script:loginState.redisName) 'redis-container'
    $key = 'auth:login:refresh:' + $script:loginState.refreshHash
    $lua = "local v=redis.call('GET',KEYS[1]); if not v then return 0 end; if v~=ARGV[1] then return -1 end; return redis.call('DEL',KEYS[1])"
    # A single EVAL compares the owner and removes only the record issued by this run.
    $authEnvironment = @{}
    foreach ($property in $script:loginState.authEnvironment.PSObject.Properties) { $authEnvironment[$property.Name] = $property.Value }
    $result = @(Invoke-LoginRedis $redis.Id $authEnvironment @('EVAL', $lua, '1', $key, $script:loginState.uuid))
    Assert-LoginCheck ($result.Count -eq 1 -and $result[0] -in @('0', '1')) 'refresh-delete-owner'
    $remaining = @(Invoke-LoginRedis $redis.Id $authEnvironment @('EXISTS', $key))
    Assert-LoginCheck ($remaining.Count -eq 1 -and $remaining[0] -eq '0') 'refresh-deleted'
}

function Assert-LoginOriginalGateway {
    $original = Read-HttpsContainer $script:loginState.originalGatewayId
    Assert-HttpsSource $original
    $request = [Net.HttpWebRequest]::Create('http://192.168.10.137:8080/actuator/health')
    $request.Proxy = $null; $request.Timeout = 5000
    $response = $request.GetResponse()
    try { Assert-LoginCheck ([int]$response.StatusCode -eq 200) 'original-gateway-health' } finally { $response.Dispose() }
}

function Remove-LoginResources {
    param([switch]$RecoverOnly)
    Assert-LoginPath
    if (-not (Test-Path -LiteralPath $loginStateFile)) {
        Assert-LoginCheck (-not (Test-Path -LiteralPath $loginDirectory)) 'missing-ownership'
        return
    }
    $script:loginState = Get-Content -LiteralPath $loginStateFile -Raw -Encoding UTF8 | ConvertFrom-Json
    Assert-LoginCheck ($script:loginState.owner -cmatch '^[a-f0-9]{32}$') 'state-owner'
    if (-not $script:loginState.refreshCleanupPending) {
        if ($script:loginState.authTouched) { Set-LoginAuth $false }
        Assert-HttpsAuthDisabled
        if ($script:loginState.authTouched) {
            $restoredAuth = Get-LoginAuth
            $healthy = $false
            for ($attempt = 0; $attempt -lt 40; $attempt++) {
                try {
                    $health = @(Invoke-AccountDocker @('exec', $restoredAuth.Id, 'curl', '--silent', '--show-error',
                        '--max-time', '3', '--noproxy', '*', '--output', '/dev/null', '--write-out', '%{http_code}',
                        'http://127.0.0.1:8080/actuator/health') '')
                    $healthy = $health.Count -eq 1 -and $health[0] -eq '200'
                } catch { }
                if ($healthy) { break }; Start-Sleep -Seconds 2
            }
            Assert-LoginCheck $healthy 'restored-auth-health'
            $disabledJwks = @(Invoke-AccountDocker @('exec', $restoredAuth.Id, 'curl', '--silent', '--show-error',
                '--max-time', '3', '--noproxy', '*', '--output', '/dev/null', '--write-out', '%{http_code}',
                'http://127.0.0.1:8080/.well-known/jwks.json') '')
            Assert-LoginCheck ($disabledJwks.Count -eq 1 -and $disabledJwks[0] -eq '404') 'restored-jwks-disabled'
        }
    }
    $refreshCleanupFailed = $false
    try { Remove-LoginRefresh } catch { $refreshCleanupFailed = $true }
    if (-not $script:loginState.refreshCleanupPending) {
        foreach ($name in @($callerName, $untrustedName, $probeName, $containerName)) {
            $ids = @(Invoke-HttpsDocker @('ps', '--all', '--quiet', '--filter', "name=^/$name`$"))
            if ($ids.Count -eq 0) { continue }
            Assert-LoginCheck ($ids.Count -eq 1) 'resource-count'
            $container = Read-HttpsContainer $ids[0]
            if ($name -eq $containerName) {
                $httpsState = Get-Content -LiteralPath $stateFile -Raw -Encoding UTF8 | ConvertFrom-Json
                Assert-HttpsOwner $container $httpsState
            } else {
                Assert-LoginCheck ($container.Config.Labels.'gateway.auth17.login-owner' -ceq
                    $script:loginState.owner) 'resource-owner'
            }
            Invoke-HttpsDocker @('rm', '--force', $container.Id) | Out-Null
        }
        Invoke-G28Https 'Cleanup' | Out-Null
        Assert-LoginOriginalGateway
    }
    $allowed = @('state.json', 'auth-override.json', 'gateway.env', 'server.pem', 'Auth17Probe.class')
    Assert-LoginCheck (@(Get-ChildItem -LiteralPath $loginDirectory -Force | Where-Object {
        $_.Name -notin $allowed -or $_.PSIsContainer -or ($_.Attributes -band [IO.FileAttributes]::ReparsePoint)
    }).Count -eq 0) 'cleanup-files'
    foreach ($file in Get-ChildItem -LiteralPath $loginDirectory -Force) {
        if ($file.Name -ne 'state.json') { Remove-Item -LiteralPath $file.FullName -Force }
    }
    if ($refreshCleanupFailed) {
        $redisEnvironment = @{}
        foreach ($name in @('REDIS_PASSWORD', 'REDIS_USERNAME', 'SPRING_DATA_REDIS_PASSWORD', 'SPRING_DATA_REDIS_USERNAME')) {
            $property = $script:loginState.authEnvironment.PSObject.Properties[$name]
            if ($null -ne $property) { $redisEnvironment[$name] = $property.Value }
        }
        $script:loginState = [pscustomobject]@{ owner = $script:loginState.owner; refreshCleanupPending = $true;
            uuid = $script:loginState.uuid; refreshHash = $script:loginState.refreshHash;
            redisId = $script:loginState.redisId; redisImage = $script:loginState.redisImage;
            redisName = $script:loginState.redisName; authEnvironment = [pscustomobject]$redisEnvironment }
        Save-LoginState
        Assert-LoginCheck $false 'refresh-cleanup-pending'
    }
    Remove-Item -LiteralPath $loginStateFile -Force
    Assert-LoginCheck (@(Get-ChildItem -LiteralPath $loginDirectory -Force).Count -eq 0) 'cleanup-directory-empty'
    Remove-Item -LiteralPath $loginDirectory -Force
}

function Invoke-G28Login {
    param([string]$ActionName)
    Assert-LoginCheck ($env:RUNNER_NAME -ceq 'G28' -and
        $env:DEV_COMPOSE_DIR -ceq 'C:\Users\G28\Desktop\docker-compose') 'runner'
    Assert-LoginPath
    if ($ActionName -eq 'Recover') { Remove-LoginResources; return @{ recovered = $true } }
    $script:loginStage = 'account-context'
    $context = Get-AccountContext
    $auth = $context.auth
    $authEnv = Get-LoginEnvironment $auth
    $account = Get-Content -LiteralPath $accountFile -Raw -Encoding UTF8 | ConvertFrom-Json
    Assert-AccountState $account $context
    Assert-LoginCheck ($account.created -and $account.signupAttempted) 'created-account'
    $script:loginStage = 'original-gateway'
    $ids = @(Invoke-HttpsDocker @('compose', '-f', (Join-Path $env:DEV_COMPOSE_DIR 'docker-compose.yml'),
        'ps', '--quiet', 'gateway'))
    Assert-LoginCheck ($ids.Count -eq 1) 'original-gateway'
    $original = Read-HttpsContainer $ids[0]
    Assert-HttpsSource $original
    $mediaIds = @(Invoke-HttpsDocker @('compose', '-f', (Join-Path $env:DEV_COMPOSE_DIR 'docker-compose.yml'),
        'ps', '--quiet', 'media-service'))
    Assert-LoginCheck ($mediaIds.Count -eq 1) 'media-container'
    $media = Read-HttpsContainer $mediaIds[0]
    $mediaEnvironment = Get-LoginEnvironment $media
    $originalEnvironment = Get-LoginEnvironment $original
    Assert-LoginCheck ($media.State.Running -and $media.NetworkSettings.Networks.$networkName -and
        -not [string]::IsNullOrWhiteSpace($mediaEnvironment.MEDIA_INTERNAL_TOKEN_SECRET) -and
        $mediaEnvironment.MEDIA_INTERNAL_TOKEN_SECRET -ceq $originalEnvironment.GATEWAY_INTERNAL_TOKEN_SECRET) 'media-shared-key'
    $script:loginStage = 'redis-provider'
    $redis = Get-LoginRedis $authEnv
    $script:loginStage = 'redis-decoder-readiness'
    $version = (Invoke-HttpsDocker @('exec', $redis.Id, 'redis-cli', '--version')) -join ' '
    $script:loginRedisCliVersion = if ($version -match '^redis-cli [0-9]+\.[0-9]+\.[0-9]+') { $Matches[0] } else { 'unknown' }
    $decoded = @(Invoke-AccountDocker @('exec', '-i', $redis.Id, 'base64', '--decode', '--ignore-garbage') 'RzI4')
    Assert-LoginCheck ($decoded.Count -eq 1 -and $decoded[0] -ceq 'G28') 'redis-decoder-ready'
    $script:loginStage = 'redis-ping'
    $ping = @(Invoke-LoginRedis $redis.Id $authEnv @('PING'))
    Assert-LoginCheck ($ping.Count -eq 1 -and $ping[0] -eq 'PONG') 'redis-cleanup-ready'
    $script:loginStage = 'compose-read'
    $composeFile = Join-Path $env:DEV_COMPOSE_DIR 'docker-compose.yml'
    $compose = ((Invoke-HttpsDocker @('compose', '--project-directory', $env:DEV_COMPOSE_DIR, '-f',
        $composeFile, 'config', '--format', 'json')) -join "`n") | ConvertFrom-Json
    foreach ($property in $compose.services.'auth-service'.environment.PSObject.Properties) {
        Assert-LoginCheck ($authEnv[$property.Name] -ceq [string]$property.Value) 'compose-environment-matches'
    }
    if ($ActionName -eq 'Inspect') {
        return @{ inspected = $true; accountOwned = $true; authDisabled = $true; redisCleanupReady = $true;
            composeEnvironmentMatches = $true; compilerAvailable = [bool](Get-Command javac -ErrorAction SilentlyContinue) }
    }
    Assert-LoginCheck (-not (Test-Path -LiteralPath $loginDirectory)) 'fresh-run'
    foreach ($name in @($callerName, $untrustedName, $probeName)) {
        Assert-LoginCheck (@(Invoke-HttpsDocker @('ps', '--all', '--quiet', '--filter', "name=^/$name`$")).Count -eq 0) 'name-free'
    }
    Invoke-G28Https 'Verify' | Out-Null
    $httpsState = Get-Content -LiteralPath $stateFile -Raw -Encoding UTF8 | ConvertFrom-Json
    $baseline = Read-HttpsContainer $containerName
    $gatewayEnv = Get-LoginEnvironment $baseline
    New-Item -ItemType Directory -Path $loginDirectory | Out-Null
    $acl = New-Object Security.AccessControl.DirectorySecurity
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($sid in @([Security.Principal.WindowsIdentity]::GetCurrent().User,
        (New-Object Security.Principal.SecurityIdentifier('S-1-5-18')))) {
        $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule(
            $sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
    }
    Set-Acl -LiteralPath $loginDirectory -AclObject $acl
    $script:loginState = [pscustomobject]@{ owner = [guid]::NewGuid().ToString('N'); authImage = $auth.Image;
        authEnvironment = [pscustomobject]$authEnv; authShape = (Get-LoginShape $auth); authTouched = $false;
        project = $auth.Config.Labels.'com.docker.compose.project'; composeHash = (Get-FileHash $composeFile).Hash;
        originalGatewayId = $original.Id; redisId = $redis.Id; redisImage = $redis.Image; redisName = $redis.Name;
        uuid = $account.uuid; refreshHash = $null; gatewayPeer = $null }
    Save-LoginState
    $script:loginStage = 'private-resources'
    try {
        $certificate = New-Object Security.Cryptography.X509Certificates.X509Certificate2(
            (Join-Path $resourceDirectory 'server.pfx'), $gatewayEnv.SERVER_SSL_KEY_STORE_PASSWORD,
            [Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
        try { $pem = "-----BEGIN CERTIFICATE-----`n" + [Convert]::ToBase64String($certificate.RawData,
            [Base64FormattingOptions]::InsertLineBreaks) + "`n-----END CERTIFICATE-----`n" } finally { $certificate.Dispose() }
        [IO.File]::WriteAllText((Join-Path $loginDirectory 'server.pem'), $pem, (New-Object Text.UTF8Encoding($false)))
        Invoke-HttpsDocker @('run', '--detach', '--pull=never', '--name', $callerName, '--network', $networkName,
            '--label', "gateway.auth17.login-owner=$($loginState.owner)", '--mount',
            "type=bind,source=$loginDirectory\server.pem,target=/run/auth17/server.pem,readonly",
            '--entrypoint', 'sh', $auth.Image, '-c', 'sleep 1800') | Out-Null
        Invoke-HttpsDocker @('run', '--detach', '--pull=never', '--name', $untrustedName, '--network', $networkName,
            '--label', "gateway.auth17.login-owner=$($loginState.owner)", '--mount',
            "type=bind,source=$loginDirectory\server.pem,target=/run/auth17/server.pem,readonly",
            '--entrypoint', 'sh', $auth.Image, '-c', 'sleep 1800') | Out-Null
        $caller = Read-HttpsContainer $callerName
        $peer = $caller.NetworkSettings.Networks.$networkName.IPAddress
        Assert-LoginCheck ($peer -match '^\d{1,3}(\.\d{1,3}){3}$') 'caller-peer'
        $random = New-Object byte[] 32
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($random) } finally { $rng.Dispose() }
        $bffKey = [Convert]::ToBase64String($random)
        $gatewayEnv.GATEWAY_BFF_INTERNAL_KEY = $bffKey
        $gatewayEnv.GATEWAY_BFF_ALLOWED_PEERS = $peer
        $environmentFile = Join-Path $loginDirectory 'gateway.env'
        [IO.File]::WriteAllLines($environmentFile, @($gatewayEnv.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }),
            (New-Object Text.UTF8Encoding($false)))
        Invoke-HttpsDocker @('rm', '--force', $baseline.Id) | Out-Null
        Invoke-HttpsDocker @('run', '--detach', '--pull=never', '--name', $containerName, '--network', $networkName,
            '--label', "gateway.auth17.owner=$($httpsState.owner)", '--publish', '127.0.0.1:18443:8443',
            '--env-file', $environmentFile, '--mount',
            "type=bind,source=$resourceDirectory\server.pfx,target=/run/gateway-auth17/server.pfx,readonly", $expectedImage) | Out-Null
        Remove-Item -LiteralPath $environmentFile -Force
        $gateway = Read-HttpsContainer $containerName
        $loginState.gatewayPeer = $gateway.NetworkSettings.Networks.$networkName.IPAddress
        Save-LoginState
        $script:loginStage = 'trust-before-login'
        $healthy = $false
        for ($attempt = 0; $attempt -lt 35; $attempt++) {
            try { $healthy = (Invoke-LoginRequest '/actuator/health').status -eq 200 } catch { }
            if ($healthy) { break }; Start-Sleep -Seconds 2
        }
        Assert-LoginCheck $healthy 'tls-health'
        $loginPath = '/auth-service/api/auth/login'
        $goodHeaders = @("X-BFF-Internal-Key: $bffKey", 'X-Client-IP: 198.51.100.17')
        $badHeaders = @(@('X-BFF-Internal-Key: wrong', 'X-Client-IP: 198.51.100.17'),
            @('X-Client-IP: 198.51.100.17'),
            @("X-BFF-Internal-Key: $bffKey"),
            @("X-BFF-Internal-Key: $bffKey", "X-BFF-Internal-Key: $bffKey", 'X-Client-IP: 198.51.100.17'),
            @("X-BFF-Internal-Key: $bffKey", 'X-Client-IP: invalid'),
            @("X-BFF-Internal-Key: $bffKey", 'X-Client-IP: 198.51.100.17', 'X-Client-IP: 198.51.100.18'))
        foreach ($headers in $badHeaders) {
            Assert-LoginCheck ((Invoke-LoginRequest $loginPath $headers @{ loginId = 'invalid'; password = 'invalid' }).status -eq 403) 'bff-reject'
        }
        $untrusted = Invoke-LoginRequest $loginPath $goodHeaders @{ loginId = 'invalid'; password = 'invalid' } -Caller $untrustedName
        Assert-LoginCheck ($untrusted.status -eq 403) 'untrusted-peer'
        Assert-HttpsAuthDisabled
        $script:loginStage = 'auth-enable'
        $loginState.authTouched = $true
        Save-LoginState
        Set-LoginAuth $true
        $script:loginStage = 'jwks'
        $jwksResponse = $null
        for ($attempt = 0; $attempt -lt 40; $attempt++) {
            try { $jwksResponse = Invoke-LoginRequest '/.well-known/jwks.json' -PlainAuth } catch { }
            if ($jwksResponse -and $jwksResponse.status -eq 200) { break }; Start-Sleep -Seconds 2
        }
        Assert-LoginCheck ($jwksResponse -and $jwksResponse.status -eq 200) 'jwks-ready'
        $jwks = $jwksResponse.body | ConvertFrom-Json
        $script:loginStage = 'login'
        $wrong = $null
        for ($attempt = 0; $attempt -lt 8; $attempt++) {
            $wrong = Invoke-LoginRequest $loginPath $goodHeaders @{ loginId = $account.loginId; password = 'WrongAuth17Password' }
            if ($wrong.status -ne 503) { break }; Start-Sleep -Seconds 10
        }
        Assert-LoginCheck ($wrong.status -eq 401) 'wrong-password'
        $response = Invoke-LoginRequest $loginPath $goodHeaders @{ loginId = $account.loginId; password = $account.password }
        Assert-LoginCheck ($response.status -eq 200) 'login-success'
        $tokens = ($response.body | ConvertFrom-Json).data
        Assert-LoginCheck ($tokens.refreshToken -cmatch '^[A-Za-z0-9_-]{43}$') 'refresh-shape'
        $hash = [Security.Cryptography.SHA256]::Create()
        try { $loginState.refreshHash = ([BitConverter]::ToString($hash.ComputeHash(
            [Text.Encoding]::UTF8.GetBytes($tokens.refreshToken)))).Replace('-', '').ToLowerInvariant() } finally { $hash.Dispose() }
        Save-LoginState
        Assert-LoginCheck ($response.headers['cache-control'] -match '\bno-store\b') 'login-no-store'
        $issuer = if ($authEnv.AUTH_LOGIN_JWT_ISSUER) { $authEnv.AUTH_LOGIN_JWT_ISSUER } else { 'https://auth.dev.example.invalid' }
        $audience = if ($authEnv.AUTH_LOGIN_JWT_AUDIENCE) { $authEnv.AUTH_LOGIN_JWT_AUDIENCE } else { 'gateway-dev' }
        Assert-LoginAccessToken $tokens.accessToken $jwks $account.uuid $issuer $audience
        $script:loginStage = 'media-authentication'
        Assert-LoginMedia $tokens.accessToken
        $script:loginStage = 'verified'
    } finally {
        Remove-LoginResources
    }
    return @{ operation = 'Run'; login = 200; wrongPassword = 401; tlsVerified = $true;
        bffAndPeerRejected = $true; jwksAndRs256Verified = $true; mediaAuthenticationAccepted = $true;
        mediaReadStatus = 404; mediaBusinessSuccess = $false; forgedHeadersReplaced = $true; authRestored = $true;
        refreshDeleted = $true; temporaryResourcesDeleted = $true; receiver = 'media-service'; mediaImage = $media.Image; gatewayImage = $original.Image }
}

if ($MyInvocation.InvocationName -ne '.') {
    try { Invoke-G28Login $Operation | ConvertTo-Json -Depth 4 }
    catch {
        $check = if ($_.Exception.Message -cmatch '^Login verification check failed: ([a-z0-9-]+)\.$') { $Matches[1] } else { 'protected-error' }
        @{ operation = $Operation; succeeded = $false; check = $check; stage = $script:loginStage;
            sourceLine = $_.InvocationInfo.ScriptLineNumber; nativeExit = $script:accountNativeExit;
            httpStatus = $script:loginHttpStatus; curlExit = $script:loginCurlExit; redisError = $script:accountRedisError; redisCliVersion = $script:loginRedisCliVersion } | ConvertTo-Json
        Write-Error 'G28 로그인 검증이 실패했습니다. 비밀값 보호를 위해 원문은 출력하지 않습니다.'; exit 1
    }
}
