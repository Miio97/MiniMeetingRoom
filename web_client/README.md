# MiniMeeting Flutter Web

Web client dùng chung Java backend, MySQL và Go/Pion SFU với JavaFX.
Xem [hướng dẫn đầy đủ](../WEB_CLIENT.md) để cấu hình HTTPS/WSS, chứng chỉ, CORS/Origin,
truyền tệp, STUN/TURN và kiểm thử.

```powershell
flutter pub get
flutter run -d web-server --web-hostname localhost --web-port 8080 --dart-define=API_BASE_URL=https://localhost:9443
```

Backend phải chạy bằng `../scripts/start-web-meeting-server.ps1` và trình duyệt phải tin cậy
chứng chỉ local. Camera/micro mặc định tắt. Các giới hạn và phần nghiệm thu thực tế được
liệt kê trong tài liệu ở thư mục gốc.

Giao diện dùng nền kem `#F6F7F3`, xanh ngọc `#16735B`, xanh rừng `#182E29`
và điểm nhấn xanh nhạt `#D6ED96`, hỗ trợ chế độ sáng/tối.
Đăng nhập có bố cục hai cột và minh họa; sảnh có thao tác tạo/tham gia phòng,
danh sách phòng và lối tắt đến thiết bị, lịch sử. Thanh điều hướng chuyển từ
sidebar sang rail ở 600–1023 px và thanh dưới trên điện thoại.
Phòng họp dùng thẻ thành viên, nhãn trạng thái và thanh công cụ đồng bộ.
Các phông Noto Sans, Instrument Sans, Lora và Source Code Pro nằm trong `assets/fonts`,
kèm giấy phép OFL. Bản Web dùng Noto Sans với chiều rộng mặc định cố định
(`wdth=100`), giữ toàn bộ ký tự và các độ đậm từ 100 đến 900. Khi cập nhật từ
phông gốc có hai trục, dùng `fonttools varLib.instancer NotoSans-original.ttf wdth=100 -o assets/fonts/NotoSans.ttf`.

Nâng cấp web hỗ trợ chia sẻ tệp trực tiếp desktop ↔ web qua WebRTC DataChannel.
Chọn **Chia sẻ trực tiếp** để người nhận tải từ máy đang chia sẻ, hoặc chủ động
chọn **Lưu lên server** khi dịch vụ tệp được bật. P2P lọc STUN và từ chối TURN.
Desktop có thể cấu hình STUN bằng JVM property `meeting.files.stun`; web dùng
các URL STUN trong cấu hình `web.ice.servers`. Khi NAT chặn kết nối trực tiếp,
ứng dụng báo lỗi để người gửi chọn cách chia sẻ phù hợp.

Tệp web giới hạn 64 MiB. Upload đọc từng phần từ Blob. Download ghi từng khối
vào OPFS trong worker và kiểm tra SHA-256 trước khi lưu. Khi gián đoạn, mở lại
cùng tài khoản, vào cùng phòng và tải đúng tệp để tiếp tục. Tệp tải dở phụ thuộc
dung lượng và quyền lưu trữ của trình duyệt. Người gửi P2P phải giữ ứng dụng mở.

Sảnh và lịch hẹn được cache trong IndexedDB theo server và tài khoản.
Cache sảnh có thời hạn 5 phút, lịch hẹn 1 phút. Camera AUTO theo dõi bitrate,
RTT và mất gói để điều chỉnh bitrate/FPS. Chia sẻ màn hình yêu cầu audio track
từ trình duyệt. Nguồn chia sẻ hiển thị trực tiếp trong ô chính.

Kiểm thử bổ sung có thể chạy từ thư mục gốc bằng Maven với
`-Dtest=client.filetransfer.BrowserDirectFilesTest -Dmmr.files.browser=true`.
Bài kiểm thử dùng Edge headless và WebRTC native để truyền tệp hai chiều,
kiểm tra SHA-256 và phần tải tiếp. Trong `web_client`, chạy
`node test/browser/adaptive_check.cjs` để kiểm tra AUTO.

Trong cuộc họp có lưới thành viên kể cả khi tắt camera, chia sẻ màn hình,
chat, tệp, quản lý thành viên/chờ duyệt, giơ tay, cảm xúc, bảng trắng đồng bộ
(bút, tẩy, đường thẳng, mũi tên, hình, chữ, ảnh từ tệp trong phòng, hoàn tác,
quyền vẽ, xuất PNG) và tài liệu chung có kiểm tra xung đột phiên bản.
Chọn loa cần trình duyệt
hỗ trợ `setSinkId`; tên thiết bị đầy đủ cần quyền camera/micro.

Lịch sử tối đa 100 phiên đã rời được lưu riêng theo tài khoản trên trình duyệt,
không đồng bộ sang thiết bị khác. Giao diện sáng/tối cũng được ghi nhớ cục bộ.

```powershell
flutter analyze --no-pub
flutter test --no-pub
..\scripts\prepare-assistant-voice.ps1 -Target Web
flutter build web --release --no-pub
```

Kiểm thử `ui_review_test.dart` xuất ảnh các màn hình desktop/mobile vào
`build/ui-review/`, gồm các cỡ 375–1920 px và chế độ sáng/tối.
Các kiểm thử tự động dùng dữ liệu giả; kiểm chứng camera,
loa và cuộc họp nhiều thiết bị cần backend HTTPS/WSS đang chạy.
