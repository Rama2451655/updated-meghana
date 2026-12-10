package com.riya.assistant

import com.riya.assistant.ai.WakeFuzzy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WakeFuzzyTest {
    @Test fun mispronouncedNamesWake() {
        for (n in listOf("magna", "megna", "maghna", "meghana", "mekna", "megha", "mega", "meg na", "hey magna", "ok megna")) {
            assertEquals("failed for $n", "", WakeFuzzy.matchLeadingName(n, "Meghna"))
        }
    }
    @Test fun commandAfterNameIsKept() {
        assertEquals("open youtube", WakeFuzzy.matchLeadingName("hey magna open youtube", "Meghna"))
    }
    @Test fun ordinaryWordsDoNotWake() {
        for (n in listOf("open youtube", "make a call", "menu", "magnet", "music please", "next song")) {
            assertNull("false wake for $n", WakeFuzzy.matchLeadingName(n, "Meghna"))
        }
    }
}
