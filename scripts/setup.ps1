<#
Installs KidGuard on the child's phone over ADB and makes it the Device Owner (Windows PowerShell 5+).

How to run (right-click setup.ps1 is NOT enough; open PowerShell in this folder and run):
    powershell -ExecutionPolicy Bypass -File setup.ps1 [-Yes] [-Basic] [path\to\kidguard.apk]
    -Basic: basic mode, keeps every account (no account check, no Device Owner, no restart); without it: Device Owner.

Before: on the phone, remove the phone accounts (Settings > Accounts: Google, Samsung, Xiaomi, Oppo...), turn on
USB debugging, plug it in. Accounts of ordinary apps (Zalo, Facebook, Telegram...) stay: this script turns those apps
off for a moment, restarts the phone once, makes KidGuard Device Owner, and turns the apps back on (always, also on error).
After setup you can sign in to the phone accounts again.
Several devices attached: set $env:ANDROID_SERIAL = "<serial>" first.
Downloaded APK is checked against version.json and refused if that cannot be fetched ($env:KG_ALLOW_UNVERIFIED = "1" skips the check).
Undo: from the parent's page, Settings > "Gỡ quyền quản lý", then uninstall the app.
Steps are the same as docs/protocol.md "Setup steps" (setup.sh and ui/install.html do the same).
#>
param([string]$Apk = "", [Alias("y")][switch]$Yes, [switch]$Basic)
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$ProgressPreference = "SilentlyContinue"
# Language: Vietnamese when the Windows culture is vi-*, else English. Override: $env:KG_LANG = "vi" or "en"
$KgVi = if ($env:KG_LANG) { $env:KG_LANG -eq "vi" } else { (Get-Culture).Name -like "vi*" }
function T([string]$vi, [string]$en) { if ($KgVi) { $vi } else { $en } }
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
# An APK path given on the command line is resolved against where you ran the script, before we cd next to it.
if ($Apk) {
    if (-not (Test-Path -LiteralPath $Apk -PathType Leaf)) { Write-Host (T "LỖI: Không thấy file APK: $Apk" "ERROR: APK file not found: $Apk"); exit 1 }
    $Apk = (Resolve-Path -LiteralPath $Apk).Path
}
if ($PSScriptRoot) { Set-Location -Path $PSScriptRoot } else { Set-Location -Path (Get-Location).Path }
$Pkg = "dev.kidguard"
$Acc = "$Pkg/$Pkg.Acc"

# --- APK ---
if (-not $Apk) {
    foreach ($c in @("kidguard.apk", "..\build\kidguard.apk")) { if (Test-Path $c) { $Apk = $c; break } }
}
if (-not $Apk) {
    Write-Host "[..] Không thấy file kidguard.apk, tải bản mới nhất…"
    $rel = "https://github.com/nikhil-s-archive/kidguard/releases/latest/download"
    $Apk = Join-Path $env:TEMP "kidguard.apk"
    Invoke-WebRequest -UseBasicParsing -Uri "$rel/kidguard.apk" -OutFile $Apk
    # Windows PowerShell 5.1 returns .Content as byte[] for this response: save to a file and read it as text
    $want = $null
    $shaFile = Join-Path $env:TEMP "kidguard-version.json"
    try {
        Invoke-WebRequest -UseBasicParsing -Uri "$rel/version.json" -OutFile $shaFile
        $m = [regex]::Match((Get-Content -Path $shaFile -Raw), '"kidguard\.apk"\s*:\s*"([0-9a-fA-F]{64})"')
        $want = if ($m.Success) { $m.Groups[1].Value.ToLower() } else { $null }
    } catch { $want = $null }
    if ($want -and $want -notmatch '^[0-9a-f]{64}$') { $want = $null }
    if ($want) {
        $got = (Get-FileHash -Algorithm SHA256 -Path $Apk).Hash.ToLower()
        if ($got -ne $want) { Write-Host "LỖI: Sai mã kiểm tra SHA-256 của kidguard.apk (muốn $want, được $got). Dừng."; exit 1 }
        Write-Host "OK Đã kiểm tra SHA-256 của kidguard.apk"
    } elseif ($env:KG_ALLOW_UNVERIFIED -eq "1") {
        Write-Host "[!] Không tải được version.json, bỏ qua kiểm tra vì KG_ALLOW_UNVERIFIED=1."
    } else {
        # fail closed: no checksum = stop, unless KG_ALLOW_UNVERIFIED=1 (you accept installing an unverified APK)
        Write-Host "LỖI: Không tải được version.json nên không kiểm tra được tính toàn vẹn. Dừng."
        Write-Host '→ Thử lại khi có mạng, hoặc truyền file APK đã tải: setup.ps1 kidguard.apk. Chấp nhận rủi ro: $env:KG_ALLOW_UNVERIFIED = "1"'
        exit 1
    }
}

