# Bảng hỗ trợ: chức năng × kiểu cài đặt × đường kết nối

Tra nhanh "chức năng X chạy được ở máy nào, qua đường nào". Chi tiết kỹ thuật ở `docs/protocol.md` (hợp đồng) và
`guard/Features.kt` (nguồn sự thật của cột cài đặt, cũng là thứ trang "Chức năng & quyền" hiển thị). Sửa chức năng nào
thì sửa dòng tương ứng ở đây trong cùng commit.

Cập nhật: 2026-11-10 (sau 4540ee3 / 82d66e2).

## 1. Kiểu cài đặt (máy con)

| Mã | Tên | Cách có | Ghi chú |
|---|---|---|---|
| **DO** | Device Owner | QR lúc máy mới / `setup.sh` / `setup.ps1` / trang cài web / tự cài trên máy (Android 11+). Cần gỡ tài khoản của máy (Google, Samsung, Xiaomi…); tài khoản app được giữ (tắt tạm app, khởi động lại máy một lần) | Mạnh nhất. Chặn bằng hệ thống (suspend app, user restriction) |
| **CB** | Cơ bản | Cài APK, bật Quản trị thiết bị + Trợ năng + Dữ liệu sử dụng (+ vị trí, thông báo, pin). Không cần máy tính. Nhanh nhất (Android 11+, Wi-Fi): màn đầu "Cơ bản: giữ tài khoản" → "Tự cài qua Wi-Fi" (2 bước, máy tự bật hết, giữ mọi tài khoản). Hoặc 4 cách cài bằng adb khi Device Owner bị từ chối (còn tài khoản điện thoại, người dùng thứ hai, app quản lý khác): tự cài cơ bản + WSS trong cùng lượt (v0.9.35) | Chặn bằng Trợ năng (đẩy về Home). Con rành máy vẫn lách được (Safe Mode, tắt Trợ năng) |
| **+WSS** | Cơ bản + quyền ghi cài đặt hệ thống | Cấp 1 lần qua adb: `pm grant dev.kidguard android.permission.WRITE_SECURE_SETTINGS` (setup scripts làm sẵn) | Còn nguyên sau khi tắt Tùy chọn nhà phát triển. `caps.wss` |
| **+adb** | Cơ bản + adb nội bộ | Ghép nối Gỡ lỗi không dây với chính máy 1 lần (Android 11+, Wi-Fi). Có +WSS thì KidGuard tự bật/tắt dev mode quanh mỗi lệnh (`SelfAdb.ensure`) | `caps.adb`. Chạy `pm` như adb shell |
| **Home** | Bản KidGuard Home (`dev.kidguard.home`) | Cài APK riêng | Chỉ launcher, không có phần quản lý |

Kiểm tra trên máy: KidGuard → Thêm → "Tính năng và quyền"; trên trang bố mẹ: Thêm → "Chức năng & quyền".

## 2. Đường kết nối (trang bố mẹ → máy con)

| Đường | Khi nào dùng | Độ trễ lệnh | Giới hạn |
|---|---|---|---|
| **LAN** | Cùng Wi-Fi, trang gọi thẳng máy con `:8770` | Tức thì | Phải cùng mạng. Máy con đổi IP: trang tự thử địa chỉ cũ đã biết (IP mạng nhà, IP Tailscale), rồi (app bố mẹ, 0.9.38) tìm tên máy con trên Wi-Fi (NSD), rồi hỏi relay IP mới; không tìm được thì xem trạng thái / gửi lệnh / lưu luật qua relay (cần máy con đã bật relay; phần relay chỉ trong app bố mẹ) |
| **Tailscale** | Như LAN nhưng qua IP `100.x` của máy con, ở đâu cũng được | Tức thì | Cả hai đầu phải có Tailscale. Với trang bố mẹ nó **là** LAN (cùng `/api/*`), nên mọi thứ "chỉ LAN" đều chạy qua Tailscale |
| **Relay** | Cloudflare Worker, máy con hỏi định kỳ. **Bật mặc định** (relay chung của tác giả) ngay khi ghép nối; tắt hoặc đổi sang relay tự host trong Cài đặt. Relay chỉ trả JSON; trang bố mẹ nằm trên website (`kidguard.nikhil-s-archive.workers.dev/app/`, `/go`). Link `/go` luôn mở được: cùng mạng thì vào thẳng máy con, khác mạng đi qua relay, máy offline thì báo lỗi rõ | Có kết nối WebSocket: lệnh tới gần như ngay (relay đẩy xuống). Mất kết nối WebSocket thì quay về hỏi định kỳ: 3 s khi đang bận, 20 s khi màn hình bật, 60 s khi tắt; lỗi mạng lùi tới 5 phút | Lệnh "tức thời" (khoá, định vị, nhắn, đổ chuông, đánh thức, devOn/Off, cài đặt máy) hết hạn sau 10 phút; lệnh khác giữ 24 h; lệnh phá huỷ chỉ giao 1 lần. Trang chỉ báo "đã gửi", không phải "đã chạy" |
| **Trên máy con** | "Bố mẹ quản lý trên máy này" (trang chạy ngay trên máy con) | Tức thì | Như LAN tới `localhost` |
| **App bố mẹ** | WebView bọc trang, proxy tới LAN hoặc Relay | Theo đường bên dưới | Thông báo đẩy (FCM) chỉ cho máy con dùng Relay |

