// Adapted from XHS_Downloader_Android by NEORUAA, https://github.com/NEORUAA/XHS_Downloader_Android
// Licensed under the GNU AGPL-3.0, see LICENSE. Modified: package name, legacy vivo paired output removed, the still is never recompressed.
package com.mercemay.douyindownloader

import android.content.Context
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaScannerConnection
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException

/** Creates device-specific live photos without changing the source video or its audio tracks. */
object LivePhotoCreator {
    private const val TAG = "LivePhotoCreator"

    fun resolveFormat(format: LivePhotoFormat): LivePhotoFormat = format.resolve(Build.MANUFACTURER, Build.BRAND)

    @JvmStatic
    fun createLivePhoto(
        imageFile: File,
        videoFile: File,
        outputFile: File,
        context: Context?,
        format: LivePhotoFormat = LivePhotoFormat.AUTO,
        checkActive: () -> Unit = ::checkThread,
    ): Boolean {
        require(outputFile.canonicalFile !in listOf(imageFile.canonicalFile, videoFile.canonicalFile))
        var jpeg: File? = null
        var staged: File? = null
        try {
            checkActive()
            val resolved = resolveFormat(format)
            val mime = MotionPhotoContainer.videoMime(videoFile, checkActive)
            if (resolved in setOf(LivePhotoFormat.OPLUS, LivePhotoFormat.HUAWEI) && mime != "video/mp4") {
                throw IOException("Selected live photo format requires MP4")
            }
            val countFrames = resolved == LivePhotoFormat.HUAWEI
            val sourceTracks = inspectTracks(videoFile, 0, videoFile.length(), countFrames, checkActive)
            jpeg = File.createTempFile("live_cover_", ".jpg", outputFile.absoluteFile.parentFile)
            if (!convertToJpeg(imageFile, jpeg)) return false
            checkActive()
            addVendorExif(jpeg, resolved)
            staged = File.createTempFile("live_output_", ".jpg", outputFile.absoluteFile.parentFile)
            val layout = MotionPhotoContainer.write(jpeg, videoFile, staged, resolved, mime, sourceTracks.frameCount, checkActive)
            val embeddedTracks = inspectTracks(staged, layout.videoOffset, layout.videoLength, countFrames, checkActive)
            if (sourceTracks != embeddedTracks) throw IOException("Embedded media tracks changed")
            checkActive()
            if (!staged.renameTo(outputFile)) throw IOException("Unable to publish live photo")
            if (context != null) {
                MediaScannerConnection.scanFile(context, arrayOf(outputFile.absolutePath), arrayOf("image/jpeg"), null)
            }
            Log.d(TAG, "Created $resolved motion photo with ${sourceTracks.mimeTypes}")
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Unable to create live photo", error)
            return false
        } finally {
            jpeg?.delete()
            staged?.delete()
        }
    }

    private data class Tracks(val mimeTypes: List<String>, val durationMs: Long, val frameCount: Int)

    private fun inspectTracks(
        file: File, offset: Long, length: Long, countFrames: Boolean = false, checkActive: () -> Unit = ::checkThread,
    ): Tracks {
        val extractor = MediaExtractor()
        try {
            FileInputStream(file).use { extractor.setDataSource(it.fd, offset, length) }
            val types = mutableListOf<String>()
            var durationUs = 0L
            var hasVideo = false
            var frameCount = 0
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                types += mime
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    if (format.getInteger(MediaFormat.KEY_WIDTH) <= 0 || format.getInteger(MediaFormat.KEY_HEIGHT) <= 0) {
                        throw IOException("Invalid video dimensions")
                    }
                    if (format.containsKey(MediaFormat.KEY_DURATION)) durationUs = format.getLong(MediaFormat.KEY_DURATION)
                }
                extractor.selectTrack(index)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                // AAC priming samples can have negative presentation times; only a missing track is EOS.
                if (extractor.sampleTrackIndex != index) throw IOException("Empty media track")
                if (countFrames && mime.startsWith("video/")) {
                    while (extractor.sampleTrackIndex == index) {
                        checkActive()
                        if (frameCount == Int.MAX_VALUE) throw IOException("Too many video frames")
                        frameCount++
                        extractor.advance()
                    }
                }
                extractor.unselectTrack(index)
            }
            if (!hasVideo) throw IOException("No readable video track")
            return Tracks(types, durationUs / 1000, frameCount)
        } finally {
            extractor.release()
        }
    }

    private fun addVendorExif(jpeg: File, format: LivePhotoFormat) {
        val marker = when (format) {
            LivePhotoFormat.OPLUS -> "Oplus_8388608"
            LivePhotoFormat.VIVO -> vivoUserComment()
            else -> return
        }
        ExifInterface(jpeg.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            setAttribute(ExifInterface.TAG_USER_COMMENT, marker)
            saveAttributes()
        }
    }

    internal fun vivoUserComment(date: String = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).format(Date())): String {
        // Observed X300 capture-state structure. Neutral fields are not original capture metadata.
        return "filter: 2237; fileterIntensity: 0.000000; filterMask: 0; captureOrientation: 90;\n" +
            "niceRunStatus: 1002; hdrForward: 7; shaking: 0.000000; highlight: 1; motionR: 0; algolist: 0;\n" +
            "multi-frame: 1;\nbrp_mask: 0;\nbrp_del_th: 0.0000,0.0000;\nbrp_del_sen: 0.0000,0.0000;\n" +
            "delta:1;\nbokeh:1;\nispap:1;\npapproctime: $date;\n" +
            "module: photo;hw-remosaic: false;touch: (-1.0, -1.0);sceneMode: 13107200;cct_value: 0;" +
            "AI_Scene: (-1, -1);aec_lux: 130.098;aec_lux_index: 0;albedo:  ;confidence:  ;motionLevel: -1;" +
            "weatherinfo: weather: cloudy,icon:1,weatherInfo:100;temperature: 37;zeissColor: bright;"
    }

    private fun checkThread() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("Live photo creation cancelled")
    }

    /** The still is copied byte for byte: only an upright JPEG can be used without recompressing it. */
    private fun convertToJpeg(inputFile: File, jpegFile: File): Boolean {
        val isJpeg = inputFile.inputStream().use { it.read() == 0xff && it.read() == 0xd8 }
        val orientation = ExifInterface(inputFile.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        if (!isJpeg || orientation != ExifInterface.ORIENTATION_NORMAL &&
            orientation != ExifInterface.ORIENTATION_UNDEFINED) return false
        inputFile.copyTo(jpegFile, overwrite = true)
        return true
    }
}