# --- adb (offer to download platform-tools if missing) ---
$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) {
    $dir = Join-Path $env:LOCALAPPDATA "kidguard"
    $local = Join-Path $dir "platform-tools\adb.exe"
    if (-not (Test-Path $local)) {
        Write-Host (T "Máy chưa có adb (công cụ Google để nói chuyện với điện thoại, ~10 MB)." "adb (Google tool to talk to the phone, ~10 MB) is not installed.")
        $ans = Read-Host (T "Tải về $dir ? [y/N]" "Download to $dir ? [y/N]")
        if ($ans -notmatch '^[yY]') { Write-Host (T "Đã huỷ. Cài adb rồi chạy lại." "Cancelled. Install adb and run again."); exit 1 }
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        $zip = Join-Path $dir "pt.zip"
        Invoke-WebRequest -UseBasicParsing -Uri "https://dl.google.com/android/repository/platform-tools-latest-windows.zip" -OutFile $zip
        Expand-Archive -Path $zip -DestinationPath $dir -Force
        Remove-Item $zip -Force
    }
    $adb = $local
}

# Runs adb and returns its output as text (stderr merged, never throws on non-zero exit).
function Adb {
    $old = $ErrorActionPreference; $ErrorActionPreference = "Continue"
    try { $o = & $adb @args 2>&1 | ForEach-Object { "$_" } } finally { $ErrorActionPreference = $old }
    return ($o -join "`n").Replace("`r", "")
}

$devList = (Adb devices) -split "`n" | Select-Object -Skip 1
if (@($devList | Where-Object { $_ -match "\sunauthorized$" }).Count -gt 0) {
    Write-Host (T 'Máy đã cắm nhưng chưa cho phép gỡ lỗi USB: nhìn màn hình điện thoại, bấm "Cho phép" (tick "Luôn cho phép"), rồi chạy lại.' 'Phone is plugged in but USB debugging is not allowed: look at the phone screen, tap "Allow" (tick "Always allow"), then run again.')
    Write-Host (Adb devices)
    exit 1
}
$devs = @($devList | Where-Object { $_ -match "\sdevice$" })
if ($env:ANDROID_SERIAL) { $devs = @($devs | Where-Object { ($_ -split "\s+")[0] -eq $env:ANDROID_SERIAL }) }
if ($devs.Count -ne 1) {
    if ($devs.Count -eq 0 -and -not $env:ANDROID_SERIAL) {
        Write-Host (T "Không thấy máy nào. Kiểm tra lần lượt:" "No phone found. Check, one by one:")
        Write-Host (T '  1. Cáp: dùng cáp có truyền dữ liệu (không phải cáp chỉ sạc), cắm thẳng vào máy tính.' '  1. Cable: use a data cable (not charge-only), plugged straight into the computer.')
        Write-Host (T '  2. Trên máy con: kéo thông báo USB xuống, chọn "Truyền tệp" (File transfer), không chọn "Chỉ sạc".' '  2. On the phone: pull down the USB notification and pick "File transfer", not "Charging only".')
        Write-Host (T '  3. Mở khoá màn hình máy con, giữ màn hình sáng.' '  3. Unlock the phone screen and keep it on.')
        Write-Host (T '  4. Bật Gỡ lỗi USB (Tuỳ chọn nhà phát triển) và bấm "Cho phép" khi máy hỏi.' '  4. Turn on USB debugging (Developer options) and tap "Allow" when the phone asks.')
        Write-Host (T '  5. Windows: cài driver USB của hãng máy (Samsung, Xiaomi, Oppo…), rồi rút cắm lại.' "  5. Windows: install the phone maker's USB driver (Samsung, Xiaomi, Oppo...), then replug the cable.")
        exit 1
    }
    Write-Host (T "Cần đúng 1 máy đã cắm và cho phép gỡ lỗi USB (đang thấy: $($devs.Count)). Nhiều máy: đặt `$env:ANDROID_SERIAL." "Exactly 1 phone with USB debugging allowed is needed (found: $($devs.Count)). Several phones: set `$env:ANDROID_SERIAL.")
    Write-Host (Adb devices)
    exit 1
}

