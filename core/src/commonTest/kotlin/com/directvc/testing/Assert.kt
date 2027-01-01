package com.directvc.testing

import kotlin.test.assertFailsWith
import kotlin.test.asserter

// The same names and argument order as JUnit, so a test reads alike in core and in the Android app.

fun fail(message: String = "Failed"): Nothing = asserter.fail(message)

fun assertTrue(message: String, actual: Boolean) = asserter.assertTrue(message, actual)
fun assertTrue(actual: Boolean) = assertTrue("Expected true", actual)
fun assertFalse(message: String, actual: Boolean) = asserter.assertTrue(message, !actual)
fun assertFalse(actual: Boolean) = assertFalse("Expected false", actual)

fun assertEquals(message: String?, expected: Any?, actual: Any?) = asserter.assertEquals(message, expected, actual)
fun assertEquals(expected: Any?, actual: Any?) = assertEquals(null, expected, actual)
fun assertEquals(expected: Double, actual: Double, delta: Double) =
    assertTrue("Expected $expected, got $actual", kotlin.math.abs(expected - actual) <= delta)
fun assertNotEquals(unexpected: Any?, actual: Any?) = asserter.assertNotEquals(null, unexpected, actual)

fun assertNull(message: String?, actual: Any?) = asserter.assertNull(message, actual)
fun assertNull(actual: Any?) = assertNull(null, actual)
fun assertNotNull(message: String?, actual: Any?) = asserter.assertNotNull(message, actual)
fun assertNotNull(actual: Any?) = assertNotNull(null, actual)

fun assertSame(expected: Any?, actual: Any?) = asserter.assertSame(null, expected, actual)
fun assertNotSame(unexpected: Any?, actual: Any?) = asserter.assertNotSame(null, unexpected, actual)

fun assertArrayEquals(expected: ByteArray?, actual: ByteArray?) =
    assertTrue("Byte arrays differ", expected contentEquals actual)

inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T = assertFailsWith<T>(block = block)
