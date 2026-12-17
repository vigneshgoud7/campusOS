$ErrorActionPreference = 'Stop'
$path = Join-Path (Split-Path $PSScriptRoot) '.env'
function New-LocalPassword {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return [Convert]::ToBase64String($bytes)
}
$existing = if (Test-Path -LiteralPath $path) { [IO.File]::ReadAllText($path) } else { '' }
$settings = 'POSTGRES_PASSWORD', 'CAMPUSOS_APP_PASSWORD', 'CAMPUSOS_SMOKE_PASSWORD', 'CAMPUSOS_MIGRATION_PASSWORD', 'CAMPUSOS_OIDC_SECRET', 'CAMPUSOS_MFA_PROBE_PASSWORD', 'CAMPUSOS_ADMIN_PASSWORD', 'CAMPUSOS_ADMIN_OTP' | Where-Object {
    $existing -notmatch "(?m)^$_="
} | ForEach-Object {
    "$_=$(New-LocalPassword)"
}
if ($settings) {
    if ($existing -and !$existing.EndsWith("`n")) { [IO.File]::AppendAllText($path, [Environment]::NewLine) }
    [IO.File]::AppendAllLines($path, [string[]]$settings)
    Write-Output 'Added missing credentials to the ignored .env file.'
}
