param(
    [string]$Serial = "",
    [int]$Port = 18767
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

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
        if (Test-GlassesSerial $candidate) { $Serial = $candidate; break }
    }
}
if ([string]::IsNullOrWhiteSpace($Serial)) { throw "Glasses serial not found." }

& $adb -s $Serial forward "tcp:$Port" "tcp:$Port" | Out-Null
$script:token = ((& $adb -s $Serial shell run-as com.takemako.rokidmuse cat files/keep-console-token) | Out-String).Trim()
if ($script:token.Length -lt 16) { throw "KEEP console token is not ready. Open Muse on the glasses first." }
$script:base = "http://127.0.0.1:$Port"
$script:allPhotos = @()
$script:photos = @()
$script:index = -1
$script:zoom = 1.0
$script:sourceImage = $null

function Invoke-Keep([string]$Method, [string]$Path, $Body = $null) {
    $request = [System.Net.HttpWebRequest]::Create($script:base + $Path)
    $request.Method = $Method
    $request.Timeout = 8000
    $request.Headers.Add('X-Muse-Keep-Token', $script:token)
    if ($null -ne $Body) {
        $bytes = [Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Compress))
        $request.ContentType = 'application/json; charset=utf-8'
        $request.ContentLength = $bytes.Length
        $stream = $request.GetRequestStream()
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Dispose()
    }
    $response = $request.GetResponse()
    try {
        $memory = New-Object IO.MemoryStream
        $response.GetResponseStream().CopyTo($memory)
        return $memory.ToArray()
    } finally {
        $response.Dispose()
    }
}

function Get-KeepJson([string]$Path) {
    $bytes = Invoke-Keep 'GET' $Path
    return ([Text.Encoding]::UTF8.GetString($bytes) | ConvertFrom-Json)
}

function Get-PhotoTime($Photo) {
    return [DateTimeOffset]::FromUnixTimeMilliseconds([int64]$Photo.time).ToLocalTime().DateTime
}

$form = New-Object Windows.Forms.Form
$form.Text = 'Muse KEEP'
$form.Size = New-Object Drawing.Size(1080, 760)
$form.StartPosition = 'CenterScreen'
$form.Font = New-Object Drawing.Font('Yu Gothic UI', 10)

$toolbar = New-Object Windows.Forms.FlowLayoutPanel
$toolbar.Dock = 'Top'
$toolbar.Height = 84
$toolbar.WrapContents = $true

$dateLabel = New-Object Windows.Forms.Label
$dateLabel.Text = '撮影日'
$dateLabel.AutoSize = $true
$dateLabel.Padding = New-Object Windows.Forms.Padding(0, 8, 0, 0)
$preset = New-Object Windows.Forms.ComboBox
$preset.DropDownStyle = 'DropDownList'
$preset.Width = 110
[void]$preset.Items.AddRange(@('すべて', '今日', '昨日', '日時を指定'))
$preset.SelectedIndex = 0
$from = New-Object Windows.Forms.DateTimePicker
$from.Format = 'Custom'
$from.CustomFormat = 'yyyy/MM/dd HH:mm'
$from.Width = 150
$from.Value = (Get-Date).Date
$to = New-Object Windows.Forms.DateTimePicker
$to.Format = 'Custom'
$to.CustomFormat = 'yyyy/MM/dd HH:mm'
$to.Width = 150
$to.Value = (Get-Date).Date.AddDays(1).AddMinutes(-1)
$applyDate = New-Object Windows.Forms.Button
$applyDate.Text = '日時で絞る'
$refresh = New-Object Windows.Forms.Button
$refresh.Text = '一覧を更新'
$start = New-Object Windows.Forms.Button
$start.Text = 'KEEP開始'
$stop = New-Object Windows.Forms.Button
$stop.Text = 'KEEP停止'
$save = New-Object Windows.Forms.Button
$save.Text = 'JPEGを保存'
$delete = New-Object Windows.Forms.Button
$delete.Text = 'この写真を削除'
$prev = New-Object Windows.Forms.Button
$prev.Text = '前の写真'
$next = New-Object Windows.Forms.Button
$next.Text = '次の写真'
$zoomOut = New-Object Windows.Forms.Button
$zoomOut.Text = '−'
$zoomIn = New-Object Windows.Forms.Button
$zoomIn.Text = '＋'
$zoomReset = New-Object Windows.Forms.Button
$zoomReset.Text = '全体表示'
$toolbar.Controls.AddRange(@(
    $dateLabel, $preset, $from, $to, $applyDate, $refresh, $start, $stop,
    $prev, $next, $zoomOut, $zoomIn, $zoomReset, $save, $delete
))

