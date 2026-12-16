# Mini Meeting Room

Flutter Web dùng chung backend: xem [kiến trúc, cách chạy HTTPS/WSS và kiểm thử](WEB_CLIENT.md).
Xem [hướng dẫn ghi hình trên desktop và quản lý quyền ghi trên desktop hoặc web](RECORDING.md).
Các lệnh `./scripts/start-server.ps1` và `./scripts/start-meeting-server.ps1` khởi động cả desktop và web, tự build Flutter và chuẩn bị chứng chỉ web. Thêm `-SkipWebBuild` để dùng lại bản build đã có.

Ứng dụng họp trực tuyến cho Windows, gồm Java/JavaFX client, Java server,
signaling TCP/TLS, Go/Pion SFU và MySQL. Hai điểm chạy chính là `client.Main`
và `server.Main`.

## Chức năng

- Đăng ký/xác minh email bằng OTP, đăng nhập, khôi phục mật khẩu và quản lý tài khoản.
- Sảnh phòng realtime, tạo/join phòng, lịch sử, mở lại phòng, khóa phòng và duyệt thành viên.
- Lịch họp theo giờ Việt Nam. Người tạo có thể sửa hoặc hủy lịch chưa bắt đầu khi phòng còn ở trạng thái đặt trước.
- Ghi chú dùng chung trên web và JavaFX với checklist, định dạng văn bản, ảnh và tự lưu. Xem [cách sử dụng và đồng bộ](WEB_CLIENT.md#ghi-chú-và-lịch-họp).
- Chuyển host, mời thành viên ra khỏi phòng và đóng cuộc họp.
- Camera WebRTC, thoại Opus, chia sẻ màn hình và âm thanh hệ thống trên Windows.
- Chat realtime và chia sẻ tệp trực tiếp giữa các client qua TLS, có kiểm tra SHA-256.
- Thống kê media tại client, chất lượng video AUTO tối đa 720p/30 FPS.
- Phục hồi signaling tối đa hai phút; dọn nội dung phòng đóng trước khi mở lại.

### Loại phòng

Chạy [scripts/012-room-types.sql](scripts/012-room-types.sql) sau bản cập nhật 011
trên database đang sử dụng. Script tạo bảng `Loai_Phong`, liên kết `Phong_Hop`
và thêm thủ tục `mmr_create_room_v2`. Giữ lại thủ tục v1 cho bản cũ.
Cập nhật đồng thời server Java, Go SFU, Desktop và bản build Flutter Web.

Khi tạo phòng hoặc đặt lịch, chọn một trong năm loại. Mở lại phòng sẽ giữ loại
đã chọn. Các phòng có trước bản cập nhật thuộc loại Họp nhóm.

| Loại | Bố cục khi không chia sẻ | Đường truyền |
| --- | --- | --- |
| Cá nhân | Hai ô bằng nhau, tự xếp ngang hoặc dọc | P2P, tự chuyển sang SFU khi cần |
| Giải trí | Lưới tối đa 12 ô, vượt 12 thì ô cuối mở danh sách người còn lại | SFU |
| Họp nhóm | Ô chính và một ô nổi | SFU |
| Giảng dạy | Ô chính và ba ô bên phải | SFU |
| Hội thảo | Ô chính và năm ô phía trên | SFU |

Phòng Cá nhân giới hạn hai người tính cả chủ phòng. Phòng thường mặc định
10 người, có thể chọn tối đa theo `meeting.maxParticipants` (mặc định 20, trần 50).
Xem [quy tắc chất lượng và chia sẻ](WEB_CLIENT.md#bố-cục-simulcast-và-đồng-bộ-theo-sự-kiện).

## Chạy nhanh

1. Giữ cấu hình server riêng, chứng chỉ và database đã hoạt động; không chép mẫu đè lên chúng.
2. Trong NetBeans, Run File `src/main/java/server/Main.java`; chờ `MMR_MEETING_SERVER_READY`.
3. Run File `src/main/java/client/Main.java`, hoặc Run Project.

`server.Main` bật web mặc định. Khi chạy từ NetBeans, build Flutter Web trước bằng `flutter build web --release --no-web-resources-cdn` trong `web_client`. Web mặc định tại `https://localhost:9443`, WSS tại `wss://localhost:9444/signaling`. Cấu hình `web.enabled=false` tắt web khi chạy Java trực tiếp. Script web đặt `MMR_WEB_ENABLED=true` cho lần chạy đó.

PowerShell, từ thư mục dự án:

```powershell
./scripts/start-meeting-server.ps1
# Terminal khác:
./scripts/start-client.ps1
```

Cấu hình máy hiện tại dùng server Radmin `26.27.142.11`, cổng auth 8443
và signaling 8444. Máy khác cần cùng mạng Radmin và chứng chỉ
công khai của server (`config/auth-radmin-26.27.142.11.cer`). Không đưa mật
khẩu database hoặc keystore cho client.

### Chia sẻ tệp trực tiếp

Chọn tệp trong phòng họp và xác nhận chia sẻ với các thành viên hiện diện.
Server phát thông báo về tệp và cấp quyền tải. Khi một thành viên bấm
**Tải**, hai client truyền dữ liệu trực tiếp qua TLS trên mạng Radmin.
Ứng dụng hiển thị lỗi nếu không kết nối được với máy gửi. Máy gửi cần
giữ phòng họp mở và giữ tệp nguồn sẵn sàng trong lúc người khác tải.
Nếu Windows hỏi quyền kết nối đến, cho phép ứng dụng nhận kết nối trên
mạng Radmin dùng cho cuộc họp.

### Lịch hẹn

Để đồng bộ màu phân loại phòng giữa các thiết bị, áp dụng [014-room-color-labels.sql](scripts/014-room-color-labels.sql) trên cơ sở dữ liệu MiniMeeting rồi khởi động lại server Java đã cập nhật. Script thêm cột tùy chọn `MMR_Phong_Van_Hanh.Loai_Phong`. Khi máy chủ chưa hỗ trợ cột này, web lưu lựa chọn theo tài khoản trên trình duyệt hiện tại.

Để cài lịch hẹn lần đầu, chọn đúng database MiniMeeting trong HeidiSQL rồi chạy
[`scripts/010-schedule-schema.sql`](scripts/010-schedule-schema.sql).
Nếu nâng cấp từ bản có cột `Lich_Hen.Ket_Thuc_Luc`, sao lưu database trước khi chạy
[`scripts/013-drop-scheduled-end-time.sql`](scripts/013-drop-scheduled-end-time.sql).
Script này xóa dữ liệu giờ kết thúc cũ. Bỏ qua bước này nếu đã xóa cột.
Cập nhật máy chủ, web và ứng dụng JavaFX cùng lúc.

Tại sảnh, chọn **Đặt lịch**, nhập tên và chọn ngày, giờ bắt đầu theo giờ Việt Nam.
Các mốc bắt đầu cách nhau 15 phút và phải cách thời điểm đặt ít nhất 15 phút.
Mỗi người chỉ được đặt một lịch tại cùng một thời điểm bắt đầu.
Lịch hẹn không giới hạn thời lượng cuộc họp.
Lịch Cá nhân giữ hai chỗ; các loại khác giữ tối đa 20 chỗ theo cấu hình server. Người đặt cần có email đã xác thực. Khi
tạo phòng hoặc đặt lịch, chọn **Yêu cầu PIN** nếu muốn đặt mã từ 4 đến
6 chữ số. Ghi nhớ mã đã chọn để mở phòng trong 10 phút đầu. Nếu không
đặt PIN, chỉ cần chọn lịch và bấm **Mở phòng**. Hệ thống nhắc trước
10 phút qua chuông và email. Lịch cũ vẫn dùng PIN tự sinh trong email.

### Thông báo, ảnh đại diện và lời mời

Chạy [scripts/011-account-features.sql](scripts/011-account-features.sql)
trên database của ứng dụng trước khi khởi động bản server mới. Script
tạo hai bảng nếu còn thiếu. Cấp cho tiến trình server quyền ghi thư mục
`storage/avatars`. Sao lưu thư mục đó cùng database để giữ ảnh đại diện.
Ảnh JPEG hoặc PNG tối đa 5 MiB và 32 triệu điểm ảnh được cắt vuông ở giữa
và lưu dưới dạng JPEG 256 × 256.

Bấm chuông để xem thông báo. Trên web, vào **Cài đặt → Quản lý thông báo**;
trên desktop, vào **Cài đặt → Tài khoản → Quản lý thông báo**
để xóa từng mục hoặc xóa tất cả. Desktop có thể báo qua khay hệ thống khi
cửa sổ mất tiêu điểm. Web phát âm báo sau lần tương tác đầu tiên với trang.

Chủ phòng có thể nhập tối đa 100 email khi tạo phòng hoặc trong **Thành viên**
sau khi mở phòng, kể cả phòng đặt lịch. Phân cách bằng dấu phẩy, chấm phẩy
hoặc xuống dòng. Lời mời đến chuông của tài khoản có email đã xác thực.
Người nhận chọn **Xem trước** rồi bấm **Vào phòng họp**. Lời mời bỏ qua
PIN và chờ duyệt, vẫn áp dụng giới hạn số người và khóa phòng. Lời mời
hết hiệu lực khi phòng đóng hoặc người nhận bị mời ra.

## Cấu trúc

```text
src/main/java/client/   Giao diện, session và media client
src/main/java/server/   Auth, phòng, signaling, tệp và điều khiển SFU
src/main/java/common/   DTO, giao thức và validation dùng chung
src/main/resources/    CSS và helper âm thanh hệ thống Windows
media/video/           Go/Pion SFU production
config/                Cấu hình cục bộ, không được Git theo dõi
database/              SQL cục bộ, không được Git theo dõi
scripts/               Khởi tạo công cụ, build, chạy và đóng gói
docs/                  Tài liệu cục bộ, không được Git theo dõi
```

Bộ test, probe, benchmark và nhật ký phát triển được lưu ngoài source bàn giao.
Chúng không phải thành phần cần chạy ứng dụng. `.tools`, `target`, `logs` và
`storage` là công cụ/dữ liệu cục bộ; không đưa chúng vào gói source công khai.

## Bảng đóng góp thành viên

Bảng được đối chiếu ngày **26/10/2026**

| MSSV | Họ và Tên | Công việc đã thực hiện | Merge Requests |
| --- | --- | --- | --- |
| 2380600750 | Nguyễn Hiếu Học (`HieuHoc`) | Xây dựng giao diện client, kết nối database; SFU/signaling và video call realtime; chất lượng video; tối ưu chat, truy vấn, tạo/vào/thoát phòng, bật/tắt mic/camera; dọn source và tài liệu bàn giao. Minh chứng: [f548366](https://github.com/Miio97/MiniMeetingRoom/commit/f548366), [9d1e8a3](https://github.com/Miio97/MiniMeetingRoom/commit/9d1e8a3), [17aab3e](https://github.com/Miio97/MiniMeetingRoom/commit/17aab3e). | [#1](https://github.com/Miio97/MiniMeetingRoom/pull/1), [#6](https://github.com/Miio97/MiniMeetingRoom/pull/6), [#7](https://github.com/Miio97/MiniMeetingRoom/pull/7), [#15](https://github.com/Miio97/MiniMeetingRoom/pull/15), [#16](https://github.com/Miio97/MiniMeetingRoom/pull/16), [#20](https://github.com/Miio97/MiniMeetingRoom/pull/20), [#22](https://github.com/Miio97/MiniMeetingRoom/pull/22), [#24](https://github.com/Miio97/MiniMeetingRoom/pull/24), [#27](https://github.com/Miio97/MiniMeetingRoom/pull/27), [#29](https://github.com/Miio97/MiniMeetingRoom/pull/29), [#32](https://github.com/Miio97/MiniMeetingRoom/pull/32) |
| 2380601469 | Nguyễn Thị Trúc Ngọc (`nguyenngoc205917`) | Xây dựng và sửa truyền tệp; giao diện cài đặt người dùng; tối ưu gửi tệp. Minh chứng: [e53f917](https://github.com/Miio97/MiniMeetingRoom/commit/e53f917), [5e75b0e](https://github.com/Miio97/MiniMeetingRoom/commit/5e75b0e), [58407bc](https://github.com/Miio97/MiniMeetingRoom/commit/58407bc).
| 2380602267 | Lại Mỹ Toàn (`Miio97`) | Khởi tạo dự án Maven; bố cục PreJoin, theme và sidebar; chat realtime, thống kê mạng và giới hạn số người; sửa âm thanh phòng; lưu/khôi phục phiên đăng nhập theo thiết bị; chia sẻ âm thanh hệ thống; tích hợp các nhánh; dọn source và tài liệu bàn giao. Minh chứng: [151aaba](https://github.com/Miio97/MiniMeetingRoom/commit/151aaba), [1f9d03b](https://github.com/Miio97/MiniMeetingRoom/commit/1f9d03b), [45bab98](https://github.com/Miio97/MiniMeetingRoom/commit/45bab98). | [#3](https://github.com/Miio97/MiniMeetingRoom/pull/3), [#11](https://github.com/Miio97/MiniMeetingRoom/pull/11), [#13](https://github.com/Miio97/MiniMeetingRoom/pull/13), [#14](https://github.com/Miio97/MiniMeetingRoom/pull/14), [#19](https://github.com/Miio97/MiniMeetingRoom/pull/19), [#21](https://github.com/Miio97/MiniMeetingRoom/pull/21), [#23](https://github.com/Miio97/MiniMeetingRoom/pull/23), [#26](https://github.com/Miio97/MiniMeetingRoom/pull/26), [#28](https://github.com/Miio97/MiniMeetingRoom/pull/28), [#30](https://github.com/Miio97/MiniMeetingRoom/pull/30) |
| 2380601083 | Trần Văn Khoa (`VanKhoa2005`) | Xây dựng đăng nhập/đăng ký, tạo phòng; sửa logic phòng; xác thực email qua Gmail/OTP. Minh chứng: [5a678d3](https://github.com/Miio97/MiniMeetingRoom/commit/5a678d3), [7c4ee89](https://github.com/Miio97/MiniMeetingRoom/commit/7c4ee89), [4e27beb](https://github.com/Miio97/MiniMeetingRoom/commit/4e27beb), [c1890e1](https://github.com/Miio97/MiniMeetingRoom/commit/c1890e1). | [#4](https://github.com/Miio97/MiniMeetingRoom/pull/4), [#10](https://github.com/Miio97/MiniMeetingRoom/pull/10), [#18](https://github.com/Miio97/MiniMeetingRoom/pull/18), [#25](https://github.com/Miio97/MiniMeetingRoom/pull/25) |
| 2380600544 | Phạm Quý Gia Đức (tên nhóm cung cấp: `pduc2905`) | Quản lý phòng, chat realtime, theo dõi/thống kê mạng; tích hợp phòng, chat, video và truyền tệp trên nhánh `Duc`. Minh chứng: [94ac1a4](https://github.com/Miio97/MiniMeetingRoom/commit/94ac1a4), [85fff88](https://github.com/Miio97/MiniMeetingRoom/commit/85fff88), [33a7df0](https://github.com/Miio97/MiniMeetingRoom/commit/33a7df0). | [#9](https://github.com/Miio97/MiniMeetingRoom/pull/9) |
