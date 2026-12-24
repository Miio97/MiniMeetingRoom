# Trợ lý thông minh trong phòng họp

## Dùng thử

Mở **Cài đặt → Trợ lý thông minh** ở sảnh hoặc ở phần cài đặt thiết bị trong phòng. Cài đặt được lưu cho tài khoản trên thiết bị hoặc trình duyệt hiện tại. Phòng khác có danh sách câu hỏi, đồng hồ và thông báo riêng. Tên hiển thị và tên đăng nhập được nhận diện tự động. Có thể thêm tên thường gọi, ví dụ `Khoa, anh Khoa`.

| Chức năng | Mặc định và cách dùng |
| --- | --- |
| Gọi tên | Bật cho chat chung. Khi tab phòng ở nền, chấm đỏ đánh dấu tab có người gọi. Chạm thông báo để xem phòng khi hệ điều hành cho phép. Giãn báo 15 giây mỗi phòng. |
| Chia sẻ | Nhắc nếu người khác báo chưa thấy màn hình. Bấm để mở bộ chọn nguồn. Nếu đang chia sẻ khi chuyển phòng hoặc thu nhỏ, có thể tiếp tục hoặc dừng. Web dùng chung sự kiện ẩn tab cho cả hai trường hợp. |
| Câu hỏi | Bấm nút **?** để xem và mở tin gốc nếu còn trong danh sách chat đã tải. **Đã trả lời** và **Không quan tâm** chỉ tác động đến danh sách của bạn. Có thể ẩn 5, 15, 30 phút, đến lúc rời phòng hoặc tắt trong cài đặt. Tối đa 50 câu và 1.024 ID chống trùng trong RAM. |
| Bảo vệ camera | Tắt mặc định. Khi bật, mặc định sau 10 giây không thấy mặt sẽ tắt camera. Chọn từ 6 đến 120 giây. Trong 5 giây cuối có nút **Giữ camera**. Không tự mở lại sau khi bảo vệ đã tắt. Độ tin cậy phụ thuộc ánh sáng, góc nhìn và model. Bất kỳ khuôn mặt nào được nhận diện cũng sẽ ngắt đếm. |
| Giơ tay | Tắt mặc định. Mở lòng bàn tay hướng camera liên tục khoảng 1 giây để giơ. Mất cử chỉ liên tục 5 giây mới hạ tay do trợ lý giơ. Muốn dùng khi không phát video, bật cử chỉ rồi chọn **Mở camera chỉ để nhận cử chỉ** trong cài đặt của phòng. Camera vật lý vẫn hoạt động, có chỉ báo để tắt. Không muốn mở thiết bị thì dùng nút giơ tay thủ công. |

Khi thiết bị không trả kết quả camera, bộ đếm không suy đoán vắng mặt. Nếu cần bảo đảm riêng tư, hãy bấm tắt camera. Chuyển tab phòng giải phóng camera cử chỉ. Quy tắc này không thay đổi cơ chế chuyển tab của camera đã phát trước đó trong dự án.

## Cài gói giọng nói nếu cần

Mặc định tắt. Không tải Vosk khi Maven khởi động và không thêm model vào Git. Bản Desktop cần Windows x64, JNA đã có trong dự án. Bản Web cần HTTPS hoặc localhost, WebAssembly, Web Worker và AudioWorklet. Máy chạy script cần PowerShell, tar.exe và truy cập HTTPS tới các nguồn bên dưới.

Từ thư mục gốc chạy **một** trong các lệnh sau. Chọn Desktop trên máy dùng client. Chọn Web trên máy build ứng dụng Web. Chọn Both nếu dùng chung máy.

```powershell
.\scripts\prepare-assistant-voice.ps1 -Target Desktop
.\scripts\prepare-assistant-voice.ps1 -Target Web
.\scripts\prepare-assistant-voice.ps1 -Target Both
```

Script kiểm tra SHA-256 trước khi giải nén và từ chối ghi đè thư mục có sẵn. Nếu một gói đã cài, chỉ chọn gói còn thiếu.

- **Desktop** lưu tại `%LOCALAPPDATA%\MiniMeetingRoom\voice-vn-0.4`. Cần `model\am\final.mdl`, các thư mục đi kèm model và 4 DLL nằm trực tiếp trong thư mục gói. Có thể đổi vị trí bằng `-DesktopDirectory` kèm tham số JVM `-Dmmr.voice.dir=...` tương ứng. Mở lại cài đặt để bật. Chạy client theo cấu hình NetBeans đang dùng. Không cần đổi file config kết nối.
- **Web** tạo `web_client/web/assistant-assets/vosk.js` và `model.tar.gz`. Build lại theo lệnh dưới và triển khai cả thư mục `web_client/build/web` theo [hướng dẫn Web](WEB_CLIENT.md). Không đặt thư mục gói ở nơi khác nếu dùng đường dẫn mặc định. Khi người dùng bật giọng nói và vào phòng, trình duyệt lấy tài nguyên tĩnh từ cùng máy chủ. Bấm trong trang nếu AudioContext đang bị tạm dừng. Bật thông báo Desktop trong phần thông báo Web và cấp quyền trình duyệt nếu cần thông báo hệ điều hành.

