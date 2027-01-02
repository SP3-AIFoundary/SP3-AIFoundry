package com.sp3.foundry.platform.governance;

import static org.assertj.core.api.Assertions.assertThat;

import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** The lock that keeps two worker instances from running the retention purge at once, against a real PostgreSQL. */
class AdvisoryLockIT {

    private static final TestDatabase DB = TestDatabase.create();

    private static AdvisoryLock instance() {
        return new AdvisoryLock(new DriverManagerDataSource(DB.jdbcUrl(), DB.appRole(), DB.appPassword()));
    }

    @Test
    void runsWhenFreeAndReleasesAfterwards() {
        AtomicBoolean ran = new AtomicBoolean();
        assertThat(instance().tryRun(42L, () -> ran.set(true))).isTrue();
        assertThat(ran).isTrue();
        assertThat(instance().tryRun(42L, () -> {})).isTrue();
    }

    @Test
    void aSecondInstanceSkipsWhileTheFirstIsRunning() {
        AtomicBoolean innerRan = new AtomicBoolean();
        boolean outer = instance().tryRun(43L, () -> assertThat(instance().tryRun(43L, () -> innerRan.set(true))).isFalse());
        assertThat(outer).isTrue();
        assertThat(innerRan).isFalse();
    }

    @Test
    void theLockIsReleasedWhenTheWorkFails() {
        try {
            instance().tryRun(44L, () -> { throw new IllegalStateException("boom"); });
        } catch (IllegalStateException expected) {
            // the failure reaches the caller
        }
        assertThat(instance().tryRun(44L, () -> {})).isTrue();
    }

    @Test
    void differentKeysDoNotBlockEachOther() {
        AtomicBoolean inner = new AtomicBoolean();
        instance().tryRun(45L, () -> instance().tryRun(46L, () -> inner.set(true)));
        assertThat(inner).isTrue();
    }
}
