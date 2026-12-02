package com.erd.core.model.mongo;

import org.springframework.data.mongodb.core.mapping.Field;

/**
 * A relationship between two tables, stored as one subdocument of {@link Diagram#getLinkData()}
 * with the same keys GoJS uses for its link data.
 */
public class DiagramLink {

    // Links saved before links carried an id have none until their diagram is next patched.
    // Without @Field Spring Data would store a property named id as _id.
    @Field("id")
    private String id;

    private String from;

    private String to;

    private String text;

    // The label drawn at the "to" end of the link.
    private Integer toText;

    private String fromColumn;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getFrom() {
        return from;
    }

    public void setFrom(String from) {
        this.from = from;
    }

    public String getTo() {
        return to;
    }

    public void setTo(String to) {
        this.to = to;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public Integer getToText() {
        return toText;
    }

    public void setToText(Integer toText) {
        this.toText = toText;
    }

    public String getFromColumn() {
        return fromColumn;
    }

    public void setFromColumn(String fromColumn) {
        this.fromColumn = fromColumn;
    }
}
