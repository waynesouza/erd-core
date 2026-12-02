package com.erd.core.controller;

import com.erd.core.dto.collaboration.EntityLockDTO;
import com.erd.core.enumeration.LockReleaseReason;
import com.erd.core.enumeration.RoleEnum;
import com.erd.core.model.User;
import com.erd.core.service.CollaborationNotifier;
import com.erd.core.service.CollaborationService;
import com.erd.core.service.StaleLockScheduler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every endpoint of this controller is a {@code try} / {@code catch (RuntimeException)} /
 * {@code catch (Exception)} triple. The last arm is only reachable via an undeclared checked
 * exception, which is produced with {@code doAnswer} - {@code thenThrow} would be rejected by
 * Mockito because the service method does not declare it.
 */
@ExtendWith(MockitoExtension.class)
class CollaborationControllerTest {

    private static final String ENTITY_ID = "table-users";
    private static final String PROJECT_ID = "project-1";
    private static final String USER_EMAIL = "ada@erd.com";

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;
    private Authentication authentication;

    @Mock
    private CollaborationService collaborationService;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private StaleLockScheduler staleLockScheduler;

    private CollaborationController collaborationController;

    @BeforeEach
    void setUp() {
        // A real notifier over the mocked template, so the tests still see the exact broadcast.
        collaborationController = new CollaborationController(
                collaborationService, new CollaborationNotifier(messagingTemplate), staleLockScheduler);
        mockMvc = MockMvcBuilders.standaloneSetup(collaborationController).build();
        objectMapper = new ObjectMapper();
        User ada = new User("Ada", "Lovelace", USER_EMAIL, "encoded", RoleEnum.USER);
        authentication = new UsernamePasswordAuthenticationToken(ada, null, ada.getAuthorities());
    }

    private EntityLockDTO lock() {
        return new EntityLockDTO(ENTITY_ID, USER_EMAIL, USER_EMAIL, "Ada Lovelace", LocalDateTime.now(), PROJECT_ID);
    }