```powershell
Set-Location web_client
flutter build web --release --no-web-resources-cdn
```

Để gỡ, tắt tùy chọn giọng nói trước. Với Desktop đóng ứng dụng rồi bỏ riêng thư mục `voice-vn-0.4`. Với Web, người triển khai bỏ riêng `assistant-assets` khỏi nguồn, build lại và triển khai bản mới. Trình duyệt có thể giữ gói trong dữ liệu của trang. Xóa toàn bộ dữ liệu trang cũng có thể đăng xuất tài khoản và mất các lựa chọn cục bộ.

### Tài nguyên đã đo

| Gói | Kích thước |
| --- | ---: |
| [Model tiếng Việt Vosk small VN 0.4](https://alphacephei.com/vosk/models) ZIP | 33.656.337 byte |
| Model giải nén | 53.290.365 byte |
| DLL Windows từ [Vosk 0.3.45](https://repo.maven.apache.org/maven2/com/alphacephei/vosk/0.3.45/) | 54.040.350 byte |
| [vosk-browser 0.0.8](https://github.com/ccoreilly/vosk-browser) JS/WASM | 5.804.767 byte |
| Model Web đóng gói tar.gz trong lần thử | 33.570.270 byte |

Kích thước trên đĩa khác RAM khi chạy. Windows dùng chung một model cho các phòng trong cùng tiến trình. Mỗi tab Web đang nhận diện có worker và model riêng. Máy yếu hoặc mở nhiều tab có thể tốn RAM, CPU và băng thông nhận âm thanh. Các phòng nền vẫn tắt đầu ra loa. Tắt giọng nói khi cần tiết kiệm tài nguyên.

## Luồng xử lý và giới hạn

- Chat và giọng nói dùng quy tắc từ khóa tiếng Việt. Không có tóm tắt AI hoặc dịch vụ nhận diện từ xa. Nhận diện lời của người khác để tìm tên và tín hiệu chưa thấy màn hình. Mic của chính mình chỉ được xét khi đang phát, ví dụ “mọi người nhìn lên màn hình”. Không mở mic mới, không dùng audio của luồng chia sẻ.
- Bộ nhận diện dùng PCM của client. Hàng đợi có giới hạn. Trong mỗi phòng xử lý tối đa hai người nói từ xa đồng thời và một mic mình. Có thể bỏ sót khi nhiều người nói chồng, tên riêng được phiên âm khác hoặc tab bị trình duyệt đình chỉ. Âm báo và khả năng đưa tab lên trước phụ thuộc hệ điều hành.
- Camera dùng MediaPipe sẵn có, đọc ảnh trước hiệu ứng. Tính năng cục bộ không gửi thêm ảnh, PCM, transcript hoặc danh sách câu hỏi đến server. Chat, audio và video đã được người dùng phát vẫn truyền theo luồng họp bình thường. Giơ tay gửi lệnh `HAND_SET` đã có và dùng trạng thái phòng để hiển thị.
- Mã Java nằm ở `client.assistant`, `client.UI.components.MeetingAssistant`, các controller media và màn hình họp. Web dùng `lib/state/meeting_assistant.dart`, `lib/ui/assistant_view.dart`, `lib/platform/platform_web.dart` và `web/assistant*.js`. Tài liệu Mobile nằm trong repo Flutter riêng tại `docs/meeting-assistant.md`.

## Kiểm thử

```powershell
mvn "-Dtest=AssistantTest,EffectsInputTest,CameraEffectsTest,RecordingAudioTest" test
Set-Location web_client
flutter analyze --no-pub
flutter test --no-pub --concurrency=1 test/assistant_test.dart test/meeting_sync_test.dart test/collaboration_test.dart test/ui_regression_test.dart
```

Để nghiệm thu thực tế, dùng hai tài khoản và hai phòng. Gọi tên từ phòng nền bằng chat và giọng nói, kiểm tra chấm đỏ và không nghe âm thanh phòng nền. Chuyển tab khi chia sẻ rồi thử bấm dừng. Dùng camera cục bộ, kiểm tra tài khoản thứ hai chỉ thấy trạng thái tay. Giữ tay mở, hạ 4 giây rồi giơ lại và cuối cùng hạ đủ 5 giây. Thử host hạ tay. Rời khung hình, thử bấm giữ trước khi đếm hết rồi thử lần nữa để kiểm tra thiết bị đã tắt thật.
