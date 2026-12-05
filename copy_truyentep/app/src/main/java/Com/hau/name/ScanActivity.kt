package Com.hau.name

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

/**
 * Màn hình quét mã: camera quét QR/mã vạch, hiện mã vừa quét (chỉ đọc),
 * danh sách mã đã quét trong phiên, và gửi từng mã sang máy tính kèm Enter.
 * Trạng thái kết nối: Đã / Đang / Chưa kết nối.
 */
class ScanActivity : AppCompatActivity() {

    private lateinit var preview: PreviewView
    private lateinit var textStatus: TextView
    private lateinit var textOutput: TextView
    private lateinit var listAdapter: ArrayAdapter<String>

    private val listItems = ArrayList<String>()
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val sendExecutor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var lastCode: String? = null
    private var lastAt = 0L

    private val statusListener = object : CameraStreamService.ConnectionStatusListener {
        override fun onConnectionStatusChanged(connectedCount: Int, totalViewers: Int) {
            runOnUiThread { renderStatus(connectedCount, totalViewers) }
        }
    }

    /** Service có thể chưa khởi tạo xong ngay sau khi mở màn hình - thử lại cho tới khi có. */
    private val registerRunnable = object : Runnable {
        override fun run() {
            val service = CameraStreamService.instance
            if (service != null) service.addConnectionStatusListener(statusListener)
            else main.postDelayed(this, 300L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scan)
        preview = findViewById(R.id.preview)
        textStatus = findViewById(R.id.text_status)
        textOutput = findViewById(R.id.text_output)
        val list = findViewById<ListView>(R.id.scan_list)
        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, listItems)
        list.adapter = listAdapter
        renderStatus(0, 0)
        startCamera()
    }

    override fun onStart() {
        super.onStart()
        main.post(registerRunnable)
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacks(registerRunnable)
        CameraStreamService.instance?.removeConnectionStatusListener(statusListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
        sendExecutor.shutdown()
    }

    private fun renderStatus(connectedCount: Int, totalViewers: Int) {
        textStatus.text = when {
            connectedCount > 0 -> "Đã kết nối ($connectedCount máy)"
            totalViewers > 0 -> "Đang kết nối..."
            else -> "Chưa kết nối"
        }
    }

    @OptIn(ExperimentalGetImage::class)
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val previewUse = Preview.Builder().build().also {
                it.setSurfaceProvider(preview.surfaceProvider)
            }
            val options = BarcodeScannerOptions.Builder()
                .setBarcodeFormats(
                    Barcode.FORMAT_QR_CODE,
                    Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39, Barcode.FORMAT_CODE_93,
                    Barcode.FORMAT_CODABAR, Barcode.FORMAT_ITF,
                    Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8,
                    Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E
                )
                .build()
            val scanner = BarcodeScanning.getClient(options)
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor) { proxy ->
                val media = proxy.image
                if (media == null) {
                    proxy.close()
                    return@setAnalyzer
                }
                val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                scanner.process(image)
                    .addOnSuccessListener { codes ->
                        codes.firstOrNull()?.rawValue?.let { onScanned(it) }
                    }
                    .addOnCompleteListener { proxy.close() }
            }
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUse, analysis)
        }, ContextCompat.getMainExecutor(this))
    }

    /** Mỗi mã quét được: hiện lên ô chỉ đọc, thêm vào danh sách, gửi sang máy tính kèm Enter. */
    private fun onScanned(content: String) {
        val now = System.currentTimeMillis()
        if (content == lastCode && now - lastAt < 1500L) return
        lastCode = content
        lastAt = now
        main.post {
            textOutput.text = content
            listItems.add(0, content)
            listAdapter.notifyDataSetChanged()
        }
        sendExecutor.execute {
            val sent = try {
                CameraStreamService.instance?.sendTextEditToAllViewers(0, content + "\n") ?: 0
            } catch (e: Exception) {
                0
            }
            if (sent == 0) {
                main.post {
                    Toast.makeText(this, "Chưa gửi được sang máy tính - hãy quét lại.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
