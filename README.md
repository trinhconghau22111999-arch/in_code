# Nhận Nhập Liệu — nhận chữ từ điện thoại, gõ vào bất kỳ ứng dụng nào trên máy tính

Ứng dụng desktop nhỏ (Electron, **Windows**). Việc duy nhất của nó là nhận chữ gõ từ điện thoại rồi
**gõ thật vào vị trí con trỏ** của ứng dụng đang được chọn trên máy tính (Word, Excel, Zalo, trình duyệt...).

- Dùng app `truyentep` trên điện thoại, ô "Nhập chữ sang máy tính".
- Mã kết nối **cố định: `BANHTHITUNG`** (không còn mã 6 số). Điện thoại và máy tính dùng chung Wi-Fi.
- Chữ được gõ **không dấu** (tiếng Việt tự bỏ dấu) và **không còn xoá lùi**.
- Không còn quét QR/mã vạch, không còn gửi/nhận tệp.

## Cách dùng

1. Cài file `.exe` (tab **Actions** → lượt chạy mới nhất → *Artifacts* → `nhan-nhap-lieu-windows`).
2. Mở app: **không hiện cửa sổ**, chỉ có biểu tượng nhỏ ở khay hệ thống (góc dưới bên phải). App tự kết nối bằng mã `BANHTHITUNG`; khi đang kết nối với điện thoại, biểu tượng **chớp liên tục (1 giây 2 lần)**.
3. Click vào ô cần nhập ở bất kỳ ứng dụng nào, rồi gõ trên điện thoại.
4. Chuột phải biểu tượng ở khay: xem trạng thái, bật/tắt gõ, tự chạy khi mở Windows, *Thoát*.

> Windows không cho app thường gõ vào cửa sổ đang chạy bằng quyền Quản trị. Muốn gõ vào các cửa sổ đó, hãy mở app bằng quyền Quản trị.

## App thứ 2: `truyentep/` (Android, trên điện thoại)

Bản sao của app `truyentep` (repo `trinhconghau22111999-arch/truyentep`, repo gốc không bị thay đổi) đặt trong thư mục
`truyentep/` và **đã rút gọn**: màn hình chính có **khung quét QR/mã vạch cố định + ô hiển thị mã vừa quét (chỉ đọc)**.
Quét xong mã được gửi sang máy tính ngay (kèm Enter), mã kết nối cố định `BANHTHITUNG`.

- **Kết nối chạy nền (như bản cũ):** dịch vụ giữ kết nối sẵn với máy tính (có thông báo "Kết thúc", giữ CPU thức, tự bật lại sau khi mở máy),
  nên mở app ra là đã kết nối liền. Camera quét chỉ bật khi app đang hiện. Thoát hẳn: bấm Back, bấm "Kết thúc" ở thông báo, hoặc vuốt app khỏi đa nhiệm.
- **Quét nhanh:** mã khác quét ngay không phải chờ (chỉ cùng 1 mã mới chờ ~0,8 giây), ảnh phân tích 1280×720,
  chỉ dò QR + mã vạch 1D (Code 128/39/93, Codabar, ITF, EAN-8/13, UPC-A/E).
- Cài đặt (nút phía trên khung quét): giới hạn quét trùng lặp, bộ lọc ký tự đặc biệt + ô loại trừ, lịch sử quét
  (xuất Excel, tự xoá), chụp ảnh mỗi khi quét (**mặc định tắt**),
  **rung** và **tiếng bíp** khi quét thành công (mỗi thứ 1 thanh kéo 0–100%, kéo về 0 = tắt; mặc định 50%;
  rung/bíp ngay khi đọc được mã, không chờ gửi sang máy tính; mã bị bộ lọc ký tự đặc biệt chặn hoặc vượt giới hạn quét lặp thì im lặng).

Workflow `.github/workflows/build-apps.yml` build cả 2 app (tab **Actions** → *Artifacts* → `Windows-installer-*` và
`Android-APK-*`). Android cần 2 GitHub Secrets trong repo `in_code`: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`
(thêm `GOOGLE_SERVICES_JSON_BASE64` nếu muốn dùng `google-services.json` thật).
