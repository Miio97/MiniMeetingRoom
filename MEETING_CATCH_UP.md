# Nghe bù cuộc họp

## Cách dùng

1. Chạy lại backend Java đã cập nhật và mở phòng bằng client mới. Trong NetBeans, dùng `server.launcher.BackendMain` và `client.Main` theo cấu hình dự án. Chỉ chạy một backend trên cùng thư mục lưu tệp. Giữ các dịch vụ media và cấu hình mạng đang dùng.
2. Trên Desktop, mở **Cài đặt → Nghe bù cuộc họp**. Trên Web, mở **Cài đặt → Nghe bù**. Chủ phòng bật quyền cho cả phòng. Mặc định tắt với mỗi phiên mới. Chính sách dùng chung được thông báo cho thành viên. Không có danh sách người đang nghe bù.
3. Mỗi người chọn **Bắt đầu lưu tạm** nếu cần rời bàn, hoặc bật chế độ tự động khi chuyển sang tab khác. Chọn một phòng cần ưu tiên khi máy quá tải. Các phòng không được cấp quyền sẽ không kích hoạt tính năng.
4. Khi trở về, chọn **Nghe bù** hoặc **Trực tiếp**. Khi bắt đầu nghe bù, ứng dụng yêu cầu xác nhận tắt mic nếu đang phát. Muốn bật lại mic thì xác nhận về trực tiếp. Không tự bật mic khi phát xong.
5. Tua ±10 giây hoặc kéo thanh thời gian. Chọn tốc độ 1×, 1,25×, 1,5× mặc định, 2×, 2,5× hoặc 3×. Có thể chỉnh âm lượng và rút ngắn khoảng lặng. Mốc gọi tên, câu hỏi dựa trên sự kiện trợ lý đã phát hiện trong lúc lưu. Bấm mốc để nghe từ 10 giây trước đó.
6. Nghe bù vẫn tiếp tục nhận âm thanh mới. Ở tốc độ 1×, độ trễ có thể giữ nguyên nếu cuộc họp liên tục có tiếng nói. Khi bắt kịp, ứng dụng trả âm thanh về trực tiếp. **Dừng lưu tạm** giữ lại phần vừa thu trong cửa sổ 10 phút. **Xóa ngay** hoặc **Xóa âm thanh tạm** xóa phần đó. Tắt lựa chọn tự động nếu không muốn tiếp tục ở lần chuyển phòng sau.

## Cài đặt và kiểm thử cục bộ

Desktop dùng lại FFmpeg của ghi hình, gồm libopus và bộ lọc atempo. Đặt `ffmpeg.exe` trong `.tools/bin` của repo hoặc `tools` của bản đóng gói. Không cần model nhận diện giọng nói để nghe bù. Model của trợ lý chỉ liên quan đến các mốc gọi tên bằng giọng nói.

Web cần HTTPS hoặc localhost, AudioWorklet, WebCodecs có Opus và MediaSource phát được WebM Opus. Đảm bảo máy chủ phục vụ cả `catchup.js` và `catchup-pcm.js` từ bản Web mới. Dùng cấu hình API hiện tại. Ví dụ nếu backend local có địa chỉ HTTPS ở cổng 9443, từ `web_client` chạy

```powershell
flutter run -d web-server --web-hostname localhost --web-port 8080 --dart-define=API_BASE_URL=https://localhost:9443
```

Khi đóng gói Web theo quy trình của nhóm, chạy `flutter build web --release --no-pub --no-web-resources-cdn` trong `web_client`. Không sao chép riêng `main.dart.js` vì thiếu worklet và mã cầu nối. Trình duyệt có thể yêu cầu bấm vào tab để cho phép âm thanh hoặc tạm ngừng tab nền. Đoạn bị gián đoạn không thể khôi phục từ server.

## Dữ liệu và bảo vệ phiên

* Server giữ quyền trong RAM theo mã phiên phòng. Host gửi `RECORDING_CATCHUP` với trường boolean `allowed`. Server kiểm tra thành viên, vai trò, trả `RECORDING_REPLY` và phát `RECORDING_CHANGED`. Snapshot có `revision`, `catchUp` và `catchUpEpoch`. Không thay đổi bảng, SFU hoặc định dạng luồng WebRTC.
* `catchUpEpoch` tăng theo mỗi lần đổi quyền, kể cả khi quyền được tắt rồi bật lại trong quãng mất mạng. Phiên chỉ tiếp tục dùng bộ đệm cũ khi xác minh đúng quyền, epoch và phòng cũ. Khi mất kết nối, dừng lưu và khóa nghe. Sau khi mất kết nối quá hạn 2 phút, dùng cơ chế rời phòng của ứng dụng.
* Chỉ lấy âm thanh từ track nhận của người khác và nguồn âm thanh chia sẻ nhận được. Không mở mic, không thu âm hệ thống, không ghi thêm vào database hay tạo file nghe bù. Bộ đệm trong RAM độc lập với tính năng ghi hình. Mỗi phòng nền đang lưu có thể làm tăng băng thông nhận, CPU và RAM vì tiếp tục nhận audio.
* Phần âm thanh quá 10 phút bị loại, tối đa 600 trang, 3.000.000 byte dữ liệu nén và 256 mốc mỗi phòng. Giới hạn 5 phòng của ứng dụng tương ứng tối đa 4 phòng nền khi đang xem một phòng. Nếu có tín hiệu quá tải hoặc pin yếu, ứng dụng có thể tạm ngừng phòng nền không ưu tiên. Thông tin pin phụ thuộc thiết bị và trình duyệt. Phát hiện quá tải dựa trên các tín hiệu sẵn có, không bảo đảm phát hiện mọi trường hợp.
* Thu hồi, đổi phiên, rời phòng hoặc đóng ứng dụng sẽ ngắt các nguồn và loại bộ đệm. Khi máy đang ngoại tuyến, việc thu hồi được xử lý lúc xác minh lại. Chức năng không cung cấp xuất file. Không có bảo đảm xóa vật lý khỏi bộ nhớ ảo của hệ điều hành hoặc ngăn thiết bị sử dụng công cụ ghi âm khác.

