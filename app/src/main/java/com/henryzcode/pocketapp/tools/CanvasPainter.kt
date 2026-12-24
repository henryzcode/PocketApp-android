package com.henryzcode.pocketapp.tools

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class RenderedArtwork(
    val title: String,
    val localPngPath: String,
    val savedToGallery: Boolean,
    val esp32Rgb565: ByteArray,
    val previewWidth: Int,
    val previewHeight: Int
)

object CanvasPainter {

    fun parseColorSafe(hex: String?, fallback: Int = Color.WHITE): Int {
        if (hex.isNullOrBlank()) return fallback
        return runCatching { Color.parseColor(hex.trim()) }.getOrDefault(fallback)
    }

    /**
     * Local high-resolution vector artist (1024x1024 anti-aliased PNG) driven by LLM JSON shapes.
     * Works 100% offline with zero extra image-generation API required!
     */
    fun renderVectorArtwork(context: Context, title: String, backgroundHex: String, shapes: JSONArray): RenderedArtwork {
        val size = 1024
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(parseColorSafe(backgroundHex, Color.parseColor("#111827")))

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        for (i in 0 until shapes.length()) {
            val s = shapes.optJSONObject(i) ?: continue
            val kind = s.optString("type").lowercase()
            val color = parseColorSafe(s.optString("color"), Color.WHITE)
            val fill = s.optBoolean("fill", true)
            val strokeW = s.optDouble("stroke_width", 8.0).toFloat().coerceIn(1f, 80f)
            val alpha = (s.optDouble("alpha", 1.0) * 255.0).toInt().coerceIn(0, 255)

            paint.color = color
            paint.alpha = alpha
            paint.strokeWidth = strokeW
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.style = if (fill && kind != "line") Paint.Style.FILL else Paint.Style.STROKE

            when (kind) {
                "circle" -> {
                    val cx = s.optDouble("x", 512.0).toFloat()
                    val cy = s.optDouble("y", 512.0).toFloat()
                    val r = s.optDouble("r", 100.0).toFloat()
                    canvas.drawCircle(cx, cy, r, paint)
                }
                "oval" -> {
                    val x = s.optDouble("x", 200.0).toFloat()
                    val y = s.optDouble("y", 200.0).toFloat()
                    val w = s.optDouble("w", 200.0).toFloat()
                    val h = s.optDouble("h", 140.0).toFloat()
                    canvas.drawOval(RectF(x, y, x + w, y + h), paint)
                }
                "rect", "round_rect" -> {
                    val x = s.optDouble("x", 100.0).toFloat()
                    val y = s.optDouble("y", 100.0).toFloat()
                    val w = s.optDouble("w", 200.0).toFloat()
                    val h = s.optDouble("h", 200.0).toFloat()
                    val rad = s.optDouble("radius", if (kind == "round_rect") 24.0 else 0.0).toFloat()
                    canvas.drawRoundRect(RectF(x, y, x + w, y + h), rad, rad, paint)
                }
                "line" -> {
                    paint.style = Paint.Style.STROKE
                    val x1 = s.optDouble("x1", 0.0).toFloat()
                    val y1 = s.optDouble("y1", 0.0).toFloat()
                    val x2 = s.optDouble("x2", 100.0).toFloat()
                    val y2 = s.optDouble("y2", 100.0).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, paint)
                }
                "arc" -> {
                    val x = s.optDouble("x", 200.0).toFloat()
                    val y = s.optDouble("y", 200.0).toFloat()
                    val w = s.optDouble("w", 200.0).toFloat()
                    val h = s.optDouble("h", 200.0).toFloat()
                    val startAngle = s.optDouble("start_angle", 0.0).toFloat()
                    val sweepAngle = s.optDouble("sweep_angle", 180.0).toFloat()
                    canvas.drawArc(RectF(x, y, x + w, y + h), startAngle, sweepAngle, fill, paint)
                }
                "polygon", "triangle" -> {
                    val pts = s.optJSONArray("points")
                    if (pts != null && pts.length() >= 3) {
                        val path = Path()
                        for (pIdx in 0 until pts.length()) {
                            val pt = pts.optJSONArray(pIdx) ?: continue
                            val px = pt.optDouble(0, 0.0).toFloat()
                            val py = pt.optDouble(1, 0.0).toFloat()
                            if (pIdx == 0) path.moveTo(px, py) else path.lineTo(px, py)
                        }
                        path.close()
                        canvas.drawPath(path, paint)
                    }
                }
                "text" -> {
                    paint.style = Paint.Style.FILL
                    paint.textSize = s.optDouble("size", 56.0).toFloat().coerceIn(16f, 200f)
                    paint.textAlign = Paint.Align.CENTER
                    val txt = s.optString("text")
                    val x = s.optDouble("x", 512.0).toFloat()
                    val y = s.optDouble("y", 512.0).toFloat()
                    if (txt.isNotEmpty()) canvas.drawText(txt, x, y, paint)
                }
            }
        }

        return saveBitmapAndBuildPreview(context, bmp, title)
    }

    fun decodeImageBytesAndSave(context: Context, rawBytes: ByteArray, title: String): RenderedArtwork? {
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
        return saveBitmapAndBuildPreview(context, bmp, title)
    }

    fun saveBitmapAndBuildPreview(context: Context, bmp: Bitmap, title: String): RenderedArtwork {
        val dir = File(context.filesDir, "drawings").apply { mkdirs() }
        val fileName = "pocket_art_${System.currentTimeMillis()}.png"
        val localFile = File(dir, fileName)
        FileOutputStream(localFile).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
        }

        val savedGallery = saveToMediaStore(context, bmp, fileName)

        // Downscale cleanly to 160x160 little-endian RGB565 for ESP32-S3 ST7789 display
        val previewW = 160
        val previewH = 160
        val scaled = Bitmap.createScaledBitmap(bmp, previewW, previewH, true)
        val rgb565 = bitmapToRgb565Le(scaled)
        if (scaled !== bmp) scaled.recycle()

        return RenderedArtwork(
            title = title.ifBlank { "小智画作" },
            localPngPath = localFile.absolutePath,
            savedToGallery = savedGallery,
            esp32Rgb565 = rgb565,
            previewWidth = previewW,
            previewHeight = previewH
        )
    }

    private fun saveToMediaStore(context: Context, bmp: Bitmap, fileName: String): Boolean {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PocketAI")
                }
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return false
            context.contentResolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun bitmapToRgb565Le(bmp: Bitmap): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h * 2)
        var j = 0
        for (argb in pixels) {
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            val rgb565 = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b shr 3)
            out[j++] = (rgb565 and 0xFF).toByte()
            out[j++] = ((rgb565 shr 8) and 0xFF).toByte()
        }
        return out
    }
}
