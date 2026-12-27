# MiniMeeting — Flutter Web và backend dùng chung

## Kiến trúc và kế hoạch triển khai

Khảo sát source hiện tại xác nhận Java 21/JavaFX, auth TCP/TLS, signaling TCP/TLS độc lập,
MySQL, Go/Pion SFU với VP8/Opus và SDP hoàn chỉnh, không dùng trickle ICE.
`MeetingHandler`, `RoomService`, `VideoCoordinator`, `AuthService` và `FileTransferService`
là nguồn nghiệp vụ chung. Không cần migration mới cho web; các bảng và migration mà bản
desktop hiện tại cần vẫn phải có sẵn. Server không tự tạo/sửa schema.

1. Kiểm chứng Chromium ↔ Pion ↔ các lớp media native JavaFX bằng nguồn tổng hợp.
2. Thêm HTTPS cho auth/OTP và API phòng; dùng nguyên session token và service hiện tại.
3. Thêm WSS vào cùng vòng đời connection của signaling; dựng Flutter account/lobby/meeting.
4. Tích hợp media, chat, danh sách thành viên, duyệt vào phòng và điều khiển host.
5. Dùng chung file service, phục hồi kết nối, kiểm thử responsive và tài liệu vận hành.

```text
Flutter Web ── HTTPS :9443 ── ApiServer ── ApiRouter ── Controllers ── Services ── MySQL
            ├─ WSS :9444 ─── WebSignalServer ── SignalingServer / MeetingHandler
            └─ WebRTC ──── Cá nhân qua P2P hoặc TURN, các phòng khác qua Go/Pion SFU

JavaFX ── TCP/TLS :8443/:8444 ── các service/connection nói trên
       └─ TCP/TLS :9001 ──────── FileTransferService / storage dùng chung với HTTPS
```

`server.web.WebGateway` khởi tạo các kết nối từ cấu hình `web.*` hiện có.
`server.api.ApiRouter` điều phối các yêu cầu `/api/` đến `server.api.controllers`.
`server.api.middleware` kiểm tra Origin, phiên đăng nhập và giới hạn yêu cầu.
`server.api.websocket.WebSignalServer` nhận WSS tại `/signaling`.
`server.web.StaticFileHandler` phục vụ bản build Flutter trên cùng cổng HTTPS.

`web.enabled=true` là mặc định. Các lệnh `start-server.ps1` và `start-meeting-server.ps1` chuẩn bị web qua `start-web-meeting-server.ps1`; dùng `-SkipWebBuild` khi đã có bản build. Cập nhật đồng thời JavaFX, backend và Flutter Web. Cả hai client dùng **Gửi tệp** và WebRTC DataChannel cho từng người nhận. Thử đường trực tiếp trước, sau đó thử TURN khi có cấu hình.

Khi bật web cùng `file.transfer.enabled=true`, server báo `serverFiles=true` trong `SERVER_WELCOME`. Quyền lưu tạm `fileBackup` do Admin bật riêng và người gửi xác nhận cho từng tệp. Khi có yêu cầu dự phòng sau lần thử WebRTC, JavaFX tải lên qua TCP/TLS 9001 và Web qua HTTPS. Hai kênh dùng chung kho, kiểm tra thành viên, giới hạn đồng thời, SHA-256 và khả năng tải tiếp. Cấu hình HTTPS trả về `maxWebFileBytes` cho WebRTC và `maxWebStoredFileBytes` cho lưu tạm. Giá trị thứ hai bằng 0 nếu tắt lưu.

## Chạy local

Yêu cầu JDK 21+, Maven (script tự tìm bản NetBeans), Flutter/Dart và Go toolchain của
project. Bản đã kiểm tra dùng Flutter 3.50.2/Dart 3.14.2; `pubspec.lock` được lưu cùng source.
Giữ nguyên cấu hình DB/SMTP/auth TLS đang hoạt động. Không chép mẫu đè lên file riêng.

Từ thư mục `MiniMeetingRoom`:

```powershell
# Tạo chứng chỉ RIÊNG cho web: config/web-dev.p12 và config/web-dev.cer.
# Script giữ nguyên file đã tồn tại, không đổi chứng chỉ JavaFX.
./scripts/init-web-tls.ps1

# Chỉ cho máy phát triển: chủ động tin cậy public certificate vừa tạo.
# Lệnh này thay đổi certificate store của tài khoản Windows hiện tại.
Import-Certificate -FilePath ./config/web-dev.cer -CertStoreLocation Cert:\CurrentUser\Root

# Build Flutter và chạy toàn bộ server, không chạy migration tự động.
./scripts/start-web-meeting-server.ps1

# Những lần sau có thể dùng bản web đã build:
./scripts/start-web-meeting-server.ps1 -SkipWebBuild
```

Mở `https://localhost:9443`. Chờ `MMR_WEB_READY` và `MMR_MEETING_SERVER_READY` trong log.
Server auth/signaling cũ cũng phải sẵn sàng; không chạy hai server trên cùng các cổng.
Script web yêu cầu auth keystore hiện tại và Go binary/toolchain hiện có; nếu chưa có,
làm theo phần khởi tạo desktop trong README trước. Chỉ sử dụng mật khẩu chứng chỉ mặc
định cho local. Với chứng chỉ web tự quản lý, đặt `MMR_WEB_KEYSTORE` và
`MMR_WEB_KEYSTORE_PASSWORD`; script không thay đổi hai giá trị đã được đặt.

Để phát triển Flutter riêng, chạy backend như trên rồi mở terminal khác:

