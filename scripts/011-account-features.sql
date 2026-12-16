-- Chọn đúng database của Mini Meeting Room trước khi chạy. Có thể chạy lại.
CREATE TABLE IF NOT EXISTS MMR_Thong_Bao (
    Id BIGINT AUTO_INCREMENT PRIMARY KEY,
    Owner_Id BIGINT NOT NULL,
    Kind VARCHAR(24) NOT NULL,
    Detail VARCHAR(700) NOT NULL,
    Created_Ms BIGINT NOT NULL,
    Is_Read BOOLEAN NOT NULL DEFAULT FALSE,
    Removed BOOLEAN NOT NULL DEFAULT FALSE,
    Event_Key VARCHAR(120),
    Join_Code VARCHAR(20),
    Invitation_Id VARCHAR(64),
    UNIQUE (Owner_Id, Event_Key),
    INDEX IX_Inbox (Owner_Id, Removed, Id),
    INDEX IX_Unread (Owner_Id, Removed, Is_Read),
    FOREIGN KEY (Owner_Id) REFERENCES Nguoi_Dung(Ma_Nguoi_Dung) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS MMR_Avatar (
    Owner_Id BIGINT PRIMARY KEY,
    Image_Path VARCHAR(100) NOT NULL,
    FOREIGN KEY (Owner_Id) REFERENCES Nguoi_Dung(Ma_Nguoi_Dung) ON DELETE CASCADE
) ENGINE=InnoDB;