## 3. Chức năng

Ký hiệu: ✅ chạy · ⚠️ chạy có giới hạn (xem ghi chú) · ❌ không · — không áp dụng.
Cột "Relay": chức năng có đi qua Relay được không (LAN / Tailscale / Trên máy con luôn được trừ khi ghi khác).

### 3.1 Chặn và giới hạn

| Chức năng | DO | CB | +WSS | +adb | Relay | Ghi chú |
|---|---|---|---|---|---|---|
| Giới hạn giờ, lịch, giờ ngủ, nhóm app | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | CB: đẩy về Home bằng Trợ năng (cần Trợ năng + Dữ liệu sử dụng + Quản trị) |
| Thêm giờ luôn có tác dụng (`passUntil`, nút Kết thúc, `unlockEnd`) | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | Duyệt lúc giờ ngủ / lịch / hết giờ: mở N phút rồi khóa lại. Chặn thật và app mới vẫn chặn. CB: như giới hạn giờ (đẩy về Home) |
| Giờ ngủ từng đêm (`bedByDay`) + "+1 phút" (`oneMore`) | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | CB: như giờ ngủ. +1 phút là pass 1 phút cục bộ, một lần mỗi lần khóa |
| Thời khoá biểu = lịch học (`state.timetable`, khoá từng tiết / buổi / ngày qua `ttLock` → `schedules` `tt`) | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | Từ 0.9.80. Con tạo trên Kid Home (bản kid), trang chỉ xem; khoá = lịch thường nên CB như lịch học. Bản Home riêng không gửi |
| Chặn app | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | Như trên. DO chặn cả app mới trước lần mở đầu; CB chặn khi mở |
| Tạm dừng nhạc/video của app bị đẩy ra | — | ✅ | ✅ | ✅ | — | Cần quyền đọc thông báo |
| App ngân hàng (tạm tắt Trợ năng, `accPause`) | ✅ | ❌ | ✅ | ✅ | ✅ | Cần WSS để bật lại. CB: lúc tạm tắt, KidGuard xem app đang mở 2 s/lần, mở app bị chặn thì bật lại ngay. Mở lại app ngân hàng từ nền: DO tự được, CB cần quyền "hiển thị trên ứng dụng khác". Mở từ thông báo thì giữ deep link |
| App báo lỗi vì trợ năng / gỡ lỗi / VPN: máy con hiện cách sửa, trang có nút "Thêm vào danh sách" (`refused`) | ✅ | ❌ | ✅ | ✅ | ✅ | Đọc chữ trong hộp thoại / toast bằng trợ năng: trợ năng phải đang chạy. App ẩn chữ khỏi trợ năng (`accessibilityDataSensitive`) thì không thấy. Danh sách xuất / nhập được trên trang (Luật → App không mở được). |
| Mở gấp app (con tự mở app không chạy khi bật bảo vệ, `urgentOpen`) | ✅ | ❌ | ✅ | ✅ | ✅ | Như "App ngân hàng": cần WSS. 2 lần/ngày, tối đa 30 phút, chỉ khi app đang mở; không cho app bị chặn, trình duyệt, launcher, cửa hàng app, Cài đặt. Bố mẹ được báo ngay (sự kiện `urgent`, quan trọng). |
| App ngân hàng: tạm tắt VPN (`vpnPause`) | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | Chỉ tắt được Tailscale. DO: gỡ tạm cả "VPN luôn bật" rồi đặt lại. CB: "VPN luôn bật" đặt trong Cài đặt thì không gỡ được (trang báo `vpnStuck`). Trong lúc tắt không vào qua Tailscale; relay vẫn chạy. |
| Dọn máy (ẩn app cài sẵn) | ✅ | ❌ | ❌ | ✅ | ✅ | +adb: `pm disable-user`, chỉ trên Wi-Fi |
| Xoá dữ liệu app (`clearData`) | ✅ (API 28+) | ❌ | ❌ | ✅ | ✅ | |
| Cài / gỡ app từ xa (`apkInstall`, `appRemove`) | ✅ im lặng | ⚠️ | ⚠️ | ✅ im lặng | ✅ im lặng | DO: PackageInstaller. +adb: `pm install -r` / `pm uninstall --user 0`. Không adb: hộp thoại hệ thống, con bấm OK (cần quyền nền + "cài app không rõ nguồn"). Không chạy ở Home |
| Mở trang Play của app (`appGet`) | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | Con tự bấm Cài; cần quyền mở app từ nền |
| Xoá cache mọi app (`clearCache`) | ⚠️ | ❌ | ❌ | ✅ | ✅ | Cần adb riêng của KidGuard ở cả 2 chế độ (`pm trim-caches`); không xoá cache từng app được |
| Sức khoẻ máy: điểm + kiểm tra (`state.health`) | ✅ | ✅ | ✅ | ✅ | — | Không cần adb. Thiếu giá trị nào thì bỏ kiểm tra đó (vd. "chặn cài ngoài" chỉ có ở Device Owner) |
| Hạn chế app chạy nền (`bgLimit` / `bgRestore`) | ⚠️ | ❌ | ❌ | ✅ | ✅ | Cần adb riêng của KidGuard (`cmd appops RUN_ANY_IN_BACKGROUND`); release trả lại |
| Con tự dọn cache (`kidClean`) | ⚠️ | ❌ | ❌ | ✅ | ✅ | Chỉ `clearCache`, 10 phút/lần; cần adb riêng như trên |
| Chặn cài app, chặn gỡ lỗi USB | ✅ | ❌ | ❌ | ❌ | ✅ | |
| Chống gỡ KidGuard | ✅ | ⚠️ | ⚠️ | ⚠️ | — | CB: Quản trị thiết bị + Trợ năng đóng các trang gỡ/tắt. Safe Mode vẫn lách |

