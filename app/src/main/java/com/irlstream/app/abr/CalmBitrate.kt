package com.irlstream.app.abr

/**
 * Lowers the encoder's bitrate while the picture hardly changes (blackout, a still scene). The encoder saves up what
 * it does not use and spends it at about five times its bitrate when things move again: measured on a Pixel 10 Pro,
 * 30 Mbit/s for five seconds with a 6 Mbit/s target, far too much for a mobile connection. At a fifth of the target
 * that burst is just the target; the full bitrate follows when the savings are spent.
 */
class CalmBitrate(private val apply: (Int) -> Unit) {
    private enum class State { NORMAL, CALM, SPENDING }

    private var state = State.NORMAL
    private var target = 0
    private var applied = 0
    private var quietReports = 0

    /** The video bitrate that adaptive bitrate (or the settings) wants, in bit/s. */
    fun setTarget(bitrate: Int) {
        target = bitrate
        send()
    }

    /** What the video really took in the last second, in bit/s. */
    fun onMeasured(bitrate: Int) {
        when (state) {
            State.NORMAL -> {
                quietReports = if (bitrate < target / 20) quietReports + 1 else 0
                if (quietReports >= 2) state = State.CALM
            }
            // Things may have started moving only at the end of this second, so judge from the next one on.
            State.CALM -> if (bitrate > target / 10) state = State.SPENDING
            State.SPENDING -> if (bitrate < target / 2) normal()
        }
        send()
    }

    /** After connecting (again): the encoder may have started with an older bitrate, so tell it whatever it had. */
    fun onConnected() {
        applied = 0
        normal()
        send()
    }

    private fun normal() {
        state = State.NORMAL
        quietReports = 0
    }

    private fun send() {
        val bitrate = if (state == State.NORMAL) target else target / 5
        if (bitrate <= 0 || bitrate == applied) return
        applied = bitrate
        apply(bitrate)
    }
}
