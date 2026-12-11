package com.example.gamesubreader

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var tessApi: TessBaseAPI? = null
    private var tessReady = false

    private var femaleVoice: Voice? = null
    private var maleVoice: Voice? = null
    private var lastSpokenText = ""
    private var lastScanTime = 0L
    private var currentSpeechRate = 1.2f

    private lateinit var btnSettings: Button
    private lateinit var panelSettings: LinearLayout
    private lateinit var etFemaleNames: EditText
    private lateinit var etMaleNames: EditText
    private lateinit var cbSkipName: CheckBox
    private lateinit var cbAutoRotate: CheckBox
    private lateinit var tvSpeedLabel: TextView
    private lateinit var sbSpeechRate: SeekBar
    private lateinit var tvLastSpoken: TextView

    private val ocrExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnSettings = findViewById(R.id.btnSettings)
        panelSettings = findViewById(R.id.panelSettings)
        etFemaleNames = findViewById(R.id.etFemaleNames)
        etMaleNames = findViewById(R.id.etMaleNames)
        cbSkipName = findViewById(R.id.cbSkipName)
        cbAutoRotate = findViewById(R.id.cbAutoRotate)
        tvSpeedLabel = findViewById(R.id.tvSpeedLabel)
        sbSpeechRate = findViewById(R.id.sbSpeechRate)
        tvLastSpoken = findViewById(R.id.tvLastSpoken)

        val prefs = getSharedPreferences("SubReaderPrefs", Context.MODE_PRIVATE)
        etFemaleNames.setText(prefs.getString("female_names", ""))
        etMaleNames.setText(prefs.getString("male_names", ""))
        cbSkipName.isChecked = prefs.getBoolean("skip_name", true)

        val autoRotateEnabled = prefs.getBoolean("auto_rotate", true)
        cbAutoRotate.isChecked = autoRotateEnabled
        applyOrientationSetting(autoRotateEnabled)

        val savedProgress = prefs.getInt("speed_progress", 7)
        sbSpeechRate.progress = savedProgress
        currentSpeechRate = 0.5f + (savedProgress * 0.1f)
        tvSpeedLabel.text = String.format(Locale.US, "Скорость: %.1fx", currentSpeechRate)

        btnSettings.setOnClickListener {
            panelSettings.visibility = if (panelSettings.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        cbAutoRotate.setOnCheckedChangeListener { _, isChecked ->
            applyOrientationSetting(isChecked)
        }

        sbSpeechRate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                currentSpeechRate = 0.5f + (progress * 0.1f)
                tvSpeedLabel.text = String.format(Locale.US, "Скорость: %.1fx", currentSpeechRate)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (ttsReady) {
                    tts?.setSpeechRate(currentSpeechRate)
                    val sample = String.format(Locale.forLanguageTag("ru"), "Скорость %.1f", currentSpeechRate)
                    tts?.speak(sample, TextToSpeech.QUEUE_FLUSH, null, "speed_test")
                }
            }
        })

        tts = TextToSpeech(this, this)
        initRussianTesseract()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 101)
        }
    }

    private fun applyOrientationSetting(autoRotate: Boolean) {
        requestedOrientation = if (autoRotate) {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    private fun initRussianTesseract() {
        ocrExecutor.execute {
            try {
                val tessDir = File(filesDir, "tessdata")
                if (!tessDir.exists()) tessDir.mkdirs()
                val rusFile = File(tessDir, "rus.traineddata")

                if (!rusFile.exists() || rusFile.length() < 1000000L) {
                    runOnUiThread { tvLastSpoken.text = "Загрузка русского словаря (1 раз)..." }
                    val urlStr = "https://" + "raw." + "githubusercontent.com" + "/tesseract-ocr/tessdata_fast/main/rus.traineddata"
                    URL(urlStr).openStream().use { input ->
                        FileOutputStream(rusFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                }

                val api = TessBaseAPI()
                if (api.init(filesDir.absolutePath, "rus")) {
                    api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
                    tessApi = api
                    tessReady = true
                    runOnUiThread { tvLastSpoken.text = "Готово! Наведите рамку на субтитры" }
                } else {
                    runOnUiThread { tvLastSpoken.text = "Ошибка запуска русского OCR" }
                }
            } catch (e: Exception) {
                runOnUiThread { tvLastSpoken.text = "Ошибка словаря: ${e.message}" }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        }
    }

    override fun onPause() {
        super.onPause()
        getSharedPreferences("SubReaderPrefs", Context.MODE_PRIVATE).edit()
            .putString("female_names", etFemaleNames.text.toString())
            .putString("male_names", etMaleNames.text.toString())
            .putBoolean("skip_name", cbSkipName.isChecked)
            .putBoolean("auto_rotate", cbAutoRotate.isChecked)
            .putInt("speed_progress", sbSpeechRate.progress)
            .apply()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.language = Locale("ru", "RU")
            tts?.setSpeechRate(currentSpeechRate)
            try {
                val ruVoices = tts?.voices?.filter { it.locale.language == "ru" } ?: emptyList()
                femaleVoice = ruVoices.firstOrNull { it.name.contains("f", ignoreCase = true) || it.name.contains("irina", ignoreCase = true) }
                maleVoice = ruVoices.firstOrNull { it.name.contains("m", ignoreCase = true) || it.name.contains("pavel", ignoreCase = true) || it != femaleVoice }
            } catch (_: Exception) {}
        }
    }

    // Чистая конвертация кадра YUV в Bitmap без искажений строк
    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        if (image.format != ImageFormat.YUV_420_888) return null
        val yBuffer = image.planes[0].buffer
        val uBuffer = image.planes[1].buffer
        val vBuffer = image.planes[2].buffer

        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 90, out)
        val imageBytes = out.toByteArray()
        return BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
    }

    // Повышение контраста (делаем буквы чёткими, а тёмный экран/закрытую камеру — абсолютно чёрными)
    private fun enhanceContrast(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        var brightPixels = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val lum = (r * 30 + g * 59 + b * 11) / 100
            // Отсекаем всё тёмное (ниже 140 из 255) — оставляем только яркие буквы субтитров
            if (lum > 140) {
                pixels[i] = Color.BLACK // Чёрные буквы
                brightPixels++
            } else {
                pixels[i] = Color.WHITE // На белом листе (идеально для Tesseract!)
            }
}
// Если ярких букв нет (камера закрыта или экран чёрный), возвращаем пустой белый кадр
val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
if (brightPixels < 30 || brightPixels > (w * h * 0.6)) {
result.eraseColor(Color.WHITE)
} else {
result.setPixels(pixels, 0, w, 0, 0, w, h)
}
return result
}
private fun startCamera() {
val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
cameraProviderFuture.addListener({
val cameraProvider = cameraProviderFuture.get()
val preview = Preview.Builder().build().also {
val viewFinder = findViewById<PreviewView>(R.id.viewFinder)
it.setSurfaceProvider(viewFinder.surfaceProvider)
}
val imageAnalyzer = ImageAnalysis.Builder()
.setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
.build()
imageAnalyzer.setAnalyzer(ocrExecutor) { imageProxy ->
val now = System.currentTimeMillis()
if (tessReady && now - lastScanTime > 900) {
try {
val rawBitmap = imageProxyToBitmap(imageProxy)
if (rawBitmap != null) {
val matrix = Matrix().apply { postRotate(imageProxy.imageInfo.rotationDegrees.toFloat()) }
val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
val cropY = (rotated.height * 0.36).toInt()
val cropH = (rotated.height * 0.28).toInt().coerceAtLeast(10)
val cropped = Bitmap.createBitmap(rotated, 0, cropY, rotated.width, cropH)
val cleanBitmap = enhanceContrast(cropped)
tessApi?.setImage(cleanBitmap)
val raw = tessApi?.utF8Text ?: ""
val cleanText = raw.replace(Regex("[^а-яА-ЯёЁ0-9\\s.,!?:-]"), " ")
.replace(Regex("\\s+"), " ")
.trim()
// Фильтр от «галлюцинаций»: должно быть минимум 2 нормальных русских слова (от 3 букв)
val realWords = cleanText.split(" ").filter { it.length >= 3 && it.any { ch -> ch in 'а'..'я' || ch in 'А'..'Я' || ch == 'ё' || ch == 'Ё' } }
if (realWords.size >= 2 && !isSimilar(cleanText, lastSpokenText)) {
lastSpokenText = cleanText
runOnUiThread { processAndSpeak(cleanText) }
}
}
} catch (_: Exception) {
} finally {
lastScanTime = System.currentTimeMillis()
imageProxy.close()
}
} else {
imageProxy.close()
}
}
cameraProvider.unbindAll()
cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalyzer)
}, ContextCompat.getMainExecutor(this))
}
private fun isSimilar(a: String, b: String): Boolean {
if (b.isEmpty()) return false
if (a == b) return true
val wordsA = a.lowercase().split(" ").filter { it.length > 2 }.toSet()
val wordsB = b.lowercase().split(" ").filter { it.length > 2 }.toSet()
if (wordsA.isEmpty() || wordsB.isEmpty()) return false
val common = wordsA.intersect(wordsB).size
return common.toFloat() / maxOf(wordsA.size, wordsB.size) >= 0.65f
}
private fun processAndSpeak(rawText: String) {
var textToRead = rawText
var isFemale = true
val femaleList = etFemaleNames.text.toString().split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
val maleList = etMaleNames.text.toString().split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
val colonIndex = rawText.indexOf(":")
if (colonIndex in 1..25) {
val speaker = rawText.substring(0, colonIndex).trim().lowercase()
when {
maleList.any { speaker.contains(it) } -> isFemale = false
femaleList.any { speaker.contains(it) } -> isFemale = true
}
if (cbSkipName.isChecked) {
textToRead = rawText.substring(colonIndex + 1).trim()
}
}
if (ttsReady && textToRead.length >= 3) {
if (isFemale) {
if (femaleVoice != null) tts?.voice = femaleVoice
tts?.setPitch(1.05f)
} else {
if (maleVoice != null && maleVoice != femaleVoice) {
tts?.voice = maleVoice
tts?.setPitch(1.0f)
} else {
tts?.setPitch(0.75f)
}
}
tts?.setSpeechRate(currentSpeechRate)
tts?.speak(textToRead, TextToSpeech.QUEUE_ADD, null, System.currentTimeMillis().toString())
}
tvLastSpoken.text = "Вижу: $textToRead"
}
override fun onDestroy() {
tts?.stop()
tts?.shutdown()
tessApi?.recycle()
super.onDestroy()
}
}
