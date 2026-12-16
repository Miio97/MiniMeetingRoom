-- Chạy sau 013-sfu-admin.sql. Chỉ thêm các chỉ mục còn thiếu.
-- Phân trang theo Ma_Phan_Bo, kể cả khi một SFU đã ngừng nhận phòng từ lâu.
SET @sfu_indexes = (
    SELECT CONCAT_WS(', ',
        IF(COUNT(CASE WHEN INDEX_NAME = 'IX_PhanBo_SFU_LichSu' THEN 1 END) = 0,
           'ADD INDEX IX_PhanBo_SFU_LichSu (Ma_SFU, Ma_Phan_Bo)', NULL),
        IF(COUNT(CASE WHEN INDEX_NAME = 'IX_PhanBo_KetThuc' THEN 1 END) = 0,
           'ADD INDEX IX_PhanBo_KetThuc (Thoi_Gian_Ket_Thuc, Ma_Phan_Bo)', NULL))
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'Phan_Bo_Phong_SFU'
);
SET @sfu_ddl = IF(@sfu_indexes = '', 'SELECT 1',
    CONCAT('ALTER TABLE Phan_Bo_Phong_SFU ', @sfu_indexes, ', ALGORITHM=INPLACE, LOCK=NONE'));
PREPARE sfu_ddl FROM @sfu_ddl;
EXECUTE sfu_ddl;
DEALLOCATE PREPARE sfu_ddl;
