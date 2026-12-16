package com.containercraft.ui.pages;

import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;

/** The two-column form grid (label, field, label, field) of Chaos Lab and Nodes. */
final class FormGrid {

    private FormGrid() {
    }

    /**
     * The text of an editable combo box: what is typed (even if not yet committed with Enter), or the
     * chosen value. (The editor's text is only filled once the control has been shown, so reading just
     * the editor would miss a value set before that.)
     */
    static String text(javafx.scene.control.ComboBox<String> c) {
        String t = c.getEditor().getText();
        String v = t == null || t.isBlank() ? c.getValue() : t;
        return v == null ? "" : v.trim();
    }

    static GridPane of() {
        GridPane g = new GridPane();
        g.setHgap(12);
        g.setVgap(10);
        ColumnConstraints field = new ColumnConstraints();
        field.setHgrow(Priority.ALWAYS);
        field.setMinWidth(80);
        ColumnConstraints field2 = new ColumnConstraints();
        field2.setHgrow(Priority.ALWAYS);
        field2.setMinWidth(80);
        g.getColumnConstraints().setAll(new ColumnConstraints(), field, new ColumnConstraints(), field2);
        return g;
    }
}
