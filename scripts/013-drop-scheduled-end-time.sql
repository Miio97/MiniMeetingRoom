-- Chon dung database MiniMeeting trong HeidiSQL/MySQL truoc khi chay toan bo file.
-- Sao luu du lieu truoc khi xoa: lenh DROP COLUMN se xoa cac gia tri gio ket thuc.
-- Chi dung cho database cu. Cap nhat server va ung dung cung dot voi thay doi nay.
-- Co the chay lai: bo qua neu cot da duoc xoa.
SELECT DATABASE() AS database_dang_chon;

SET @mmr_drop_schedule_end_sql = IF(EXISTS (
    SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND LOWER(TABLE_NAME) = 'lich_hen'
      AND LOWER(COLUMN_NAME) = 'ket_thuc_luc'
), 'ALTER TABLE `Lich_Hen` DROP COLUMN `Ket_Thuc_Luc`',
   'SELECT ''Khong tim thay Lich_Hen.Ket_Thuc_Luc trong database dang chon: bo qua'' AS ket_qua');

PREPARE mmr_drop_schedule_end FROM @mmr_drop_schedule_end_sql;
EXECUTE mmr_drop_schedule_end;
DEALLOCATE PREPARE mmr_drop_schedule_end;

-- Ket qua 0 nghia la cot khong con ton tai trong database dang chon.
SELECT COUNT(*) AS so_cot_ket_thuc_con_lai
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND LOWER(TABLE_NAME) = 'lich_hen'
  AND LOWER(COLUMN_NAME) = 'ket_thuc_luc';
