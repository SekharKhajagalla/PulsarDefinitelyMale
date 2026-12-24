package com.pulsar.definitelymale.ble

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

object OtcBleProtocol {
    val SERVICE_UUID: UUID = UUID.fromString("0010676e-6972-6565-6e69-676e4543544f")
    val TBT_NAV_UUID: UUID = UUID.fromString("0110676e-6972-6565-6e69-676e4543544f")
    val TELEMETRY_UUID: UUID = UUID.fromString("0210676e-6972-6565-6e69-676e4543544f")
    val MISSED_CALL_UUID: UUID = UUID.fromString("0310676e-6972-6565-6e69-676e4543544f")
    val ALERTS_UUID: UUID = UUID.fromString("0410676e-6972-6565-6e69-676e4543544f")
    val BUTTONS_UUID: UUID = UUID.fromString("0a10676e-6972-6565-6e69-676e4543544f")

    private fun asciiBytes(text: String, maxLen: Int): ByteArray {
        val clean = text.replace(Regex("[^\\x20-\\x7E]"), "").take(maxLen)
        return clean.toByteArray(Charsets.US_ASCII)
    }

    /**
     * 0110 - Turn-by-Turn Navigation (48 bytes)
     */
    fun buildTbtFrame(
        maneuverOpcode: Int,
        nextTurnMeters: Int,
        totalMeters: Int,
        etaHour: Int,
        etaMin: Int,
        isPm: Boolean,
        streetName: String
    ): ByteArray {
        val buf = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(maneuverOpcode.toByte())
        buf.putInt(nextTurnMeters.coerceAtLeast(0))
        buf.putInt(totalMeters.coerceAtLeast(0))
        buf.put((etaHour and 0xFF).toByte())
        buf.put((etaMin and 0xFF).toByte())
        buf.put(if (isPm) 1.toByte() else 0.toByte())
        val nameBytes = asciiBytes(streetName, 36)
        buf.put(nameBytes)
        return buf.array()
    }

    /**
     * 0210 - General Telemetry Heartbeat (89 bytes)
     * Mapped from live PULSAR9779 tests:
     *  byte[1] = active call / duration state (0 = idle, 3 = active call + timer)
     *  byte[2] = signal tower bars (0..4)
     *  byte[3] = battery bars (0..4)
     *  byte[4] = incoming call icon blink (0 = off, 3 = blink)
     */
    fun buildTelemetryFrame(
        batteryPct: Int,
        signalBars: Int,
        isCallActive: Boolean,
        callerName: String
    ): ByteArray {
        val frame = ByteArray(89)
        val batteryBars = when {
            batteryPct >= 80 -> 4
            batteryPct >= 55 -> 3
            batteryPct >= 30 -> 2
            batteryPct >= 10 -> 1
            else -> 0
        }

        frame[0] = 0x01.toByte()
        frame[1] = if (isCallActive) 0x03.toByte() else 0x00.toByte()
        frame[2] = signalBars.coerceIn(0, 4).toByte()
        frame[3] = batteryBars.coerceIn(0, 4).toByte()
        frame[4] = if (isCallActive) 0x03.toByte() else 0x00.toByte()

        if (isCallActive && callerName.isNotBlank()) {
            val callerBytes = asciiBytes(callerName, 32)
            System.arraycopy(callerBytes, 0, frame, 5, callerBytes.size)
        }
        return frame
    }

    /**
     * 0310 - Missed Call Count (4 bytes)
     */
    fun buildMissedCallFrame(count: Int): ByteArray {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(count.coerceAtLeast(0))
            .array()
    }

    /**
     * 0410 - Notification Alert Frame (48 bytes)
     * Type codes: 0x01 = CALL, 0x02 = SMS, 0x03 = WHATSAPP
     */
    fun buildAlertFrame(type: String, title: String, text: String): ByteArray {
        val frame = ByteArray(48)
        frame[0] = when (type.uppercase()) {
            "CALL" -> 0x01.toByte()
            "SMS" -> 0x02.toByte()
            "WHATSAPP" -> 0x03.toByte()
            else -> 0x04.toByte()
        }
        val titleBytes = asciiBytes(title, 18)
        val textBytes = asciiBytes(text, 26)
        System.arraycopy(titleBytes, 0, frame, 1, titleBytes.size)
        System.arraycopy(textBytes, 0, frame, 20, textBytes.size)
        return frame
    }
}
