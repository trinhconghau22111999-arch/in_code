package Com.hau.name.webrtc

import com.google.firebase.database.FirebaseDatabase

/**
 * Điểm truy cập Realtime Database DUY NHẤT của app điện thoại.
 *
 * Database nằm ở region asia-southeast1 nên PHẢI chỉ định URL tường minh (trùng với app máy tính).
 * Nếu để FirebaseDatabase.getInstance() không có URL, SDK có thể trỏ về database mặc định
 * (region Mỹ) và hai máy sẽ không bao giờ gặp nhau.
 */
object RoomDb {
    const val URL = "https://qrremod-default-rtdb.asia-southeast1.firebasedatabase.app"

    fun instance(): FirebaseDatabase = FirebaseDatabase.getInstance(URL)
}
