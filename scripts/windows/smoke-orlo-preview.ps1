param([Parameter(Mandatory = $true)][string]$Archive)

$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted') {
  throw 'Run this preview launch smoke test only on an ephemeral GitHub-hosted runner'
}
$stage = Join-Path $env:RUNNER_TEMP ('orlo-smoke-' + [guid]::NewGuid().ToString('N'))
$profile = Join-Path ([Environment]::GetFolderPath([Environment+SpecialFolder]::LocalApplicationData)) 'Orlo'
if (Test-Path -LiteralPath $profile) { throw 'The preview profile unexpectedly exists' }
New-Item -ItemType Directory -Path $stage | Out-Null
& tar.exe -xf $Archive -C $stage
if ($LASTEXITCODE -ne 0) { throw 'The preview ZIP could not be extracted' }
$runtime = Join-Path $stage 'Volta\runtime\Ardia.exe'
$chromium = Join-Path $profile 'Chromium\Local State'
try {
  $launcher = Start-Process -FilePath (Join-Path $stage 'Volta\Volta.exe') -PassThru
  if (-not $launcher.WaitForExit(20000) -or $launcher.ExitCode -ne 0) {
    throw 'The Volta launcher did not start its runtime successfully'
  }
  $deadline = (Get-Date).AddSeconds(90)
  do {
    $running = @(Get-Process -Name 'Ardia' -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $runtime })
    if ($running.Count -gt 0 -and (Test-Path -LiteralPath $chromium -PathType Leaf)) {
      Write-Host 'The preview runtime opened the isolated Volta Chromium profile'
      return
    }
    Start-Sleep -Seconds 1
  } while ((Get-Date) -lt $deadline)
  throw 'The preview runtime did not open its isolated Chromium profile'
} finally {
  Get-Process -Name 'Ardia' -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $runtime } | Stop-Process -Force -ErrorAction SilentlyContinue
}
