package com.erd.core.model.mongo;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Document(collection = "diagram")
public class Diagram {

    @Id
    private UUID id;

    // Stored as arrays of subdocuments, the shape of the GoJS model, so the diagram can be queried
    // and updated field by field instead of being kept as JSON text.
    private List<DiagramNode> nodeData = new ArrayList<>();

    private List<DiagramLink> linkData = new ArrayList<>();

    private String projectId;

    // Incremented each time the whole diagram is replaced, as an import does. A patch carries the
    // revision it was computed against, so one built on the replaced content can be told apart.
    private long revision;

    public Diagram() {
        this.id = UUID.randomUUID();
    }

    public Diagram(String projectId) {
        this.id = UUID.randomUUID();
        this.projectId = projectId;
    }

    public UUID getId() {
        return id;
    }

    public List<DiagramNode> getNodeData() {
        return nodeData;
    }

    public void setNodeData(List<DiagramNode> nodeData) {
        this.nodeData = nodeData;
    }

    public List<DiagramLink> getLinkData() {
        return linkData;
    }

    public void setLinkData(List<DiagramLink> linkData) {
        this.linkData = linkData;
    }

    public String getProjectId() {
        return projectId;
    }

    public void setProjectId(String projectId) {
        this.projectId = projectId;
    }

    public long getRevision() {
        return revision;
    }

    public void setRevision(long revision) {
        this.revision = revision;
    }
}
