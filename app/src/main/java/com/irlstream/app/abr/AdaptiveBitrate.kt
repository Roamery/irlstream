package com.irlstream.app.abr

/**
 * Adaptive bitrate for SRT/SRTLA, adapted from Moblin's "Fight" algorithm (MIT, Erik Moqvist).
 *
 * Call [update] every 200 ms while live. It keeps a ceiling ([maximumBitrate]) that creeps up while
 * RTT and packets-in-flight are calm and is cut quickly when they rise. The bitrate actually sent to
 * the encoder is the ceiling scaled down by how far packets-in-flight is spiking right now.
 */
class AdaptiveBitrate(targetBitrate: Int, private val onBitrate: (Int) -> Unit) {
    private val pifLimit = 200L
    private val rttDiffHighFactor = 0.9
    private val rttDiffHighAllowedSpike = 50.0
    private val rttDiffHighMinDecrease = 250_000L
    private val pifDiffIncreaseFactor = 100_000L
    private val minimumBitrate = 250_000L
    private val rttMax = 250.0
    private val pifMax = 100.0

    @Volatile var targetBitrate: Long = targetBitrate.toLong()
    private var avgRtt = 0.0
    private var fastRtt = 0.0
    private var smoothPif = 0.0
    private var fastPif = 0.0
    var maximumBitrate = 1_000_000L
        private set
    var currentBitrate = 1_000_000L
        private set
    private var previousBitrate = currentBitrate

    fun update(rttMs: Double, packetsInFlight: Double) {
        updatePif(packetsInFlight)
        updateRtt(rttMs)
        increaseMaximum(packetsInFlight)
        if (smoothPif > pifMax) decreaseMaximum(0.9, 250_000)
        if (avgRtt > rttMax) decreaseMaximum(0.9, 250_000)
        if (rttMs > avgRtt + rttDiffHighAllowedSpike) decreaseMaximum(rttDiffHighFactor, rttDiffHighMinDecrease)
        calculateCurrent()
        if (currentBitrate != previousBitrate) {
            previousBitrate = currentBitrate
            onBitrate(currentBitrate.toInt())
        }
    }

    private fun updatePif(pif: Double) {
        smoothPif = if (pif > smoothPif) smoothPif * 0.97 + pif * 0.03 else smoothPif * 0.9 + pif * 0.1
        fastPif = fastPif * 0.67 + pif * 0.33
    }

    private fun updateRtt(rtt: Double) {
        if (avgRtt < 1) avgRtt = rtt
        avgRtt = if (avgRtt > rtt) {
            avgRtt * 0.6 + rtt * 0.4
        } else {
            avgRtt * 0.96 + if (rtt < 450) rtt * 0.04 else 450 * 0.001
        }
        fastRtt = if (fastRtt > rtt) fastRtt * 0.7 + rtt * 0.3 else fastRtt * 0.9 + rtt * 0.1
        avgRtt = avgRtt.coerceAtMost(450.0)
    }

    private fun increaseMaximum(pif: Double) {
        val spike = (pif - smoothPif).toLong().coerceIn(0, pifLimit)
        if (smoothPif < pifLimit && fastRtt <= avgRtt + 15 && pif - smoothPif < 10) {
            maximumBitrate += pifDiffIncreaseFactor * (pifLimit - spike) / pifLimit
            maximumBitrate = maximumBitrate.coerceAtMost(targetBitrate)
        }
    }

    private fun decreaseMaximum(factor: Double, minimumDecrease: Long) {
        maximumBitrate -= maxOf((maximumBitrate * (1 - factor)).toLong(), minimumDecrease)
    }

    private fun calculateCurrent() {
        var spike = fastPif.toLong() - smoothPif.toLong()
        if (spike > pifLimit) maximumBitrate = (maximumBitrate * 0.95).toLong()
        if (spike <= pifLimit / 5) spike = 0
        spike = spike.coerceIn(0, pifLimit)
        if (spike == pifLimit) maximumBitrate -= 500_000
        maximumBitrate = maximumBitrate.coerceIn(minimumBitrate, targetBitrate.coerceAtLeast(minimumBitrate))
        currentBitrate = (maximumBitrate * (pifLimit - spike) / pifLimit).coerceAtLeast(minimumBitrate)
        if (fastPif - smoothPif > pifLimit * 2) currentBitrate = minimumBitrate
    }
}
