$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$gradle = Join-Path $projectRoot 'gradlew.bat'
if (-not (Test-Path -LiteralPath $gradle)) {
    throw 'Gradle Wrapper is missing. Run the initial setup once with Gradle 9.6.0.'
}

$env:ANDROID_HOME = Join-Path $projectRoot 'sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_USER_HOME = Join-Path $projectRoot '.android'
$env:ANDROID_PREFS_ROOT = $null
$env:ANDROID_SDK_HOME = $null
$env:GRADLE_USER_HOME = Join-Path $projectRoot 'gradle-home'

if (-not $env:JAVA_HOME) {
    $java = Get-Command java -ErrorAction SilentlyContinue
    if (-not $java) { throw 'Java 17 or newer is required to build the Android app.' }
    $env:JAVA_HOME = Split-Path (Split-Path $java.Source)
}

Push-Location $projectRoot
try {
    & $gradle --no-daemon assembleDebug
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }

    $builtApk = Join-Path $projectRoot 'app/build/outputs/apk/debug/app-debug.apk'
    $outputDir = Join-Path $projectRoot 'output'
    New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
    $outputApk = Join-Path $outputDir 'Nagi-Android-v0.7.1.apk'
    Copy-Item -LiteralPath $builtApk -Destination $outputApk -Force
    Write-Output "APK ready: $outputApk"
}
finally {
    Pop-Location
}
