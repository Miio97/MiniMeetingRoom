-- Chọn đúng database Mini Meeting Room trong HeidiSQL rồi chạy toàn bộ file.
-- Yêu cầu schema hiện có với bảng Lich_Hen và bộ procedure phòng v1.
-- File này giữ nguyên lịch hẹn cũ và các procedure đang dùng.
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
