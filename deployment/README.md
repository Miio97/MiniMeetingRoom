# MiniMeetingRoom trên bốn VPS

Nếu chỉ có hai máy, dùng [hướng dẫn hai VPS](HAI-VPS.md) với một SFU và Coturn chạy cùng backend.

Một project Maven cho NetBeans. Ubuntu Server 24.04 chạy Docker Engine và Compose v2 trên từng VPS. Mỗi máy chỉ nhận gói của vai trò đó. Hai máy SFU chạy cùng image Go. Máy giám sát gửi số liệu qua HTTPS và không cần quyền truy cập MySQL.

| VPS | Thư mục | Image | Cổng cần cho phép |
|---|---|---|---|
| Backend + MySQL | `backend` | `mmr/backend`, `mysql:8.4` | Caddy trên TCP 80/443. Desktop dùng TCP 8443, 8444 và 9001. Khi dùng Caddy cùng máy, giữ 9443, 9444 và MySQL 3306 trên loopback |
| SFU 01 | `sfu-01` | `mmr/sfu`, `mmr/monitor` | UDP 40000–41999. TCP 8766 trên IP riêng, chỉ cho backend |
| SFU 02 | `sfu-02` | `mmr/sfu`, `mmr/monitor` | Như SFU 01 trên IP khác |
| STUN / TURN | `stun-turn` | Coturn, `mmr/monitor` | 3478 UDP và TCP, 5349 TCP cho TLS, 49160–50159 UDP cho relay |

## Chạy từ NetBeans trên máy phát triển

Dùng **Run File** cho từng lớp. Thư mục làm việc là gốc project.

| Lớp Java | Cách chạy |
|---|---|
| `server.Main` | Chế độ cũ, mặc định tự chạy Go cục bộ ở 8766 |
| `server.launcher.BackendMain` | Chạy backend độc lập. Dùng `config/backend/server.properties` nếu có, nếu thiếu dùng `config/auth-server.properties`. Mặc định kết nối cả hai SFU trên 127.0.0.1 qua cổng 8767 và 8768 |
| `server.launcher.Sfu01Main` | Chạy Go trên Windows, TCP 8767, UDP 40000–40999 |
| `server.launcher.Sfu02Main` | Chạy Go trên Windows, TCP 8768, UDP 41000–41999 |
| `server.launcher.StunTurnMain` | Chạy Coturn nếu có lệnh `turnserver` hoặc đường dẫn thực thi trong `MMR_TURNSERVER`. Đọc `config/stun-turn/turnserver.conf`. Nếu thiếu file đó và đã cấu hình Docker trong `deployment/stun-turn`, chạy riêng dịch vụ Coturn bằng Compose |
| `client.ClientMain` và `admin.AdminMain` | Mở giao diện người dùng hoặc quản trị. `client.Main` vẫn tự chọn theo quyền |

Cần JDK 21 trở lên và bộ Go của dự án cho hai lớp SFU Windows. `BackendMain` đọc toàn bộ cấu hình từ `config/backend/server.properties` khi tệp tồn tại. Hãy giữ cả thông tin MySQL, chứng chỉ và các cổng trong tệp đó. `server.Main` vẫn dùng `config/auth-server.properties`. Biến môi trường `MMR_*` được ưu tiên. Khởi động lại tiến trình vừa sửa cấu hình.

Khi chạy cùng máy, mỗi SFU đọc `config/sfu-01/server.properties` hoặc `config/sfu-02/server.properties`. Dùng `media.control.bind=127.0.0.1`, `monitor.enabled=false` và hai cổng riêng. Backend đọc `media.sfu-01.url=http://127.0.0.1:8767` và `media.sfu-02.url=http://127.0.0.1:8768`. Hai SFU dùng số liệu tài nguyên của Backend. Cấu hình cũ có `media.control.url` và chưa có `media.sfu-01.url` chỉ dùng một SFU theo `media.primary`.

### Thử tạo phòng khi máy phát triển có tải cao

Đặt `media.ignore.local.load=true` trong `config/backend/server.properties` khi dùng
`BackendMain`, hoặc trong `config/auth-server.properties` khi dùng `server.Main`.
Khởi động lại backend để áp dụng. Biến môi trường `MMR_MEDIA_IGNORE_LOCAL_LOAD`
được ưu tiên. Mặc định là `false`.

