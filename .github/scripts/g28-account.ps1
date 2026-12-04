param([ValidateSet('Inspect', 'SendCode', 'Signup', 'Cleanup')][string]$Operation = 'Inspect')

$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\g28-https.ps1"
$accountDirectory = 'C:\Users\G28\AppData\Local\Temp\gateway-auth17-account'
$accountFile = Join-Path $accountDirectory 'account.json'
$mysqlPasswordRead = 'IFS= read -r ACCOUNT_PASSWORD64; MYSQL_PWD=$(printf %s $ACCOUNT_PASSWORD64 | base64 --decode --ignore-garbage) || exit 1; export MYSQL_PWD'

function New-AccountSqlInput {
    param([string]$Password, [string]$Sql)
    return [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Password)) + "`n" + $Sql
}

function Invoke-AccountDocker {
    param([string[]]$Arguments, [string]$InputText)
    $script:accountRedisError = $null
    $previousEncoding = $OutputEncoding
    $previousErrorAction = $ErrorActionPreference
    try {
        $OutputEncoding = New-Object Text.UTF8Encoding($false)
        $ErrorActionPreference = 'Continue'
        $output = @($InputText | & docker @Arguments 2>&1)
        $script:accountNativeExit = $LASTEXITCODE
        foreach ($line in $output) {
            if ([string]$line -match '^ERROR\s+(\d{4})\s') { $script:accountMysqlError = [int]$Matches[1] }
            if ([string]$line -match '(?i)NOAUTH|WRONGPASS|AUTH failed') { $script:accountRedisError = 'authentication' }
            elseif ([string]$line -match '(?i)Could not connect to Redis|Connection refused') { $script:accountRedisError = 'connection' }
            elseif ([string]$line -match '(?i)not found|executable file') { $script:accountRedisError = 'tool-unavailable' }
        }
        if ($LASTEXITCODE -ne 0) { throw 'Docker 요청 실패' }
        return $output
    } catch { throw '보호된 내부 요청이 실패했습니다. 원문은 출력하지 않습니다.' }
    finally { $OutputEncoding = $previousEncoding; $ErrorActionPreference = $previousErrorAction }
}

function Get-AccountContext {
    $script:accountStage = 'context-auth'
    if ($env:RUNNER_NAME -ne 'G28' -or $env:DEV_COMPOSE_DIR -ne 'C:\Users\G28\Desktop\docker-compose') {
        throw '승인된 G28 실행기와 경로가 아닙니다.'
    }
    Assert-HttpsAuthDisabled
    $ids = @(Invoke-HttpsDocker @('compose', '-f', "$env:DEV_COMPOSE_DIR\docker-compose.yml", 'ps', '--all', '--quiet'))
    $containers = @($ids | ForEach-Object { Read-HttpsContainer $_ })
    $auth = @($containers | Where-Object { $_.Config.Labels.'com.docker.compose.service' -eq 'auth-service' })
    if ($auth.Count -ne 1) { throw 'Auth 하나를 식별해야 합니다.' }
    $values = @{}
    foreach ($entry in $auth[0].Config.Env) { $pair = $entry.Split('=', 2); if ($pair.Count -eq 2) { $values[$pair[0]] = $pair[1] } }
    foreach ($property in @('URL', 'USERNAME', 'PASSWORD')) {
        if ($values.ContainsKey("SPRING_DATASOURCE_$property")) {
            $values["MYSQL_$property"] = $values["SPRING_DATASOURCE_$property"]
        }
    }
    $script:accountStage = 'context-database-url'
    $uri = $null
    if (-not [uri]::TryCreate(($values.MYSQL_URL -replace '^jdbc:', ''), [UriKind]::Absolute, [ref]$uri)) {
        throw 'Auth DB 주소를 해석할 수 없습니다.'
    }
    $schema = $uri.AbsolutePath.TrimStart('/')
    if ($uri.Scheme -ne 'mysql' -or $schema -notmatch '^[A-Za-z0-9_]+$' -or $uri.UserInfo) {
        throw '승인된 형식의 MySQL 주소가 아닙니다.'
    }
    $script:accountStage = 'context-local-database'
    $database = @($containers | Where-Object {
        $_.State.Running -and $_.Config.Image -match '(^|/)(mysql|mariadb)(:|@)' -and
        $uri.Host -in $_.NetworkSettings.Networks.$networkName.Aliases
    })
    $script:accountDatabaseBoundary = [ordered]@{ host = $uri.DnsSafeHost; port = $uri.Port;
        localAliasMatches = $database.Count; mysqlImages = @($containers.Config.Image | Where-Object { $_ -match 'mysql|mariadb' });
        usernameShapeValid = [bool]($values.MYSQL_USERNAME -match '^[A-Za-z0-9_]+$');
        passwordConfigured = -not [string]::IsNullOrEmpty($values.MYSQL_PASSWORD);
        passwordLineSafe = [bool]($values.MYSQL_PASSWORD -notmatch '[\r\n]') }
    if ($database.Count -eq 0) { $database = @(Get-HostAccountDatabase $uri) }
    if ($database.Count -ne 1 -or $uri.Port -notin @(-1, 3306) -or
        $values.MYSQL_USERNAME -notmatch '^[A-Za-z0-9_]+$' -or [string]::IsNullOrEmpty($values.MYSQL_PASSWORD) -or
        $values.MYSQL_PASSWORD -match '[\r\n]') { throw 'G28 Compose의 DB로 확인되지 않아 쓰지 않습니다.' }
    return [pscustomobject]@{ auth = $auth[0]; database = $database[0]; schema = $schema; values = $values;
        sqlHost = $uri.DnsSafeHost; sqlPort = 3306 }
}

