package com.packetshield.vpncapture.decoder

import com.packetshield.vpncapture.CaptureConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class Classification(
    val category: String,
    val actionTag: String,
    val packetRole: String,
    val labelSource: String
)

data class UdpDecoded(
    val decoded: Boolean,
    val cmd: Int?,
    val cmdName: String?,
    val type: String?,
    val layout: String?,
    val sendOption: Int?,
    val orderId: Int?,
    val flags: Int?,
    val extId: Int?,
    val encrypted: Boolean,
    val crc7Ok: Boolean,
    val plainHex: String?,
    val protobufTree: JSONArray?,
    val error: String?
)

data class TcpDecoded(
    val decode: String?,
    val plainHex: String?,
    val protobufFlat: JSONObject?,
    val protobufTree: JSONArray?,
    val meta: JSONObject?
)

object ProtocolDecoder {
    private val CRC7_TABLE = intArrayOf(
        0, 9, 18, 27, 36, 45, 54, 63, 72, 65, 90, 83, 108, 101, 126, 119, 25, 16, 11, 2, 61, 52, 47, 38,
        81, 88, 67, 74, 117, 124, 103, 110, 50, 59, 32, 41, 22, 31, 4, 13, 122, 115, 104, 97, 94, 87, 76, 69,
        43, 34, 57, 48, 15, 6, 29, 20, 99, 106, 113, 120, 71, 78, 85, 92, 100, 109, 118, 127, 64, 73, 82, 91,
        44, 37, 62, 55, 8, 1, 26, 19, 125, 116, 111, 102, 89, 80, 75, 66, 53, 60, 39, 46, 17, 24, 3, 10,
        86, 95, 68, 77, 114, 123, 96, 105, 30, 23, 12, 5, 58, 51, 40, 33, 79, 70, 93, 84, 107, 98, 121, 112,
        7, 14, 21, 28, 35, 42, 49, 56, 65, 72, 83, 90, 101, 108, 119, 126, 9, 0, 27, 18, 45, 36, 63, 54,
        88, 81, 74, 67, 124, 117, 110, 103, 16, 25, 2, 11, 52, 61, 38, 47, 115, 122, 97, 104, 87, 94, 69, 76,
        59, 50, 41, 32, 31, 22, 13, 4, 106, 99, 120, 113, 78, 71, 92, 85, 34, 43, 48, 57, 6, 15, 20, 29,
        37, 44, 55, 62, 1, 8, 19, 26, 109, 100, 127, 118, 73, 64, 91, 82, 60, 53, 46, 39, 24, 17, 10, 3,
        116, 125, 102, 111, 80, 89, 66, 75, 23, 30, 5, 12, 51, 58, 33, 40, 95, 86, 77, 68, 123, 114, 105, 96,
        14, 7, 28, 21, 42, 35, 56, 49, 70, 79, 84, 93, 98, 107, 112, 121
    )

    private const val TEA_DELTA = 0x9E3779B9L
    private const val TEA_ROUNDS = 16
    private val FIELD_SIZES = intArrayOf(1, 2, 2, 1, 2)
    private val ALL_LAYOUTS = buildLayouts()

    @Volatile var sessionAesKey: ByteArray? = null
    @Volatile var sessionAesIv: ByteArray? = null
    @Volatile var udpTeaKey: ByteArray? = null
    @Volatile var udpMask: String? = null
    val customUdpLabels = ConcurrentHashMap<Int, Classification>()

    private val CONFIRMED_UDP = mapOf(
        1 to Classification("MATCH_CONTROL", "HELLO", "RUDP match session handshake (HELLO)", "confirmed"),
        2 to Classification("KEEPALIVE", "ACK", "RUDP delivery acknowledgment (ACK)", "confirmed"),
        3 to Classification("KEEPALIVE", "PING", "UDP heartbeat / RTT ping", "confirmed"),
        5 to Classification("MATCH_CONTROL", "SESSION_BIND", "UDP session/endpoint bind frame", "confirmed"),
        100 to Classification("MATCH_CONTROL", "MATCH_INIT", "Initial match & player roster state", "confirmed"),
        101 to Classification("ZONE_STATE", "SERVER_STATE", "Match server & safe-zone update", "confirmed"),
        447 to Classification("MATCH_CONTROL", "MATCH_PROCESS", "Match join token verification", "confirmed"),
        448 to Classification("MATCH_CONTROL", "MATCH_LOADING", "Match loading & spawn readiness", "confirmed"),
        849 to Classification("GAME_STATE", "BULK_STATE", "Bulk snapshot state update", "confirmed"),
        2000 to Classification("KEEPALIVE", "SYNC_TICK", "Periodic clock synchronization", "confirmed"),
        2001 to Classification("MOVEMENT", "MOVE_SYNC", "Player movement & aim stream", "confirmed")
    )