Khi tất cả SFU dùng địa chỉ điều khiển `127.0.0.1`, tùy chọn này cho phép backend
và SFU nhận phòng và thành viên mới cả khi vượt ngưỡng 80% và 92%. Số đo và
cảnh báo vẫn hoạt động. Lệnh tạm ngừng của Admin, bảo trì, giới hạn phòng,
kiểm tra kết nối và độ mới của số liệu vẫn áp dụng. Nếu có SFU ở máy khác,
cả cụm dùng ngưỡng bình thường. Tắt tùy chọn sau khi thử để tránh quá tải máy.

### Khóa kết nối

| Trên mỗi SFU | Trên Backend cho SFU 01 | Trên Backend cho SFU 02 |
|---|---|---|
| `media.control.secret` xác thực lệnh Backend gửi sang Go | `media.sfu-01.secret` | `media.sfu-02.secret` |
| `monitor.key` xác thực số liệu SFU gửi về Backend | `monitor.key.sfu-01` | `monitor.key.sfu-02` |

Giữ bí mật bốn giá trị riêng biệt. Để lấy khóa đang dùng, mở tệp của SFU và tìm đúng thuộc tính ở cột đầu. Nếu bỏ trống `media.control.secret`, launcher đọc hoặc tự tạo `control.key` trong `control.properties` cùng thư mục. Backend chỉ tự tìm khóa dự phòng đó khi URL dùng `127.0.0.1`. Khi tách máy phải điền khóa điều khiển vào cấu hình Backend. Để thay khóa, tạo một giá trị mới bằng `openssl rand -hex 32`, cập nhật hai đầu tương ứng rồi khởi động lại. Thư mục `config/` được Git bỏ qua. Chỉ sao chép thư mục của đúng SFU sang máy đó.

### Chuyển từng SFU sang máy Windows trong LAN

Ví dụ Backend ở `192.168.1.27`, SFU 01 ở `192.168.1.28`. Thay bằng IPv4 thật của hai máy. SFU 02 áp dụng tương tự với `sfu-02` và cổng 8768.

1. Trên Backend, đặt `web.bind=192.168.1.27`, `web.origins=https://192.168.1.27:9443`, `web.signaling.url=wss://192.168.1.27:9444/signaling`. Nếu cần dùng Desktop trên LAN, đổi cả `auth.bind`, `signaling.bind`, `file.transfer.bind` và các địa chỉ phía client. Để tạo chứng chỉ Backend cho IP này, chỉnh `lan.host` và `lan.bind` trong `config/lan.properties`, chạy `./scripts/start-lan.ps1 -Role Certificate`. Đặt `auth.keystore=config/lan-192-168-1-27.p12` và `auth.keystorePassword` bằng giá trị `tls.keystorePassword` trong tệp `.private.properties` cùng tên. Web mặc định dùng chung chứng chỉ này. Chỉ chuyển bản công khai `.cer` sang máy SFU và Desktop.
2. Trên SFU, đặt `server.id=sfu-01`, `media.control.bind=192.168.1.28`, `media.control.port=8767`. Để trống `media.public.ip` để dùng IP LAN trên. Giữ dải UDP `media.port.min` và `media.port.max`. Đặt `monitor.enabled=true`, `backend.url=https://192.168.1.27:9443`, `backend.certificate=config/sfu-01/backend.cer`. Lưu bản công khai của Backend vào đường dẫn vừa khai báo.
3. Tạo chứng chỉ riêng trên máy SFU khi chưa có cặp khóa. Tại thư mục gốc dự án chạy lệnh dưới đây. Đặt `media.tls.cert=config/sfu-01/fullchain.pem` và `media.tls.key=config/sfu-01/privkey.pem`. Giữ khóa riêng trên máy SFU.

```powershell
openssl req -x509 -newkey rsa:2048 -nodes -days 365 -subj "/CN=192.168.1.28" -addext "subjectAltName=IP:192.168.1.28" -keyout config/sfu-01/privkey.pem -out config/sfu-01/fullchain.pem
```

