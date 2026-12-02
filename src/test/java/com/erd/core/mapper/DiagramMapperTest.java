package com.erd.core.mapper;

import com.erd.core.dto.ItemDTO;
import com.erd.core.dto.LinkDataDTO;
import com.erd.core.dto.LocationDTO;
import com.erd.core.dto.NodeDataDTO;
import com.erd.core.dto.request.CreateDiagramRequestDTO;
import com.erd.core.dto.request.DiagramDataRequestDTO;
import com.erd.core.dto.response.DiagramDataResponseDTO;
import com.erd.core.model.mongo.Diagram;
import com.erd.core.model.mongo.DiagramAttribute;
import com.erd.core.model.mongo.DiagramLink;
import com.erd.core.model.mongo.DiagramNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagramMapperTest {

    private final DiagramMapper diagramMapper = new DiagramMapper();

    private static NodeDataDTO node(String key) {
        ItemDTO item = new ItemDTO();
        item.setName("id");
        item.setType("INTEGER");
        item.setPk(true);
        item.setFk(false);
        item.setUnique(true);
        item.setNotNull(true);
        item.setAutoIncrement(true);
        item.setDefaultValue("0");

        // Every flag the opposite way, so a flag lost in either direction shows.
        ItemDTO reference = new ItemDTO();
        reference.setName("account_id");
        reference.setType("INTEGER");
        reference.setPk(false);
        reference.setFk(true);
        reference.setUnique(false);
        reference.setNotNull(false);
        reference.setAutoIncrement(false);

        LocationDTO location = new LocationDTO();
        location.setX(120.5);
        location.setY(-50.25);

        NodeDataDTO node = new NodeDataDTO();
        node.setId(UUID.randomUUID());
        node.setKey(key);
        node.setItems(List.of(item, reference));
        node.setLocation(location);
        node.setFirstEntityId("first");
        node.setSecondEntityId("second");
        return node;
    }

    private static LinkDataDTO link(String from, String to) {
        LinkDataDTO link = new LinkDataDTO();
        link.setId("link-" + from + "-" + to);
        link.setFrom(from);
        link.setTo(to);
        link.setText("N:1");
        link.setToText(1);
        link.setFromColumn(to + "_id");
        return link;
    }

    private static void assertSameNode(NodeDataDTO expected, NodeDataDTO actual) {
        assertEquals(expected.getId(), actual.getId());
        assertEquals(expected.getKey(), actual.getKey());
        assertEquals(expected.getFirstEntityId(), actual.getFirstEntityId());
        assertEquals(expected.getSecondEntityId(), actual.getSecondEntityId());
        assertEquals(expected.getLocation().getX(), actual.getLocation().getX());
        assertEquals(expected.getLocation().getY(), actual.getLocation().getY());
        assertEquals(expected.getItems().size(), actual.getItems().size());
        for (int i = 0; i < expected.getItems().size(); i++) {
            ItemDTO expectedItem = expected.getItems().get(i);
            ItemDTO actualItem = actual.getItems().get(i);
            assertEquals(expectedItem.getName(), actualItem.getName());
            assertEquals(expectedItem.getType(), actualItem.getType());
            assertEquals(expectedItem.getPk(), actualItem.getPk());
            assertEquals(expectedItem.getFk(), actualItem.getFk());
            assertEquals(expectedItem.getUnique(), actualItem.getUnique());
            assertEquals(expectedItem.getNotNull(), actualItem.getNotNull());
            assertEquals(expectedItem.getAutoIncrement(), actualItem.getAutoIncrement());
            assertEquals(expectedItem.getDefaultValue(), actualItem.getDefaultValue());
        }
    }

    private static void assertSameLink(LinkDataDTO expected, LinkDataDTO actual) {
        assertEquals(expected.getId(), actual.getId());
        assertEquals(expected.getFrom(), actual.getFrom());
        assertEquals(expected.getTo(), actual.getTo());
        assertEquals(expected.getText(), actual.getText());
        assertEquals(expected.getToText(), actual.getToText());
        assertEquals(expected.getFromColumn(), actual.getFromColumn());
    }

    @Test
    void testToEntity_fromDiagramData_storesEveryFieldAsSubdocuments() {
        // Given
        UUID projectId = UUID.randomUUID();
        NodeDataDTO users = node("users");
        DiagramDataRequestDTO requestDto = new DiagramDataRequestDTO();
        ReflectionTestUtils.setField(requestDto, "projectId", projectId);
        requestDto.setNodeDataArray(List.of(users));
        requestDto.setLinkDataArray(List.of(link("orders", "users")));

        // When
        Diagram entity = diagramMapper.toEntity(requestDto);

        // Then
        assertNotNull(entity.getId());
        assertEquals(projectId.toString(), entity.getProjectId());

        DiagramNode node = entity.getNodeData().getFirst();
        assertEquals(users.getId().toString(), node.getId());
        assertEquals("users", node.getKey());
        assertEquals("first", node.getFirstEntityId());
        assertEquals("second", node.getSecondEntityId());
        assertEquals(120.5, node.getLocation().getX());
        assertEquals(-50.25, node.getLocation().getY());

        DiagramAttribute attribute = node.getItems().getFirst();
        assertEquals("id", attribute.getName());
        assertEquals("INTEGER", attribute.getType());
        assertTrue(attribute.getPk());
        assertFalse(attribute.getFk());
        assertTrue(attribute.getUnique());
        assertTrue(attribute.getNotNull());
        assertTrue(attribute.getAutoIncrement());
        assertEquals("0", attribute.getDefaultValue());

        DiagramLink link = entity.getLinkData().getFirst();
        assertEquals("link-orders-users", link.getId());
        assertEquals("orders", link.getFrom());
        assertEquals("users", link.getTo());
        assertEquals("N:1", link.getText());
        assertEquals(1, link.getToText());
        assertEquals("users_id", link.getFromColumn());
    }

    @Test
    void testToEntity_fromDiagramData_storesMissingArraysAsEmptyLists() {
        // Given
        DiagramDataRequestDTO requestDto = new DiagramDataRequestDTO();
        ReflectionTestUtils.setField(requestDto, "projectId", UUID.randomUUID());

        // When
        Diagram entity = diagramMapper.toEntity(requestDto);

        // Then
        assertEquals(List.of(), entity.getNodeData());
        assertEquals(List.of(), entity.getLinkData());
    }

    @Test
    void testToEntity_fromCreateRequest_startsWithAnEmptyDiagram() {
        // Given
        CreateDiagramRequestDTO requestDto = new CreateDiagramRequestDTO("project-1");

        // When
        Diagram entity = diagramMapper.toEntity(requestDto);

        // Then
        assertNotNull(entity.getId());
        assertEquals("project-1", entity.getProjectId());
        assertEquals(List.of(), entity.getNodeData());
        assertEquals(List.of(), entity.getLinkData());
    }

    @Test
    void testRoundTrip_keepsEveryFieldOfTheNodesAndLinks() {
        // Given
        List<NodeDataDTO> nodes = List.of(node("users"), node("orders"));
        List<LinkDataDTO> links = List.of(link("orders", "users"));

        // When
        List<NodeDataDTO> nodesBack = diagramMapper.toNodeDtos(diagramMapper.toNodes(nodes));
        List<LinkDataDTO> linksBack = diagramMapper.toLinkDtos(diagramMapper.toLinks(links));

        // Then
        assertEquals(2, nodesBack.size());
        assertSameNode(nodes.get(0), nodesBack.get(0));
        assertSameNode(nodes.get(1), nodesBack.get(1));
        assertEquals(1, linksBack.size());
        assertSameLink(links.getFirst(), linksBack.getFirst());
    }

    @Test
    void testRoundTrip_keepsAMissingIdItemsAndLocation() {
        // Given - a node as a client may send it before placing it
        NodeDataDTO bare = new NodeDataDTO();
        bare.setKey("draft");

        // When
        DiagramNode stored = diagramMapper.toNodes(List.of(bare)).getFirst();
        NodeDataDTO back = diagramMapper.toNodeDtos(List.of(stored)).getFirst();

        // Then
        assertNull(stored.getId());
        assertNull(stored.getItems());
        assertNull(stored.getLocation());
        assertNull(back.getId());
        assertNull(back.getItems());
        assertNull(back.getLocation());
        assertEquals("draft", back.getKey());
    }

    @Test
    void testToNodes_storesAMissingCoordinateAsZero() {
        // Given
        NodeDataDTO node = node("users");
        node.getLocation().setX(null);
        node.getLocation().setY(null);

        // When
        DiagramNode stored = diagramMapper.toNodes(List.of(node)).getFirst();

        // Then
        assertEquals(0.0, stored.getLocation().getX());
        assertEquals(0.0, stored.getLocation().getY());
    }

    @Test
    void testToResponseDto_mapsBothListsAndTheDiagramMetadata() {
        // Given
        NodeDataDTO users = node("users");
        Diagram diagram = new Diagram("project-1");
        diagram.setNodeData(diagramMapper.toNodes(List.of(users)));
        diagram.setLinkData(diagramMapper.toLinks(List.of(link("orders", "users"))));
        diagram.setRevision(7);

        // When
        DiagramDataResponseDTO responseDto = diagramMapper.toResponseDto(diagram);

        // Then
        assertSameNode(users, responseDto.getNodeDataArray().getFirst());
        assertEquals("orders", responseDto.getLinkDataArray().getFirst().getFrom());
        assertEquals("project-1", responseDto.getProjectId());
        assertEquals(7L, responseDto.getRevision());
    }

    @Test
    void testToResponseDto_turnsMissingListsIntoEmptyOnes() {
        // Given - a document saved without the lists
        Diagram diagram = new Diagram("project-1");
        diagram.setNodeData(null);
        diagram.setLinkData(null);

        // When
        DiagramDataResponseDTO responseDto = diagramMapper.toResponseDto(diagram);

        // Then
        assertTrue(responseDto.getNodeDataArray().isEmpty());
        assertTrue(responseDto.getLinkDataArray().isEmpty());
    }

}
