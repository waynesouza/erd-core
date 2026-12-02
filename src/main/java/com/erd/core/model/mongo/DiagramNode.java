package com.erd.core.model.mongo;

import org.springframework.data.mongodb.core.mapping.Field;

import java.util.List;

/**
 * A table of the diagram, stored as one subdocument of {@link Diagram#getNodeData()} with the
 * same keys GoJS uses for its node data.
 */
public class DiagramNode {

    // Kept as text, as GoJS has it: a UUID would be stored in a binary form that depends on the
    // driver's UUID representation. Without @Field Spring Data would store a property named id as
    // _id, unlike the GoJS model.
    @Field("id")
    private String id;

    private String key;

    private List<DiagramAttribute> items;

    private DiagramLocation location;

    // Set only on the intermediary table of a many-to-many relationship: the two tables it joins.
    private String firstEntityId;

    private String secondEntityId;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public List<DiagramAttribute> getItems() {
        return items;
    }

    public void setItems(List<DiagramAttribute> items) {
        this.items = items;
    }

    public DiagramLocation getLocation() {
        return location;
    }

    public void setLocation(DiagramLocation location) {
        this.location = location;
    }

    public String getFirstEntityId() {
        return firstEntityId;
    }

    public void setFirstEntityId(String firstEntityId) {
        this.firstEntityId = firstEntityId;
    }

    public String getSecondEntityId() {
        return secondEntityId;
    }

    public void setSecondEntityId(String secondEntityId) {
        this.secondEntityId = secondEntityId;
    }
}