    private val KNOWN_HTTP = mapOf(
        "/ver.php" to Classification("AUTH", "VERSION_CHECK", "Client version & region server lookup", "confirmed"),
        "/MajorLogin" to Classification("AUTH", "MAJOR_LOGIN", "Main account login (issues JWT + session AES keys)", "confirmed"),
        "/MajorRegister" to Classification("AUTH", "REGISTER", "New guest account registration", "confirmed"),
        "/GenerateNickname" to Classification("AUTH", "GEN_NICKNAME", "Generate random starter nickname", "confirmed"),
        "/ChooseNewbieChoice" to Classification("AUTH", "NEWBIE_CHOICE", "Initial experience-level onboarding choice", "confirmed"),
        "/GetLoginData" to Classification("AUTH", "LOGIN_ENDPOINTS", "Fetches Lobby TCP, Chat TCP & event URLs", "confirmed"),
        "/Ping" to Classification("KEEPALIVE", "HTTP_PING", "HTTP keepalive / latency ping", "confirmed"),
        "/LoginGetAccountInfo" to Classification("PROFILE", "ACCOUNT_INFO", "Full account data loaded at login", "confirmed"),
        "/LoginGetProfile" to Classification("PROFILE", "PROFILE_LOAD", "Basic player profile record", "confirmed"),
        "/GetPlayerPersonalShow" to Classification("PROFILE", "PROFILE_SHOW", "Profile showcase (bio, stats, badges)", "confirmed"),
        "/UpdateSocialBasicInfo" to Classification("PROFILE_BIO", "BIO_UPDATE", "Update profile signature / bio & social tags", "confirmed"),
        "/GetAvatarSkillOverWrite" to Classification("CHARACTER_SKILL", "SKILL_SLOTS", "Equipped character skill slot configuration", "confirmed"),
        "/GetPresetLoadoutInfo" to Classification("LOADOUT", "PRESET_LOADOUT", "Preset character/weapon loadout slots", "confirmed"),
        "/GetLoadoutSchemeDesc" to Classification("LOADOUT", "LOADOUT_CONFIG", "Loadout configuration metadata", "confirmed"),
        "/GetBackpack" to Classification("INVENTORY", "BACKPACK", "Owned vault / backpack items", "confirmed"),
        "/GetAccountCollectionCustomItems" to Classification("INVENTORY", "COLLECTIONS", "Custom collection & cosmetic items", "confirmed"),
        "/GetPetList" to Classification("CHARACTER_SKILL", "PET_LIST", "Owned pets and active pet skills", "confirmed"),
        "/GetFriend" to Classification("SOCIAL", "FRIEND_LIST", "In-game friends list", "confirmed"),
        "/GetFriendRequestList" to Classification("SOCIAL", "FRIEND_REQUESTS", "Pending incoming friend requests", "confirmed"),
        "/GetVisitors" to Classification("SOCIAL", "PROFILE_VISITORS", "Recent profile visitors list", "confirmed"),
        "/GetLikedRecord" to Classification("SOCIAL", "LIKES_RECORD", "Recent likes given/received", "confirmed"),
        "/GetMailList" to Classification("SOCIAL", "MAIL_LIST", "In-game mailbox messages", "confirmed"),
        "/GetBRRankingInfoEx" to Classification("RANK_STATS", "BR_RANK", "Battle Royale rank points & tier", "confirmed"),
        "/GetPlayerDailyRankingSummary" to Classification("RANK_STATS", "DAILY_BR_RANK", "Daily BR rank summary", "confirmed"),
        "/InitPlayerCSRankingInfoEx" to Classification("RANK_STATS", "CS_RANK", "Clash Squad rank points & tier", "confirmed"),
        "/GetWeaponExpInfo" to Classification("WEAPON", "WEAPON_EXP", "Weapon mastery XP data", "confirmed"),
        "/GetWeaponPowerLeaderboardInfo" to Classification("WEAPON", "WEAPON_GLORY", "Weapon glory leaderboard data", "confirmed"),
        "/GetCreditScoreInfo" to Classification("ACCOUNT_STATUS", "CREDIT_SCORE", "Account honor/credit score", "confirmed"),
        "/CheckHackBehavior" to Classification("TELEMETRY", "INTEGRITY_CHECK", "Client integrity check request", "confirmed"),
        "/ReportEventPushInfo" to Classification("TELEMETRY", "EVENT_REPORT", "Client telemetry/analytics report", "confirmed")
    )

