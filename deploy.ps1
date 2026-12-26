param(
    [string]$Serial = "",
    [string]$PhoneSerial = "",
    [string]$Apk = "$PSScriptRoot\build\rokid-muse.apk",
    [string]$SdkTokenFile = "$env:USERPROFILE\.config\muse-gadgets\sdkconfig.sdk_token"
)
$ErrorActionPreference = 'Stop'
$adb = if (Get-Command adb -ErrorAction SilentlyContinue) {
    (Get-Command adb).Source
} elseif (Test-Path "C:\Program Files\platform-tools-latest-windows\platform-tools\adb.exe") {
    "C:\Program Files\platform-tools-latest-windows\platform-tools\adb.exe"
} else {
    throw "adb not found"
}

if (!(Test-Path -LiteralPath $Apk)) {
    & "$PSScriptRoot\build.ps1"
    if ($LASTEXITCODE) { throw "build.ps1 failed" }
}

function Get-AdbSerials {
    & $adb devices | Select-String -Pattern "device$" | ForEach-Object { ($_ -split "\s+")[0] } |
        Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
}

function Test-GlassesSerial([string]$Candidate) {
    $model = ((& $adb -s $Candidate shell getprop ro.product.model) | Out-String).Trim()
    $product = ((& $adb -s $Candidate shell getprop ro.product.name) | Out-String).Trim()
    return ($model -match 'glasses|RG_') -or ($product -match 'glasses')
}

if ([string]::IsNullOrWhiteSpace($Serial)) {
    foreach ($candidate in @(Get-AdbSerials)) {
        if (Test-GlassesSerial $candidate) {
            $Serial = $candidate
            break
        }
    }
}
if ([string]::IsNullOrWhiteSpace($Serial)) {
    throw "Glasses serial not found. Connect the glasses or pass -Serial."
}

$pkg = 'com.takemako.rokidmuse'
Write-Host "Installing to $Serial ..."
& $adb -s $Serial install -r $Apk
if ($LASTEXITCODE) { throw "adb install failed: $LASTEXITCODE" }

foreach ($perm in @(
    'android.permission.RECORD_AUDIO',
    'android.permission.CAMERA',
    'android.permission.BLUETOOTH_ADVERTISE',
    'android.permission.BLUETOOTH_CONNECT',
    'android.permission.BLUETOOTH_SCAN'
)) {
    & $adb -s $Serial shell pm grant $pkg $perm
}

if (Test-Path -LiteralPath $SdkTokenFile) {
    $token = ''
    Get-Content -LiteralPath $SdkTokenFile | ForEach-Object {
        if ($_ -match '^CONFIG_GADGET_SDK_TOKEN=(.+)$') {
            $token = $Matches[1].Trim().Trim('"')
        }
    }
    if ($token) {
        $tmp = Join-Path $env:TEMP 'rokid-muse-sdk-token'
        [IO.File]::WriteAllText($tmp, $token)
        & $adb -s $Serial push $tmp /data/local/tmp/rokid-muse-sdk-token | Out-Null
        & $adb -s $Serial shell "run-as $pkg sh -c 'mkdir -p files && cat /data/local/tmp/rokid-muse-sdk-token > files/sdk-token && chmod 600 files/sdk-token'"
        & $adb -s $Serial shell rm /data/local/tmp/rokid-muse-sdk-token
        Remove-Item -LiteralPath $tmp -Force
        Write-Host "SDK token synced to app-private storage."
    }
} else {
    Write-Host "SDK token file not found: $SdkTokenFile"
}

