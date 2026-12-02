package com.erd.core.model.mongo;

/**
 * Where a table is drawn on the diagram canvas. GoJS positions are fractional, and a double
 * round-trips them exactly.
 */
public class DiagramLocation {

    private double x;

    private double y;

    public DiagramLocation() {
    }

    public DiagramLocation(double x, double y) {
        this.x = x;
        this.y = y;
    }

    public double getX() {
        return x;
    }

    public void setX(double x) {
        this.x = x;
    }

    public double getY() {
        return y;
    }

    public void setY(double y) {
        this.y = y;
    }
}