$status = New-Object Windows.Forms.Label
$status.Dock = 'Bottom'
$status.Height = 28
$status.Text = 'グラスのMuseへ接続しています。'

$list = New-Object Windows.Forms.ListBox
$list.Dock = 'Left'
$list.Width = 280
$list.SelectionMode = 'MultiExtended'

$viewport = New-Object Windows.Forms.Panel
$viewport.Dock = 'Fill'
$viewport.AutoScroll = $true
$viewport.BackColor = [Drawing.Color]::Black

$picture = New-Object Windows.Forms.PictureBox
$picture.SizeMode = 'Normal'
$picture.BackColor = [Drawing.Color]::Black
$viewport.Controls.Add($picture)

$form.Controls.Add($viewport)
$form.Controls.Add($list)
$form.Controls.Add($status)
$form.Controls.Add($toolbar)

function Fit-Zoom {
    if (-not $script:sourceImage) { return }
    $availW = [Math]::Max(80, $viewport.ClientSize.Width - 8)
    $availH = [Math]::Max(80, $viewport.ClientSize.Height - 8)
    $scale = [Math]::Min($availW / [double]$script:sourceImage.Width, $availH / [double]$script:sourceImage.Height)
    $script:zoom = [Math]::Max(0.1, $scale)
}

function Draw-Photo {
    if (-not $script:sourceImage) {
        $picture.Image = $null
        return
    }
    $width = [Math]::Max(1, [int][Math]::Round($script:sourceImage.Width * $script:zoom))
    $height = [Math]::Max(1, [int][Math]::Round($script:sourceImage.Height * $script:zoom))
    $scaled = New-Object Drawing.Bitmap $width, $height
    $graphics = [Drawing.Graphics]::FromImage($scaled)
    $graphics.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.DrawImage($script:sourceImage, 0, 0, $width, $height)
    $graphics.Dispose()
    if ($picture.Image) { $picture.Image.Dispose() }
    $picture.Image = $scaled
    $picture.Size = New-Object Drawing.Size($width, $height)
}

function Show-Photo([int]$Index) {
    if ($Index -lt 0 -or $Index -ge $script:photos.Count) { return }
    $script:index = $Index
    $name = $script:photos[$Index].name
    $bytes = Invoke-Keep 'GET' ("/photos/" + $name)
    $stream = New-Object IO.MemoryStream(,$bytes)
    $image = [Drawing.Image]::FromStream($stream)
    if ($script:sourceImage) { $script:sourceImage.Dispose() }
    $script:sourceImage = $image
    Fit-Zoom
    Draw-Photo
    $when = (Get-PhotoTime $script:photos[$Index]).ToString('yyyy/MM/dd HH:mm:ss')
    $status.Text = "$when  $name  $($Index + 1)/$($script:photos.Count)"
}

function Apply-Filter {
    $now = Get-Date
    $startAt = $null
    $endAt = $null
    switch ($preset.SelectedItem) {
        '今日' { $startAt = $now.Date; $endAt = $now.Date.AddDays(1).AddTicks(-1) }
        '昨日' { $startAt = $now.Date.AddDays(-1); $endAt = $now.Date.AddTicks(-1) }
        '日時を指定' { $startAt = $from.Value; $endAt = $to.Value }
    }
    $script:photos = @()
    foreach ($photo in $script:allPhotos) {
        $when = Get-PhotoTime $photo
        if ($startAt -and $when -lt $startAt) { continue }
        if ($endAt -and $when -gt $endAt) { continue }
        $script:photos += $photo
    }
    $list.Items.Clear()
    foreach ($photo in $script:photos) {
        $when = (Get-PhotoTime $photo).ToString('MM/dd HH:mm:ss')
        [void]$list.Items.Add("$when  $($photo.name)")
    }
    if ($script:photos.Count -gt 0) {
        $list.SelectedIndex = 0
        Show-Photo 0
    } else {
        $script:index = -1
        if ($script:sourceImage) { $script:sourceImage.Dispose(); $script:sourceImage = $null }
        if ($picture.Image) { $picture.Image.Dispose(); $picture.Image = $null }
    }
}

