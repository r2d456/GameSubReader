package com.example.gamesubreader

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.widget.CheckBox
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var femaleVoice: Voice? = null
    private var maleVoice: Voice? = null
    private var lastSpokenText = ""
    private var pendingText = ""
    private var lastScanTime = 0L
    private var currentSpeechRate = 1.2f

    private lateinit var etFemaleNames: EditText
    private lateinit var etMaleNames: EditText
    private lateinit var cbSkipName: CheckBox
    private lateinit var tvSpeedLabel: TextView
    private lateinit var sbSpeechRate: SeekBar
    private lateinit var tvLastSpoken: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etFemaleNames = findViewById(R.id.etFemaleNames)
        etMaleNames = findViewById(R.id.etMaleNames)
        cbSkipName = findViewById(R.id.cbSkipName)
        tvSpeedLabel = findViewById(R.id.tvSpeedLabel)
        sbSpeechRate = findViewById(R.id.sbSpeechRate)
        tvLastSpoken = findViewById(R.id.tvLastSpoken)

        val prefs = getSharedPreferences("SubReaderPrefs", Context.MODE_PRIVATE)
        etFemaleNames.setText(prefs.getString("female_names", ""))
        etMaleNames.setText(prefs.getString("male_names", ""))
        cbSkipName.isChecked = prefs.getBoolean("skip_name", true)
        val savedProgress = prefs.getInt("speed_progress", 7)
        sbSpeechRate.progress = savedProgress
        currentSpeechRate = 0.5f + (savedProgress * 0.1f)
        tvSpeedLabel.text = String.format(Locale.US, "Скорость: %.1fx", currentSpeechRate)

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

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 101)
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

    @OptIn(ExperimentalGetImage::class)
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(findViewById<PreviewView>(R.id.viewFinder).surfaceProvider)
            }

            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            imageAnalyzer.setAnalyzer(Executors.newSingleThreadExecutor()) { imageProxy ->
                val now = System.currentTimeMillis()
                if (now - lastScanTime > 600) {
                    val mediaImage = imageProxy.image
                    if (mediaImage != null) {
                        // Обрезаем кадр: берем только центральную полосу (от 35% до 65% по высоте), чтобы не ловить лишний интерфейс
                        val w = mediaImage.width
                        val h = mediaImage.height
                        imageProxy.setCropRect(Rect(0, (h * 0.35).toInt(), w, (h * 0.65).toInt()))

                        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                        recognizer.process(image)
                            .addOnSuccessListener { visionText ->
                                val rawText = visionText.text.replace("\n", " ").trim()
                                // Отсеиваем мусор и случайные символы
                                if (rawText.length >= 5) {
                                    // Ждем стабилизации фразы (если текст перестал допечатываться по буквам)
                                    if (rawText == pendingText && rawText != lastSpokenText) {
                                        lastSpokenText = rawText
                                        runOnUiThread { processAndSpeak(rawText) }
                                    } else {
                                        pendingText = rawText
                                    }
                                }
                            }
                            .addOnCompleteListener {
                                lastScanTime = System.currentTimeMillis()
                                imageProxy.close()
                            }
                    } else {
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

        tvLastSpoken.text = textToRead
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
