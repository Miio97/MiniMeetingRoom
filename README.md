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
- Chat realtime và chia sẻ tệp trực tiếp giữa các client qua WebRTC, có kiểm tra SHA-256.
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
| Cá nhân | Hai ô bằng nhau, tự xếp ngang hoặc dọc | WebRTC trực tiếp hoặc qua TURN |
| Giải trí | Lưới tối đa 12 ô, vượt 12 thì ô cuối mở danh sách người còn lại | SFU |
| Họp nhóm | Ô chính và một ô nổi | SFU |
| Giảng dạy | Ô chính và ba ô bên phải | SFU |
| Hội thảo | Ô chính và năm ô phía trên | SFU |

Phòng Cá nhân giới hạn hai người tính cả chủ phòng. Các loại khác tiếp nhận theo
tải của máy chủ. Số ô hiển thị phụ thuộc bố cục, độc lập với số người được tham gia.
Xem [quy tắc chất lượng và chia sẻ](WEB_CLIENT.md#bố-cục-simulcast-và-đồng-bộ-theo-sự-kiện).

### Chạy riêng theo vai trò

Với hai máy, dùng [hướng dẫn triển khai hai VPS](deployment/HAI-VPS.md).
Xem [hướng dẫn cho bốn VPS](deployment/README.md) để chọn lớp khởi chạy trong NetBeans,
đóng gói image riêng, cấu hình ICE, HTTPS và theo dõi VPS trên Admin Desktop.
Hai máy SFU dùng cùng phần mềm Go. Backend chọn SFU khi mở phòng và giữ nguyên đến lúc đóng.
Sau bản 016, sao lưu MySQL, dừng backend và chạy [017-resource-routing.sql](scripts/017-resource-routing.sql)
trên database ứng dụng trước khi chạy backend mới. Bản này giữ các procedure cũ,
thêm thủ tục tạo phòng v3, vào phòng v2 và bảng lưu lệnh ngừng nhận mới của Admin.
Tiếp tục chạy [018-publish-admin.sql](scripts/018-publish-admin.sql) trong cùng database
trước khi bật backend mới. Bản 018 sao chép cấu hình đang chạy thành bản nháp dùng chung
và tạo nơi lưu danh mục hiệu ứng đã phát hành. Chạy lại giữ nguyên bản nháp.
Trước khi chạy [019-deployment.sql](scripts/019-deployment.sql) cho OTP, lịch và thủ tục tạo phòng v4,
kiểm tra `MMR_Phong_Van_Hanh.Loai_Phong`. Nếu thiếu cột này, áp dụng
[014-room-color-labels.sql](scripts/014-room-color-labels.sql), kể cả khi đã chạy `014-sfu-admin-indexes.sql`.

### Tra cứu SFU cho Admin Desktop

Sau bản 012, chạy [013-sfu-admin.sql](scripts/013-sfu-admin.sql) rồi
[014-sfu-admin-indexes.sql](scripts/014-sfu-admin-indexes.sql) trên cùng database.
Hai script có thể chạy lại. Quyền quản trị gắn với mã tài khoản trong
`Quan_Tri_Vien`. Server kiểm tra quyền ở mỗi yêu cầu qua kênh TLS của Desktop.

`MeetingSession.adminSfuList(null)` lấy danh sách máy cùng số phòng đang phân bổ.
`adminSfuAllocations(sfuId, activeOnly, null)` lấy phân bổ mới nhất trước.
Để `sfuId` là `null` để xem tất cả máy. Khi `activeOnly` bằng `false`, kết quả
bao gồm cả các lần phân bổ đã kết thúc. Mỗi trang trả về tối đa 50 phần tử
trong `items`. Nếu `hasMore` bằng `true`, truyền `sfuId` hoặc `allocationId`
của phần tử cuối làm mốc cho trang tiếp theo của danh sách tương ứng.

Các truy vấn chỉ đọc dữ liệu đã lưu. Hai máy mẫu ở trạng thái chưa cấu hình
cho đến khi triển khai cơ chế phân bổ phòng trên nhiều SFU.

### Bảng quản trị JavaFX

Sau 014, áp dụng [015-desktop-admin.sql](scripts/015-desktop-admin.sql) trên MySQL 8.
Khởi động lại server, mở Desktop mới và đăng nhập với tài khoản có trong
`Quan_Tri_Vien`. Bản Web chỉ hiển thị các chức năng cho người dùng.
Người dùng gửi yêu cầu trong **Trợ giúp và phản hồi** trên Web và Desktop.

- Dashboard lấy số tài khoản trực tuyến, số người đang họp, số phòng mở và số đo máy chủ mỗi 5 giây khi đang xem. Mỗi tài khoản trực tuyến chỉ tính một lần. Biểu đồ dùng giờ Việt Nam, tuần bắt đầu vào thứ Hai. Server lưu số đăng ký theo ngày và dùng lại kết quả thống kê tối đa 5 phút.
- **Lưu bản nháp** giữ thay đổi trên server để các quản trị viên cùng chuẩn bị. Nhấn **Đồng bộ** trên thanh quản trị, xem danh sách thay đổi và xác nhận để áp dụng tên, logo, chủ đề mặc định, giới hạn, bảo trì, thông tin cập nhật, FAQ và danh mục Khám phá cùng lúc. Chỉ dữ liệu đã lưu mới được phát hành. Nếu bản nháp thay đổi trong lúc xác nhận, xem lại rồi đồng bộ lại.
- Trong **Cấu hình và cập nhật → Ứng dụng → Chọn logo**, dùng PNG hoặc JPEG tối đa 200 KB (204.800 byte), mỗi cạnh tối đa 1.600 px. Khi ảnh vượt 30.000 byte, Admin tự tối ưu trước khi gửi và giữ nền trong suốt của PNG. Khung xem trước hiển thị bản sẽ gửi cho Desktop và Web. Tệp gốc trên máy vẫn giữ nguyên.
- Nếu máy chủ cũ chưa hỗ trợ bản nháp, Admin ghi rõ rằng bản nháp chỉ nằm trong cửa sổ hiện tại. Đồng bộ trong chế độ đó chỉ gửi cấu hình. Cập nhật backend và áp dụng bản 018 để lưu bản nháp dùng chung, nhận logo và phát hành cả danh mục hiệu ứng.
- Lệnh ngừng nhận phòng, trả lời phản hồi và xóa vĩnh viễn trong thùng rác có hiệu lực riêng. Chế độ chặn khi bảo trì giữ cuộc họp hiện có. Xem nhật ký trong **Cấu hình và cập nhật**.
- Tác vụ chạy lần đầu sau khoảng 5 giây, sau đó mỗi phút, tối đa 50 phòng mỗi lượt. Với phòng đã mở, kể cả phòng đặt lịch, thời hạn lưu tính từ lần đóng gần nhất (mặc định 30 ngày). Lịch chưa từng mở và phòng giữ chỗ tương ứng vào thùng rác khi hủy hoặc hết hạn mở (mặc định 10 phút sau giờ bắt đầu). Phòng đang họp, đang có người hoặc đang phân bổ cho SFU được giữ lại.
- Cài SQL chỉ chuẩn bị cấu trúc dữ liệu. Từ khi chạy server mới, mục trong thùng rác không thể mở lại hay khôi phục. Chỉ Admin có thể xác nhận xóa vĩnh viễn. Server kiểm tra lại và khóa các bản ghi trong giao dịch trước khi xóa.

#### Khám phá

Sau 015, chọn database `mini_meeting_room` và chạy [016-admin-effects.sql](scripts/016-admin-effects.sql)
trên MySQL 8. Script tạo danh mục trong database đang chọn. Lần đầu có 3 sticker,
16 filter và mục phông nền trống. Chạy lại giữ nguyên thay đổi của Admin, kể cả mẫu đã xóa.

Sau khi cài đến bản 019, khởi động lại server và mở bản Desktop mới bằng tài khoản Admin.
Trong **Khám phá**, chọn Sticker, Filter hoặc Phông nền để tìm, thêm, sửa, ẩn/hiện,
sắp xếp hoặc xóa mẫu. Nút **Thử với camera** mở camera trên máy quản trị viên.
Xóa bộ lọc tìm kiếm trước khi đổi thứ tự. Nếu danh mục vừa được Admin khác sửa, tải lại
để lấy bản mới trước khi lưu. Các thao tác được ghi vào nhật ký quản trị.

Ảnh PNG/JPEG tối đa 4 MiB, 16 triệu điểm ảnh và 8192 px mỗi chiều. Server nén lại,
giới hạn cạnh dài của sticker ở 512 px và phông nền ở 1600 px. Sao lưu cả thư mục
`storage/effects/` trong thư mục chạy server cùng với database. Mẫu đã xóa không qua
thùng rác. Ảnh được giữ khi bản đã phát hành còn tham chiếu đến ảnh đó.

Cập nhật ứng dụng Admin, Desktop và Web lần đầu để hỗ trợ đồng bộ. Kiểm tra cả ba
danh mục rồi nhấn **Đồng bộ** lần đầu để thay bộ mặc định đi kèm ứng dụng.
Chỉ mẫu đang hiển thị được gửi cho người dùng. Desktop qua TLS và Web qua WSS
nhận thông báo từ cùng backend. Khi mở Khám phá hoặc có thay đổi, client lấy
danh mục và tải ảnh theo từng phần. Thiết bị mất kết nối lấy lại dữ liệu sau khi
kết nối lại. Thư viện cá nhân được giữ trên thiết bị. Có thể sao chép mẫu hệ thống
để chỉnh riêng. Trong cuộc họp, áp dụng lại hiệu ứng nếu muốn đổi mẫu đang dùng.
Thay đổi mã chương trình vẫn cần phát hành phiên bản mới.

#### Theo dõi VPS

Backend tự đo tài nguyên trên máy đang chạy. Để bổ sung máy ngoài, cấu hình một
khóa ngẫu nhiên riêng dài ít nhất 32 ký tự cho mỗi máy ở backend, qua
`MMR_MONITOR_KEY_SFU_01`, `MMR_MONITOR_KEY_SFU_02`, `MMR_MONITOR_KEY_STUN`
hoặc các khóa `monitor.key.sfu-01`, `monitor.key.sfu-02`, `monitor.key.stun`
trong `config/auth-server.properties`. Trên từng VPS đặt biến `MMR_AGENT_KEY`
trùng khóa tương ứng. Giữ các khóa ngoài Git.

Build bằng JDK của dự án. Chép phần mã đã biên dịch và thư viện sang VPS.
Ví dụ trên Linux với chứng chỉ HTTPS tin cậy, thay tên miền và mã máy tương ứng.

```sh
mvn compile dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory=target/dependency
java -cp "target/classes:target/dependency/*" server.admin.HostMonitor https://meeting.example.com:9443 sfu-01
```

Trên Windows dùng `target/classes;target/dependency/*`. Chương trình gửi mẫu mỗi
5 giây. Sau 20 giây mất tín hiệu, Dashboard báo mất kết nối. CPU, RAM, phần trăm
dung lượng ổ chứa thư mục chạy và Mbps gửi/nhận là số liệu cấp máy. Phân bổ
phòng lấy từ cơ sở dữ liệu SFU.

Trong **Admin → Dashboard → Hạ tầng máy chủ**, mở bảng trước khi có người vào
hoặc rời phòng. Khi số tài khoản đang họp thay đổi, Admin lấy mẫu liền trước
làm mốc và cập nhật chênh lệch khoảng 5 giây một lần. Bấm **Lấy mốc** để so
sánh từ mẫu hiện tại, ví dụ trước khi bật camera. Mốc được thay thế vào lần
thay đổi số người tiếp theo. Ổ đĩa được đo lại mỗi 60 giây.

CPU và ổ đĩa tính theo điểm phần trăm. RAM tính theo MiB nếu biết tổng RAM,
nếu thiếu thì dùng điểm phần trăm. Gửi và nhận tính theo Mbps. Mỗi dòng phản
ánh toàn bộ tải trên một VPS. Số người là tổng tài khoản đang họp trên toàn
hệ thống. Hai người vào và ra trong cùng kỳ có thể bù trừ nhau. Dùng **Phân
bổ phòng** để xem phòng đang nằm trên SFU nào.

Số nguồn phát lấy từ trạng thái SFU. Để xem số phiên TURN, dùng bản Coturn hỗ trợ
[Prometheus](https://github.com/coturn/coturn/blob/master/examples/etc/turnserver.conf).
Chặn truy cập từ bên ngoài đến cổng số liệu trước khi bật `prometheus`.
Agent STUN đọc `turn_total_allocations` tại `http://127.0.0.1:9641/metrics`.
Nếu đổi cổng, đặt `TURN_METRICS_PORT` trong Compose hoặc `MMR_TURN_METRICS_PORT`
khi chạy agent trực tiếp. Dấu gạch ngang cho biết chưa có số liệu.

#### Email cảnh báo tài nguyên

Trên backend đã áp dụng bản 015, đặt `MMR_MONITOR_ALERT_EMAIL` hoặc
`monitor.alert.email` trong `config/auth-server.properties` thành một địa chỉ
nhận cảnh báo, rồi khởi động lại backend. Để trống để tắt. Backend dùng chung
cấu hình SMTP gửi OTP và nhắc lịch. Chỉ cấu hình SMTP và địa chỉ nhận ở backend.

Khi bật, backend kiểm tra tài nguyên mỗi 5 giây kể cả khi Admin đã đóng ứng dụng.
Để tính phần trăm mạng, đặt tốc độ đường truyền gửi và nhận thực tế của từng VPS
theo Mbps. Ví dụ cho máy `sfu-01` có đường truyền 1 Gbps mỗi chiều

```properties
monitor.sfu-01.up.mbps=1000
monitor.sfu-01.down.mbps=1000
```

Thay `sfu-01` bằng `backend`, `sfu-02` hoặc `stun` cho các máy khác. Biến môi trường
tương ứng có dạng `MMR_MONITOR_SFU_01_UP_MBPS`. Mỗi chiều thiếu tốc độ hợp lệ
sẽ được bỏ qua khi tính cảnh báo mạng. CPU, RAM và ổ đĩa vẫn được kiểm tra.

Backend gửi email khi từng chỉ số đạt 90%, tăng lên 92% hoặc giảm về mức
80% trở xuống ổn định 30 giây. Các thay đổi cùng máy trong một lần kiểm tra
được gộp chung. Mẫu đầu tiên từ 92% chỉ tạo một cảnh báo. Khi SMTP lỗi,
backend thử lại sau một phút nếu tình trạng vẫn còn. Trạng thái cảnh báo nằm
trong RAM và được tính lại khi khởi động. Email không thực thi lệnh điều khiển
máy chủ. Cần giám sát từ bên ngoài nếu muốn phát hiện chính backend mất kết nối.

#### Công bố bản cập nhật

Với Web, chạy `java scripts/PrepareEffects.java web` tại thư mục gốc để chuẩn bị
MediaPipe và các mô hình xử lý camera. Chạy `.\scripts\prepare-assistant-voice.ps1 -Target Web`
để đóng gói [Vosk tiếng Việt](MEETING_ASSISTANT.md). Sau đó build trong `web_client` bằng
`flutter build web --release --no-web-resources-cdn --dart-define=MMR_WEB_VERSION=1.0.1`.
Triển khai bản build trước, dùng `-SkipWebBuild` nếu khởi động bằng script và đã có
bản build. Công bố số phiên bản tương ứng tại **Cấu hình và cập nhật → Bản cập nhật**.

Với Desktop, tạo cặp khóa Ed25519 một lần ở thư mục gốc dự án. Đặt khóa riêng
trong thư mục bảo mật đã tồn tại bên ngoài dự án. Đóng gói khóa công khai
`update-public.der` cùng bản Desktop đầu tiên và các bản về sau.

```powershell
java scripts/SignDesktopUpdate.java init D:/Keys/mmr-private.der src/main/resources/update-public.der
```

Dùng `-AppVersion 1.0.1` khi chạy `scripts/package-client-exe.ps1`. Có thể chỉ định
`-UpdatePublicKey D:/Keys/update-public.der` nếu lưu khóa công khai bên ngoài dự án.
Nếu thiếu khóa, Desktop vẫn đồng bộ cấu hình và hiệu ứng nhưng không tải bộ cài
từ trang Trợ giúp. Script tạo thư
mục ứng dụng, cần đóng gói cả thư mục thành bộ cài độc lập trước khi ký.
Tệp EXE khởi chạy trong thư mục này cần các thư viện đi kèm.

```powershell
java scripts/SignDesktopUpdate.java sign D:/Keys/mmr-private.der 1.0.1 D:/Releases/MMR-Setup.exe
```

Đưa đúng bộ cài đã ký lên HTTPS. Nhập phiên bản, URL và chữ ký Base64 mà lệnh
in ra vào trang phát hành. Lưu bản nháp rồi nhấn **Đồng bộ** sau khi đã kiểm tra cả
bản Web và Desktop. Desktop kiểm tra chữ ký của phiên bản và mã SHA-256
khi tải, lưu bộ cài đã xác minh trong Downloads để người dùng tự chạy.

## Chạy nhanh

1. Giữ cấu hình server riêng, chứng chỉ và database đã hoạt động; không chép mẫu đè lên chúng.
2. Trong NetBeans, Run File `src/main/java/server/Main.java`; chờ `MMR_MEETING_SERVER_READY`.
3. Run File `src/main/java/client/Main.java`, hoặc Run Project.

`server.Main` bật web mặc định. Khi chạy từ NetBeans, chuẩn bị hiệu ứng và build Flutter Web theo [hướng dẫn phát hành](#công-bố-bản-cập-nhật). Web mặc định tại `https://localhost:9443`, WSS tại `wss://localhost:9444/signaling`. Cấu hình `web.enabled=false` tắt web khi chạy Java trực tiếp. Script web đặt `MMR_WEB_ENABLED=true` cho lần chạy đó.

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

Chọn **Gửi tệp**. Từng người bấm **Tải** sẽ kết nối WebRTC đến máy gửi, ưu tiên trực tiếp rồi thử TURN nếu có. Giữ nguồn tệp và phòng họp mở. TURN chỉ chuyển tiếp dữ liệu và có sử dụng băng thông VPS. Web giới hạn 512 MiB, Desktop 1 GiB. Admin có thể hạ giới hạn mỗi tệp.

Lưu tạm trên server mặc định tắt. Khi Admin bật `FILE_BACKUP` và đồng bộ, người gửi có thể cho phép lưu tạm riêng từng tệp. Nếu người nhận báo kết nối thất bại sau khi đã thử WebRTC, máy gửi mới tải bản dự phòng lên cho phòng. Bản lưu được dọn khi đóng phòng. 10 GiB là hạn mức chung của kho, không cấp phát trước. Ảnh chèn vào bảng trắng và ghi chú qua kho chung cũng cần quyền lưu tạm và xác nhận.

### Lịch hẹn

Backend MySQL cần cột `MMR_Phong_Van_Hanh.Loai_Phong` khi khởi động. Nếu thiếu, dừng Backend, sao lưu database rồi chạy [014-room-color-labels.sql](scripts/014-room-color-labels.sql) trên database MiniMeeting. Cột này cho phép giá trị `NULL` để giữ nguyên các phòng cũ. Nếu đã áp dụng bản 019, chỉ cần bổ sung cột còn thiếu rồi khởi động lại Backend.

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
6 chữ số. Ghi nhớ mã đã chọn để mở phòng trong thời hạn do quản trị viên đặt (mặc định 10 phút). Nếu không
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
