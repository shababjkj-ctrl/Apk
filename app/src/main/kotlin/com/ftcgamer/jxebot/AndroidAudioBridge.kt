package com.ftcgamer.jxebot

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode

object AndroidAudioBridge {
    @JvmStatic
    fun encodeToOggFile(inputPath: String, outputPath: String, bitrate: String): Int {
        val safeIn = inputPath.replace("\"", "\\\"")
        val safeOut = outputPath.replace("\"", "\\\"")
        val br = if (bitrate.isBlank()) "24k" else bitrate
        val cmd = "-y -hide_banner -loglevel error -i \"$safeIn\" -vn -ac 1 -ar 48000 -c:a libopus -application voip -frame_duration 20 -b:a $br -cutoff 8000 -compression_level 0 -f ogg \"$safeOut\""
        val session = FFmpegKit.execute(cmd)
        return if (ReturnCode.isSuccess(session.returnCode)) 0 else (session.returnCode?.value ?: 1)
    }
}
