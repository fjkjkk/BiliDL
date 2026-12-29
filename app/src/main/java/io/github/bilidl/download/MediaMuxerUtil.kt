package io.github.bilidl.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

sealed interface MuxResult {
    data object Success : MuxResult
    data class Failure(val reason: String) : MuxResult
}

object MediaMuxerUtil {
    private const val TAG = "BiliDL_Muxer"
    private const val MIN_BUFFER_SIZE = 2 * 1024 * 1024
    private const val MAX_BUFFER_SIZE = 16 * 1024 * 1024

    fun mux(videoPath: String, audioPath: String, outPath: String): MuxResult {
        val videoFile = File(videoPath)
        val audioFile = File(audioPath)
        if (!videoFile.exists() || videoFile.length() == 0L) {
            return MuxResult.Failure("视频临时文件缺失或为空")
        }
        if (!audioFile.exists() || audioFile.length() == 0L) {
            return MuxResult.Failure("音频临时文件缺失或为空")
        }

        val outFile = File(outPath)
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            videoExtractor = MediaExtractor().apply { setDataSource(videoPath) }
            val videoTrackIndex = findFirstTrack(videoExtractor, "video/")
            if (videoTrackIndex < 0) {
                return MuxResult.Failure("未在视频流中找到有效视频轨道")
            }
            videoExtractor.selectTrack(videoTrackIndex)
            val videoFormat = videoExtractor.getTrackFormat(videoTrackIndex)

            audioExtractor = MediaExtractor().apply { setDataSource(audioPath) }
            val audioTrackIndex = findFirstTrack(audioExtractor, "audio/")
            if (audioTrackIndex < 0) {
                return MuxResult.Failure("未在音频流中找到有效音频轨道")
            }
            audioExtractor.selectTrack(audioTrackIndex)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIndex)

            if (outFile.exists()) outFile.delete()
            outFile.parentFile?.mkdirs()

            muxer = MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outVideoTrack = muxer.addTrack(videoFormat)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            var videoBuf = allocateTrackBuffer(videoFormat)
            var audioBuf = allocateTrackBuffer(audioFormat)
            val videoInfo = MediaCodec.BufferInfo()
            val audioInfo = MediaCodec.BufferInfo()

            var videoEos = false
            var audioEos = false
            var lastAudioPts = -1L

