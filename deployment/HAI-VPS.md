# Triển khai MiniMeetingRoom trên hai VPS

Dành cho Ubuntu Server 24.04 amd64, Docker Engine và Docker Compose v2. Hai gói chứa đầu vào để build image ngay trên VPS. Cần kết nối đến registry và nguồn module Go. Giữ cổng SSH quản trị của bạn khi cấu hình tường lửa.

| Máy | Dịch vụ | Cổng vào |
|---|---|---|
| VPS 1 | Java, MySQL 8.4, Web, signaling, Coturn | TCP 8443, 8444 cho Desktop. TCP 9443, 9444 cho HTTPS và WSS. TCP 9001 khi cần kho tệp Desktop. UDP và TCP 3478, TCP 5349, UDP 49160–50159 cho Coturn |
| VPS 2 | Một SFU Go và agent giám sát | UDP 40000–41999 cho media. TCP 8766 chỉ từ IP riêng của VPS 1 |

Mở chiều ra từ VPS 2 đến HTTPS 9443 của VPS 1 và từ VPS 1 đến SMTP. MySQL chỉ nghe qua loopback máy chủ. Không mở cổng 3306 hoặc 9641 ra Internet. Kiểm tra tường lửa cả trên VPS và nhà cung cấp. Các container trừ MySQL dùng mạng host.

Phòng Cá nhân dùng WebRTC trực tiếp hoặc TURN. Các phòng nhóm phụ thuộc SFU duy nhất. Khi VPS 2 ngừng hoạt động, không có máy nhận thay các phòng đó. Coturn dùng chung băng thông VPS 1 với backend. Đo băng thông khi có nhiều người tải cùng một tệp.

## 1. Chuẩn bị

- Trỏ `meet.example.org` và `turn.example.org` đến IP công khai VPS 1. Từ container backend, `sfu-01.example.org` phải phân giải về IP riêng của VPS 2. Dùng DNS nội bộ có thể truy cập từ Docker. Thay cả ba tên mẫu bằng tên thực.
- Chuẩn bị chứng chỉ TLS còn hạn, đúng tên miền và đủ chuỗi tin cậy cho từng dịch vụ. Với tên SFU chỉ dùng nội bộ, có thể xác minh quyền sở hữu tên miền qua DNS. Đồng bộ giờ hai VPS. Không đưa khóa riêng vào Git, gói phát hành hoặc chat.
- Dùng gói có sẵn ở `target/`. Để tự tạo lại trên Windows, chuẩn bị scanner và hiệu ứng bằng `java scripts/PrepareScanner.java web` và `java scripts/PrepareEffects.java web`, chạy `flutter build web --release --no-web-resources-cdn` trong `web_client`, rồi chạy `mvn -Pbackend package` và `./deployment/package-two-vps.ps1` từ gốc dự án. Giọng nói Vosk là tùy chọn, nếu cần thì chạy `./scripts/prepare-assistant-voice.ps1 -Target Web` trước khi build Web.
- Chép riêng `mmr-vps1.tar.gz` hoặc `mmr-vps2.tar.gz` và `SHA256SUMS` vào thư mục mới trên đúng máy. So sánh mã SHA-256 với bản gốc qua kênh tin cậy. Giải nén mỗi máy trong thư mục riêng. Các lệnh sau dùng Bash. Đổi tag `1` và `VERSION` đồng bộ khi cập nhật.

```bash
set -euo pipefail
sha256sum --ignore-missing --check SHA256SUMS
docker compose version
```

Tạo từng mật khẩu và khóa khác nhau bằng `openssl rand -hex 32`. Hai cặp giá trị cần khớp giữa các VPS.

| VPS 1 | VPS 2 | Mục đích |
|---|---|---|
| `SFU_01_KEY` | `MEDIA_KEY` | Điều khiển SFU |
| `SFU_AGENT_KEY` | `AGENT_KEY` | Xác thực mẫu giám sát |

## 2. Khởi động SFU trên VPS 2

```bash
tar -xzf mmr-vps2.tar.gz
docker build -t mmr/sfu:1 -f deployment/sfu/Dockerfile .
docker build -t mmr/monitor:1 -f deployment/monitor/Dockerfile .
cd deployment/sfu-01
umask 077
cp -n .env.example .env
mkdir -p config
```

