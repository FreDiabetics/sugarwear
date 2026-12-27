package app.sugarwear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CgmAdvertisementWakePolicyTest {
    @Test
    fun `setup uses a fresh known peer without waiting for a second advertisement`() {
        val now = 100_000L
        val address = "AA:BB:CC:DD:EE:FF"
        assertTrue(canUseCgmSetupAdvertisement(address, now - 150L, now))
        assertFalse(canUseCgmSetupAdvertisement(null, now, now))
        assertFalse(canUseCgmSetupAdvertisement(address, null, now))
        assertFalse(canUseCgmSetupAdvertisement(address, now + 1, now))
        assertFalse(canUseCgmSetupAdvertisement(address, now - CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS - 1, now))
    }

    @Test
    fun `paired sensor advertisement wakes enabled collector`() {
        assertTrue(
            shouldForwardCgmAdvertisementWake(
                collectorEnabled = true,
                callbackErrorCode = 0,
                hasMatchingResult = true,
                lastForwardedAtEpochMs = null,
                nowEpochMs = 1_000_000L,
            ),
        )
    }

    @Test
    fun `disabled collector never wakes from advertisement`() {
        assertFalse(
            shouldForwardCgmAdvertisementWake(
                collectorEnabled = false,
                callbackErrorCode = 0,
                hasMatchingResult = true,
                lastForwardedAtEpochMs = null,
                nowEpochMs = 1_000_000L,
            ),
        )
    }

    @Test
    fun `scan errors and non matching results never start collector`() {
        assertFalse(
            shouldForwardCgmAdvertisementWake(
                collectorEnabled = true,
                callbackErrorCode = 2,
                hasMatchingResult = true,
                lastForwardedAtEpochMs = null,
                nowEpochMs = 1_000_000L,
            ),
        )
        assertFalse(
            shouldForwardCgmAdvertisementWake(
                collectorEnabled = true,
                callbackErrorCode = 0,
                hasMatchingResult = false,
                lastForwardedAtEpochMs = null,
                nowEpochMs = 1_000_000L,
            ),
        )
    }

    @Test
    fun `advertisement burst is throttled but next sensor window is accepted`() {
        val firstWake = 1_000_000L
        assertFalse(
            shouldForwardCgmAdvertisementWake(
                collectorEnabled = true,
                callbackErrorCode = 0,
                hasMatchingResult = true,
                lastForwardedAtEpochMs = firstWake,
                nowEpochMs = firstWake + CGM_ADVERTISEMENT_WAKE_THROTTLE_MS - 1L,
            ),
        )
        assertTrue(
            shouldForwardCgmAdvertisementWake(
                collectorEnabled = true,
                callbackErrorCode = 0,
                hasMatchingResult = true,
                lastForwardedAtEpochMs = firstWake,
                nowEpochMs = firstWake + CGM_ADVERTISEMENT_WAKE_THROTTLE_MS,
            ),
        )
    }

    @Test
    fun `clock rollback does not permanently suppress wake path`() {
        assertTrue(
            shouldForwardCgmAdvertisementWake(
                collectorEnabled = true,
                callbackErrorCode = 0,
                hasMatchingResult = true,
                lastForwardedAtEpochMs = 2_000_000L,
                nowEpochMs = 1_000_000L,
            ),
        )
    }

    @Test
    fun `one advertisement wake is accepted per expected slot only while idle`() {
        val slot = 1_300_000L
        assertTrue(shouldForwardCgmAdvertisementForSlot(true, false, 0, true, slot, null, slot - 20_000L))
        assertFalse(shouldForwardCgmAdvertisementForSlot(true, true, 0, true, slot, null, slot))
        assertFalse(shouldForwardCgmAdvertisementForSlot(true, false, 0, true, slot, slot, slot + 1_000L))
        assertFalse(shouldForwardCgmAdvertisementForSlot(true, false, 0, true, slot, null, slot + CGM_ADVERTISEMENT_SLOT_WINDOW_MS + 1L))
    }

    @Test
    fun `a delayed advertisement claims the current window after ninety missed readings`() {
        val firstMissed = 1_000_000L
        val current = firstMissed + 90 * 300_000L
        assertEquals(current, advertisementSlot(firstMissed, current + 6_000L))
        assertEquals(current, advertisementSlot(firstMissed, current - 12_000L))
        assertNull(advertisementSlot(firstMissed, current + 120_000L))
        assertNull(advertisementSlot(firstMissed, firstMissed - 100_000L))
    }
}
