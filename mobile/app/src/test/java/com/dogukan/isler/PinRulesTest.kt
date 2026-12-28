package com.dogukan.isler

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinRulesTest {
    @Test fun onlyFourDigitsAreValid() {
        assertTrue(PinRules.isValid("0000"))
        for (bad in listOf("", "123", "12345", "12a4", "١٢٣٤")) assertFalse(bad, PinRules.isValid(bad))
    }

    @Test fun waitGrowsAndIsCapped() =
        assertEquals(listOf(0, 0, 30, 60, 120, 900, 900), listOf(0, 4, 5, 6, 7, 10, 1000).map(PinRules::waitSeconds))

    @Test fun hashDependsOnPinAndSalt() {
        val salt = ByteArray(16) { 1 }
        assertArrayEquals(PinRules.hash("1234", salt), PinRules.hash("1234", salt))
        assertFalse(PinRules.hash("1234", salt).contentEquals(PinRules.hash("1235", salt)))
        assertFalse(PinRules.hash("1234", salt).contentEquals(PinRules.hash("1234", ByteArray(16))))
    }
}
