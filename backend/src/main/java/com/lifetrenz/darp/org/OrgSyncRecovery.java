package com.lifetrenz.darp.org;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/** After a crash a RUNNING run can never finish; mark it FAILED at start-up so the environment is not blocked. */
@Component
public class OrgSyncRecovery implements SmartInitializingSingleton {

    private static final Logger LOG = LoggerFactory.getLogger(OrgSyncRecovery.class);

    private final OrgRepository repo;
    private final Clock clock;

    public OrgSyncRecovery(OrgRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    @Override
    public void afterSingletonsInstantiated() {
        int n = abandonRunning();
        if (n > 0) {
            LOG.warn("Marked {} abandoned org sync run(s) as FAILED", n);
        }
    }

    public int abandonRunning() {
        return repo.abandonRunning("abandoned: backend restarted while the sync was running", clock.instant());
    }
}