```powershell
java scripts/PrepareEffects.java web
.\scripts\prepare-assistant-voice.ps1 -Target Web
cd web_client
flutter pub get
flutter run -d web-server --web-hostname localhost --web-port 8080 --dart-define=API_BASE_URL=https://localhost:9443
```

Mở URL do Flutter in ra. `http://localhost:8080` là origin local được cho phép mặc định.
Camera/micro cần secure context; loopback localhost được trình duyệt xử lý đặc biệt.
Điện thoại qua IP LAN cần HTTPS hợp lệ cho hostname/IP thực tế, không dùng localhost
của máy tính. Mọi máy kết nối phải truy cập được cả HTTPS, WSS và media UDP.

### Hiệu ứng camera

Chạy lệnh chuẩn bị ở thư mục gốc trước khi build Flutter thủ công. Script khởi động web đã thực hiện bước này. Lần đầu cần mạng để tải ba mô hình MediaPipe (khuôn mặt, bàn tay và tư thế) cùng thư viện chạy trên trình duyệt. Các lần sau dùng bộ nhớ đệm có kiểm tra SHA-256. Maven trên Windows x64 tự chuẩn bị thư viện native khi build desktop.

Trong **Khám phá**, chọn một sticker để chỉnh vị trí, kích thước và cử chỉ. Đánh dấu **Bật theo cử chỉ** để cử chỉ tạm thay sticker đang chọn. Chọn **Tắt** trong thư viện nếu chỉ muốn dùng cử chỉ. Với mẫu cá nhân, chọn ít nhất hai ảnh cùng tư thế thấy rõ đầu, vai và tay. Ứng dụng so khớp các điểm tư thế, không nhận dạng danh tính. Tab **Phông nền** cho phép ghép ảnh và chữ rồi kéo để đặt vị trí. Bấm **Thử với camera** để xem riêng và **Lưu thư viện** để giữ thiết kế.

