param(
    [string]$SdkRoot = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }),
    [string]$JavaHome = $(if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "C:\Users\user\openjdk\jdk-17.0.19+10" }),
    [string]$Keystore = $(if (Test-Path "$env:USERPROFILE\.android\debug.keystore") { "$env:USERPROFILE\.android\debug.keystore" } else { "$PSScriptRoot\debug.keystore" })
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

Push-Location $PSScriptRoot
try {
    python fetch-deps.py
    if ($LASTEXITCODE) { throw "fetch-deps.py failed" }

    if (Test-Path build) { Remove-Item build -Recurse -Force }
    New-Item -ItemType Directory -Force build\gen,build\classes,build\dex,build\compiled_res | Out-Null
    Invoke-BuildTool "$tools\aapt2.exe" @('compile','--dir','res','-o','build\compiled_res\res.zip')
    Invoke-BuildTool "$tools\aapt2.exe" @(
        'link','-o','build\unsigned.apk','-I',$android,'--manifest','AndroidManifest.xml','--java','build\gen','-A','assets','build\compiled_res\res.zip'
    )

    $deps = @(
        'deps\okhttp-3.14.9.jar',
        'deps\okio-1.17.2.jar',
        'deps\bcprov-jdk18on-1.78.1.jar'
    )
    $cp = (@($android) + $deps) -join ';'
    $sources = @(Get-ChildItem 'src\com\takemako\rokidmuse\*.java' | ForEach-Object FullName)
    $sources += (Get-ChildItem 'build\gen' -Recurse -Filter 'R.java' | ForEach-Object FullName)
    Invoke-BuildTool "$JavaHome\bin\javac.exe" (@('--release','8','-encoding','UTF-8','-classpath',$cp,'-d','build\classes') + $sources)

    $classes = @(Get-ChildItem 'build\classes' -Recurse -Filter '*.class' | ForEach-Object FullName)
    Invoke-BuildTool "$tools\d8.bat" (@('--min-api','26','--lib',$android,'--output','build\dex') + $classes + $deps)
    Invoke-BuildTool "$JavaHome\bin\jar.exe" @('uf','build\unsigned.apk','-C','build\dex','classes.dex')
    if (Test-Path 'build\dex\classes2.dex') {
        Invoke-BuildTool "$JavaHome\bin\jar.exe" @('uf','build\unsigned.apk','-C','build\dex','classes2.dex')
    }
    Invoke-BuildTool "$tools\zipalign.exe" @('-f','4','build\unsigned.apk','build\aligned.apk')

    if (!(Test-Path -LiteralPath $Keystore)) {
        Invoke-BuildTool "$JavaHome\bin\keytool.exe" @(
            '-genkeypair','-storetype','PKCS12','-keystore',$Keystore,'-storepass','android',
            '-alias','androiddebugkey','-keyalg','RSA','-keysize','2048','-validity','10000','-dname','CN=Android Debug'
        )
    }
    Invoke-BuildTool "$tools\apksigner.bat" @(
        'sign','--ks',$Keystore,'--ks-pass','pass:android','--ks-key-alias','androiddebugkey','--key-pass','pass:android',
        '--out','build\rokid-muse.apk','build\aligned.apk'
    )
    Invoke-BuildTool "$tools\apksigner.bat" @('verify','build\rokid-muse.apk')
    Write-Host "Built APK: $PSScriptRoot\build\rokid-muse.apk"
} finally {
    Pop-Location
}