4. Trên Backend, lưu bản công khai `fullchain.pem` của SFU thành `config/backend/sfu-01.pem`. Đặt `media.sfu-01.url=https://192.168.1.28:8767`, `media.sfu-01.certificate=config/backend/sfu-01.pem` và kiểm tra hai cặp khóa. Cho phép TCP 8767 từ máy Backend đến SFU, UDP 40000–40999 từ client đến SFU 01, UDP 41000–41999 đến SFU 02 và HTTPS 9443 từ các SFU về Backend.
5. Chạy lại các launcher. Kiểm tra `ready on LAN (HTTPS)` và phần **Máy chủ** trong Admin. Mỗi SFU phải có kênh điều khiển hoạt động và mẫu tài nguyên mới trong 20 giây gần nhất. Nếu thấy `MONITOR_HTTP_403`, đối chiếu khóa giám sát. Với `MONITOR_OFFLINE`, kiểm tra địa chỉ Backend, cổng và chứng chỉ.

## Chuẩn bị image ở máy build

Script chuẩn bị scanner, hiệu ứng, build lại Flutter Web và đóng gói backend. Cần Flutter, JDK, Maven và Docker hỗ trợ Linux amd64.

```powershell
./deployment/build-images.ps1 -Version 1
```

Profile `mvn -Pbackend package` tạo `target/backend/backend.jar` và `lib/` riêng. Script xuất `target/backend-1.tar`, `target/sfu-1.tar` và `target/monitor-1.tar`. Chỉ chuyển file tar cần thiết và thư mục cấu hình mẫu của vai trò đến VPS. Trên mỗi VPS, dùng `docker load -i <tên-gói.tar>` cho từng image nội bộ. MySQL và Coturn tải từ registry. Chọn phiên bản image đã kiểm tra trước khi đưa vào sử dụng.

## Cấu hình thực tế trên VPS

1. Trong thư mục vai trò, sao chép `.env.example` thành `.env`, tạo thư mục `config` và đặt quyền đọc cho tiến trình tương ứng. Backend và SFU dùng UID 10001. Giữ file bí mật ngoài Git và ngoài image. Chọn `INTERFACE` là card mạng cần đo trên VPS, ví dụ `ens3`. Đặt `VERSION` trùng phiên bản đã tải. Dùng khóa ngẫu nhiên khác nhau cho từng mục, có thể tạo mỗi khóa bằng `openssl rand -hex 32`.
2. Trên backend, chép `server.properties.example` thành `config/server.properties`. Thay tên miền, origin, các cổng và địa chỉ STUN/TURN. Đặt chứng chỉ kèm khóa riêng dạng PKCS#12 trong `config/server.p12`. Điền mật khẩu keystore và hai mật khẩu MySQL khác nhau vào `.env`. Nếu dùng mail, đặt cấu hình SMTP trong `config/mail.private.properties` và địa chỉ nhận ở `monitor.alert.email`.
3. Trên từng SFU, đặt `PUBLIC_IP` là IPv4 client truy cập được và `PRIVATE_IP` là IPv4 riêng có trên máy, có đường đi từ backend. Đặt `config/fullchain.pem` và `config/privkey.pem` cho HTTPS. Tên DNS của SFU phải phân giải về IP riêng từ backend, khớp chứng chỉ được JVM tin cậy. Tường lửa chỉ cho backend vào TCP 8766. Mỗi SFU có `MEDIA_KEY` riêng. Trên backend, điền `SFU_01_KEY` và `SFU_02_KEY` vào `.env` theo đúng khóa của từng máy. Đặt `media.sfu-01.url` và `media.sfu-02.url` trỏ tới hai địa chỉ HTTPS riêng của chúng.
4. Trên VPS Coturn, chép `turnserver.conf.example` thành `config/turnserver.conf`, thay realm, chứng chỉ, khóa TLS và `static-auth-secret` khớp `TURN_SECRET` của backend. Nếu VPS dùng NAT, cấu hình thêm `external-ip=IP_PUBLIC/IP_PRIVATE` và chuyển tiếp cùng dải cổng relay. Đồng bộ giờ giữa các máy. Backend cấp thông tin xác thực TURN có hạn một giờ. Client lấy lại trước khi tạo kết nối mới nếu bản đã lưu quá 45 phút.
5. Mỗi máy ngoài backend có `AGENT_KEY` riêng, trùng đúng một trong các giá trị `monitor.key.sfu-01`, `monitor.key.sfu-02`, `monitor.key.stun` trên backend. `BACKEND` là địa chỉ HTTPS không có dấu gạch chéo cuối. Nhập tốc độ thực của từng VPS theo Mbps ở `monitor.<id>.up.mbps` và `monitor.<id>.down.mbps`. Để 0 nếu chưa biết. Giao diện vẫn hiển thị số Mbps đo được và bỏ trống phần trăm khi thiếu mẫu hoặc tốc độ tối đa.
6. Kiểm tra `docker compose config --quiet` từng thư mục. Trên VPS backend mới, chạy riêng `docker compose up -d mysql`, sau đó khôi phục bản sao lưu đầy đủ của Mini_Meeting_Room có cả procedure và các cập nhật theo [README chính](../README.md). Compose tạo database rỗng khi volume mới. Không chạy lại các migration đã áp dụng. MySQL dùng `lower_case_table_names=1` cho volume khởi tạo mới để tương thích tên bảng trên Windows. Kiểm tra giá trị trước khi dùng volume sẵn có. Giữ cả dữ liệu tệp, avatar, hiệu ứng trong volume `storage` và khóa định danh backend trong volume `state` khi chuyển máy.
   Trước khi khởi động Backend, chạy `SELECT Loai_Phong FROM MMR_Phong_Van_Hanh WHERE 1=0;` trên database đã khôi phục. Kết quả rỗng là đúng. Nếu MySQL báo thiếu cột `Loai_Phong`, áp dụng [014-room-color-labels.sql](../scripts/014-room-color-labels.sql) rồi kiểm tra lại. Bản 019 và `014-sfu-admin-indexes.sql` đều không tạo cột này.
