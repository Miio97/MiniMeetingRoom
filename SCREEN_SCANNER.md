# Quét nội dung màn hình chia sẻ

## Sử dụng

Người xem và người đang chia sẻ bấm **Quét nội dung** ở góc trên bên phải khung trình chiếu. Trên Desktop, người trình bày cũng có thể vào **Thao tác → Quét nội dung** ở thanh điều khiển nổi.

Ứng dụng giữ một ảnh ngay khi bấm nút. Slide đổi trong lúc chọn chế độ vẫn không làm đổi ảnh. Việc chụp chỉ lấy khung video chia sẻ, không lấy camera, cửa sổ khác, thao tác vẽ phủ của ứng dụng hay âm thanh. Cuộc gọi tiếp tục chạy.

* **Quét mã QR** đánh số từng mã. Chọn trên ảnh hoặc trong danh sách để xem nội dung. Mật khẩu Wi-Fi được ẩn trong danh sách. Chọn mã mới hiện chi tiết.
* **Nhận diện văn bản** đọc tiếng Việt và tiếng Anh cùng lúc. Chọn chữ trên ảnh hoặc trong ô văn bản. Danh sách tách website, email, điện thoại, IP và cổng, mã lớp/phòng có nhãn và khối mã nguồn. Chọn **Toàn văn** để trở về kết quả OCR ban đầu. Mã nguồn dùng font đơn cách, các khoảng thụt dòng được ước lượng.
* Có thể chỉnh nội dung trước khi sao chép. Nếu đang chọn một phần, ứng dụng chỉ sao chép phần đó. Nút **Mở liên kết** chỉ dành cho địa chỉ HTTP(S) hợp lệ hoặc địa chỉ bắt đầu bằng `www.`. Kiểm tra kỹ đích trước khi mở. Không tự chạy mã nguồn hoặc mở ứng dụng ngoài.
* **Chọn vùng** rồi kéo trên ảnh để đọc lại phần cần thiết. **Quét lại** thay ảnh cũ bằng khung mới nhất và chạy lại chế độ hiện hành. Thử khoanh riêng phần chữ nếu slide có cả QR và văn bản. Chữ nhỏ, mất nét và ký tự đặc biệt dễ bị đọc sai.

## Cài đặt và đóng gói

Từ thư mục gốc, trên máy phát triển có JDK, Maven và `tar`, chạy lệnh dưới đây trước khi chạy trực tiếp trong IDE hoặc build Flutter thủ công.

```powershell
java scripts/PrepareScanner.java both
```

Có thể thay `both` bằng `desktop` hoặc `web`. Lần đầu cần Internet để lấy thư viện và dữ liệu ngôn ngữ. Công cụ kiểm tra SHA-256 trước khi dùng. Cache nằm ở `.tools/scan-cache`. Khi cache đã đủ, có thể chạy `java scripts/PrepareScanner.java both offline`. Maven vẫn cần có ZXing Core 3.6.0 trong cache nếu build Java ở chế độ offline.

* **Desktop Windows x64** dùng `scripts/start-client.ps1` hoặc chạy lớp `client.Main` trong NetBeans sau khi chuẩn bị gói. Backend và dịch vụ phòng khởi động như trước. QR dùng ZXing từ Maven, OCR dùng JNA hiện có và DLL Tesseract 5.5.1, Leptonica 1.85.0 trong `.tools/scanner`. Khi đóng gói Client, `scripts/package-portable.ps1` chuẩn bị và chép tài nguyên vào `tools/scanner`. Bộ đóng gói EXE lấy cả thư mục `tools`. Giữ nguyên vị trí thư mục này cạnh `app`.
* **Flutter Web** dùng `scripts/start-web-meeting-server.ps1` để chuẩn bị và build, hoặc tự chạy `flutter build web --release --no-web-resources-cdn` trong `web_client` sau bước chuẩn bị. Không dùng `-SkipWebBuild` khi cần lấy thay đổi mới. Triển khai cả thư mục build, bao gồm `screen-scan.js`, `screen-scan.css`, `scan-worker.js` và `scan-assets/`. Khi tự host, cần cho tải worker, WebAssembly và dữ liệu ngôn ngữ cùng nguồn. Clipboard thường cần HTTPS hoặc localhost. Không cần CDN OCR.
* **Mobile** có tài liệu riêng `docs/screen-scanner.md` trong repo `mobile_client/MNR_Flutter`. Phần chạy trên Mobile chưa triển khai.

Các thư mục sinh ra được Git bỏ qua. Người nhận source mới phải chuẩn bị lại gói hoặc dùng script tương ứng. Bản đã đóng gói không cần người dùng tự cài Tesseract.

## Phạm vi dữ liệu và chi phí

Desktop đọc ảnh đã giải mã từ `ScreenCallController` và `VideoFrameMailbox`. Ảnh bị giới hạn bởi độ phân giải luồng thực nhận và giới hạn sẵn có của mailbox. Web lấy `videoWidth × videoHeight` của phần tử phát `SCREEN` chính. Camera và bản xem trước nhỏ không được chọn làm nguồn. Không tạo PeerConnection mới.

