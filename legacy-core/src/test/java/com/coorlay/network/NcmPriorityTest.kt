package com.coorlay.network

import org.junit.Assert.assertEquals
import org.junit.Test

class NcmPriorityTest {
    @Test fun readsBackActualPriorityAfterTheRequest() {
        var priority = -8
        val lines = mutableListOf<String>()
        requestNcmPriority("in", lines::add, { priority = -16 }, { priority })
        assertEquals("NCM pump priority pump=in nice=-16", lines.single())
    }

    @Test fun deniedPriorityAndUnavailableDiagnosticsDoNotStopThePump() {
        val lines = mutableListOf<String>()
        requestNcmPriority("out", lines::add, { throw SecurityException() }, { -8 })
        requestNcmPriority("in", lines::add, {}, { error("cannot read") })
        requestNcmPriority("out", { error("log closed") }, {}, { -16 })
        assertEquals("NCM pump priority pump=out nice=-8 refused=SecurityException", lines.first())
        assertEquals("NCM pump priority pump=in nice=unknown", lines.last())
    }
}
