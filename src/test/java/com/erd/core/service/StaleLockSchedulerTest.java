package com.erd.core.service;

import com.erd.core.dto.collaboration.EntityLockDTO;
import com.erd.core.enumeration.LockReleaseReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StaleLockSchedulerTest {

    @Mock
    private CollaborationService collaborationService;

    @Mock
    private CollaborationNotifier collaborationNotifier;

    @InjectMocks
    private StaleLockScheduler staleLockScheduler;

    @Test
    void testReleaseStaleLocks_announcesEachExpiredLock() {
        // Given
        EntityLockDTO users = new EntityLockDTO("users", "ada@erd.com", "ada@erd.com", "Ada", null, "p1");
        EntityLockDTO orders = new EntityLockDTO("orders", "grace@erd.com", "grace@erd.com", "Grace", null, "p2");
        when(collaborationService.removeStaleLocks(any())).thenReturn(List.of(users, orders));

        // When
        staleLockScheduler.releaseStaleLocks();

        // Then
        verify(collaborationNotifier).lockReleased(users, LockReleaseReason.EXPIRED);
        verify(collaborationNotifier).lockReleased(orders, LockReleaseReason.EXPIRED);
        verifyNoMoreInteractions(collaborationNotifier);
    }

    @Test
    void testReleaseStaleLocks_announcesNothingWhenNoLockExpired() {
        // Given
        when(collaborationService.removeStaleLocks(any())).thenReturn(List.of());

        // When
        staleLockScheduler.releaseStaleLocks();

        // Then
        verifyNoInteractions(collaborationNotifier);
    }

    @Test
    void testReleaseStaleLocks_treatsLocksNotRenewedForFiveMinutesAsStale() {
        // Given
        LocalDateTime before = LocalDateTime.now().minusMinutes(5);

        // When
        staleLockScheduler.releaseStaleLocks();

        // Then
        ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(collaborationService).removeStaleLocks(cutoff.capture());
        assertFalse(cutoff.getValue().isBefore(before));
        assertFalse(cutoff.getValue().isAfter(LocalDateTime.now().minusMinutes(5)));
    }

}
