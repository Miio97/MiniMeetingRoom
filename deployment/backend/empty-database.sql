-- MySQL 8.4, chỉ chạy một lần trong database mới, rỗng. Không áp dụng cho bản khôi phục.
-- Từ schema, runtime 001, OTP 002 và bốn procedure nền 005 trong bản lưu 20261024 của dự án.
-- Tiếp tục với scripts/010 đến 019 theo hướng dẫn hai VPS.
SET NAMES utf8mb4;

CREATE TABLE Nguoi_Dung (
    Ma_Nguoi_Dung BIGINT AUTO_INCREMENT PRIMARY KEY,
    Ten_Dang_Nhap VARCHAR(50) NOT NULL,
    Mat_Khau_Bam VARCHAR(255) NOT NULL,
    Ten_Hien_Thi VARCHAR(100) NOT NULL,
    Email VARCHAR(255),
    Trang_Thai ENUM(
        'HOAT_DONG',
        'VO_HIEU_HOA',
        'BI_KHOA'
    ) NOT NULL DEFAULT 'HOAT_DONG',
    Ngay_Tao TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    Ngay_Cap_Nhat TIMESTAMP NOT NULL
        DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP,
    Lan_Dang_Nhap_Cuoi TIMESTAMP NULL,
    CONSTRAINT UQ_NguoiDung_TenDangNhap
        UNIQUE (Ten_Dang_Nhap),
    CONSTRAINT UQ_NguoiDung_Email
        UNIQUE (Email)
) ENGINE = InnoDB;

