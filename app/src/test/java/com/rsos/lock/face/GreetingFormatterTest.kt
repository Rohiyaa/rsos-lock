package com.rsos.lock.face

import org.junit.Assert.assertEquals
import org.junit.Test

class GreetingFormatterTest {

    @Test
    fun `maps local hours to Good Morning, Good Afternoon, and Good Evening`() {
        for (h in 5..11) {
            assertEquals("Good Morning", GreetingFormatter.greetingForHour(h))
        }
        for (h in 12..16) {
            assertEquals("Good Afternoon", GreetingFormatter.greetingForHour(h))
        }
        for (h in listOf(0, 1, 2, 3, 4, 17, 18, 19, 20, 21, 22, 23)) {
            assertEquals("Good Evening", GreetingFormatter.greetingForHour(h))
        }
    }
}