            while (!videoEos || !audioEos) {
                val nextVideoPts = if (!videoEos) videoExtractor.sampleTime else Long.MAX_VALUE
                val nextAudioPts = if (!audioEos) audioExtractor.sampleTime else Long.MAX_VALUE

                if (!videoEos && (audioEos || nextVideoPts <= nextAudioPts)) {
                    val (sampleSize, updatedBuf) = readSampleDynamic(videoExtractor, videoBuf)
                    videoBuf = updatedBuf
                    if (sampleSize < 0) {
                        videoEos = true
                    } else {
                        val flags = videoExtractor.sampleFlags
                        if ((flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                            return MuxResult.Failure("检测到加密视频样本，无法封装")
                        }
                        // Preserve exact video PTS for B-frame streams (decode order != presentation order)
                        val rawPts = videoExtractor.sampleTime
                        val pts = if (rawPts < 0L) 0L else rawPts
                        videoInfo.offset = 0
                        videoInfo.size = sampleSize
                        videoInfo.presentationTimeUs = pts
                        videoInfo.flags = if ((flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }
                        muxer.writeSampleData(outVideoTrack, videoBuf, videoInfo)
                        videoExtractor.advance()
                    }
                } else if (!audioEos) {
                    val (sampleSize, updatedBuf) = readSampleDynamic(audioExtractor, audioBuf)
                    audioBuf = updatedBuf
                    if (sampleSize < 0) {
                        audioEos = true
                    } else {
                        val flags = audioExtractor.sampleFlags
                        if ((flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                            return MuxResult.Failure("检测到加密音频样本，无法封装")
                        }
                        val rawPts = audioExtractor.sampleTime
                        val pts = if (rawPts < 0L) (if (lastAudioPts >= 0L) lastAudioPts else 0L) else rawPts
                        if (pts >= lastAudioPts) {
                            audioInfo.offset = 0
                            audioInfo.size = sampleSize
                            audioInfo.presentationTimeUs = pts
                            audioInfo.flags = if ((flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else {
                                0
                            }
                            muxer.writeSampleData(outAudioTrack, audioBuf, audioInfo)
                            lastAudioPts = pts
                        }
                        audioExtractor.advance()
                    }
                }
            }

            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null

            if (!outFile.exists() || outFile.length() == 0L) {
                return MuxResult.Failure("封装输出文件为空")
            }
            return MuxResult.Success
        } catch (t: Throwable) {
            Log.e(TAG, "mux failed", t)
            runCatching { if (outFile.exists()) outFile.delete() }
            val detail = "${t.javaClass.simpleName}: ${t.message ?: "未知异常"}"
            return MuxResult.Failure("音视频封装失败 ($detail)")
        } finally {
            runCatching { videoExtractor?.release() }
            runCatching { audioExtractor?.release() }
            runCatching {
                if (muxerStarted) muxer?.stop()
            }
            runCatching { muxer?.release() }
        }
    }

    fun remuxAudio(audioPath: String, outPath: String): MuxResult {
        val audioFile = File(audioPath)
        if (!audioFile.exists() || audioFile.length() == 0L) {
            return MuxResult.Failure("音频临时文件缺失或为空")
        }

        val outFile = File(outPath)
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            audioExtractor = MediaExtractor().apply { setDataSource(audioPath) }
            val audioTrackIndex = findFirstTrack(audioExtractor, "audio/")
            if (audioTrackIndex < 0) {
                return MuxResult.Failure("未在音频流中找到有效音频轨道")
            }
            audioExtractor.selectTrack(audioTrackIndex)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIndex)

            if (outFile.exists()) outFile.delete()
            outFile.parentFile?.mkdirs()

            muxer = MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            var audioBuf = allocateTrackBuffer(audioFormat)
            val audioInfo = MediaCodec.BufferInfo()
            var lastAudioPts = -1L

            while (true) {
                val (sampleSize, updatedBuf) = readSampleDynamic(audioExtractor, audioBuf)
                audioBuf = updatedBuf
                if (sampleSize < 0) break
                val flags = audioExtractor.sampleFlags
                if ((flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                    return MuxResult.Failure("检测到加密音频样本，无法封装")
                }
                val rawPts = audioExtractor.sampleTime
                val pts = if (rawPts < 0L) (if (lastAudioPts >= 0L) lastAudioPts else 0L) else rawPts
                if (pts >= lastAudioPts) {
                    audioInfo.offset = 0
                    audioInfo.size = sampleSize
                    audioInfo.presentationTimeUs = pts
                    audioInfo.flags = if ((flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(outAudioTrack, audioBuf, audioInfo)
                    lastAudioPts = pts
                }
                audioExtractor.advance()
            }

            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null

            if (!outFile.exists() || outFile.length() == 0L) {
                return MuxResult.Failure("音频封装输出文件为空")
            }
            return MuxResult.Success
        } catch (t: Throwable) {
            Log.e(TAG, "remuxAudio failed", t)
            runCatching { if (outFile.exists()) outFile.delete() }
            val detail = "${t.javaClass.simpleName}: ${t.message ?: "未知异常"}"
            return MuxResult.Failure("音频封装失败 ($detail)")
        } finally {
            runCatching { audioExtractor?.release() }
            runCatching {
                if (muxerStarted) muxer?.stop()
            }
            runCatching { muxer?.release() }
        }
    }

    private fun findFirstTrack(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix)) return i
        }
        return -1
    }

    private fun allocateTrackBuffer(format: MediaFormat): ByteBuffer {
        val requested = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            runCatching { format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
        } else {
            0
        }
        val size = requested.coerceIn(MIN_BUFFER_SIZE, MAX_BUFFER_SIZE)
        return ByteBuffer.allocateDirect(size)
    }

    private fun readSampleDynamic(extractor: MediaExtractor, current: ByteBuffer): Pair<Int, ByteBuffer> {
        var buffer = current
        while (true) {
            try {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                return size to buffer
            } catch (e: IllegalArgumentException) {
                val nextCap = (buffer.capacity() * 2).coerceAtMost(MAX_BUFFER_SIZE)
                if (nextCap <= buffer.capacity()) throw e
                buffer = ByteBuffer.allocateDirect(nextCap)
            }
        }
    }
}
