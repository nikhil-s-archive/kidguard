package dev.kidguard

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build

/** Decodes a chat attachment for the full-screen [MessageActivity]. Blocking: call off the UI thread. */
object MessageMedia {
    /** Image (GIF animated on API 28+), or the thumbnail of a video; null = unreadable. Downsampled to about [maxW] px. */
    fun load(c: Context, e: FilesLogic.Entry, maxW: Int): Drawable? {
        val kind = ChatLogic.kind(e.mime, e.name)
        if (kind == "video") return Files.thumb(c, e)?.let { BitmapDrawable(c.resources, BitmapFactory.decodeByteArray(it, 0, it.size)) }
        if (kind != "image") return null
        if (FilesLogic.isGif(e.mime, e.name) && Build.VERSION.SDK_INT >= 28) {
            val d = runCatching {
                android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(c.contentResolver, FilesProvider.uri(c, e.id))) { dec, info, _ ->
                    val k = FilesLogic.sampleFor(info.size.width, info.size.height, maxW)
                    if (k > 1) dec.setTargetSampleSize(k)
                }
            }.getOrNull()
            if (d != null) return d
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        Files.openIn(c, e)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        val bmp = Files.openIn(c, e)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = FilesLogic.sampleFor(o.outWidth, o.outHeight, maxW) }) } ?: return null
        val rot = runCatching { Files.openIn(c, e)?.use { android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) } }.getOrNull() ?: 1
        val deg = when (rot) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
        val out = if (deg == 0f) bmp else android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(deg) }, true)
        return BitmapDrawable(c.resources, out)
    }
}
