package com.pulsar.definitelymale.ble

import android.os.Build
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.round

enum class CallState(val value: Int) {
    NO_CALL(0),
    INCOMING_CALL(1),
    OUTGOING_CALL(2),
    ACTIVE_CALL(3),
    END_CALL(4)
}

enum class AlertType(val value: Byte) {
    SMS(1),
    WHATSAPP(2)
}

data class OtcControlFrame(
    val volumeToSet: Int,
    val dialSource: Int,
    val callAccept: Int,
    val callReject: Int,
    val callRejectWithSms: Int,
    val takeMeHome: Int,
    val resumeSong: Int,
    val pauseSong: Int,
    val skipToNext: Int,
    val skipToPrev: Int,
    val stopSong: Int,
    val missedCallGet: Int,
    val alertGet: Int,
    val launchMediaPlayer: Int,
    val selectPlaylistSongReq: Int,
    val selectedPlaylistSong: Int,
    val dialIndex: Int,
    val dialTxn: Int,
    val pagePlaylist: Int = 0,
    val newPlaylistReq: Int = 0
)

object OtcBleProtocol {
    val SERVICE_UUID: UUID = UUID.fromString("0010676e-6972-6565-6e69-676e4543544f")
    val TBT_NAV_UUID: UUID = UUID.fromString("0110676e-6972-6565-6e69-676e4543544f")
    val TELEMETRY_UUID: UUID = UUID.fromString("0210676e-6972-6565-6e69-676e4543544f")
    val MISSED_CALL_UUID: UUID = UUID.fromString("0310676e-6972-6565-6e69-676e4543544f")
    val ALERTS_UUID: UUID = UUID.fromString("0410676e-6972-6565-6e69-676e4543544f")
    val PLAYLIST_UUID: UUID = UUID.fromString("0510676e-6972-6565-6e69-676e4543544f")
    val MUSIC_INFO_UUID: UUID = UUID.fromString("0610676e-6972-6565-6e69-676e4543544f")
    val FAV_CONTACTS_UUID: UUID = UUID.fromString("0910676e-6972-6565-6e69-676e4543544f")
    val BUTTONS_UUID: UUID = UUID.fromString("0a10676e-6972-6565-6e69-676e4543544f")
    val RECENT_CALLS_UUID: UUID = UUID.fromString("0b10676e-6972-6565-6e69-676e4543544f")

    const val TBT_PACKET_SIZE = 48
    const val GENERAL_PACKET_SIZE = 89
    const val GENERAL_LEGACY_SIZE = 55
    const val ALERT_PACKET_SIZE = 44
    const val MISSED_CALL_PACKET_SIZE = 63

    private const val MAX_STREET_LEN = 31
    private const val MAX_NAME_LEN = 32
    private const val MAX_PHONE_LEN = 18

    private val heartbeatCounter = AtomicInteger(0)
    private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_PRINTABLE_ASCII_REGEX = Regex("[^\\x20-\\x7E]")

    private fun nextHeartbeatByte(): Byte =
        (heartbeatCounter.incrementAndGet() and 0xFF).toByte()

