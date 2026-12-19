#requires -Version 5.1
<#
.SYNOPSIS
  Build the Mindustry Bridge mod jar without Gradle.

.DESCRIPTION
  Compiles mod/src with javac against a Mindustry jar, stages mod.hjson and LICENSE,
  and writes mod/dist/mindustry-bridge.jar.

  The mod targets Java 17 bytecode. Use a JDK 17 or newer. The Mindustry jar is supplied
  by the caller because it is not part of this repository.

.PARAMETER MindustryJar
  Path to the Mindustry jar to compile against (for example Mindustry160.8.jar).
  Can also be supplied with the MINDUSTRY_JAR environment variable.

.PARAMETER JdkHome
  JDK home directory containing bin/javac and bin/jar. Defaults to JAVA_HOME, then PATH.

.PARAMETER Output
  Output jar path. Defaults to <this folder>/dist/mindustry-bridge.jar.

.EXAMPLE
  .\build.ps1 -MindustryJar "C:\Games\Mindustry\Mindustry160.8.jar"
#>
param(
    [string]$MindustryJar = "",
    [string]$JdkHome = "",
    [string]$Output = ""
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

if (-not $MindustryJar) { $MindustryJar = $env:MINDUSTRY_JAR }
if (-not $MindustryJar) {
    throw 'Give -MindustryJar <path> (or set MINDUSTRY_JAR) to the Mindustry jar.'
}
if (-not (Test-Path -LiteralPath $MindustryJar -PathType Leaf)) {
    throw "Mindustry jar not found: $MindustryJar"
}
$MindustryJar = (Resolve-Path -LiteralPath $MindustryJar).Path

if (-not $JdkHome) { $JdkHome = $env:JAVA_HOME }
function Resolve-JdkTool([string]$name) {
    if ($JdkHome) {
        $candidate = Join-Path $JdkHome (Join-Path 'bin' ($name + '.exe'))
        if (Test-Path -LiteralPath $candidate) { return $candidate }
        $candidate = Join-Path $JdkHome (Join-Path 'bin' $name)
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    $command = Get-Command ($name + '.exe') -ErrorAction SilentlyContinue
    if (-not $command) { $command = Get-Command $name -ErrorAction SilentlyContinue }
    if ($command) { return $command.Source }
    throw "Cannot find $name. Install a JDK 17+ or pass -JdkHome."
}
$javac = Resolve-JdkTool 'javac'
$jar = Resolve-JdkTool 'jar'

$buildDir = Join-Path $root 'build'
$sourceDir = Join-Path $root 'src'
$sources = @(Get-ChildItem -LiteralPath $sourceDir -Recurse -File -Filter '*.java' | ForEach-Object { $_.FullName })
if ($sources.Count -eq 0) { throw "No Java sources under $sourceDir" }

if (Test-Path -LiteralPath $buildDir) {
    Remove-Item -LiteralPath $buildDir -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $buildDir | Out-Null

Write-Host "Compiling $($sources.Count) Java file(s) with $javac ..."
& $javac --release 17 -encoding UTF-8 -cp $MindustryJar -d $buildDir @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed (exit $LASTEXITCODE)" }

Copy-Item -LiteralPath (Join-Path $root 'mod.hjson') -Destination (Join-Path $buildDir 'mod.hjson') -Force
$license = Join-Path $root 'LICENSE'
if (Test-Path -LiteralPath $license) {
    Copy-Item -LiteralPath $license -Destination (Join-Path $buildDir 'LICENSE') -Force
}

if (-not $Output) { $Output = Join-Path $root 'dist\mindustry-bridge.jar' }
$outputDir = Split-Path -Parent $Output
if ($outputDir -and -not (Test-Path -LiteralPath $outputDir)) {
    New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
}
if (Test-Path -LiteralPath $Output) { Remove-Item -LiteralPath $Output -Force }

& $jar --create --file $Output -C $buildDir .
if ($LASTEXITCODE -ne 0) { throw "jar failed (exit $LASTEXITCODE)" }

Write-Host "Built $Output"