function Get-HostAccountDatabase {
    param([uri]$Uri)
    if ($Uri.Host -ne '192.168.10.137' -or $Uri.Port -ne 3306 -or
        @(Get-NetIPAddress -IPAddress $Uri.Host -ErrorAction Stop).Count -eq 0) {
        throw 'G28 자체 DB 주소로 확인되지 않습니다.'
    }
    $publishedIds = @(Invoke-HttpsDocker @('ps', '--quiet', '--filter', 'publish=3306'))
    $hostContainers = @($publishedIds | ForEach-Object { Read-HttpsContainer $_ })
    $script:accountDatabaseBoundary.hostPublishedImages = @($hostContainers.Config.Image)
    $published = @($hostContainers | Where-Object {
        $_.State.Running -and $_.Config.Image -match '(^|/)(mysql(-server)?|mariadb)(:|@)' -and
        @($_.NetworkSettings.Ports.'3306/tcp' | Where-Object {
            $_.HostPort -eq '3306' -and $_.HostIp -in @('0.0.0.0','::',$Uri.Host)
        }).Count -ge 1
    })
    $script:accountDatabaseBoundary.publishedMysqlImages = @($published.Config.Image)
    if ($published.Count -gt 1) { throw 'G28 게시 DB를 하나로 식별할 수 없습니다.' }
    if ($published.Count -eq 1) { return $published[0] }
    $owners = @(Get-NetTCPConnection -State Listen -LocalPort 3306 -ErrorAction Stop |
        Where-Object { $_.LocalAddress -in @($Uri.Host, '0.0.0.0', '::') } |
        Select-Object -ExpandProperty OwningProcess -Unique)
    if ($owners.Count -ne 1) { throw 'G28 DB 수신 프로세스를 하나로 확인하지 못했습니다.' }
    $process = Get-Process -Id $owners[0] -ErrorAction Stop
    $script:accountDatabaseBoundary.processName = $process.ProcessName
    $script:accountDatabaseBoundary.executablePathAvailable = [bool]$process.Path
    if ($process.ProcessName -ne 'mysqld' -or -not $process.Path -or
        [IO.Path]::GetFullPath($process.Path) -notlike 'C:\Program Files\MySQL\*\bin\mysqld.exe') {
        throw '포트 전달이 아닌 G28 MySQL 프로세스로 확인되지 않습니다.'
    }
    $client = Join-Path ([IO.Path]::GetDirectoryName($process.Path)) 'mysql.exe'
    if (-not (Test-Path -LiteralPath $client) -or
        ((Get-Item -LiteralPath $client).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw '같은 MySQL 설치의 실제 클라이언트를 확인하지 못했습니다.'
    }
    $hash = [Security.Cryptography.SHA256]::Create()
    try { $id = ([BitConverter]::ToString($hash.ComputeHash([Text.Encoding]::UTF8.GetBytes($process.Path + ':3306')))).Replace('-','').ToLowerInvariant() }
    finally { $hash.Dispose() }
    return [pscustomobject]@{ Id = $id; provider = 'windows-mysql'; client = $client; host = $Uri.Host }
}

function New-AccountMysqlProcess {
    param($Context)
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = $Context.database.client
    $start.Arguments = '--no-defaults --no-login-paths --protocol=TCP --host=' + $Context.database.host +
        ' --port=3306 --batch --skip-column-names --default-character-set=utf8mb4 --user=' +
        $Context.values.MYSQL_USERNAME + ' ' + $Context.schema
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.EnvironmentVariables.Clear()
    foreach ($name in @('SystemRoot', 'WINDIR', 'TEMP', 'TMP')) {
        if ([Environment]::GetEnvironmentVariable($name)) {
            $start.EnvironmentVariables[$name] = [Environment]::GetEnvironmentVariable($name)
        }
    }
    $start.EnvironmentVariables['MYSQL_PWD'] = $Context.values.MYSQL_PASSWORD
    return $start
}

function Invoke-AccountSql {
    param($Context, [string]$Sql)
    if ($Context.database.provider -eq 'windows-mysql') {
        $process = New-Object Diagnostics.Process
        $process.StartInfo = New-AccountMysqlProcess $Context
        try {
            $process.Start() | Out-Null
            $stdout = $process.StandardOutput.ReadToEndAsync()
            $stderr = $process.StandardError.ReadToEndAsync()
            $process.StandardInput.WriteLine($Sql)
            $process.StandardInput.Close()
            if (-not $process.WaitForExit(10000)) { $process.Kill(); throw 'DB 요청 시간 초과' }
            $text = $stdout.GetAwaiter().GetResult()
            $errorText = $stderr.GetAwaiter().GetResult()
            $script:accountNativeExit = $process.ExitCode
            if ($errorText -match '(?m)^ERROR\s+(\d{4})\s') { $script:accountMysqlError = [int]$Matches[1] }
            if ($process.ExitCode -ne 0) { throw 'G28 DB 요청 실패' }
            return @($text -split '\r?\n' | Where-Object { $_ -ne '' })
        } catch { throw '보호된 G28 DB 요청이 실패했습니다. 원문은 출력하지 않습니다.' }
        finally { $process.Dispose() }
    }
    $arguments = @('exec', '-i', $Context.database.Id, 'sh', '-c',
        ($mysqlPasswordRead + '; exec mysql --no-defaults --no-login-paths --protocol=TCP --host="$3" --port="$4" --batch --skip-column-names --default-character-set=utf8mb4 --user="$1" "$2"'),
        '--', $Context.values.MYSQL_USERNAME, $Context.schema, $Context.sqlHost, [string]$Context.sqlPort)
    return Invoke-AccountDocker $arguments (New-AccountSqlInput $Context.values.MYSQL_PASSWORD $Sql)
}

function Invoke-AccountApi {
    param($Context, [ValidateSet('code', 'verify', 'caregiver', 'proof/revoke')][string]$Endpoint, $Body)
    $path = if ($Endpoint -eq 'caregiver') { '/api/auth/signup/caregiver' } else { "/api/auth/signup/email/$Endpoint" }
    $raw = @(Invoke-AccountDocker @('exec', '-i', $Context.auth.Id, 'curl', '--silent', '--show-error',
        '--max-time', '10', '--noproxy', '*', '--header', 'Content-Type: application/json',
        '--header', 'X-Client-IP: 127.0.0.1', '--data-binary', '@-',
        '--write-out', '\n%{http_code}', "http://127.0.0.1:8080$path") ($Body | ConvertTo-Json -Compress))
    if ($raw.Count -lt 2 -or $raw[-1] -notmatch '^\d{3}$') { throw 'Auth 응답 형식을 확인할 수 없습니다.' }
    try { $bodyJson = ($raw[0..($raw.Count - 2)] -join "`n") | ConvertFrom-Json }
    catch { throw 'Auth 응답을 해석할 수 없습니다.' }
    if ([int]$raw[-1] -ge 400) { $script:accountFailedHttpStatus = [int]$raw[-1] }
    return [pscustomobject]@{ status = [int]$raw[-1]; body = $bodyJson }
}

function Assert-AccountPath {
    if ([IO.Path]::GetFullPath($accountDirectory) -ne 'C:\Users\G28\AppData\Local\Temp\gateway-auth17-account') {
        throw '승인된 계정 임시 경로가 아닙니다.'
    }
    $path = $accountDirectory
    while ($path) {
        if ((Test-Path -LiteralPath $path) -and
            ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw '계정 임시 경로의 링크를 허용하지 않습니다.'
        }
        $path = [IO.Path]::GetDirectoryName($path)
    }
    if ((Test-Path -LiteralPath $accountFile) -and
        ((Get-Item -LiteralPath $accountFile -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw '계정 파일의 링크를 허용하지 않습니다.'
    }
}

function Assert-AccountState {
    param($State, $Context)
    if ($State.owner -notmatch '^[a-f0-9]{32}$' -or $State.loginId -cne ('gw17' + $State.owner.Substring(0, 16)) -or
        $State.databaseId -ne $Context.database.Id -or $State.schema -ne $Context.schema -or
        $State.password.Length -lt 15 -or $State.password.Length -gt 64 -or
        $State.email -notmatch '^[A-Za-z0-9.!#$%&''*+/=?^_`{|}~-]+@[A-Za-z0-9.-]+$' -or
        ($State.uuid -and $State.uuid -notmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') -or
        ($State.created -and -not $State.uuid)) { throw '테스트 계정 소유 기록이 올바르지 않습니다.' }
}

function Get-AccountWhere {
    param($State)
    $emailHex = ([BitConverter]::ToString([Text.Encoding]::UTF8.GetBytes($State.email))).Replace('-', '')
    $where = "lc.login_id='$($State.loginId)' AND a.email=CONVERT(0x$emailHex USING utf8mb4)"
    if ($State.uuid) { $where += " AND a.uuid='$($State.uuid)'" }
    return $where
}

function Invoke-G28Account {
    param([string]$ActionName)
    Assert-AccountPath
    $context = Get-AccountContext
    $script:accountStage = 'database-cleanup-permissions'
    $connection = @(Invoke-AccountSql $context ('START TRANSACTION; DELETE FROM user_profile WHERE 1=0; ' +
        'DELETE FROM login_credential WHERE 1=0; DELETE FROM account WHERE 1=0; ROLLBACK; SELECT 1;'))
    if ($connection.Count -ne 1 -or $connection[0] -ne '1') { throw 'G28 DB 접속을 확인하지 못했습니다.' }
    if ($ActionName -eq 'Inspect') {
        return [pscustomobject]@{ operation = 'Inspect'; localDatabaseConfirmed = $true;
            nativeDatabase = [bool]($context.database.provider -eq 'windows-mysql');
            mailConfigured = [bool]($context.values.BREVO_API_KEY -and $context.values.BREVO_SENDER_EMAIL -and
                $context.values.VERIFICATION_CODE_HMAC_KEY) }
    }
    $state = $null
    if (Test-Path -LiteralPath $accountFile) {
        try { $state = Get-Content -LiteralPath $accountFile -Raw | ConvertFrom-Json }
        catch { throw '테스트 계정 소유 기록을 읽을 수 없습니다.' }
        Assert-AccountState $state $context
    }
    if ($ActionName -eq 'Cleanup') {
        if (-not $state) {
            if (Test-Path -LiteralPath $accountDirectory) { throw '소유 기록이 없어 자동 삭제하지 않습니다.' }
            return [pscustomobject]@{ operation = 'Cleanup'; alreadyAbsent = $true }
        }
        if ($state.signupAttempted) {
            $where = Get-AccountWhere $state
            $count = @(Invoke-AccountSql $context "SELECT COUNT(*) FROM account a JOIN login_credential lc ON lc.account_id=a.id WHERE $where;")
            if ($count.Count -ne 1 -or $count[0] -notin @('0', '1')) { throw '계정 소유 대상을 하나로 확인하지 못했습니다.' }
            if ($count[0] -eq '1') {
                $sql = "START TRANSACTION; SET @owned=(SELECT a.id FROM account a JOIN login_credential lc ON lc.account_id=a.id WHERE $where FOR UPDATE); " +
                    'DELETE FROM user_profile WHERE account_id=@owned; DELETE FROM login_credential WHERE account_id=@owned; ' +
                    'DELETE FROM account WHERE id=@owned; SELECT ROW_COUNT(); COMMIT;'
                $deleted = @(Invoke-AccountSql $context $sql)
                if ($deleted.Count -ne 1 -or $deleted[0] -ne '1') { throw '테스트 계정 삭제를 확인하지 못했습니다.' }
            }
        }
        if (@(Get-ChildItem -LiteralPath $accountDirectory -Force | Where-Object { $_.Name -ne 'account.json' }).Count) {
            throw '알 수 없는 파일이 있어 보존합니다.'
        }
        Remove-Item -LiteralPath $accountFile -Force -ErrorAction Stop
        [IO.Directory]::Delete($accountDirectory, $false)
        return [pscustomobject]@{ operation = 'Cleanup'; removed = $true }
    }
    if ($ActionName -eq 'SendCode') {
        if (-not $state) {
            if (Test-Path -LiteralPath $accountDirectory) { throw '소유하지 않은 기존 디렉터리를 사용하지 않습니다.' }
            $email = $env:GATEWAY17_SIGNUP_EMAIL.Trim().ToLowerInvariant()
            if ($email -notmatch '^[A-Za-z0-9.!#$%&''*+/=?^_`{|}~-]+@[A-Za-z0-9.-]+$') { throw '가입 이메일 Secret이 필요합니다.' }
            New-Item -ItemType Directory -Path $accountDirectory -ErrorAction Stop | Out-Null
            $acl = New-Object Security.AccessControl.DirectorySecurity
            $acl.SetAccessRuleProtection($true, $false)
            foreach ($sid in @([Security.Principal.WindowsIdentity]::GetCurrent().User,
                (New-Object Security.Principal.SecurityIdentifier('S-1-5-18')))) {
                $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule(
                    $sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
            }
            Set-Acl -LiteralPath $accountDirectory -AclObject $acl -ErrorAction Stop
            $owner = [guid]::NewGuid().ToString('N')
            $random = New-Object byte[] 32
            $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
            try { $rng.GetBytes($random) } finally { $rng.Dispose() }
            $state = [pscustomobject]@{ owner = $owner; loginId = ('gw17' + $owner.Substring(0,16));
                email = $email; password = [Convert]::ToBase64String($random); databaseId = $context.database.Id;
                schema = $context.schema; uuid = $null; signupAttempted = $false; created = $false }
            Assert-AccountState $state $context
            $state | ConvertTo-Json | Set-Content -LiteralPath $accountFile -Encoding UTF8
        }
        if ($state.signupAttempted -or $state.created) { throw '가입을 시도한 계정에는 인증메일을 재발송하지 않습니다.' }
        $response = Invoke-AccountApi $context 'code' @{ email = $state.email }
        if ($response.status -ne 202) { throw "인증메일 발송 실패: HTTP $($response.status)" }
        return [pscustomobject]@{ operation = 'SendCode'; status = 202; emailSent = $true; expiresSeconds = 300 }
    }
    if (-not $state -or $state.signupAttempted -or $state.created) { throw '안전하게 이어갈 가입 기록이 없습니다.' }
    $code = $env:GATEWAY17_SIGNUP_CODE.Trim()
    if ($code -notmatch '^\d{6}$') { throw '6자리 인증번호 Secret이 필요합니다.' }
    $verification = Invoke-AccountApi $context 'verify' @{ email = $state.email; code = $code }
    if ($verification.status -ne 200) { throw "이메일 인증 실패: HTTP $($verification.status)" }
    $proof = $verification.body.data.emailVerificationProof
    if ($proof -notmatch '^[A-Za-z0-9_-]{43}$') { throw '가입 증명 형식을 확인할 수 없습니다.' }
    $state.signupAttempted = $true
    $state | ConvertTo-Json | Set-Content -LiteralPath $accountFile -Encoding UTF8
    try {
        $response = Invoke-AccountApi $context 'caregiver' @{ loginId = $state.loginId; name = 'GatewayTest';
            nickname = $state.loginId.Substring(0, 10); password = $state.password; phoneNumber = '01000000000'; gender = 'UNKNOWN';
            birthDate = '1990-01-01'; address = 'Gateway authentication verification'; termsAgreed = $true;
            email = $state.email; emailVerificationProof = $proof }
        if ($response.status -ne 201 -or $response.body.data.uuid -notmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$' -or
            $response.body.data.loginId -cne $state.loginId) { throw '가입 결과를 소유 기록과 대조할 수 없습니다.' }
        $state.uuid = $response.body.data.uuid
        $state.created = $true
        $state | ConvertTo-Json | Set-Content -LiteralPath $accountFile -Encoding UTF8
    } finally { Invoke-AccountApi $context 'proof/revoke' @{ emailVerificationProof = $proof } | Out-Null }
    return [pscustomobject]@{ operation = 'Signup'; status = 201; created = $true; credentialsPrinted = $false }
}

if ($MyInvocation.InvocationName -ne '.') {
    try { Invoke-G28Account $Operation | ConvertTo-Json }
    catch {
        [pscustomobject]@{ operation = $Operation; succeeded = $false; httpStatus = $script:accountFailedHttpStatus;
            stage = $script:accountStage; sourceLine = $_.InvocationInfo.ScriptLineNumber;
            nativeExit = $script:accountNativeExit; mysqlError = $script:accountMysqlError;
            databaseBoundary = $script:accountDatabaseBoundary } | ConvertTo-Json -Depth 4
        Write-Error 'G28 계정 작업이 실패했습니다. 비밀값 보호를 위해 원문은 출력하지 않습니다.'
        exit 1
    }
}
