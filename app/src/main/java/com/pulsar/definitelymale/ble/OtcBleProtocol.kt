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

    fun buildTbtFrame(
        maneuverOpcode: Byte,
        roundaboutExit: Byte = 1,
        nextTurnMeters: Int,
        totalMeters: Int,
        etaHour: Int,
        etaMin: Int,
        isPm: Boolean,
        streetName: String
    ): ByteArray {
        val buf = ByteBuffer.allocate(48).order(ByteOrder.BIG_ENDIAN)
        buf.put(byteArrayOf(0x00, 0x00, 0x00, 0x00))
        buf.put(maneuverOpcode)
        buf.put(roundaboutExit)
        buf.putInt(nextTurnMeters)
        buf.putInt(totalMeters)
        buf.put(etaHour.toByte())
        buf.put(etaMin.toByte())
        buf.put(if (isPm) 1.toByte() else 0.toByte())
        buf.put(streetName.take(30).toByteArray(Charsets.US_ASCII))
        return buf.array()
    }
}
