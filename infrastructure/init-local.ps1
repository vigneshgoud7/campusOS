$ErrorActionPreference = 'Stop'
$path = Join-Path (Split-Path $PSScriptRoot) '.env'
if (Test-Path -LiteralPath $path) {
    Write-Output 'Keeping the existing .env file.'
    return
}
function New-LocalPassword {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return [Convert]::ToBase64String($bytes)
}
$settings = 'POSTGRES_PASSWORD', 'CAMPUSOS_APP_PASSWORD', 'CAMPUSOS_SMOKE_PASSWORD' | ForEach-Object {
    "$_=$(New-LocalPassword)"
}
[IO.File]::WriteAllLines($path, [string[]]$settings)
Write-Output 'Created local development credentials in the ignored .env file.'