7. Chạy `docker compose up -d` trên từng máy. Kiểm tra `docker compose ps`, log và trạng thái nhận mẫu trong Admin → Máy chủ. Bốn thẻ đo VPS, không khẳng định từng dịch vụ đã sẵn sàng. Kiểm tra riêng trạng thái kết nối từng SFU với backend. Thử cuộc gọi Cá nhân trực tiếp, qua mạng buộc dùng TURN, rồi phòng nhóm qua SFU. Thử lại bằng hai mạng Internet riêng trước khi công khai.

## Desktop và Admin trên AWS

Trong NetBeans, chạy `client.ClientMain` để mở Desktop hoặc `admin.AdminMain` để mở Admin. Cả hai đọc `config/auth-client.properties` từ gốc dự án. Chỉ tài khoản được Backend cấp quyền mới vào được Admin. Bản đóng gói dùng `client.Main` và chọn giao diện theo quyền tài khoản.

```properties
auth.host=minimeetingroom.duckdns.org
auth.port=8443
auth.certificate=config/aws-backend.cer
auth.timeoutMillis=15000
signaling.host=minimeetingroom.duckdns.org
signaling.port=8444
file.transfer.host=minimeetingroom.duckdns.org
file.transfer.port=9001
file.transfer.socket-timeout-ms=30000
web.port=443
```

Thư mục `config/` được Git bỏ qua. Khi chuyển máy, chép tệp cấu hình trên và đúng chứng chỉ công khai `aws-backend.cer` của Backend Java từ nguồn đã xác thực. Khi đổi chứng chỉ Java, cập nhật bản công khai trên các máy và đóng gói lại. Giữ khóa riêng trên máy chủ.

Trên VPS01, `auth.bind`, `signaling.bind` và `file.transfer.bind` dùng IPv4 riêng của EC2. Security group của Backend cho phép TCP 8443 (xác thực), 8444 (phòng và quản trị), 9001 (tệp và ảnh ghi chú). Các kết nối này dùng TLS trực tiếp. `web.port=443` trong cấu hình **client** chỉ dùng để tạo liên kết mời. Giữ nguyên cổng Web nội bộ của Java. Biến môi trường `MMR_WEB_PORT` được ưu tiên, mặc định khi thiếu cấu hình là 9443 cho LAN.

Để chạy qua LAN riêng, dùng `./scripts/start-lan.ps1 -Role Client` với thông số LAN đã cấu hình. Khi quay lại AWS, mở lại ứng dụng từ NetBeans hoặc gói Desktop mới.

## Web qua Caddy trên VPS backend

