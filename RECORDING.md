# Ghi hình cục bộ

JavaFX desktop ghi vùng nội dung cuộc họp trên máy người ghi:
camera/bố cục hiện tại, màn hình chia sẻ, bảng trắng hoặc tài liệu đang xem.
Âm thanh trộn từ các nguồn cuộc họp đang có, gồm micro đang bật và tiếng chia sẻ;
không mở thêm micro, không đăng ký thêm luồng SFU. Không thu sidebar chat.

## Sử dụng

- Chủ phòng mở menu ghi hình để ghi trực tiếp hoặc cho phép từng thành viên.
- Thành viên chọn **Yêu cầu ghi hình**; chủ phòng duyệt/từ chối trong cùng menu.
- Chọn **Cân bằng · 720p/20 (mặc định)** cho cuộc họp thông thường.
- Chỉ báo REC và tên người ghi hiển thị cả khi ẩn thanh công cụ. Nhiều người có
  thể ghi riêng. Chủ phòng hiện tại có thể thu hồi quyền.
- Thanh thông tin phòng tự ẩn sau 3 giây khi không có chuột
  hoặc tiêu điểm bàn phím trên thanh. Giữ chuột trên vạch giữa mép trên 280 ms
  hoặc bấm/chạm vạch để mở ngay. Thanh trượt nổi giữ nguyên kích thước video.
  Chỉ báo đang ghi vẫn xuất hiện khi thanh này ẩn.
- **Tạm dừng ghi** ngừng thu cả hình và tiếng, đồng thời dừng đồng hồ. **Tiếp tục ghi**
  nối nội dung vào cùng tệp MP4. Khoảng tạm dừng không tính vào thời lượng.
- **Dừng và lưu bản ghi** hoàn tất tệp. Rời phòng, đóng phòng hoặc bị thu hồi quyền
  đều tự động lưu phần đã ghi, kể cả khi đang tạm dừng.

## Mất kết nối

Khi phòng chuyển sang trạng thái kết nối lại, desktop tạm dừng thu hình và tiếng,
giữ tệp cùng tiến trình FFmpeg trong thời gian phòng chờ kết nối lại (tối đa 2 phút).
Chủ phòng vẫn có thể thu hồi quyền của người đang mất mạng.

Nếu trở lại đúng phiên và máy chủ xác nhận còn quyền, bản ghi đang chạy sẽ tự
tiếp tục. Bản ghi đã được người dùng tạm dừng vẫn chờ bấm **Tiếp tục ghi**.
Nếu hết thời gian chờ, phiên kết thúc hoặc quyền bị thu hồi, desktop sẽ hoàn tất tệp.
Khi mất mạng, desktop nhận được quyết định thu hồi lúc kết nối lại.
Rời rồi vào lại phòng hoặc đổi thiết bị sẽ không mang theo quyền đã cấp.

| Cấu hình | Kích thước | FPS | Video mục tiêu | Audio |
|---|---|---|---|---|
| Tiết kiệm | 854×480 | 15 | 700 Kbps | 48 kHz, stereo, 96 Kbps |
| Cân bằng | 1280×720 | 20 | 1.500 Kbps | 48 kHz, stereo, 96 Kbps |
| Rõ chữ | 1920×1080 | 15 | 2.500 Kbps | 48 kHz, stereo, 96 Kbps |

720p có dung lượng lý thuyết khoảng 718 MB/giờ; bitrate thực tế thay đổi theo
encoder/nội dung. Hình được giữ tỷ lệ, có viền nếu cần. Bản ghi không thể có
chi tiết cao hơn video đang nhận. Cấu hình giữ cố định đến khi dừng ghi.

## Bố cục bản ghi

