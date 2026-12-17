# Server chat trong mạng LAN

Server cho app HelloHAU chạy trên máy tính. Server giữ:

- **Tài khoản**: mật khẩu được mã hoá (scrypt), không lưu dạng chữ thường.
- **Bạn bè**: lời mời kết bạn và danh sách bạn bè.
- **Tin nhắn**: phòng chung và tin nhắn riêng. Máy nào đang tắt app thì lúc mở lại sẽ nhận bù các tin bị lỡ.
- **Ảnh đại diện**: lưu trong thư mục `server/avatars/`, ai cũng xem được.
- **Ảnh, video, tệp gửi trong tin nhắn**: lưu trong thư mục `server/uploads/`, mỗi file tối đa 50 MB.
  - Ảnh: jpg, png, gif, webp
  - Video: mp4, 3gp, webm, mkv, mov (xem được trong app, tua được)
  - Tệp: pdf, doc, docx, xls, xlsx, ppt, pptx, txt, zip, rar, 7z, mp3, m4a, wav
- **Đã xem, đang soạn tin, lần cuối online, sửa / thu hồi tin, tìm kiếm tin, tải tin cũ theo trang (30 tin)**.

Dữ liệu nằm trong file `server/chat.db` (SQLite) và thư mục `server/avatars/`, không đưa lên GitHub.
Xoá chúng là xoá hết tài khoản, tin nhắn và ảnh.

## Chạy server

Cần Node.js 22.13 trở lên.

```powershell
cd server
npm install
npm start
```

Khi chạy, server in ra địa chỉ, ví dụ `http://192.168.110.55:3000`.
Địa chỉ này phải giống `SERVER_URL` trong `app/src/main/java/vn/edu/hau/hellohau/socket/SocketManager.kt`.
Nếu IP máy tính đổi thì sửa `SERVER_URL` rồi build lại app.
Cửa sổ chạy server phải để mở suốt lúc dùng app.

## Lưu ý

- Điện thoại phải bắt cùng Wi-Fi với máy tính, và mạng không được chặn các thiết bị nói chuyện với nhau.
- SQLite trên điện thoại chỉ là bản sao tin nhắn để mở app xem được ngay; đăng nhập kiểm tra trên server.
- Chưa đăng xuất thì mở app vào thẳng Trang chủ, kể cả khi mất mạng.
- Tin gửi lúc mất mạng nằm trong hàng chờ (hiện "Đang gửi...") và tự gửi khi kết nối lại.
  File bị server từ chối hiện "Gửi lỗi", nhấn giữ để gửi lại hoặc xoá.
- Máy mới đăng nhập chỉ tải 30 tin mới nhất mỗi cuộc trò chuyện, cuộn lên để tải thêm.
- App chạy nền (có thông báo nhỏ "HelloHAU đang chạy nền") để vẫn nhận thông báo tin mới khi đã thoát app.
- Gọi video vẫn dùng Firebase như cũ, không đi qua server này.

## Cuộc gọi thoại / video

Server chuyển tín hiệu cuộc gọi qua Socket.IO và chạy luôn một trạm chuyển tiếp TURN (file `turn.js`) ở cổng **UDP 3478**. Khi 2 máy không nối thẳng được với nhau (máy ảo Android, điện thoại đang phát hotspot...), tiếng và hình đi vòng qua máy tính này. Tường lửa Windows cần cho phép `node.exe` nhận UDP (đổi cổng bằng biến môi trường `TURN_PORT`, nhưng app đang dùng cố định 3478).