Với Caddy chạy trên cùng máy qua mạng host, giữ hai cổng Java 9443 và 9444 ở
`127.0.0.1`. Cho Caddy đọc chứng chỉ công khai `backend.crt` của Java trong
`/etc/caddy`. Chứng chỉ phải hợp lệ cho địa chỉ upstream. Thay tên miền ví dụ
bằng tên miền đã khai báo trong `web.origins` và `web.signaling.url`.

Để các lượt tải lớn không giữ kết nối Java, đặt `backend/stage-web.py` cạnh
`compose.yaml` trên Ubuntu 24.04, cùng thư mục chứa `caddy/` được gắn chỉ đọc
vào `/etc/caddy`. Sau khi build image và trước khi chuyển phiên bản, chạy
`nice -n 12 python3 stage-web.py mmr/backend:VERSION` với đúng tag của image mới.
Script dùng Python 3.12 và Docker, chỉ lấy `/app/web` từ container chưa chạy.
Script tính cùng mã phiên bản với Java, tạo gzip và thêm Brotli nếu có lệnh
`brotli` trong PATH. Mô hình `.tar.gz` đã nén sẵn. Mỗi phiên bản có thư mục
riêng dưới `caddy/web/_build/`. Giữ phiên bản cũ để các tab đang mở có thể
tải tiếp. Không đặt cấu hình, chứng chỉ hoặc tệp riêng trong thư mục Web.

```caddyfile
meeting.example.org {
    @webResponses path / /index.html /_build/*
    encode @webResponses zstd gzip

    @webAssets {
        path /_build/*
        not path */index.html */flutter_bootstrap.js */version.json */flutter_service_worker.js
        file {
            root /etc/caddy/web
            try_files {path}
        }
    }
    handle @webAssets {
        root * /etc/caddy/web
        header {
            Cache-Control "public, max-age=31536000, immutable"
            X-Content-Type-Options nosniff
            Referrer-Policy no-referrer
            Permissions-Policy "camera=(self), microphone=(self), display-capture=(self)"
        }
        file_server {
            precompressed br gzip
        }
    }

    reverse_proxy /signaling https://127.0.0.1:9444 {
        transport http {
            tls_trust_pool file /etc/caddy/backend.crt
            keepalive 10s
        }
    }

    reverse_proxy https://127.0.0.1:9443 {
        transport http {
            tls_trust_pool file /etc/caddy/backend.crt
            keepalive 10s
        }
    }

    handle_errors 502 503 504 {
        respond "MiniMeetingRoom dang bao tri." 503
    }
}
```

Caddy đọc trực tiếp tài nguyên tĩnh đã chuẩn bị. Trang chính, cấu hình khởi
động, API và những tệp chưa được chuẩn bị vẫn theo đường dẫn đến Java.
Kiểm tra `Content-Encoding` với `Accept-Encoding: br, gzip` cho `main.dart.js`
và `Content-Type: application/wasm` cho CanvasKit dưới đường dẫn của bản mới.
Caddy bỏ kết nối upstream
rảnh sau 10 giây, sớm hơn ngưỡng 15 giây của Java. Kiểm tra bằng
`sudo docker exec mmr-caddy caddy validate --config /etc/caddy/Caddyfile`
trước khi nạp bằng `sudo docker exec mmr-caddy caddy reload --config /etc/caddy/Caddyfile`.
Chọn lúc không có cuộc họp vì quá trình nạp lại có thể ngắt WebSocket.

Trong thư mục Compose của backend, dùng
`sudo docker compose logs --since 15m backend | grep MMR_WEB_AUTH`
để xem thời gian đăng nhập và khôi phục phiên. `service_ms` đo xử lý tại dịch vụ
tài khoản. `total_ms` tính từ lúc bộ xử lý HTTP bắt đầu đọc yêu cầu tới khi ghi
phản hồi hoặc gặp lỗi. Cả hai đều không bao gồm đường truyền tới trình duyệt.
Khi đăng nhập gặp khóa trên tài khoản, Backend trả `LOGIN_BUSY` để người dùng
có thể thử lại sau vài giây. Không tự động gửi lại mật khẩu.

## Phân bổ và ngừng nhận mới

