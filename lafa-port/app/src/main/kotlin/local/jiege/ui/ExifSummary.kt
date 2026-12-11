package local.jiege.ui

import android.media.ExifInterface
import java.io.File

/**
 * The EXIF fields worth having in a bug report: what the camera actually wrote, not what the
 * viewfinder showed. A wrong focal length, a missing 25 MP size or a missing maker note all show
 * up here, and none of them needs root to read.
 */
internal object ExifSummary {
    /** From the file system; used when the path is readable directly. */
    fun of(file: File): String = render(ExifInterface(file.absolutePath))

    private fun render(exif: ExifInterface): String = buildString {
        append("${exif.getAttribute(ExifInterface.TAG_IMAGE_WIDTH)}×")
        append("${exif.getAttribute(ExifInterface.TAG_IMAGE_LENGTH)}")
        append("  ISO ${exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS) ?: "-"}")
        append("  曝光 ${exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME) ?: "-"}")
        append("  F${exif.getAttribute(ExifInterface.TAG_F_NUMBER) ?: "-"}")
        append("  焦距 ${exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH) ?: "-"}")
        append("（等效 ${exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM) ?: "-"}）")
        append("  数码变焦 ${exif.getAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO) ?: "-"}")
        append("\n    型号 ${exif.getAttribute(ExifInterface.TAG_MODEL) ?: "-"}")
        append("  白平衡 ${exif.getAttribute(ExifInterface.TAG_WHITE_BALANCE) ?: "-"}")
        append("  方向 ${exif.getAttribute(ExifInterface.TAG_ORIENTATION) ?: "-"}")
        // Maker notes are where the camera records its own pipeline; the vendor tag text is the
        // only place a "why is this photo 12 MP instead of 25 MP" question can be answered.
        val maker = runCatching { exif.getAttribute(ExifInterface.TAG_MAKER_NOTE) }.getOrNull()
        if (!maker.isNullOrBlank()) append("\n    MakerNote ${maker.length} 字节")
    }
}
