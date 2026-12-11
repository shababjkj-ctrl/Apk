package com.netpulse.monitor.storage

import android.content.Context
import com.netpulse.monitor.crypto.PacketDecoder
import com.netpulse.monitor.crypto.PacketDecoder.toHexPreview
import com.netpulse.monitor.crypto.PacketDecoder.toHexString
import com.netpulse.monitor.model.CaptureBus
import com.netpulse.monitor.model.Direction
import com.netpulse.monitor.model.ProtocolType
import com.netpulse.monitor.model.effectiveCategory
import org.json.JSONObject
import java.util.Locale

object RetroactiveRedecoder {

    data class RedecodeSummary(
        val tcpDecoded: Int,
        val udpDecoded: Int,
        val extractedKeys: Int
    )

    fun redecodeAll(context: Context, logStorage: LogStorage): RedecodeSummary {
        val pins = PinManager.ensureLoaded(context)
        var tcpHitCount = 0
        var udpHitCount = 0
        var keysHitCount = 0

        // 1. Re-decode stored TCP packets using updated session_keys
        val rawTcpList = logStorage.readSnapshot(LogStorage.TCP_FILE)
        val newTcpDecoded = ArrayList<JSONObject>()
        val tcpDecodedMap = HashMap<Int, PacketDecoder.TcpDecodeResult>()

        for (rawObj in rawTcpList) {
            val seq = rawObj.optInt("seq", 0)
            val hex = rawObj.optString("packet_hex", "")
            if (hex.length < 4 || hex.length % 2 != 0) continue
            val bytes = runCatching { PacketDecoder.hexToBytes(hex) }.getOrNull() ?: continue
            val dec = PacketDecoder.decodeTcpFrame(bytes)
            if (dec.tree.isNotEmpty() || !dec.plainText.isNullOrBlank() || dec.plainBytes != null) {
                tcpHitCount++
                tcpDecodedMap[seq] = dec
                if (bytes.size > 5 && hex.lowercase(Locale.US).let { it.startsWith("0300") || it.startsWith("0e00") }) {
                    val info = PacketDecoder.extractAllUdpInfoFromMatchFrame(bytes.copyOfRange(5, bytes.size))
                    if (info.keys.isNotEmpty()) {
                        PacketDecoder.setUdpSessionKeys(info.keys, info.masks)
                        keysHitCount += info.keys.size
                    }
                }
                newTcpDecoded.add(JSONObject().apply {
                    put("seq", seq)
                    put("timestamp", rawObj.optString("timestamp", ""))
                    put("channel", rawObj.optString("channel", "tcp"))
                    put("direction", rawObj.optString("direction", "S2C"))
                    put("type", rawObj.optString("type", ""))
                    put("length", bytes.size)
                    put("decode", dec.method ?: "DECODED")
                    dec.plainBytes?.let { put("plain_hex", it.toHexPreview(4096)) }
                    if (!dec.plainText.isNullOrBlank()) put("plain_text", dec.plainText)
                    if (dec.tree.isNotEmpty()) put("protobuf_tree", PacketDecoder.protobufTreeToJson(dec.tree))
                })
            }
        }
        if (newTcpDecoded.isNotEmpty()) {
            logStorage.replaceEntries(LogStorage.TCP_DECODED_FILE, newTcpDecoded)
        }

        // 2. Re-decode stored UDP packets using updated session/UDP keys
        val rawUdpList = logStorage.readSnapshot(LogStorage.UDP_FILE)
        val newUdpDecoded = ArrayList<JSONObject>()
        val udpDecodedMap = HashMap<Int, PacketDecoder.UdpDecodeResult>()

        for (rawObj in rawUdpList) {
            val seq = rawObj.optInt("seq", 0)
            val hex = rawObj.optString("packet_hex", "")
            if (hex.length < 16 || hex.length % 2 != 0) continue
            val bytes = runCatching { PacketDecoder.hexToBytes(hex) }.getOrNull() ?: continue
            val dirStr = rawObj.optString("direction", "S2C")
            val dec = PacketDecoder.decodeUdpPacket(bytes)
            if (dec.decoded) {
                udpHitCount++
                udpDecodedMap[seq] = dec
                val pinTag = dec.cmd?.let { pins[it] }
                val action = PacketDecoder.classifyUdpAction(dec, dirStr, bytes.size, pinTag)
                newUdpDecoded.add(JSONObject().apply {
                    put("seq", seq)
                    put("timestamp", rawObj.optString("timestamp", ""))
                    put("channel", "udp")
                    put("direction", dirStr)
                    put("from", rawObj.optString("from", ""))
                    put("to", rawObj.optString("to", ""))
                    put("length", bytes.size)
                    put("packet_hex", hex)
                    put("cmd", dec.cmd)
                    put("cmd_name", dec.cmdName)
                    put("action_category", action.category)
                    put("action_tag", action.tag)
                    put("layout", dec.layout)
                    dec.sendOption?.let { put("send_option", it) }
                    dec.orderId?.let { put("order_id", it) }
                    dec.flags?.let { put("flags", it) }
                    put("encrypted", dec.encrypted)
                    put("crc7_ok", dec.crc7Ok)
                    put("method", dec.method)
                    dec.plainBytes?.let { put("plain_hex", it.toHexPreview(2048)) }
                    if (!dec.plainText.isNullOrBlank()) put("plain_text", dec.plainText)
                    if (dec.tree.isNotEmpty()) put("protobuf", PacketDecoder.protobufTreeToJson(dec.tree))
                })
            }
        }
        if (newUdpDecoded.isNotEmpty()) {
            logStorage.replaceEntries(LogStorage.UDP_DECODED_FILE, newUdpDecoded)
        }

        // 3. Update live CaptureBus events in-place so Lobby TCP & UDP rows show newly decoded Protobufs immediately
        CaptureBus.updateRecentLogs { current ->
            current.map { ev ->
                when (ev.protocol) {
                    ProtocolType.TCP -> {
                        val bytes = runCatching {
                            val src = ev.wireHex.ifBlank { ev.hexPreview }
                            if (src.length >= 4 && src.length % 2 == 0) PacketDecoder.hexToBytes(src) else null
                        }.getOrNull()
                        val dec = tcpDecodedMap[ev.seq] ?: bytes?.let { PacketDecoder.decodeTcpFrame(it) }
                        if (dec != null && (dec.tree.isNotEmpty() || !dec.plainText.isNullOrBlank())) {
                            ev.copy(
                                decodedMethod = dec.method ?: ev.decodedMethod,
                                decryptedHex = dec.plainBytes?.toHexPreview(4096) ?: ev.decryptedHex,
                                asciiPreview = dec.plainText?.take(240) ?: ev.asciiPreview,
                                protobufTree = dec.tree.ifEmpty { ev.protobufTree },
                                actionCategory = "LOBBY",
                                actionTag = if (dec.tree.isNotEmpty()) "LOBBY_PROTO" else ev.actionTag
                            )
                        } else ev
                    }
                    ProtocolType.UDP -> {
                        val bytes = runCatching {
                            val src = ev.wireHex.ifBlank { ev.hexPreview }
                            if (src.length >= 16 && src.length % 2 == 0) PacketDecoder.hexToBytes(src) else null
                        }.getOrNull()
                        val dec = udpDecodedMap[ev.seq] ?: bytes?.let { PacketDecoder.decodeUdpPacket(it) }
                        if (dec != null && dec.decoded) {
                            val pinTag = dec.cmd?.let { pins[it] }
                            val action = PacketDecoder.classifyUdpAction(dec, ev.direction.name, ev.lengthBytes, pinTag)
                            val ord = dec.orderId?.let { " #$it" } ?: ""
                            ev.copy(
                                decodedMethod = dec.method ?: ev.decodedMethod,
                                decryptedHex = dec.plainBytes?.toHexPreview(4096) ?: ev.decryptedHex,
                                cmdId = dec.cmd,
                                cmdName = dec.cmdName,
                                actionCategory = action.category,
                                actionTag = action.tag,
                                crc7Ok = dec.crc7Ok,
                                protobufTree = dec.tree.ifEmpty { ev.protobufTree },
                                summary = "UDP ${ev.direction} ${action.tag} ${dec.cmdName}$ord (${ev.lengthBytes}B)"
                            )
                        } else ev
                    }
                    else -> ev
                }
            }
        }

        // 4. Rebuild Packet_Categories.json & update stats
        logStorage.rebuildCategoriesFromEvents(CaptureBus.recentLogs.value)
        CaptureBus.updateStats { st ->
            st.copy(
                tcpDecodedCount = maxOf(st.tcpDecodedCount, tcpHitCount),
                udpDecodedCount = maxOf(st.udpDecodedCount, udpHitCount),
                activeSessionKeyHex = PacketDecoder.sessionKey?.toHexString()?.uppercase(Locale.US) ?: st.activeSessionKeyHex,
                activeUdpKeyHex = PacketDecoder.activeUdpKey?.toHexString()?.uppercase(Locale.US) ?: st.activeUdpKeyHex
            )
        }

        return RedecodeSummary(tcpHitCount, udpHitCount, keysHitCount)
    }

    fun refreshPinCategoriesInLogs(context: Context, logStorage: LogStorage) {
        val pins = PinManager.ensureLoaded(context)
        CaptureBus.updateRecentLogs { current ->
            current.map { ev ->
                if (ev.protocol == ProtocolType.UDP && ev.cmdId != null) {
                    val cat = ev.effectiveCategory(pins)
                    val tag = pins[ev.cmdId] ?: ev.actionTag ?: cat
                    ev.copy(actionCategory = cat, actionTag = tag)
                } else ev
            }
        }
        logStorage.rebuildCategoriesFromEvents(CaptureBus.recentLogs.value)
    }
}