### 3.2 Mạng, vị trí, giờ

| Chức năng | DO | CB | +WSS | +adb | Relay | Ghi chú |
|---|---|---|---|---|---|---|
| DNS an toàn (Private DNS) | ✅ | ❌ | ✅ | ✅ | ✅ | +WSS: ghi `Settings.Global`, tự sửa lại nếu con đổi. Tắt DoH của Chrome/Edge chỉ DO |
| Chặn cuộc gọi lạ / số ẩn + danh sách cuộc gọi | ✅ | ✅ | ✅ | ✅ | ✅ | Android 10+ (dưới: chỉ danh sách). Cần role CALL_SCREENING: tự cấp qua adb của máy (`cmd role add-role-holder`), không có adb thì bé chạm 1 lần. DO tự cấp quyền danh bạ + nhật ký cuộc gọi; basic: 4 cách cài cấp qua adb, không có adb thì bố mẹ bấm Sửa, con chạm Cho phép 1 lần. Không có bản Home |
| Trợ lý AI (mã riêng `aiToken`, MCP) | ✅ | ✅ | ❌ | ❌ | ✅ | Chỉ đọc, đổi giới hạn, khoá, đổ chuông, nhắn; không đổi PIN/bảo vệ, không gỡ. Phone + relay đều chặn. Mã tạo ở trang (cần PIN) |
| Chặn VPN, chặn chế độ máy bay | ✅ | ❌ | ❌ | ❌ | ✅ | |
| Chặn trang web, tắt ẩn danh (`webBlock`, `noIncognito`) | ✅ | ❌ | ❌ | ❌ | ✅ | Chỉ Chrome/Edge (cấu hình quản lý). Trình duyệt khác bỏ qua: trang liệt kê (`webOther`) và cho chặn app đó |
| Con xin mở trang web (Chia sẻ → KidGuard, yêu cầu `web`) | ✅ | ✅ | ✅ | ✅ | ❌ | Gửi được ở mọi kiểu; đồng ý chỉ có tác dụng khi có luật trang web (DO) |
| Khoá máy theo tài khoản Google sau khi khôi phục (`frpIds`) | ✅ (Android 11+) | ❌ | ❌ | ❌ | ✅ | Cần ID số của tài khoản Google (không phải email). Sai ID = máy có thể khoá vĩnh viễn sau khi reset. |
| Vị trí, lịch sử, vùng an toàn | ✅ | ✅ | ✅ | ✅ | ✅ | Cần quyền vị trí (cả nền) |
| Vùng theo Wi-Fi ("Dùng Wi-Fi của nơi này": nối đúng BSSID đã lưu = đang ở vùng, không cần GPS; mất Wi-Fi không báo rời) | ✅ | ✅ | ✅ | ✅ | ✅ | Đọc BSSID cần quyền vị trí + bật vị trí (Android 10+; không cần NEARBY_WIFI_DEVICES). Device Owner tự cấp quyền; Cơ bản: con/bố mẹ cấp thủ công (cả "luôn cho phép" để đọc khi tắt màn hình). Chưa thử trên máy thật |
| Báo khi con đi quá nhanh (luật `speedAlert` 40/60/80 km/h: tốc độ GPS đo trực tiếp, 3 lần đo tốt liên tiếp, tối đa 1 báo / 30 phút) | ✅ | ✅ | ✅ | ✅ | ✅ | Cần quyền vị trí (cả nền) và lưu đường đi bật; chỉ báo, không chặn. Chưa thử trên máy thật |
| Lịch sử pin (biểu đồ 2 ngày: tụt bao nhiêu, lúc nào sạc; bấm ô Pin ở "Điện thoại của con") | ✅ | ✅ | ✅ | ✅ | ✅ | Không cần quyền. Máy tắt / KidGuard bị dừng = đường bị ngắt. Cần máy con từ 0.9.79 |
| Chuyển sang máy bố mẹ mới (1 mã QR cho mọi bé), sao lưu ra file có mật khẩu | ✅ | ✅ | ✅ | ✅ | ✅ | Mã QR: chỉ bé có nối relay (bé chỉ nối trong nhà: dùng file). File chứa mã truy cập, khoá AES bằng mật khẩu riêng; mở trong app bố mẹ hoặc trang https |
| Quy tắc: lưu ra file, nhập lại, chép từ bé khác | ✅ | ✅ | ✅ | ✅ | ✅ | Không có PIN / mã truy cập trong file; tạm dừng, giờ thưởng, chế độ đang chạy của bé được giữ |
| Nhật ký (sự kiện + dòng nhật ký, 90 ngày, xem theo ngày) | ✅ | ✅ | ✅ | ✅ | ✅ | Máy con lưu SQLite 90 ngày; LAN `GET /api/logday`, Relay hỏi theo ngày (trễ ≤ ~1 phút). Máy/worker cũ: chỉ 50 dòng gần nhất |
| Thống kê màn hình nhiều ngày (lưu mãi trên máy con; `GET /api/stats`, relay hỏi theo khoảng ngày) | ✅ | ✅ | ✅ | ✅ | ✅ | Cần quyền truy cập sử dụng (UsageStats); ngày trước khi cài chỉ có những gì Android còn giữ (~7-10 ngày). Cần kid 0.9.85 |
| Mở khoá máy mỗi ngày + dùng sớm nhất / muộn nhất sau giờ ngủ (tab Báo cáo, `unl` trong `/api/stats`, kid 0.9.90) | ✅ | ✅ | ✅ | ✅ | ✅ | Cần quyền truy cập sử dụng; Android 9+ (KEYGUARD_HIDDEN, máy không khoá màn hình đếm lần bật màn hình); ngày cũ chỉ có những gì UsageStats còn giữ |
| Báo khi dùng bất thường (app gấp 3 lần TB 7 ngày và ≥ 60 phút, hoặc app mới cài dùng > 30 phút; luật `unusualAlert`) | ✅ | ✅ | ✅ | ✅ | ✅ | Cần quyền truy cập sử dụng; mỗi app 1 lần/ngày; chỉ báo, không chặn |
| Báo khi con mở app đã chọn (luật `watchApps`, kid 0.9.90) | ✅ | ✅ | ✅ | ✅ | ✅ | Cần quyền truy cập sử dụng; lần đầu mỗi ngày, kiểm mỗi 10 giây (mở < 10 giây có thể sót); chỉ báo, không chặn |
| Giữ vị trí luôn bật | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | +WSS: ghi `location_mode`, chưa kiểm trên Android 10+. Cơ bản không adb: không bật lại được, máy nhắc con (màn hình toàn màn mỗi 2 phút, hoãn 10 phút tối đa 3 lần/ngày, + thông báo không vuốt được) + báo bố mẹ (0.9.56) |
| Chỉ đường tới con (Google Maps, tab Vị trí) | ✅ | ✅ | ✅ | ✅ | ✅ | cần vị trí máy con; mở app/web Google Maps chỉ đường |
| Khoá đổi giờ | ✅ | ⚠️ | ✅ | ✅ | — | CB: Trợ năng đóng trang Ngày & giờ. +WSS: bật lại giờ tự động |
| Tailscale tự cài + tự đăng nhập | ✅ | ❌ | ❌ | ❌ | ❌ | **Chỉ LAN**: khoá Tailscale không bao giờ nằm trong hàng đợi Relay. Tắt (`tailscaleOff`) thì qua Relay được. Máy CB tự cài Tailscale bằng tay vẫn dùng đường Tailscale được |

