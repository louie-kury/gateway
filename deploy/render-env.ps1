param(
    [Parameter(Mandatory = $true)][string]$BaseFile,
    [Parameter(Mandatory = $true)][string]$Output,
    [string]$KeysFile = '',
    [string]$OptionalKeysFile = '',
    [string]$AliasFile = '',
    [string]$VariableKeysFile = '',
    [string]$SecretsFile = '',
    [string]$SecretsDir = '',
    [switch]$AllowUnresolved
)

$ErrorActionPreference = 'Stop'

function Read-EnvMap([string]$Text) {
    $map = [ordered]@{}
    foreach ($raw in ($Text -split "`n")) {
        $line = $raw.TrimEnd("`r")
        $trim = $line.Trim()
        if ($trim.Length -eq 0 -or $trim.StartsWith('#')) { continue }
        $eq = $line.IndexOf('=')
        if ($eq -lt 1) { throw '환경 파일에 이름 없는 줄이 있습니다.' }
        $name = $line.Substring(0, $eq).Trim()
        $value = $line.Substring($eq + 1)
        if ($value.Length -ge 2) {
            $quote = $value.Substring(0, 1)
            if (($quote -eq '"' -or $quote -eq "'") -and $value.EndsWith($quote)) {
                $value = $value.Substring(1, $value.Length - 2)
            }
        }
        $map[$name] = $value
    }
    return $map
}

function Read-NameList([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path) -or -not (Test-Path -LiteralPath $Path)) { return @() }
    $names = @()
    foreach ($raw in [System.IO.File]::ReadAllLines($Path)) {
        $name = $raw.Trim()
        if ($name.Length -eq 0 -or $name.StartsWith('#')) { continue }
        $names += $name
    }
    return $names
}

if (-not (Test-Path -LiteralPath $BaseFile)) { throw "환경 파일이 없습니다: $BaseFile" }
$map = Read-EnvMap ([System.IO.File]::ReadAllText($BaseFile))

$secretPath = $SecretsFile
if ([string]::IsNullOrWhiteSpace($secretPath) -and -not [string]::IsNullOrWhiteSpace($SecretsDir)) {
    $secretPath = Join-Path $SecretsDir '.env'
}
$secretMap = [ordered]@{}
if (-not [string]::IsNullOrWhiteSpace($secretPath) -and (Test-Path -LiteralPath $secretPath)) {
    $secretMap = Read-EnvMap ([System.IO.File]::ReadAllText($secretPath))
}

foreach ($name in (Read-NameList $KeysFile)) {
    $fromEnv = [Environment]::GetEnvironmentVariable($name)
    if (-not [string]::IsNullOrEmpty($fromEnv)) {
        $map[$name] = $fromEnv
    } elseif ($secretMap.Contains($name) -and -not [string]::IsNullOrEmpty($secretMap[$name])) {
        $map[$name] = $secretMap[$name]
    }
}

$override = [Environment]::GetEnvironmentVariable('SERVICE_ENV_OVERRIDE')
if (-not [string]::IsNullOrWhiteSpace($override)) {
    foreach ($entry in (Read-EnvMap $override).GetEnumerator()) { $map[$entry.Key] = $entry.Value }
}

foreach ($name in (Read-NameList $VariableKeysFile)) {
    $fromVar = [Environment]::GetEnvironmentVariable("GH_VAR_$name")
    if (-not [string]::IsNullOrEmpty($fromVar)) { $map[$name] = $fromVar }
}

if (-not [string]::IsNullOrWhiteSpace($AliasFile) -and (Test-Path -LiteralPath $AliasFile)) {
    foreach ($raw in [System.IO.File]::ReadAllLines($AliasFile)) {
        $line = $raw.Trim()
        if ($line.Length -eq 0 -or $line.StartsWith('#')) { continue }
        $parts = $line.Split(' ', [System.StringSplitOptions]::RemoveEmptyEntries)
        if ($parts.Count -ne 2) { throw '별칭 파일은 대상 키와 원본 키만 적습니다.' }
        $current = ''
        if ($map.Contains($parts[0])) { $current = $map[$parts[0]] }
        if ([string]::IsNullOrEmpty($current) -or $current -eq ('${' + $parts[0] + '}')) {
            $source = [Environment]::GetEnvironmentVariable($parts[1])
            if ([string]::IsNullOrEmpty($source) -and $secretMap.Contains($parts[1])) { $source = $secretMap[$parts[1]] }
            if (-not [string]::IsNullOrEmpty($source)) { $map[$parts[0]] = $source }
        }
    }
}

$pattern = [regex]'\$\{([A-Za-z_][A-Za-z0-9_]*)\}'
for ($pass = 0; $pass -lt 8; $pass++) {
    $changed = $false
    foreach ($name in @($map.Keys)) {
        $updated = $pattern.Replace($map[$name], {
            param($match)
            $key = $match.Groups[1].Value
            if ($map.Contains($key) -and $map[$key] -notmatch '\$\{') { return $map[$key] }
            return $match.Value
        })
        if ($updated -ne $map[$name]) { $map[$name] = $updated; $changed = $true }
    }
    if (-not $changed) { break }
}

$optional = @{}
foreach ($name in (Read-NameList $OptionalKeysFile)) { $optional[$name] = $true }
$missing = @()
foreach ($name in @($map.Keys)) {
    if ($map[$name] -match '\$\{[A-Za-z_][A-Za-z0-9_]*\}') {
        $token = [regex]::Match($map[$name], '\$\{([A-Za-z_][A-Za-z0-9_]*)\}').Groups[1].Value
        if ($optional.Contains($token) -or $optional.Contains($name)) {
            $map[$name] = $pattern.Replace($map[$name], { param($match) '' })
        } elseif (-not $AllowUnresolved) {
            $missing += $token
        }
    }
}
if ($missing.Count -gt 0) {
    throw ('환경 값이 비어 있습니다: ' + (($missing | Select-Object -Unique) -join ', '))
}

$parent = Split-Path -Parent $Output
if (-not [string]::IsNullOrWhiteSpace($parent)) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
$lines = foreach ($entry in $map.GetEnumerator()) { $entry.Key + '=' + $entry.Value }
$utf8 = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllLines($Output, $lines, $utf8)
