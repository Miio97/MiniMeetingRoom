-- Chạy sau 017 trong database của ứng dụng, khi backend đã dừng.
-- Id 1 là bản đang áp dụng, Id 2 là bản nháp dùng chung của quản trị viên.
SET NAMES utf8mb4;
INSERT IGNORE INTO MMR_Admin_Settings (Id, Revision, Data_Json)
SELECT 2, Revision, Data_Json FROM MMR_Admin_Settings WHERE Id=1;

CREATE TABLE IF NOT EXISTS MMR_Effect_Release (
    Loai VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    Revision BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (Loai) REFERENCES MMR_Nhom_Hieu_Ung(Loai)
) ENGINE=InnoDB;
INSERT IGNORE INTO MMR_Effect_Release (Loai) SELECT Loai FROM MMR_Nhom_Hieu_Ung;

-- Bản đã phát hành giữ riêng thông số và tham chiếu ảnh cho đến lần đồng bộ tiếp theo.
CREATE TABLE IF NOT EXISTS MMR_Effect_Public (
    Ma_Hieu_Ung VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    Loai VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Ten VARCHAR(45) NOT NULL,
    Cau_Hinh JSON NOT NULL,
    Ten_Tep VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin,
    Thu_Tu BIGINT NOT NULL,
    INDEX IX_Effect_Public (Loai, Thu_Tu, Ma_Hieu_Ung),
    FOREIGN KEY (Loai) REFERENCES MMR_Effect_Release(Loai),
    FOREIGN KEY (Ten_Tep) REFERENCES MMR_Tai_Nguyen_Hieu_Ung(Ten_Tep)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
