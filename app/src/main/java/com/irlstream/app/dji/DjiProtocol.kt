package com.irlstream.app.dji

import java.io.ByteArrayOutputStream

// Port of Moblin's DJI camera protocol (Moblin/Integrations/Dji, MIT, see THIRD_PARTY_NOTICES.txt).

enum class DjiModel(val label: String) {
    OSMO_ACTION_2("Osmo Action 2"),
    OSMO_ACTION_3("Osmo Action 3"),
    OSMO_ACTION_4("Osmo Action 4"),
    OSMO_ACTION_5_PRO("Osmo Action 5 Pro"),
    OSMO_360("Osmo 360"),
    OSMO_ACTION_6("Osmo Action 6"),
    OSMO_POCKET_3("Osmo Pocket 3"),
    OSMO_POCKET_4("Osmo Pocket 4"),
    OSMO_POCKET_4_PRO("Osmo Pocket 4 Pro"),
    UNKNOWN("DJI camera");

    val hasStabilizationSetting: Boolean
        get() = this in setOf(OSMO_ACTION_4, OSMO_ACTION_5_PRO, OSMO_360, OSMO_ACTION_6)

    /** Models that need the extra "confirm start" message (Moblin: hasNewProtocol). */
    val needsConfirmStart: Boolean
        get() = this in setOf(OSMO_ACTION_5_PRO, OSMO_360, OSMO_ACTION_6)

    companion object {
        /** DJI Technology Co. and Xtra Ltd. Bluetooth company ids. */
        val COMPANY_IDS = intArrayOf(0x08AA, 0xF7AA)

        /** [data] is the manufacturer data after the 2-byte company id (as Android hands it out). */
        fun fromManufacturerData(data: ByteArray): DjiModel {
            if (data.size < 2) return UNKNOWN
            return when ((data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)) {
                0x0010 -> OSMO_ACTION_2
                0x0012 -> OSMO_ACTION_3
                0x0014 -> OSMO_ACTION_4
                0x0015 -> OSMO_ACTION_5_PRO
                0x0017 -> OSMO_360
                0x0018 -> OSMO_ACTION_6
                0x0020 -> OSMO_POCKET_3
                0x0021 -> OSMO_POCKET_4
                0x0000 -> if (data.size >= 12 && data[10] == 0xDA.toByte() && data[11] == 0.toByte()) OSMO_POCKET_4_PRO else UNKNOWN
                else -> UNKNOWN
            }
        }
    }
}

enum class DjiStabilization(val label: String, val code: Int) {
    OFF("Off", 0),
    ROCK_STEADY("RockSteady", 1),
    ROCK_STEADY_PLUS("RockSteady+", 3),
    HORIZON_BALANCING("HorizonBalancing", 4),
    HORIZON_STEADY("HorizonSteady", 2),
}

class DjiMessage(val target: Int, val id: Int, val type: Int, val payload: ByteArray) {
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x55)
        out.write(13 + payload.size)
        out.write(0x04)
        out.write(crc8(out.toByteArray()))
        le16(out, target)
        le16(out, id)
        out.write(type and 0xff); out.write((type shr 8) and 0xff); out.write((type shr 16) and 0xff)
        out.write(payload)
        le16(out, crc16(out.toByteArray()))
        return out.toByteArray()
    }

    override fun toString() = "target=%04x id=%04x type=%06x payload=%s".format(target, id, type, payload.hex())

    companion object {
        fun decode(d: ByteArray): DjiMessage? {
            if (d.size < 13 || d[0] != 0x55.toByte() || (d[1].toInt() and 0xff) != d.size || d[2] != 0x04.toByte()) return null
            if ((d[3].toInt() and 0xff) != crc8(d.copyOfRange(0, 3))) return null
            val crc = u16(d, d.size - 2)
            if (crc != crc16(d.copyOfRange(0, d.size - 2))) return null
            val type = (d[8].toInt() and 0xff) or ((d[9].toInt() and 0xff) shl 8) or ((d[10].toInt() and 0xff) shl 16)
            return DjiMessage(u16(d, 4), u16(d, 6), type, d.copyOfRange(11, d.size - 2))
        }

        private fun u16(d: ByteArray, i: Int) = (d[i].toInt() and 0xff) or ((d[i + 1].toInt() and 0xff) shl 8)
        private fun le16(o: ByteArrayOutputStream, v: Int) { o.write(v and 0xff); o.write((v shr 8) and 0xff) }

        /** CRC-8, poly 0x31 reflected, init 0xEE (0x77 in reflected form): same as DJI DUML. */
        fun crc8(data: ByteArray): Int {
            var crc = 0x77
            for (b in data) {
                crc = crc xor (b.toInt() and 0xff)
                repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8C else crc ushr 1 }
            }
            return crc and 0xff
        }

        /** CRC-16, poly 0x1021 reflected, init 0x496C (0x3692 in reflected form): same as DJI DUML. */
        fun crc16(data: ByteArray): Int {
            var crc = 0x3692
            for (b in data) {
                crc = crc xor (b.toInt() and 0xff)
                repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8408 else crc ushr 1 }
            }
            return crc and 0xffff
        }
    }
}

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

