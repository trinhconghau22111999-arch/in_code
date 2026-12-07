; Khi cài: nếu Tường lửa Windows đang bật thì hỏi người dùng có muốn thêm NGOẠI LỆ cho app không.
; (Thêm ngoại lệ chỉ cho riêng app, an toàn hơn là tắt hẳn tường lửa của cả máy.)
!macro customInstall
  IfSilent fw_done
  StrCpy $R0 0
  ReadRegDWORD $R1 HKLM "SYSTEM\CurrentControlSet\Services\SharedAccess\Parameters\FirewallPolicy\StandardProfile" "EnableFirewall"
  ReadRegDWORD $R2 HKLM "SYSTEM\CurrentControlSet\Services\SharedAccess\Parameters\FirewallPolicy\PublicProfile" "EnableFirewall"
  ReadRegDWORD $R3 HKLM "SYSTEM\CurrentControlSet\Services\SharedAccess\Parameters\FirewallPolicy\DomainProfile" "EnableFirewall"
  IntCmp $R1 1 fw_on 0 0
  IntCmp $R2 1 fw_on 0 0
  IntCmp $R3 1 fw_on fw_done fw_done
  fw_on:
    MessageBox MB_YESNO|MB_ICONQUESTION "Tường lửa Windows đang BẬT và có thể chặn kết nối của ứng dụng.$\r$\n$\r$\nBấm YES để thêm ngoại lệ cho ứng dụng này (cần quyền Quản trị, an toàn hơn là tắt hẳn tường lửa).$\r$\nBấm NO để bỏ qua." IDNO fw_done
    StrCpy $R4 '/c netsh advfirewall firewall add rule name="Nhan Nhap Lieu 2 (out)" dir=out action=allow program="$INSTDIR\${APP_EXECUTABLE_FILENAME}" enable=yes profile=any & netsh advfirewall firewall add rule name="Nhan Nhap Lieu 2 (in)" dir=in action=allow program="$INSTDIR\${APP_EXECUTABLE_FILENAME}" enable=yes profile=any'
    ExecShell "runas" "cmd.exe" '$R4' SW_HIDE
  fw_done:
!macroend
