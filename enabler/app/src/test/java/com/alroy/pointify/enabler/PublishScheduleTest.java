package com.alroy.pointify.enabler;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class PublishScheduleTest {
    @Test public void capsRetriesAndResetsAfterSuccess() {
        PublishSchedule schedule = new PublishSchedule();
        for (long expected : new long[]{2000,5000,10000,30000,60000,60000,60000}) {
            assertEquals(expected, schedule.nextDelay(false));
        }
        assertEquals(60000, schedule.nextDelay(true));
        assertEquals(2000, schedule.nextDelay(false));
    }
    @Test public void successfulHealthChecksDoNotIncreaseDelay() {
        PublishSchedule schedule = new PublishSchedule();
        for (int i=0;i<100;i++) assertEquals(60000, schedule.nextDelay(true));
    }
}
