package com.gathin.tvhome;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BluetoothGuardTest {
    private static final long LONG_AGO = Long.MAX_VALUE / 2;

    @Test
    public void restartsWhenOnLongAfterBootAndNotLately() {
        assertTrue(BluetoothGuard.shouldRestart(BluetoothGuard.BOOT_QUIET_MS, true, LONG_AGO));
    }

    @Test
    public void neverWhileTheScreenIsOff() {
        assertFalse(BluetoothGuard.shouldRestart(BluetoothGuard.BOOT_QUIET_MS * 10, false, LONG_AGO));
    }

    @Test
    public void notInTheFirstMinutesAfterABoot() {
        assertFalse(BluetoothGuard.shouldRestart(BluetoothGuard.BOOT_QUIET_MS - 1, true, LONG_AGO));
    }

    @Test
    public void notTwiceWithinTheGap() {
        assertFalse(BluetoothGuard.shouldRestart(BluetoothGuard.BOOT_QUIET_MS * 10, true,
                BluetoothGuard.MIN_GAP_MS - 1));
        assertTrue(BluetoothGuard.shouldRestart(BluetoothGuard.BOOT_QUIET_MS * 10, true, BluetoothGuard.MIN_GAP_MS));
    }

    @Test
    public void aClockThatWentBackDoesNotRestart() {
        assertFalse(BluetoothGuard.shouldRestart(BluetoothGuard.BOOT_QUIET_MS * 10, true, -5_000));
    }
}
