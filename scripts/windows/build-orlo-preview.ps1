param(
  [Parameter(Mandatory = $true)][string]$Out,
  [Parameter(Mandatory = $true)][string]$UboDir
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if ($env:ORLO_PREVIEW -ne '1') { throw 'Set ORLO_PREVIEW=1 before building the preview' }
$target = 'x86_64-pc-windows-msvc'
$stage = Join-Path ([System.IO.Path]::GetTempPath()) ('orlo-win-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
Push-Location $root
try {
  $engine = Join-Path $stage 'engine'
  $package = Join-Path $stage 'Volta'
  $runtime = Join-Path $package 'runtime'
  New-Item -ItemType Directory -Path $package | Out-Null
  & "$PSScriptRoot\fetch-engine.ps1" -Cpu x64 -Out $engine

  & cargo build --locked --release -p ardia-app-host --target $target
  if ($LASTEXITCODE -ne 0) { throw 'Windows GPUI app build failed' }
  $targetDirectory = if ($env:CARGO_TARGET_DIR) { $env:CARGO_TARGET_DIR } else { Join-Path $root 'target' }
  $dll = Join-Path $targetDirectory "$target\release\ardia_app_host.dll"
  $icon = Join-Path $stage 'Volta.ico'
  & python "$PSScriptRoot\orlo-icon.py" (Join-Path $root 'branding\orlo.png') $icon
  if ($LASTEXITCODE -ne 0) { throw 'Volta icon conversion failed' }

  $buildLine = Get-Content -LiteralPath 'version.env' | Where-Object { $_ -match '^ARDIA_BUILD=\d+$' } | Select-Object -First 1
  if (-not $buildLine) { throw 'version.env has no ARDIA_BUILD' }
  $build = [int]($buildLine -replace '^ARDIA_BUILD=', '')
  $version = & "$PSScriptRoot\project-version.ps1"
  & "$PSScriptRoot\assemble-gpui.ps1" -Engine $engine -AppDll $dll -Out $runtime -UboDir $UboDir -LauncherName 'Ardia.exe' -AppIcon $icon -Version $version -Build $build

  . "$PSScriptRoot\vc-runtime.ps1"
  Add-VcRuntime $runtime 'x64' ''
  . "$PSScriptRoot\pe-imports.ps1"
  $system = @(& "$PSScriptRoot\dependency-check.ps1" -App $runtime -ListSystem)
  if ($LASTEXITCODE -ne 0 -or $system.Count -eq 0) { throw 'Could not load the Windows system DLL list' }
  $missing = @(Find-UnmetDependencies $runtime $system)
  if ($missing.Count) { throw ('Missing runtime DLLs: ' + (($missing | Select-Object -ExpandProperty Name -Unique) -join ', ')) }
  foreach ($name in @('windows-update.pem', 'ardia-update-verify.exe', 'Ardia.test-build', 'chrome.exe')) {
    if (Test-Path -LiteralPath (Join-Path $runtime $name)) { throw "Unexpected runtime file: $name" }
  }
  $engineLauncher = Join-Path $runtime 'Ardia.exe'
  $image = Read-PeImage ([System.IO.File]::ReadAllBytes($engineLauncher))
  if ($image.Cpu -ne 'x64') { throw 'Engine launcher is not x64' }

  $csc = Join-Path $env:SystemRoot 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
  $orlo = Join-Path $package 'Volta.exe'
  & $csc /nologo /target:winexe /platform:x64 /optimize+ "/win32icon:$icon" "/out:$orlo" /reference:System.Windows.Forms.dll "$PSScriptRoot\OrloLauncher.cs"
  if ($LASTEXITCODE -ne 0) { throw 'Volta launcher compilation failed' }
  $image = Read-PeImage ([System.IO.File]::ReadAllBytes($orlo))
  if ($image.Cpu -ne 'x64' -or (Get-Item -LiteralPath $orlo).VersionInfo.ProductName -ne 'Volta') {
    throw 'Volta launcher metadata is wrong'
  }

  foreach ($name in @('LICENSE', 'LICENSE.Apache-2.0', 'NOTICE')) {
    Copy-Item -LiteralPath (Join-Path $root $name) -Destination $package
  }
  Copy-Item -LiteralPath (Join-Path $root 'docs\orlo-desktop-previews.md') -Destination $package
  @'
Volta for Windows x64 (portable preview)

Extract the whole ZIP, then open Volta.exe from the extracted Volta folder.
The preview is unsigned. It uses a separate local profile at %LOCALAPPDATA%\Orlo.
Do not start files in runtime directly. There is no installer or automatic update.
The Chromium engine and its legal notices are supplied by the pinned Ardia build.
'@ | Set-Content -LiteralPath (Join-Path $package 'README.txt') -Encoding utf8

  New-Item -ItemType Directory -Force -Path $Out | Out-Null
  $destination = (Resolve-Path -LiteralPath $Out).Path
  $zip = Join-Path $destination 'Volta-windows-x64.zip'
  & tar.exe -a -cf $zip -C $stage Volta
  if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $zip -PathType Leaf)) { throw 'ZIP packaging failed' }
  $hash = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash.ToLowerInvariant()
  "$hash  Volta-windows-x64.zip" | Set-Content -LiteralPath "$zip.sha256" -Encoding ascii
  "Source: $env:GITHUB_SERVER_URL/$env:GITHUB_REPOSITORY/tree/$env:GITHUB_SHA" | Set-Content -LiteralPath (Join-Path $destination 'source.txt') -Encoding utf8
} finally {
  Pop-Location
  Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction SilentlyContinue
}
