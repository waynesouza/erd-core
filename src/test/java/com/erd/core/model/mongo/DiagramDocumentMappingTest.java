package com.erd.core.model.mongo;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.NoOpDbRefResolver;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs {@link Diagram} through the converter {@code MongoTemplate} uses, so the shape of the stored
 * document is checked without a database: the lists are arrays of subdocuments, the coordinates are
 * numbers, and the keys are the ones GoJS uses.
 */
class DiagramDocumentMappingTest {

    private static final String NODE_ID = "3f1b2c4d-0000-4000-8000-000000000001";

    private MappingMongoConverter converter;

    @BeforeEach
    void setUp() {
        converter = new MappingMongoConverter(NoOpDbRefResolver.INSTANCE, new MongoMappingContext());
        converter.afterPropertiesSet();
    }

    private static Diagram diagram() {
        DiagramAttribute id = new DiagramAttribute();
        id.setName("id");
        id.setType("INTEGER");
        id.setPk(true);
        id.setNotNull(true);

        DiagramNode users = new DiagramNode();
        users.setId(NODE_ID);
        users.setKey("users");
        users.setItems(List.of(id));
        users.setLocation(new DiagramLocation(120.5, 50));

        DiagramLink link = new DiagramLink();
        link.setId("9a2c");
        link.setFrom("orders");
        link.setTo("users");
        link.setText("N:1");
        link.setToText(1);
        link.setFromColumn("user_id");

        Diagram diagram = new Diagram("project-1");
        diagram.setNodeData(List.of(users));
        diagram.setLinkData(List.of(link));
        diagram.setRevision(3);
        return diagram;
    }

    private Document write(Diagram diagram) {
        Document document = new Document();
        converter.write(diagram, document);
        return document;
    }

    @Test
    void testWrite_storesTheNodesAsSubdocumentsWithNumericCoordinates() {
        // When
        Document node = (Document) write(diagram()).getList("nodeData", Object.class).getFirst();

        // Then
        assertEquals(NODE_ID, node.get("id"));
        assertFalse(node.containsKey("_id"), "The node id must keep its GoJS key, not become _id");
        assertFalse(node.containsKey("_class"));
        assertEquals("users", node.get("key"));

        Document location = node.get("location", Document.class);
        assertInstanceOf(Double.class, location.get("x"));
        assertEquals(120.5, location.get("x"));
        assertEquals(50.0, location.get("y"));

        Document item = (Document) node.getList("items", Object.class).getFirst();
        assertEquals("id", item.get("name"));
        assertEquals(true, item.get("pk"));
    }

    @Test
    void testWrite_storesTheLinksAsSubdocuments() {
        // When
        Document link = (Document) write(diagram()).getList("linkData", Object.class).getFirst();

        // Then
        assertEquals("9a2c", link.get("id"));
        assertFalse(link.containsKey("_id"), "The link id must keep its GoJS key, not become _id");
        assertFalse(link.containsKey("_class"));
        assertEquals("orders", link.get("from"));
        assertEquals("users", link.get("to"));
        assertEquals(1, link.get("toText"));
        assertEquals("user_id", link.get("fromColumn"));
    }

    @Test
    void testRead_returnsWhatWasWritten() {
        // Given
        Diagram original = diagram();

        // When
        Diagram read = converter.read(Diagram.class, write(original));

        // Then
        assertEquals(original.getId(), read.getId());
        assertEquals("project-1", read.getProjectId());
        assertEquals(3L, read.getRevision());

        DiagramNode node = read.getNodeData().getFirst();
        assertEquals(NODE_ID, node.getId());
        assertEquals(120.5, node.getLocation().getX());
        assertEquals(50.0, node.getLocation().getY());
        assertTrue(node.getItems().getFirst().getPk());

        DiagramLink link = read.getLinkData().getFirst();
        assertEquals("9a2c", link.getId());
        assertEquals(1, link.getToText());
    }

    @Test
    void testRead_toleratesADocumentWithoutLocationOrLinkId() {
        // Given - a table that was never placed and a link saved before links carried an id
        Document stored = new Document("_id", UUID.randomUUID())
                .append("projectId", "project-1")
                .append("nodeData", List.of(new Document("id", NODE_ID).append("key", "users")))
                .append("linkData", List.of(new Document("from", "orders").append("to", "users")));

        // When
        Diagram read = converter.read(Diagram.class, stored);

        // Then
        assertEquals(NODE_ID, read.getNodeData().getFirst().getId());
        assertNull(read.getNodeData().getFirst().getLocation());
        assertNull(read.getLinkData().getFirst().getId());
    }

}
