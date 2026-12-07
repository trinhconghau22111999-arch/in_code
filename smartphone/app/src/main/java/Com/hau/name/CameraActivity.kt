@file:OptIn(androidx.camera.core.ExperimentalGetImage::class)

package Com.hau.name

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.ViewGroup
import android.view.GestureDetector
import android.view.MotionEvent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Size
import android.widget.ImageView
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import android.graphics.RectF
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * MAN HINH CHINH: [nut Cai dat] -> [khung quet CO DINH] -> [o hien ma vua quet (chi doc)].
 *
 * - Ket noi may tinh chay NEN (CameraStreamService la foreground service): mo app ra la da ket noi san.
 *   Camera quet chi bat khi app dang hien tren man hinh; Home / tat man hinh chi tat camera quet.
 * - Quet duoc ma QR/vach thi gui NGAY sang may tinh (kem Enter) va hien ma len o chi doc.
 * - Khong nhap tay: chi nhan noi dung tu viec quet.
 * - Loc ky tu dac biet, gioi han quet trung lap, lich su, chup anh: lay tu man Cai dat.
 * - Chua ket noi may tinh thi khong gui ma (bao 1 lan).
 * - Bam Back = thoat han + ngat ket noi.
 */
class CameraActivity : AppCompatActivity() {

    private lateinit var scanOutput: ScanOutputController
    private lateinit var scanFeedback: ScanFeedback
    private lateinit var scanList: ListView
    private lateinit var scanListAdapter: ArrayAdapter<ScanDayListStore.Row>
    private var pendingPhotoRow: ScanDayListStore.Row? = null
    private lateinit var searchInput: android.widget.EditText
    private lateinit var searchStatus: TextView
    private lateinit var btnSearchBack: TextView
    private var searchQuery: String = ""
    private var connected = false
    private lateinit var ledStrip: LedStripView
    private val mainHandler = Handler(Looper.getMainLooper())

    // ---- quet ma ----
    private lateinit var previewView: PreviewView
    private lateinit var captureBox: View
    private lateinit var btnCapture: TextView
    private lateinit var btnCaptureCancel: TextView
    private var captureMode = false
    private var captureRequested = false   // bấm Chụp lần 2: chỉ quét đúng 1 khung để lấy mã trong khung
    // Kich thuoc anh ML Kit (da xoay dung chieu) de doi toa do khung chup sang toa do anh
    private val textRecognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var lastImageW = 0
    private var lastImageH = 0
    private lateinit var scanPlaceholder: TextView
    private lateinit var btnTorch: TextView
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var scanExecutor: ExecutorService? = null
    private var barcodeScanner: BarcodeScanner? = null
    private var scanning = false
    private lateinit var freezeView: ImageView
    private var imageCapture: ImageCapture? = null
    private var capturing = false
    private val photoExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var torchOn = false
    /** Ma va thoi diem xu ly gan nhat: chi CUNG 1 ma moi bi bo qua trong [SAME_CODE_COOLDOWN_MS]. */
    private var lastSeenContent: String? = null
    private var lastSeenAt = 0L
    private var lastNotConnectedToastAt = 0L
    private var lastScanned: String? = null
    private var duplicateStreak = 0
    private var duplicateToastShown = false
    private var lastBlockedContent: String? = null
    /** Che do chup anh: ma doc lan 1 (cho lan 2 xac nhan) va anh chup luc doc lan 1. */
    private var pendingContent: String? = null
    private var pendingShot: Shot? = null

    private val connectionStatusListener = object : CameraStreamService.ConnectionStatusListener {
        override fun onConnectionStatusChanged(connectedCount: Int, summary: String) {
            runOnUiThread {
                connected = connectedCount > 0
                scanOutput.setStatus(connected, summary)
                ledStrip.setConnected(connected)
            }
        }
    }

