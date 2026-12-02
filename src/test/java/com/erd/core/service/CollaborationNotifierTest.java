package com.erd.core.service;

import com.erd.core.dto.collaboration.EntityLockDTO;
import com.erd.core.enumeration.LockReleaseReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class CollaborationNotifierTest {

    private static final EntityLockDTO LOCK =
            new EntityLockDTO("users", "ada@erd.com", "ada@erd.com", "Ada", LocalDateTime.now(), "p1");

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @InjectMocks
    private CollaborationNotifier collaborationNotifier;

    private void assertSent(Map<String, Object> message) {
        verify(messagingTemplate).convertAndSend("/topic/collaboration/p1", (Object) message);
    }

    @Test
    void testLockAcquired_sendsTheLock() {
        // When
        collaborationNotifier.lockAcquired(LOCK);

        // Then
        assertSent(Map.of("type", "ENTITY_LOCKED", "payload", LOCK, "projectId", "p1", "userEmail", "ada@erd.com"));
    }

    @ParameterizedTest
    @EnumSource(LockReleaseReason.class)
    void testLockReleased_sendsTheReason(LockReleaseReason reason) {
        // When
        collaborationNotifier.lockReleased(LOCK, reason);

        // Then
        assertSent(Map.of(
                "type", "ENTITY_UNLOCKED",
                "payload", Map.of("entityId", "users", "userEmail", "ada@erd.com", "reason", reason),
                "projectId", "p1",
                "userEmail", "ada@erd.com"));
    }

    @Test
    void testPatchRejected_sendsTheRejectedElementsAndWhoSentThem() {
        // When
        collaborationNotifier.patchRejected("p1", "grace@erd.com", List.of("users"), List.of("link-1"));

        // Then
        assertSent(Map.of(
                "type", "PATCH_REJECTED",
                "payload", Map.of("userEmail", "grace@erd.com", "nodeIds", List.of("users"),
                        "linkIds", List.of("link-1"), "reason", "LOCKED"),
                "projectId", "p1",
                "userEmail", "grace@erd.com"));
    }

    @Test
    void testNotifications_doNotFailWhenTheBrokerIsUnavailable() {
        // Given
        doThrow(new MessagingException("broker unavailable"))
                .when(messagingTemplate).convertAndSend(anyString(), any(Object.class));

        // When & Then
        assertDoesNotThrow(() -> collaborationNotifier.lockAcquired(LOCK));
        assertDoesNotThrow(() -> collaborationNotifier.lockReleased(LOCK, LockReleaseReason.EXPIRED));
        assertDoesNotThrow(() -> collaborationNotifier.patchRejected("p1", "grace@erd.com", List.of(), List.of()));
    }

}
