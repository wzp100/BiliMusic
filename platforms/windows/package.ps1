$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "../..")).Path
$publish = Join-Path $root "build/windows/publish"
$target = Join-Path $root "build/packages/windows"
$assets = Join-Path $publish "Assets"
$icons = Join-Path $root "build/design/windows"
foreach ($required in @("BiliMusic.exe", "bilimusic_core.dll", "Microsoft.UI.Xaml.dll")) {
    if (-not (Test-Path (Join-Path $publish $required))) { throw "Missing self-contained binary $required" }
}
New-Item -Force -ItemType Directory -Path $target, $assets | Out-Null
Copy-Item (Join-Path $PSScriptRoot "Package.appxmanifest") (Join-Path $publish "AppxManifest.xml")
foreach ($name in @("StoreLogo.png", "Large.png", "Small.png")) {
    Copy-Item (Join-Path $icons $name) (Join-Path $assets $name)
}
$tools = Join-Path ([Environment]::GetFolderPath('ProgramFilesX86')) "Windows Kits/10/bin"
$sdk = Get-ChildItem -Path $tools -Directory -Filter "10.*" |
    Where-Object { Test-Path (Join-Path $_.FullName "x64/makeappx.exe") } |
    Sort-Object { [Version]$_.Name } -Descending | Select-Object -First 1
if (-not $sdk) { throw "Windows SDK with MakeAppx.exe is required" }
$make = Join-Path $sdk.FullName "x64/makeappx.exe"
$product = Join-Path $target "BiliMusic-x64-unsigned.msix"
& $make pack /d $publish /p $product /o
if ($LASTEXITCODE -ne 0) { throw "MakeAppx failed with $LASTEXITCODE" }
