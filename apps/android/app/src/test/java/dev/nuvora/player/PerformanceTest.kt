package dev.nuvora.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PerformanceTest {
    @Test fun memoryProfileHonorsHardwareCeiling() {
        assertEquals(8,artBudget("High performance",256,true))
        assertEquals(32,artBudget("High performance",256,false))
        assertEquals(16,artBudget("High performance",128,false))
        assertEquals(8,artBudget("Low memory",256,false))
        assertEquals(16,artBudget("Automatic",512,false))
        assertEquals(4,artBudget("Balanced",32,false))
    }
}