Sau khi quản trị viên [đồng bộ danh mục hệ thống](README.md#khám-phá), Desktop và Web dùng chung các mẫu đã phát hành. Mở **Khám phá** để xem mẫu mới. Khi đang mở trang này, danh mục cũng cập nhật sau mỗi lần phát hành. Chọn **Tạo bản riêng để chỉnh sửa** nếu muốn sửa sticker hoặc phông nền hệ thống. Khi chỉnh filter hệ thống, ứng dụng tự tạo bản riêng. Bấm **Lưu thư viện** để giữ những bản riêng này trên thiết bị.

Desktop lưu thư viện cá nhân trong SQLite tại `%LOCALAPPDATA%\MiniMeetingRoom\effects.db`. Web dùng IndexedDB của trình duyệt theo tài khoản và origin. Hai thư viện cá nhân độc lập. Xóa dữ liệu trang sẽ xóa thư viện web. Ảnh mẫu tư thế được xử lý cục bộ, chỉ các điểm đặc trưng được lưu. Ảnh sticker và phông riêng được lưu cùng thư viện.

Trong phòng, chủ phòng mở menu thành viên để cấp hoặc thu quyền sticker. Người dùng mở **Hiệu ứng camera** rồi bấm **Áp dụng**. Filter và phông nền dùng được ngay cả khi chưa có quyền sticker. Client ghép hiệu ứng trước khi mã hóa video. Người xem nhận luồng video đã ghép. Quyền này điều khiển client chính thức, không thể chặn hình đã được chỉnh từ phần mềm camera bên ngoài.

Server nạp danh mục mặc định từ `web_client/web/effects/studio.json` được đóng gói trong JAR, giữ trong RAM và gửi qua trường `effectCatalog` của `SERVER_WELCOME`. Khi kết nối với server cũ, ứng dụng dùng bản đi kèm. Muốn cập nhật danh mục, build lại và khởi động lại server. Thư viện cá nhân được lưu riêng trên máy. Server không lưu mẫu biểu cảm hay thông số filter cá nhân.

#### Kích hoạt bằng khuôn mặt

Trong **Sticker → Cách kích hoạt**, chọn một biểu cảm hoặc chuyển động đầu. Chỉ cần khuôn mặt trong khung hình. Trái và phải tính theo người thực hiện. Ứng dụng kiểm tra hai lần nhận diện liên tiếp. Với nhắm cả hai mắt hoặc há miệng, giữ lâu hơn một lần chớp mắt hoặc phát âm ngắn. Gật đầu xuống rồi trở về hoặc lắc đầu qua hai bên sẽ hiện sticker trong chốc lát. Mỗi sticker dùng một cách kích hoạt. Khi nhiều cử chỉ cùng khớp, ứng dụng ưu tiên biểu cảm và đầu, tiếp theo là mẫu cá nhân rồi đến cử chỉ tay có sẵn.

#### Tạo và chuyển filter

Mở **Khám phá → Filter**, chọn một mẫu để chỉnh hoặc chọn **Tự tạo**. Đặt tên, chỉnh màu, làm đẹp, biến đổi mặt và phụ kiện AR. Sửa một mẫu mặc định sẽ tạo bản riêng. Bấm **Thử với camera**, sau đó **Cập nhật thử** khi đổi thông số. Bấm **Lưu thư viện** để dùng lại. Chọn **Tắt** để bỏ filter.

**Xuất JSON** tạo tệp UTF-8 chứa một filter. Trên máy khác, chọn **Nhập filter** rồi **Lưu thư viện**. Ví dụ một tệp `nang-mai.json` hợp lệ

```json
{"version":1,"name":"Nắng mai","amount":85,"warmth":30,"smooth":25,"accessory":"cat"}
```

- Dung lượng tối đa 16 KB. Bắt buộc có `version` bằng 1 và `name` dài 1–45 ký tự.
- `brightness`, `contrast`, `saturation`, `warmth` nhận số nguyên từ −100 đến 100.
- `amount`, `smooth`, `glow`, `eyes`, `cheeks`, `mouth`, `head`, `stretch`, `twist` nhận số nguyên từ 0 đến 100. Giá trị mặc định của `amount` là 100, các thông số số học khác là 0.
- `accessory` nhận chuỗi rỗng, `cat` (tai mèo), `pup` (mũi cún) hoặc `mask` (mặt nạ). Không thêm ảnh, mã thực thi hay trường khác vào tệp.

## Chạy trong mạng LAN và đổi cổng

Sau khi đã build, có thể bật/tắt ở chế độ nền từ thư mục `MiniMeetingRoom`:

```powershell
# Mặc định điều khiển cả backend và JavaFX.
powershell -ExecutionPolicy Bypass -File .\scripts\meeting.ps1 -Action Start
powershell -ExecutionPolicy Bypass -File .\scripts\meeting.ps1 -Action Status
powershell -ExecutionPolicy Bypass -File .\scripts\meeting.ps1 -Action Stop
powershell -ExecutionPolicy Bypass -File .\scripts\meeting.ps1 -Action Restart

# Thêm -Role Server hoặc -Role Client để chỉ điều khiển một phần.
powershell -ExecutionPolicy Bypass -File .\scripts\meeting.ps1 -Action Restart -Role Client
```

Lệnh Start giữ nguyên tiến trình đang chạy. Log của mỗi lần bật được in ra và lưu trong
`target/meeting-*`. Mỗi tiến trình dùng một bản sao JAR/thư viện riêng tại `.runtime/lan-*`
(được Git bỏ qua), để build lại hoặc clean `target` không làm lỗi nạp lớp trong JVM đang
chạy. Bản build mới có hiệu lực sau Restart. Các thư mục `.runtime` được giữ lại để tránh
xóa nhầm thư viện đang sử dụng; chỉ dọn các phiên cũ sau khi dừng tiến trình tương ứng.
Thêm `-Build` khi Restart để build lại Java trước khi bật; script không
build lại Flutter. Stop/Restart kết thúc tiến trình Java thuộc bản jar của project này,
đồng thời dừng SFU con của backend; có thể làm gián đoạn cuộc họp hoặc truyền tệp đang diễn
ra. Script không dừng MySQL hoặc ứng dụng Java của project khác. Nếu mở JavaFX trên máy
khác, dùng `-Role Client` trên máy đó; không bật thêm backend dùng cùng database.

File `config/lan.properties` dùng chung cho script server và JavaFX client. Mẫu nằm ở
`scripts/lan.properties.example`; script chỉ sao chép mẫu khi file riêng chưa tồn tại.
Đổi `lan.host` thành IP LAN của máy chạy backend, `lan.bind` thành IP đó hoặc `0.0.0.0`.
IP hiện tại của máy này là `192.168.1.26`; nếu DHCP đổi IP, cập nhật hai giá trị rồi tạo
chứng chỉ cho IP mới. Script giữ lại chứng chỉ của IP cũ.

| Khóa trong `config/lan.properties` | Cổng mặc định | Mục đích |
| --- | --- | --- |
| `web.port` | TCP 9443 | Flutter Web, HTTPS API và tệp web |
| `web.ws.port` | TCP 9444 | WSS signaling/chat/sự kiện |
| `auth.port` | TCP 8443 | Tài khoản JavaFX qua TLS |
| `signaling.port` | TCP 8444 | Signaling JavaFX qua TLS |
| `file.transfer.port` | TCP 9001 | Tệp JavaFX qua TLS |
| `media.port.min` / `media.port.max` | UDP 50000–50100 | Âm thanh/video WebRTC |
| `media.control.port` | TCP 8767, chỉ loopback | Java điều khiển Pion nội bộ |

Từ thư mục `MiniMeetingRoom`, dùng hai terminal riêng:

```powershell
# Tạo/kiểm tra chứng chỉ LAN; không cài chứng chỉ vào trust store.
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-lan.ps1 -Role Certificate

# Dừng phiên backend cũ trước để tránh trùng cổng. Dùng bản Java và Flutter đã build.
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-lan.ps1 -Role Server -SkipBuild

# Terminal khác: mở JavaFX dùng cùng IP/cổng và public certificate.
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-lan.ps1 -Role Client -SkipBuild
```

Bỏ `-SkipBuild` để build lại Java. Nếu chưa có bản Flutter hoặc vừa sửa web, chạy
`flutter build web --release --no-web-resources-cdn` trong `web_client` trước khi mở server.
Script LAN giữ nguyên cấu hình database/SMTP riêng và chỉ đặt cấu hình mạng/TLS cho tiến
trình được chạy. Sửa cổng xong cần khởi động lại server/client; URL web và WSS được lấy
từ cùng file, không cần sửa source Flutter cho cấu hình cùng origin.

Script kiểm tra cổng TCP trước khi khởi động Java. Nếu báo `media.control.port` đang bị
chiếm, cần dừng backend/SFU MiniMeeting cũ; đổi IP bind của web không giải phóng cổng
điều khiển Pion trên loopback. Không chạy hai backend trên cùng database chỉ để tránh
xung đột cổng. Có thể tìm PID bằng `netstat -ano | findstr :8767`, rồi kiểm tra đúng
tiến trình trước khi dừng; không dừng ứng dụng khác đang dùng cổng đó.

Mở `https://192.168.1.26:9443` trên thiết bị cùng LAN sau khi server đã chạy bằng script LAN.
Chứng chỉ `config/lan-192-168-1-26.cer` có SAN cho IP này, `localhost` và `127.0.0.1`.
Đây là chứng chỉ tự ký: chủ máy cần chủ động cài public certificate vào kho tin cậy trên
từng thiết bị dùng trình duyệt. Trên Windows có thể mở file `.cer`, chọn **Install Certificate →
Current User → Trusted Root Certification Authorities** và kiểm tra fingerprint trước khi
xác nhận. Cài xong mở lại trình duyệt và cho phép camera/micro. Với điện thoại, việc cài và
bật tin cậy phụ thuộc hệ điều hành/trình duyệt; cần kiểm tra thực tế trên thiết bị.

Chỉ gửi `.cer` và `lan.properties` cho máy JavaFX khác. File `.p12` và
`*.private.properties` chứa khóa riêng/mật khẩu, chỉ giữ trên server; các file trong
`config/` được bỏ qua bởi Git. Chứng chỉ mới không thay chứng chỉ của phiên server đang chạy.
Script không thay trust store hoặc firewall. Cho phép TCP 8443/8444/9001/9443/9444 và UDP
50000–50100 trong firewall của máy server cho mạng LAN riêng (điều chỉnh theo cổng đã sửa).
Không mở cổng điều khiển Pion 8767 hoặc database ra máy khách. Kiểm tra Wi-Fi không bật
client isolation nếu hai thiết bị cùng mạng vẫn không kết nối được.

Đã kiểm tra tạo chứng chỉ, SAN/hiệu lực và chạy lại script tạo chứng chỉ không ghi đè file.
Kết nối LAN bằng chứng chỉ mới còn cần kiểm tra sau khi đổi phiên chạy, tin cậy trên máy
khách và cho phép cổng qua firewall.

## Hợp đồng API và tổ chức Flutter

| Endpoint | Hành vi |
| --- | --- |
| `GET /api/v1/health` | Trạng thái transport; không chứng nhận DB/SMTP hay media end-to-end. |
| `GET /api/v1/config` | URL WSS, version và khả năng truyền tệp của web. |
| `POST /api/v1/auth` | JSON `AuthRequest` hiện có: LOGIN, REGISTER, VERIFY_REGISTRATION, RESEND_REGISTRATION_OTP, REQUEST_PASSWORD_RESET, RESET_PASSWORD, UPDATE_PROFILE, CHANGE_PASSWORD, xác minh email và đổi mật khẩu tài khoản. |
| `GET /api/v1/rooms` | Danh sách phòng mà tài khoản có quyền xem. |
| `POST /api/v1/rooms` | CREATE_ROOM mặc định (`name`, `pin`, `roomType`, `locked`) hoặc LOOKUP_ROOM (`action`, `joinCode`, `pin`). Tạo phòng nhận `Idempotency-Key`. |
| `POST /api/v1/room-control` | `RoomRequest` hiện có, dùng `roomId` số DB và `ticket=selfParticipantId`: quản lý duyệt, cài đặt và chuyển host. |
| `GET /api/v1/ice` | ICE servers cấu hình trên server, chỉ trả cho phiên hợp lệ. |
| `POST /api/v1/transfers` | `application/vnd.minimeeting.transfer`, khung nhị phân MMRF v1 hiện có. FILE_LIST, UPLOAD_INIT/CHUNK/COMPLETE, DOWNLOAD_REQUEST, TRANSFER_STATUS/CANCEL. |
| `WSS /signaling` | Mỗi text message là JSON `SignalMessage` v1, giữ nguyên envelope, request ID, epoch, generation và body của TCP signaling. |

Lệnh `TRANSFER_HOST` bổ sung cho cả TCP và WSS nhận `targetParticipantId`, gọi trực tiếp
`RoomService.transferHost` hiện có. Phân quyền và event chuyển host vẫn thuộc room service;
JavaFX cũ tiếp tục dùng luồng chuyển host đang có.

Auth trả nguyên `AuthResponse`: kiểm tra `success`/`code` kể cả HTTP 200. Các API bảo vệ
nhận `Authorization: Bearer <session-token>`; token trong body không được ưu tiên hơn header.
Không đặt token/PIN/SDP vào URL hoặc log. Web giữ token trong RAM; reload trang yêu cầu đăng nhập
lại. Không triển khai JWT hoặc kho tài khoản khác. OTP, hết hạn, giới hạn thử và thu hồi phiên
vẫn do service hiện có quản lý. JSON API tối đa 16 KiB và độ sâu 32; WSS giữ giới hạn frame,
hàng đợi, request, xác thực định kỳ và backpressure của signaling. Origin WSS được kiểm tra
trước upgrade; CORS HTTPS cho phép đúng origin đã cấu hình, không dùng wildcard.

Flutter chia thành `core/` (HTTP/lỗi), `signaling/`, `state/`, `media/`, `files/`,
`platform/` và `ui/`. WebRTC dùng bindings chuẩn `package:web` ở adapter web riêng;
`MeetingMedia` và `MediaFeed` là boundary cho adapter mobile/desktop sau này.
`gatherOffer` chờ ICE gathering hoàn tất trước khi gửi SDP. Mỗi AUDIO/VIDEO/SCREEN có
PeerConnection riêng cho kết nối trực tiếp hoặc qua SFU. Camera/micro mặc định tắt. Mất signaling sẽ
dừng capture, thử RESUME_ROOM trong tối đa 2 phút, đồng bộ lại room/chat/files/media;
người dùng chủ động bật lại camera/micro sau khi phục hồi. Trường hợp phiên hết hạn,
bị thay thế thiết bị hoặc hết thời gian giữ phòng được trả về sảnh/đăng nhập.

## Cấu hình Internet

Các khóa mới có thể đặt trong file server riêng hoặc biến môi trường tương ứng:

| Khóa | Biến môi trường | Mặc định |
| --- | --- | --- |
| `web.enabled` | `MMR_WEB_ENABLED` | `true` |
| `web.bind` | `MMR_WEB_BIND` | `127.0.0.1` |
| `web.port` | `MMR_WEB_PORT` | `9443` HTTPS + static Flutter |
| `web.ws.port` | `MMR_WEB_WS_PORT` | `9444` WSS |
| `web.origins` | `MMR_WEB_ORIGINS` | `https://localhost:9443,http://localhost:8080` |
| `web.signaling.url` | `MMR_WEB_SIGNALING_URL` | `wss://localhost:9444/signaling` |
| `web.static.root` | `MMR_WEB_STATIC_ROOT` | `web_client/build/web` |
| `web.keystore` | `MMR_WEB_KEYSTORE` | Rỗng: dùng auth TLS hiện tại cho HTTPS/WSS |
| `web.keystore.password` | `MMR_WEB_KEYSTORE_PASSWORD` | Mật khẩu local của script; phải thay ở môi trường thật |
| `web.ice.servers` | `MMR_WEB_ICE_SERVERS` | JSON array `[]` |

Ví dụ origin triển khai là `https://meet.example.com`; đặt `web.origins` đúng origin,
`web.signaling.url=wss://meet.example.com/signaling`. Dùng chứng chỉ được trình duyệt tin cậy.
Có thể reverse proxy cổng 443 tới HTTPS 9443 và WSS 9444 (upstream TLS với cấu hình trust
đúng); chuyển `/signaling` với HTTP Upgrade/Connection và timeout dài hơn heartbeat.
Đặt `API_BASE_URL` khi web/API khác origin; đặt `SIGNALING_URL` nếu cần override lúc build.
Không để URL localhost trong bản build dùng cho người khác.

```powershell
# Giá trị minh họa; không ghi thông tin xác thực thật vào Git.
$env:MMR_WEB_ORIGINS = 'https://meet.example.com'
$env:MMR_WEB_SIGNALING_URL = 'wss://meet.example.com/signaling'
$env:MMR_STUN_URLS = 'stun:turn.example.com:3478'
$env:MMR_TURN_URLS = 'turn:turn.example.com:3478?transport=udp,turns:turn.example.com:5349?transport=tcp'
# Đặt riêng MMR_TURN_SECRET trùng static-auth-secret của Coturn.
```

`/api/v1/ice` (web) và `ICE_CONFIG` (desktop) cấp thông tin xác thực TURN tạm thời
cho người dùng đã đăng nhập. Danh sách `web.ice.servers` cũ được gộp vào nếu có.
Biến `MMR_MEDIA_PUBLIC_IP` khai báo địa chỉ public SFU khi có NAT 1:1.
`MMR_MEDIA_PORT_MIN`/`MMR_MEDIA_PORT_MAX` giới hạn dải UDP; phải mở/forward cùng dải trên firewall/NAT.
`MMR_MEDIA_ICE_SERVERS` là JSON array cấu hình ICE riêng của Pion nếu SFU cần STUN/TURN;
không nhầm với ICE của trình duyệt. Control HTTP chỉ dùng trên loopback. Kết nối từ backend tới SFU ở VPS khác dùng HTTPS trên IP riêng. WSS/HTTPS không thay cho đường media UDP; cần kiểm thử qua mạng di động
và mạng hạn chế UDP. SFU hiện chỉ bật ICE UDP/IPv4.

## Kiểm thử và giới hạn nghiệm thu

```powershell
# Unit/widget test và phân tích/build Flutter:
cd web_client
flutter test
flutter analyze
flutter build web --release --no-web-resources-cdn
cd ..

# Backend: dùng mvn hoặc Maven đi kèm NetBeans:
mvn '-Dtest=server.web.*Test,server.signalingapi.*Test,client.meeting.RoomDeltaTest,client.auth.LobbyCacheTest' test

# Kiểm chứng media thật, cần trình duyệt, Flutter, Java native dependencies và SFU build được:
./scripts/test-web-interop.ps1
```

Để kiểm tra loại phòng trên Windows, chạy các lệnh sau từ thư mục dự án.
Bài thử tạo Java signaling, MySQL giả lập bằng H2, một Go SFU riêng và các
nguồn hình, tiếng tổng hợp. Hai kịch bản trình duyệt cần Microsoft Edge.

```powershell
. ./scripts/common.ps1
./scripts/init-go-toolchain.ps1
$go = Join-Path $PWD '.tools/go1.27.2/go/bin/go.exe'
New-Item -ItemType Directory -Path .tools/bin -Force | Out-Null
& $go -C media/video build -o ../../.tools/bin/mmr-direct-test.exe .
Push-Location web_client
flutter build web --release --no-web-resources-cdn --target=test/browser/personal_call.dart --output=build/personal
Pop-Location
$mvn = Resolve-Maven
$pair = @('-Dtest=server.web.PersonalMediaInteropTest', '-Dmmr.personal=true')
& $mvn @pair test
& $mvn @pair '-Dmmr.dropAnswer=true' test
& $mvn @pair '-Dmmr.personal.web=true' test
& $mvn @pair '-Dmmr.personal.twoBrowsers=true' test
& $mvn @pair '-Dmmr.social=true' test
& $mvn @pair '-Dmmr.grid=true' test
```

`mmr.dropAnswer` giả lập mất phản hồi P2P. `mmr.social` đo bộ đếm media tại SFU
trong 3 giây ở mỗi lớp. `mmr.grid` kết nối 12 phiên và kiểm tra một máy nhận
11 camera, sau đó giảm xuống 5. Số đo chỉ phản ánh nguồn thử và máy chạy.

`WebApiServerTest` dùng chứng chỉ và session giả lập riêng: HTTPS, CORS, Bearer precedence,
giới hạn JSON, lỗi database không lộ chi tiết. `WebTransportTest` chạy cả TCP/TLS và WSS
thật: xác thực bắt buộc, event chung, thu hồi phiên đóng cả hai, từ chối origin/URL sai.
`WebRoomInteropTest` dùng room/chat service và JDBC thật với H2: tạo phòng qua HTTPS,
WSS host + JavaFX TCP/TLS guest, chat hai chiều, từ chối thao tác host từ guest, khóa phòng,
duyệt thành viên, RESUME_ROOM qua WSS mới và chuyển host sang JavaFX trước khi đóng phòng.
Flutter test kiểm tra framing MMRF, lỗi/tệp hỏng, HTTP error/session header và bố cục
390×844/1440×900. `WebFileInteropTest` kiểm chứng HTTPS → JavaFX và chiều ngược lại,
SHA-256 và quyền thành viên bằng JDBC repository/storage thật với database H2 tách biệt.
`BrowserMediaInteropTest` chạy Pion production và nguồn VP8/PCM tổng hợp cùng các lớp native
media JavaFX. Script build một entry point Flutter release riêng; mở URL
`MMR_WEB_INTEROP_OPEN` và nhấn **Kiểm chứng media** trong 3 phút. Bài test chỉ pass khi
trình duyệt nhận VP8/Opus từ JavaFX và JavaFX decode được cả hình lẫn thoại từ trình duyệt.
Không mở thiết bị hay dùng DB thật.

Kết quả ngày 09/12/2026: HTTPS/WSS và các test hồi quy đã qua; Flutter unit/widget test,
analyzer và release build đã qua; bố cục 390×844 và 1440×900 đã qua widget test, trang đăng
nhập cũng đã được xem trực tiếp ở 390 px. File interop hai chiều 70.000 byte qua H2 đã qua,
kèm kiểm tra tài khoản ngoài phòng bị từ chối. Media interop qua Flutter release đã qua:
JavaFX nhận 55 frame video và 11.040 frame âm thanh; trình duyệt nhận hình VP8 và RTP Opus
từ JavaFX. Flutter Chrome test runner trên máy này bị kẹt ở bước bootstrap iframe trong
cả chế độ DDC và Wasm; vì vậy script dùng ứng dụng Flutter release để kiểm chứng trực tiếp.

Bộ Java đầy đủ chạy 64 test: 59 qua, 4 bỏ qua theo điều kiện, 1 lỗi vị trí popup trong
`MeetingDeviceMenusTest.popoversSitAboveTheirButtonsAndAdvancedSettingsCloseThem`.
Lỗi này cũng tái hiện trên bản HEAD chưa sửa, được archive riêng dưới `target/baseline-ui-20261209`;
không phải khác biệt do phần web. Các test web và interop phòng/tệp đều qua. Test media
trực tiếp là lượt chạy riêng và đã qua như nêu trên.

Nghiệm thu tích hợp với backend đang vận hành:

- Hai tài khoản web/JavaFX vào cùng phòng; xác nhận hình và thoại cả hai chiều.
- Một tài khoản dùng được trên hai loại client; quyền thay thế thiết bị vẫn theo chính sách hiện tại.
- Chat hai chiều, tải tệp web → desktop và desktop → web, checksum khớp; thử ngắt upload rồi retry.
- Host khóa/mở phòng, bật duyệt, duyệt/từ chối, tắt mic/camera, kick, chuyển host và đóng phòng.
- Ngắt WSS dưới 2 phút rồi nối lại: room/host được giữ, thiết bị tắt; thử hết grace/thu hồi phiên.
- Kiểm tra SMTP/OTP với email thử nghiệm, Chrome/Edge, Safari và điện thoại HTTPS thực tế.

Web nhận tệp tối đa 512 MiB hoặc mức Admin đặt thấp hơn. Cần trình duyệt hỗ trợ OPFS và đủ dung lượng cục bộ cho tệp tải dở. Web đọc theo khối và có thể tải tiếp từ phần đã ghi. Khi server cho phép tải tiếp, Web gửi bản dự phòng theo đợt 8 MiB. Giữ trang và tệp gốc trong lúc truyền.

Âm thanh màn hình phụ thuộc
trình duyệt và nguồn được chọn. Mỗi máy chỉ đăng ký những camera đang hiển thị.
Micro của các thành viên vẫn được nhận riêng. Không đảm bảo chia sẻ màn hình trên mọi
trình duyệt điện thoại; UI hiển thị lỗi hỗ trợ/quyền. Autoplay có thể cần nút Bật âm thanh.
Chưa có thông báo đẩy, cuộc gọi nền mobile hay app cài đặt. Kiểm thử synthetic không thay
cho nghiệm thu thiết bị thật, SMTP, database và các mạng Internet thực tế.

## Bố cục, simulcast và đồng bộ theo sự kiện

Desktop và Flutter Web hiển thị [bố cục theo loại phòng](README.md#loại-phòng).
Người dùng không đổi bố cục hay ghim thủ công. Chia sẻ màn hình luôn chiếm ô chính.
Trong Họp nhóm, Giảng dạy và Hội thảo, server ưu tiên chủ phòng đang nói rồi đến
người đang nói khác. Sau 2 giây im lặng, ô chính trở về chủ phòng.
Các ô nhỏ ưu tiên người nói, người bật camera rồi thành viên còn lại.
Dải ô căn giữa khi thiếu người, mỗi ô tối đa 160×100.

Phòng Cá nhân dùng một luồng cho mỗi nguồn. Server quản lý phiên, quyền và trao đổi SDP.
WebRTC chọn đường trực tiếp hoặc chuyển tiếp qua TURN. Phòng Cá nhân không cần SFU.
Khi ICE chọn relay, hai người nhận thông báo. Camera giới hạn tối đa 720p, 24 FPS
và 1,5 Mbps, âm thanh tối đa 48 kbps mỗi nguồn. Khi chia sẻ, camera dùng mức trung bình,
màn hình tối đa 1080p/24 FPS. Nếu một nguồn không kết nối sau khoảng 15 giây khi đã
có đủ hai người, ứng dụng gợi ý cả hai rời phòng và thử lại. Chat vẫn khả dụng.

Phòng Giải trí dùng lớp cao khi có 1–2 người, trung bình khi có 3–6 và tiết kiệm từ 7.
Trên 12 người, lưới giữ 11 ô và một nút `+N` mở danh sách thành viên.
Khi có chia sẻ, phía trên màn hình chính là tối đa 5 camera tiết kiệm.
SFU cho phép tối đa 12 camera từ xa trong phòng Giải trí và 6 ở các loại khác.

Trong cuộc họp, nút Cài đặt mở lựa chọn giao diện, âm thanh và thiết bị. Bảng trắng có cỡ nét và cỡ chữ riêng. Dán ảnh bằng Ctrl+V hoặc ⌘+V cần quyền lưu tạm và xác nhận tải lên kho chung của phòng.

Trong các phòng nhiều người, video VP8 có ba RID low/mid/high. SFU tổng hợp nhu cầu của các lượt đăng ký và chỉ báo lại
những lớp mà chính nguồn đó cần gửi; không có người nhận thì cả ba lớp được dừng.
Ô chính bắt đầu yêu cầu lớp cao, ô nhỏ dùng lớp thấp. Khi đổi người nói, nguồn được nâng về cấu hình cao
và lấy số liệu mạng mới trước khi hạ chất lượng. SFU giữ lớp đang phát cho đến khung hình khóa của lớp mới;
bộ đếm RTP được nối liên tục giữa các RID và giữ khoảng trống gói bị mất để NACK hoạt động đúng.
Ô video chính trên web giữ thẻ hiển thị tại vị trí đó và gắn lại luồng khi đổi người nói. Chất lượng mạng có thể hạ hoặc tăng lại lớp nhận,
bitrate, độ phân giải và FPS gửi, với khoảng giữ để tránh đổi liên tục.
Nguồn chia sẻ màn hình có trần 1920×1080, 24 FPS trên desktop và web. Chất lượng thực tế phụ thuộc kích thước nguồn, thiết bị và mạng.
Desktop dùng webrtc-java 0.20.0 để có RID; VP8 native dùng cùng giới hạn FPS cho các lớp để encoder khởi tạo hợp lệ.
Nếu API không thiết lập được simulcast thì dùng một lớp; SFU chuyển tiếp lớp này cho các ô và không tự chuyển mã.

STAGE_WATCH lấy trạng thái ban đầu; MEETING_STAGE chỉ đẩy khi ô chính hoặc thứ tự thay đổi.
SPEECH_STATE lấy mức âm thanh tại client, chỉ báo lúc thay đổi và heartbeat khi đang nói, không gửi mẫu âm thanh thô.
Báo cáo này dùng quyền phòng và cơ chế kiểm tra phiên định kỳ hiện có, không truy vấn SQL cho từng báo cáo.

Chờ duyệt dùng ADMISSION_DECISION và ADMISSION_ACK, không hỏi trạng thái theo chu kỳ.
Server gửi lại mặc định mỗi 5 giây đến khi nhận ACK, xử lý quyết định hoặc hết hạn quyết định 30 giây.
Có thể chỉnh signaling.admission.retrySeconds trong cấu hình server (5–30 giây, bộ bảo trì chạy mỗi 5 giây).
Khi mất kết nối, ADMISSION_STATUS xác thực lại cùng phiên đăng nhập và gắn yêu cầu chờ vào kết nối mới;
quyết định đã hết hạn cần gửi yêu cầu vào phòng lại.

Danh sách tệp server, TLS P2P và RTC P2P dùng FILES_WATCH để lấy snapshot phân trang có phiên bản.
FILES_DELTA mang metadata thêm/sửa và khóa bị xóa; người gửi ngắt kết nối cũng tạo delta xóa.
Client cập nhật danh sách trong RAM, chỉ lấy snapshot khi vào lại phòng, kết nối lại hoặc lệch phiên bản.
Byte của tệp vẫn đi qua cơ chế tải tương ứng.

Trang đầu nhúng trình khởi động Flutter để tải CanvasKit song song với Dart và các tệp JavaScript của phòng. Các hàm JavaScript phải sẵn sàng trước khi chạy ứng dụng. Khi kiểm tra với bộ nhớ đệm trống, đo đến sự kiện `flutter-first-frame`. Xem Network để xác nhận phông Noto Sans chỉ tải một lần và chưa có `assistant-assets/` ở màn hình đăng nhập và sảnh. Vào phòng, bật nhận diện cùng nhắc gọi tên, kiểm tra `vosk.js` và `model.tar.gz` mỗi tệp chỉ tải một lần.

Tài nguyên Flutter Web được phục vụ dưới `/_build/<hash>/...`, cache HTTP dài hạn theo bản build.
Khi dùng Caddy, [chuẩn bị bản nén tĩnh](deployment/README.md#web-qua-caddy-trên-vps-backend) trước khi chuyển phiên bản.
HTML, bootstrap, version và service worker dùng no-cache cùng ETag để kiểm tra lại;
API và dữ liệu riêng tư giữ no-store. Hash được tính một lần cho mỗi tiến trình server:
hãy build xong Flutter Web rồi khởi động lại server, và giữ nguyên thư mục build trong lúc phục vụ bản đó.
Cập nhật đồng thời server Java, SFU Go và client. Lệnh khởi động cũ scripts/start-server.ps1
vẫn đi qua entry point chung; SFU được build lại khi mã Go mới hơn binary.

Kiểm tra tải nhiều máy/mạng thật vẫn cần thực hiện riêng; kiểm thử chức năng và media trên cùng máy
không xác định được số người tối đa hoặc phần trăm băng thông tiết kiệm trong thực tế.

## Ghi chú và lịch họp

Cập nhật cả server Java, JavaFX và Flutter Web khi phát hành. Chỉ thay tệp web sẽ chưa kích hoạt các lệnh sửa, hủy lịch và gộp ghi chú trên server cũ. Khởi động lại server vào lúc không có cuộc họp đang diễn ra.

- **Lịch** hiển thị các lịch hẹn còn hiệu lực của người tạo theo giờ Việt Nam. Trong hộp thoại lịch, dùng menu bên cạnh cuộc họp để sửa hoặc hủy. Server kiểm tra chủ sở hữu, trạng thái phòng và thời gian bắt đầu. Đổi giờ cần chọn khung 15 phút và đặt trước tối thiểu 15 phút. Lệnh `SCHEDULE_EDIT` cập nhật cả giờ nhắc, tên phòng và lịch trong một giao dịch. Lệnh `SCHEDULE_CANCEL` đánh dấu lịch đã xóa.
- **Cài đặt** trên web cho phép đổi giao diện và chọn camera, micro, loa. Bấm vào ảnh đại diện rồi chọn **Thiết lập tài khoản** để sửa hồ sơ.
- Trong **Phòng gần đây**, kéo ngang bằng chuột hoặc vuốt trên màn hình cảm ứng để xem thêm phòng.
- Nhắc lịch chạy khi ứng dụng còn mở. Trình duyệt có thể trì hoãn bộ hẹn giờ ở thẻ nền.
- **Tài liệu** tự lưu sau 900 ms ngừng nhập. Dùng thanh công cụ để tạo tiêu đề, danh sách, chữ đậm hoặc nghiêng. Mở Xem trước để đánh dấu việc đã xong, đổi kích thước hoặc gỡ ảnh. Web nhận PNG/JPEG tối đa 512 KiB và 1280 px mỗi cạnh. JavaFX tối ưu ảnh trước khi gửi. Gỡ ảnh khỏi ghi chú vẫn giữ tệp đã chia sẻ trong phòng.
- `DOC_SAVE` giữ các trường `title`, `text` và `revision`. Chế độ `format=1` dùng Markdown đơn giản và tham chiếu ảnh như `![75](mm:17)`, với 75 là phần trăm chiều rộng và 17 là ID tệp trong phòng. Server giữ 8 phiên bản trước để gộp thay đổi trên các dòng độc lập. Nếu gặp xung đột, sao chép bản nháp hoặc lưu về máy trước khi tải lại. Ghi chú theo vòng đời phòng, nên lưu nội dung quan trọng trước khi kết thúc.

### Phân loại phòng trên lịch web

- Khi tạo phòng, đặt lịch hoặc chỉnh sửa lịch, rê chuột lên một màu để xem tên loại. Chọn màu để hiển thị dấu tích, tên và biểu tượng. Phòng chưa được phân loại hiển thị như **Họp thông thường**.
- Chọn một ngày để đặt nhanh cuộc họp 60 phút theo giờ Việt Nam. Dùng **Đặt lịch** tại Sảnh chính nếu cần đổi thời lượng.
- Trường `roomType` có thể nhận `MEETING`, `EDUCATION`, `TEAM`, `DEVELOPMENT`, `PRESENTATION`, `IDEA`, `INTERVIEW`, `ENTERTAINMENT`, `SCHEDULE` hoặc `PERSONAL`. Trường này độc lập với quyền vào phòng và mã PIN.
- Sau khi cài [014-room-color-labels.sql](scripts/014-room-color-labels.sql) và khởi động lại server mới, loại phòng được lưu cùng phòng. Các màu đã lưu cục bộ trước đó chỉ tồn tại trên trình duyệt cũ cho đến khi lưu lại lịch trên server mới.