$model = (Adb shell getprop ro.product.model).Trim()
$ver = (Adb shell getprop ro.build.version.release).Trim()
Write-Host (T "[*] Máy đang cắm: $model (Android $ver)" "[*] Phone plugged in: $model (Android $ver)")
if (-not $Yes) {
    $ans = Read-Host (T "Đây là máy của con? [y/N]" "Is this your child's phone? [y/N]")
    if ($ans -notmatch '^[yY]') { Write-Host (T "Đã huỷ." "Cancelled."); exit 1 }
}

# adb shell often exits 0 on failure: run a command, stop if the output looks like an error.
function Chk {
    $o = Adb shell @args
    if ($o -match "Error|Exception|denied|Failure") {
        Write-Host "LỖI: $o"
        # ColorOS blocks adb from granting permissions until "Disable permission monitoring" is on
        if ($o -match "UPDATE_APP_OPS_STATS|MANAGE_APP_OPS_MODES|GRANT_RUNTIME_PERMISSIONS|WRITE_SECURE_SETTINGS") { Write-Host '→ Oppo/Realme/OnePlus (ColorOS): Tuỳ chọn nhà phát triển > bật "Tắt giám sát quyền" (Disable permission monitoring), rồi chạy lại.' }
        Fail
    }
}

# --- app accounts are kept: their apps are turned off during the Device Owner step, then always turned back on ---
$OffFile = Join-Path $env:LOCALAPPDATA "kidguard\apps-off.txt"   # survives a crash / Ctrl-C: the next run turns them on first
$script:Off = @(); $script:ReenableFailed = $false; $script:Basic = ""   # Basic: why Device Owner was refused (set = basic mode)
if ($Basic) { $script:Basic = T "Xoá tài khoản Google, Samsung, Xiaomi trên máy con, rồi chạy lại không có -Basic." "Remove the Google, Samsung or Xiaomi accounts on the child's phone, then run again without -Basic." }
function Reenable {
    if ($script:Off.Count -eq 0) { return }
    $list = @($script:Off); $script:Off = @()
    Write-Host "[*] Bật lại các app đã tắt tạm: $($list -join ' ')"
    for ($i = 0; $i -lt 60; $i++) { if ((Adb shell echo ok) -match "ok") { break }; Start-Sleep -Seconds 2 }   # the phone may still be restarting
    $left = @()
    foreach ($p in $list) {
        $o = Adb shell pm enable $p
        Write-Host $o
        # "Unknown package" = the record is from another phone (one file per computer): nothing to turn on here, not a failure
        if ($o -notmatch "enabled|Unknown package") { $left += $p }
    }
    if ($left.Count -gt 0) {   # keep the record of the ones that failed: the next run turns them on first
        New-Item -ItemType Directory -Force -Path (Split-Path $OffFile) | Out-Null
        Set-Content -Path $OffFile -Value ($left -join " ") -NoNewline
        Write-Host "[!] Chưa bật lại được: $($left -join ' '). Cắm máy rồi chạy lại script này (sẽ bật lại trước), hoặc trên máy: Cài đặt > Ứng dụng, bật các app đó."
        $script:ReenableFailed = $true
    } else {
        Remove-Item $OffFile -Force -ErrorAction SilentlyContinue
    }
}
# Fail: stop the script after turning the apps back on. Ctrl-C: the next run turns them on first (apps-off.txt).
function Fail { Reenable; exit 1 }
trap { Reenable; break }   # a terminating error: apps back on first
if (Test-Path $OffFile) {
    $script:Off = @((Get-Content $OffFile -Raw) -split "\s+" | Where-Object { $_ })
    Write-Host "[!] Lần chạy trước còn app bị tắt tạm, bật lại trước."
    Reenable
    if ($script:ReenableFailed) { exit 1 }
}