Điền `.env` với `PRIVATE_IP` là địa chỉ riêng có trên VPS 2, `PUBLIC_IP` là IPv4 công khai của VPS 2, `BACKEND=https://meet.example.org:9443`, `INTERFACE` là card mạng thực (xem `ip route show default`) và hai khóa ở trên. Chép chuỗi chứng chỉ và khóa riêng cho tên SFU vào `config/fullchain.pem` và `config/privkey.pem`. Dùng tệp thực, tránh liên kết đến đường dẫn ngoài thư mục mount.

```bash
sudo chgrp 10001 config config/fullchain.pem config/privkey.pem
chmod 750 config
chmod 640 config/fullchain.pem config/privkey.pem
docker compose config --quiet
docker compose up -d sfu
docker compose logs --tail 30 sfu
```

Nếu không sở hữu tệp chứng chỉ, dùng quyền quản trị khi cấp quyền trên bản sao cho ứng dụng. Chạy monitor sau khi backend đã sẵn sàng.

## 3. Cấu hình VPS 1

```bash
tar -xzf mmr-vps1.tar.gz
docker build -t mmr/backend:1 -f deployment/backend/Dockerfile .
cd deployment/backend
umask 077
cp -n .env.example .env
mkdir -p config/turn
cp -n server.properties.example config/server.properties
cp -n ../stun-turn/turnserver.conf.example config/turn/turnserver.conf
```

1. Trong `.env`, điền `INTERFACE`, `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD`, `KEYSTORE_PASSWORD`, hai khóa SFU, `SFU_URL=https://sfu-01.example.org:8766` và `TURN_SECRET`. Để trống `SFU_02_KEY`. Kiểm tra phiên bản `COTURN_IMAGE` trước khi mở Internet.
2. Trong `config/server.properties`, thay tên miền ở `web.origins`, `web.signaling.url`, `stun.urls` và `turn.urls`. Giữ cổng đúng với DNS và tường lửa. Xóa hai dòng `media.sfu-01.url`, `media.sfu-02.url` của mẫu bốn máy. Tệp Compose bổ sung chọn một SFU theo `SFU_URL` và gán việc đo tài nguyên TURN cho VPS 1. Nhập tốc độ thực ở `monitor.backend.*.mbps` và `monitor.sfu-01.*.mbps` nếu biết.
3. Tạo `config/server.p12` từ chứng chỉ của tên meet. Thay hai đường dẫn mẫu trong lệnh sau. Nhập đúng mật khẩu `KEYSTORE_PASSWORD` khi OpenSSL hỏi.

```bash
openssl pkcs12 -export -in /path/meet/fullchain.pem -inkey /path/meet/privkey.pem -out config/server.p12
openssl x509 -in /path/meet/fullchain.pem -out config/auth-server.cer
```

4. Đặt SMTP trong `config/mail.private.properties`. Đăng ký mới và quên mật khẩu cần nhận OTP. Dùng tài khoản có quyền gửi thư qua STARTTLS.

```properties
mail.smtp.host=smtp.example.org
mail.smtp.port=587
mail.smtp.user=sender@example.org
mail.smtp.password=REPLACE
mail.from=sender@example.org
```

5. Chép chứng chỉ và khóa của tên turn vào `config/turn/fullchain.pem` và `config/turn/privkey.pem`. Sửa `realm` thành tên turn, thay `static-auth-secret` bằng giá trị `TURN_SECRET`. Nếu có NAT 1:1, thêm `external-ip=IP_PUBLIC/IP_PRIVATE` và chuyển tiếp cùng dải cổng relay. Không chạy thêm stack `stun-turn`.
6. Backend chạy bằng UID/GID 10001. Giữ `.env` ở quyền 600 và chỉ cấp quyền đọc cho dịch vụ cần dùng. Thư mục `config/turn` được mount riêng trên Coturn. Kiểm tra UID/GID của image Coturn bằng `docker image inspect --format '{{.Config.User}}' "$IMAGE"` với `IMAGE` là tên image đã tải. Cho người dùng đó quyền đi qua thư mục và đọc cấu hình, chứng chỉ, khóa riêng. Không cấp quyền đọc khóa cho mọi tài khoản.

