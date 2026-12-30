package com.example.canonlutsync

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File

object GalleryExporter {
    private val EXIF_TAGS = listOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.TAG_DATE_TIME,
    )

    fun saveBitmapWithExif(
        context: Context,
        bitmap: Bitmap,
        sourceExifFile: File?,
        fileName: String,
    ): Uri? {
        val tmp = File(context.cacheDir, "export_${System.currentTimeMillis()}.jpg")
        return try {
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            if (sourceExifFile != null && sourceExifFile.exists()) {
                runCatching {
                    val src = ExifInterface(sourceExifFile.absolutePath)
                    val dst = ExifInterface(tmp.absolutePath)
                    EXIF_TAGS.forEach { tag ->
                        src.getAttribute(tag)?.let { dst.setAttribute(tag, it) }
                    }
                    dst.saveAttributes()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CanonLutSync")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        tmp.inputStream().use { ins -> ins.copyTo(out) }
                    } ?: throw IllegalStateException("无法打开相册输出流")
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    uri
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "CanonLutSync",
                )
                if (!dir.exists() && !dir.mkdirs()) return null
                val outFile = File(dir, fileName)
                tmp.copyTo(outFile, overwrite = true)
                MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), arrayOf("image/jpeg"), null)
                Uri.fromFile(outFile)
            }
        } catch (_: Exception) {
            null
        } finally {
            tmp.delete()
        }
    }
}