    private fun computeChecksum(buf: ByteArray, length: Int): Byte {
        var sum = 0
        for (i in 0 until length) {
            sum = (sum + (buf[i].toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    private fun transliterateAscii(input: String?): String {
        if (input.isNullOrBlank()) return ""
        val normalized = Normalizer.normalize(input, Normalizer.Form.NFD)
        return COMBINING_MARKS_REGEX.replace(normalized, "")
    }

    private fun sanitizeAscii(input: String?, maxLength: Int): String {
        if (input.isNullOrBlank()) return ""
        val cleaned = NON_PRINTABLE_ASCII_REGEX.replace(transliterateAscii(input), " ").trim()
        return if (cleaned.length > maxLength) cleaned.substring(0, maxLength) else cleaned
    }

    private fun sanitizePhone(phone: String?): String {
        if (phone.isNullOrBlank()) return ""
        val digits = phone.filter { it.isDigit() || it == '+' }
        return if (digits.length > MAX_PHONE_LEN) digits.substring(0, MAX_PHONE_LEN) else digits
    }

    /**
     * 0110 - Turn-by-Turn Navigation (48 bytes)
     */
    fun buildTbtFrame(
        type: Int = 1,
        maneuverIcon: Int,
        isAm: Boolean = true,
        stepMeters: Int,
        totalMeters: Int,
        etaHour: Int = 12,
        etaMinute: Int = 0,
        roundaboutExit: Int = 0,
        streetText: String? = null,
        takeMeHomeAck: Int = 0,
        isTft: Boolean = false
    ): ByteArray {
        val step = formatDistance(stepMeters.coerceAtLeast(0).toDouble())
        val total = formatDistance(totalMeters.coerceAtLeast(0).toDouble())

        var t = transliterateAscii(streetText)
            .replace(Regex("[^0-9a-zA-Z.]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (t.length > MAX_STREET_LEN) {
            t = t.substring(0, MAX_STREET_LEN - 1).trimEnd() + "."
        }

        val b = ByteArray(TBT_PACKET_SIZE)

        // Byte 0: type(bit0) | step-unit(bit4, 1=metres) | PM(bit7)
        var b0 = type and 0x01
        b0 = b0 or ((step[0].toInt() and 0x01) shl 4)
        b0 = b0 or ((if (isAm) 0 else 1) shl 7)
        b[0] = b0.toByte()

        // Byte 1: maneuver opcode (+32 enables blinking < 100m on monochrome LCD)
        var icon = maneuverIcon
        if (!isTft && type != 0 && stepMeters in 0..99 && icon > 0 && icon < 98) {
            icon += 32
        }
        b[1] = (icon and 0xFF).toByte()

        // Bytes 2-5: step distance (fLow, fHigh, iLow, iHigh)
        b[2] = step[4]
        b[3] = step[3]
        b[4] = step[2]
        b[5] = step[1]

        // Byte 6: ETA minute
        b[6] = (etaMinute.coerceIn(0, 59) and 0xFF).toByte()

        // Byte 7: ETA hour | (roundabout exit << 4)
        val validHour = if (type == 0) etaHour.coerceIn(0, 12) else if (etaHour in 1..12) etaHour else 12
        b[7] = ((validHour and 0x0F) or ((roundaboutExit.coerceIn(0, 15) and 0x0F) shl 4)).toByte()

        // Bytes 8-11: total distance (fLow, fHigh, iLow, iHigh)
        b[8] = total[4]
        b[9] = total[3]
        b[10] = total[2]
        b[11] = total[1]

        // Byte 12: total-unit(bit0) | gpsActive(bits2-3)
        val gpsActive = if (type == 0) 0 else 1
        b[12] = ((total[0].toInt() and 0x01) or (gpsActive shl 2)).toByte()

        b[13] = (takeMeHomeAck and 0xFF).toByte()

        if (t.isNotEmpty()) {
            val tb = t.toByteArray(StandardCharsets.US_ASCII)
            val n = tb.size.coerceAtMost(MAX_STREET_LEN)
            b[14] = n.toByte()
            System.arraycopy(tb, 0, b, 15, n)
        } else {
            b[14] = 0
        }

        b[46] = 0
        b[47] = computeChecksum(b, 47)
        return b
    }

    fun buildTbtStopFrame(takeMeHomeAck: Int = 0): ByteArray {
        val b = ByteArray(TBT_PACKET_SIZE)
        b[13] = (takeMeHomeAck and 0xFF).toByte()
        return b
    }

    private fun formatDistance(d: Double): ByteArray {
        val clamped = d.coerceAtLeast(0.0)
        val unit: Int
        val i: Int
        val frac: Int
        if (clamped < 999.5) {
            unit = 1
            i = round(clamped).toInt()
            frac = 0
        } else {
            unit = 0
            val totalHundredths = round((clamped / 1000.0) * 100.0).toInt()
            i = totalHundredths / 100
            frac = totalHundredths % 100
        }
        return byteArrayOf(
            unit.toByte(),
            ((i shr 8) and 0xFF).toByte(),
            (i and 0xFF).toByte(),
            ((frac shr 8) and 0xFF).toByte(),
            (frac and 0xFF).toByte()
        )
    }

    /**
     * 0210 - General Status Packet V2 (89 bytes)
     * Verified on PULSAR9779:
     *   batBars = 0 -> 1 point, 1 -> 2 points, 2 -> 4 points (full), 3 -> empty
     */
    fun buildGeneralPacketV2(
        batteryPercent: Int,
        volumeLevel: Int = 8,
        signalBars: Int = 4,
        callState: CallState = CallState.NO_CALL,
        callerName: String? = null,
        callAcceptAck: Int = 0,
        callRejectAck: Int = 0,
        callRejectSmsAck: Int = 0,
        missedCallCount: Int = 0,
        missedCallGetAck: Int = 0,
        callProgress: Int = 0,
        isHeadsetConnected: Boolean = false,
        isDndEnabled: Boolean = false,
        smsCount: Int = 0,
        alertsGetAck: Int = 0
    ): ByteArray {
        val counter = nextHeartbeatByte()
        val b = ByteArray(GENERAL_PACKET_SIZE)

        val headsetBit = if (isHeadsetConnected) 0x10 else 0
        b[0] = ((volumeLevel.coerceIn(0, 15) and 0x0F) or headsetBit or 0xC0).toByte()

        val batBars = when {
            batteryPercent >= 67 -> 2 // 4 points (Full)
            batteryPercent >= 34 -> 1 // 2 points (Medium)
            else -> 0                 // 1 point (Low)
        }
        val dndBit = if (isDndEnabled) 0x80 else 0
        b[1] = (dndBit or ((batBars and 0x03) shl 4) or (callState.value and 0x0F)).toByte()

        b[2] = (signalBars.coerceIn(0, 7) and 0x07).toByte()
        b[3] = 0

        b[4] = (callAcceptAck and 0xFF).toByte()
        b[5] = (callRejectAck and 0xFF).toByte()
        b[6] = (callRejectSmsAck and 0xFF).toByte()

        b[13] = missedCallCount.coerceIn(0, 255).toByte()
        b[14] = (missedCallGetAck and 0xFF).toByte()
        b[15] = smsCount.coerceIn(0, 255).toByte()
        b[16] = (alertsGetAck and 0xFF).toByte()

        val hasCaller = callState == CallState.INCOMING_CALL ||
            callState == CallState.ACTIVE_CALL ||
            callState == CallState.OUTGOING_CALL
        if (hasCaller && !callerName.isNullOrBlank()) {
            b[18] = 1
            var clean = sanitizeAscii(callerName, MAX_NAME_LEN)
            if (clean.isNotEmpty() && clean.length <= 6) {
                clean = "$clean   "
            }
            val bytes = clean.toByteArray(StandardCharsets.UTF_8)
            val len = bytes.size.coerceAtMost(MAX_NAME_LEN)
            System.arraycopy(bytes, 0, b, 20, len)
            b[19] = len.toByte()
        } else {
            b[18] = 0
        }

        b[52] = (callProgress and 0xFF).toByte()
        b[53] = ((callProgress shr 8) and 0xFF).toByte()
        b[54] = counter

        val model = sanitizeAscii(Build.MODEL ?: "Android", 32)
        val mBytes = model.toByteArray(StandardCharsets.UTF_8)
        val mLen = mBytes.size.coerceAtMost(32)
        b[55] = mLen.toByte()
        System.arraycopy(mBytes, 0, b, 56, mLen)

        b[88] = computeChecksum(b, 88)
        return b
    }

    /**
     * 0210 - Legacy General Status Packet (55 bytes)
     */
    fun buildGeneralPacketLegacy(
        batteryPercent: Int,
        volumeLevel: Int = 8,
        signalBars: Int = 4,
        callState: CallState = CallState.NO_CALL,
        callerName: String? = null,
        callRejectAck: Int = 0,
        callRejectSmsAck: Int = 0,
        missedCallCount: Int = 0,
        missedCallGetAck: Int = 0
    ): ByteArray {
        val counter = nextHeartbeatByte()
        val b = ByteArray(GENERAL_LEGACY_SIZE)

        b[0] = ((volumeLevel.coerceIn(0, 15) and 0x0F) or 0xC0).toByte()

        val batBars = when {
            batteryPercent >= 80 -> 4
            batteryPercent >= 60 -> 3
            batteryPercent >= 40 -> 2
            batteryPercent >= 20 -> 1
            else -> 0
        }
        b[1] = (((batBars and 0x07) shl 3) or (callState.value and 0x0F)).toByte()
        b[2] = (signalBars.coerceIn(0, 7) and 0x07).toByte()
        b[3] = if (callState == CallState.ACTIVE_CALL) 1 else 0
        b[4] = if (callState == CallState.ACTIVE_CALL) 0 else 1

        b[5] = (callRejectAck and 0xFF).toByte()
        b[6] = (callRejectSmsAck and 0xFF).toByte()
        b[13] = missedCallCount.coerceIn(0, 255).toByte()
        b[14] = (missedCallGetAck and 0xFF).toByte()
        b[17] = 0

        val hasCaller = callState == CallState.INCOMING_CALL ||
            callState == CallState.ACTIVE_CALL ||
            callState == CallState.OUTGOING_CALL
        if (hasCaller && !callerName.isNullOrBlank()) {
            b[18] = 1
            var clean = sanitizeAscii(callerName, 30)
            if (clean.isNotEmpty() && clean.length <= 6) {
                clean = "$clean   "
            }
            val bytes = clean.toByteArray(StandardCharsets.UTF_8)
            val len = bytes.size.coerceAtMost(30)
            System.arraycopy(bytes, 0, b, 21, len)
            b[20] = len.toByte()
        } else {
            b[18] = 0
        }

        b[53] = counter
        b[54] = computeChecksum(b, 54)
        return b
    }

    /**
     * 0410 - Notification Alert Frame (44 bytes)
     */
    fun buildAlertPacket(
        senderName: String,
        alertType: AlertType = AlertType.SMS
    ): ByteArray {
        val packet = ByteArray(ALERT_PACKET_SIZE)
        packet[0] = alertType.value

        val cleanName = sanitizeAscii(senderName, MAX_NAME_LEN)
        val nameBytes = cleanName.toByteArray(StandardCharsets.UTF_8)
        val nameLen = nameBytes.size.coerceAtMost(MAX_NAME_LEN)
        packet[1] = nameLen.toByte()
        System.arraycopy(nameBytes, 0, packet, 2, nameLen)

        val epochSec = System.currentTimeMillis() / 1000L
        packet[34] = ((epochSec shr 24) and 0xFF).toByte()
        packet[35] = ((epochSec shr 16) and 0xFF).toByte()
        packet[36] = ((epochSec shr 8) and 0xFF).toByte()
        packet[37] = (epochSec and 0xFF).toByte()
        return packet
    }

    /**
     * 0310 - Missed Call Packet (63 bytes)
     */
    fun buildMissedCallPacket(callerName: String, callerNumber: String): ByteArray {
        val packet = ByteArray(MISSED_CALL_PACKET_SIZE)
        packet[0] = 0x01

        val cleanName = sanitizeAscii(callerName, MAX_NAME_LEN)
        val nameBytes = cleanName.toByteArray(StandardCharsets.UTF_8)
        val nameLen = nameBytes.size.coerceAtMost(MAX_NAME_LEN)
        packet[1] = nameLen.toByte()
        System.arraycopy(nameBytes, 0, packet, 2, nameLen)

        val cleanPhone = sanitizePhone(callerNumber)
        val phoneBytes = cleanPhone.toByteArray(StandardCharsets.US_ASCII)
        val phoneLen = phoneBytes.size.coerceAtMost(MAX_PHONE_LEN)
        packet[34] = phoneLen.toByte()
        System.arraycopy(phoneBytes, 0, packet, 35, phoneLen)

        val epochSec = System.currentTimeMillis() / 1000L
        packet[53] = ((epochSec shr 24) and 0xFF).toByte()
        packet[54] = ((epochSec shr 16) and 0xFF).toByte()
        packet[55] = ((epochSec shr 8) and 0xFF).toByte()
        packet[56] = (epochSec and 0xFF).toByte()
        return packet
    }

    /**
     * 0a10 - Parse Handlebar/Switchgear Control Frame
     */
    fun parseControlFrame(b: ByteArray): OtcControlFrame? {
        if (b.size < 18) return null
        val b0 = b[0].toInt() and 0xFF
        val b4 = b[4].toInt() and 0xFF
        return OtcControlFrame(
            volumeToSet = b0 and 0x0F,
            dialSource = (b0 ushr 6) and 0x03,
            callAccept = b[1].toInt() and 0xFF,
            callReject = b[2].toInt() and 0xFF,
            callRejectWithSms = b[3].toInt() and 0xFF,
            takeMeHome = b[5].toInt() and 0xFF,
            resumeSong = b[6].toInt() and 0xFF,
            pauseSong = b[7].toInt() and 0xFF,
            skipToNext = b[8].toInt() and 0xFF,
            skipToPrev = b[9].toInt() and 0xFF,
            stopSong = b[10].toInt() and 0xFF,
            missedCallGet = b[11].toInt() and 0xFF,
            alertGet = b[12].toInt() and 0xFF,
            launchMediaPlayer = b[13].toInt() and 0xFF,
            selectPlaylistSongReq = b[14].toInt() and 0xFF,
            selectedPlaylistSong = b[15].toInt() and 0xFF,
            dialIndex = b[16].toInt() and 0xFF,
            dialTxn = b[17].toInt() and 0xFF,
            pagePlaylist = b4 and 0x3F,
            newPlaylistReq = (b4 ushr 6) and 0x03
        )
    }

    // =========================================================================
    // Compatibility Wrappers (for existing MainActivity.kt & BikeBleService.kt)
    // =========================================================================

    fun buildTbtFrame(
        maneuverOpcode: Int,
        nextTurnMeters: Int,
        totalMeters: Int,
        etaHour: Int,
        etaMin: Int,
        isPm: Boolean,
        streetName: String,
        roundaboutExit: Int = 1
    ): ByteArray {
        return buildTbtFrame(
            type = 1,
            maneuverIcon = maneuverOpcode,
            isAm = !isPm,
            stepMeters = nextTurnMeters,
            totalMeters = totalMeters,
            etaHour = etaHour,
            etaMinute = etaMin,
            roundaboutExit = roundaboutExit,
            streetText = streetName
        )
    }

    fun buildTelemetryFrame(
        batteryBars: Int,
        signalBars: Int,
        callMode: Int, // 0 = IDLE, 1 = RINGING, 2 = LIFTED/ACTIVE
        callerName: String,
        callerOffset: Int = 5
    ): ByteArray {
        val state = when (callMode) {
            1 -> CallState.INCOMING_CALL
            2 -> CallState.ACTIVE_CALL
            else -> CallState.NO_CALL
        }
        val batPercent = (batteryBars.coerceIn(0, 4) * 25)
        return buildGeneralPacketV2(
            batteryPercent = batPercent,
            signalBars = signalBars,
            callState = state,
            callerName = callerName.ifBlank { null }
        )
    }

    fun buildAlertFrame(type: String, title: String, text: String): ByteArray {
        // Send AlertType.SMS (1) for both SMS and WhatsApp so monochrome LCD lights the envelope icon
        return buildAlertPacket(
            senderName = title.ifBlank { text },
            alertType = AlertType.SMS
        )
    }
}