### 3.3 Điều khiển từ xa

| Chức năng | DO | CB | +WSS | +adb | Relay | Ghi chú |
|---|---|---|---|---|---|---|
| Khoá màn hình | ✅ | ✅ | ✅ | ✅ | ✅ | CB dùng force-lock của Quản trị thiết bị |
| Trò chuyện bố mẹ ↔ con (sheet "Nhắn", con trả lời từ ô "Nhắn bố mẹ" hoặc nút "Trả lời") | ✅ | ✅ | ✅ | ✅ | ✅ | Văn bản, 100 tin gần nhất lưu trên máy, 30 tin trong state; "Xem tin cũ hơn" kéo thêm (LAN `/chat`, relay `chatPull`), "Xoá lịch sử chat" (`chatClear`, con không xoá được); launcher của con (không phải Home): ô "Nhắn bố mẹ" trong trung tâm điều khiển + widget Lời nhắn bố mẹ, chấm đỏ khi có tin chưa đọc. Bố mẹ gửi = lệnh `message` (relay: hết hạn sau 10 phút); tin của con thành sự kiện `chat` → thông báo app bố mẹ. Telegram không chuyển tiếp. Bản Home không có. Đính kèm (ảnh, video, ghi âm, file; con chụp/quay/ghi âm ngay trong chat, bộ sưu tập "Ảnh & file", xoá từng file `chatFileDel`, ảnh nhỏ xem trước `?thumb=1` / `fileUp thumb`): lưu vĩnh viễn trong Pictures/Download KidGuard của máy con (không giới hạn, giữ lại khi gỡ quản lý); cần micro để ghi âm (Device Owner cấp sẵn), qua relay tối đa 50 MB/file, 100 file/ngày |
| Ghi chú nổi (lệnh `note`: bố mẹ ghim chữ / danh sách tick / ảnh / video / trang web lên màn hình con; con tự tạo ghi chú trong "Ghi chú nổi") | ✅ | ✅ | ✅ | ✅ | ✅ | Cần Trợ năng (cửa sổ nổi, không thêm quyền); không có Trợ năng thì ghi chú chỉ lưu. Bản Home: chỉ ghi chú của con, hiện trong thẻ Ghi chú của trang Hôm nay. Ẩn khi khoá màn hình và dưới thẻ chặn. Ảnh/video bố mẹ gửi qua "File" trước, trang web phải qua luật web |
| Định vị ngay, nhắn tin, đổ chuông, đánh thức | ✅ | ✅ | ✅ | ✅ | ✅ | Relay: hết hạn sau 10 phút |
| Xem màn hình + điều khiển | ✅ | ✅ | ✅ | ✅ | ✅ | Android 11+, cần Trợ năng. Quyền chiếu nhanh được tự cài (gói `PROJECT_MEDIA` + overlay + thông báo + pin, `AutoGrant.castGrant`: lúc cài đặt, tự sửa mỗi 30 phút / khi bắt đầu chiếu / nút Fix của bố mẹ) thì chiếu H.264 qua MediaProjection nhanh (mục tiêu 15-30 khung/giây), tắt Tuỳ chọn nhà phát triển vẫn xem được, không hỏi lại mỗi lần nếu hãng máy giữ app-op; chưa có adb trên máy thì Fix mở màn hình cài đặt có hướng dẫn; không có quyền đó thì tự adb `screenrecord`, rồi ảnh JPEG Trợ năng (~3 khung/giây qua relay, LAN nhanh hơn). Nút Ghi lại (camera trực tiếp cũng có) quay video ngay trên trình duyệt bố mẹ, máy con không cần bản mới |
| **Nghe xung quanh** | ✅ | ✅ | ✅ | ✅ | ✅ | LAN / Tailscale: luồng HTTP. **Relay** (từ 0.9.28): WebRTC chỉ âm thanh (tín hiệu qua relay như Gọi video, âm đi thẳng hoặc qua TURN), Opus mono ~24 kbps, con không phải bấm gì, vẫn có tiếng bíp + thông báo. Tối đa 10 phút. Cần quyền micro; mất vài giây đến ~45 giây nếu máy con đang ngủ. Không có trong bản Home |
| **Gọi video** (bố mẹ gọi con) | ✅ | ✅ (cần +adb để tự cấp camera, không thì bật quyền camera/micro tay 1 lần) | ✅ | ✅ | ✅ | Relay, hoặc LAN / Tailscale khi máy con có app 0.9.72+ (tín hiệu qua relay hoặc thẳng tới máy con `/api/call`; hình/tiếng luôn đi thẳng giữa 2 máy). Trang LAN http không mở được camera của bố mẹ: dùng app bố mẹ hoặc trang relay https. Con luôn tự bấm Nghe. Không có trong bản Home. 320x240, ~150 kbps |
| Chụp ảnh người nhập sai PIN (trang quản lý trên máy) | ✅ | ✅ | ✅ | ✅ | ✅ | DO tự cấp quyền camera; CB: bố mẹ cho phép 1 lần sau khi mở đúng PIN. Không có trong bản Home. Relay: tải qua kênh file |
| Chế độ thất lạc (`lostOn`) | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | DO: `lockNow` mỗi lần mở máy, lời nhắn + số trên màn hình khóa. CB: thẻ phủ toàn màn hình (Safe Mode vẫn lách). Cả hai: định vị 5 phút/lần, đổ chuông 5 phút mỗi 15 phút. Telegram `/lost` |
| Tóm tắt buổi tối (`/digest` Telegram, thông báo app phụ huynh) | ✅ | ✅ | ✅ | ✅ | ❌ | Mặc định tắt. Giờ ngủ "giữ đúng" cần quyền xem mức dùng. Qua LAN/Tailscale/relay đều được (app phụ huynh cần lấy được trạng thái buổi tối) |
| Bot Telegram (/status, /report, /mode, /bonus, /lock, /block, /locate, /screen, /rec, /snap, /clip, file…) | ✅ | ✅ | ✅ | ✅ | ⚠️ | Cần internet trên máy con, không cần relay/LAN. /screen cần Trợ năng (Android 11+), /rec cần quyền micro, /lock cần Quản trị thiết bị. /snap (ảnh) và /clip (video có tiếng 5–30 giây) cần bật "camera theo yêu cầu" (`watch.cam`) + quyền camera; chế độ cơ bản: màn hình máy con phải sáng (DO thì /clip chạy cả khi tắt màn hình); /clip không có quyền micro = video không tiếng |
| Gửi lỗi cho nhà phát triển (Thêm › Gửi lỗi, cả trang quản lý trên máy) | ✅ | ✅ | ✅ | ✅ | ✅ | Máy con tự gửi tới worker `tvr-census` (cần internet). Không có trong bản KidGuard Home (không có Guard) |
| Tự gửi crash cho nhà phát triển (lần mở app sau khi crash) | ✅ | ✅ | ✅ | ✅ | ✅ | Worker `tvr-census` `/v1/crash` (cần internet, chờ tới lần có mạng). Có cả bản KidGuard Home (`v` thêm `-home`) |
| Gửi/nhận file | ✅ | ✅ | ✅ | ✅ | ⚠️ | LAN tới 200 MB/file; Relay tới 50 MB/file, 8 file / 100 MB, giữ 1 h, hạn mức 300 MB + 30 file / 24 h mỗi con; màn "File với bố mẹ" trên máy con (bản kid) |
| Khởi động lại máy | ✅ | ❌ | ❌ | ❌ | ✅ | |
| Bật/tắt Tùy chọn nhà phát triển (`devOn`/`devOff`) | ✅ | ❌ | ✅ | ✅ | ✅ | Cần WSS. Không chạy khi bật luật "chặn gỡ lỗi" |
| Lệnh adb từ xa (`adbShell`, Cài đặt › Lệnh adb) + mở cổng 5555 (`adbTcp`) | ✅* | ✅* | ✅* | ✅ | ✅ | *Cần adb trên máy đã ghép (Android 11+, WSS, Wi-Fi). Cần PIN mỗi lệnh. Không qua Telegram |
| Tự cấp lại quyền thiếu (usage, thông báo, pin, vị trí) | – | ✅* | ✅* | ✅ | – | *Khi đã ghép adb trên máy; 30 phút/lần, lùi 6 giờ nếu máy hãng chặn |
| Nút "Sửa" khi máy con mất quyền (`fixPerms`, thẻ "N thứ đang tắt") | – | ⚠️ | ⚠️ | ✅ | ✅ | DO: tự cấp vị trí + thông báo (DPM); Trợ năng tự bật lại khi có WSS; còn lại qua adb trên máy nếu đã ghép. Phần còn thiếu: mở đúng màn hình Cài đặt trên máy con (DO / quyền hiển thị trên app khác mở được từ nền) + thông báo bấm để mở; CB vẫn cần con chạm. Không phát hiện được trang tự khởi động của hãng (OEM); thẻ "Cài đặt máy: cần làm" (`OemSteps`) liệt kê bước theo hãng, đọc lại được pin, Auto Blocker, cài đặt bị hạn chế |
| Cài đặt máy (âm lượng, độ sáng, hẹn giờ tắt màn hình, Không làm phiền) | ✅ | ⚠️ | ⚠️ | ⚠️ | ✅ | Âm lượng luôn được; độ sáng/hẹn giờ cần quyền "sửa cài đặt hệ thống"; Không làm phiền cần quyền DND (cài qua adb tự cấp; Device Owner cài bằng QR không có adb thì con phải bật tay từ trung tâm điều khiển). Bảng đủ các quyền: `docs/permissions.md` |
| Tự cập nhật KidGuard | ✅ im lặng | ⚠️ | ⚠️ | ⚠️ | ✅ | CB: tải và kiểm tra sẵn, con phải bấm cài |
| Đổi relay (`relay`) | ✅ | ✅ | ✅ | ✅ | ❌ | **Chỉ LAN**: đổi chính đường relay |
| Mỗi bố mẹ một token relay riêng có tên, mời bằng mã 1 lần, trình duyệt nhập PIN mỗi 12 giờ (protocol "Parents") | ✅ | ✅ | ✅ | ✅ | ❌ | Chỉ relay. Kiểm tra PIN trên relay cần máy con bản mới (gửi `pv`); máy cũ: người đầu tiên vào bằng link, người sau phải được mời |
| Ghép nối máy bố mẹ bằng mã | ✅ | ✅ | ✅ | ✅ | ✅* | *"Ghép từ xa" (mã trên màn hình máy con, màn hình phải sáng): máy chưa có bố mẹ, hoặc (0.9.58) máy đã ghép đang dùng relay mặc định (mã mở bằng "Ghép thêm máy bố mẹ" + PIN). QR "Ghép luôn với tôi" (qr.html): máy chưa có bố mẹ. Máy dùng relay riêng / tắt relay: LAN hoặc lời mời |
| Gỡ quản lý (`release`), huỷ ghép nối | ✅ | ✅ | ✅ | ✅ | ✅ | Lệnh phá huỷ: giao 1 lần |

