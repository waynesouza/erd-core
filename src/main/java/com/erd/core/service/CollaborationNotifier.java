package com.erd.core.service;

import com.erd.core.dto.collaboration.EntityLockDTO;
import com.erd.core.enumeration.LockReleaseReason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * Tells the members of a project that an entity was locked or released, and why it was released, or
 * that changes to locked entities were rejected. Shared by everything that releases locks, so a lock
 * dropped because its owner's session ended, or because it expired, reaches the clients in the same
 * format as one released by hand.
 */
@Component
public class CollaborationNotifier {

    private static final Logger logger = LoggerFactory.getLogger(CollaborationNotifier.class);

    private final SimpMessagingTemplate messagingTemplate;

    public CollaborationNotifier(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    public void lockAcquired(EntityLockDTO lock) {
        try {
            Map<String, Object> message = new HashMap<>();
            message.put("type", "ENTITY_LOCKED");
            message.put("payload", lock);
            message.put("projectId", lock.getProjectId());
            message.put("userEmail", lock.getUserEmail());

            logger.info("Sending WebSocket notification: type=ENTITY_LOCKED, entityId={}, projectId={}",
                       lock.getEntityId(), lock.getProjectId());

            messagingTemplate.convertAndSend("/topic/collaboration/" + lock.getProjectId(), message);
        } catch (Exception e) {
            logger.error("Error sending lock notification", e);
        }
    }

    public void lockReleased(EntityLockDTO lock, LockReleaseReason reason) {
        try {
            Map<String, Object> message = new HashMap<>();
            message.put("type", "ENTITY_UNLOCKED");
            Map<String, Object> payload = new HashMap<>();
            payload.put("entityId", lock.getEntityId());
            payload.put("userEmail", lock.getUserEmail());
            payload.put("reason", reason);
            message.put("payload", payload);
            message.put("projectId", lock.getProjectId());
            message.put("userEmail", lock.getUserEmail());

            logger.info("Sending WebSocket notification: type=ENTITY_UNLOCKED, entityId={}, projectId={}, reason={}",
                       lock.getEntityId(), lock.getProjectId(), reason);

            messagingTemplate.convertAndSend("/topic/collaboration/" + lock.getProjectId(), message);
        } catch (Exception e) {
            logger.error("Error sending unlock notification", e);
        }
    }

    // Sent to the whole project, like the other notifications; only the sender of the patch acts on it.
    public void patchRejected(String projectId, String userEmail, Collection<String> nodeIds, Collection<String> linkIds) {
        try {
            Map<String, Object> message = new HashMap<>();
            message.put("type", "PATCH_REJECTED");
            Map<String, Object> payload = new HashMap<>();
            payload.put("userEmail", userEmail);
            payload.put("nodeIds", nodeIds);
            payload.put("linkIds", linkIds);
            payload.put("reason", "LOCKED");
            message.put("payload", payload);
            message.put("projectId", projectId);
            message.put("userEmail", userEmail);

            logger.info("Sending WebSocket notification: type=PATCH_REJECTED, projectId={}, nodes={}, links={}",
                       projectId, nodeIds.size(), linkIds.size());

            messagingTemplate.convertAndSend("/topic/collaboration/" + projectId, message);
        } catch (Exception e) {
            logger.error("Error sending patch rejection", e);
        }
    }

}
