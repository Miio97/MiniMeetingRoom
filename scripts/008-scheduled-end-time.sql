-- Chạy trên database Mini Meeting Room để lưu ngày kết thúc ngoài phạm vi cột TIMESTAMP cũ.
-- Dùng UTC trong lúc chuyển kiểu để giữ nguyên thời điểm của các lịch đã có.
SET @mmr_schedule_original_time_zone = @@SESSION.time_zone;
SET SESSION time_zone = '+00:00';

ALTER TABLE Lich_Hen MODIFY COLUMN Ket_Thuc_Luc DATETIME NOT NULL;

SET SESSION time_zone = @mmr_schedule_original_time_zone;
