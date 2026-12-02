package com.lnk.cardscan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object ImageUtil {

    /** 사진을 불러오며 긴 변을 maxSide 이하로 줄인다 (EXIF 회전은 ImageDecoder가 자동 반영). */
    fun load(context: Context, uri: Uri, maxSide: Int = 1600): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val s = min(1f, maxSide.toFloat() / max(w, h))
            decoder.setTargetSize(max(1, (w * s).roundToInt()), max(1, (h * s).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    fun scale(bmp: Bitmap, maxSide: Int): Bitmap {
        val s = min(1f, maxSide.toFloat() / max(bmp.width, bmp.height))
        if (s >= 1f) return bmp
        return Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * s).roundToInt()), max(1, (bmp.height * s).roundToInt()), true)
    }

    fun jpeg(bmp: Bitmap, quality: Int = 85): ByteArray =
        ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            out.toByteArray()
        }
}
