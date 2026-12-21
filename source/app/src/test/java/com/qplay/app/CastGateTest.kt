package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the cast-rebind invariant that caused the "black picture with audio" bug: a surface that is
 * destroyed and recreated **at the same size** must still be rebound, or `startCast()` never runs
 * again and the SDK keeps painting into the released surface.
 */
class CastGateTest {

    /** Mirrors IccoaManager.tryStartCast(): the cast only starts when the gate is open. */
    private val CastGate.shouldStartCast: Boolean get() = !isStarted

    @Test
    fun `first surface opens the gate`() {
        val gate = CastGate()
        assertTrue(gate.shouldStartCast)
        assertTrue("first measurement counts as a size change", gate.onSurface(1920, 720))
        assertEquals(1920, gate.width())
        assertEquals(720, gate.height())
    }

    @Test
    fun `repeated surface at the same size does not rebind`() {
        val gate = CastGate()
        gate.onSurface(1920, 720)
        gate.markStarted(true)

        assertFalse(gate.onSurface(1920, 720))
        assertTrue("still casting, must not restart", gate.isStarted())
    }

    /** The regression: leave to the car home screen and come back without a size change. */
    @Test
    fun `destroyed surface reopens the gate even when the size is unchanged`() {
        val gate = CastGate()
        gate.onSurface(1920, 720)
        gate.markStarted(true)

        gate.reset() // surfaceDestroyed
        assertFalse(gate.isStarted())

        assertFalse("same size, so this is not a resize", gate.onSurface(1920, 720))
        assertTrue("but the cast must still restart", gate.shouldStartCast)
    }

    @Test
    fun `size change closes the gate and moves the touch base`() {
        val gate = CastGate()
        gate.onSurface(1920, 720)
        gate.markStarted(true)

        assertTrue(gate.onSurface(720, 1920))
        assertEquals(720, gate.width())
        assertEquals(1920, gate.height())
        assertTrue("resize tears the surface down, must rebind", gate.shouldStartCast)
    }

    @Test
    fun `unmeasured size keeps the previous base and stays casting`() {
        val gate = CastGate()
        gate.onSurface(1920, 720)
        gate.markStarted(true)

        assertFalse(gate.onSurface(0, 0))
        assertEquals("must not zero the UIBC base", 1920, gate.width())
        assertEquals(720, gate.height())
        assertTrue(gate.isStarted())
    }

    @Test
    fun `destroy keeps the touch base for the return trip`() {
        val gate = CastGate()
        gate.onSurface(1920, 720)
        gate.markStarted(true)

        gate.reset()

        assertEquals(1920, gate.width())
        assertEquals(720, gate.height())
    }

    @Test
    fun `a failed start leaves the gate open for the next attempt`() {
        val gate = CastGate()
        gate.onSurface(1920, 720)

        gate.markStarted(false) // startCast() returned false

        assertTrue(gate.shouldStartCast)
    }
}
