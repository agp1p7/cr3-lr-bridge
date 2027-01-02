param(
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"

$ProjectRoot = $PSScriptRoot

# Resolve JDK 17 cleanly without hardcoding any external project directory
$JdkCandidates = @(
    $env:JAVA_HOME,
    (Join-Path $env:LOCALAPPDATA "Programs\jdk-17"),
    (Join-Path $ProjectRoot ".tools\jdk17")
) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }

$JdkHome = $null
foreach ($candidate in $JdkCandidates) {
    if (Test-Path (Join-Path $candidate "bin\javac.exe")) {
        $JdkHome = $candidate
        break
    }
}
if (-not $JdkHome) {
    $javacCmd = Get-Command javac -ErrorAction SilentlyContinue
    if ($javacCmd) {
        $JdkHome = Split-Path -Parent (Split-Path -Parent $javacCmd.Source)
    }
}
if (-not $JdkHome -or -not (Test-Path (Join-Path $JdkHome "bin\javac.exe"))) {
    throw "JDK 17 not found. Set JAVA_HOME or install JDK 17 under $env:LOCALAPPDATA\Programs\jdk-17."
}

$JdkBin = Join-Path $JdkHome "bin"
$SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$DistDir = Join-Path $ProjectRoot "dist"
$ApksignerBat = Join-Path $SdkRoot "build-tools\35.0.0\apksigner.bat"

$env:JAVA_HOME = $JdkHome
$env:PATH = "$JdkBin;$env:PATH"

New-Item -ItemType Directory -Force -Path $DistDir | Out-Null

# Load signing configuration from keystore.properties (gitignored) or environment variables
$KeystoreProps = @{}
$KeystorePropsPath = Join-Path $ProjectRoot "keystore.properties"
if (Test-Path $KeystorePropsPath) {
    foreach ($line in Get-Content $KeystorePropsPath) {
        $trimmed = $line.Trim()
        if ($trimmed -eq "" -or $trimmed.StartsWith("#")) { continue }
        $idx = $trimmed.IndexOf("=")
        if ($idx -gt 0) {
            $KeystoreProps[$trimmed.Substring(0, $idx).Trim()] = $trimmed.Substring($idx + 1).Trim()
        }
    }
}

$StoreFileRel = if ($KeystoreProps["storeFile"]) { $KeystoreProps["storeFile"] } elseif ($env:CR3_KEYSTORE_PATH) { $env:CR3_KEYSTORE_PATH } else { $null }
$StorePassword = if ($KeystoreProps["storePassword"]) { $KeystoreProps["storePassword"] } elseif ($env:CR3_KEYSTORE_PASSWORD) { $env:CR3_KEYSTORE_PASSWORD } else { $null }
$KeyAlias = if ($KeystoreProps["keyAlias"]) { $KeystoreProps["keyAlias"] } elseif ($env:CR3_KEY_ALIAS) { $env:CR3_KEY_ALIAS } else { $null }
$KeyPassword = if ($KeystoreProps["keyPassword"]) { $KeystoreProps["keyPassword"] } elseif ($env:CR3_KEY_PASSWORD) { $env:CR3_KEY_PASSWORD } else { $null }

if (-not $StoreFileRel -or -not $StorePassword -or -not $KeyAlias -or -not $KeyPassword) {
    throw "Signing credentials not configured. Copy keystore.properties.example to keystore.properties or set CR3_KEYSTORE_* env vars."
}

$KeystorePath = if ([System.IO.Path]::IsPathRooted($StoreFileRel)) { $StoreFileRel } else { Join-Path $ProjectRoot $StoreFileRel }

if (-not $SkipTests) {
    Write-Host "[1/4] Running standalone host unit tests..."
    $TestOutDir = Join-Path $ProjectRoot "build\host-tests"
    if (Test-Path $TestOutDir) { Remove-Item -Recurse -Force $TestOutDir }
    New-Item -ItemType Directory -Force -Path $TestOutDir | Out-Null

    $HostSources = @(
        (Join-Path $ProjectRoot "src\com\cr3bridge\app\Cr3Parser.java"),
        (Join-Path $ProjectRoot "src\com\cr3bridge\app\TiffRawParser.java"),
        (Join-Path $ProjectRoot "src\com\cr3bridge\app\SmartCullMetrics.java"),
        (Join-Path $ProjectRoot "test\Cr3ParserTest.java"),
        (Join-Path $ProjectRoot "test\TiffRawParserTest.java"),
        (Join-Path $ProjectRoot "test\SmartCullMetricsTest.java")
    )
    & (Join-Path $JdkBin "javac.exe") -encoding UTF-8 -d $TestOutDir $HostSources
    if ($LASTEXITCODE -ne 0) { throw "Host test compilation failed" }

    foreach ($testClass in @("Cr3ParserTest", "TiffRawParserTest", "SmartCullMetricsTest")) {
        & (Join-Path $JdkBin "java.exe") -cp $TestOutDir $testClass
        if ($LASTEXITCODE -ne 0) { throw "Host test failed: $testClass" }
    }
}

if (-not (Test-Path $KeystorePath)) {
    Write-Host "[2/4] Generating signing keystore at $KeystorePath..."
    & (Join-Path $JdkBin "keytool.exe") -genkeypair -noprompt `
        -keystore $KeystorePath `
        -alias $KeyAlias `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass $StorePassword -keypass $KeyPassword `
        -dname "CN=RawBridge, O=Personal, C=TW"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

Push-Location $ProjectRoot
try {
    Write-Host "[3/4] Building release APK via Gradle (bundled ML Kit Face Detection)..."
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

Write-Host "[4/4] Verifying APK signature..."
& $ApksignerBat verify --verbose $FinalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host "Build succeeded: $FinalApk"
Get-Item $FinalApk | Select-Object Name, Length, LastWriteTime