### 3.4 Thông báo cho bố mẹ

| Chức năng | LAN | Relay | Ghi chú |
|---|---|---|---|
| SOS, xin thêm giờ (hiện trên trang) | ✅ | ✅ | |
| Đẩy thông báo tức thì (FCM) tới app bố mẹ | ❌ | ✅ | Cần secret `FCM_SA` trên worker |
| Thông báo trên máy con hiện ở app bố mẹ (0.9.74, luật `watch.notif`, cài đặt app "Hiện thông báo trên máy của con", mặc định bật) | ⚠️ | ✅ | Relay: vài giây khi màn con tắt, ≤ 20 s khi bật (FCM `nf` không chứa chữ, app đọc `state?nf=`). LAN không relay: chỉ lần kiểm tra nền ~15 phút. Một thông báo im lặng mỗi con, 6 dòng mới nhất. Dòng có từ khoá không lặp lại (đã có cảnh báo `word`). Thông báo bị giữ (giờ tập trung) không được chuyển |
| Widget màn hình chính của app bố mẹ (còn bao lâu / Khoá / Tạm tắt / Giờ ngủ, thấy lần cuối, nút Khoá và +15 phút; tối đa 3 con) | ✅ | ✅ | Số liệu lấy từ lần kiểm tra nền ~15 phút (và app mở, đẩy tin), nên có thể cũ vài phút. Nút gửi lệnh `lock` / sửa luật `bonus`, giống nút thông báo; con LAN đi relay khi bố mẹ ở xa. Chỉ app bố mẹ, không có ở trang web |
| Bot Telegram trên máy con (xem, điều khiển, báo) | ✅ | ✅ | Không phụ thuộc LAN/relay: máy con tự nối Telegram. Trang chỉ dùng để dán token + lấy mã liên kết. (Legacy: báo qua bot của worker, `TG_BOT`, trang không dùng nữa: cách cũ, trang không còn dùng) |
| Báo mất kết nối | ⚠️ | ✅ | App bố mẹ kiểm tra định kỳ. Chữ "offline từ HH:mm", tự gỡ khi máy về, bỏ qua giờ ngủ của con |
| Biên nhận lệnh ("Đã chạy HH:mm" / lý do từ chối / "Hết hạn") | ❌ | ✅ | Chỉ relay (máy con giữ 10 kết quả cuối `done`, worker giữ `expired`). LAN trả kết quả ngay trong phản hồi |
| Kết nối đồng hồ Amazfit bằng mã 6 số (Cài đặt › Đồng hồ, `POST /c/<id>/watch`) | ❌ | ✅ | Cần relay bật cho bé đó (kể cả máy con ghép qua LAN: trang gọi relay của nó). Không cần phiên bản máy con mới: chỉ worker + trang. Đồng hồ dùng chung token relay của máy con |
| Bản đồ vị trí của con trên đồng hồ Amazfit (trang "Vị trí": ô OSM 2x2, zoom 13-18, vòng vùng an toàn) | ❌ | ✅ | Qua relay như đồng hồ; cần điện thoại bố mẹ có mạng (tải ô bản đồ OpenStreetMap), lỗi thì chỉ hiện chữ. Chưa đo trên đồng hồ thật |
| Sức khoẻ thông báo (lần kiểm tra cuối, Gửi thử, pin, đã đăng ký đẩy) | ❌ | ✅ | Chỉ app bố mẹ (Android) |
| Mức báo (tất cả / quan trọng / chỉ SOS) | ✅ | ✅ | Telegram `/quiet` từng người; app bố mẹ có kênh sos / requests / info / offline |
| Thiết lập 4 bước sau khi ghép (`wizard.js`; mở lại ở Cài đặt "Thiết lập lại từ đầu") | ✅ | ✅ | Trang bố mẹ, mọi trình duyệt / app. Lưu một lần ở "Xong" |
| Quét QR thêm máy con, QR mời phụ huynh còn lại | ❌ | ✅ | Chỉ app bố mẹ (Android; quét bằng Google code scanner, thiếu Play services thì nhập tay). Trình duyệt không có nút quét |

