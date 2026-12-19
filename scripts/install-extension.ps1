#requires -Version 5.1
<#
.SYNOPSIS
  Install the cortico-world-mindustry World extension into a Coopanion installation.

.DESCRIPTION
  Copies extension/ to <ExtensionsDir>/local/cortico-world-mindustry, adds the
  "cortico-world-mindustry": "file:local/cortico-world-mindustry" dependency to
  <ExtensionsDir>/package.json, and creates the node_modules junction.

  This script does NOT edit Coopanion's config.json and does NOT restart Coopanion.
  After it finishes: restart Coopanion, then enable "Mindustry (bridge)" in the Worlds page.

.PARAMETER ExtensionsDir
  The Coopanion extensions directory. Usually:
  <Coopanion install dir>\data\extensions

.PARAMETER SourceDir
  The extension folder. Defaults to ../extension next to this script.

.PARAMETER Force
  Replace an existing local/cortico-world-mindustry folder.

.EXAMPLE
  .\install-extension.ps1 -ExtensionsDir "C:\Program Files (x86)\Coopanion\data\extensions"
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$ExtensionsDir,
    [string]$SourceDir = "",
    [switch]$Force
)

$ErrorActionPreference = 'Stop'

if (-not $SourceDir) {
    $repoRoot = Split-Path -Parent $PSScriptRoot
    $SourceDir = Join-Path $repoRoot 'extension'
}
if (-not (Test-Path -LiteralPath $ExtensionsDir -PathType Container)) {
    throw "ExtensionsDir not found: $ExtensionsDir"
}
if (-not (Test-Path -LiteralPath (Join-Path $ExtensionsDir 'package.json') -PathType Leaf)) {
    throw "Not a Coopanion extensions directory (no package.json): $ExtensionsDir"
}
if (-not (Test-Path -LiteralPath (Join-Path $SourceDir 'package.json') -PathType Leaf)) {
    throw "Extension source not found: $SourceDir"
}
$ExtensionsDir = (Resolve-Path -LiteralPath $ExtensionsDir).Path
$SourceDir = (Resolve-Path -LiteralPath $SourceDir).Path

$localDir = Join-Path $ExtensionsDir 'local'
$dest = Join-Path $localDir 'cortico-world-mindustry'
if (Test-Path -LiteralPath $dest) {
    if (-not $Force) {
        throw "Destination already exists: $dest`nRe-run with -Force to replace it."
    }
    $resolvedDest = (Resolve-Path -LiteralPath $dest).Path
    if (-not $resolvedDest.StartsWith($localDir, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to remove a path outside $localDir : $resolvedDest"
    }
    Remove-Item -LiteralPath $resolvedDest -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $dest | Out-Null
Get-ChildItem -LiteralPath $SourceDir -Force | Where-Object { $_.Name -ne 'node_modules' } | ForEach-Object {
    Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $dest $_.Name) -Recurse -Force
}

# Register the dependency without touching the rest of package.json.
$pkgPath = Join-Path $ExtensionsDir 'package.json'
$pkg = [System.IO.File]::ReadAllText($pkgPath) | ConvertFrom-Json
if (-not $pkg.PSObject.Properties['dependencies'] -or $null -eq $pkg.dependencies) {
    $pkg | Add-Member -NotePropertyName 'dependencies' -NotePropertyValue ([pscustomobject]@{}) -Force
}
$pkg.dependencies | Add-Member -NotePropertyName 'cortico-world-mindustry' -NotePropertyValue 'file:local/cortico-world-mindustry' -Force
$json = $pkg | ConvertTo-Json -Depth 30
[System.IO.File]::WriteAllText($pkgPath, $json, (New-Object System.Text.UTF8Encoding($false)))

# node_modules/cortico-world-mindustry -> local/cortico-world-mindustry
$nodeModules = Join-Path $ExtensionsDir 'node_modules'
if (-not (Test-Path -LiteralPath $nodeModules)) {
    New-Item -ItemType Directory -Force -Path $nodeModules | Out-Null
}
$link = Join-Path $nodeModules 'cortico-world-mindustry'
if (Test-Path -LiteralPath $link) {
    $item = Get-Item -LiteralPath $link -Force
    if (-not $item.LinkType) {
        throw "Refusing to replace a real directory: $link`nRemove it yourself if it is an old copy."
    }
    Remove-Item -LiteralPath $link -Force
}
New-Item -ItemType Junction -Path $link -Target $dest | Out-Null

Write-Host "Installed extension to: $dest"
Write-Host "Registered dependency in: $pkgPath"
Write-Host "Linked: $link"
Write-Host ""
Write-Host "Next steps:"
Write-Host "  1. Restart Coopanion."
Write-Host "  2. Open the Worlds page and enable 'Mindustry (bridge)' (worlds.mindustry.enabled = true)."
Write-Host "  3. Restart Mindustry after installing mindustry-bridge.jar, then check md_diag."
