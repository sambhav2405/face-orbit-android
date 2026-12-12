# Builds the signed Play Store bundle (AAB) and an installable APK.  Usage:  .\build-release.ps1
$ErrorActionPreference = "Continue"
$root = $PSScriptRoot
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.12"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location $root
"sdk.dir=" + ($env:ANDROID_HOME -replace '\\','/') | Set-Content local.properties -Encoding ascii

if (-not (Test-Path "$root\keystore.properties")) {
    $bytes = New-Object byte[] 24
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $pass = [Convert]::ToBase64String($bytes) -replace '[+/=]', 'x'
    $env:KS_PASS = $pass
    & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore "$root\upload-key.jks" -alias upload -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass:env KS_PASS -keypass:env KS_PASS -dname "CN=Sambhav Jain, O=Face Orbit, C=IN" 2>$null
    "storeFile=upload-key.jks`nstorePassword=$pass`nkeyAlias=upload`nkeyPassword=$pass" | Set-Content "$root\keystore.properties" -Encoding ascii
    $env:KS_PASS = $null
    "Created a new upload key (upload-key.jks)."
}

$gradle = "C:\FaceSorterBuild\gradle\gradle-8.10.2\bin\gradle.bat"
for ($i = 1; $i -le 5; $i++) {
    & $gradle --no-daemon --console=plain :app:bundleRelease :app:assembleRelease 2>&1 | ForEach-Object { $_.ToString() } | Set-Content "$root\build.log"
    $log = Get-Content "$root\build.log" -Raw
    if ($log -match "BUILD SUCCESSFUL" -or $log -notmatch "No such host|Could not GET|timed out|Premature|Connection reset") { break }
    Start-Sleep 20
}
Get-Content "$root\build.log" | Select-String "BUILD|^e: |error:|FAILED|What went wrong|Unresolved" | Select-Object -First 25