if ([string]::IsNullOrWhiteSpace($PhoneSerial)) {
    foreach ($candidate in @(Get-AdbSerials)) {
        if ($candidate -eq $Serial) { continue }
        $lokiPkg = & $adb -s $candidate shell pm path com.example.rokidgeminisecretary
        if ($LASTEXITCODE -eq 0 -and $lokiPkg) {
            $PhoneSerial = $candidate
            break
        }
    }
}
$quizFirst = $true
$readInstruction = ''
$readXml = $null
if (-not [string]::IsNullOrWhiteSpace($PhoneSerial)) {
    $readXml = & $adb -s $PhoneSerial shell run-as com.example.rokidgeminisecretary cat shared_prefs/read_answer.xml
}
if ($LASTEXITCODE -eq 0 -and $readXml) {
    $joined = ($readXml | Out-String)
    if ($joined -match 'name="quizFirst"[^>]*value="([^"]+)"') {
        $quizFirst = $Matches[1] -eq 'true'
    }
    if ($joined -match '<string name="instruction">([\s\S]*?)</string>') {
        $readInstruction = [System.Net.WebUtility]::HtmlDecode($Matches[1]).Trim()
        if ($readInstruction.Length -gt 2000) {
            $readInstruction = $readInstruction.Substring(0, 2000)
        }
    }
}
$readJson = (@{
    quizFirst = $quizFirst
    instruction = $readInstruction
} | ConvertTo-Json -Compress)
$tmpRead = Join-Path $env:TEMP 'rokid-muse-loki-read.json'
[IO.File]::WriteAllText($tmpRead, $readJson, [Text.UTF8Encoding]::new($false))
& $adb -s $Serial push $tmpRead /data/local/tmp/rokid-muse-loki-read.json | Out-Null
& $adb -s $Serial shell "run-as $pkg sh -c 'mkdir -p files && cat /data/local/tmp/rokid-muse-loki-read.json > files/loki-read-settings.json && chmod 600 files/loki-read-settings.json && rm -f files/loki-custom-instructions.txt'"
& $adb -s $Serial shell rm /data/local/tmp/rokid-muse-loki-read.json
Remove-Item -LiteralPath $tmpRead -Force
Write-Host ("Loki READ settings synced quizFirst=" + $quizFirst + " instructionChars=" + $readInstruction.Length)

$tokenLocal = Join-Path $env:TEMP 'rokid-muse-bt-relay-token'
$existingToken = & $adb -s $Serial shell run-as $pkg cat files/bt-relay-token
$relayToken = ''
if ($LASTEXITCODE -eq 0 -and $existingToken) {
    $relayToken = (($existingToken | Out-String).Trim())
}
if (-not $relayToken) {
    $tokenBytes = New-Object byte[] 16
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($tokenBytes)
    $relayToken = -join ($tokenBytes | ForEach-Object { $_.ToString('x2') })
}
[IO.File]::WriteAllText($tokenLocal, $relayToken)
& $adb -s $Serial push $tokenLocal /data/local/tmp/rokid-muse-bt-relay-token | Out-Null
& $adb -s $Serial shell "run-as $pkg sh -c 'mkdir -p files && cat /data/local/tmp/rokid-muse-bt-relay-token > files/bt-relay-token && chmod 600 files/bt-relay-token'"
& $adb -s $Serial shell rm /data/local/tmp/rokid-muse-bt-relay-token

$relayApk = "$PSScriptRoot\phone-relay\build\rokid-muse-relay.apk"
if (!(Test-Path -LiteralPath $relayApk)) {
    & "$PSScriptRoot\phone-relay\build-relay.ps1"
    if ($LASTEXITCODE) { throw "build-relay.ps1 failed" }
}
$relayPkg = 'com.takemako.rokidmuserelay'
$phoneSerial = $PhoneSerial
if (-not [string]::IsNullOrWhiteSpace($phoneSerial)) {
    Write-Host "Installing Bluetooth relay to $phoneSerial ..."
    & $adb -s $phoneSerial install -r $relayApk
    if ($LASTEXITCODE) {
        Write-Host "Bluetooth relay install failed: $LASTEXITCODE"
    } else {
        foreach ($perm in @(
            'android.permission.RECORD_AUDIO',
            'android.permission.POST_NOTIFICATIONS'
        )) {
            & $adb -s $phoneSerial shell pm grant $relayPkg $perm
        }
        & $adb -s $phoneSerial push $tokenLocal /data/local/tmp/rokid-muse-bt-relay-token | Out-Null
        & $adb -s $phoneSerial shell "run-as $relayPkg sh -c 'mkdir -p files && cat /data/local/tmp/rokid-muse-bt-relay-token > files/bt-relay-token && chmod 600 files/bt-relay-token'"
        & $adb -s $phoneSerial shell rm /data/local/tmp/rokid-muse-bt-relay-token
        & $adb -s $phoneSerial shell am start -n "$relayPkg/.MainActivity"
        Write-Host "Bluetooth relay started on phone."
    }
}
$extraDevices = Get-AdbSerials
foreach ($device in $extraDevices) {
    if ($device -eq $Serial -or $device -eq $phoneSerial -or [string]::IsNullOrWhiteSpace($device)) { continue }
    Write-Host "Installing Bluetooth relay to $device ..."
    & $adb -s $device install -r $relayApk
    if ($LASTEXITCODE) {
        Write-Host "Bluetooth relay install failed on ${device}: $LASTEXITCODE"
        continue
    }
    foreach ($perm in @(
        'android.permission.RECORD_AUDIO',
        'android.permission.POST_NOTIFICATIONS'
    )) {
        & $adb -s $device shell pm grant $relayPkg $perm
    }
    & $adb -s $device push $tokenLocal /data/local/tmp/rokid-muse-bt-relay-token | Out-Null
    & $adb -s $device shell "run-as $relayPkg sh -c 'mkdir -p files && cat /data/local/tmp/rokid-muse-bt-relay-token > files/bt-relay-token && chmod 600 files/bt-relay-token'"
    & $adb -s $device shell rm /data/local/tmp/rokid-muse-bt-relay-token
    & $adb -s $device shell am start -n "$relayPkg/.MainActivity"
    Write-Host "Bluetooth relay started on $device."
}
Remove-Item -LiteralPath $tokenLocal -Force

