[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Directory,
    [Parameter(Mandatory)][ValidateSet('x86_64', 'aarch64')][string]$Architecture
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$toolArch = if ($Architecture -eq 'aarch64') { 'arm64' } else { 'x64' }
$packages = @(Get-ChildItem -LiteralPath $Directory -Filter '*.msix' -File)
$sideload = @($packages | Where-Object { $_.Name -notlike "*-store.msix" })
if ($sideload.Count -ne 1) {
    throw "Expected one $toolArch sideload MSIX package; found $($sideload.Count)."
}
$candidates = @(Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\10.*\$toolArch\makeappx.exe" `
    -ErrorAction SilentlyContinue)
if ($candidates.Count -eq 0 -and $toolArch -ne "x64") {
    $candidates = @(Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\10.*\x64\makeappx.exe" `
        -ErrorAction SilentlyContinue)
}
$makeappx = $candidates |
    Sort-Object { [version]$_.Directory.Parent.Name } |
    Select-Object -Last 1
if ($null -eq $makeappx) {
    throw "makeappx.exe was not found for $toolArch or x64."
}
foreach ($package in $packages) {
    $flavor = if ($package.Name -like "*-store.msix") { "store" } else { "sideload" }
    $target = Join-Path $env:RUNNER_TEMP "keyguard-msix-$flavor"
    & $makeappx.FullName unpack /o /p $package.FullName /d $target
    if ($LASTEXITCODE -ne 0) {
        throw "makeappx unpack exited $LASTEXITCODE."
    }
    python "$PSScriptRoot/verify_native_bundle.py" desktop $target --platform windows --arch $Architecture --msix-flavor $flavor
    if ($LASTEXITCODE -ne 0) {
        throw "Verification failed for the $flavor MSIX."
    }
}
