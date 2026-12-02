package com.erd.core.service;

import com.erd.core.dto.LinkDataDTO;
import com.erd.core.dto.NodeDataDTO;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The rules that apply a patch to the current elements of a diagram, one element at a time.
 */
final class PatchMerge {

    private PatchMerge() {
    }

    static String idOf(NodeDataDTO node) {
        return node.getId() == null ? null : node.getId().toString();
    }

    // Updates replace the elements that still exist: one whose id is gone was deleted by another
    // collaborator, and applying it would bring the element back. Creations append the elements whose
    // id is new and replace the others, as when the same patch is sent twice. Upserts, from clients
    // that do not tell the two apart, do the same as creations. Removals win over all of them.
    // Elements without an id cannot be addressed by a patch and are kept as they are.
    static <T> List<T> merge(List<T> current, List<T> created, List<T> updated, List<T> upserts,
                             List<String> removedIds, Function<T, String> idOf) {
        Map<String, T> byId = new LinkedHashMap<>();
        List<T> result = new ArrayList<>();

        for (T element : current) {
            String id = idOf.apply(element);
            if (id == null) {
                result.add(element);
            } else {
                byId.put(id, element);
            }
        }
        orEmpty(updated).forEach(element -> byId.replace(idOf.apply(element), element));
        putAll(byId, created, idOf);
        putAll(byId, upserts, idOf);
        orEmpty(removedIds).forEach(byId::remove);

        result.addAll(byId.values());
        return result;
    }

    // Links name their tables by key, so they follow a table that was renamed. Without this, a link
    // the sender of the rename did not know about, or could not change because the other table is
    // locked, would be left dangling. A name another table still has is left as it is.
    static List<LinkDataDTO> followingRenames(List<LinkDataDTO> links, List<NodeDataDTO> before, List<NodeDataDTO> after) {
        Map<String, String> keyBefore = new HashMap<>();
        before.forEach(node -> keyBefore.put(idOf(node), node.getKey()));

        Map<String, String> renamed = new HashMap<>();
        after.forEach(node -> renamed.put(keyBefore.getOrDefault(idOf(node), node.getKey()), node.getKey()));
        after.forEach(node -> renamed.remove(node.getKey()));

        links.forEach(link -> {
            link.setFrom(renamed.getOrDefault(link.getFrom(), link.getFrom()));
            link.setTo(renamed.getOrDefault(link.getTo(), link.getTo()));
        });
        return links;
    }

    // Links name their tables by key. One left without either of its tables cannot be drawn or
    // exported.
    static List<LinkDataDTO> withoutDanglingLinks(List<LinkDataDTO> links, List<NodeDataDTO> nodes) {
        Set<String> keys = nodes.stream().map(NodeDataDTO::getKey).collect(Collectors.toSet());
        return links.stream()
                .filter(link -> keys.contains(link.getFrom()) && keys.contains(link.getTo()))
                .toList();
    }

    private static <T> void putAll(Map<String, T> byId, List<T> elements, Function<T, String> idOf) {
        for (T element : orEmpty(elements)) {
            String id = idOf.apply(element);
            if (id != null) {
                byId.put(id, element);
            }
        }
    }

    // A client leaves out the lists it has nothing to put in.
    static <T> List<T> orEmpty(List<T> list) {
        return Objects.requireNonNullElse(list, List.of());
    }

}