Write-Host "[1/8] Cài app"
$r = Adb install -r -g $Apk
if ($r -notmatch "Success") {
    Write-Host "LỖI: $r"
    if ($r -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE") { Write-Host "→ Máy đã có bản KidGuard ký khác. Gỡ app cũ trước (Cài đặt > Ứng dụng > KidGuard > Gỡ), rồi chạy lại." }
    elseif ($r -match "INSTALL_FAILED_USER_RESTRICTED|INSTALL_FAILED_ABORTED") { Write-Host "→ Máy chặn cài qua USB. Xiaomi: bật `"Cài qua USB`" và `"Gỡ lỗi USB (Cài đặt bảo mật)`"; rồi bấm Cho phép trên máy." }
    elseif ($r -match "INSTALL_FAILED_OLDER_SDK") { Write-Host "→ Android của máy quá cũ cho bản KidGuard này." }
    elseif ($r -match "INSTALL_FAILED_INSUFFICIENT_STORAGE") { Write-Host "→ Máy hết bộ nhớ. Xoá bớt ứng dụng/ảnh rồi chạy lại." }
    elseif ($r -match "INSTALL_FAILED_VERSION_DOWNGRADE") { Write-Host "→ Máy có bản KidGuard mới hơn. Gỡ app cũ trước rồi chạy lại." }
    Fail
}

# Accounts block Device Owner. App accounts (authenticator = ordinary app) are kept: turn that app off (its accounts
# stop counting), restart once (Android caches the check until boot), then set Device Owner and turn the apps back on.
# Accounts of system apps (Google, Xiaomi, Samsung, Oppo...) must be removed by hand.
if (-not $script:Basic -and (Adb shell dumpsys device_policy) -notmatch [regex]::Escape("admin=ComponentInfo{$Pkg/$Pkg.Admin}")) {
    $dump = Adb shell dumpsys account
    $accts = @([regex]::Matches($dump, 'Account \{name=([^,}]*), type=([^}]*)\}') | ForEach-Object { [pscustomobject]@{ Name = $_.Groups[1].Value; Type = $_.Groups[2].Value } } | Sort-Object Type, Name -Unique)
    if ($accts.Count -gt 0) {
        $auth = @{}
        foreach ($m in [regex]::Matches($dump, 'AuthenticatorDescription \{type=([^}]*)\}, ComponentInfo\{([^/}]+)/')) { $auth[$m.Groups[1].Value] = $m.Groups[2].Value }
        $third = @((Adb shell pm list packages -3) -split "`n" | ForEach-Object { ($_ -replace "^package:", "").Trim() } | Where-Object { $_ })
        $disable = @(); $remove = @()
        foreach ($a in $accts) {
            $pkg = $auth[$a.Type]
            if (-not $pkg) { continue }   # authenticator not listed: the account is hidden already
            if (($third -contains $pkg) -and ($pkg -match '^[A-Za-z0-9_.]+$')) { if ($disable -notcontains $pkg) { $disable += $pkg } }
            else { $remove += "  - $($a.Name) ($($a.Type))" }
        }
        if ($remove.Count -gt 0) {
            # phone accounts block Device Owner only: set up basic mode now (removing them + running again = Device Owner)
            $script:Basic = "Xoá các tài khoản của điện thoại (Cài đặt > Mật khẩu và tài khoản):`n" + ($remove -join "`n") + "`n  rồi chạy lại. Tài khoản app (Zalo, Facebook…) cứ để nguyên."
            Write-Host "[*] Máy còn tài khoản của điện thoại: cài chế độ cơ bản (không cần xoá tài khoản)."
        }
        elseif ($disable.Count -gt 0) {
            Write-Host "[*] Giữ đăng nhập các app: $($disable -join ' ')"
            Write-Host "    Tắt tạm các app này, khởi động lại máy một lần (khoảng 1 phút), rồi cài tiếp. Sẽ tự bật lại các app."
            New-Item -ItemType Directory -Force -Path (Split-Path $OffFile) | Out-Null
            Set-Content -Path $OffFile -Value ($disable -join " ") -NoNewline
            $script:Off = @($disable)
            foreach ($p in $disable) {
                $o = Adb shell pm disable-user --user 0 $p
                if ($o -notmatch "disabled") { Write-Host "LỖI: không tắt được ${p}: $o"; Fail }
            }
            Start-Sleep -Seconds 14; Adb shell sync | Out-Null   # Android writes the app state to disk ~10 s later: rebooting sooner loses it
            Write-Host "[*] Khởi động lại máy…"
            Adb reboot | Out-Null
            Start-Sleep -Seconds 5; Adb wait-for-device | Out-Null
            $booted = $false
            for ($i = 0; $i -lt 90; $i++) { if ((Adb shell getprop sys.boot_completed).Trim() -eq "1") { $booted = $true; break }; Start-Sleep -Seconds 2 }
            if (-not $booted) { Write-Host "LỖI: máy không khởi động xong sau 3 phút (các app sẽ được bật lại khi máy lên)."; Fail }
            Start-Sleep -Seconds 3
        }
    }
}

$isDo = { (Adb shell dumpsys device_policy) -match [regex]::Escape("admin=ComponentInfo{$Pkg/$Pkg.Admin}") }
if (-not $script:Basic) {
Write-Host "[2/8] Đặt KidGuard làm Device Owner"
# Android 13+ "restricted settings": an APK installed from a browser / file manager may not get device admin or accessibility, even over adb (2026-11-19, set-active-admin -> "Calling identity is not authorized"). adb can lift it; harmless elsewhere.
try { Adb shell appops set $Pkg ACCESS_RESTRICTED_SETTINGS allow | Out-Null } catch {}
$out = Adb shell dpm set-device-owner "$Pkg/.Admin"
# after our restart Android still says "accounts" for up to ~30 s (it re-checks them in the background): try again
for ($i = 0; $i -lt 24; $i++) {
    if (($script:Off.Count -eq 0) -or ($out -notmatch "accounts")) { break }
    Write-Host "    Máy đang kiểm tra lại tài khoản, thử lại sau 5 giây…"
    Start-Sleep -Seconds 5
    $out = Adb shell dpm set-device-owner "$Pkg/.Admin"
}
# a known refusal (accounts / users / another owner / set up already): basic mode needs none of that
if (-not (& $isDo) -and ("$out" -match "accounts|users|already|provisioned")) {
    # the reason is the exception's one-line message, not the stack trace
    $m = [regex]::Match("$out", '[A-Za-z.]*Exception: ([^\r\n]*)'); $script:Basic = if ($m.Success) { $m.Groups[1].Value } else { "$out" }
}
}
if ($script:Basic -and -not (& $isDo)) {
    Write-Host "[2/8] Cấp quyền quản trị thiết bị (chế độ cơ bản)"
    # a refused set-device-owner leaves our admin "being removed" for a moment (measured, Android 13): retry
    for ($i = 0; $i -lt 10; $i++) {
        $o = Adb shell dpm set-active-admin --user current "$Pkg/.Admin"
        if ("$o" -notmatch "being removed") { break }
        Start-Sleep -Seconds 1
    }
    if ("$o" -notmatch "Success") { Write-Host "LỖI: $o"; Fail }
}
elseif (-not (& $isDo)) {
    Write-Host $out
    Write-Host @"

Không đặt được Device Owner. Thường là vì:
  - Máy còn tài khoản: Cài đặt > Tài khoản, xoá hết (Google, Samsung, Xiaomi…), chạy lại.
  - Máy có nhiều người dùng / Không gian thứ hai / Thư mục bảo mật: xoá đi.
  - Xiaomi: bật thêm "Gỡ lỗi USB (Cài đặt bảo mật)" trong Tuỳ chọn nhà phát triển.
  - Đã có app quản lý khác (Device Owner): gỡ nó trước.
"@
    Fail
}

Write-Host "[3/8] Cấp quyền xem thời gian dùng app"
Chk appops set $Pkg GET_USAGE_STATS allow

Write-Host "[4/8] Cấp quyền ghi cài đặt bảo mật"
Chk pm grant $Pkg android.permission.WRITE_SECURE_SETTINGS
# optional (remote phone settings): brightness / screen timeout and Do Not Disturb; old Android may not know them
Adb shell appops set $Pkg WRITE_SETTINGS allow | Out-Null
# "listen around" after an SOS must not ask the child for the mic
Adb shell pm grant $Pkg android.permission.RECORD_AUDIO | Out-Null
Adb shell appops set $Pkg RECORD_AUDIO allow | Out-Null
# Calls card: recent calls + "unknown caller" need the call log and contacts (the Home flavor lacks them: ignored)
Adb shell pm grant $Pkg android.permission.READ_CALL_LOG | Out-Null
Adb shell pm grant $Pkg android.permission.READ_CONTACTS | Out-Null
Adb shell cmd notification allow_dnd $Pkg | Out-Null
Adb shell cmd notification allow_listener "$Pkg/$Pkg.NotifDots" | Out-Null
Adb shell appops set $Pkg SYSTEM_ALERT_WINDOW allow | Out-Null   # bank app reopen (basic mode)
Adb shell appops set $Pkg REQUEST_INSTALL_PACKAGES allow | Out-Null   # self-update without asking (basic mode)
Adb shell appops set $Pkg PROJECT_MEDIA allow | Out-Null   # fast cast auto-setup bundle (AutoGrant.castGrant)
Adb shell appops set --uid $Pkg PROJECT_MEDIA allow | Out-Null   # some OEMs honor only the uid form
Adb shell pm grant $Pkg android.permission.POST_NOTIFICATIONS | Out-Null   # casting foreground-service notice
Adb shell cmd appops set $Pkg RUN_ANY_IN_BACKGROUND allow | Out-Null   # keep casting service alive in background

Write-Host "[5/8] Bật dịch vụ Trợ năng"
$cur = ((Adb shell settings get secure enabled_accessibility_services) -split "`n")[0].Trim()
if ($cur -eq "null") { $cur = "" }
if ((":${cur}:") -notlike "*:${Acc}:*") {
    if ($cur) { $cur = "${cur}:${Acc}" } else { $cur = $Acc }
}
if ($cur.Contains("'")) { Write-Host "LỖI: Danh sách trợ năng có ký tự lạ: $cur"; Fail }
# adb shell re-parses the line on the phone: single-quote the value so "$" in old entries is not expanded
Chk "settings put secure enabled_accessibility_services '$cur'"
Chk settings put secure accessibility_enabled 1

Write-Host "[6/8] Cho chạy nền, không bị tiết kiệm pin"
Chk dumpsys deviceidle whitelist "+$Pkg"

Write-Host "[7/8] Mở app"
Chk am start -n "$Pkg/.MainActivity"
Start-Sleep -Seconds 3

Write-Host "[8/8] Địa chỉ cho bố mẹ"
$ip = ""
if ((Adb shell ip -4 addr show wlan0) -match "inet (\d+\.\d+\.\d+\.\d+)") { $ip = $Matches[1] }
if (-not $ip -and (Adb shell ip route get 1.1.1.1) -match "\bsrc (\d+\.\d+\.\d+\.\d+)") { $ip = $Matches[1] }
if (-not $ip) { $ip = "<IP của máy con>" }
Reenable
Write-Host ""
Write-Host (T "OK Xong. Trên điện thoại bố mẹ (cùng Wi-Fi), mở: http://${ip}:8770" "OK Done. On the parent's phone (same Wi-Fi), open: http://${ip}:8770")
Write-Host (T '-> rồi nhập mã ghép 6 số: màn hình cuối trên máy con hiện mã trong 10 phút (sau đó: giữ nút "Bố mẹ: hiện mã ghép" 5 giây), và đặt PIN trong form ghép.' '-> then type the 6-digit pairing code: the last screen on the child''s phone shows it for 10 minutes (later: hold "Bố mẹ: hiện mã ghép" for 5 seconds), and set a PIN in the pairing form.')
if ($script:Basic -and -not (& $isDo)) {
    Write-Host (T "-> Đã cài CHẾ ĐỘ CƠ BẢN: chặn app bằng Trợ năng, con rành máy có thể lách. Muốn chế độ đầy đủ (Device Owner):" "-> Set up in BASIC MODE: apps are blocked through Accessibility, a tech-savvy child can get around it. For full mode (Device Owner):")
    Write-Host "   $($script:Basic)"
    if (-not ($script:Basic.StartsWith("Xoá") -or $script:Basic.StartsWith("Remove"))) { Write-Host (T "   (máy còn tài khoản / người dùng thứ hai / app quản lý khác: xử lý xong chạy lại)" "   (accounts / a second user / another device manager: fix it, then run again)") }
}
Write-Host (T "-> Giờ có thể đăng nhập lại tài khoản trên máy con." "-> You can now sign in to the phone accounts on the child's phone again.")
# ColorOS: a Recents swipe is a real force-stop (alarms gone, Accessibility turned off)
if ("$(Adb shell 'getprop ro.build.version.opporom; getprop ro.build.version.oplusrom')".Trim()) {
    Write-Host '-> Oppo/Realme/OnePlus (ColorOS): mở Đa nhiệm, kéo thẻ KidGuard xuống để khoá (biểu tượng ổ khoá), và trong Quản lý điện thoại cho KidGuard "Tự khởi chạy" + chạy nền. Vuốt KidGuard khỏi Đa nhiệm trên ColorOS sẽ tắt hẳn app và Trợ năng.'
}
