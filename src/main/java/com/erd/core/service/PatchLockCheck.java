package com.erd.core.service;

import com.erd.core.dto.ItemDTO;
import com.erd.core.dto.LinkDataDTO;
import com.erd.core.dto.NodeDataDTO;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Separates what a patch may change from what it may not because another user holds the lock of the
 * table, and records what was rejected. The nodes of the patch must be checked before its links: a
 * rejected rename also decides which links can be applied.
 * <p>
 * The elements of the deprecated upsert lists are not checked.
 */
final class PatchLockCheck {

    private final Set<String> currentKeys = new HashSet<>();
    private final Map<String, NodeDataDTO> lockedNodes = new HashMap<>();
    private final Set<String> lockedKeys = new HashSet<>();

    // The names given by rejected renames: no table has them.
    private final Set<String> rejectedKeys = new HashSet<>();
    private final Set<String> rejectedNodeIds = new LinkedHashSet<>();
    private final Set<String> rejectedLinkIds = new LinkedHashSet<>();

    PatchLockCheck(List<NodeDataDTO> nodes, Predicate<String> lockedByAnother) {
        for (NodeDataDTO node : nodes) {
            currentKeys.add(node.getKey());
            String id = PatchMerge.idOf(node);
            if (id != null && lockedByAnother.test(id)) {
                lockedNodes.put(id, node);
                lockedKeys.add(node.getKey());
            }
        }
    }

    // Moving a table is free even while another user edits it, so a change to a locked table keeps
    // only its location.
    List<NodeDataDTO> allowedNodes(List<NodeDataDTO> changes) {
        List<NodeDataDTO> allowed = new ArrayList<>();
        for (NodeDataDTO change : PatchMerge.orEmpty(changes)) {
            NodeDataDTO locked = lockedNodes.get(PatchMerge.idOf(change));
            if (locked == null) {
                allowed.add(change);
                continue;
            }
            if (!structureOf(locked).equals(structureOf(change))) {
                rejectedNodeIds.add(PatchMerge.idOf(locked));
                if (!currentKeys.contains(change.getKey())) {
                    rejectedKeys.add(change.getKey());
                }
            }
            allowed.add(movedTo(change, locked));
        }
        return allowed;
    }

    List<String> allowedNodeRemovals(List<String> removedIds) {
        return allowedRemovals(removedIds, lockedNodes.keySet(), rejectedNodeIds);
    }

    List<LinkDataDTO> allowedLinkCreations(List<LinkDataDTO> creations, List<LinkDataDTO> currentLinks) {
        return allowedLinks(PatchMerge.orEmpty(creations), byId(currentLinks));
    }

    // An update to a link deleted meanwhile has nothing to change, so it is not a rejection.
    List<LinkDataDTO> allowedLinkUpdates(List<LinkDataDTO> updates, List<LinkDataDTO> currentLinks) {
        Map<String, LinkDataDTO> current = byId(currentLinks);
        return allowedLinks(PatchMerge.orEmpty(updates).stream()
                .filter(update -> current.containsKey(update.getId())).toList(), current);
    }

    List<String> allowedLinkRemovals(List<String> removedIds, List<LinkDataDTO> currentLinks) {
        Set<String> locked = currentLinks.stream()
                .filter(link -> lockedKeys.contains(link.getFrom()))
                .map(LinkDataDTO::getId)
                .collect(Collectors.toSet());
        return allowedRemovals(removedIds, locked, rejectedLinkIds);
    }

    boolean hasRejections() {
        return !rejectedNodeIds.isEmpty() || !rejectedLinkIds.isEmpty();
    }

    Set<String> rejectedNodeIds() {
        return rejectedNodeIds;
    }

    Set<String> rejectedLinkIds() {
        return rejectedLinkIds;
    }

    private static List<String> allowedRemovals(List<String> removedIds, Set<String> locked, Set<String> rejected) {
        List<String> allowed = new ArrayList<>();
        PatchMerge.orEmpty(removedIds).forEach(id -> (locked.contains(id) ? rejected : allowed).add(id));
        return allowed;
    }

    private List<LinkDataDTO> allowedLinks(List<LinkDataDTO> changes, Map<String, LinkDataDTO> currentLinks) {
        List<LinkDataDTO> allowed = new ArrayList<>();
        for (LinkDataDTO change : changes) {
            if (isRejected(currentLinks.get(change.getId()), change)) {
                rejectedLinkIds.add(change.getId());
            } else {
                allowed.add(change);
            }
        }
        return allowed;
    }

    // The "from" table holds the foreign key column. A link that did not change is not rejected:
    // clients may send the same patch twice. One that names a table by a rejected name is, so its
    // sender takes the old name back in the link too.
    private boolean isRejected(LinkDataDTO current, LinkDataDTO change) {
        if (current != null) {
            if (structureOf(current).equals(structureOf(change))) {
                return false;
            }
            if (lockedKeys.contains(current.getFrom())) {
                return true;
            }
        }
        return lockedKeys.contains(change.getFrom())
                || rejectedKeys.contains(change.getFrom())
                || rejectedKeys.contains(change.getTo());
    }

    private static Map<String, LinkDataDTO> byId(List<LinkDataDTO> links) {
        Map<String, LinkDataDTO> byId = new HashMap<>();
        links.forEach(link -> byId.put(link.getId(), link));
        return byId;
    }

    private static NodeDataDTO movedTo(NodeDataDTO change, NodeDataDTO locked) {
        NodeDataDTO moved = new NodeDataDTO();
        moved.setId(locked.getId());
        moved.setKey(locked.getKey());
        moved.setItems(locked.getItems());
        moved.setFirstEntityId(locked.getFirstEntityId());
        moved.setSecondEntityId(locked.getSecondEntityId());
        moved.setLocation(change.getLocation());
        return moved;
    }

    // Everything in a table but its location. A table without columns may come with or without the
    // list.
    private static List<Object> structureOf(NodeDataDTO node) {
        return Arrays.asList(node.getKey(), node.getFirstEntityId(), node.getSecondEntityId(),
                PatchMerge.orEmpty(node.getItems()).stream().map(PatchLockCheck::structureOf).toList());
    }

    private static List<Object> structureOf(ItemDTO item) {
        return Arrays.asList(item.getName(), item.getType(), item.getPk(), item.getFk(), item.getUnique(),
                item.getNotNull(), item.getAutoIncrement(), item.getDefaultValue());
    }

    private static List<Object> structureOf(LinkDataDTO link) {
        return Arrays.asList(link.getFrom(), link.getTo(), link.getText(), link.getToText(), link.getFromColumn());
    }

}