Không quét định kỳ. Trong khi hộp thoại mở, bộ kiểm tra 250 ms chỉ xác minh nguồn vẫn hợp lệ. Mỗi lần chỉ có một yêu cầu xử lý trong hộp thoại. Desktop dùng worker riêng, Web dùng Worker và chỉ tải tài nguyên của chế độ được chọn. Sau khi nhận diện, bộ OCR được giữ tối đa 60 giây khi rảnh để dùng lại, không giữ lịch sử kết quả. Đóng, chuyển phòng hoặc mất nguồn sẽ dọn giao diện và bỏ qua kết quả đến muộn. Tác vụ native đang chạy có thể phải kết thúc trước khi giải phóng bộ đệm. Nếu người trình bày đổi nội dung nhưng vẫn dùng cùng track và publication, phía nhận không thể phân biệt với đổi slide. Dùng **Quét lại** để lấy khung mới.

Không gửi ảnh hoặc kết quả lên máy chủ, không lưu lịch sử quét hoặc tệp ảnh. Nội dung đã sao chép thuộc clipboard của hệ điều hành. Trang đích nhận truy cập khi người dùng chủ động mở. Khi chia sẻ toàn màn hình, người khác có thể thấy cửa sổ kết quả. Windows cố gắng loại cửa sổ này khỏi ảnh chụp khi hệ thống hỗ trợ. Tránh mở nội dung nhạy cảm trên màn hình đang phát.

Dung lượng đo theo byte trên máy phát triển, trước nén, không gồm RAM hoặc bộ nhớ đệm của công cụ build.

| Thành phần | Byte |
| --- | ---: |
| Desktop gồm DLL, ngôn ngữ và giấy phép | 12 124 974 |
| ZXing Core JAR | 630 132 |
| Web, toàn bộ thư mục scan-assets | 9 567 908 |
| Trong đó, JS và WASM đọc QR | 1 003 065 |
| Trong đó, lõi OCR và ngôn ngữ Việt, Anh | 8 540 847 |

Một ảnh RGBA 1920 × 1080 chiếm khoảng 7,91 MiB. Mức sử dụng RAM lúc quét cao hơn vì còn bộ đệm hiển thị, xử lý và mô hình. Số đo dung lượng trên đĩa không phản ánh RAM cực đại.

## Kiểm chứng

Từ gốc dự án sau khi chuẩn bị tài nguyên, chạy các nhóm kiểm thử dưới đây. Nếu không có `mvn` trên PATH, dùng Maven đi kèm NetBeans. Bài OCR native cần Windows x64 và gói đã chuẩn bị.

```powershell
mvn "-Dexec.skip=true" "-Dtest=ScreenReaderTest,ScreenScanDialogTest,AssistantTest,CatchUpBufferTest,RecordingPermissionsTest" test
Set-Location web_client
flutter analyze --no-pub
flutter test --no-pub --concurrency=1 test/assistant_test.dart test/meeting_sync_test.dart test/collaboration_test.dart test/ui_regression_test.dart
```

Kiểm thử trình duyệt nằm ở `web_client/test/browser/scan_check.html`. Từ `web_client` có thể chạy `python -m http.server 8765 --bind 127.0.0.1` rồi mở [trang kiểm thử cục bộ](http://127.0.0.1:8765/test/browser/scan_check.html) trên Edge. Để tab hiện cho đến khi thấy `OK`. Trang dùng luồng canvas giả lập, không xin quyền thiết bị. Bài thử kiểm tra đổi slide trước khi chọn chế độ, hai QR, che mật khẩu, URL bị chặn, crop, chọn từ, đọc lại frame mới, đóng và thay nguồn trong khi xử lý.

### Kết quả tại lần bàn giao

| Phép kiểm tra | Kết quả |
| --- | --- |
| Maven, 5 lớp kiểm thử liệt kê ở trên | 18 đạt, không bỏ qua bài nào. Có bài mở hộp thoại JavaFX, thay ảnh gốc trước lúc nhận diện và vô hiệu hóa nguồn sau khi đọc. |
| Flutter, 4 tệp kiểm thử liệt kê ở trên | 70 đạt. Phân tích tĩnh không báo lỗi. Build Web release thành công. |
| Edge dùng video tạo từ canvas | Đạt trên script nguồn và trên tài nguyên lấy từ bản build release với đường dẫn có tiền tố phiên bản. Không chạy backend thật. |
| Đóng riêng bộ đọc Java vào JAR trong thư mục `app` và chép gói vào `tools/scanner` | Đọc được hai QR và chữ, kiểm tra sau 61,5 giây thấy handle OCR đã giải phóng, đọc lại thành công. |
| Chuẩn bị tài nguyên từ cache và kiểm tra cú pháp PowerShell | Đạt. |

Cần kiểm tra thêm với cuộc họp thực trên hai máy, bản EXE đã đóng gói, chất lượng chữ sau nén WebRTC và trình duyệt khác. Không suy ra độ chính xác trên tài liệu thật chỉ từ slide mẫu.