Trước khi khởi động phiên bản này, kiểm tra đã có bản 016, dừng backend, sao lưu cả dữ liệu và procedure rồi chạy [017-resource-routing.sql](../scripts/017-resource-routing.sql) trong database ứng dụng. Bản 017 cần quyền tạo bảng, thay đổi cột, tạo trigger và procedure. Tài khoản chạy backend cần quyền thực thi các procedure mới và đọc, ghi bảng phân bổ, bảng điều khiển.

Sau 017, giữ backend ở trạng thái dừng và sao lưu cả thư mục `storage/effects/`. Chạy [018-publish-admin.sql](../scripts/018-publish-admin.sql) trên cùng database. Kiểm tra tài khoản backend có quyền đọc, ghi các bảng cấu hình và hiệu ứng mới. Chạy [019-deployment.sql](../scripts/019-deployment.sql) để cập nhật OTP, lịch và thủ tục tạo phòng v4. Khởi động backend mới, triển khai lại Web và cập nhật Desktop, kể cả máy Admin. Dùng bản Admin mới để kiểm tra danh mục trước lần **Đồng bộ** đầu tiên. Các lần đổi mẫu, giao diện mặc định, FAQ, bảo trì và giới hạn về sau chỉ cần lưu bản nháp rồi đồng bộ. Xem [quy trình quản trị](../README.md#bảng-quản-trị-javafx).

Để theo dõi phiên TURN, chỉ cho phép máy cục bộ truy cập cổng số liệu, mặc định TCP 9641. Sau đó bật Prometheus trong [cấu hình Coturn](stun-turn/turnserver.conf.example) nếu bản cài có hỗ trợ. Đặt `TURN_METRICS_PORT` theo cổng đã chọn cho agent. Khi không đọc được số liệu, Admin hiển thị dấu gạch ngang.

Backend dùng giá trị cao nhất trong CPU, RAM, dung lượng đĩa đã dùng và phần trăm băng thông từng chiều có cấu hình. Khi chưa biết tốc độ đường truyền, chỉ số Mbps vẫn được hiển thị nhưng không kích hoạt ngưỡng mạng. Agent gửi mẫu mỗi 5 giây. SFU cần phản hồi kênh điều khiển và có mẫu dưới 20 giây để nhận thêm người.

| Điều kiện | Hành vi |
|---|---|
| Tạo phòng, mở lại hoặc bắt đầu lịch hẹn | Chọn SFU có tải thấp nhất dưới 80%. Nếu bằng nhau, ưu tiên máy có ít phòng đang mở và chờ mở hơn. Đặt lịch trước chưa giữ SFU. |
| Cả hai SFU từ 80% trở lên hoặc không sẵn sàng | Tạm ngừng mở phòng cần SFU. Phòng Cá nhân vẫn dùng P2P hoặc TURN khi backend còn nhận mới. |
| Có chỉ số từ 90% | Cảnh báo trên Admin và email nếu đã cấu hình. |
| Có chỉ số từ 92% | Tự ngừng nhận mới trên máy đó. Khi tất cả chỉ số giảm còn 80% trở xuống, tự mở lại nếu Admin không khóa. Ở đúng 80%, SFU chỉ tiếp nhận người vào phòng hiện có. |
| Admin ngừng nhận mới | Lưu trạng thái qua khởi động lại. Nút Mở nhận lại gỡ lệnh thủ công, vẫn tuân thủ ngưỡng tự động. |

Trên backend, lệnh này áp dụng cho tạo, mở và tham gia phòng. Trên SFU, lệnh áp dụng cho phòng mới và người vào thêm trên máy đó. Phiên hiện có được giữ nguyên, không tự chuyển phòng sang SFU khác. Với STUN/TURN, backend ngừng cấp cấu hình mới. Thông tin TURN đã cấp còn hạn tối đa một giờ. Lệnh không tắt Docker và không chặn truy cập trực tiếp đến cổng STUN.

## Cập nhật

Build phiên bản mới, chuyển đúng gói thay đổi, nạp bằng `docker load`, đổi `VERSION` rồi chạy `docker compose up -d`. Nếu một máy dùng hai image nội bộ, nạp đủ hai image cùng phiên bản. Chọn thời điểm không còn phòng hoạt động trước khi thay backend hoặc SFU. Sao lưu database, volume, chứng chỉ và cấu hình trước khi nâng cấp. Giữ image cũ để quay lại khi schema tương thích. Tránh xóa volume khi cập nhật.
