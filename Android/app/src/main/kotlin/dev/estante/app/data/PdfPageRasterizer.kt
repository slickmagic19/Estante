package dev.estante.app.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import dev.estante.core.reader.PageRasterizer
import dev.estante.core.text.CoverImage
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Renders PDF pages with the platform's own PDF engine.
 *
 * A page is rasterised only when the reader asks for it, which is what keeps a
 * 900-page document from taking a minute to open.
 */
class PdfPageRasterizer : PageRasterizer {

    override fun pageCount(path: String): Int {
        val file = File(path)
        if (!file.isFile) return 0
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer -> renderer.pageCount }
        }
    }

    override fun renderPage(path: String, index: Int, targetWidthPx: Int): CoverImage? {
        val file = File(path)
        if (!file.isFile) return null
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                if (index < 0 || index >= renderer.pageCount) return null
                renderer.openPage(index).use { page ->
                    val width = targetWidthPx.coerceAtLeast(320)
                    val scale = width.toFloat() / page.width
                    val height = (page.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val out = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    bitmap.recycle()
                    return CoverImage(out.toByteArray(), "image/png")
                }
            }
        }
    }
}
