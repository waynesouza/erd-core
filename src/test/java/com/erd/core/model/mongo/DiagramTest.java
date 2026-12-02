package com.erd.core.model.mongo;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unlike the JPA entities, {@link Diagram} assigns its own identifier in the constructor rather
 * than delegating to the persistence provider, so both constructors are asserted explicitly.
 */
class DiagramTest {

    @Test
    void testNoArgsConstructor_generatesAnIdentifier() {
        // When
        Diagram diagram = new Diagram();

        // Then
        assertNotNull(diagram.getId(), "The no-args constructor must assign a UUID");
        assertTrue(diagram.getNodeData().isEmpty());
        assertTrue(diagram.getLinkData().isEmpty());
        assertNull(diagram.getProjectId());
    }

    @Test
    void testProjectConstructor_generatesAnIdentifierAndStartsEmpty() {
        // When
        Diagram diagram = new Diagram("project-1");

        // Then
        assertNotNull(diagram.getId());
        assertTrue(diagram.getNodeData().isEmpty());
        assertTrue(diagram.getLinkData().isEmpty());
        assertEquals("project-1", diagram.getProjectId());
        assertEquals(0L, diagram.getRevision());
    }

    @Test
    void testEachInstance_receivesADistinctIdentifier() {
        // When
        Diagram first = new Diagram();
        Diagram second = new Diagram();

        // Then
        assertNotEquals(first.getId(), second.getId());
    }

}
