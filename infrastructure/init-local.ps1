$ErrorActionPreference = 'Stop'
$path = Join-Path (Split-Path $PSScriptRoot) '.env'
function New-LocalPassword {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return [Convert]::ToBase64String($bytes)
}
$existing = if (Test-Path -LiteralPath $path) { [IO.File]::ReadAllText($path) } else { '' }
$keys = Get-Content -LiteralPath (Join-Path (Split-Path $PSScriptRoot) '.env.example') | ForEach-Object {
    if ($_ -match '^([A-Z0-9_]+)=$') { $Matches[1] }
}
$settings = $keys | Where-Object {
    $existing -notmatch "(?m)^$_="
} | ForEach-Object {
    "$_=$(New-LocalPassword)"
}
if ($settings) {
    if ($existing -and !$existing.EndsWith("`n")) { [IO.File]::AppendAllText($path, [Environment]::NewLine) }
    [IO.File]::AppendAllLines($path, [string[]]$settings)
    Write-Output 'Added missing credentials to the ignored .env file.'
}