### 3.4b Theo dõi nội dung (luôn báo cho con, `guard/Monitoring.kt`)

| Chức năng | DO | CB | +WSS | +adb | Relay | Ghi chú |
|---|---|---|---|---|---|---|
| Báo cho con biết bố mẹ xem được gì (dòng trong thông báo KidGuard, thông báo khi bật, màn "Bố mẹ xem được gì") | ✅ | ✅ | ✅ | ✅ | — | Không có cách tắt. Bản Home không có. Thông báo thường trực nằm ở kênh mức thấp: con tắt kênh trong Cài đặt thì mất dòng này, còn thông báo khi bật và màn hình thì không |
| Thông báo của con gửi cho bố mẹ (tự gửi cùng đồng bộ, lọc theo app / từ khoá; cũ hơn thì kéo theo yêu cầu) | ✅ | ✅ | ✅ | ✅ | ✅ | Cần quyền truy cập thông báo (con bật tay, hoặc adb/AutoGrant). Chỉ phần hiện trong thông báo, không có nội dung ẩn. Hàng đợi 50 trong RAM, mất khi máy khởi động lại. Không có trong bản Home |
| Cảnh báo từ khoá (thông báo và SMS có từ khoá) | ✅ | ✅ | ✅ | ✅ | ✅ | Cùng nguồn thông báo; chỉ gửi tin có từ khoá |
| Chụp ảnh theo yêu cầu (camera trước/sau, flash, cỡ, chờ 0-5 giây; con được báo mỗi lần) | ✅ | ✅ (tự cấp quyền camera qua adb của app; không có adb: bố mẹ bấm Sửa, con chạm Cho phép 1 lần) | ✅ | ✅ | ✅ | Màn hình phải đang sáng; flash trước = màn hình trắng ≤ 2 giây (cửa sổ của KidGuard, không cần quyền vẽ đè); không có ở bản Home |
| Xem camera trực tiếp (1 chiều, camera trước/sau, đổi giữa chừng, kèm tiếng tuỳ chọn, tối đa 10 phút; con thấy thông báo suốt lúc xem) | ✅ (cả khi màn hình tắt) | ✅ chỉ khi màn hình máy con đang sáng (Android 11+ chặn camera chạy nền; mở 1 cửa sổ trong suốt để bắt đầu) | ✅ | ✅ (tự cấp quyền camera) | ✅ | Từ app 0.9.71 qua relay; từ 0.9.72 cả LAN / Tailscale không cần relay (trang http cũng xem được: chỉ nhận hình); cùng công tắc với chụp ảnh theo yêu cầu; không có ở bản Home; chưa thử trên máy thật |
| Lịch sử ảnh đã chụp (mọi ảnh giữ trên máy bé, không giới hạn, kể cả lần lỗi; xem lưới theo ngày, xem lớn, tải, xoá) | ✅ | ✅ | ✅ | ✅ | ✅ | Cần rule chụp ảnh. Cả LAN và Relay (thumb qua kênh file). Chỉ bản kid |
| Lịch sử nghe xung quanh + ghi âm (ghi ngay trên trình duyệt/máy bố mẹ, không lưu trên máy bé) | ✅ | ✅ | ✅ | ✅ | ✅ | Trình duyệt cần MediaRecorder + captureStream (Chrome/Edge/Firefox; Safari cũ thì chỉ có lịch sử, không ghi) |
| Xoá hàng loạt (chat, Ảnh & file, tab Files, ảnh chụp, bản ghi nghe; chọn theo ngày, một lệnh một danh sách id) | ✅ | ✅ | ✅ | ✅ | ✅ | Bé chỉ xoá được tệp trong thư viện của bé, không xoá tin nhắn |
| Đọc tin nhắn SMS (kéo theo yêu cầu, mới nhất trước) và cảnh báo từ khoá từ SMS | ✅ | ⚠️ (xin quyền qua adb của app; không có adb: bố mẹ bấm Sửa, con chạm Cho phép — chưa thử, Android 10+ có thể chặn hộp thoại với app cài ngoài; không được thì chỉ có nội dung thông báo SMS) | ⚠️ | ✅ | ✅ | Cần quyền READ_SMS; không có ở bản Home; không gồm app chat (đã có ở thông báo); ghi âm cuộc gọi không làm |