## Mã nguồn chính

| Phần | Vị trí |
| --- | --- |
| Quyền trong phiên, role, sự kiện | `src/main/java/server/signalingapi/{RecordingPermissions,MeetingHandler,SignalingServer}.java` |
| Bộ đệm, trộn và phát Desktop | `src/main/java/client/catchup/{CatchUpBuffer,OpusReplay}.java` |
| Track nhận Desktop | `src/main/java/client/media/{AudioCallController,NativeAudioSession,ScreenCallController,SystemAudioController}.java` |
| Vòng đời và điều khiển Desktop | `client/UI/screens/MeetingScreen.java`, `client/UI/components/{CatchUpBar,MeetingAssistant}.java` |
| Luồng Web | `web_client/lib/state/{app_controller,catch_up,meeting_assistant}.dart`, `web_client/lib/platform/platform_{web,stub}.dart` |
| Giao diện Web | `web_client/lib/ui/{meeting_app,meeting_view,collaboration_view,catch_up_view}.dart` |
| Xử lý audio trình duyệt | `web_client/web/{index.html,catchup.js,catchup-pcm.js}` |
| Mobile | `docs/meeting-catch-up.md` trong repo Flutter riêng |

## Kiểm thử và giới hạn của số đo

Từ thư mục gốc, chạy các kiểm thử liên quan bằng Maven và Flutter đã cài, sau khi các dependency đã có sẵn.

```powershell
mvn -o "-Dexec.skip=true" "-Dtest=CatchUpBufferTest,RecordingPermissionsTest,AssistantTest,RecordingAudioTest,EffectsInputTest" test
Set-Location web_client
flutter analyze --no-pub
flutter test --no-pub --concurrency=1 test/assistant_test.dart test/meeting_sync_test.dart test/collaboration_test.dart test/ui_regression_test.dart
```

Có thể kiểm thử riêng trình duyệt bằng cách phục vụ `test/browser/catchup_check.html` và hai file JS nghe bù tại gốc cùng một máy chủ localhost thử nghiệm. Mở trang, bấm **Test catch-up**. Hai PeerConnection truyền track im lặng, kiểm tra tạo trang, phát 2×, tạm dừng, tua, chuyển 3×, bắt kịp và xóa. Thành công hiển thị `end:ok`. Không cần truy cập máy chủ cuộc họp hoặc micro.

| Phép đo cục bộ Desktop | 1 phòng | 4 phòng |
| --- | ---: | ---: |
| Dữ liệu nén với 600 trang 4.077 byte | 2.446.200 byte | 9.784.800 byte |
| Heap Java tăng khi nạp đủ trang mô phỏng và gọi GC trong JVM thử | 2,54 MB | 10,10 MB |
| Tổng working set lớn nhất quan sát được của các encoder FFmpeg đang chạy | 13,97 MB | 55,85 MB |
| Luồng Java thêm trong lúc mã hóa | 2 | 8 |
| Thời gian đến khi mọi bộ đệm có trang đầu trong một lượt chạy | 2,19 giây | 2,11 giây |
| CPU cộng dồn của JVM thử và tiến trình con trong cửa sổ khoảng 5 giây | 78 ms | 264 ms |

Nhóm kiểm thử đã chạy đạt 15/15 trên Java và 70/70 trên Flutter. Flutter analyze và build Web release thành công. Kiểm thử Edge bằng hai PeerConnection cục bộ trên mã JS của bản release trả về `end:ok`. Lặp lại phép thử đóng 1 và 4 encoder cho thấy sau 1 giây không còn tiến trình FFmpeg của bài thử và số luồng Java trở về mức ban đầu.

Dùng MB thập phân. Đo heap bằng trang mô phỏng, đo mã hóa riêng với PCM im lặng và lấy mẫu working set khoảng 500 ms một lần. Working set có thể đếm lặp vùng dùng chung. Đây là một lượt đo ngắn, không chứng minh bốn phòng khởi động nhanh hơn một phòng. Không bao gồm toàn bộ ứng dụng JavaFX, tải mạng, WebRTC, decoder đang phát hoặc bộ nhớ Web. Edge tạo 12.900 byte trong khoảng 3 giây trên nguồn thử, tương đương khoảng 2,58 MB nếu duy trì cùng kích thước trang trong 10 phút.

Cần thử tiếp với nhiều người thật trên các thiết bị mục tiêu. Kiểm tra độ rõ tiếng nói ở 3×, mic và loa khi chuyển tab, chia sẻ có tiếng, thu hồi khi offline, mốc gọi tên, bốn phòng nền thực tế, pin yếu và phiên dài. Không dùng số đo riêng của bộ đệm để dự đoán tổng tài nguyên cuộc họp.
