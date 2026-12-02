package com.erd.core.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The coordinates became numbers; a client that still sends them as text must keep working.
 */
class LocationDTOTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void testRead_acceptsCoordinatesSentAsTextOrAsNumbers() throws Exception {
        // When
        LocationDTO location = objectMapper.readValue("{\"x\":\"120.5\",\"y\":50}", LocationDTO.class);

        // Then
        assertEquals(120.5, location.getX());
        assertEquals(50.0, location.getY());
    }

    @Test
    void testWrite_sendsTheCoordinatesAsNumbers() throws Exception {
        // Given
        LocationDTO location = new LocationDTO();
        location.setX(120.5);
        location.setY(50.0);

        // When & Then
        assertEquals("{\"x\":120.5,\"y\":50.0}", objectMapper.writeValueAsString(location));
    }

}
