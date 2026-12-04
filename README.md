# Nhận Nhập Liệu — nhận chữ từ điện thoại, gõ vào bất kỳ ứng dụng nào trên máy tính

Ứng dụng desktop nhỏ (Electron, **Windows**) — **không còn là trình duyệt**. Việc duy nhất của nó là
nhận dữ liệu nhập từ điện thoại rồi **gõ thật vào vị trí con trỏ** của ứng dụng đang được chọn trên
máy tính (Word, Excel, Zalo, trình duyệt, phần mềm kế toán...), không phụ thuộc cửa sổ nào.

Nguồn dữ liệu nhập:

1. **App Truyền tệp (`truyentep`) trên điện thoại** — ô "Nhập chữ sang máy tính": gõ trên điện thoại, chữ hiện
   ngay trên máy tính (kể cả xoá lùi, Enter, tiếng Việt có dấu). Kết nối bằng mã 6 số, cùng Wi-Fi.
2. **Quét QR / mã vạch** — điện thoại quét mã, nội dung được gõ vào ô đang chọn rồi tự bấm Enter.

Ngoài ra vẫn **gửi/nhận tệp** giữa điện thoại và máy tính trong cùng kết nối ở mục 1.

## Cách dùng

1. Cài file `.exe` (tải ở tab **Actions** → lượt chạy mới nhất → mục *Artifacts* → `nhan-nhap-lieu-windows`).
2. Mở app, nhập **mã 6 số** hiển thị trên điện thoại rồi bấm **Kết nối** (mã được nhớ cho lần sau, tự kết nối lại).
3. Trên máy tính, click vào ô cần nhập ở bất kỳ ứng dụng nào. Gõ trên điện thoại — chữ xuất hiện ở đó.
4. Đóng cửa sổ chỉ **ẩn xuống khay hệ thống**, app vẫn chạy nền. Thoát hẳn: chuột phải biểu tượng ở khay → *Thoát*.

Cửa sổ có công tắc **"Cho phép gõ vào ô đang chọn"** (tắt khi không muốn máy tính nhận chữ), nút **Thử gõ**,
và tuỳ chọn **Tự chạy khi mở Windows**.

> Windows không cho app thường gõ vào cửa sổ đang chạy bằng quyền Quản trị. Muốn gõ vào các cửa sổ đó, hãy
> mở app này bằng quyền Quản trị (Run as administrator).

## Cách hoạt động

- `desktop/typer.js` — gõ phím thật bằng `SendInput` của Windows (mã Unicode nên gõ được tiếng Việt/emoji bất
  kể bộ gõ nào). Chạy qua 1 tiến trình PowerShell nền, không cần biên dịch module native.
- `desktop/index.html` — giao diện nhỏ + kết nối điện thoại (Firebase chỉ để 2 máy tìm thấy nhau, dữ liệu đi
  thẳng qua WebRTC DataChannel, **chỉ cùng mạng LAN**) + nhận/gửi tệp + phiên quét QR.
- `desktop/main.js` — cửa sổ, khay hệ thống, ghi tệp nhận được xuống đĩa từng đoạn, lịch sử quét (xuất Excel).
- `docs/` — trang web điện thoại mở ra khi quét mã QR, phục vụ qua GitHub Pages
  (`https://trinhconghau22111999-arch.github.io/in_code/`).
- `.github/workflows/build.yml` — tự build file cài đặt Windows và deploy trang `docs/`.

Dữ liệu cục bộ (mã kết nối, thư mục lưu tệp) nằm ở `~/.nhan-nhap-lieu/`.
