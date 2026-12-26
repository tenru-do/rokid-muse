param(
    [string]$SdkRoot = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }),
    [string]$JavaHome = $(if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "C:\Users\user\openjdk\jdk-17.0.19+10" }),
    [string]$KeystoreDir = "$env:USERPROFILE\.config\rokid-muse"
)
$ErrorActionPreference = 'Stop'
$SdkRoot = (Resolve-Path -LiteralPath $SdkRoot).Path
$JavaHome = (Resolve-Path -LiteralPath $JavaHome).Path
$env:JAVA_HOME = $JavaHome

$buildToolsRoot = Join-Path $SdkRoot 'build-tools'
$tools = Get-ChildItem $buildToolsRoot -Directory | Sort-Object Name | Select-Object -Last 1
if (-not $tools) { throw "Android build-tools not found under $SdkRoot" }
$tools = $tools.FullName

$platformJar = Get-ChildItem (Join-Path $SdkRoot 'platforms') -Filter android.jar -Recurse |
    Sort-Object FullName | Select-Object -Last 1
if (-not $platformJar) { throw "android.jar not found under $SdkRoot" }
$android = $platformJar.FullName

function Invoke-BuildTool([string]$Command, [string[]]$Arguments) {
    & $Command @Arguments
    if ($LASTEXITCODE) { throw "$Command exited with code $LASTEXITCODE" }
}

function Get-ReleaseKeystore {
    $keystore = Join-Path $KeystoreDir 'release.keystore'
    $passFile = Join-Path $KeystoreDir 'release.pass'
    if (!(Test-Path -LiteralPath $keystore) -or !(Test-Path -LiteralPath $passFile)) {
        throw "Release keystore is not ready. Run ..\build-release.ps1 first."
    }
    $pass = [IO.File]::ReadAllText($passFile).Trim()
    if ($pass.Length -lt 16) { throw "Release keystore password is missing." }
    return @{ Keystore = $keystore; Password = $pass }
}

Push-Location $PSScriptRoot
try {
    if (Test-Path build-release) { Remove-Item build-release -Recurse -Force }
    New-Item -ItemType Directory -Force build-release\classes,build-release\dex | Out-Null

    $manifest = Get-Content -LiteralPath 'AndroidManifest.xml' -Raw
    $manifest = $manifest.Replace('android:debuggable="true"', 'android:debuggable="false"')
    if ($manifest -notmatch 'android:debuggable="false"') { throw "Release relay manifest is still debuggable." }
    $manifestPath = Join-Path $PSScriptRoot 'build-release\AndroidManifest.xml'
    [IO.File]::WriteAllText($manifestPath, $manifest)

    Invoke-BuildTool "$tools\aapt2.exe" @(
        'link','-o','build-release\unsigned.apk','-I',$android,'--manifest',$manifestPath
    )
    $sources = @(Get-ChildItem 'src\com\takemako\rokidmuserelay\*.java' | ForEach-Object FullName)
    Invoke-BuildTool "$JavaHome\bin\javac.exe" (@('--release','11','-encoding','UTF-8','-classpath',$android,'-d','build-release\classes') + $sources)
    $classes = @(Get-ChildItem 'build-release\classes' -Recurse -Filter '*.class' | ForEach-Object FullName)
    Invoke-BuildTool "$tools\d8.bat" (@('--min-api','29','--lib',$android,'--output','build-release\dex') + $classes)
    Invoke-BuildTool "$JavaHome\bin\jar.exe" @('uf','build-release\unsigned.apk','-C','build-release\dex','classes.dex')
    Invoke-BuildTool "$tools\zipalign.exe" @('-f','4','build-release\unsigned.apk','build-release\aligned.apk')

    $sign = Get-ReleaseKeystore
    $releaseDir = Join-Path $PSScriptRoot '..\release'
    New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null
    $outApk = Join-Path $releaseDir 'rokid-muse-relay-release.apk'
    Invoke-BuildTool "$tools\apksigner.bat" @(
        'sign','--ks',$sign.Keystore,'--ks-pass',"pass:$($sign.Password)",'--ks-key-alias','rokidmuse','--key-pass',"pass:$($sign.Password)",
        '--out',$outApk,'build-release\aligned.apk'
    )
    Invoke-BuildTool "$tools\apksigner.bat" @('verify','--print-certs',$outApk)
    Write-Host "Built release APK: $outApk"
} finally {
    Pop-Location
}
