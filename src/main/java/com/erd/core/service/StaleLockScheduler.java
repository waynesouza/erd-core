package com.erd.core.service;

import com.erd.core.enumeration.LockReleaseReason;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Releases the locks whose owner stopped renewing them and tells the project about each one, so a
 * lock never expires silently. Kept apart from {@link CollaborationService}, which only holds the
 * locks and sends no messages.
 */
@Component
public class StaleLockScheduler {

    // Parameters of the prototype. A client renews its lock well within the timeout while the editor
    // is open, so a lock only expires when its client stops responding.
    static final Duration LOCK_TIMEOUT = Duration.ofMinutes(5);
    static final long SWEEP_INTERVAL_MS = 120_000;

    private final CollaborationService collaborationService;
    private final CollaborationNotifier collaborationNotifier;

    public StaleLockScheduler(CollaborationService collaborationService, CollaborationNotifier collaborationNotifier) {
        this.collaborationService = collaborationService;
        this.collaborationNotifier = collaborationNotifier;
    }

    @Scheduled(fixedRate = SWEEP_INTERVAL_MS)
    public void releaseStaleLocks() {
        collaborationService.removeStaleLocks(LocalDateTime.now().minus(LOCK_TIMEOUT))
                .forEach(lock -> collaborationNotifier.lockReleased(lock, LockReleaseReason.EXPIRED));
    }

}