object DjiPayloads {
    private val PAIR_PREFIX = byteArrayOf(
        0x20, 0x32, 0x38, 0x34, 0x61, 0x65, 0x35, 0x62, 0x38, 0x64, 0x37, 0x36, 0x62, 0x33, 0x33, 0x37,
        0x35, 0x61, 0x30, 0x34, 0x61, 0x36, 0x34, 0x31, 0x37, 0x61, 0x64, 0x37, 0x31, 0x62, 0x65, 0x61, 0x33,
    )

    private fun packString(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf(b.size.toByte()) + b
    }

    private fun packUrl(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf(b.size.toByte(), 0) + b
    }

    fun pair(pin: String) = PAIR_PREFIX + packString(pin)

    val preparingToLivestream = byteArrayOf(0x1A)

    fun setupWifi(ssid: String, password: String) = packString(ssid) + packString(password)

    fun configure(stabilization: DjiStabilization, oa5: Boolean) =
        byteArrayOf(0x01, 0x01, if (oa5) 0x1A else 0x08, 0x00, 0x01, stabilization.code.toByte())

    val confirmStartStreaming = byteArrayOf(0x01, 0x01, 0x1A, 0x00, 0x01, 0x01)
    val stopStreaming = byteArrayOf(0x01, 0x01, 0x1A, 0x00, 0x01, 0x02)

    private fun resolutionCode(height: Int): Int = when (height) {
        480 -> 0x47
        720 -> 0x04
        else -> 0x0A
    }

    /**
     * 25 = 2 and 30 = 3 as in Moblin. Tested on an Osmo Action 4 (2026-12-12): codes 0, 1, 3-5 and 7-10 all
     * stream at 30 fps at 1080p and 720p, while 2 and 6 make the camera hang at "preparing". Its live stream is
     * capped at 30 fps, so the app only offers 30.
     */
    private fun fpsCode(fps: Int): Int = when (fps) {
        25 -> 2
        else -> 3
    }

    fun startStreaming(url: String, height: Int, fps: Int, bitrateKbps: Int): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(resolutionCode(height))
        body.write(bitrateKbps and 0xff); body.write((bitrateKbps shr 8) and 0xff)
        body.write(0x02); body.write(0x00)
        body.write(fpsCode(fps))
        body.write(byteArrayOf(0, 0, 0))
        body.write(packUrl(url))
        val b = body.toByteArray()
        return byteArrayOf(0x00, (b.size and 0xff).toByte(), (b.size shr 8).toByte()) + b
    }

    /** Newer cameras (Osmo Action 6, Pocket 4) take the URL inside a small JSON document. */
    fun startStreaming2(url: String, height: Int, fps: Int, bitrateKbps: Int, model: DjiModel): ByteArray {
        val json = org.json.JSONObject()
            .put("codec", "AVC")
            .put("EnhancedRTMP", false)
            .put("supportStopLive", false)
            .put("watermark", 0)
            .put("rtmpAddress", url)
            .put("orientation", "landscape")
            .toString().replace("\\/", "/").toByteArray(Charsets.UTF_8)
        val middle = if (model == DjiModel.OSMO_ACTION_6) byteArrayOf(0xFE.toByte(), 0x00) else byteArrayOf(0x02, 0x01)
        val body = ByteArrayOutputStream()
        body.write(resolutionCode(height))
        body.write(bitrateKbps and 0xff); body.write((bitrateKbps shr 8) and 0xff)
        body.write(middle)
        body.write(fpsCode(fps))
        body.write(byteArrayOf(0, 0, 0))
        body.write(json.size and 0xff); body.write((json.size shr 8) and 0xff)
        body.write(json)
        val b = body.toByteArray()
        return byteArrayOf(0x01, (b.size and 0xff).toByte(), (b.size shr 8).toByte()) + b
    }
}
