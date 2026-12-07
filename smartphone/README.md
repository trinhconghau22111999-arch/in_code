# truyentep — app quét mã trên điện thoại (Android)

Quét QR / mã vạch bằng camera sau và gửi nội dung (kèm Enter) sang máy tính chạy app **Nhận Nhập Liệu**
(thư mục `desktop/`) qua cùng Wi-Fi. Mã kết nối cố định: `TranThanhTung`.

## Cách hoạt động

- `CameraActivity`: màn hình duy nhất — khung quét CameraX + ML Kit, ô hiển thị mã vừa quét, nút Cài đặt.
- `CameraStreamService` + `webrtc/`: giữ kết nối WebRTC (chỉ 1 DataChannel, chỉ trong mạng LAN) với máy tính;
  Firebase Realtime Database chỉ dùng để 2 máy tìm thấy nhau (`rooms/TranThanhTung/viewers/...`).
- `CameraStreamService`: foreground service giữ kết nối nền (thông báo + wake lock, `BootReceiver` tự bật lại sau khi mở máy) → mở app là đã kết nối.
- `ScanSettingsActivity`: giới hạn quét lặp, lọc ký tự đặc biệt, lịch sử (xuất Excel), chụp ảnh khi quét (mặc định tắt).

Build: tab **Actions** của repo → *Android-APK-…* (xem README ở thư mục gốc).
