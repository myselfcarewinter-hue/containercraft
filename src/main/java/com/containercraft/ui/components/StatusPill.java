package com.containercraft.ui.components;

import com.containercraft.lifecycle.LifecycleState;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.shape.Circle;

/**
 * A small rounded label with a colored dot: "Supervising", "Starting", "Stopped", "Problem". The word
 * always carries the meaning; the dot color only repeats it (status is never shown by color alone).
 */
public final class StatusPill extends HBox {

    /** The four kinds of status, each with its own style class (colors live in the stylesheet). */
    public enum Kind {
        GOOD("pill-good"), BUSY("pill-busy"), IDLE("pill-idle"), WARN("pill-warn"), BAD("pill-bad");

        final String style;

        Kind(String style) {
            this.style = style;
        }
    }

    private final Circle dot = new Circle(4);
    private final Label text = new Label();

    public StatusPill() {
        super(7);
        setAlignment(Pos.CENTER_LEFT);
        dot.getStyleClass().add("pill-dot");
        getChildren().addAll(dot, text);
        getStyleClass().add("status-pill");
        setMaxHeight(USE_PREF_SIZE);                           // a compact pill, never stretched by its parent
        setMinHeight(USE_PREF_SIZE);
        setMinWidth(USE_PREF_SIZE);                            // a state is never cut to "Cras..."
    }

    /** A pill for an instance or workload state, e.g. "Running", "Crash loop". */
    public static StatusPill of(LifecycleState state) {
        StatusPill p = new StatusPill();
        p.set(state);
        return p;
    }

    public void set(LifecycleState state) {
        set(kind(state), label(state));
    }

    /** RUNNING is good; starting and restarting are busy; stopped is idle; unhealthy warns; failures are bad. */
    public static Kind kind(LifecycleState s) {
        return switch (s) {
            case RUNNING -> Kind.GOOD;
            case PENDING, STARTING, RESTARTING, BACKOFF, STOPPING -> Kind.BUSY;
            case STOPPED, EXITED -> Kind.IDLE;
            case UNHEALTHY -> Kind.WARN;
            case FAILED, CRASH_LOOP -> Kind.BAD;
        };
    }

    /** "CRASH_LOOP" becomes "Crash loop". */
    public static String label(LifecycleState s) {
        String n = s.name().replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    public void set(Kind kind, String label) {
        for (Kind k : Kind.values()) {
            getStyleClass().remove(k.style);
        }
        getStyleClass().add(kind.style);
        text.setText(label);
    }
}
