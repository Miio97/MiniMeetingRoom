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

## Giọng nói tiếng Việt tích hợp sẵn

Mở **Cài đặt → Trợ lý thông minh → Nhận diện giọng nói cục bộ**. Công tắc mặc định tắt. Khi bật và vào phòng, trợ lý nạp mô hình và xử lý âm thanh trên thiết bị. Người dùng không cần tải gói riêng.

- **Desktop Windows x64** đi kèm mô hình và bốn DLL trong `tools/voice-vn-0.4`. Giải nén toàn bộ ZIP trước khi chạy. Nếu thiếu tệp, giải nén lại bản phát hành. Thư mục phát triển là `.tools/voice-vn-0.4`. Tham số JVM `-Dmmr.voice.dir=...` được ưu tiên. Nếu không có cả hai thư mục, ứng dụng vẫn nhận gói cũ ở `%LOCALAPPDATA%\MiniMeetingRoom\voice-vn-0.4`.
- **Web** chỉ yêu cầu Vosk khi đang ở trong phòng và bật nhận diện cùng ít nhất một chức năng dùng giọng nói. Đăng nhập, khôi phục phiên ở sảnh và xem danh sách phòng không tải gói. Lần đầu, trình duyệt tải thư viện và mô hình tiếng Việt `model.tar.gz` (khoảng 33,6 MB cho mô hình). Web Worker của Vosk tải và giải nén mô hình trên máy người dùng. Trong lúc chờ có thể tiếp tục họp. Trình duyệt có thể tải lại khi phiên bản Web đổi hoặc bộ nhớ đệm bị xóa. Cần HTTPS hoặc localhost, WebAssembly, Web Worker và AudioWorklet. Nếu âm thanh bị tạm dừng, bấm vào tab phòng.

### Chuẩn bị bản build

Các script `start-client.ps1`, `package-portable.ps1` (bao gồm EXE), `start-web-meeting-server.ps1` khi build và `deployment/build-images.ps1` tự chuẩn bị gói tương ứng. Với NetBeans hoặc Flutter chạy thủ công, chuẩn bị từ gốc dự án trên Windows trước lần đầu. Chọn `Desktop`, `Web` hoặc `Both`.

```powershell
.\scripts\prepare-assistant-voice.ps1 -Target Both
Set-Location web_client
flutter build web --release --no-web-resources-cdn
```

PowerShell và `tar.exe` giải nén các tệp sau khi kiểm tra SHA-256. Lần đầu cần mạng. Thêm `-Offline` để chỉ dùng kho `.tools/voice-cache` đã xác minh. Không đưa tệp nhị phân vào Git. Triển khai toàn bộ `web_client/build/web`, gồm `assistant-assets/vosk.js`, `model.tar.gz` và giấy phép đi kèm. Xem [hướng dẫn Web](WEB_CLIENT.md).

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

- Trợ lý giữ cách nhận diện tên trong chat theo từ hoặc cụm từ đầy đủ. Với giọng nói, trợ lý đợi Vosk chốt câu nên thông báo có thể đến sau khi người nói ngắt lời. Nếu Vosk bỏ mất tên hoặc người nói tắt mic giữa câu, trợ lý có thể bỏ sót.
- Trợ lý xét tên hiển thị, tên đăng nhập và các tên thường gọi cách nhau bằng dấu phẩy hoặc dấu chấm phẩy. Khi nghe “ơi”, “mời” hay “mời bạn”, trợ lý chấp nhận một số âm đầu gần nhau và cho phép lệch một ký tự với tên từ bốn chữ, cùng chữ đầu. Ví dụ “Híu ơi” có thể báo cho Hiếu, còn “tôi hiểu rồi” thì không. Hãy dùng “An ơi” hoặc “mời An” với tên ngắn. Các tên gần âm vẫn có thể bị nhầm.
- Khi nhận diện giọng nói đang bật, tắt **Gọi tên** vẫn cho phép **Chia sẻ** nghe lời nhắc từ người khác như “chưa thấy màng hình”. Trợ lý bỏ qua các câu như “không cần chia sẻ màn hình”. Mic của mình chỉ được xét khi đang phát, ví dụ “mọi người nhìn lên màn hình”. Trợ lý không mở mic mới và không dùng âm thanh của luồng chia sẻ.
- Bộ nhận diện dùng PCM của client. Hàng đợi có giới hạn. Trong mỗi phòng xử lý tối đa hai người nói từ xa đồng thời và một mic mình. Có thể bỏ sót khi nhiều người nói chồng, tên riêng được phiên âm khác hoặc tab bị trình duyệt đình chỉ. Âm báo và khả năng đưa tab lên trước phụ thuộc hệ điều hành.
- Camera dùng MediaPipe sẵn có, đọc ảnh trước hiệu ứng. Tính năng cục bộ không gửi thêm ảnh, PCM, transcript hoặc danh sách câu hỏi đến server. Chat, audio và video đã được người dùng phát vẫn truyền theo luồng họp bình thường. Giơ tay gửi lệnh `HAND_SET` đã có và dùng trạng thái phòng để hiển thị.
- Mã Java nằm ở `client.assistant`, `client.UI.components.MeetingAssistant`, các controller media và màn hình họp. Web dùng `lib/state/meeting_assistant.dart`, `lib/ui/assistant_view.dart`, `lib/platform/platform_web.dart` và `web/assistant*.js`. Tài liệu Mobile nằm trong repo Flutter riêng tại `docs/meeting-assistant.md`.

## Kiểm thử

Desktop và Web cùng đọc `web_client/test/voice_cases.txt`. Mỗi dòng ghi loại tín hiệu, kết quả mong đợi (1 là báo, 0 là bỏ qua), tên và câu đã nhận diện. Bộ này kiểm tra quy tắc sau khi chuyển giọng nói thành văn bản. Đo riêng số lần bỏ sót và báo nhầm khi thử bằng mic trong cuộc họp.

```powershell
mvn "-Dtest=AssistantTest,EffectsInputTest,CameraEffectsTest,RecordingAudioTest" test
Set-Location web_client
flutter analyze --no-pub
flutter test --no-pub --concurrency=1 test/assistant_test.dart test/meeting_sync_test.dart test/collaboration_test.dart test/ui_regression_test.dart
```

Để nghiệm thu thực tế, dùng hai tài khoản và hai phòng. Gọi tên từ phòng nền bằng chat và giọng nói, kiểm tra chấm đỏ và không nghe âm thanh phòng nền. Chuyển tab khi chia sẻ rồi thử bấm dừng. Dùng camera cục bộ, kiểm tra tài khoản thứ hai chỉ thấy trạng thái tay. Giữ tay mở, hạ 4 giây rồi giơ lại và cuối cùng hạ đủ 5 giây. Thử host hạ tay. Rời khung hình, thử bấm giữ trước khi đếm hết rồi thử lần nữa để kiểm tra thiết bị đã tắt thật.
