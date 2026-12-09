-- Mini Meeting Room | Chỉ cập nhật Lịch hẹn
-- Chọn database Mini Meeting Room đã có schema ứng dụng trong HeidiSQL rồi chạy toàn bộ file.
-- Có thể chạy lại: bảng chỉ được tạo nếu thiếu, cột giờ chỉ chuyển kiểu nếu còn là TIMESTAMP.
SELECT DATABASE() AS database_dang_chon;

-- Bảng lịch hẹn dùng chung với ứng dụng.
CREATE TABLE IF NOT EXISTS Lich_Hen (
    Ma_Lich_Hen BIGINT AUTO_INCREMENT PRIMARY KEY,
    Ma_Nguoi_Tao BIGINT NOT NULL,
    Tieu_De VARCHAR(100) NOT NULL,
    Mo_Ta VARCHAR(1000) NULL,
    Bat_Dau_Luc DATETIME NOT NULL,
    Ket_Thuc_Luc DATETIME NOT NULL,
    Lap_Lai ENUM('KHONG', 'HANG_NGAY', 'HANG_TUAN', 'HANG_THANG') NOT NULL DEFAULT 'KHONG',
    Ma_Phong BIGINT NULL,
    Ngay_Tao TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    Ngay_Xoa TIMESTAMP NULL,
    CONSTRAINT FK_LichHen_NguoiTao FOREIGN KEY (Ma_Nguoi_Tao)
        REFERENCES Nguoi_Dung(Ma_Nguoi_Dung) ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT FK_LichHen_PhongHop FOREIGN KEY (Ma_Phong)
        REFERENCES Phong_Hop(Ma_Phong) ON UPDATE CASCADE ON DELETE SET NULL,
    INDEX IX_LichHen_NguoiTao_BatDau (Ma_Nguoi_Tao, Bat_Dau_Luc)
) ENGINE=InnoDB;

-- Chuyển cột TIMESTAMP cũ trong UTC để giữ đúng thời điểm các lịch hiện có.
SELECT Bat_Dau_Luc, Ket_Thuc_Luc FROM Lich_Hen WHERE 1=0;
SET @mmr_previous_time_zone = @@SESSION.time_zone;
SET SESSION time_zone = '+00:00';

SELECT GROUP_CONCAT(
    CONCAT('MODIFY COLUMN ', COLUMN_NAME, ' DATETIME',
           IF(DATETIME_PRECISION > 0, CONCAT('(', DATETIME_PRECISION, ')'), ''), ' NOT NULL')
    ORDER BY ORDINAL_POSITION SEPARATOR ', '
) INTO @mmr_schedule_alter_columns
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND LOWER(TABLE_NAME) = 'lich_hen'
  AND COLUMN_NAME IN ('Bat_Dau_Luc', 'Ket_Thuc_Luc') AND DATA_TYPE = 'timestamp';

SET @mmr_schedule_alter_sql = IF(
    @mmr_schedule_alter_columns IS NULL,
    'SELECT ''Lich_Hen: không cần chuyển kiểu'' AS ket_qua',
    CONCAT('ALTER TABLE Lich_Hen ', @mmr_schedule_alter_columns)
);
PREPARE mmr_schedule_alter FROM @mmr_schedule_alter_sql;
EXECUTE mmr_schedule_alter;
DEALLOCATE PREPARE mmr_schedule_alter;

SET SESSION time_zone = @mmr_previous_time_zone;

CREATE TABLE IF NOT EXISTS MMR_Lich_Dat_Phong (
    Ma_Lich_Hen BIGINT NOT NULL PRIMARY KEY,
    Ma_Nguoi_Tao BIGINT NOT NULL,
    Request_ID VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Instance_ID VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Gui_Luc DATETIME(6) NOT NULL,
    Da_Gui_Luc DATETIME(6) NULL,
    CONSTRAINT MMR_LichDatPhong_LichHen
        FOREIGN KEY (Ma_Lich_Hen) REFERENCES Lich_Hen (Ma_Lich_Hen) ON DELETE CASCADE,
    UNIQUE KEY MMR_LichDatPhong_YeuCau (Ma_Nguoi_Tao, Request_ID),
    KEY MMR_LichDatPhong_HanGui (Instance_ID, Da_Gui_Luc, Gui_Luc)
) ENGINE=InnoDB;

-- Kiểm tra kiểu dữ liệu của hai cột lịch.
SELECT COLUMN_NAME, COLUMN_TYPE
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND LOWER(TABLE_NAME) = 'lich_hen'
  AND COLUMN_NAME IN ('Bat_Dau_Luc', 'Ket_Thuc_Luc')
ORDER BY ORDINAL_POSITION;

-- Nếu SELECT này trả dòng, kiểm tra các cột bắt buộc còn sót lại từ schema cũ.
SELECT COLUMN_NAME AS cot_bat_buoc_cua_schema_cu
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND LOWER(TABLE_NAME) = 'lich_hen'
  AND IS_NULLABLE = 'NO' AND COLUMN_DEFAULT IS NULL AND EXTRA = ''
  AND COLUMN_NAME NOT IN ('Ma_Nguoi_Tao', 'Tieu_De', 'Bat_Dau_Luc', 'Ket_Thuc_Luc', 'Lap_Lai', 'Ma_Phong');

-- Kiểm tra khóa duy nhất chống trùng và chỉ mục quét hàng chờ.
SELECT INDEX_NAME, NON_UNIQUE, GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) AS cot_chi_muc
FROM INFORMATION_SCHEMA.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND LOWER(TABLE_NAME) = 'mmr_lich_dat_phong'
GROUP BY INDEX_NAME, NON_UNIQUE
ORDER BY INDEX_NAME;
