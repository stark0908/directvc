package com.directvc.common

import com.directvc.testing.assertEquals
import kotlin.test.Test

class TextTest {
    @Test fun numbersHaveAFixedNumberOfDecimals() {
        assertEquals("3.1", 3.14.fixed(1))
        assertEquals("0.05", 0.05.fixed(2))
        assertEquals("30", 29.97.fixed(0))
        assertEquals("1.00", 0.999.fixed(2))
        assertEquals("-1.0", (-1.0).fixed(1))
        assertEquals("0.0", (-0.01).fixed(1))
        assertEquals("1234567.9", 1234567.89.fixed(1))
    }
}
