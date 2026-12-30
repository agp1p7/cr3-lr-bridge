$ErrorActionPreference = "Stop"

$ProjectRoot = $PSScriptRoot
$JdkHome = "C:\Users\agp1p\.gemini\antigravity\scratch\tablet-stock-widget\.tools\jdk17\jdk-17.0.21.1+2"
if (-not (Test-Path (Join-Path $JdkHome "bin\javac.exe"))) {
    $JdkHome = Join-Path $env:LOCALAPPDATA "Programs\jdk-17"
}
$JdkBin = Join-Path $JdkHome "bin"
$SdkRoot = Join-Path $env:LOCALAPPDATA "Android\Sdk"
$DistDir = Join-Path $ProjectRoot "dist"
$ApksignerBat = Join-Path $SdkRoot "build-tools\35.0.0\apksigner.bat"

$env:JAVA_HOME = $JdkHome
$env:PATH = "$JdkBin;$env:PATH"

New-Item -ItemType Directory -Force -Path $DistDir | Out-Null

$KeystorePath = Join-Path $ProjectRoot "cr3bridge-debug.jks"
if (-not (Test-Path $KeystorePath)) {
    Write-Host "[1/3] Generating signing keystore..."
    & (Join-Path $JdkBin "keytool.exe") -genkeypair -noprompt `
        -keystore $KeystorePath `
        -alias cr3bridge `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass android123 -keypass android123 `
        -dname "CN=CR3Bridge, O=Personal, C=TW"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

Push-Location $ProjectRoot
try {
    Write-Host "[2/3] Building release APK via Gradle (bundled ML Kit Face Detection)..."
    & .\gradlew.bat :app:assembleRelease --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle assembleRelease failed" }
} finally {
    Pop-Location
}

$ReleaseApk = Join-Path $ProjectRoot "app\build\outputs\apk\release\app-release.apk"
if (-not (Test-Path $ReleaseApk)) {
    throw "Expected APK not found: $ReleaseApk"
}

$FinalApk = Join-Path $DistDir "RawBridge.apk"
Copy-Item $ReleaseApk $FinalApk -Force

Write-Host "[3/3] Verifying APK signature..."
& $ApksignerBat verify --verbose $FinalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host "Build succeeded: $FinalApk"
Get-Item $FinalApk | Select-Object Name, Length, LastWriteTime
