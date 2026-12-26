param(
    [string]$Serial = "",
    [string]$OutDir = "$PSScriptRoot\keep-export"
)
$ErrorActionPreference = 'Stop'
$adb = if (Get-Command adb -ErrorAction SilentlyContinue) {
    (Get-Command adb).Source
} elseif (Test-Path "C:\Program Files\platform-tools-latest-windows\platform-tools\adb.exe") {
    "C:\Program Files\platform-tools-latest-windows\platform-tools\adb.exe"
} else {
    throw "adb not found"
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

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$names = & $adb -s $Serial shell run-as com.takemako.rokidmuse ls files/keep
if ($LASTEXITCODE -ne 0) { throw "KEEP photos could not be listed." }
$count = 0
foreach ($name in @($names)) {
    $file = ($name | Out-String).Trim()
    if ($file -notmatch '^keep-[0-9]+\.jpg$') { continue }
    $dest = Join-Path $OutDir $file
    python -c "import subprocess, pathlib, sys; data=subprocess.check_output([sys.argv[1], '-s', sys.argv[2], 'exec-out', 'run-as', 'com.takemako.rokidmuse', 'cat', 'files/keep/' + sys.argv[3]]); pathlib.Path(sys.argv[4]).write_bytes(data)" $adb $Serial $file $dest
    if ($LASTEXITCODE -ne 0) { throw "Failed to pull $file" }
    $count++
}
Write-Host "KEEP photos copied: $count"
Write-Host "Folder: $OutDir"
