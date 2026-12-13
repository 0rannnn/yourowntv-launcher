package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;

import java.util.Calendar;

import org.junit.Test;

public class NightlyCleanupTest {
    private static long at(int day, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(2026, Calendar.DECEMBER, day, hour, minute, 0);
        return c.getTimeInMillis();
    }

    @Test public void eveningGoesToFourTomorrow() {
        assertEquals(at(14, 4, 0), NightlyCleanup.nextRun(at(13, 20, 30)));
    }

    @Test public void earlyMorningGoesToFourToday() {
        assertEquals(at(13, 4, 0), NightlyCleanup.nextRun(at(13, 1, 15)));
    }

    @Test public void exactlyFourGoesToTomorrow() {
        assertEquals(at(14, 4, 0), NightlyCleanup.nextRun(at(13, 4, 0)));
    }
}
