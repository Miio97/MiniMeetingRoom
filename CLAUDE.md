# CLAUDE.md

Các nguyên tắc hướng dẫn hành vi nhằm giảm thiểu những lỗi phổ biến khi mô hình ngôn ngữ lớn (LLM) viết mã. Kết hợp với các hướng dẫn riêng của dự án khi cần thiết.

**Sự đánh đổi:** Những nguyên tắc này ưu tiên sự thận trọng hơn tốc độ. Đối với các tác vụ đơn giản, hãy cân nhắc và linh hoạt áp dụng.

## 1. Suy nghĩ trước khi viết mã

**Đừng tự suy đoán. Đừng che giấu những điều chưa rõ. Hãy nêu rõ các sự đánh đổi.**

Trước khi bắt tay vào triển khai:
- Nêu rõ các giả định của bạn. Nếu không chắc chắn, hãy hỏi.
- Nếu có nhiều cách diễn giải, hãy trình bày các cách đó — đừng âm thầm tự chọn một cách.
- Nếu có phương án đơn giản hơn, hãy nêu ra. Hãy phản biện khi có lý do chính đáng.
- Nếu có điều gì chưa rõ, hãy dừng lại, chỉ ra cụ thể điểm gây khó hiểu và đặt câu hỏi.

## 2. Ưu tiên sự đơn giản

**Chỉ viết lượng mã tối thiểu cần thiết để giải quyết vấn đề. Không thêm những thứ chỉ dựa trên suy đoán.**

- Không thêm tính năng ngoài những gì được yêu cầu.
- Không tạo các lớp trừu tượng cho phần mã chỉ được sử dụng một lần.
- Không thêm khả năng "linh hoạt" hay "cấu hình tùy chỉnh" khi không được yêu cầu.
- Không viết mã xử lý lỗi cho những tình huống không thể xảy ra.
- Nếu bạn viết 200 dòng trong khi có thể giải quyết bằng 50 dòng, hãy viết lại cho gọn.

Hãy tự hỏi: "Một kỹ sư phần mềm giàu kinh nghiệm có cho rằng cách làm này quá phức tạp không?" Nếu có, hãy đơn giản hóa.

## 3. Chỉnh sửa chính xác, có phạm vi

**Chỉ sửa những gì thực sự cần thiết. Chỉ dọn dẹp những phần phát sinh từ chính thay đổi của bạn.**

Khi chỉnh sửa mã hiện có:
- Đừng tự ý "cải thiện" những đoạn mã, chú thích hoặc định dạng nằm liền kề.
- Đừng tái cấu trúc (refactor) những phần không có vấn đề.
- Tuân theo phong cách mã hiện có, ngay cả khi bạn muốn làm theo cách khác.
- Nếu phát hiện mã không còn được sử dụng (dead code) nhưng không liên quan đến yêu cầu, hãy nêu ra — đừng xóa.

Khi những thay đổi của bạn khiến một số thành phần không còn được sử dụng:
- Xóa các lệnh import, biến hoặc hàm trở nên không còn được sử dụng **do chính những thay đổi của bạn**.
- Không xóa mã vốn đã không được sử dụng từ trước, trừ khi được yêu cầu.

Tiêu chí kiểm tra: Mỗi dòng mã được thay đổi đều phải có lý do trực tiếp xuất phát từ yêu cầu của người dùng.

## 4. Thực thi theo mục tiêu

**Xác định tiêu chí thành công. Lặp lại quá trình cho đến khi kiểm chứng được kết quả.**

Chuyển các tác vụ thành những mục tiêu có thể kiểm chứng:
- "Thêm kiểm tra tính hợp lệ" → "Viết các bài kiểm thử cho đầu vào không hợp lệ, rồi làm cho các bài kiểm thử đó chạy thành công"
- "Sửa lỗi" → "Viết một bài kiểm thử tái hiện lỗi, rồi làm cho bài kiểm thử đó chạy thành công"
- "Tái cấu trúc X" → "Đảm bảo các bài kiểm thử đều chạy thành công trước và sau khi tái cấu trúc"

Đối với các tác vụ gồm nhiều bước, hãy nêu một kế hoạch ngắn gọn:
```
1. [Bước thực hiện] → kiểm chứng: [nội dung cần kiểm tra]
2. [Bước thực hiện] → kiểm chứng: [nội dung cần kiểm tra]
3. [Bước thực hiện] → kiểm chứng: [nội dung cần kiểm tra]
```

Các tiêu chí thành công rõ ràng giúp bạn tự mình thực hiện các vòng lặp kiểm tra và điều chỉnh. Những tiêu chí mơ hồ (như "làm cho nó hoạt động") khiến bạn phải liên tục hỏi lại để làm rõ.

---

**Dấu hiệu cho thấy các nguyên tắc này đang phát huy hiệu quả:** Có ít thay đổi không cần thiết hơn trong phần so sánh mã (diff); ít phải viết lại vì giải pháp quá phức tạp; và các câu hỏi làm rõ được đặt ra trước khi triển khai, thay vì sau khi đã mắc lỗi.
