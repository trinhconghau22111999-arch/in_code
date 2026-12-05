; Tự đăng ký chạy cùng Windows ngay khi cài (không cần mở app bằng tay trước)
!macro customInstall
  ; Luật tường lửa: cho app nhận và gửi (WebRTC mở cổng UDP), không cần bấm "Cho phép" khi mở lần đầu
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="NhanNhapLieuRieng"'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="NhanNhapLieuRieng" dir=in action=allow program="$INSTDIR\${APP_EXECUTABLE_FILENAME}.exe" enable=yes profile=private,public'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="NhanNhapLieuRieng-out" dir=out action=allow program="$INSTDIR\${APP_EXECUTABLE_FILENAME}.exe" enable=yes profile=private,public'
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "NhanNhapLieuRieng" '"$INSTDIR\${APP_EXECUTABLE_FILENAME}.exe"'
!macroend

!macro customUnInstall
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="NhanNhapLieuRieng"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="NhanNhapLieuRieng-out"'
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "NhanNhapLieuRieng"
!macroend
