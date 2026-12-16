-- Run once in the MiniMeeting database before restarting the server.
-- Existing rooms keep NULL so older clients and locally assigned colors still work.
SET @mmr_type_sql = IF(EXISTS (
    SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA=DATABASE() AND LOWER(TABLE_NAME)='mmr_phong_van_hanh'
      AND LOWER(COLUMN_NAME)='loai_phong'
), 'SELECT 1', 'ALTER TABLE MMR_Phong_Van_Hanh ADD COLUMN Loai_Phong VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL');
PREPARE mmr_add_type FROM @mmr_type_sql;
EXECUTE mmr_add_type;
DEALLOCATE PREPARE mmr_add_type;
