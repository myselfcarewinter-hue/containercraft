package com.containercraft.ui.components;

import javafx.geometry.VPos;
import javafx.scene.Node;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;

import java.util.List;

/**
 * A grid whose number of columns follows its own width, like CSS breakpoints on the web: for example
 * four stat tiles in one row on a wide window, two rows of two on a narrow one, one column when very
 * narrow. Children keep their order and fill the grid row by row.
 *
 * <p>Each {@link Breakpoint} says "from this width on, use these column weights" (percent). The widest
 * breakpoint that fits wins; below the narrowest one everything stacks in one column.
 */
public final class ResponsiveColumns extends GridPane {

    /** From {@code minWidth} pixels on, lay the children out in columns with these percent widths. */
    public record Breakpoint(double minWidth, double... percents) {
    }

    private final List<? extends Node> items;
    private final List<Breakpoint> breakpoints;
    private int columns = -1;

    /** @param breakpoints widest first */
    public ResponsiveColumns(double gap, List<? extends Node> items, List<Breakpoint> breakpoints) {
        this.items = List.copyOf(items);
        this.breakpoints = List.copyOf(breakpoints);
        setHgap(gap);
        setVgap(gap);
        setMinWidth(0);
        widthProperty().addListener((o, a, w) -> relayout(w.doubleValue()));
        relayout(Double.MAX_VALUE);                            // before the first layout: the widest form
    }

    private void relayout(double width) {
        double[] percents = new double[]{100};
        for (Breakpoint b : breakpoints) {
            if (width >= b.minWidth()) {
                percents = b.percents();
                break;
            }
        }
        if (percents.length == columns) {
            return;                                            // only rebuild when the column count changes
        }
        columns = percents.length;
        getChildren().clear();
        getColumnConstraints().clear();
        for (double p : percents) {
            ColumnConstraints c = new ColumnConstraints();
            c.setPercentWidth(p);
            c.setHgrow(Priority.ALWAYS);
            getColumnConstraints().add(c);
        }
        for (int i = 0; i < items.size(); i++) {
            Node n = items.get(i);
            GridPane.setValignment(n, VPos.TOP);
            GridPane.setFillHeight(n, true);
            add(n, i % columns, i / columns);
        }
    }

    /** The number of columns in use now (for tests and snapshots). */
    public int columns() {
        return columns;
    }
}
