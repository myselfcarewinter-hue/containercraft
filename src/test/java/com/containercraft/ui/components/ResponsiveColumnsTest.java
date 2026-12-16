package com.containercraft.ui.components;

import javafx.scene.layout.GridPane;
import javafx.scene.layout.Region;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResponsiveColumnsTest {

    private static ResponsiveColumns fourTiles(List<Region> items) {
        return new ResponsiveColumns(16, items, List.of(
                new ResponsiveColumns.Breakpoint(900, 25, 25, 25, 25),
                new ResponsiveColumns.Breakpoint(440, 50, 50)));
    }

    @Test
    void columnCountFollowsWidth() {
        List<Region> items = List.of(new Region(), new Region(), new Region(), new Region());
        ResponsiveColumns g = fourTiles(items);
        assertEquals(4, g.columns(), "before layout: the widest form");

        g.resize(1200, 200);
        assertEquals(4, g.columns());
        assertEquals(3, GridPane.getColumnIndex(items.get(3)));
        assertEquals(0, GridPane.getRowIndex(items.get(3)));

        g.resize(700, 200);
        assertEquals(2, g.columns());
        assertEquals(1, GridPane.getColumnIndex(items.get(3)));
        assertEquals(1, GridPane.getRowIndex(items.get(3)), "2 x 2: the fourth tile is in row 2");

        g.resize(300, 200);
        assertEquals(1, g.columns());
        assertEquals(0, GridPane.getColumnIndex(items.get(3)));
        assertEquals(3, GridPane.getRowIndex(items.get(3)), "stacked: one per row");
        assertEquals(4, g.getChildren().size(), "items are moved, never duplicated or lost");

        g.resize(1000, 200);
        assertEquals(4, g.columns(), "wide again: back to one row");
    }
}