$lokiPrefs = & $adb -s $Serial shell run-as com.example.rokidkeyboardbridge cat shared_prefs/gemini_settings.xml
if ($LASTEXITCODE -eq 0 -and $lokiPrefs) {
    $joined = ($lokiPrefs | Out-String)
    $bridgeToken = ''
    $bridgePin = ''
    $phoneHost = ''
    if ($joined -match 'name="bridge_token">([^<]+)<') { $bridgeToken = $Matches[1].Trim() }
    if ($joined -match 'name="bridge_tls_pin">([^<]+)<') { $bridgePin = $Matches[1].Trim() }
    if ($joined -match 'name="last_phone_host">([^<]+)<') { $phoneHost = $Matches[1].Trim() }
    if ($bridgeToken) {
        $tmpBridge = Join-Path $env:TEMP 'rokid-muse-loki-bridge-token'
        [IO.File]::WriteAllText($tmpBridge, $bridgeToken)
        & $adb -s $Serial push $tmpBridge /data/local/tmp/rokid-muse-loki-bridge-token | Out-Null
        & $adb -s $Serial shell "run-as $pkg sh -c 'mkdir -p files && cat /data/local/tmp/rokid-muse-loki-bridge-token > files/loki-bridge-token && chmod 600 files/loki-bridge-token'"
        & $adb -s $Serial shell rm /data/local/tmp/rokid-muse-loki-bridge-token
        Remove-Item -LiteralPath $tmpBridge -Force
    }
    if ($bridgePin) {
        $tmpPin = Join-Path $env:TEMP 'rokid-muse-loki-bridge-pin'
        [IO.File]::WriteAllText($tmpPin, $bridgePin)
        & $adb -s $Serial push $tmpPin /data/local/tmp/rokid-muse-loki-bridge-pin | Out-Null
        & $adb -s $Serial shell "run-as $pkg sh -c 'mkdir -p files && cat /data/local/tmp/rokid-muse-loki-bridge-pin > files/loki-bridge-pin && chmod 600 files/loki-bridge-pin'"
        & $adb -s $Serial shell rm /data/local/tmp/rokid-muse-loki-bridge-pin
        Remove-Item -LiteralPath $tmpPin -Force
    }
    if ($phoneHost) {
        $tmpHost = Join-Path $env:TEMP 'rokid-muse-loki-phone-host'
        [IO.File]::WriteAllText($tmpHost, $phoneHost)
        & $adb -s $Serial push $tmpHost /data/local/tmp/rokid-muse-loki-phone-host | Out-Null
        & $adb -s $Serial shell "run-as $pkg sh -c 'mkdir -p files && cat /data/local/tmp/rokid-muse-loki-phone-host > files/loki-phone-host && chmod 600 files/loki-phone-host'"
        & $adb -s $Serial shell rm /data/local/tmp/rokid-muse-loki-phone-host
        Remove-Item -LiteralPath $tmpHost -Force
    }
    Write-Host ("Loki health bridge synced tokenChars=" + $bridgeToken.Length + " pinChars=" + $bridgePin.Length + " hostSet=" + [bool]$phoneHost)
}

& $adb -s $Serial shell am start -n "$pkg/.MainActivity"
Write-Host "Done."
