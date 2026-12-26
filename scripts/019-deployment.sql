-- MySQL 8.4, sau 018. Dừng backend, sao lưu và kiểm tra trên bản sao trước khi chạy.
SET NAMES utf8mb4;
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
 AND table_name='Auth_Email_OTP' AND column_name='Delivery_Id'), 'SELECT 1',
 'ALTER TABLE Auth_Email_OTP ADD COLUMN Delivery_Id CHAR(36) CHARACTER SET ascii NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
 AND table_name='MMR_Lich_Dat_Phong' AND column_name='Reminder_Version'), 'SELECT 1',
 'ALTER TABLE MMR_Lich_Dat_Phong ADD COLUMN Reminder_Version BIGINT NOT NULL DEFAULT 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

DELIMITER $$
CREATE PROCEDURE IF NOT EXISTS mmr_create_room_v4(
 IN p_session BIGINT, IN p_user BIGINT, IN p_token_hash VARCHAR(255),
 IN p_request VARCHAR(64), IN p_body_hmac VARBINARY(32), IN p_instance VARCHAR(64),
 IN p_epoch VARCHAR(24), IN p_room_opaque VARCHAR(24), IN p_join_code VARCHAR(20),
 IN p_name VARCHAR(100), IN p_pin_hash VARCHAR(255),
 IN p_locked BOOLEAN, IN p_admission_allowed BOOLEAN,
 IN p_type INT, IN p_sfu VARCHAR(64), IN p_display_type VARCHAR(16))
SQL SECURITY INVOKER
proc: BEGIN
 DECLARE v_started BOOLEAN DEFAULT FALSE;
 DECLARE v_now DATETIME(6);
 DECLARE v_expiry DATETIME(6);
 DECLARE v_replay BOOLEAN DEFAULT FALSE;
 DECLARE v_room BIGINT DEFAULT NULL;
 DECLARE v_member BIGINT DEFAULT NULL;
 DECLARE v_saved_opaque VARCHAR(24);
 DECLARE v_result LONGTEXT;
 DECLARE v_current_opaque VARCHAR(24);
 DECLARE v_instance VARCHAR(64);
 DECLARE v_epoch VARCHAR(24);
 DECLARE EXIT HANDLER FOR SQLEXCEPTION
 BEGIN
  IF v_started THEN ROLLBACK; END IF;
  RESIGNAL;
 END;
 IF @@session.autocommit<>1 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='AUTOCOMMIT_REQUIRED';
 END IF;
 IF p_instance IS NULL OR p_instance='' OR p_epoch IS NULL OR p_epoch='' OR p_epoch='legacy' THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='INVALID_INSTANCE';
 END IF;
 SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
 START TRANSACTION;
 SET v_started=TRUE,v_now=CURRENT_TIMESTAMP(6);
 CALL mmr_internal_session_v1(p_session,p_user,p_token_hash,v_now,v_expiry);
 CALL mmr_internal_receipt_v1(p_session,p_request,'CREATE_ROOM',p_body_hmac,v_now,v_replay,v_room,v_member,v_saved_opaque);
 IF NOT v_replay THEN
  IF p_admission_allowed IS NULL OR NOT p_admission_allowed THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='SERVER_CAPACITY';
  END IF;
  IF p_type IS NULL OR p_type NOT BETWEEN 1 AND 5
  OR (p_type=2 AND p_sfu IS NOT NULL)
  OR (p_type<>2 AND (p_sfu IS NULL OR p_sfu NOT IN ('sfu-01','sfu-02')))
  OR p_name IS NULL OR CHAR_LENGTH(TRIM(p_name))=0 OR p_locked IS NULL
  OR p_room_opaque IS NULL OR p_room_opaque NOT REGEXP '^r_[A-Za-z0-9_-]{22}$'
  OR p_join_code IS NULL OR p_join_code NOT REGEXP '^MMR-[A-HJ-NP-Z2-9]{16}$' THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='INVALID_ROOM';
  END IF;
  INSERT INTO Phong_Hop(Ma_Phong_Tham_Gia,Ten_Phong,Ma_PIN_Bam,Ma_Chu_Phong,
   Trang_Thai,Da_Khoa,So_Nguoi_Toi_Da,Ngay_Tao,Ma_Loai_Phong)
  VALUES(p_join_code,TRIM(p_name),p_pin_hash,p_user,'CHO',p_locked,IF(p_type=2,2,NULL),v_now,p_type);
  SET v_room=LAST_INSERT_ID();
  INSERT INTO MMR_Phong_Van_Hanh(Ma_Phong,Room_Opaque_ID,Instance_ID,Server_Epoch,Ngay_Tao,Loai_Phong)
  VALUES(v_room,p_room_opaque,p_instance,p_epoch,v_now,p_display_type);
  IF p_type<>2 THEN
   INSERT INTO Phan_Bo_Phong_SFU(Ma_Phong,Room_Opaque_ID,Ma_SFU,Thoi_Gian_Bat_Dau)
   VALUES(v_room,p_room_opaque,p_sfu,v_now);
  END IF;
 INSERT INTO MMR_Yeu_Cau_Phong(Ma_Phien,Request_ID,Operation,Body_HMAC,Result_Code,
 Ma_Phong,Ma_Thanh_Vien_Phong,Participant_Opaque_ID,Ngay_Tao,Het_Han_Luc)
 VALUES(p_session,p_request,'CREATE_ROOM',p_body_hmac,'OK',v_room,v_member,p_room_opaque,v_now,v_expiry);
 ELSE
  SELECT Room_Opaque_ID,Instance_ID,Server_Epoch INTO v_current_opaque,v_instance,v_epoch
  FROM MMR_Phong_Van_Hanh WHERE Ma_Phong=v_room FOR UPDATE;
  IF v_current_opaque IS NULL OR v_saved_opaque IS NULL
  OR BINARY v_current_opaque<>BINARY v_saved_opaque OR BINARY v_instance<>BINARY p_instance
  OR BINARY v_epoch<>BINARY p_epoch THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='REQUEST_ALREADY_ENDED';
  END IF;
 END IF;
 CALL mmr_internal_result_v1(v_room,v_result);
 COMMIT;
 SET v_started=FALSE;
 SELECT 'OK' AS code,v_replay AS replay,v_result AS result;
END$$

DELIMITER ;
