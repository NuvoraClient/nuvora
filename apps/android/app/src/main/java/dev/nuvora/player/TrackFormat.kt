package dev.nuvora.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import java.util.Locale

internal fun Tracks.active(type:Int):Format? = groups.firstNotNullOfOrNull { group ->
    if(group.type!=type) null else (0 until group.length).firstOrNull { group.isTrackSelected(it) }
        ?.let { group.getTrackFormat(it) }
}

internal fun Format.trackDetails():String {
    val mime=if(sampleMimeType=="application/x-media3-cues") codecs?.substringBefore(',') else sampleMimeType
    val codec=when {
        mime=="audio/eac3-joc" -> "E-AC-3 Atmos"
        mime=="audio/eac3" -> "E-AC-3"
        mime=="audio/ac3" -> "AC-3"
        mime=="audio/vnd.dts.hd" && (codecs.equals("dtsl",true) ||
            label?.contains(Regex("""(?i)dts[ .-]*hd[ .-]*(ma|master audio)"""))==true) -> "DTS-HD MA"
        mime=="audio/vnd.dts.hd" -> "DTS-HD"
        mime=="audio/vnd.dts" -> "DTS"
        mime=="application/pgs" -> "PGS"
        mime=="application/x-subrip" -> "SRT"
        mime=="text/vtt" || mime=="application/x-mp4-vtt" -> "WebVTT"
        mime=="text/x-ssa" -> "ASS/SSA"
        mime=="application/x-quicktime-tx3g" -> "TX3G"
        mime=="application/ttml+xml" -> "TTML"
        mime=="application/x-media3-cues" -> null
        else -> streamCodec(mime,codecs) ?: mime?.substringAfter('/')?.uppercase(Locale.ROOT)
    }
    val audio=when(channelCount) {
        1 -> "1.0"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> if(channelCount>0) "$channelCount ch" else null
    }
    return listOfNotNull(codec,audio).joinToString(" ")
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun streamSummary(video:Format?,audio:Format?,live:Boolean,estimated:Double?=null, fps:Float?=null):String = buildList {
    if(video!=null) {
        if(video.width>0 && video.height>0) add("${video.width}×${video.height}")
        add(video.trackDetails())
        val rate=video.frameRate.takeIf { it>0 } ?: fps
        if(rate!=null && rate>0) add("%.2f".format(Locale.ROOT,rate).removeSuffix(".00")+" fps")
    }
    if(audio!=null) add(audio.trackDetails())
    if(live) {
        val bitrate=video?.bitrate ?: -1
        if(bitrate>0) add("%.2f Mbps".format(Locale.ROOT,bitrate/1e6))
        else if(estimated!=null) add("≈ %.2f Mbps".format(Locale.ROOT,estimated))
    }
}.filter(String::isNotBlank).joinToString("   ·   ")
