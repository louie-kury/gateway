param([switch]$DockerTransport)

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\g28-account.ps1"
$previousRunner = $env:RUNNER_NAME
$previousDirectory = $env:DEV_COMPOSE_DIR
$previousNativeExit = $global:LASTEXITCODE
$previousSignupCode = $env:GATEWAY17_SIGNUP_CODE
$canary = 'TEST_ONLY_SECRET_MUST_NOT_APPEAR'
function Assert-AccountCheck { param($Condition) if (-not $Condition) { throw '계정 안전장치 자체검사 실패' } }
function Assert-AccountRejected {
    param([scriptblock]$Call)
    $rejected = $false
    try { & $Call | Out-Null } catch {
        if ($_ -match [regex]::Escape($canary)) { throw '오류 비밀값 노출' }
        $rejected = $true
    }
    Assert-AccountCheck $rejected
}
try {
    if ($DockerTransport) {
        $transportCases = @('G28TransportCanary17', 'G28 canary !#=$ with spaces',
            ([string][char]0xD55C + 'G28Canary17'), '  G28 canary trailing  ')
        foreach ($text in $transportCases) {
            $transportArguments = @('run', '--rm', '--interactive', '--pull=never', '--network', 'none',
                '--entrypoint', 'sh', 'mysql:8.4.13', '-c', ($mysqlPasswordRead + '; printenv MYSQL_PWD | sha256sum'))
            $raw = @(Invoke-AccountDocker $transportArguments (New-AccountSqlInput $text 'SELECT 1;'))
            $hash = [Security.Cryptography.SHA256]::Create()
            try { $expected = ([BitConverter]::ToString($hash.ComputeHash([Text.Encoding]::UTF8.GetBytes($text + "`n")))).Replace('-','').ToLowerInvariant() }
            finally { $hash.Dispose() }
            Assert-AccountCheck (([string]$raw[0]).StartsWith($expected))
        }
        Write-Output 'PASS: real Docker stdin preserves ASCII, whitespace, UTF-8 and trailing spaces (network disabled, no DB started)'
    }
    $env:RUNNER_NAME = 'G28'; $env:DEV_COMPOSE_DIR = 'C:\Users\G28\Desktop\docker-compose'
    $auth = [pscustomobject]@{ Id = ('a' * 64); Config = @{ Labels = @{ 'com.docker.compose.service' = 'auth-service' };
        Env = @('MYSQL_URL=jdbc:mysql://mysql:3306/svc_identity','MYSQL_USERNAME=auth_user',"MYSQL_PASSWORD=$canary") } }
    $database = [pscustomobject]@{ Id = ('b' * 64); State = @{ Running = $true }; Config = @{ Image = 'mysql:8.4' };
        NetworkSettings = @{ Networks = @{ 'docker-compose_default' = @{ Aliases = @('mysql') } } } }
    function Assert-HttpsAuthDisabled { }
    $publishedDb = $false
    function Invoke-HttpsDocker {
        param($Arguments)
        if ($Arguments[0] -eq 'ps') { if ($publishedDb) { return $database.Id }; return @() }
        return @($auth.Id, $database.Id)
    }
    function Read-HttpsContainer { param($Id) if ($Id -eq $auth.Id) { return $auth }; return $database }
    $context = Get-AccountContext
    Assert-AccountCheck ($context.database.Id -eq $database.Id -and $context.schema -eq 'svc_identity')
    $originalEnv = $auth.Config.Env
    $auth.Config.Env = @('MYSQL_URL=jdbc:mysql://outside.invalid/svc_identity','MYSQL_USERNAME=auth_user',"MYSQL_PASSWORD=$canary")
    Assert-AccountRejected { Get-AccountContext }
    $auth.Config.Env = $originalEnv
    $nativeName = 'mysqld'
    function Get-NetIPAddress { param($IPAddress, $ErrorAction) return @{ IPAddress = $IPAddress } }
    function Get-NetTCPConnection { param($State, $LocalPort, $ErrorAction) return [pscustomobject]@{ LocalAddress = '0.0.0.0'; OwningProcess = 77 } }
    function Get-Process { param($Id, $ErrorAction) return @{ ProcessName = $nativeName; Path = 'C:\Program Files\MySQL\MySQL Server 8.4\bin\mysqld.exe' } }
    function Test-Path { param($LiteralPath) return $true }
    function Get-Item { param($LiteralPath) return @{ Attributes = [IO.FileAttributes]::Normal } }
    $publishedDb = $true
    $database.NetworkSettings.Ports = [pscustomobject]@{ '3306/tcp' = @(
        @{ HostIp = '0.0.0.0'; HostPort = '3306' }, @{ HostIp = '::'; HostPort = '3306' }) }
    Assert-AccountCheck ((Get-HostAccountDatabase ([uri]'mysql://192.168.10.137:3306/svc_identity')).Id -eq $database.Id)
    $publishedDb = $false
    $native = Get-HostAccountDatabase ([uri]'mysql://192.168.10.137:3306/svc_identity')
    Assert-AccountCheck ($native.provider -eq 'windows-mysql' -and $native.Id -match '^[a-f0-9]{64}$')
    $nativeName = 'ssh'
    Assert-AccountRejected { Get-HostAccountDatabase ([uri]'mysql://192.168.10.137:3306/svc_identity') }
    $nativeName = 'mysqld'
    $nativeContext = [pscustomobject]@{ database = $native; schema = 'svc_identity'; values = $context.values }
    $nativeStart = New-AccountMysqlProcess $nativeContext
    Assert-AccountCheck ($nativeStart.EnvironmentVariables['MYSQL_PWD'] -eq $canary -and
        $nativeStart.Arguments -notmatch [regex]::Escape($canary) -and $nativeStart.CreateNoWindow -and
        $nativeStart.Arguments.Contains('--host=192.168.10.137') -and
        $nativeStart.Arguments.StartsWith('--no-defaults --no-login-paths ') -and
        $nativeStart.EnvironmentVariables.Count -le 5)
    $auth.Config.Env = @('MYSQL_URL=jdbc:mysql://outside.invalid/wrong',
        'SPRING_DATASOURCE_URL=jdbc:mysql://mysql:3306/svc_identity','SPRING_DATASOURCE_USERNAME=auth_user',
        "SPRING_DATASOURCE_PASSWORD=$canary")
    Assert-AccountCheck ((Get-AccountContext).schema -eq 'svc_identity')
    $auth.Config.Env += 'SPRING_DATASOURCE_URL='
    Assert-AccountRejected { Get-AccountContext }
    $auth.Config.Env = $originalEnv
    $database.Config.Image = 'example/unrelated:test'
    Assert-AccountRejected { Get-AccountContext }
    $database.Config.Image = 'mysql:8.4'
    $auth.Config.Env = @('MYSQL_URL=jdbc:mysql://mysql/svc_identity','MYSQL_USERNAME=bad user',"MYSQL_PASSWORD=$canary")
    Assert-AccountRejected { Get-AccountContext }
    $auth.Config.Env = $originalEnv
    $env:RUNNER_NAME = 'G24'
    Assert-AccountRejected { Get-AccountContext }
    $env:RUNNER_NAME = 'G28'

    $state = [pscustomobject]@{ owner = ('1' * 32); loginId = ('gw17' + ('1' * 16)); email = "test'case@example.invalid";
        password = ('x' * 32); databaseId = $database.Id; schema = 'svc_identity'; uuid = $null; created = $false }
    Assert-AccountState $state $context
    $where = Get-AccountWhere $state
    Assert-AccountCheck ($where -match 'CONVERT\(0x[0-9A-F]+ USING utf8mb4\)' -and $where -notmatch "test'case")
    $state.loginId = "injected' OR 1=1"
    Assert-AccountRejected { Assert-AccountState $state $context }
    $state.loginId = 'gw17' + ('1' * 16)
    $state.databaseId = 'other'
    Assert-AccountRejected { Assert-AccountState $state $context }
    $state.databaseId = $database.Id
    $state.uuid = "injected'"
    Assert-AccountRejected { Assert-AccountState $state $context }
    $state.uuid = '11111111-1111-1111-1111-111111111111'
    Assert-AccountCheck ((Get-AccountWhere $state).Contains("a.uuid='$($state.uuid)'"))

    $sentArguments = $null; $sentInput = $null
    function docker { $global:LASTEXITCODE = 1; return "ERROR 1142 (42000): $canary" }
    Assert-AccountRejected { Invoke-AccountDocker @('exec') 'test-only-input' }
    Assert-AccountCheck ($script:accountNativeExit -eq 1 -and $script:accountMysqlError -eq 1142)
    function docker { $global:LASTEXITCODE = 1; return "AUTH failed: WRONGPASS $canary" }
    Assert-AccountRejected { Invoke-AccountDocker @('exec') 'test-only-input' }
    Assert-AccountCheck ($script:accountRedisError -ceq 'authentication')
    function Invoke-AccountDocker {
        param($Arguments, $InputText)
        $script:sentArguments = $Arguments; $script:sentInput = $InputText
        if ($Arguments[3] -eq 'curl') {
            return @('{"data":{"emailVerificationProof":"test-only-placeholder"}}','200')
        }
        return '1'
    }
    Invoke-AccountSql $context 'SELECT 1;' | Out-Null
    Assert-AccountCheck (($sentArguments -join ' ') -notmatch [regex]::Escape($canary))
    Assert-AccountCheck ($sentInput -eq ([Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($canary)) + "`nSELECT 1;"))
    $response = Invoke-AccountApi $context 'verify' @{ email = 'test@example.invalid'; code = '123456' }
    Assert-AccountCheck ($response.status -eq 200 -and $sentArguments[-1] -eq 'http://127.0.0.1:8080/api/auth/signup/email/verify')
    Assert-AccountCheck (($sentArguments -join ' ') -notmatch '123456' -and $sentInput -match '123456')
    $savedDirectory = $accountDirectory
    $accountDirectory = 'C:\outside'
    Assert-AccountRejected { Assert-AccountPath }
    $accountDirectory = $savedDirectory
    $script:signupContext = $context
    $script:signupLoginId = 'gw17' + ('1' * 16)
    $script:signupStateJson = @{ owner = ('1' * 32); loginId = $signupLoginId; email = 'test@example.invalid';
        password = ('x' * 32); databaseId = $database.Id; schema = 'svc_identity'; uuid = $null;
        signupAttempted = $false; created = $false } | ConvertTo-Json
    $script:signupBody = $null
    function Get-AccountContext { return $script:signupContext }
    function Get-Content { param($LiteralPath, [switch]$Raw) return $script:signupStateJson }
    function Set-Content { param($LiteralPath, $Encoding, [Parameter(ValueFromPipeline)]$Value) process { } }
    function Invoke-AccountApi {
        param($Context, $Endpoint, $Body)
        if ($Endpoint -eq 'caregiver') {
            $script:signupBody = $Body
            return @{ status = 201; body = @{ data = @{ loginId = $script:signupLoginId;
                uuid = '11111111-1111-1111-1111-111111111111' } } }
        }
        return @{ status = 200; body = @{ data = @{ emailVerificationProof = ('a' * 43) } } }
    }
    $env:GATEWAY17_SIGNUP_CODE = '123456'
    $signup = Invoke-G28Account 'Signup'
    Assert-AccountCheck ($signup.created -and $signup.status -eq 201)
    Assert-AccountCheck ($signupBody.nickname -cmatch '^[A-Za-z0-9가-힣]{2,10}$' -and
        $signupBody.loginId.Length -eq 20 -and $signupBody.nickname -cne $signupBody.loginId)
    Write-Output 'PASS: local DB boundary, ownership, SQL escaping, stdin-only secrets, API allowlist and path guards (no mail or account created)'
} finally {
    $env:RUNNER_NAME = $previousRunner
    $env:DEV_COMPOSE_DIR = $previousDirectory
    $env:GATEWAY17_SIGNUP_CODE = $previousSignupCode
    $global:LASTEXITCODE = if ($null -eq $previousNativeExit) { 0 } else { $previousNativeExit }
}
