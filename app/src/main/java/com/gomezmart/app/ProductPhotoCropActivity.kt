package com.gomezmart.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.canhub.cropper.CropImageOptions
import com.canhub.cropper.CropImageView
import com.gomezmart.app.databinding.ActivityProductPhotoCropBinding
import com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat
import com.gomezmart.app.util.tr

/**
 * Pantalla de recorte de fotos de producto con selector en vivo entre los dos formatos
 * admitidos en el Mercado: Cuadrada (1:1) y Horizontal (16:9).
 */
class ProductPhotoCropActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SOURCE_URI = "SOURCE_URI"
        const val EXTRA_FORMAT_CODE = "FORMAT_CODE"
        const val EXTRA_TITLE = "TITLE"

        const val EXTRA_RESULT_URI = "RESULT_URI"
        const val EXTRA_RESULT_FORMAT_CODE = "RESULT_FORMAT_CODE"
        const val EXTRA_USER_BACK = "USER_BACK"

        fun createIntent(
            context: Context,
            sourceUri: Uri,
            format: CardFormat,
            title: String
        ): Intent = Intent(context, ProductPhotoCropActivity::class.java).apply {
            putExtra(EXTRA_SOURCE_URI, sourceUri)
            putExtra(EXTRA_FORMAT_CODE, format.code)
            putExtra(EXTRA_TITLE, title)
            clipData = ClipData.newRawUri("source_photo", sourceUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private lateinit var binding: ActivityProductPhotoCropBinding
    private var currentFormat: CardFormat = CardFormat.SQUARE_1_1
    private var isCropping = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityProductPhotoCropBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.layoutCropTopBar.setPadding(
                binding.layoutCropTopBar.paddingLeft,
                bars.top + (8 * density).toInt(),
                binding.layoutCropTopBar.paddingRight,
                (10 * density).toInt()
            )
            binding.layoutCropBottomBar.setPadding(
                binding.layoutCropBottomBar.paddingLeft,
                (12 * density).toInt(),
                binding.layoutCropBottomBar.paddingRight,
                bars.bottom + (16 * density).toInt()
            )
            insets
        }

        val sourceUri = IntentCompat.getParcelableExtra(intent, EXTRA_SOURCE_URI, Uri::class.java)
        if (sourceUri == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        currentFormat = CardFormat.fromCode(intent.getStringExtra(EXTRA_FORMAT_CODE))
        binding.tvCropTitle.text = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: "Recortar foto"

        val options = CropImageOptions().apply {
            guidelines = CropImageView.Guidelines.ON
            cropShape = CropImageView.CropShape.RECTANGLE
            fixAspectRatio = true
            aspectRatioX = currentFormat.aspectX
            aspectRatioY = currentFormat.aspectY
            allowRotation = true
            allowFlipping = true
            borderCornerThickness = 6f
            borderCornerLength = 20f
            borderCornerOffset = 20f
            showProgressBar = true
            backgroundColor = Color.parseColor("#CC000000")
        }
        binding.cropImageView.setImageCropOptions(options)
        binding.cropImageView.setAspectRatio(currentFormat.aspectX, currentFormat.aspectY)

        binding.cropImageView.setOnSetImageUriCompleteListener { _, _, error ->
            if (error != null) {
                Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_foto_2), Toast.LENGTH_SHORT).show()
                setResult(RESULT_CANCELED)
                finish()
            }
        }

        binding.cropImageView.setOnCropImageCompleteListener { _, result ->
            isCropping = false
            setControlsEnabled(true)
            val outUri = result.uriContent
            if (result.isSuccessful && outUri != null) {
                val data = Intent().apply {
                    putExtra(EXTRA_RESULT_URI, outUri)
                    putExtra(EXTRA_RESULT_FORMAT_CODE, currentFormat.code)
                    clipData = ClipData.newRawUri("cropped_photo", outUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                setResult(RESULT_OK, data)
                finish()
            } else {
                Toast.makeText(this, tr(R.string.c_no_se_pudo_recortar_la_foto), Toast.LENGTH_SHORT).show()
            }
        }

        setupControls()
        applyFormatUi(currentFormat)
        binding.cropImageView.setImageUriAsync(sourceUri)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::binding.isInitialized) {
            binding.cropImageView.setOnSetImageUriCompleteListener(null)
            binding.cropImageView.setOnCropImageCompleteListener(null)
        }
    }

    private fun setupControls() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finishAsUserBack()
            }
        })

        binding.btnCropBack.setOnClickListener {
            finishAsUserBack()
        }

        binding.btnCropRotate.setOnClickListener {
            if (!isCropping) binding.cropImageView.rotateImage(90)
        }

        binding.btnCropFlip.setOnClickListener {
            if (!isCropping) binding.cropImageView.flipImageHorizontally()
        }

        binding.toggleCropFormat.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || isCropping) return@addOnButtonCheckedListener
            val nextFormat = if (checkedId == R.id.btnCropFormatLandscape) {
                CardFormat.LANDSCAPE_16_9
            } else {
                CardFormat.SQUARE_1_1
            }
            if (nextFormat != currentFormat) {
                currentFormat = nextFormat
                binding.cropImageView.setAspectRatio(nextFormat.aspectX, nextFormat.aspectY)
                applyFormatUi(nextFormat)
            }
        }

        binding.btnCropConfirm.setOnClickListener {
            if (isCropping) return@setOnClickListener
            isCropping = true
            setControlsEnabled(false)
            binding.cropImageView.croppedImageAsync(
                saveCompressFormat = Bitmap.CompressFormat.JPEG,
                saveCompressQuality = 90,
                reqWidth = currentFormat.outputWidth,
                reqHeight = currentFormat.outputHeight,
                options = CropImageView.RequestSizeOptions.RESIZE_EXACT
            )
        }
    }

    private fun applyFormatUi(format: CardFormat) {
        val targetId = if (format == CardFormat.LANDSCAPE_16_9) {
            R.id.btnCropFormatLandscape
        } else {
            R.id.btnCropFormatSquare
        }
        if (binding.toggleCropFormat.checkedButtonId != targetId) {
            binding.toggleCropFormat.check(targetId)
        }
        val activeBg = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.purple_600))
        val inactiveBg = ColorStateList.valueOf(Color.TRANSPARENT)
        val activeStroke = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.purple_600))
        val inactiveStroke = ColorStateList.valueOf(Color.parseColor("#475569"))

        val isSquare = format == CardFormat.SQUARE_1_1
        binding.btnCropFormatSquare.backgroundTintList = if (isSquare) activeBg else inactiveBg
        binding.btnCropFormatSquare.strokeColor = if (isSquare) activeStroke else inactiveStroke
        binding.btnCropFormatLandscape.backgroundTintList = if (!isSquare) activeBg else inactiveBg
        binding.btnCropFormatLandscape.strokeColor = if (!isSquare) activeStroke else inactiveStroke
    }

    private fun finishAsUserBack() {
        setResult(RESULT_CANCELED, Intent().putExtra(EXTRA_USER_BACK, true))
        finish()
    }

    private fun setControlsEnabled(enabled: Boolean) {
        binding.btnCropConfirm.isEnabled = enabled
        binding.btnCropRotate.isEnabled = enabled
        binding.btnCropFlip.isEnabled = enabled
        binding.btnCropFormatSquare.isEnabled = enabled
        binding.btnCropFormatLandscape.isEnabled = enabled
    }
}