### 3.5 Launcher (màn hình chính của con)

| Chức năng | DO | CB | Home | Ghi chú |
|---|---|---|---|---|
| Có trong danh sách màn hình chính | Khi luật bật | Luôn có | Luôn có | CB: chỉ ẩn khi crash liên tục hoặc đã gỡ quản lý |
| Ép làm màn hình chính, con không đổi được | ✅ | ⚠️ | ❌ | `launcherLock` (basic: Trợ năng đóng trang "Màn hình chính" + đưa launcher khác về KidGuard, adb tự đặt lại mặc định nếu có; lách được bằng Safe Mode / tắt Trợ năng) |
| Chỉ hiện app được phép, đồng hồ thời gian còn lại | ✅ | ✅ | — | Bản Home không có phần quản lý |
| Chấm thông báo, lịch sử + thống kê thông báo (chỉ con xem) | ✅ | ✅ | ✅ | Cần quyền đọc thông báo. Lịch sử: giữ 7 / 30 / 90 ngày, không gửi đi đâu. Nút "Cài đặt" (tắt app / từng hạng mục) mở cài đặt máy: tắt khi bố mẹ khoá Cài đặt. Giữ thông báo của 1 app (gom 8h/12h/18h, tạm im 1 giờ / đến 7h) bằng snooze của Android; cuộc gọi, báo thức không bao giờ bị giữ. Bấm lâu icon: phút dùng hôm nay, còn bao lâu, số thông báo |
| Thẻ "Tuần này của bạn" trên trang Hôm nay | ✅ | ✅ | — | Bản `kid` thôi, Home không có. Từ `Usage.range` 7 ngày + chuỗi danh sách; ẩn khi chưa có gì để khen |
| Ẩn Tailscale | Khi KidGuard quản lý Tailscale | Khi KidGuard quản lý Tailscale | Không ẩn | |
| Tự bật lại Tailscale khi bị tắt / bị dọn | ✅ (+ VPN luôn bật) | ✅ | Không | Công tắc "Giữ Tailscale luôn bật" (luật `tsKeep`, mặc định tắt; Tailscale do KidGuard cài thì luôn giữ). Gửi lệnh kết nối cho Tailscale; nếu vẫn rớt thì mở Tailscale 1 lần khi đang ở màn home. Bị "buộc dừng" thì phải chờ bước mở. Máy CB cần quyền "hiển thị trên app khác" cho bước mở |

## 4. Tóm tắt "chỉ LAN" (gồm cả Tailscale và Trên máy con)

1. **Cài Tailscale** (`tailscale`): khoá đăng nhập không được nằm trên server.
2. **Đổi relay** (`relay`): token mới không đi qua chính relay cũ.
3. **Ghép nối bằng mã** (`/api/pair`).

Mọi thứ khác (luật, trạng thái, lệnh trong danh sách `CMDS` của worker, xem màn hình, file ≤ 50 MB) đi qua Relay được,
chỉ chậm hơn (xem bảng 2).
