# Local demo only. Both factors are generated on this development machine.
param([ValidateSet('local-admin', 'campus-admin')][string]$User = 'local-admin')
$prefix = if ($User -eq 'campus-admin') { 'CAMPUSOS_DEMO_CAMPUS_ADMIN_OTP=' } else { 'CAMPUSOS_ADMIN_OTP=' }
$settings = Get-Content -LiteralPath (Join-Path (Split-Path $PSScriptRoot) '.env')
$entry = $settings | Where-Object { $_.StartsWith($prefix) }
if (!$entry) { throw 'Run init-local.ps1 first.' }
$key = [Text.Encoding]::UTF8.GetBytes($entry.Substring($prefix.Length))
$counter = [long][Math]::Floor([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() / 30)
$bytes = [BitConverter]::GetBytes([Net.IPAddress]::HostToNetworkOrder($counter))
$mac = [Security.Cryptography.HMACSHA1]::new($key)
try { $hash = $mac.ComputeHash($bytes) } finally { $mac.Dispose() }
$offset = $hash[19] -band 15
$number = [Net.IPAddress]::NetworkToHostOrder([BitConverter]::ToInt32($hash, $offset)) -band 0x7fffffff
($number % 1000000).ToString('D6')
