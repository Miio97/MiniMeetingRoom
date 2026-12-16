-- Mini Meeting Room · Khám phá của Admin Desktop, sau 015-desktop-admin.sql.
-- Chọn database Mini_Meeting_Room trước khi chạy. MySQL 8.0.16+.
-- Chạy lại không ghi đè chỉnh sửa, không tạo lại các mẫu đã xóa.
SET NAMES utf8mb4;
SELECT DATABASE() AS database_dang_chon;

CREATE TABLE IF NOT EXISTS MMR_Nhom_Hieu_Ung (
    Loai VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    Phien_Ban BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS MMR_Tai_Nguyen_Hieu_Ung (
    Ten_Tep VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    Sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    So_Byte INT NOT NULL, Rong INT NOT NULL, Cao INT NOT NULL,
    Ngay_Tao TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX IX_MMR_Hieu_Ung_Tao (Ngay_Tao)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS MMR_Hieu_Ung (
    Ma_Hieu_Ung VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    Loai VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Ten VARCHAR(45) NOT NULL,
    Cau_Hinh JSON NOT NULL,
    Ten_Tep VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin UNIQUE,
    Hien_Thi BOOLEAN NOT NULL DEFAULT TRUE,
    Thu_Tu BIGINT NOT NULL,
    Nguoi_Tao BIGINT NULL,
    Nguoi_Sua BIGINT NULL,
    Ngay_Tao TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    Ngay_Sua TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY UQ_MMR_Hieu_Ung_Ten (Loai, Ten),
    INDEX IX_MMR_Hieu_Ung_Thu_Tu (Loai, Thu_Tu, Ma_Hieu_Ung),
    FOREIGN KEY (Loai) REFERENCES MMR_Nhom_Hieu_Ung(Loai),
    FOREIGN KEY (Ten_Tep) REFERENCES MMR_Tai_Nguyen_Hieu_Ung(Ten_Tep)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

START TRANSACTION;
INSERT INTO MMR_Nhom_Hieu_Ung(Loai) VALUES ('STICKER'), ('FILTER'), ('BACKGROUND')
ON DUPLICATE KEY UPDATE Phien_Ban=Phien_Ban;

-- Mẫu gốc lấy từ web_client/web/effects/studio.json. Hình sticker gốc được vẽ theo art.
INSERT INTO MMR_Hieu_Ung(Loai,Ma_Hieu_Ung,Ten,Thu_Tu,Cau_Hinh)
SELECT s.Kind,s.Code,s.Title,s.Pos,s.Config FROM (
    SELECT 'STICKER' AS Kind, 'glasses' AS Code, 'Kính ngầu' AS Title, 1 AS Pos, '{"art":"glasses","trigger":"Victory","anchor":"eyes","scale":1}' AS Config
    UNION ALL
    SELECT 'STICKER' AS Kind, 'crown' AS Code, 'Vương miện' AS Title, 2 AS Pos, '{"art":"crown","trigger":"Thumb_Up","anchor":"top","scale":1}' AS Config
    UNION ALL
    SELECT 'STICKER' AS Kind, 'heart' AS Code, 'Mắt tim' AS Title, 3 AS Pos, '{"art":"heart","trigger":"ILoveYou","anchor":"eyes","scale":1}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'mono' AS Code, 'Đen trắng' AS Title, 1 AS Pos, '{"saturation":-100}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'film' AS Code, 'Phim cũ' AS Title, 2 AS Pos, '{"warmth":55,"saturation":-42,"contrast":-12,"brightness":8}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'sun' AS Code, 'Nắng ấm' AS Title, 3 AS Pos, '{"warmth":65,"brightness":8,"saturation":14}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'ice' AS Code, 'Xanh lạnh' AS Title, 4 AS Pos, '{"warmth":-60,"contrast":12}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'studio' AS Code, 'Đủ sáng' AS Title, 5 AS Pos, '{"brightness":27,"contrast":7,"saturation":6}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'soft' AS Code, 'Da mịn' AS Title, 6 AS Pos, '{"smooth":65,"glow":24}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'bright' AS Code, 'Sáng da' AS Title, 7 AS Pos, '{"glow":65,"smooth":30}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'eyes' AS Code, 'Mắt to' AS Title, 8 AS Pos, '{"eyes":85}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'cheeks' AS Code, 'Mặt tròn' AS Title, 9 AS Pos, '{"cheeks":85}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'grin' AS Code, 'Miệng rộng' AS Title, 10 AS Pos, '{"mouth":90}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'bobble' AS Code, 'Đầu to' AS Title, 11 AS Pos, '{"head":80}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'long' AS Code, 'Mặt dài' AS Title, 12 AS Pos, '{"stretch":80}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'twist' AS Code, 'Xoáy mặt' AS Title, 13 AS Pos, '{"twist":78}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'cat' AS Code, 'Tai mèo' AS Title, 14 AS Pos, '{"accessory":"cat"}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'pup' AS Code, 'Mũi cún' AS Title, 15 AS Pos, '{"accessory":"pup"}' AS Config
    UNION ALL
    SELECT 'FILTER' AS Kind, 'mask' AS Code, 'Dạ hội' AS Title, 16 AS Pos, '{"accessory":"mask"}' AS Config
) AS s JOIN MMR_Nhom_Hieu_Ung g ON g.Loai=s.Kind
WHERE g.Phien_Ban=0;
UPDATE MMR_Nhom_Hieu_Ung SET Phien_Ban=1 WHERE Phien_Ban=0;
COMMIT;

SELECT g.Loai, g.Phien_Ban, COUNT(h.Ma_Hieu_Ung) AS So_Luong
FROM MMR_Nhom_Hieu_Ung g LEFT JOIN MMR_Hieu_Ung h ON h.Loai=g.Loai
GROUP BY g.Loai, g.Phien_Ban ORDER BY g.Loai;
