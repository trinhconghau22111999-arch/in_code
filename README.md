# Nhận Nhập Liệu — nhận chữ từ điện thoại, gõ vào bất kỳ ứng dụng nào trên máy tính

Ứng dụng desktop nhỏ (Electron, **Windows**). Việc duy nhất của nó là nhận chữ gõ từ điện thoại rồi
**gõ thật vào vị trí con trỏ** của ứng dụng đang được chọn trên máy tính (Word, Excel, Zalo, trình duyệt...).

- Dùng app `truyentep` trên điện thoại, ô "Nhập chữ sang máy tính".
- Mã kết nối **cố định: `BANHTHITUNG`** (không còn mã 6 số). Điện thoại và máy tính dùng chung Wi-Fi.
- Chữ được gõ **không dấu** (tiếng Việt tự bỏ dấu) và **không còn xoá lùi**.
- Không còn quét QR/mã vạch, không còn gửi/nhận tệp.

## Cách dùng

1. Cài file `.exe` (tab **Actions** → lượt chạy mới nhất → *Artifacts* → `nhan-nhap-lieu-windows`).
2. Mở app: tự kết nối bằng mã `BANHTHITUNG` (bấm **Ngắt** nếu muốn dừng).
3. Click vào ô cần nhập ở bất kỳ ứng dụng nào, rồi gõ trên điện thoại.
4. Đóng cửa sổ chỉ **ẩn xuống khay hệ thống**; thoát hẳn: chuột phải biểu tượng ở khay → *Thoát*.

> Windows không cho app thường gõ vào cửa sổ đang chạy bằng quyền Quản trị. Muốn gõ vào các cửa sổ đó, hãy mở app bằng quyền Quản trị.