    fun aesDecrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray? {
        if (data.size < 16 || data.size % 16 != 0) return null
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(data)
        } catch (_: Exception) { null }
    }

    fun crc7(buf: ByteArray, start: Int = 0): Int {
        var c = 0
        for (i in start until buf.size) {
            c = CRC7_TABLE[((2 * c) xor (buf[i].toInt() and 0xFF)) and 0xFF] and 0x7F
        }
        return c
    }

    private fun teaCbcDecrypt(body: ByteArray, key: ByteArray): ByteArray {
        val bb = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        val k = longArrayOf(bb.int.toLong() and 0xFFFFFFFFL, bb.int.toLong() and 0xFFFFFFFFL, bb.int.toLong() and 0xFFFFFFFFL, bb.int.toLong() and 0xFFFFFFFFL)
        val out = ByteArray(body.size)
        val prevC = ByteArray(8)
        val prevI = ByteArray(8)
        val x = ByteArray(8)
        val d = ByteArray(8)
        var i = 0
        while (i < body.size) {
            for (j in 0..7) x[j] = (body[i + j].toInt() xor prevI[j].toInt()).toByte()
            val xb = ByteBuffer.wrap(x).order(ByteOrder.LITTLE_ENDIAN)
            var v0 = xb.int.toLong() and 0xFFFFFFFFL
            var v1 = xb.int.toLong() and 0xFFFFFFFFL
            var s = (TEA_DELTA * TEA_ROUNDS) and 0xFFFFFFFFL
            repeat(TEA_ROUNDS) {
                v1 = (v1 - ((((v0 shl 4) + k[2]) and 0xFFFFFFFFL) xor ((v0 + s) and 0xFFFFFFFFL) xor (((v0 ushr 5) + k[3]) and 0xFFFFFFFFL))) and 0xFFFFFFFFL
                v0 = (v0 - ((((v1 shl 4) + k[0]) and 0xFFFFFFFFL) xor ((v1 + s) and 0xFFFFFFFFL) xor (((v1 ushr 5) + k[1]) and 0xFFFFFFFFL))) and 0xFFFFFFFFL
                s = (s - TEA_DELTA) and 0xFFFFFFFFL
            }
            ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).putInt(v0.toInt()).putInt(v1.toInt())
            for (j in 0..7) {
                out[i + j] = (d[j].toInt() xor prevC[j].toInt()).toByte()
                prevC[j] = body[i + j]
                prevI[j] = d[j]
            }
            i += 8
        }
        return out
    }

    private fun oicqUnpad(padded: ByteArray): ByteArray? {
        if (padded.size < 8) return null
        for (i in padded.size - 7 until padded.size) if (padded[i].toInt() != 0) return null
        val s = 3 + (padded[0].toInt() and 0x07)
        val e = padded.size - 7
        return if (s <= e) padded.copyOfRange(s, e) else null
    }

    private data class UdpHdr(val sendOption: Int, val cmd: Int, val orderId: Int?, val flags: Int, val length: Int, val headerLen: Int, val extId: Int?)

    private fun parseUdpHeader(data: ByteArray, layout: IntArray, k: Int): UdpHdr? {
        val v80 = ((k shl 8) or k) and 0xFFFF
        var off = 2
        var sendOpt = 0; var cmd = 0; var orderId: Int? = null; var flags = 0; var length = 0
        for (code in layout) {
            val sz = FIELD_SIZES[code]
            if (off + sz > data.size) return null
            val v = if (sz == 1) (data[off].toInt() and 0xFF) xor k else (((data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)) xor v80) and 0xFFFF
            when (code) { 0 -> sendOpt = v; 1 -> cmd = v; 2 -> orderId = v; 3 -> flags = v; 4 -> length = v }
            off += sz
        }
        if (flags > 7 || sendOpt > 7) return null
        val rem = data.size - off
        if (length == rem) return UdpHdr(sendOpt, cmd, orderId, flags, length, off, null)
        if ((sendOpt and 4) != 0 && rem >= 3) {
            val extId = (((data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)) xor v80) and 0xFFFF
            val extCnt = (data[off + 2].toInt() and 0xFF) xor k
            val extTotal = 3 + extCnt
            if (rem == extTotal + length) return UdpHdr(sendOpt, cmd, orderId, flags, length, off + extTotal, extId)
        }
        return null
    }

    fun decodeUdp(data: ByteArray): UdpDecoded {
        if (data.size < 8) return UdpDecoded(false, null, null, null, null, null, null, null, null, false, false, null, null, "too short")
        val crcOk = (data[1].toInt() and 0x7F) == crc7(data, 2)
        val key = udpTeaKey
        if (key != null && key.size == 16) {
            val k0 = key[0].toInt() and 0xFF
            for ((name, lay) in ALL_LAYOUTS) {
                val h = parseUdpHeader(data, lay, k0) ?: continue
                val body = data.copyOfRange(h.headerLen, data.size)
                val enc = (h.flags and 1) != 0
                val content = if (enc) {
                    if (body.size < 8 || body.size % 8 != 0) continue
                    oicqUnpad(teaCbcDecrypt(body, key)) ?: continue
                } else body
                val pb = if (isValidProtobuf(content)) decodeProtobufTree(content) else null
                return UdpDecoded(true, h.cmd, CONFIRMED_UDP[h.cmd]?.actionTag ?: "cmd_${h.cmd}", name, lay.joinToString(""), h.sendOption, h.orderId, h.flags, h.extId, enc, crcOk, toHex(content), pb, null)
            }
        }
        // Try OB56 static_udp_auth_aes on standalone UDP auth frames (raw / offset 2 / offset 8)
        for (off in intArrayOf(0, 2, 8)) {
            if (data.size - off >= 16 && (data.size - off) % 16 == 0) {
                val pt = aesDecrypt(data.copyOfRange(off, data.size), CaptureConfig.UDP_AUTH_AES_KEY, CaptureConfig.UDP_AUTH_AES_IV)
                if (pt != null && (isValidProtobuf(pt) || tryUtf8(pt) != null)) {
                    val pb = if (isValidProtobuf(pt)) decodeProtobufTree(pt) else null
                    return UdpDecoded(true, 5, "UDP_AUTH_AES", "UDP_AUTH_AES@$off", "raw", null, null, 1, null, true, crcOk, toHex(pt), pb, null)
                }
            }
        }
        // Fallback header XOR brute-force + OB56 static_udp_auth_aes on RUDP encrypted body
        for (k in 0..255) {
            for ((name, lay) in ALL_LAYOUTS) {
                val h = parseUdpHeader(data, lay, k) ?: continue
                val body = data.copyOfRange(h.headerLen, data.size)
                val enc = (h.flags and 1) != 0
                if (enc && body.size >= 16 && body.size % 16 == 0) {
                    val pt = aesDecrypt(body, CaptureConfig.UDP_AUTH_AES_KEY, CaptureConfig.UDP_AUTH_AES_IV)
                    if (pt != null && (isValidProtobuf(pt) || tryUtf8(pt) != null)) {
                        val pb = if (isValidProtobuf(pt)) decodeProtobufTree(pt) else null
                        return UdpDecoded(true, h.cmd, CONFIRMED_UDP[h.cmd]?.actionTag ?: "cmd_${h.cmd}", "$name+UDP_AUTH_AES", lay.joinToString(""), h.sendOption, h.orderId, h.flags, h.extId, true, crcOk, toHex(pt), pb, null)
                    }
                }
                if (!enc && isValidProtobuf(body)) {
                    return UdpDecoded(true, h.cmd, CONFIRMED_UDP[h.cmd]?.actionTag ?: "cmd_${h.cmd}", "$name(brute)", lay.joinToString(""), h.sendOption, h.orderId, h.flags, h.extId, false, crcOk, toHex(body), decodeProtobufTree(body), null)
                }
            }
        }
        return UdpDecoded(false, null, null, null, null, null, null, null, null, false, crcOk, null, null, "no layout matched")
    }

    fun classifyUdp(direction: String, dec: UdpDecoded, rawLen: Int): Classification {
        val cmd = dec.cmd ?: return Classification("UDP_RAW", "UNKNOWN_RAW", "Undecoded UDP datagram", "heuristic")
        customUdpLabels[cmd]?.let { return it }
        CONFIRMED_UDP[cmd]?.let {
            return if (cmd == 2001) {
                if (direction == "C2S") Classification("MOVEMENT", "C2S_MOVE", "Player movement / aim update", "confirmed")
                else Classification("MOVEMENT", "S2C_MOVE_SYNC", "Remote players position sync", "confirmed")
            } else it
        }
        return if (direction == "C2S") {
            if (dec.orderId != null || dec.encrypted) Classification("ACTION_CANDIDATE", "C2S_ACT_$cmd?", "Reliable C2S action (CMD $cmd)", "heuristic")
            else Classification("GAME_EVENT", "C2S_EVT_$cmd?", "C2S gameplay packet (CMD $cmd)", "heuristic")
        } else {
            Classification("GAME_EVENT", "S2C_EVT_$cmd?", "S2C match event (CMD $cmd)", "heuristic")
        }
    }

    fun drainTcpFrames(direction: String, buf: ByteArrayOutputStream): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var raw = buf.toByteArray()
        var pos = 0
        if (direction == "C2S") {
            while (raw.size - pos >= 2) {
                val msg = raw[pos].toInt() and 0xFF
                val proto = raw[pos + 1].toInt() and 0xFF
                if (proto != 0x19) { out.add(raw.copyOfRange(pos, raw.size)); pos = raw.size; break }
                if (msg == 0x02) { out.add(raw.copyOfRange(pos, pos + 2)); pos += 2; continue }
                if (raw.size - pos < 6) break
                val bl = ByteBuffer.wrap(raw, pos + 2, 4).order(ByteOrder.BIG_ENDIAN).int
                if (bl < 0 || bl > 262144) { out.add(raw.copyOfRange(pos, raw.size)); pos = raw.size; break }
                if (raw.size - pos < 6 + bl) break
                out.add(raw.copyOfRange(pos, pos + 6 + bl)); pos += 6 + bl
            }
        } else {
            while (raw.size - pos >= 5) {
                val bl = ByteBuffer.wrap(raw, pos + 1, 4).order(ByteOrder.BIG_ENDIAN).int
                if (bl < 0 || bl > 262144) { out.add(raw.copyOfRange(pos, raw.size)); pos = raw.size; break }
                if (raw.size - pos < 5 + bl) break
                out.add(raw.copyOfRange(pos, pos + 5 + bl)); pos += 5 + bl
            }
        }
        buf.reset()
        if (pos < raw.size) buf.write(raw, pos, raw.size - pos)
        return out
    }

    private val AUTH_FRAME_HEADERS = mapOf(
        0x84 to 22, 0x72 to 22, 0x6D to 22,
        0x80 to 18, 0x88 to 18, 0x7D to 18
    )

    @Volatile var onSessionKeysFound: ((ByteArray, ByteArray, String) -> Unit)? = null
    @Volatile var onUdpKeyFound: ((ByteArray, String, String, Long?) -> Unit)? = null

    fun decodeTcpFrame(direction: String, frame: ByteArray): TcpDecoded {
        if (direction == "C2S") {
            if (frame.size == 2 && frame[0] == 0x02.toByte() && frame[1] == 0x19.toByte()) return TcpDecoded("KEEPALIVE", null, null, null, null)
            val msg = frame[0].toInt() and 0xFF
            val hl = AUTH_FRAME_HEADERS[msg]
            if (frame.size >= 18 && frame[1] == 0x19.toByte() && hl != null && frame.size > hl) {
                val meta = JSONObject()
                val ct = frame.copyOfRange(hl, frame.size)
                val authTries = listOfNotNull(
                    sessionAesKey?.let { k -> sessionAesIv?.let { iv -> Triple("AUTH_SESSION", k, iv) } },
                    Triple("AUTH_UDP_AES", CaptureConfig.UDP_AUTH_AES_KEY, CaptureConfig.UDP_AUTH_AES_IV),
                    Triple("AUTH_OB56", CaptureConfig.STATIC_AES_KEY, CaptureConfig.STATIC_AES_IV),
                    Triple("AUTH_STATIC_TCP", CaptureConfig.STATIC_TCP_AES_KEY, CaptureConfig.STATIC_TCP_AES_IV)
                )
                for ((tag, k, iv) in authTries) {
                    val pt = aesDecrypt(ct, k, iv) ?: continue
                    val txt = tryUtf8(pt)
                    val isPb = isValidProtobuf(pt)
                    if ((txt != null && txt.startsWith("eyJ")) || isPb || txt != null) {
                        if (txt != null && txt.startsWith("eyJ")) meta.put("jwt", txt)
                        return TcpDecoded("$tag@$hl", toHex(pt), if (isPb) decodeProtoFlatJson(pt) else null, if (isPb) decodeProtobufTree(pt) else null, meta)
                    }
                }
                return TcpDecoded("AUTH_FRAME@$hl", null, null, null, meta)
            }
            if (frame.size >= 22 && frame[1] == 0x19.toByte()) {
                val ct = frame.copyOfRange(6, frame.size)
                val tries = listOfNotNull(
                    sessionAesKey?.let { k -> sessionAesIv?.let { iv -> Triple("SESSION", k, iv) } },
                    Triple("OB56_STATIC", CaptureConfig.STATIC_AES_KEY, CaptureConfig.STATIC_AES_IV),
                    Triple("STATIC_TCP", CaptureConfig.STATIC_TCP_AES_KEY, CaptureConfig.STATIC_TCP_AES_IV),
                    Triple("UDP_AUTH_AES", CaptureConfig.UDP_AUTH_AES_KEY, CaptureConfig.UDP_AUTH_AES_IV)
                )
                for ((tag, k, iv) in tries) {
                    val pt = aesDecrypt(ct, k, iv)
                    if (pt != null && isValidProtobuf(pt)) {
                        return TcpDecoded("$tag@6", toHex(pt), decodeProtoFlatJson(pt), decodeProtobufTree(pt), null)
                    }
                }
            }
        } else if (frame.size >= 5) {
            val body = frame.copyOfRange(5, frame.size)
            if (isValidProtobuf(body)) {
                val tree = decodeProtobufTree(body)
                val flat = decodeProtoFlatJson(body)
                val meta = if (frame[0] == 0x03.toByte() || frame[0] == 0x0E.toByte()) tryExtractUdpMatchInfo(tree) else null
                return TcpDecoded("PLAIN_0x${(frame[0].toInt() and 0xFF).toString(16).uppercase()}", toHex(body), flat, tree, meta)
            }
            val txt = tryUtf8(body)
            if (txt != null) {
                return TcpDecoded("TEXT", toHex(body), null, null, JSONObject().put("text", txt))
            }
        }
        return TcpDecoded(null, null, null, null, null)
    }

    fun classifyTcp(channel: String, direction: String, frame: ByteArray, dec: TcpDecoded): Classification {
        if (frame.isEmpty()) return Classification("TCP_RAW", "EMPTY", "Empty TCP chunk", "heuristic")
        if (frame.size == 2 && frame[0] == 0x02.toByte() && frame[1] == 0x19.toByte()) {
            return Classification("KEEPALIVE", "KEEPALIVE", "TCP 2-byte keepalive ping", "confirmed")
        }
        val b0 = frame[0].toInt() and 0xFF
        val flat = dec.protobufFlat
        if (direction == "C2S" && frame.size >= 2 && frame[1] == 0x19.toByte()) {
            return when (b0) {
                0x84, 0x72, 0x6D -> Classification("AUTH", "LOBBY_AUTH", "Lobby TCP login ticket (f22/f23 AES JWT)", "confirmed")
                0x80, 0x88, 0x7D -> Classification("AUTH", "CHAT_AUTH", "Chat TCP login ticket (f22/f23 AES JWT)", "confirmed")
                0x18 -> Classification("KEEPALIVE", "HEARTBEAT_SYNC", "Lobby session timestamp sync", "confirmed")
                0x03 -> {
                    val sub = flat?.optLong("1", -1L) ?: -1L
                    when (sub) {
                        7L -> Classification("MATCH_CONTROL", "MODE_LIST_REQ", "Request available game modes & maps", "confirmed")
                        1L -> Classification("MATCH_CONTROL", "MATCH_START", "Start matchmaking request", "confirmed")
                        else -> Classification("MATCH_CONTROL", "LOBBY_03_SUB_$sub", "Lobby matchmaking control (sub=$sub)", "heuristic")
                    }
                }
                0x0E -> Classification("MATCH_CONTROL", "ROOM_CFG_REQ", "Request custom room mode configuration", "confirmed")
                0x1D -> Classification("TELEMETRY", "CLIENT_HEARTBEAT", "Client telemetry / anti-cheat heartbeat block", "heuristic")
                0x28 -> Classification("TELEMETRY", "CLIENT_STATE_RPT", "Client lobby status / telemetry report", "heuristic")
                0x12 -> Classification("CHAT", "CHAT_SEND", "Chat channel request / message", "confirmed")
                0x1E -> Classification("CHAT", "CHAT_SYNC", "Chat session channel sync", "confirmed")
                else -> Classification("${channel.uppercase()}_TCP", "C2S_0X${b0.toString(16).uppercase()}", "C2S TCP frame (${frame.size}B)", "heuristic")
            }
        } else {
            val sub = flat?.optLong("4", -1L) ?: -1L
            return when {
                b0 == 0x03 && (sub == 5L || dec.meta?.has("udp_key_hex") == true) ->
                    Classification("MATCH_CONTROL", "MATCH_FOUND", "Match found — carries UDP server, key & mask", "confirmed")
                b0 == 0x03 && sub == 11L ->
                    Classification("MATCH_CONTROL", "QUEUE_ENTERED", "Server confirmed player entered queue", "confirmed")
                b0 == 0x03 && sub == 7L ->
                    Classification("MATCH_CONTROL", "MODE_LIST_RESP", "Server list of active game modes", "confirmed")
                b0 == 0x03 ->
                    Classification("MATCH_CONTROL", "MATCH_EVT_$sub", "Server matchmaking event (sub=$sub)", "heuristic")
                b0 == 0x1D ->
                    Classification("LOBBY_SYNC", if (frame.size > 4000) "MRPCS_CONFIG" else "SRV_1D_RESP", if (frame.size > 4000) "Server mrpcs live config bundle" else "Server telemetry/config response", if (frame.size > 4000) "confirmed" else "heuristic")
                b0 == 0x0E -> Classification("MATCH_CONTROL", "ROOM_CFG_RESP", "Server custom room configuration", "confirmed")
                b0 == 0x12 -> Classification("CHAT", "CHAT_RECV", "Incoming chat message / squad chat", "confirmed")
                b0 == 0x28 -> Classification("TELEMETRY", "STATE_RPT_ACK", "Server ack for lobby state report", "heuristic")
                dec.meta?.has("text") == true -> Classification("KEEPALIVE", "SRV_GREETING", "Server control token", "confirmed")
                else -> Classification("${channel.uppercase()}_TCP", "S2C_0X${b0.toString(16).uppercase()}", "S2C TCP frame (${frame.size}B)", "heuristic")
            }
        }
    }

    fun classifyHttp(method: String, pathOnly: String): Classification {
        KNOWN_HTTP[pathOnly]?.let { return it }
        val slug = pathOnly.trim('/').substringAfterLast('/').ifEmpty { "root" }
        val lower = slug.lowercase()
        val cat = when {
            listOf("skill", "avatar", "character", "pet").any { lower.contains(it) } -> "CHARACTER_SKILL"
            listOf("bio", "social", "profile", "personal", "nickname").any { lower.contains(it) } -> "PROFILE"
            listOf("weapon", "gun", "skin", "lab").any { lower.contains(it) } -> "WEAPON"
            listOf("loadout", "backpack", "clothes", "collection").any { lower.contains(it) } -> "INVENTORY"
            listOf("friend", "clan", "team", "chat", "mail", "visitor", "like").any { lower.contains(it) } -> "SOCIAL"
            listOf("rank", "leaderboard", "heroic", "stats").any { lower.contains(it) } -> "RANK_STATS"
            listOf("store", "shop", "gacha", "bundle", "pay", "vip").any { lower.contains(it) } -> "STORE"
            listOf("match", "mode", "room", "ugc").any { lower.contains(it) } -> "MATCH_CONTROL"
            else -> "HTTP_OTHER"
        }
        val words = slug.replace(Regex("""([a-z0-9])([A-Z])"""), "\$1 \$2").replace("_", " ").trim()
        val tag = slug.replace(Regex("""([a-z0-9])([A-Z])"""), "\$1_\$2").uppercase().take(28)
        return Classification(cat, tag, "$method: $words", "heuristic")
    }

    fun decompressHttpBody(raw: ByteArray, encoding: String): ByteArray {
        if (raw.isEmpty()) return raw
        val enc = encoding.lowercase()
        return try {
            when {
                enc.contains("gzip") || (raw.size >= 2 && raw[0] == 0x1F.toByte() && raw[1] == 0x8B.toByte()) ->
                    java.util.zip.GZIPInputStream(raw.inputStream()).readBytes()
                enc.contains("deflate") ->
                    java.util.zip.InflaterInputStream(raw.inputStream()).readBytes()
                else -> raw
            }
        } catch (_: Exception) { raw }
    }

    fun decodeHttpPayload(raw: ByteArray, isReq: Boolean, pathOnly: String): JSONObject? {
        if (raw.isEmpty()) return null
        val aesCandidates = listOf(
            Triple("OB56_AES", CaptureConfig.STATIC_AES_KEY, CaptureConfig.STATIC_AES_IV),
            Triple("STATIC_TCP_AES", CaptureConfig.STATIC_TCP_AES_KEY, CaptureConfig.STATIC_TCP_AES_IV),
            Triple("UDP_AUTH_AES", CaptureConfig.UDP_AUTH_AES_KEY, CaptureConfig.UDP_AUTH_AES_IV)
        )
        if (isReq) {
            var fallback: Pair<String, ByteArray>? = null
            for ((tag, k, iv) in aesCandidates) {
                val pt = aesDecrypt(raw, k, iv) ?: continue
                if (fallback == null) fallback = Pair(tag, pt)
                val isPb = isValidProtobuf(pt)
                if (isPb || tryUtf8(pt) != null) {
                    return JSONObject().apply {
                        put("encoding", tag)
                        put("plain_hex", toHex(pt))
                        if (isPb) put("protobuf_tree", decodeProtobufTree(pt))
                    }
                }
            }
            if (fallback != null) {
                return JSONObject().apply {
                    put("encoding", fallback.first)
                    put("plain_hex", toHex(fallback.second))
                }
            }
            return null
        }
        val cand = if (pathOnly.endsWith("/MajorLogin") && raw.size > 64) raw.copyOfRange(64, raw.size) else raw
        if (isValidProtobuf(cand)) {
            return JSONObject().apply {
                put("encoding", "protobuf")
                put("protobuf_tree", decodeProtobufTree(cand))
            }
        }
        for ((tag, k, iv) in aesCandidates) {
            val pt = aesDecrypt(raw, k, iv)
            if (pt != null && isValidProtobuf(pt)) {
                if (pathOnly.endsWith("/MajorLogin")) tryExtractMajorLoginKeys(pt)
                return JSONObject().apply {
                    put("encoding", "$tag+protobuf")
                    put("plain_hex", toHex(pt))
                    put("protobuf_tree", decodeProtobufTree(pt))
                }
            }
        }
        return null
    }

    fun tryExtractMajorLoginKeys(raw: ByteArray) {
        if (raw.size <= 32) return
        for (offStart in intArrayOf(64, 0)) {
            if (raw.size <= offStart) continue
            val blob = raw.copyOfRange(offStart, raw.size)
            var off = 0; var k: ByteArray? = null; var v: ByteArray? = null
            while (off < blob.size) {
                val tagR = readVarint(blob, off) ?: break; off = tagR.second
                val field = (tagR.first ushr 3).toInt(); val wire = (tagR.first and 7L).toInt()
                when (wire) {
                    0 -> { val vr = readVarint(blob, off) ?: break; off = vr.second }
                    1 -> off += 8
                    5 -> off += 4
                    2 -> {
                        val lr = readVarint(blob, off) ?: break; off = lr.second
                        val ln = lr.first.toInt()
                        if (off + ln > blob.size) break
                        if (field == 22 && ln == 16) k = blob.copyOfRange(off, off + 16)
                        if (field == 23 && ln == 16) v = blob.copyOfRange(off, off + 16)
                        off += ln
                    }
                    else -> break
                }
            }
            if (k != null && v != null) {
                sessionAesKey = k
                sessionAesIv = v
                onSessionKeysFound?.invoke(k, v, "parse@$offStart")
                return
            }
        }
    }

    private fun tryExtractUdpMatchInfo(tree: JSONArray?): JSONObject? {
        if (tree == null) return null
        var keyBytes: ByteArray? = null
        var keyHex: String? = null
        var maskStr: String? = null
        var serverStr: String? = null
        var matchId: Long? = null
        fun walk(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("type")
                val v = o.optString("value")
                val f = o.optInt("field", -1)
                if (t == "VARINT" && f == 1) {
                    val num = o.optLong("value", 0L)
                    if (num > 100000000000000L && matchId == null) matchId = num
                } else if (t == "STRING") {
                    if (Regex("""^[0-9a-fA-F]{32}$""").matches(v)) { keyBytes = hexToBytes(v); keyHex = v.uppercase() }
                    else if (Regex("""^[0-4]{5}$""").matches(v)) maskStr = v
                    else if (Regex("""^d{1,3}(.d{1,3}){3}:d{1,5}$""").matches(v)) serverStr = v
                } else if (t == "MESSAGE") {
                    o.optJSONArray("nested")?.let { walk(it) }
                }
            }
        }
        walk(tree)
        val kb = keyBytes; val ms = maskStr
        if (kb != null && ms != null) {
            udpTeaKey = kb
            udpMask = ms
            onUdpKeyFound?.invoke(kb, ms, serverStr ?: "?", matchId)
        }
        if (keyHex == null && serverStr == null && ms == null) return null
        return JSONObject().apply {
            if (serverStr != null) put("match_server", serverStr)
            if (keyHex != null) put("udp_key_hex", keyHex)
            if (ms != null) put("udp_mask", ms)
            if (matchId != null) put("match_id", matchId)
        }
    }

    private fun decodeProtoFlatJson(data: ByteArray): JSONObject {
        val obj = JSONObject()
        var off = 0
        while (off < data.size) {
            val tagR = readVarint(data, off) ?: break; off = tagR.second
            val field = (tagR.first ushr 3).toInt(); val wire = (tagR.first and 7L).toInt()
            if (field == 0) break
            when (wire) {
                0 -> { val vr = readVarint(data, off) ?: break; off = vr.second; obj.put(field.toString(), vr.first) }
                1 -> { if (off + 8 > data.size) break; obj.put(field.toString(), toHex(data.copyOfRange(off, off + 8))); off += 8 }
                5 -> { if (off + 4 > data.size) break; obj.put(field.toString(), toHex(data.copyOfRange(off, off + 4))); off += 4 }
                2 -> {
                    val lr = readVarint(data, off) ?: break; off = lr.second
                    val ln = lr.first.toInt()
                    if (off + ln > data.size) break
                    val sub = data.copyOfRange(off, off + ln); off += ln
                    obj.put(field.toString(), tryUtf8(sub) ?: toHex(sub))
                }
                else -> break
            }
        }
        return obj
    }

    data class ParsedHttpMessage(
        val method: String,
        val rawTarget: String,
        val pathOnly: String,
        val host: String,
        val status: Int,
        val body: ByteArray
    )

    fun drainHttpMessages(buf: ByteArrayOutputStream): List<ParsedHttpMessage> {
        val out = mutableListOf<ParsedHttpMessage>()
        var raw = buf.toByteArray()
        var pos = 0
        while (pos < raw.size) {
            val hdrEnd = indexOfHeaderEnd(raw, pos)
            if (hdrEnd < 0) break
            val hdrStr = String(raw, pos, hdrEnd - pos, Charsets.ISO_8859_1)
            val lines = hdrStr.split("\r\n")
            if (lines.isEmpty()) break
            val startParts = lines[0].split(" ")
            val isResp = startParts.getOrNull(0)?.startsWith("HTTP/") == true
            val method = if (isResp) "RESP" else (startParts.getOrNull(0)?.uppercase() ?: "GET")
            val rawTarget = if (isResp) "/" else (startParts.getOrNull(1) ?: "/")
            val status = if (isResp) (startParts.getOrNull(1)?.toIntOrNull() ?: 200) else 0

            var contentLen = -1
            var isChunked = false
            var host = ""
            var contentEnc = ""
            for (i in 1 until lines.size) {
                val cIdx = lines[i].indexOf(':')
                if (cIdx > 0) {
                    val k = lines[i].substring(0, cIdx).trim().lowercase()
                    val v = lines[i].substring(cIdx + 1).trim()
                    when (k) {
                        "content-length" -> contentLen = v.toIntOrNull() ?: -1
                        "transfer-encoding" -> if (v.lowercase().contains("chunked")) isChunked = true
                        "host" -> host = v.substringBefore(':')
                        "content-encoding" -> contentEnc = v
                    }
                }
            }

            val bodyStart = hdrEnd + 4
            val bodyBytes: ByteArray
            val nextPos: Int
            if (isChunked) {
                val chunkRes = tryReadChunkedBody(raw, bodyStart) ?: break
                bodyBytes = chunkRes.first
                nextPos = chunkRes.second
            } else if (contentLen >= 0) {
                if (raw.size - bodyStart < contentLen) break
                bodyBytes = raw.copyOfRange(bodyStart, bodyStart + contentLen)
                nextPos = bodyStart + contentLen
            } else {
                bodyBytes = ByteArray(0)
                nextPos = bodyStart
            }

            val decompressed = decompressHttpBody(bodyBytes, contentEnc)
            val pathOnly = rawTarget.substringBefore('?')
            out.add(ParsedHttpMessage(method, rawTarget, pathOnly, host, status, decompressed))
            pos = nextPos
        }
        buf.reset()
        if (pos < raw.size) buf.write(raw, pos, raw.size - pos)
        return out
    }

    private fun indexOfHeaderEnd(data: ByteArray, start: Int): Int {
        for (i in start..data.size - 4) {
            if (data[i] == 13.toByte() && data[i + 1] == 10.toByte() && data[i + 2] == 13.toByte() && data[i + 3] == 10.toByte()) {
                return i
            }
        }
        return -1
    }

    private fun tryReadChunkedBody(data: ByteArray, start: Int): Pair<ByteArray, Int>? {
        val out = ByteArrayOutputStream()
        var pos = start
        while (pos < data.size) {
            var lineEnd = -1
            for (i in pos until data.size - 1) {
                if (data[i] == 13.toByte() && data[i + 1] == 10.toByte()) { lineEnd = i; break }
            }
            if (lineEnd < 0) return null
            val szStr = String(data, pos, lineEnd - pos, Charsets.ISO_8859_1).substringBefore(';').trim()
            val sz = szStr.toIntOrNull(16) ?: return null
            pos = lineEnd + 2
            if (sz == 0) {
                if (pos + 2 > data.size) return null
                return Pair(out.toByteArray(), pos + 2)
            }
            if (pos + sz + 2 > data.size) return null
            out.write(data, pos, sz)
            pos += sz + 2
        }
        return null
    }

    fun looksLikeHttp(data: ByteArray): Boolean {
        if (data.size < 8) return false
        val s = String(data.copyOfRange(0, minOf(16, data.size)), Charsets.ISO_8859_1)
        return s.startsWith("GET ") || s.startsWith("POST ") || s.startsWith("PUT ") || s.startsWith("HEAD ") || s.startsWith("DELETE ") || s.startsWith("HTTP/1.")
    }

    fun extractTlsSni(data: ByteArray): String? {
        if (data.size < 43 || data[0] != 0x16.toByte() || data[5] != 0x01.toByte()) return null
        return try {
            var pos = 43
            if (pos >= data.size) return null
            val sessLen = data[pos].toInt() and 0xFF; pos += 1 + sessLen
            if (pos + 2 > data.size) return null
            val cipherLen = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF); pos += 2 + cipherLen
            if (pos >= data.size) return null
            val compLen = data[pos].toInt() and 0xFF; pos += 1 + compLen
            if (pos + 2 > data.size) return null
            val extEnd = pos + 2 + (((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF))
            pos += 2
            while (pos + 4 <= minOf(extEnd, data.size)) {
                val extType = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
                val extLen = ((data[pos + 2].toInt() and 0xFF) shl 8) or (data[pos + 3].toInt() and 0xFF)
                pos += 4
                if (extType == 0 && pos + 5 <= data.size) {
                    val nameLen = ((data[pos + 3].toInt() and 0xFF) shl 8) or (data[pos + 4].toInt() and 0xFF)
                    if (pos + 5 + nameLen <= data.size) return String(data, pos + 5, nameLen, Charsets.UTF_8)
                }
                pos += extLen
            }
            null
        } catch (_: Exception) { null }
    }

    fun isValidProtobuf(data: ByteArray): Boolean {
        if (data.size < 2) return false
        var off = 0
        while (off < data.size) {
            val tagR = readVarint(data, off) ?: return false; off = tagR.second
            val field = (tagR.first ushr 3).toInt(); val wire = (tagR.first and 7L).toInt()
            if (field == 0 || field > 50000) return false
            when (wire) {
                0 -> { val vr = readVarint(data, off) ?: return false; off = vr.second }
                1 -> off += 8
                5 -> off += 4
                2 -> { val lr = readVarint(data, off) ?: return false; off = lr.second + lr.first.toInt() }
                else -> return false
            }
            if (off > data.size) return false
        }
        return off == data.size
    }

    fun decodeProtobufTree(data: ByteArray, depth: Int = 0): JSONArray? {
        if (depth > 8 || data.isEmpty()) return null
        val arr = JSONArray()
        var off = 0
        while (off < data.size) {
            val tagR = readVarint(data, off) ?: return null; off = tagR.second
            val field = (tagR.first ushr 3).toInt(); val wire = (tagR.first and 7L).toInt()
            if (field == 0 || field > 50000) return null
            val obj = JSONObject().put("field", field)
            when (wire) {
                0 -> { val vr = readVarint(data, off) ?: return null; off = vr.second; obj.put("type", "VARINT").put("value", vr.first) }
                1 -> { if (off + 8 > data.size) return null; obj.put("type", "FIXED64").put("value", toHex(data.copyOfRange(off, off + 8))); off += 8 }
                5 -> { if (off + 4 > data.size) return null; obj.put("type", "FIXED32").put("value", toHex(data.copyOfRange(off, off + 4))); off += 4 }
                2 -> {
                    val lr = readVarint(data, off) ?: return null; off = lr.second
                    val ln = lr.first.toInt()
                    if (off + ln > data.size) return null
                    val sub = data.copyOfRange(off, off + ln); off += ln
                    val s = tryUtf8(sub)
                    if (s != null) obj.put("type", "STRING").put("value", s)
                    else if (isValidProtobuf(sub)) obj.put("type", "MESSAGE").put("nested", decodeProtobufTree(sub, depth + 1))
                    else obj.put("type", "BYTES").put("value", toHex(sub))
                }
                else -> return null
            }
            arr.put(obj)
        }
        return arr
    }

    private fun readVarint(d: ByteArray, o: Int): Pair<Long, Int>? {
        var r = 0L; var s = 0; var off = o
        while (off < d.size) {
            val b = d[off++].toInt() and 0xFF
            r = r or ((b.toLong() and 0x7FL) shl s)
            if ((b and 0x80) == 0) return Pair(r, off)
            s += 7; if (s > 63) return null
        }
        return null
    }

    private fun tryUtf8(b: ByteArray): String? {
        val s = String(b, Charsets.UTF_8)
        return if (s.all { it.code in 32..126 || it == '\n' || it == '\r' || it == '\t' }) s else null
    }

    fun toHex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
    fun hexToBytes(h: String): ByteArray = ByteArray(h.length / 2) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private fun buildLayouts(): List<Pair<String, IntArray>> {
        val res = mutableListOf<Pair<String, IntArray>>()
        fun perm(arr: List<Int>, acc: List<Int>, tag: String) {
            if (arr.isEmpty()) { res.add(Pair(tag, acc.toIntArray())); return }
            for (i in arr.indices) perm(arr.filterIndexed { idx, _ -> idx != i }, acc + arr[i], tag)
        }
        perm(listOf(0, 1, 2, 3, 4), emptyList(), "RUDP")
        perm(listOf(0, 1, 3, 4), emptyList(), "nonRUDP")
        return res
    }
}