function Refresh-Keep {
    $state = Get-KeepJson '/status'
    $listed = Get-KeepJson '/photos'
    $script:allPhotos = @($listed.photos)
    $label = if ($state.keepOn) { '撮影中' } else { '停止中' }
    $status.Text = "KEEP $label  保存 $($state.count)枚"
    Apply-Filter
    $status.Text = "KEEP $label  保存 $($state.count)枚  表示 $($script:photos.Count)枚"
}

$refresh.Add_Click({ try { Refresh-Keep } catch { $status.Text = $_.Exception.Message } })
$applyDate.Add_Click({ try { Apply-Filter } catch { $status.Text = $_.Exception.Message } })
$preset.Add_SelectedIndexChanged({ try { if ($script:allPhotos.Count -ge 0) { Apply-Filter } } catch { $status.Text = $_.Exception.Message } })
$start.Add_Click({
    try {
        $null = Invoke-Keep 'POST' '/keep/start'
        Refresh-Keep
    } catch { $status.Text = $_.Exception.Message }
})
$stop.Add_Click({
    try {
        $null = Invoke-Keep 'POST' '/keep/stop'
        Refresh-Keep
    } catch { $status.Text = $_.Exception.Message }
})
$list.Add_SelectedIndexChanged({
    if ($list.SelectedIndex -ge 0) {
        try { Show-Photo $list.SelectedIndex } catch { $status.Text = $_.Exception.Message }
    }
})
$prev.Add_Click({ if ($script:index -gt 0) { $list.SelectedIndex = $script:index - 1 } })
$next.Add_Click({ if ($script:index -ge 0 -and $script:index -lt $script:photos.Count - 1) { $list.SelectedIndex = $script:index + 1 } })
$zoomIn.Add_Click({ $script:zoom = [Math]::Min(6.0, $script:zoom * 1.25); Draw-Photo })
$zoomOut.Add_Click({ $script:zoom = [Math]::Max(0.1, $script:zoom / 1.25); Draw-Photo })
$zoomReset.Add_Click({ Fit-Zoom; Draw-Photo })
$save.Add_Click({
    $targets = @()
    if ($list.SelectedIndices.Count -gt 0) {
        foreach ($selected in $list.SelectedIndices) { $targets += $script:photos[$selected] }
    } elseif ($script:index -ge 0) {
        $targets += $script:photos[$script:index]
    }
    if ($targets.Count -eq 0) { return }
    $dialog = New-Object Windows.Forms.FolderBrowserDialog
    if ($dialog.ShowDialog() -ne 'OK') { return }
    try {
        foreach ($photo in $targets) {
            $bytes = Invoke-Keep 'GET' ("/photos/" + $photo.name)
            [IO.File]::WriteAllBytes((Join-Path $dialog.SelectedPath $photo.name), $bytes)
        }
        $status.Text = "保存しました: $($targets.Count)枚（グラスの原本は残しています）"
    } catch { $status.Text = $_.Exception.Message }
})
$delete.Add_Click({
    $names = @()
    if ($list.SelectedIndices.Count -gt 0) {
        foreach ($selected in $list.SelectedIndices) { $names += $script:photos[$selected].name }
    } elseif ($script:index -ge 0) {
        $names += $script:photos[$script:index].name
    }
    if ($names.Count -eq 0) { return }
    $answer = [Windows.Forms.MessageBox]::Show("選択した $($names.Count) 枚をグラスから削除しますか？", 'KEEP', 'YesNo')
    if ($answer -ne 'Yes') { return }
    try {
        $null = Invoke-Keep 'POST' '/photos/delete' @{ names = $names }
        Refresh-Keep
    } catch { $status.Text = $_.Exception.Message }
})

$form.Add_Shown({ try { Refresh-Keep } catch { $status.Text = $_.Exception.Message } })
$form.Add_FormClosed({
    if ($script:sourceImage) { $script:sourceImage.Dispose() }
    if ($picture.Image) { $picture.Image.Dispose() }
})
[void]$form.ShowDialog()
