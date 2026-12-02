package com.erd.core.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public class LocationDTO {

    // Numbers, as GoJS positions are. Jackson still accepts a numeric string ("120.5"), so a
    // client that sends the coordinates as text keeps working.
    @JsonProperty
    private Double x;

    @JsonProperty
    private Double y;

    public Double getX() {
        return x;
    }

    public void setX(Double x) {
        this.x = x;
    }

    public Double getY() {
        return y;
    }

    public void setY(Double y) {
        this.y = y;
    }
}
