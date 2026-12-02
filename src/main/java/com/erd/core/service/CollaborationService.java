package com.erd.core.service;

import com.erd.core.dto.collaboration.EntityLockDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class CollaborationService {

    private static final Logger logger = LoggerFactory.getLogger(CollaborationService.class);

    // In-memory storage for entity locks (in production, use Redis or database)
    private final Map<String, EntityLockDTO> entityLocks = new ConcurrentHashMap<>();

    public EntityLockDTO lockEntity(String entityId, String projectId, String userEmail, String userName) {
        logger.info("Attempting to lock entity {} by user {}", entityId, userEmail);

        EntityLockDTO candidate = new EntityLockDTO(
                entityId,
                userEmail, // Using email as userId
                userEmail,
                userName,
                LocalDateTime.now(),
                projectId
        );

        // compute checks and claims the lock in one atomic step, so two simultaneous requests for the
        // same entity can never both succeed. A lock its owner asks for again is renewed, so it does
        // not expire while the editor is open.
        EntityLockDTO lock = entityLocks.compute(entityId, (id, existing) ->
                existing == null || existing.getUserEmail().equals(userEmail) ? candidate : existing);
        if (!lock.getUserEmail().equals(userEmail)) {
            throw new RuntimeException("Entity is already locked by " + lock.getUserEmail());
        }
        logger.info("Entity {} locked successfully by user {}", entityId, userEmail);
        return lock;
    }

    public void unlockEntity(String entityId, String userEmail) {
        logger.info("Attempting to unlock entity {} by user {}", entityId, userEmail);

        EntityLockDTO lock = entityLocks.get(entityId);
        if (lock != null) {
            if (lock.getUserEmail().equals(userEmail)) {
                entityLocks.remove(entityId, lock);
                logger.info("Entity {} unlocked successfully", entityId);
            } else {
                logger.warn("User {} attempted to unlock entity {} but it's owned by {}", 
                           userEmail, entityId, lock.getUserEmail());
                throw new RuntimeException("Cannot unlock entity locked by another user");
            }
        } else {
            logger.warn("Attempted to unlock entity {} but no lock found", entityId);
        }
    }

    public List<EntityLockDTO> getProjectLocks(String projectId) {
        logger.info("Getting locks for project {}", projectId);

        List<EntityLockDTO> projectLocks = new ArrayList<>();
        for (EntityLockDTO lock : entityLocks.values()) {
            if (lock.getProjectId().equals(projectId)) {
                projectLocks.add(lock);
            }
        }

        return projectLocks;
    }

    public boolean isEntityLocked(String entityId) {
        return entityLocks.containsKey(entityId);
    }

    public EntityLockDTO getEntityLock(String entityId) {
        return entityLocks.get(entityId);
    }

    // Returns the locks it dropped so the caller can tell the other collaborators about them.
    public List<EntityLockDTO> clearUserLocks(String userEmail) {
        logger.info("Clearing all locks for user {}", userEmail);

        List<EntityLockDTO> released = entityLocks.values().stream()
                .filter(lock -> lock.getUserEmail().equals(userEmail))
                .toList();
        released.forEach(lock -> entityLocks.remove(lock.getEntityId(), lock));
        return released;
    }

    // Returns the locks it dropped so the caller can tell the other collaborators about them.
    public List<EntityLockDTO> clearProjectLocks(String projectId) {
        logger.info("Clearing all locks for project {}", projectId);

        List<EntityLockDTO> released = entityLocks.values().stream()
                .filter(lock -> lock.getProjectId().equals(projectId))
                .toList();
        released.forEach(lock -> entityLocks.remove(lock.getEntityId(), lock));
        return released;
    }

    // Returns the locks it dropped so the caller can tell the collaborators about them. A lock renewed
    // after it was found stale is another object by then, so it is neither dropped nor returned.
    public List<EntityLockDTO> removeStaleLocks(LocalDateTime cutoff) {
        List<EntityLockDTO> released = entityLocks.values().stream()
                .filter(lock -> lock.getLockedAt().isBefore(cutoff))
                .filter(lock -> entityLocks.remove(lock.getEntityId(), lock))
                .toList();
        released.forEach(lock -> logger.info("Removed stale lock for entity {} locked by {}",
                lock.getEntityId(), lock.getUserEmail()));
        return released;
    }

}
