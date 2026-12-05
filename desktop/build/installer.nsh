; Tự đăng ký chạy cùng Windows ngay khi cài (không cần mở app bằng tay trước)
!macro customInstall
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "NhanNhapLieuRieng" '"$INSTDIR\${APP_EXECUTABLE_FILENAME}.exe"'
!macroend

!macro customUnInstall
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "NhanNhapLieuRieng"
!macroend