```bash
chmod 600 .env
sudo chgrp 10001 config config/server.properties config/server.p12 config/mail.private.properties
chmod 750 config
chmod 640 config/server.properties config/server.p12 config/mail.private.properties
backend_compose() { docker compose -f compose.yaml -f compose.two-vps.yaml "$@"; }
backend_compose config --quiet
backend_compose pull mysql coturn
backend_compose up -d --wait mysql
```

Chạy các lệnh VPS 1 trong `deployment/backend`. Khai báo lại hàm `backend_compose` khi mở shell mới. Luôn dùng đủ hai tệp Compose. Không chia sẻ đầu ra `config` chứa bí mật.

## 4. Chọn đúng cách chuẩn bị MySQL

Dừng backend trước khi thay đổi dữ liệu. Sao lưu database gồm routines, triggers và events, toàn bộ `storage`, cấu hình và định danh server. Thử khôi phục trên bản sao trước. Kiểm tra `lower_case_table_names=1` trên volume mới. Không thay giá trị này cho volume đã khởi tạo với giá trị khác.

```bash
mmr_sql() {
  backend_compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --default-character-set=utf8mb4 -uroot Mini_Meeting_Room'
}
printf '%s\n' 'SELECT DATABASE(), @@lower_case_table_names; SHOW TABLES;' | mmr_sql
```

**A. Tạo hệ thống hoàn toàn mới**. Chỉ chạy khi đúng database và không có bảng nào. Bản nền không chứa tài khoản hoặc dữ liệu người dùng. Bản 010 đã có schema lịch. Giữ đủ cả hai tệp 013 và cả hai tệp 014.

```bash
export LC_ALL=C
mmr_sql < empty-database.sql
for migration in ../../scripts/01[0-9]-*.sql; do
  echo "$migration"
  mmr_sql < "$migration"
done
```

**B. Chuyển hệ thống đang có dữ liệu**. Trên VPS mới, khôi phục dump đầy đủ của nguồn vào database trống. Nếu đang nâng cấp tại chỗ, bỏ qua lệnh khôi phục. Đối chiếu các bản còn thiếu trước khi khởi động, kể cả khi nguồn đã có 018 hoặc 019. Không chạy phần A trên dữ liệu cũ.

```bash
# Chỉ khi chuyển sang database mới, trống
mmr_sql < /path/backup/full-with-routines.sql
# Tệp 014 này chỉ thêm Loai_Phong nếu cột còn thiếu.
mmr_sql < ../../scripts/014-room-color-labels.sql
# Chỉ khi đã có 018 và chưa áp dụng 019
mmr_sql < ../../scripts/019-deployment.sql
```

Khi chuyển máy, trước lần chạy backend đầu tiên, đưa nội dung kho cũ vào volume `storage` và tệp `config/meeting-server.private.properties` gốc vào volume `state`. Ví dụ sau dùng bản sao ở `/srv/mmr-restore` và volume đích mới, trống. Kiểm tra quyền sở hữu thư mục nguồn và không khởi động lại máy cũ cùng lúc. Mất định danh cũ có thể làm lịch không hiển thị.

```bash
backend_compose run --rm --no-deps --user 0:0 --entrypoint sh \
  -v /srv/mmr-restore:/restore:ro backend -ec '
  test -f /restore/config/meeting-server.private.properties
  test -d /restore/storage
  test -z "$(ls -A /app/storage)"
  test -z "$(ls -A /app/state)"
  cp -a /restore/storage/. /app/storage/
  cp /restore/config/meeting-server.private.properties /app/state/
  chmod 600 /app/state/meeting-server.private.properties
  chown -R 10001:10001 /app/storage /app/state'
```

**Kiểm tra sau A hoặc B**. Xác nhận thủ tục v4, trigger kết thúc phân bổ và ba cột Backend cần khi khởi động. Tài khoản ứng dụng cần quyền thực thi thủ tục cùng quyền truy cập các bảng của ứng dụng.

```bash
mmr_sql <<'SQL'
SHOW CREATE PROCEDURE mmr_create_room_v4;
SHOW CREATE TRIGGER mmr_end_assignment;
SELECT Loai_Phong FROM MMR_Phong_Van_Hanh WHERE 1=0;
SHOW COLUMNS FROM Auth_Email_OTP LIKE 'Delivery_Id';
SHOW COLUMNS FROM MMR_Lich_Dat_Phong LIKE 'Reminder_Version';
SQL
backend_compose up -d
backend_compose ps
backend_compose logs --tail 50 backend coturn
curl -fsS https://meet.example.org:9443/api/v1/health
curl -fsS https://meet.example.org:9443/api/v1/config
```

