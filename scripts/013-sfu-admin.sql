-- Chạy sau 012-room-types.sql trên database MiniMeetingRoom. Có thể chạy lại.
SET NAMES utf8mb4;

-- Quyền quản trị gắn với ID tài khoản ứng dụng, kể cả khi đổi tên đăng nhập.
-- Chỉ cấp quyền riêng cho tài khoản đã xác minh. Không cấp theo tên "admin".
CREATE TABLE IF NOT EXISTS Quan_Tri_Vien (
    Ma_Nguoi_Dung BIGINT PRIMARY KEY,
    Ngay_Cap TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT FK_QuanTriVien_NguoiDung FOREIGN KEY (Ma_Nguoi_Dung)
        REFERENCES Nguoi_Dung (Ma_Nguoi_Dung) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS May_Chu_SFU (
    Ma_SFU VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    Ten_SFU VARCHAR(100) NOT NULL,
    Dia_Chi_Noi_Bo VARCHAR(253) CHARACTER SET ascii,
    Cong_Dieu_Khien SMALLINT UNSIGNED NOT NULL DEFAULT 8766,
    Dia_Chi_Public VARCHAR(253) CHARACTER SET ascii,
    Trang_Thai ENUM('CHUA_CAU_HINH','HOAT_DONG','BAO_TRI','MAT_KET_NOI')
        NOT NULL DEFAULT 'CHUA_CAU_HINH',
    Bang_Thong_Toi_Da_Mbps INT UNSIGNED,
    Lan_Kiem_Tra_Cuoi DATETIME(6),
    UNIQUE KEY UQ_SFU_DieuKhien (Dia_Chi_Noi_Bo, Cong_Dieu_Khien),
    CONSTRAINT CK_SFU_Ten CHECK (TRIM(Ma_SFU) <> '' AND TRIM(Ten_SFU) <> ''),
    CONSTRAINT CK_SFU_Cong CHECK (Cong_Dieu_Khien > 0),
    CONSTRAINT CK_SFU_BangThong CHECK (Bang_Thong_Toi_Da_Mbps > 0),
    CONSTRAINT CK_SFU_DiaChi CHECK (Trang_Thai = 'CHUA_CAU_HINH' OR
        (COALESCE(TRIM(Dia_Chi_Noi_Bo), '') <> '' AND COALESCE(TRIM(Dia_Chi_Public), '') <> ''))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Hai máy dự kiến. Chạy lại giữ nguyên địa chỉ và trạng thái đã cấu hình.
INSERT INTO May_Chu_SFU (Ma_SFU, Ten_SFU)
SELECT 'sfu-01', 'SFU 01' WHERE NOT EXISTS (SELECT 1 FROM May_Chu_SFU WHERE Ma_SFU = 'sfu-01');
INSERT INTO May_Chu_SFU (Ma_SFU, Ten_SFU)
SELECT 'sfu-02', 'SFU 02' WHERE NOT EXISTS (SELECT 1 FROM May_Chu_SFU WHERE Ma_SFU = 'sfu-02');

CREATE TABLE IF NOT EXISTS Phan_Bo_Phong_SFU (
    Ma_Phan_Bo BIGINT AUTO_INCREMENT PRIMARY KEY,
    Ma_Phong BIGINT NOT NULL,
    -- Lưu lại ID phiên vì MMR_Phong_Van_Hanh đổi Room_Opaque_ID mỗi lần mở lại phòng.
    Room_Opaque_ID VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Ma_SFU VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Thoi_Gian_Bat_Dau DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    Thoi_Gian_Ket_Thuc DATETIME(6),
    -- Giá trị NULL cho phép giữ nhiều lần phân bổ đã kết thúc trong lịch sử.
    Dang_Phan_Bo TINYINT GENERATED ALWAYS AS
        (IF(Thoi_Gian_Ket_Thuc IS NULL, 1, NULL)) VIRTUAL,
    UNIQUE KEY UQ_PhanBo_Phong (Ma_Phong, Dang_Phan_Bo),
    UNIQUE KEY UQ_PhanBo_Phien (Room_Opaque_ID, Dang_Phan_Bo),
    KEY IX_PhanBo_SFU (Ma_SFU, Thoi_Gian_Ket_Thuc),
    CONSTRAINT FK_PhanBo_Phong FOREIGN KEY (Ma_Phong)
        REFERENCES Phong_Hop (Ma_Phong) ON DELETE CASCADE,
    CONSTRAINT FK_PhanBo_SFU FOREIGN KEY (Ma_SFU)
        REFERENCES May_Chu_SFU (Ma_SFU) ON DELETE RESTRICT,
    CONSTRAINT CK_PhanBo_Phien CHECK (Room_Opaque_ID REGEXP '^r_[A-Za-z0-9_-]{22}$'),
    CONSTRAINT CK_PhanBo_ThoiGian CHECK (Thoi_Gian_Ket_Thuc >= Thoi_Gian_Bat_Dau)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
