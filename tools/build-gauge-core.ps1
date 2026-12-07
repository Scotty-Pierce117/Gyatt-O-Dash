# Regenerates the bundled gauge engine
#
#   .\tools\build-gauge-core.ps1
#
# The output (`app/src/main/assets/gauge-core.js`) is committed so the APK builds
# without Node or a LibreTune checkout. Re-run this whenever the engine moves,
# and commit the result — `tools/verify-host.mjs` then runs in CI against the
# artifact that actually ships.
param(
    [string]$GaugeCore = "..\LibreTune\source_code\packages\gauge-core",
    [string]$Esbuild = "..\LibreTune\source_code\crates\libretune-app\node_modules\.bin\esbuild.cmd",
    [string]$Out = "app\src\main\assets\gauge-core.js"
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path "$GaugeCore\src\index.ts")) {
    throw "gauge-core not found at $GaugeCore (pass -GaugeCore <path>)"
}
if (-not (Test-Path $Esbuild)) {
    throw "esbuild not found at $Esbuild (pass -Esbuild <path>)"
}

New-Item -ItemType Directory -Force -Path (Split-Path $Out) | Out-Null

& $Esbuild "$GaugeCore\src\index.ts" `
    --bundle `
    --format=iife `
    --global-name=GaugeCore `
    --target=chrome100 `
    --minify `
    --outfile="$Out"

if ($LASTEXITCODE -ne 0) { throw "esbuild failed" }

Write-Output ("wrote {0} ({1:N0} bytes)" -f $Out, (Get-Item $Out).Length)
Write-Output "next: node tools/verify-host.mjs"