Phần nền trống dùng màu giao diện hiện tại và cập nhật khi đổi sáng/tối.
Khi đang xem chia sẻ, bộ ghi lấy khung hình từ luồng chia sẻ có sẵn, giữ đủ
bốn cạnh và co giãn đều theo hai chiều. Tên người chia sẻ và các ô thành viên
đang hiển thị nằm dưới nội dung nếu nguồn rộng bằng hoặc rộng hơn tỷ lệ đầu
ra, hoặc ở bên phải nếu nguồn hẹp hơn. Với nguồn 2,4:1 và bản ghi 720p, nội
dung chiếm khoảng 1.280 × 533 pixel. Phần nền còn lại giúp giữ đúng tỷ lệ.

Việc sắp xếp này chỉ áp dụng cho bản ghi. Khi dừng chia sẻ hoặc chuyển sang
bảng trắng hay tài liệu, bộ ghi trở lại vùng họp đang xem. Nếu chính bạn
chia sẻ màn hình trên desktop, bộ ghi lấy hình từ nguồn đã phát. Màn hình
xem trước khi chọn nguồn không được đưa vào bản ghi.

## Desktop

Tệp MP4 dùng H.264 (`libx264`, `veryfast`, 2 encoder threads, `yuv420p`) và AAC.
Chọn tên tệp mới trong hộp thoại lưu. Bản ghi phân mảnh giúp giữ những đoạn đã
ghi nếu ứng dụng bị gián đoạn. Tệp được hoàn tất trên luồng nền khi dừng.
Thu nhỏ cửa sổ sẽ dừng ghi để tránh lưu hình đứng mà không báo.

Desktop mở một micro khi luồng thoại được thiết lập. Sau khi chuyển về PCM
mono 48 kHz và lọc nhiễu, mỗi đoạn 10 ms đi đến cả WebRTC và bộ trộn của
bản ghi đang chạy. Tắt micro sẽ đóng thiết bị và loại bỏ callback đến muộn.
Tiếng người khác và tiếng chia sẻ vẫn đi vào bản ghi khi bạn tắt micro.

Client ưu tiên đường dẫn JVM `meeting.recording.ffmpeg`, sau đó tìm
`tools/ffmpeg.exe` và `.tools/bin/ffmpeg.exe` theo vị trí ứng dụng rồi theo thư
mục làm việc. Cuối cùng client kiểm tra PATH, WinGet Links và gói Gyan.FFmpeg
trong WinGet của người dùng hiện tại. Nếu IDE chưa nhận PATH mới, có thể chép
`ffmpeg.exe` vào `.tools/bin` tại thư mục chứa `pom.xml` rồi bấm **Ghi hình**
lại mà không cần rời phòng. Thư mục này không được đưa vào Git.

Các script đóng gói portable/EXE chép FFmpeg cục bộ vào `tools`, không tải công cụ lúc bắt đầu ghi.
Máy build phải có FFmpeg kèm `libx264`/AAC. Khi phân phối, cần kèm các tài liệu
và nguồn tương ứng theo giấy phép của bản FFmpeg được chọn; output `ffmpeg -L`
được lưu trong gói, không thay thế các nghĩa vụ phân phối của nhà cung cấp.

## Web

Web hiển thị tên người đang ghi và người tạm dừng. Chủ phòng vào
**Trong cuộc họp → Thành viên → Quyền ghi hình** để cho phép, duyệt, từ chối
hoặc thu hồi quyền. Số trên nút **Trong cuộc họp** báo số yêu cầu đang chờ.
Việc tạo tệp MP4 vẫn chỉ có trên ứng dụng desktop.

Trong phòng, web hiển thị trạng thái ghi hình. Để xem lại video đã quay trên desktop, mở **Bản ghi** ở sảnh và chọn tệp trên máy. Trình duyệt phát video cục bộ nếu hỗ trợ định dạng và codec của tệp.

Thư viện lưu tên tệp, dung lượng và ngày thêm theo tài khoản trên trình duyệt, tối đa 100 mục. Video vẫn nằm trên máy của bạn. Sau khi tải lại trang hoặc rời sảnh để vào phòng, hãy chọn lại tệp để phát. Xóa một mục trong thư viện vẫn giữ nguyên tệp gốc.