    /** Service co the chua kip tao xong ngay sau startForegroundService() - thu lai vai lan
     *  cach nhau ngan de dang ky nghe trang thai NGAY KHI service san sang. */
    private val registerStatusListenerRunnable = object : Runnable {
        override fun run() {
            val service = CameraStreamService.instance
            if (service != null) {
                service.addConnectionStatusListener(connectionStatusListener)
            } else {
                mainHandler.postDelayed(this, 300L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)
        scanOutput = ScanOutputController(findViewById(R.id.scan_output))
        scanFeedback = ScanFeedback(this)
        scanOutput.setConnected(false)
        ledStrip = findViewById(R.id.led_strip)
        ledStrip.setConnected(false)
        ledStrip.setOnClickListener { showDiagnostics() }

        previewView = findViewById(R.id.preview)
        freezeView = findViewById(R.id.freeze_view)
        // TextureView de bo goc khung quet (SurfaceView khong bi cat theo outline)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scanPlaceholder = findViewById(R.id.scan_placeholder)
        btnTorch = findViewById(R.id.btn_torch)

        // Danh sach ma da quet (phien nay): ma moi nhat luon o tren cung
        scanListAdapter = object : ArrayAdapter<ScanDayListStore.Row>(this, 0) {
            override fun getView(position: Int, convertView: android.view.View?, parent: ViewGroup): android.view.View {
                val row = getItem(position)!!
                val box: android.widget.LinearLayout
                if (convertView is android.widget.LinearLayout) {
                    box = convertView
                } else {
                    box = android.widget.LinearLayout(context).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(dp(14), dp(8), dp(10), dp(8))
                        addView(TextView(context).apply {
                            setTextColor(Color.WHITE); textSize = 16f
                        }, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(TextView(context).apply {
                            setTextColor(0xFFA6A6AD.toInt()); textSize = 13f
                        }, android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { leftMargin = dp(8) })
                        addView(TextView(context).apply {
                            text = "Ảnh"; setTextColor(Color.WHITE); textSize = 13f
                            gravity = android.view.Gravity.CENTER
                            setBackgroundResource(R.drawable.bg_input_field)
                            setPadding(dp(12), dp(6), dp(12), dp(6))
                            isFocusable = false
                        }, android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { leftMargin = dp(8) })
                    }
                }
                (box.getChildAt(0) as TextView).text = row.content
                (box.getChildAt(1) as TextView).text =
                    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(row.id))
                val photoBtn = box.getChildAt(2) as TextView
                if (row.photo != null) {
                    photoBtn.visibility = View.VISIBLE
                    photoBtn.setOnClickListener { openPhoto(row) }
                } else {
                    photoBtn.visibility = View.INVISIBLE
                    photoBtn.setOnClickListener(null)
                }
                return box
            }
        }
        scanList = findViewById(R.id.scan_list)
        scanList.adapter = scanListAdapter

        findViewById<View>(R.id.btn_copy_all).setOnClickListener { copyAllCodes() }
        searchInput = findViewById(R.id.search_input)
        searchStatus = findViewById(R.id.search_status)
        btnSearchBack = findViewById(R.id.btn_search_back)
        btnSearchBack.setOnClickListener {
            // Xoa o tim kiem va quay lai danh sach day du
            searchQuery = ""
            searchInput.setText("")
            reloadScanList()
        }
        findViewById<View>(R.id.btn_search).setOnClickListener { runSearch() }
        captureBox = findViewById(R.id.capture_box)
        btnCapture = findViewById(R.id.btn_capture)
        btnCapture.setOnClickListener { onCaptureTap() }
        btnCaptureCancel = findViewById(R.id.btn_capture_cancel)
        btnCaptureCancel.setOnClickListener { cancelCapture() }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { runSearch(); true } else false
        }
        // Xoa het chu trong o thi tu quay ve danh sach day du.
        searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (s.isNullOrBlank() && searchQuery.isNotEmpty()) { searchQuery = ""; reloadScanList() }
            }
        })

        // PHÍM: nhấn đúp mới mở bàn phím (nhấn một lần không làm gì)
        val phimDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                startActivity(Intent(this@CameraActivity, RemoteKeyboardActivity::class.java))
                return true
            }
        })
        findViewById<TextView>(R.id.btn_phim).setOnTouchListener { _, ev ->
            phimDetector.onTouchEvent(ev)
            true
        }
        findViewById<TextView>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, ScanSettingsActivity::class.java))
        }
        btnTorch.setOnClickListener { toggleTorch() }

        requestNotificationPermissionThenCamera()
    }

    /** Android 13+: xin quyen hien thong bao (thong bao dich vu chay nen); tu choi van chay binh thuong. */
    private fun requestNotificationPermissionThenCamera() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_CODE_NOTIF
            )
        } else {
            requestCameraPermissionIfNeeded()
        }
    }

    /** Xin quyen camera (lan dau). Co quyen roi thi onResume() tu bat khung quet. */
    private fun requestCameraPermissionIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.CAMERA), REQUEST_CODE_CAMERA
            )
        } else {
            requestStoragePermissionIfNeeded()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_NOTIF) {
            requestCameraPermissionIfNeeded()
        } else if (requestCode == REQUEST_CODE_CAMERA) {
            startScanner()
            requestStoragePermissionIfNeeded()
        } else if (requestCode == REQUEST_CODE_READ_IMAGES) {
            // Du duoc cap hay khong van thu mo: anh do chinh app chup thi thuong van xem duoc.
            pendingPhotoRow?.photo?.let { viewPhoto(it) }
            pendingPhotoRow = null
        }
    }

    /** Bat dich vu giu ket noi voi may tinh bang ma CO DINH [FIXED_ROOM_CODE]. Goi lai nhieu lan van an toan. */
    private fun startConnectionService() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putBoolean(KEY_SESSION_ACTIVE, true).apply()
        ContextCompat.startForegroundService(this, Intent(this, CameraStreamService::class.java).apply {
            putExtra(CameraStreamService.EXTRA_ROOM_CODE, FIXED_ROOM_CODE)
        })
        // Chi cap nhat 2 truong (KHONG ghi de ca node phong) de khong xoa danh sach may tinh dang cho.
        Com.hau.name.webrtc.RoomDb.instance().reference
            .child("rooms").child(FIXED_ROOM_CODE).updateChildren(
                mapOf("status" to "waiting", "consentGivenAt" to System.currentTimeMillis())
            ).addOnFailureListener { e ->
                Toast.makeText(this, "Không thể ghi trạng thái phòng lên máy chủ: ${e.message}",
                    Toast.LENGTH_LONG).show()
            }
    }

    // ============================== KHUNG QUET ==============================

    private fun startScanner() {
        if (scanning) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) return
        scanning = true
        setFrameState(running = true)
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                if (!scanning) return@addListener // da tat trong luc cho camera
                val provider = future.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                // Anh phan tich 1280x720 (mac dinh chi ~640x480): quan trong vi dang quet o zoom 2x,
                // camera chi cat giua khung nen anh nho se rat it chi tiet.
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(1280, 720),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                            ).build()
                    ).build()
                // Chi do QR + ma vach 1D: nhanh hon va it nhan nham hon do moi dinh dang.
                val scanner = BarcodeScanning.getClient(
                    BarcodeScannerOptions.Builder()
                        .setBarcodeFormats(
                            Barcode.FORMAT_QR_CODE,
                            Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39, Barcode.FORMAT_CODE_93,
                            Barcode.FORMAT_CODABAR, Barcode.FORMAT_ITF,
                            Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8,
                            Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E
                        ).build()
                )
                barcodeScanner = scanner
                // Phan tich khung hinh tren luong NEN rieng, khong chiem luong chinh.
                val executor = Executors.newSingleThreadExecutor()
                scanExecutor = executor
                analysis.setAnalyzer(executor) { imageProxy -> analyzeFrame(imageProxy, scanner) }
                provider.unbindAll()
                // Chi bind ImageCapture khi bat "Chup anh moi khi quet" -> mac dinh chi 2 luong (Preview + Analysis).
                val capture = if (ScanPhotoSettings.isEnabled(this)) {
                    ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setResolutionSelector(
                            ResolutionSelector.Builder()
                                .setResolutionStrategy(
                                    ResolutionStrategy(Size(1280, 720),
                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                                ).build()
                        ).build()
                } else null
                imageCapture = capture
                camera = if (capture == null) {
                    provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } else {
                    try {
                        provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)
                    } catch (e: Exception) {
                        // May khong ho tro 3 luong cung luc: bo chup anh, van quet binh thuong.
                        imageCapture = null
                        provider.unbindAll()
                        provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    }
                }
                applyScanZoom()
            } catch (e: Exception) {
                Toast.makeText(this, "Không mở được camera: ${e.message}", Toast.LENGTH_SHORT).show()
                stopScanner()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Tat camera + ML Kit + go trang thai nghi. An toan khi goi nhieu lan. */
    private fun stopScanner() {
        if (scanning) {
            scanning = false
            if (torchOn) {
                try { camera?.cameraControl?.enableTorch(false) } catch (ignored: Exception) { }
            }
            torchOn = false
            camera = null
            imageCapture = null
            capturing = false
            pendingShot?.sendResult(false)
            pendingShot = null
            pendingContent = null
            freezeView.visibility = View.GONE
            try { cameraProvider?.unbindAll() } catch (ignored: Exception) { }
            try { barcodeScanner?.close() } catch (ignored: Exception) { }
            barcodeScanner = null
            scanExecutor?.shutdown()
            scanExecutor = null
        }
        setFrameState(running = false)
    }

    private fun setFrameState(running: Boolean) {
        previewView.visibility = if (running) View.VISIBLE else View.INVISIBLE
        scanPlaceholder.visibility = if (running) View.GONE else View.VISIBLE
        btnTorch.visibility = if (running) View.VISIBLE else View.GONE
    }

    /** Chay lien tuc tren luong nen - LUON dong imageProxy (ke ca khi loi), neu khong camera se "tac". */
    private fun analyzeFrame(imageProxy: ImageProxy, scanner: BarcodeScanner) {
        try {
            val mediaImage = imageProxy.image
            // Dang chup anh goc (zoom 1x): khong quet o zoom sai. Dang hien khung chup: CHI quet khi bam Chup lan 2.
            if (mediaImage == null || capturing || (captureMode && !captureRequested)) {
                imageProxy.close()
                return
            }
            val forCapture = captureMode && captureRequested
            if (forCapture) captureRequested = false
            val rot = imageProxy.imageInfo.rotationDegrees
            val swap = rot == 90 || rot == 270
            val image = InputImage.fromMediaImage(mediaImage, rot)
            val upW = if (swap) mediaImage.height else mediaImage.width
            val upH = if (swap) mediaImage.width else mediaImage.height
            lastImageW = upW
            lastImageH = upH
            if (forCapture) {
                // Bam Chup lan 2: doc CHU trong khung (khong phai ma vach)
                textRecognizer.process(image)
                    .addOnSuccessListener { text -> onCaptureText(text) }
                    .addOnFailureListener { toast("Chưa đọc được chữ, bấm Chụp lại") }
                    .addOnCompleteListener { imageProxy.close() }
                return
            }
            scanner.process(image)
                .addOnSuccessListener { barcodes -> handleBarcodes(barcodes) }
                .addOnFailureListener { /* bo qua 1 khung loi */ }
                .addOnCompleteListener { imageProxy.close() }
        } catch (e: Exception) {
            try { imageProxy.close() } catch (ignored: Exception) { }
        }
    }

    // ============================== NUT CHUP MA ==============================

    /** Lần 1: hiện khung giữa màn hình quét. Lần 2: lấy mã nằm trong khung và dán vào ô dán mã. */
    private fun onCaptureTap() {
        if (!captureMode) {
            captureMode = true
            captureBox.visibility = View.VISIBLE
            btnCaptureCancel.visibility = View.VISIBLE
            btnCapture.setBackgroundResource(R.drawable.bg_capture_active)   // nut Chup do khi dang chup
            toast("Đưa mã vào khung rồi bấm Chụp lần nữa")
            return
        }
        captureRequested = true   // khung tiếp theo sẽ được quét, xem trong analyzeFrame
    }

    /** Nut Chup an/hien theo Cai dat. Khi an thi huy luon che do chup dang mo. */
    private fun applyCaptureButtonVisibility() {
        val show = CaptureButtonSettings.isVisible(this)
        btnCapture.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) cancelCapture()
    }

    private fun cancelCapture() {
        captureMode = false
        captureRequested = false
        captureBox.visibility = View.GONE
        btnCaptureCancel.visibility = View.GONE
        btnCapture.setBackgroundResource(R.drawable.bg_scan_pill)   // tra lai nut Chup binh thuong
    }

    /** Chay tren luong chinh, sau khi doc chu cua dung 1 khung duoc yeu cau. */
    private fun onCaptureText(text: Text) {
        val code = findCodeInCaptureBox(text)
        if (code == null) {
            toast("Chưa thấy mã trong khung, bấm Chụp lại")
            return
        }
        searchInput.setText(code)
        searchInput.setSelection(code.length)
        cancelCapture()
        scanFeedback.onKeyPress()   // rung + bíp nhẹ 1 cái khi chụp xong (theo mức Cài đặt quét)
        toast("Đã dán mã: $code")
    }

    /** Khung chup doi sang toa do anh ML Kit (kieu FILL_CENTER cua PreviewView). null neu chua san sang. */
    private fun captureRectInImage(): RectF? {
        val vw = previewView.width.toFloat()
        val vh = previewView.height.toFloat()
        if (lastImageW <= 0 || lastImageH <= 0 || vw <= 0f || vh <= 0f) return null
        val scale = maxOf(vw / lastImageW, vh / lastImageH)
        val offX = (vw - lastImageW * scale) / 2f
        val offY = (vh - lastImageH * scale) / 2f
        return RectF(
            (captureBox.left - offX) / scale,
            (captureBox.top - offY) / scale,
            (captureBox.right - offX) / scale,
            (captureBox.bottom - offY) / scale
        )
    }

    /**
     * Lay ma don trong khung: cac tu (word) nam trong khung, tu nao giong ma don (chu in hoa + so,
     * co ca chu lan so, do dai 6-20) thi dung. Vi du "ĐƠN HÀNG GRQ33P9T" -> GRQ33P9T.
     */
    private fun findCodeInCaptureBox(text: Text): String? {
        val rect = captureRectInImage() ?: return null
        val words = mutableListOf<String>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                for (el in line.elements) {
                    val bb = el.boundingBox ?: continue
                    if (rect.contains(bb.exactCenterX(), bb.exactCenterY())) words.add(el.text)
                }
            }
        }
        val codes = words.map { it.trim().uppercase() }.filter { isOrderCode(it) }
        // Uu tien ma co chu so (VD GRQ33P9T); neu khong co thi lay ma toan chu (VD GRQPCAHH, GRQCCWHM)
        return codes.firstOrNull { c -> c.any { it.isDigit() } } ?: codes.firstOrNull()
    }

    /** Mã đơn: 6-20 ký tự in hoa hoặc số (có ít nhất 1 chữ), có thể kèm đuôi _1, _2... */
    private val orderCodeRegex = Regex("^[A-Z0-9]{6,20}([_-][0-9]{1,3})?$")

    private fun isOrderCode(s: String): Boolean {
        if (!orderCodeRegex.matches(s)) return false
        val base = s.substringBefore('_').substringBefore('-')
        return base.any { it in 'A'..'Z' }
    }

    /** Uu tien rawValue, roi displayValue, cuoi cung giai ma rawBytes (UTF-8, loi thi ISO-8859-1). */
    private fun extractBarcodeText(barcode: Barcode): String? {
        val raw = barcode.rawValue
        if (!raw.isNullOrEmpty()) return raw
        val shown = barcode.displayValue
        if (!shown.isNullOrEmpty()) return shown
        val bytes = barcode.rawBytes ?: return null
        if (bytes.isEmpty()) return null
        return try {
            val utf8 = String(bytes, Charsets.UTF_8)
            if (utf8.contains('\uFFFD')) String(bytes, Charsets.ISO_8859_1) else utf8
        } catch (e: Exception) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    /** ML Kit tra ket qua tren luong chinh. Khung nao cung duoc xu ly; chi CUNG 1 ma moi phai cho nghi ngan. */
    private fun handleBarcodes(barcodes: List<Barcode>) {
        // Dang chup ma (khung do hien): chi nhan dien, KHONG gui ma sang may tinh
        if (!scanning || capturing || captureMode) return
        val content = barcodes.asSequence().mapNotNull { extractBarcodeText(it) }.firstOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        if (content == lastSeenContent && now - lastSeenAt < SAME_CODE_COOLDOWN_MS) return
        lastSeenContent = content
        lastSeenAt = now
        try {
            onScanned(content)
        } catch (e: Exception) {
            // Khong de loi 1 ma lam sap man hinh.
        }
    }

    /** Xu ly 1 ma quet duoc. */
    private fun onScanned(content: String) {
        // 1) Bo loc ky tu dac biet (Cai dat -> Bo loc ky tu dac biet)
        val blockedChar = ScanFilterSettings.findBlockedChar(this, content)
        if (blockedChar != null) {
            if (content != lastBlockedContent) {
                lastBlockedContent = content
                toast("Mã có ký tự đặc biệt \"$blockedChar\" nên không xuất. Quét mã khác để tiếp tục.")
            }
            return
        }
        lastBlockedContent = null

        // Tu day ma duoc coi la quet thanh cong -> rung/bip NGAY, khong can biet co gui duoc sang may tinh hay khong.
        // (Ma bi bo loc ky tu dac biet chan o tren, hoac vuot gioi han quet lap o duoi, thi KHONG rung/bip.)

        // 2) Chua ket noi may tinh thi khong gui ma
        if (!connected) {
            scanFeedback.onScanSuccess()
            val now = SystemClock.elapsedRealtime()
            if (now - lastNotConnectedToastAt >= NOT_CONNECTED_TOAST_GAP_MS) {
                lastNotConnectedToastAt = now
                toast("Chưa kết nối máy tính - chưa xuất mã.")
            }
            return
        }

        // 3) Gioi han quet trung lap: cung 1 ma xuat toi da N lan LIEN TIEP (quet ma KHAC thi dem lai).
        //    Khi bat chup anh moi ma can doc 2 lan (1 lan xuat), nen so lan DOC toi da = N x 2.
        val photoMode = ScanPhotoSettings.isEnabled(this)
        val isSameAsLast = content == lastScanned
        val duplicateLimit = ScanHistoryStore.getDuplicateLimit(this)
        val readLimit = if (photoMode) duplicateLimit * 2 else duplicateLimit
        if (isSameAsLast && duplicateStreak >= readLimit) {
            if (!duplicateToastShown) {
                toast("Đã đạt giới hạn quét lặp ($duplicateLimit lần) cho mã này. Quét mã khác để tiếp tục.")
                duplicateToastShown = true
            }
            return
        }

        // 3b) Che do chup anh: doc lan 1 -> chi chup anh + nho ma (chua xuat); doc lan 2 GIONG ma -> xuat.
        var confirmedShot: Shot? = null
        if (photoMode) {
            if (pendingContent != content) {
                // Lan 1 (hoac ma khac lan 1 truoc do): bo anh/ma cho cu, chup anh moi, chua xuat.
                pendingShot?.sendResult(false)
                duplicateStreak = if (isSameAsLast) duplicateStreak + 1 else 1
                lastScanned = content
                duplicateToastShown = false
                pendingContent = content
                pendingShot = capturePhotoHidden(content)
                return
            }
            // Lan 2 giong lan 1: dung anh da chup o lan 1 (khong chup them).
            confirmedShot = pendingShot
            pendingContent = null
            pendingShot = null
        } else {
            pendingShot?.sendResult(false)
            pendingContent = null
            pendingShot = null
        }

        scanFeedback.onScanSuccess()
        val previousScanned = lastScanned
        val previousStreak = duplicateStreak
        duplicateStreak = if (isSameAsLast) duplicateStreak + 1 else 1
        lastScanned = content
        duplicateToastShown = false

        // 4) Gui sang may tinh ngay (kem Enter); thanh cong thi hien ma len o va luu lich su
        val shot = if (photoMode) confirmedShot else capturePhotoHidden(content)
        scanOutput.send(content) { ok ->
            if (ok) {
                scanOutput.show(content)
                val rowId = addToScanList(content)
                ScanHistoryStore.addEntry(this, content)
                shot?.sendResult(true, rowId)
            } else {
                shot?.sendResult(false)
                // Gui that bai thi KHONG tinh vao gioi han quet lap, de quet lai duoc ngay.
                if (lastScanned == content) {
                    lastScanned = previousScanned
                    duplicateStreak = previousStreak
                }
                toast("Chưa gửi được sang máy tính - hãy quét lại.")
            }
        }
    }

    /** Them ma moi len DAU danh sach (va luu file de khong mat khi thoat app, giu den 0h ngay mai). Tra ve id muc. */
    private fun addToScanList(content: String): Long {
        val row = ScanDayListStore.Row(System.currentTimeMillis(), content, null)
        ScanDayListStore.add(this, row)
        // Quet ma moi: o "Dan ma va tim" tu xoa het chu, danh sach quay ve day du (ma moi nam tren cung).
        if (searchQuery.isNotEmpty() || !searchInput.text.isNullOrEmpty()) {
            searchQuery = ""
            searchInput.setText("")
            reloadScanList()
            return row.id
        }
        scanListAdapter.insert(row, 0)
        scanList.setSelection(0)
        return row.id
    }

    /** Nap lai danh sach cua HOM NAY tu file (muc cua ngay truoc da bi bo). */
    private fun reloadScanList() {
        val rows = ScanDayListStore.load(this).filter { searchQuery.isEmpty() || matchesSearch(it) }
        scanListAdapter.setNotifyOnChange(false)
        scanListAdapter.clear()
        scanListAdapter.addAll(rows)
        scanListAdapter.notifyDataSetChanged()
        scanListAdapter.setNotifyOnChange(true)
        scanList.setSelection(0)
        updateSearchStatus()
    }

    /** Copy toan bo ma trong danh sach hom nay (moi nhat truoc nhu danh sach tren man hinh, moi ma 1 dong) vao clipboard. */
    private fun copyAllCodes() {
        val rows = ScanDayListStore.load(this)
        if (rows.isEmpty()) {
            toast("Chưa có mã nào để copy.")
            return
        }
        val text = rows.joinToString("\n") { it.content }
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("ma", text))
        toast("Đã copy ${rows.size} mã.")
    }

    private fun matchesSearch(row: ScanDayListStore.Row): Boolean =
        row.content.contains(searchQuery, ignoreCase = true)

    /** Bam "Tim": loc danh sach hom nay theo ma da dan. O trong = hien lai tat ca. */
    private fun runSearch() {
        searchQuery = searchInput.text?.toString()?.trim().orEmpty()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
        reloadScanList()
    }

    private fun updateSearchStatus() {
        btnSearchBack.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
        if (searchQuery.isEmpty()) {
            searchStatus.visibility = View.GONE
        } else {
            searchStatus.visibility = View.VISIBLE
            searchStatus.text = if (scanListAdapter.count == 0) "Không có mã" else "Tìm thấy ${scanListAdapter.count} dòng"
        }
    }

    /** Qua 0h thi tu lam moi danh sach (xoa muc cua ngay hom truoc) ngay ca khi app dang mo. */
    private val midnightRunnable = object : Runnable {
        override fun run() {
            reloadScanList()
            scheduleMidnightReload()
        }
    }

    private fun scheduleMidnightReload() {
        mainHandler.removeCallbacks(midnightRunnable)
        val delay = ScanDayListStore.startOfTomorrow() - System.currentTimeMillis() + 500L
        mainHandler.postDelayed(midnightRunnable, delay.coerceAtLeast(1000L))
    }

    private fun updateRowPhoto(id: Long, photo: String) {
        for (i in 0 until scanListAdapter.count) {
            val r = scanListAdapter.getItem(i) ?: continue
            if (r.id == id) {
                scanListAdapter.remove(r)
                scanListAdapter.insert(r.copy(photo = photo), i)
                break
            }
        }
    }

    /** Bam "Anh": xin quyen doc anh (lan dau) roi mo anh cua ma do trong thu vien. */
    private fun openPhoto(row: ScanDayListStore.Row) {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_ASKED_READ_IMAGES, false)
        ) {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean(KEY_ASKED_READ_IMAGES, true).apply()
            pendingPhotoRow = row
            ActivityCompat.requestPermissions(this, arrayOf(perm), REQUEST_CODE_READ_IMAGES)
            return
        }
        row.photo?.let { viewPhoto(it) }
    }

    private fun viewPhoto(uriString: String) {
        val uri = android.net.Uri.parse(uriString)
        try {
            contentResolver.openInputStream(uri)?.close()
        } catch (e: Exception) {
            toast("Không tìm thấy ảnh (có thể đã bị xoá hoặc chưa được cấp quyền xem ảnh).")
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            toast("Không mở được ảnh.")
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ============================== CHUP ANH KHI QUET ==============================

    /** Chi Android 9 tro xuong moi can xin quyen ghi bo nho de luu anh. */
    private fun requestStoragePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && ScanPhotoSettings.isEnabled(this) &&
            !ScanPhotoSaver.hasStoragePermission(this)
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_CODE_STORAGE
            )
        }
    }

    private fun applyScanZoom() {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value
        val want = ScanPhotoSettings.getZoom(this)
        val z = if (zs != null) want.coerceIn(zs.minZoomRatio, zs.maxZoomRatio) else want
        try { cam.cameraControl.setZoomRatio(z) } catch (ignored: Exception) { }
    }

    /** 1 lan chup: chi luu anh khi CA anh da chup xong VA ma da gui thanh cong. */
    private inner class Shot(val code: String) {
        private var sendOk: Boolean? = null
        private var bmp: Bitmap? = null
        private var captured = false

        private var rowId = 0L

        @Synchronized fun sendResult(ok: Boolean, id: Long = 0L) { sendOk = ok; rowId = id; tryFinish() }
        @Synchronized fun photoReady(b: Bitmap?) { bmp = b; captured = true; tryFinish() }

        private fun tryFinish() {
            if (!captured || sendOk == null) return
            val b = bmp ?: return
            bmp = null
            val id = rowId
            if (sendOk == true && !photoExecutor.isShutdown) {
                photoExecutor.execute {
                    val uri = ScanPhotoSaver.save(applicationContext, b, code)
                    b.recycle()
                    if (uri != null && id != 0L) {
                        ScanDayListStore.setPhoto(applicationContext, id, uri)
                        mainHandler.post { updateRowPhoto(id, uri) }
                    }
                }
            } else b.recycle()
        }
    }

    /**
     * Chup anh GOC (zoom 1x) ma khong lo ra man hinh: dong bang khung preview dang phong to bang
     * 1 anh tinh phu len, dua zoom ve 1x -> chup -> zoom lai -> go anh tinh. Bat dau NGAY khi ma
     * hop le (khong cho may tinh xac nhan) de rut ngan do tre; anh chi duoc luu neu gui thanh cong.
     */
    private fun capturePhotoHidden(content: String): Shot? {
        if (!ScanPhotoSettings.isEnabled(this) || capturing || !scanning) return null
        val capture = imageCapture ?: return null
        val cam = camera ?: return null
        if (!ScanPhotoSaver.hasStoragePermission(this)) return null
        capturing = true
        val shot = Shot(content)

        // Dong bang man hinh (neu lay duoc anh preview).
        try {
            previewView.bitmap?.let {
                freezeView.setImageBitmap(it)
                freezeView.visibility = View.VISIBLE
            }
        } catch (ignored: Exception) { }

        val fire = Runnable {
            if (!scanning) { shot.photoReady(null); finishCapture(); return@Runnable }
            capture.takePicture(photoExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    var bmp: Bitmap? = null
                    try {
                        val buf = image.planes[0].buffer
                        val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                        val rot = image.imageInfo.rotationDegrees
                        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        bmp = if (raw != null && rot != 0) {
                            val m = Matrix().apply { postRotate(rot.toFloat()) }
                            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                                .also { if (it !== raw) raw.recycle() }
                        } else raw
                    } catch (ignored: Exception) {
                    } finally {
                        image.close()
                    }
                    // Tra zoom ngay khi chup xong; viec giai ma/luu anh khong chan gi.
                    mainHandler.post { restoreZoomThenUnfreeze() }
                    shot.photoReady(bmp)
                }

                override fun onError(exception: ImageCaptureException) {
                    mainHandler.post { restoreZoomThenUnfreeze() }
                    shot.photoReady(null)
                }
            })
        }

        // Cho lenh zoom ve 1x hoan tat, them ~2-3 khung hinh de cam bien ra anh goc roi chup.
        try {
            cam.cameraControl.setZoomRatio(1f).addListener(
                { mainHandler.postDelayed(fire, SETTLE_MS) },
                ContextCompat.getMainExecutor(this)
            )
        } catch (e: Exception) {
            mainHandler.postDelayed(fire, SETTLE_MS)
        }
        return shot
    }

    private fun restoreZoomThenUnfreeze() {
        applyScanZoom()
        // Cho vai khung hinh phong to hien len roi moi go anh tinh -> khong thay nhap nhay.
        mainHandler.postDelayed({ finishCapture() }, 150L)
    }

    private fun finishCapture() {
        freezeView.visibility = View.GONE
        freezeView.setImageDrawable(null)
        capturing = false
    }

    private fun toggleTorch() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) {
            toast("Thiết bị không có đèn flash.")
            return
        }
        torchOn = !torchOn
        cam.cameraControl.enableTorch(torchOn)
        btnTorch.text = if (torchOn) "💡" else "🔦"
        btnTorch.setTextColor(if (torchOn) Color.YELLOW else Color.WHITE)
    }

    /** Chạm vào thanh đèn: hiện hộp chẩn đoán, chỉ rõ bước đang kẹt. */
    private fun showDiagnostics() {
        val text = CameraStreamService.instance?.diagnosticsText()
            ?: "Dịch vụ kết nối chưa chạy. Hãy mở lại app và kiểm tra thông báo 'Đang chạy nền'."
        android.app.AlertDialog.Builder(this)
            .setTitle("Chẩn đoán kết nối")
            .setMessage(text)
            .setPositiveButton("Đóng", null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // Mo app = bat camera; roi app (thoat, mo man khac) = tat camera.
    override fun onResume() {
        super.onResume()
        scanFeedback.reload() // doi am luong o Cai dat co hieu luc ngay
        applyCaptureButtonVisibility()
        reloadScanList()
        scheduleMidnightReload()
        startScanner()
    }

    override fun onPause() {
        mainHandler.removeCallbacks(midnightRunnable)
        stopScanner()
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        // Dich vu co the vua duoc dung lai luc roi app -> coi nhu chua ket noi cho toi khi dich vu bao lai.
        connected = false
        scanOutput.setConnected(false)
        ledStrip.setConnected(false)
        startConnectionService()
        mainHandler.post(registerStatusListenerRunnable)
    }

    override fun onStop() {
        super.onStop()
        mainHandler.removeCallbacks(registerStatusListenerRunnable)
        CameraStreamService.instance?.removeConnectionStatusListener(connectionStatusListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopScanner()
        photoExecutor.shutdown()
        scanOutput.release()
        scanFeedback.release()
    }

    /** Bam Back = THOAT HAN app + NGAT KET NOI (dung dong bo, truoc khi finishAffinity). */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val service = CameraStreamService.instance
        if (service != null) {
            service.stopSharingNow()
        } else {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putBoolean(KEY_SESSION_ACTIVE, false).apply()
            startService(Intent(this, CameraStreamService::class.java).apply {
                action = CameraStreamService.ACTION_STOP_SHARING
            })
        }
        finishAffinity()
    }

    companion object {
        private const val REQUEST_CODE_NOTIF = 2001
        private const val REQUEST_CODE_CAMERA = 2002
        private const val REQUEST_CODE_STORAGE = 2003
        private const val REQUEST_CODE_READ_IMAGES = 2004
        private const val KEY_ASKED_READ_IMAGES = "asked_read_images"
        /** Cho cam bien ra khung goc sau khi ve zoom 1x (~2-3 khung hinh). */
        private const val SETTLE_MS = 80L
        /** Cung 1 ma duoc xu ly lai sau ngan nay (ma KHAC thi xu ly ngay). */
        private const val SAME_CODE_COOLDOWN_MS = 800L
        private const val NOT_CONNECTED_TOAST_GAP_MS = 2000L
        /** Ma ghep noi CO DINH, dung chung voi app may tinh. */
        const val FIXED_ROOM_CODE = "TranThanhTung"
        const val PREFS_NAME = "may_quet"
        /** true khi app dang chay that - BootReceiver dung de tu bat lai dich vu sau khi khoi dong may. */
        const val KEY_SESSION_ACTIVE = "session_active"
    }
}