## 5. Kiểm tra trước khi mở cho người dùng

- Trên VPS 2, từ `deployment/sfu-01`, chạy `docker compose up -d monitor`, `docker compose ps` và `docker compose logs --tail 30 monitor`. Trong Admin → Máy chủ, kiểm tra SFU 01 có kết nối điều khiển và số liệu mới trong 20 giây. HTTP health chỉ xác nhận API trả lời.
- Trên Desktop cập nhật, đặt `auth.host`, `signaling.host`, `file.transfer.host` trong `config/auth-client.properties` thành tên meet. Giữ TCP 8443, 8444, 9001 tương ứng. Phân phối duy nhất chứng chỉ công khai `auth-server.cer` theo đường dẫn `auth.certificate`. Khi gia hạn TLS, cập nhật cả bản công khai trên client và khởi động lại dịch vụ dùng chứng chỉ.
- Thử đăng ký và nhận OTP bằng hộp thư kiểm thử. Với hệ thống mới, xác minh tài khoản quản trị rồi cấp quyền trong `Quan_Tri_Vien` theo `Ma_Nguoi_Dung` thực. Có thể dùng `INSERT INTO Quan_Tri_Vien (Ma_Nguoi_Dung) VALUES (<ID_đã_xác_minh>);` trong phiên quản trị MySQL. Đăng nhập lại bằng Admin Desktop.
- Thử Web tại `https://meet.example.org:9443`, đăng nhập Desktop, tạo phòng nhóm, gọi Cá nhân từ hai mạng khác nhau, thử thêm mạng hạn chế UDP và kiểm tra đường relay. Kiểm tra nhắc lịch, lịch cũ và mở lại sau restart.
- Gửi tệp hai chiều và thử tải tiếp. Khi Admin giữ `FILE_BACKUP=0`, `maxWebStoredFileBytes` phải bằng 0. P2P và TURN không ghi nội dung tệp vào kho server. Máy gửi phải còn trong phòng. Dữ liệu đi qua TURN vẫn dùng băng thông VPS 1.
- Để thử lưu tạm, bật `FILE_BACKUP=1` trên Admin Desktop, lưu và **Đồng bộ**. Chỉ đánh dấu cho phép lưu tạm trên tệp thử. Khi người nhận đã thử WebRTC và báo thất bại, máy gửi có thể tải một bản lên cho cả phòng. Server kiểm tra lần thử và quyền, không thể tự xác nhận lỗi mạng phía người nhận. Kiểm tra dọn tệp khi đóng phòng. Tắt quyền ngăn lần tải lên mới, không xóa ngay bản đang có. Ảnh chèn vào bảng trắng và tài liệu qua kho cũng cần bật lưu tạm và xác nhận riêng.
- Web giới hạn 512 MiB, Desktop 1 GiB. Admin có thể hạ `FILE_MB`. Kho còn chịu `file.transfer.max-file-size-mb` và tổng hạn mức 10 GiB, không dành sẵn 10 GiB trên đĩa. Máy Web cần OPFS và đủ dung lượng tạm. Đo thời gian, dung lượng và tải đồng thời theo cấu hình thật.
- Image backend đặt trần 256 kết nối HTTP, 32 kết nối chờ, thời gian chờ rảnh 15 giây, thời gian đọc yêu cầu 180 giây và trả lời tối đa 1.800 giây theo [tài liệu JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.httpserver/module-summary.html). Đây là giới hạn của tiến trình HTTP. Theo dõi tải thực tế và kiểm tra cả đăng nhập, signaling, SMTP, TURN và media trước khi mở rộng.
- Nếu phát hành lỗi, ngừng nhận cuộc họp mới, dừng dịch vụ vừa nâng cấp, khôi phục đồng bộ dữ liệu, định danh và cấu hình đã sao lưu khi cần. Dùng lại tag image cũ và chạy lại Compose theo từng máy. Không dùng `down -v` trong lúc cập nhật hoặc quay lui.
