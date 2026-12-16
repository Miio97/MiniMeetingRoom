-- Chọn database MiniMeetingRoom. Giữ nguyên thủ tục v1 cho server cũ.
SET NAMES utf8mb4;
CREATE TABLE IF NOT EXISTS Loai_Phong (
    Ma_Loai_Phong INT PRIMARY KEY,
    Ma_Dinh_Danh VARCHAR(30) NOT NULL UNIQUE,
    Ten_Loai VARCHAR(100) NOT NULL,
    Mo_Ta VARCHAR(500) NOT NULL,
    Chu_Y VARCHAR(500) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO Loai_Phong (Ma_Loai_Phong, Ma_Dinh_Danh, Ten_Loai, Mo_Ta, Chu_Y) VALUES
    (1, 'MEETING', 'Họp nhóm', 'Trao đổi công việc, thảo luận và làm việc nhóm.', 'Một ô nổi bên cạnh màn hình chính.'),
    (2, 'PERSONAL', 'Cá nhân', 'Phỏng vấn, trò chuyện cặp đôi, họp riêng.', 'Tối đa 2 người, kể cả chủ phòng.'),
    (3, 'SOCIAL', 'Giải trí', 'Gặp mặt bạn bè, giao lưu và chơi mini game.', 'Lưới hiển thị tối đa 12 ô.'),
    (4, 'CLASSROOM', 'Giảng dạy', 'Học trực tuyến, đào tạo và hướng dẫn.', 'Ba ô thành viên bên phải.'),
    (5, 'WEBINAR', 'Hội thảo', 'Thuyết trình, hội nghị và sự kiện trực tuyến.', 'Năm ô thành viên phía trên.')
ON DUPLICATE KEY UPDATE Ma_Loai_Phong=Loai_Phong.Ma_Loai_Phong;

SET @room_type_ddl = IF(EXISTS(
    SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
    AND table_name='Phong_Hop' AND column_name='Ma_Loai_Phong'),
    'SELECT 1',
    'ALTER TABLE Phong_Hop ADD COLUMN Ma_Loai_Phong INT NOT NULL DEFAULT 1,
     ADD CONSTRAINT FK_Phong_Loai FOREIGN KEY (Ma_Loai_Phong) REFERENCES Loai_Phong(Ma_Loai_Phong)');
PREPARE add_room_type FROM @room_type_ddl;
EXECUTE add_room_type;
DEALLOCATE PREPARE add_room_type;

DELIMITER $$
DROP PROCEDURE IF EXISTS mmr_create_room_v2$$
CREATE PROCEDURE mmr_create_room_v2(
 IN p_session BIGINT, IN p_user BIGINT, IN p_token_hash VARCHAR(255),
 IN p_request VARCHAR(64), IN p_body_hmac VARBINARY(32), IN p_instance VARCHAR(64),
 IN p_epoch VARCHAR(24), IN p_room_opaque VARCHAR(24), IN p_join_code VARCHAR(20),
 IN p_name VARCHAR(100), IN p_pin_hash VARCHAR(255), IN p_capacity INT,
 IN p_locked BOOLEAN, IN p_max_participants INT, IN p_admission_allowed BOOLEAN,
 IN p_type INT)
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
  IF p_max_participants IS NULL OR p_max_participants<2 OR p_max_participants>50
  OR p_type IS NULL OR p_type NOT BETWEEN 1 AND 5 OR (p_type=2 AND p_capacity<>2)
  OR p_capacity IS NULL OR p_capacity<2 OR p_capacity>p_max_participants
  OR p_name IS NULL OR CHAR_LENGTH(TRIM(p_name))=0 OR p_locked IS NULL
  OR p_room_opaque IS NULL OR p_room_opaque NOT REGEXP '^r_[A-Za-z0-9_-]{22}$'
  OR p_join_code IS NULL OR p_join_code NOT REGEXP '^MMR-[A-HJ-NP-Z2-9]{16}$' THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='INVALID_ROOM';
  END IF;
  INSERT INTO Phong_Hop(Ma_Phong_Tham_Gia,Ten_Phong,Ma_PIN_Bam,Ma_Chu_Phong,
   Trang_Thai,Da_Khoa,So_Nguoi_Toi_Da,Ngay_Tao,Ma_Loai_Phong)
  VALUES(p_join_code,TRIM(p_name),p_pin_hash,p_user,'CHO',p_locked,p_capacity,v_now,p_type);
  SET v_room=LAST_INSERT_ID();
  INSERT INTO MMR_Phong_Van_Hanh(Ma_Phong,Room_Opaque_ID,Instance_ID,Server_Epoch,Ngay_Tao)
  VALUES(v_room,p_room_opaque,p_instance,p_epoch,v_now);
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
