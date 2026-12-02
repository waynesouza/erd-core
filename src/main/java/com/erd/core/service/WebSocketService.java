package com.erd.core.service;

import com.erd.core.dto.LinkDataDTO;
import com.erd.core.dto.NodeDataDTO;
import com.erd.core.dto.collaboration.EntityLockDTO;
import com.erd.core.dto.request.DiagramDataRequestDTO;
import com.erd.core.dto.request.DiagramPatchRequestDTO;
import com.erd.core.dto.response.DiagramDataResponseDTO;
import com.erd.core.mapper.DiagramMapper;
import com.erd.core.model.mongo.Diagram;
import com.erd.core.repository.mongo.DiagramRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class WebSocketService {

    private static final String TOPIC_PREFIX = "/topic/diagram/";
    private static final Logger logger = LoggerFactory.getLogger(WebSocketService.class);

    private final DiagramRepository diagramRepository;
    private final DiagramMapper diagramMapper;
    private final SimpMessagingTemplate messagingTemplate;
    private final CollaborationService collaborationService;
    private final CollaborationNotifier collaborationNotifier;

    // Patches to one project are applied one at a time: two concurrent read-modify-write cycles on
    // the same document would otherwise both start from the same state and the last save would win.
    // Kept in memory, like the entity locks, so it only holds while there is a single instance.
    private final Map<String, Object> projectMonitors = new ConcurrentHashMap<>();

    public WebSocketService(DiagramRepository diagramRepository, DiagramMapper diagramMapper,
                            SimpMessagingTemplate messagingTemplate, CollaborationService collaborationService,
                            CollaborationNotifier collaborationNotifier) {
        this.diagramRepository = diagramRepository;
        this.diagramMapper = diagramMapper;
        this.messagingTemplate = messagingTemplate;
        this.collaborationService = collaborationService;
        this.collaborationNotifier = collaborationNotifier;
    }

    public void save(DiagramDataRequestDTO diagramDataRequestDto) {
        try {
            logger.info("Saving or updating diagram data");
            Optional<Diagram> existingDiagram = diagramRepository.findByProjectId(diagramDataRequestDto.getProjectId().toString());
            Diagram diagram;

            if (existingDiagram.isPresent()) {
                diagram = existingDiagram.get();
                diagram.setNodeData(diagramMapper.toNodes(diagramDataRequestDto.getNodeDataArray()));
                diagram.setLinkData(diagramMapper.toLinks(diagramDataRequestDto.getLinkDataArray()));
                logger.info("Updating existing diagram data");
            } else {
                diagram = diagramMapper.toEntity(diagramDataRequestDto);
                logger.info("Creating new diagram data");
            }

            diagram = diagramRepository.save(diagram);

            DiagramDataResponseDTO dataResponseDto = diagramMapper.toResponseDto(diagram);
            sendToTopic(dataResponseDto);
        } catch (Exception e) {
            logger.error("Error saving or updating diagram data", e);
        }
    }

    /**
     * Applies the changes of one client to the stored diagram and sends the new state to the project.
     * Changes to tables another user has locked are left out, and the sender is told about them.
     */
    public void applyPatch(DiagramPatchRequestDTO patch, String editorEmail) {
        String projectId = patch.getProjectId().toString();

        try {
            synchronized (monitorOf(projectId)) {
                Diagram diagram = diagramRepository.findByProjectId(projectId)
                        .orElseGet(() -> new Diagram(projectId));
                DiagramDataResponseDTO current = diagramMapper.toResponseDto(diagram);

                if (patch.getBaseRevision() != null && patch.getBaseRevision() != diagram.getRevision()) {
                    // The diagram was replaced after the client computed these changes, so they refer
                    // to tables that are gone and would bring them back. The client is sent the
                    // current state, which makes it drop them too.
                    logger.info("Discarding patch to project {} computed against revision {}; current revision is {}",
                            projectId, patch.getBaseRevision(), diagram.getRevision());
                    sendToTopic(current);
                    return;
                }

                List<NodeDataDTO> currentNodes = current.getNodeDataArray();
                PatchLockCheck lockCheck = new PatchLockCheck(currentNodes,
                        nodeId -> isLockedByAnother(nodeId, editorEmail));
                List<NodeDataDTO> nodes = PatchMerge.merge(currentNodes,
                        lockCheck.allowedNodes(patch.getCreatedNodes()),
                        lockCheck.allowedNodes(patch.getUpdatedNodes()),
                        patch.getUpsertNodes(),
                        lockCheck.allowedNodeRemovals(patch.getRemovedNodeIds()), PatchMerge::idOf);

                List<LinkDataDTO> currentLinks = PatchMerge.followingRenames(
                        withIds(current.getLinkDataArray()), currentNodes, nodes);
                // A change that names a missing table, as after a concurrent rename, is dropped before
                // the merge, so it does not take the current link with it.
                List<LinkDataDTO> links = PatchMerge.withoutDanglingLinks(PatchMerge.merge(currentLinks,
                        PatchMerge.withoutDanglingLinks(
                                lockCheck.allowedLinkCreations(patch.getCreatedLinks(), currentLinks), nodes),
                        PatchMerge.withoutDanglingLinks(
                                lockCheck.allowedLinkUpdates(patch.getUpdatedLinks(), currentLinks), nodes),
                        patch.getUpsertLinks(),
                        lockCheck.allowedLinkRemovals(patch.getRemovedLinkIds(), currentLinks), LinkDataDTO::getId), nodes);

                diagram.setNodeData(diagramMapper.toNodes(nodes));
                diagram.setLinkData(diagramMapper.toLinks(links));
                // Broadcast before releasing the monitor so the states go out in the order they were
                // produced; otherwise a client could apply an older state after a newer one. Every
                // client, the sender included, rebases its own pending changes on top of it.
                sendToTopic(diagramMapper.toResponseDto(diagramRepository.save(diagram)));
                if (lockCheck.hasRejections()) {
                    collaborationNotifier.patchRejected(projectId, editorEmail,
                            lockCheck.rejectedNodeIds(), lockCheck.rejectedLinkIds());
                }
            }
        } catch (Exception e) {
            logger.error("Error applying diagram patch to project {}", projectId, e);
        }
    }

    /**
     * Replaces the whole diagram of a project, as an import does, and sends the new state to its
     * collaborators. It runs under the same monitor as {@link #applyPatch}, so a patch can neither
     * interleave with it nor overwrite it, and it increments the revision, so patches computed
     * against the previous content are discarded instead of merged into the new one.
     */
    public DiagramDataResponseDTO replaceDiagram(String projectId, List<NodeDataDTO> nodes, List<LinkDataDTO> links) {
        synchronized (monitorOf(projectId)) {
            Diagram diagram = diagramRepository.findByProjectId(projectId)
                    .orElseGet(() -> new Diagram(projectId));
            diagram.setNodeData(diagramMapper.toNodes(nodes));
            diagram.setLinkData(diagramMapper.toLinks(links));
            diagram.setRevision(diagram.getRevision() + 1);

            DiagramDataResponseDTO saved = diagramMapper.toResponseDto(diagramRepository.save(diagram));
            sendToTopic(saved);
            return saved;
        }
    }

    private Object monitorOf(String projectId) {
        return projectMonitors.computeIfAbsent(projectId, id -> new Object());
    }

    private boolean isLockedByAnother(String nodeId, String userEmail) {
        EntityLockDTO lock = collaborationService.getEntityLock(nodeId);
        return lock != null && !lock.getUserEmail().equals(userEmail);
    }

    // Links saved before LinkDataDTO carried an id get one the first time their diagram is patched,
    // so the clients can address them from then on.
    private static List<LinkDataDTO> withIds(List<LinkDataDTO> links) {
        links.stream()
                .filter(link -> link.getId() == null)
                .forEach(link -> link.setId(UUID.randomUUID().toString()));
        return links;
    }

    private void sendToTopic(DiagramDataResponseDTO savedDto) {
        String topic = TOPIC_PREFIX + savedDto.getProjectId();
        logger.info("Sending message to topic: {}", topic);
        try {
            messagingTemplate.convertAndSend(topic, savedDto);
            logger.info("Message sent to project-scoped topic: {}", topic);
        } catch (MessagingException e) {
            logger.error("Error sending message", e);
        }
    }

}
