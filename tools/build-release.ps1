# Builds a signed Footsy that can be installed on any phone. Started by "Build Footsy.bat".
# The signing key is created once and stays outside this folder. Its password is never saved.
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
Set-Location $root

function Stop-Build($message) { Write-Host "`n$message" -ForegroundColor Yellow; exit 1 }
function Read-Password($prompt) {
    $secure = Read-Host $prompt -AsSecureString
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
}
# Programs that write to the error stream are not failures by themselves, only their exit code counts.
function Invoke-Tool($program, $arguments) {
    $ErrorActionPreference = 'Continue'
    & $program @arguments 2>&1 | ForEach-Object { "$_" }
}

if (-not $env:JAVA_HOME) { $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr" }
if (-not (Test-Path "$env:JAVA_HOME\bin\keytool.exe")) { Stop-Build 'Java was not found. Install Android Studio first, or set JAVA_HOME to JDK 17 or 21.' }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
if (-not (Test-Path "$env:ANDROID_HOME\platforms")) { Stop-Build 'The Android SDK was not found. Install it in Android Studio, or set ANDROID_HOME.' }
if (-not (Test-Path 'private\orca\jniLibs\arm64-v8a\libfootsy_orca.so')) {
    Stop-Build 'The slicer is missing, so this Footsy could not slice. Build it once as described in engine\README.md, then try again.' }

$keytool = "$env:JAVA_HOME\bin\keytool.exe"
if (-not $env:FOOTSY_KEY) { $env:FOOTSY_KEY = "$HOME\Footsy signing key\footsy.jks" }
$typed = -not $env:FOOTSY_KEY_PASSWORD
try {
    if (-not (Test-Path $env:FOOTSY_KEY)) {
        Write-Host "Footsy needs a signing key. This happens only once." -ForegroundColor Cyan
        Write-Host "Choose a password and keep it somewhere safe, such as a password manager."
        Write-Host "Without the key and its password you can never update an installed Footsy.`n"
        if ($typed) {
            $env:FOOTSY_KEY_PASSWORD = Read-Password 'New password, at least 8 characters (nothing shows while you type)'
            if ($env:FOOTSY_KEY_PASSWORD.Length -lt 8) { Stop-Build 'That password is too short. Nothing was created.' }
            if ((Read-Password 'The same password again') -cne $env:FOOTSY_KEY_PASSWORD) { Stop-Build 'The passwords are different. Nothing was created.' }
        }
        New-Item -ItemType Directory -Force (Split-Path $env:FOOTSY_KEY) | Out-Null
        $made = Invoke-Tool $keytool @('-genkeypair', '-keystore', $env:FOOTSY_KEY, '-storetype', 'PKCS12', '-alias', 'footsy', '-keyalg', 'RSA',
            '-keysize', '4096', '-validity', '18250', '-dname', 'CN=Footsy', '-storepass:env', 'FOOTSY_KEY_PASSWORD')
        if ($LASTEXITCODE -ne 0) { Stop-Build "The key could not be created.`n$made" }
        Write-Host "`nThe key is in $env:FOOTSY_KEY" -ForegroundColor Green
        Write-Host "Copy that file to a second safe place, such as a USB stick. Never share it or put it on GitHub.`n"
    } elseif ($typed) { $env:FOOTSY_KEY_PASSWORD = Read-Password 'Password of your Footsy signing key' }

    Invoke-Tool $keytool @('-list', '-keystore', $env:FOOTSY_KEY, '-alias', 'footsy', '-storepass:env', 'FOOTSY_KEY_PASSWORD') | Out-Null
    if ($LASTEXITCODE -ne 0) { Stop-Build 'That password does not open the key.' }

    Write-Host 'Testing and building Footsy. The first time takes several minutes.' -ForegroundColor Cyan
    $ErrorActionPreference = 'Continue'
    & "$root\gradlew.bat" --no-daemon --console=plain -q testReleaseUnitTest assembleRelease
    if ($LASTEXITCODE -ne 0) { Stop-Build 'The build stopped with an error. The reason is shown above.' }
    $ErrorActionPreference = 'Stop'
} finally { if ($typed) { Remove-Item Env:FOOTSY_KEY_PASSWORD -ErrorAction SilentlyContinue } }

$built = 'app\build\outputs\apk\release'
$version = (Get-Content "$built\output-metadata.json" -Raw | ConvertFrom-Json).elements[0].versionName
$signer = Get-ChildItem "$env:ANDROID_HOME\build-tools\*\lib\apksigner.jar" | Sort-Object FullName | Select-Object -Last 1
Invoke-Tool "$env:JAVA_HOME\bin\java.exe" @('-jar', $signer.FullName, 'verify', "$built\app-release.apk") | Out-Null
if ($LASTEXITCODE -ne 0) { Stop-Build 'The finished app is not signed correctly, so it was not kept.' }
New-Item -ItemType Directory -Force release | Out-Null
$apk = "$root\release\Footsy-$version.apk"
Copy-Item "$built\app-release.apk" $apk -Force
Write-Host "`nDone. Your app is $apk" -ForegroundColor Green
if ($typed) { Start-Process explorer.exe "/select,`"$apk`"" }