CREATE TABLE Phien_Dang_Nhap (
    Ma_Phien BIGINT AUTO_INCREMENT PRIMARY KEY,
    Ma_Nguoi_Dung BIGINT NOT NULL,
    Token_Bam VARCHAR(255) NOT NULL,
    Ngay_Tao TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    Het_Han_Luc TIMESTAMP NOT NULL,
    Thu_Hoi_Luc TIMESTAMP NULL,
    Thong_Tin_Client VARCHAR(255),
    CONSTRAINT UQ_PhienDangNhap_Token
        UNIQUE (Token_Bam),
    CONSTRAINT FK_PhienDangNhap_NguoiDung
        FOREIGN KEY (Ma_Nguoi_Dung)
        REFERENCES Nguoi_Dung(Ma_Nguoi_Dung)
        ON UPDATE CASCADE
        ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE TABLE Phong_Hop (
    Ma_Phong BIGINT AUTO_INCREMENT PRIMARY KEY,
    Ma_Phong_Tham_Gia VARCHAR(20) NOT NULL,
    Ten_Phong VARCHAR(100) NOT NULL,
    Ma_PIN_Bam VARCHAR(255),
    Ma_Chu_Phong BIGINT NOT NULL,
    Trang_Thai ENUM(
        'CHO',
        'DANG_HOAT_DONG',
        'DA_DONG'
    ) NOT NULL DEFAULT 'CHO',
    Da_Khoa BOOLEAN NOT NULL DEFAULT FALSE,
    So_Nguoi_Toi_Da SMALLINT NOT NULL DEFAULT 10,
    Ngay_Tao TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    Ngay_Dong TIMESTAMP NULL,
    CONSTRAINT UQ_PhongHop_MaThamGia
        UNIQUE (Ma_Phong_Tham_Gia),
    CONSTRAINT FK_PhongHop_ChuPhong
        FOREIGN KEY (Ma_Chu_Phong)
        REFERENCES Nguoi_Dung(Ma_Nguoi_Dung)
        ON UPDATE CASCADE
        ON DELETE RESTRICT,
    CONSTRAINT CK_PhongHop_SoNguoi
        CHECK (So_Nguoi_Toi_Da > 0)
) ENGINE = InnoDB;

CREATE TABLE Thanh_Vien_Phong (
    Ma_Thanh_Vien_Phong BIGINT AUTO_INCREMENT PRIMARY KEY,
    Ma_Phong BIGINT NOT NULL,
    Ma_Nguoi_Dung BIGINT NOT NULL,
    Vai_Tro ENUM(
        'CHU_PHONG',
        'THANH_VIEN'
    ) NOT NULL DEFAULT 'THANH_VIEN',
    Tham_Gia_Luc TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    Roi_Phong_Luc TIMESTAMP NULL,
    Ly_Do_Roi ENUM(
        'TU_ROI',
        'BI_MOI_RA',
        'PHONG_DONG',
        'MAT_KET_NOI'
    ) NULL,
    INDEX IX_ThanhVienPhong_QuyenTep (Ma_Phong, Ma_Nguoi_Dung, Roi_Phong_Luc),
    CONSTRAINT FK_ThanhVienPhong_Phong
        FOREIGN KEY (Ma_Phong)
        REFERENCES Phong_Hop(Ma_Phong)
        ON UPDATE CASCADE
        ON DELETE CASCADE,
    CONSTRAINT FK_ThanhVienPhong_NguoiDung
        FOREIGN KEY (Ma_Nguoi_Dung)
        REFERENCES Nguoi_Dung(Ma_Nguoi_Dung)
        ON UPDATE CASCADE
        ON DELETE RESTRICT
) ENGINE = InnoDB;

CREATE TABLE Tin_Nhan (
    Ma_Tin_Nhan BIGINT AUTO_INCREMENT PRIMARY KEY,
    Ma_Phong BIGINT NOT NULL,
    Ma_Nguoi_Gui BIGINT NOT NULL,
    Loai_Tin_Nhan ENUM(
        'VAN_BAN',
        'TEP',
        'HE_THONG'
    ) NOT NULL DEFAULT 'VAN_BAN',
    Noi_Dung TEXT,
    Ngay_Gui TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    Ngay_Chinh_Sua TIMESTAMP NULL,
    Ngay_Xoa TIMESTAMP NULL,
    INDEX IX_TinNhan_PhongTep (Ma_Phong, Ma_Tin_Nhan),
    CONSTRAINT FK_TinNhan_Phong
        FOREIGN KEY (Ma_Phong)
        REFERENCES Phong_Hop(Ma_Phong)
        ON UPDATE CASCADE
        ON DELETE CASCADE,
    CONSTRAINT FK_TinNhan_NguoiGui
        FOREIGN KEY (Ma_Nguoi_Gui)
        REFERENCES Nguoi_Dung(Ma_Nguoi_Dung)
        ON UPDATE CASCADE
        ON DELETE RESTRICT
) ENGINE = InnoDB;

CREATE TABLE Tep_Dinh_Kem (
    Ma_Tep BIGINT AUTO_INCREMENT PRIMARY KEY,
    Ma_Tin_Nhan BIGINT NOT NULL,
    Ten_Tep_Goc VARCHAR(255) NOT NULL,
    Duong_Dan_Luu_Tru VARCHAR(500) NOT NULL,
    Loai_MIME VARCHAR(100),
    Kich_Thuoc_Byte BIGINT NOT NULL,
    Ma_Kiem_Tra VARCHAR(128),
    Transfer_Id VARCHAR(36) NULL,
    Ngay_Tao TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT UQ_TepDinhKem_Transfer
        UNIQUE (Transfer_Id),
    CONSTRAINT FK_TepDinhKem_TinNhan
        FOREIGN KEY (Ma_Tin_Nhan)
        REFERENCES Tin_Nhan(Ma_Tin_Nhan)
        ON UPDATE CASCADE
        ON DELETE CASCADE,
    CONSTRAINT CK_TepDinhKem_KichThuoc
        CHECK (Kich_Thuoc_Byte >= 0)
) ENGINE = InnoDB;

CREATE TABLE MMR_Phong_Van_Hanh (
    Ma_Phong BIGINT NOT NULL PRIMARY KEY,
    Room_Opaque_ID VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Instance_ID VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Server_Epoch VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Ngay_Tao TIMESTAMP NOT NULL,
    CONSTRAINT UQ_MMR_Runtime_Room UNIQUE (Room_Opaque_ID),
    CONSTRAINT FK_MMR_Runtime_Room FOREIGN KEY (Ma_Phong) REFERENCES Phong_Hop(Ma_Phong)
        ON UPDATE CASCADE ON DELETE CASCADE,
    INDEX IX_MMR_Runtime_Owner (Instance_ID, Server_Epoch)
) ENGINE=InnoDB;

CREATE TABLE MMR_Yeu_Cau_Phong (
    Ma_Phien BIGINT NOT NULL,
    Request_ID VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    Operation VARCHAR(32) NOT NULL,
    Body_HMAC BINARY(32) NOT NULL,
    Result_Code VARCHAR(32) NOT NULL,
    Ma_Phong BIGINT NULL,
    Ma_Thanh_Vien_Phong BIGINT NULL,
    Participant_Opaque_ID VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL,
    Ngay_Tao TIMESTAMP NOT NULL,
    Het_Han_Luc TIMESTAMP NOT NULL,
    PRIMARY KEY (Ma_Phien, Request_ID),
    CONSTRAINT FK_MMR_Request_Session FOREIGN KEY (Ma_Phien) REFERENCES Phien_Dang_Nhap(Ma_Phien)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT FK_MMR_Request_Room FOREIGN KEY (Ma_Phong) REFERENCES Phong_Hop(Ma_Phong)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT FK_MMR_Request_Membership FOREIGN KEY (Ma_Thanh_Vien_Phong)
        REFERENCES Thanh_Vien_Phong(Ma_Thanh_Vien_Phong) ON UPDATE CASCADE ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS Auth_Email_OTP (
    Email VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    Purpose VARCHAR(20) NOT NULL,
    Code_Hash VARCHAR(255) NULL,
    Expires_At DATETIME(6) NULL,
    Attempts INT NOT NULL DEFAULT 0,
    Consumed BOOLEAN NOT NULL DEFAULT TRUE,
    Last_Sent_At DATETIME(6) NULL,
    Pending_Username VARCHAR(50) NULL,
    Pending_Display_Name VARCHAR(100) NULL,
    Pending_Password_Hash VARCHAR(255) NULL,
    Registration_Challenge_Hash VARCHAR(64) NULL,
    Account_Id BIGINT NULL,
    PRIMARY KEY (Email, Purpose)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS Auth_Email_OTP_Send (
    Send_Id BIGINT AUTO_INCREMENT PRIMARY KEY,
    Email VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    Purpose VARCHAR(20) NOT NULL,
    Sent_At DATETIME(6) NOT NULL,
    INDEX ix_otp_send_window (Email, Purpose, Sent_At)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
DELIMITER $$

CREATE PROCEDURE mmr_internal_session_v1(
 IN p_session BIGINT, IN p_user BIGINT, IN p_token VARCHAR(255),
 IN p_now DATETIME(6), OUT o_expiry DATETIME(6))
SQL SECURITY INVOKER
MODIFIES SQL DATA
BEGIN
 DECLARE v_user BIGINT DEFAULT NULL;
 DECLARE v_token VARCHAR(255);
 DECLARE v_revoked DATETIME(6);
 DECLARE v_status VARCHAR(24);
 SELECT s.Ma_Nguoi_Dung,s.Token_Bam,s.Het_Han_Luc,s.Thu_Hoi_Luc,u.Trang_Thai
 INTO v_user,v_token,o_expiry,v_revoked,v_status
 FROM Phien_Dang_Nhap s JOIN Nguoi_Dung u ON u.Ma_Nguoi_Dung=s.Ma_Nguoi_Dung
 WHERE s.Ma_Phien=p_session FOR UPDATE;
 IF v_user IS NULL OR p_user IS NULL OR v_user<>p_user OR p_token IS NULL
 OR NOT(BINARY v_token=BINARY p_token) OR v_revoked IS NOT NULL
 OR o_expiry<=p_now OR v_status<>'HOAT_DONG' THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='SESSION_INVALID';
 END IF;
END$$

CREATE PROCEDURE mmr_internal_receipt_v1(
 IN p_session BIGINT, IN p_request VARCHAR(64), IN p_operation VARCHAR(32),
 IN p_body VARBINARY(32), IN p_now DATETIME(6),
 OUT o_found BOOLEAN, OUT o_room BIGINT, OUT o_member BIGINT, OUT o_opaque VARCHAR(24))
SQL SECURITY INVOKER
MODIFIES SQL DATA
BEGIN
 DECLARE v_operation VARCHAR(32) DEFAULT NULL;
 DECLARE v_body BINARY(32);
 DECLARE v_code VARCHAR(32);
 DECLARE v_expiry DATETIME(6);
 DECLARE v_count INT;
 IF p_request IS NULL OR p_request NOT REGEXP '^[A-Za-z0-9_-]{16,64}$'
 OR p_body IS NULL OR OCTET_LENGTH(p_body)<>32 THEN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='INVALID_REQUEST';
 END IF;
 SET o_room=NULL,o_member=NULL,o_opaque=NULL;
 SELECT Operation,Body_HMAC,Result_Code,Het_Han_Luc,Ma_Phong,Ma_Thanh_Vien_Phong,Participant_Opaque_ID
 INTO v_operation,v_body,v_code,v_expiry,o_room,o_member,o_opaque
 FROM MMR_Yeu_Cau_Phong WHERE Ma_Phien=p_session AND Request_ID=p_request FOR UPDATE;
 SET o_found=(v_operation IS NOT NULL);
 IF o_found THEN
  IF BINARY v_operation<>BINARY p_operation OR v_body<>p_body THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='REQUEST_ID_REUSED';
  END IF;
  IF v_expiry<=p_now THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='REQUEST_EXPIRED'; END IF;
  IF v_code<>'OK' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='REQUEST_INCOMPLETE'; END IF;
 ELSE
  SELECT COUNT(*) INTO v_count FROM
   (SELECT Request_ID FROM MMR_Yeu_Cau_Phong WHERE Ma_Phien=p_session LIMIT 1024) q;
  IF v_count>=1024 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='REQUEST_LIMIT'; END IF;
 END IF;
END$$

CREATE PROCEDURE mmr_internal_result_v1(IN p_room BIGINT, OUT o_result LONGTEXT)
SQL SECURITY INVOKER
READS SQL DATA
BEGIN
 SET o_result=NULL;
 SELECT JSON_OBJECT('databaseRoomId',r.Ma_Phong,'roomId',x.Room_Opaque_ID,
 'joinCode',r.Ma_Phong_Tham_Gia,'name',r.Ten_Phong,'pinHash',r.Ma_PIN_Bam,
 'hostUserId',r.Ma_Chu_Phong,'status',r.Trang_Thai,'locked',r.Da_Khoa,
 'capacity',r.So_Nguoi_Toi_Da,'instanceId',x.Instance_ID,'serverEpoch',x.Server_Epoch,
 'createdAt',r.Ngay_Tao)
 INTO o_result FROM Phong_Hop r JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=r.Ma_Phong
 WHERE r.Ma_Phong=p_room;
 IF o_result IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ROOM_NOT_FOUND'; END IF;
END$$

CREATE PROCEDURE mmr_exit_room_v1(
 IN p_session BIGINT, IN p_user BIGINT, IN p_token_hash VARCHAR(255),
 IN p_request VARCHAR(64), IN p_body_hmac VARBINARY(32),
 IN p_instance VARCHAR(64), IN p_epoch VARCHAR(24),
 IN p_room BIGINT, IN p_expected_opaque VARCHAR(24), IN p_membership BIGINT,
 IN p_mode VARCHAR(12), IN p_next_session BIGINT, IN p_next_user BIGINT,
 IN p_next_token_hash VARCHAR(255))
SQL SECURITY INVOKER
MODIFIES SQL DATA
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
 DECLARE v_capacity INT;
 DECLARE v_count INT;
 DECLARE v_duplicate INT;
 DECLARE v_active BOOLEAN DEFAULT FALSE;
 DECLARE v_target_expiry DATETIME(6);
 DECLARE v_successor BIGINT DEFAULT NULL;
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
 IF p_mode='TRANSFER' THEN
  IF p_next_session IS NULL OR p_next_user IS NULL OR p_next_user=p_user THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='PARTICIPANT_NOT_FOUND';
  END IF;
  IF p_session<p_next_session THEN
 CALL mmr_internal_session_v1(p_session,p_user,p_token_hash,v_now,v_expiry);
   CALL mmr_internal_session_v1(p_next_session,p_next_user,p_next_token_hash,v_now,v_target_expiry);
  ELSE
   CALL mmr_internal_session_v1(p_next_session,p_next_user,p_next_token_hash,v_now,v_target_expiry);
 CALL mmr_internal_session_v1(p_session,p_user,p_token_hash,v_now,v_expiry);
  END IF;
 ELSE
 CALL mmr_internal_session_v1(p_session,p_user,p_token_hash,v_now,v_expiry);
 END IF;
 CALL mmr_internal_receipt_v1(p_session,p_request,'EXIT_ROOM',p_body_hmac,v_now,v_replay,v_room,v_member,v_saved_opaque);
 SELECT x.Room_Opaque_ID,x.Instance_ID,x.Server_Epoch,r.Ma_Chu_Phong,r.Trang_Thai,r.Da_Khoa,r.So_Nguoi_Toi_Da
 INTO v_opaque,v_instance,v_epoch,v_host,v_status,v_locked,v_capacity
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
  IF v_saved_opaque IS NULL OR BINARY v_saved_opaque<>BINARY v_opaque THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='REQUEST_ALREADY_ENDED';
  END IF;
 ELSE
  IF p_mode IS NULL OR p_mode NOT IN ('LEAVE','CLOSE','TRANSFER') THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='INVALID_REQUEST';
  END IF;
  SELECT Ma_Thanh_Vien_Phong INTO v_member FROM Thanh_Vien_Phong
  WHERE Ma_Thanh_Vien_Phong=p_membership AND Ma_Phong=v_room AND Ma_Nguoi_Dung=p_user
  AND Roi_Phong_Luc IS NULL FOR UPDATE;
  IF v_member IS NULL OR v_status='DA_DONG' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='NOT_A_MEMBER'; END IF;
  IF p_mode IN ('CLOSE','TRANSFER') AND v_host<>p_user THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='HOST_REQUIRED';
  END IF;
  IF p_mode='LEAVE' AND v_host=p_user THEN
   SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='HOST_DECISION_REQUIRED';
  END IF;
  IF p_mode='TRANSFER' THEN
   SELECT Ma_Thanh_Vien_Phong INTO v_successor FROM Thanh_Vien_Phong
   WHERE Ma_Phong=v_room AND Ma_Nguoi_Dung=p_next_user AND Roi_Phong_Luc IS NULL LIMIT 1 FOR UPDATE;
   IF v_successor IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='PARTICIPANT_NOT_FOUND'; END IF;
   UPDATE Phong_Hop SET Ma_Chu_Phong=p_next_user WHERE Ma_Phong=v_room;
   UPDATE Thanh_Vien_Phong SET Vai_Tro=IF(Ma_Nguoi_Dung=p_next_user,'CHU_PHONG','THANH_VIEN')
   WHERE Ma_Phong=v_room AND Roi_Phong_Luc IS NULL;
  END IF;
  IF p_mode='CLOSE' THEN
   UPDATE Phong_Hop SET Trang_Thai='DA_DONG',Ngay_Dong=v_now WHERE Ma_Phong=v_room;
   UPDATE Thanh_Vien_Phong SET Roi_Phong_Luc=v_now,Ly_Do_Roi='PHONG_DONG'
   WHERE Ma_Phong=v_room AND Roi_Phong_Luc IS NULL;
  ELSE
   UPDATE Thanh_Vien_Phong SET Roi_Phong_Luc=v_now,Ly_Do_Roi='TU_ROI' WHERE Ma_Thanh_Vien_Phong=v_member;
  END IF;
 INSERT INTO MMR_Yeu_Cau_Phong(Ma_Phien,Request_ID,Operation,Body_HMAC,Result_Code,
 Ma_Phong,Ma_Thanh_Vien_Phong,Participant_Opaque_ID,Ngay_Tao,Het_Han_Luc)
 VALUES(p_session,p_request,'EXIT_ROOM',p_body_hmac,'OK',v_room,v_member,v_opaque,v_now,v_expiry);
 END IF;
 CALL mmr_internal_result_v1(v_room,v_result);
 SET v_result=JSON_SET(v_result,'$.membershipId',v_member,'$.cleanupRequired',
  JSON_UNQUOTE(JSON_EXTRACT(v_result,'$.status'))='DA_DONG');
 COMMIT;
 SET v_started=FALSE;
 SELECT 'OK' AS code,v_replay AS replay,v_result AS result;
END$$
DELIMITER ;
