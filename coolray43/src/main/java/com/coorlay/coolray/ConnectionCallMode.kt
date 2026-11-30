package com.coorlay.coolray

/** A call route belongs to a connection attempt, including its transport retries. */
internal class ConnectionCallMode {
    var bluetooth: Boolean? = null
        private set
    fun begin(manual: Boolean) { if (manual) bluetooth = null }
    fun choose(bluetooth: Boolean) { this.bluetooth = bluetooth }
    fun stopped(explicitDisconnect: Boolean) { if (explicitDisconnect) bluetooth = null }
}
