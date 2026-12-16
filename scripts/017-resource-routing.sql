-- MySQL 8.4, sau các bản 012–016. Chạy khi backend đã dừng.
-- Không xóa procedure cũ hay thay đổi dữ liệu của các phòng đang lưu.
SET NAMES utf8mb4;
ALTER TABLE Phong_Hop MODIFY COLUMN So_Nguoi_Toi_Da SMALLINT NULL DEFAULT NULL;

CREATE TABLE IF NOT EXISTS MMR_Server_Control (
  Node_ID VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  Paused BOOLEAN NOT NULL DEFAULT FALSE,
  Revision BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB;
INSERT IGNORE INTO MMR_Server_Control(Node_ID) VALUES ('backend'),('sfu-01'),('sfu-02'),('stun');

DELIMITER $$
CREATE TRIGGER IF NOT EXISTS mmr_end_assignment AFTER UPDATE ON Phong_Hop
FOR EACH ROW
BEGIN
 IF NEW.Trang_Thai='DA_DONG' AND OLD.Trang_Thai<>'DA_DONG' THEN
  UPDATE Phan_Bo_Phong_SFU SET Thoi_Gian_Ket_Thuc=CURRENT_TIMESTAMP(6)
  WHERE Ma_Phong=NEW.Ma_Phong AND Thoi_Gian_Ket_Thuc IS NULL;
 END IF;
END$$

CREATE PROCEDURE IF NOT EXISTS mmr_create_room_v3(
 IN p_session BIGINT, IN p_user BIGINT, IN p_token_hash VARCHAR(255),
 IN p_request VARCHAR(64), IN p_body_hmac VARBINARY(32), IN p_instance VARCHAR(64),
 IN p_epoch VARCHAR(24), IN p_room_opaque VARCHAR(24), IN p_join_code VARCHAR(20),
 IN p_name VARCHAR(100), IN p_pin_hash VARCHAR(255),
 IN p_locked BOOLEAN, IN p_admission_allowed BOOLEAN,
 IN p_type INT, IN p_sfu VARCHAR(64))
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
  INSERT INTO MMR_Phong_Van_Hanh(Ma_Phong,Room_Opaque_ID,Instance_ID,Server_Epoch,Ngay_Tao)
  VALUES(v_room,p_room_opaque,p_instance,p_epoch,v_now);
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

CREATE PROCEDURE IF NOT EXISTS mmr_join_room_v2(
 IN p_session BIGINT, IN p_user BIGINT, IN p_token_hash VARCHAR(255),
 IN p_request VARCHAR(64), IN p_body_hmac VARBINARY(32),
 IN p_instance VARCHAR(64), IN p_epoch VARCHAR(24),
 IN p_room BIGINT, IN p_expected_opaque VARCHAR(24), IN p_participant VARCHAR(24),
 IN p_admission_verified BOOLEAN)
    MODIFIES SQL DATA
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
 DECLARE v_opaque VARCHAR(24) DEFAULT NULL;
 DECLARE v_instance VARCHAR(64);
 DECLARE v_epoch VARCHAR(24);
 DECLARE v_host BIGINT;
 DECLARE v_status VARCHAR(24);
 DECLARE v_locked BOOLEAN;
 DECLARE v_room_type INT;
 DECLARE v_count INT;
 DECLARE v_duplicate INT;
 DECLARE v_active BOOLEAN DEFAULT FALSE;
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
 CALL mmr_internal_receipt_v1(p_session,p_request,'JOIN_ROOM',p_body_hmac,v_now,v_replay,v_room,v_member,v_saved_opaque);
 SELECT x.Room_Opaque_ID,x.Instance_ID,x.Server_Epoch,r.Ma_Chu_Phong,r.Trang_Thai,r.Da_Khoa,r.Ma_Loai_Phong
 INTO v_opaque,v_instance,v_epoch,v_host,v_status,v_locked,v_room_type
 FROM Phong_Hop r JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=r.Ma_Phong
 WHERE r.Ma_Phong=p_room FOR UPDATE;
 IF v_opaque IS NULL OR BINARY v_instance<>BINARY p_instance OR BINARY v_epoch<>BINARY p_epoch THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ROOM_NOT_FOUND';
 END IF;
 IF p_expected_opaque IS NULL OR BINARY v_opaque<>BINARY p_expected_opaque THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='STALE_ROOM';
 END IF;
 IF v_replay AND (v_room IS NULL OR v_room<>p_room) THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='REQUEST_ID_REUSED';
 END IF;
 SET v_room=p_room;
 IF v_replay THEN
  SELECT EXISTS(SELECT 1 FROM Thanh_Vien_Phong WHERE Ma_Thanh_Vien_Phong=v_member
   AND Ma_Phong=v_room AND Ma_Nguoi_Dung=p_user AND Roi_Phong_Luc IS NULL) INTO v_active;
  IF NOT v_active OR v_status='DA_DONG' THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='REQUEST_ALREADY_ENDED';
  END IF;
 ELSE
  IF p_admission_verified IS NULL OR NOT p_admission_verified THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ADMISSION_FORBIDDEN';
  END IF;
  IF v_status='DA_DONG' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ROOM_CLOSED'; END IF;
  IF v_host<>p_user AND v_status='CHO' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ROOM_NOT_STARTED'; END IF;
  IF v_host<>p_user AND v_locked THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ROOM_LOCKED'; END IF;
  IF p_participant IS NULL OR p_participant NOT REGEXP '^p_[A-Za-z0-9_-]{22}$' THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='INVALID_REQUEST';
  END IF;
  -- Room row locking serializes competing admissions; READ COMMITTED is required.
  SELECT COUNT(*),COALESCE(SUM(Ma_Nguoi_Dung=p_user),0) INTO v_count,v_duplicate
  FROM Thanh_Vien_Phong WHERE Ma_Phong=v_room AND Roi_Phong_Luc IS NULL;
  IF v_duplicate>0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ALREADY_JOINED'; END IF;
  IF v_room_type=2 AND v_count>=2 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ROOM_FULL'; END IF;
  INSERT INTO Thanh_Vien_Phong(Ma_Phong,Ma_Nguoi_Dung,Vai_Tro,Tham_Gia_Luc)
  VALUES(v_room,p_user,IF(v_host=p_user,'CHU_PHONG','THANH_VIEN'),v_now);
  SET v_member=LAST_INSERT_ID(),v_saved_opaque=p_participant,v_active=TRUE;
  IF v_status<>'DANG_HOAT_DONG' THEN UPDATE Phong_Hop SET Trang_Thai='DANG_HOAT_DONG' WHERE Ma_Phong=v_room; END IF;
 INSERT INTO MMR_Yeu_Cau_Phong(Ma_Phien,Request_ID,Operation,Body_HMAC,Result_Code,
 Ma_Phong,Ma_Thanh_Vien_Phong,Participant_Opaque_ID,Ngay_Tao,Het_Han_Luc)
 VALUES(p_session,p_request,'JOIN_ROOM',p_body_hmac,'OK',v_room,v_member,p_participant,v_now,v_expiry);
 END IF;
 CALL mmr_internal_result_v1(v_room,v_result);
 SET v_result=JSON_SET(v_result,'$.membershipId',v_member,'$.participantId',v_saved_opaque,'$.membershipActive',v_active);
 COMMIT;
 SET v_started=FALSE;
 SELECT 'OK' AS code,v_replay AS replay,v_result AS result;
END$$
DELIMITER ;