## Signaling và tài nguyên

Các lệnh gồm `RECORDING_SYNC`, `RECORDING_REQUEST`, `RECORDING_PERMISSION`
(`targetParticipantId`, `allowed`), `RECORDING_START`, `RECORDING_PAUSE`,
`RECORDING_RESUME` và `RECORDING_STOP`. Phản hồi `RECORDING_REPLY` và sự kiện
`RECORDING_CHANGED` chứa `revision` cùng các danh sách ID `requested`, `allowed`,
`active` và `paused`. `INTERACTION_SYNC.recording` cung cấp trạng thái cho người
mới vào phòng. Server chỉ lưu trạng thái trong RAM và chuyển quyền sang kết nối
mới sau khi xác thực `RESUME_ROOM`. Bản ghi nằm trên máy người ghi.

Desktop dùng hai kết nối TCP **loopback** để đưa raw video/PCM vào FFmpeg cục bộ;
chúng không kết nối đến server cuộc họp. Callback WebRTC chỉ đẩy PCM vào buffer
có giới hạn, encoder và ghi đĩa không chạy trên luồng UI/callback.

## Kiểm chứng

- `mvn "-Dtest=FfmpegLocatorTest,RecordingPermissionsTest,RecordingAudioTest,MicrophoneCaptureTest,MeetingFrameCaptureTest,DesktopRecorderTest,DesktopSceneRecordingTest,RecordingControlsDesignTest,RecordingRecoveryTest,WebRoomInteropTest" test`
- `RecordingRecoveryTest` ngắt kết nối TLS khi ghi và khi tạm dừng, kiểm tra
  kết nối lại, thu hồi quyền trong thời gian chờ, rời phòng và hết hạn.
  Bài kiểm thử rút thời gian chờ xuống 6 giây. Ứng dụng dùng 2 phút.
- Trong `web_client`: `flutter analyze`, `flutter test --no-pub`,
  `flutter build web --release --no-pub --no-web-resources-cdn`.
- Desktop test kiểm tra MP4 H.264/AAC và chênh thời lượng hai luồng <200 ms.
  `MeetingFrameCaptureTest` kiểm tra pixel thực từ JavaFX, cả khi vùng họp lệch
  trong parent và cần thêm viền. `DesktopSceneRecordingTest` ghi cảnh JavaFX đổi
  màu cùng âm chuẩn qua micro mô phỏng, rồi giải mã MP4 để kiểm tra hình
  thay đổi, có tiếng trước khi tắt micro, im lặng sau khi tắt và giữ đủ
  thời lượng. Các bài này bắt lỗi biến đổi hình và cắt mất dữ liệu
  khi dừng mà kiểm tra codec đơn thuần không phát hiện được.

Ngày 12/12/2026, bài thử ghi 3 giây trên JavaFX tạo MP4 720p/20 dài 3,04 giây
với hình đổi màu và âm chuẩn 440 Hz từ micro mô phỏng. Edge headless
ghi cảnh tổng hợp màu xanh và âm chuẩn trong 3,2 giây, phát lại đúng 1280×720,
tệp WebM 113.257 byte. Đây là số đo cảnh thử tổng hợp, không đại diện dung lượng
hoặc tải CPU của cuộc họp thực tế.

Chưa nghiệm thu cuộc họp nhiều thiết bị kéo dài 60 phút với camera/micro thật,
chưa có số đo CPU/RAM hoặc lưu lượng server trước/sau trong điều kiện đó.
Cần chạy thử cả hai client trên máy đích, kiểm tra đồng bộ A/V, chất lượng thoại,
đổi bố cục/thiết bị, ổ đĩa đầy và theo dõi CPU, working set của app/FFmpeg/browser
cùng lưu lượng server. Không suy diễn số đo tải thực tế từ các bài smoke test.