    private String lockPayload() throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "entityId", ENTITY_ID,
                "projectId", PROJECT_ID,
                "userEmail", USER_EMAIL,
                "userName", "Ada Lovelace"));
    }

    private String unlockPayload() throws Exception {
        return objectMapper.writeValueAsString(Map.of("entityId", ENTITY_ID, "userEmail", USER_EMAIL));
    }

    private void assertReleaseAnnounced(LockReleaseReason reason) {
        ArgumentCaptor<Object> message = ArgumentCaptor.forClass(Object.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/collaboration/" + PROJECT_ID), message.capture());
        Map<?, ?> payload = (Map<?, ?>) ((Map<?, ?>) message.getValue()).get("payload");
        assertEquals(ENTITY_ID, payload.get("entityId"));
        assertEquals(reason, payload.get("reason"));
    }

    // ------------------------------------------------------------------
    // lock-entity
    // ------------------------------------------------------------------

    @Test
    void testLockEntity_returnsTheLockAndNotifiesTheProjectTopic() throws Exception {
        // Given
        when(collaborationService.lockEntity(ENTITY_ID, PROJECT_ID, USER_EMAIL, "Ada Lovelace")).thenReturn(lock());

        // When & Then
        mockMvc.perform(post("/api/collaboration/lock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lockPayload())
                        .principal(authentication))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entityId").value(ENTITY_ID))
                .andExpect(jsonPath("$.userEmail").value(USER_EMAIL));

        verify(messagingTemplate).convertAndSend(eq("/topic/collaboration/" + PROJECT_ID), any(Object.class));
    }

    @Test
    void testLockEntity_takesTheOwnerFromTheTokenAndIgnoresTheBody() throws Exception {
        // Given - the body claims another user's identity
        String spoofedPayload = objectMapper.writeValueAsString(Map.of(
                "entityId", ENTITY_ID,
                "projectId", PROJECT_ID,
                "userEmail", "grace@erd.com",
                "userName", "Grace Hopper"));
        when(collaborationService.lockEntity(ENTITY_ID, PROJECT_ID, USER_EMAIL, "Ada Lovelace")).thenReturn(lock());

        // When & Then
        mockMvc.perform(post("/api/collaboration/lock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(spoofedPayload)
                        .principal(authentication))
                .andExpect(status().isOk());

        verify(collaborationService).lockEntity(ENTITY_ID, PROJECT_ID, USER_EMAIL, "Ada Lovelace");
    }

    @Test
    void testLockEntity_fallsBackToTheEmailWhenThePrincipalIsNotAUser() throws Exception {
        // Given
        Authentication plain = new TestingAuthenticationToken(USER_EMAIL, null);
        when(collaborationService.lockEntity(ENTITY_ID, PROJECT_ID, USER_EMAIL, USER_EMAIL)).thenReturn(lock());

        // When & Then
        mockMvc.perform(post("/api/collaboration/lock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lockPayload())
                        .principal(plain))
                .andExpect(status().isOk());

        verify(collaborationService).lockEntity(ENTITY_ID, PROJECT_ID, USER_EMAIL, USER_EMAIL);
    }

    @Test
    void testLockEntity_returnsBadRequestWhenTheEntityIsAlreadyLocked() throws Exception {
        // Given
        when(collaborationService.lockEntity(anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("Entity is already locked by grace@erd.com"));

        // When & Then
        mockMvc.perform(post("/api/collaboration/lock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lockPayload())
                        .principal(authentication))
                .andExpect(status().isBadRequest());

        verify(messagingTemplate, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    void testLockEntity_returnsServerErrorOnAnUnexpectedFailure() throws Exception {
        // Given
        doAnswer(invocation -> {
            throw new IOException("unexpected");
        }).when(collaborationService).lockEntity(anyString(), anyString(), anyString(), anyString());

        // When & Then
        mockMvc.perform(post("/api/collaboration/lock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lockPayload())
                        .principal(authentication))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void testLockEntity_stillSucceedsWhenTheNotificationCannotBeSent() throws Exception {
        // Given
        when(collaborationService.lockEntity(ENTITY_ID, PROJECT_ID, USER_EMAIL, "Ada Lovelace")).thenReturn(lock());
        doThrow(new MessagingException("broker unavailable"))
                .when(messagingTemplate).convertAndSend(anyString(), any(Object.class));

        // When & Then
        mockMvc.perform(post("/api/collaboration/lock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lockPayload())
                        .principal(authentication))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------
    // unlock-entity
    // ------------------------------------------------------------------

    @Test
    void testUnlockEntity_releasesTheLockAndNotifiesTheProjectTopic() throws Exception {
        // Given
        when(collaborationService.getEntityLock(ENTITY_ID)).thenReturn(lock());

        // When & Then
        mockMvc.perform(post("/api/collaboration/unlock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unlockPayload())
                        .principal(authentication))
                .andExpect(status().isOk());

        verify(collaborationService).unlockEntity(ENTITY_ID, USER_EMAIL);
        assertReleaseAnnounced(LockReleaseReason.USER);
    }

    @Test
    void testUnlockEntity_skipsTheNotificationWhenNoLockWasHeld() throws Exception {
        // Given
        when(collaborationService.getEntityLock(ENTITY_ID)).thenReturn(null);

        // When & Then
        mockMvc.perform(post("/api/collaboration/unlock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unlockPayload())
                        .principal(authentication))
                .andExpect(status().isOk());

        verify(messagingTemplate, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    void testUnlockEntity_returnsBadRequestWhenTheLockBelongsToAnotherUser() throws Exception {
        // Given
        when(collaborationService.getEntityLock(ENTITY_ID)).thenReturn(lock());
        doThrow(new RuntimeException("Cannot unlock entity locked by another user"))
                .when(collaborationService).unlockEntity(anyString(), anyString());

        // When & Then
        mockMvc.perform(post("/api/collaboration/unlock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unlockPayload())
                        .principal(authentication))
                .andExpect(status().isBadRequest());
    }

    @Test
    void testUnlockEntity_returnsServerErrorOnAnUnexpectedFailure() throws Exception {
        // Given
        doAnswer(invocation -> {
            throw new IOException("unexpected");
        }).when(collaborationService).getEntityLock(anyString());

        // When & Then
        mockMvc.perform(post("/api/collaboration/unlock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unlockPayload())
                        .principal(authentication))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void testUnlockEntity_stillSucceedsWhenTheNotificationCannotBeSent() throws Exception {
        // Given
        when(collaborationService.getEntityLock(ENTITY_ID)).thenReturn(lock());
        doThrow(new MessagingException("broker unavailable"))
                .when(messagingTemplate).convertAndSend(anyString(), any(Object.class));

        // When & Then
        mockMvc.perform(post("/api/collaboration/unlock-entity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unlockPayload())
                        .principal(authentication))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------
    // project-locks
    // ------------------------------------------------------------------

    @Test
    void testGetProjectLocks_returnsTheLocksOfTheProject() throws Exception {
        // Given
        when(collaborationService.getProjectLocks(PROJECT_ID)).thenReturn(List.of(lock()));

        // When & Then
        mockMvc.perform(get("/api/collaboration/project-locks/{projectId}", PROJECT_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].entityId").value(ENTITY_ID));
    }

    @Test
    void testGetProjectLocks_returnsServerErrorOnFailure() throws Exception {
        // Given
        when(collaborationService.getProjectLocks(PROJECT_ID)).thenThrow(new RuntimeException("boom"));

        // When & Then
        mockMvc.perform(get("/api/collaboration/project-locks/{projectId}", PROJECT_ID))
                .andExpect(status().isInternalServerError());
    }

    // ------------------------------------------------------------------
    // entity-lock
    // ------------------------------------------------------------------

    @Test
    void testGetEntityLock_returnsTheLockWhenHeld() throws Exception {
        // Given
        when(collaborationService.getEntityLock(ENTITY_ID)).thenReturn(lock());

        // When & Then
        mockMvc.perform(get("/api/collaboration/entity-lock/{entityId}", ENTITY_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userEmail").value(USER_EMAIL));
    }

    @Test
    void testGetEntityLock_returnsNotFoundWhenTheEntityIsFree() throws Exception {
        // Given
        when(collaborationService.getEntityLock(ENTITY_ID)).thenReturn(null);

        // When & Then
        mockMvc.perform(get("/api/collaboration/entity-lock/{entityId}", ENTITY_ID))
                .andExpect(status().isNotFound());
    }

    @Test
    void testGetEntityLock_returnsServerErrorOnFailure() throws Exception {
        // Given
        when(collaborationService.getEntityLock(ENTITY_ID)).thenThrow(new RuntimeException("boom"));

        // When & Then
        mockMvc.perform(get("/api/collaboration/entity-lock/{entityId}", ENTITY_ID))
                .andExpect(status().isInternalServerError());
    }

    // ------------------------------------------------------------------
    // user-locks / cleanup-stale-locks
    // ------------------------------------------------------------------

    @Test
    void testClearUserLocks_releasesTheLocksAndNotifiesTheProjectTopic() throws Exception {
        // Given
        when(collaborationService.clearUserLocks(USER_EMAIL)).thenReturn(List.of(lock()));

        // When & Then
        mockMvc.perform(delete("/api/collaboration/user-locks/{userEmail}", USER_EMAIL))
                .andExpect(status().isOk());

        assertReleaseAnnounced(LockReleaseReason.USER);
    }

    @Test
    void testClearUserLocks_returnsServerErrorOnFailure() throws Exception {
        // Given
        doThrow(new RuntimeException("boom")).when(collaborationService).clearUserLocks(USER_EMAIL);

        // When & Then
        mockMvc.perform(delete("/api/collaboration/user-locks/{userEmail}", USER_EMAIL))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void testCleanupStaleLocks_returnsOk() throws Exception {
        // When & Then
        mockMvc.perform(post("/api/collaboration/cleanup-stale-locks"))
                .andExpect(status().isOk());

        verify(staleLockScheduler).releaseStaleLocks();
    }

    @Test
    void testCleanupStaleLocks_returnsServerErrorOnFailure() throws Exception {
        // Given
        doThrow(new RuntimeException("boom")).when(staleLockScheduler).releaseStaleLocks();

        // When & Then
        mockMvc.perform(post("/api/collaboration/cleanup-stale-locks"))
                .andExpect(status().isInternalServerError());
    }

}
