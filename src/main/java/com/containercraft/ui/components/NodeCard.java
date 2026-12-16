package com.containercraft.ui.components;

import com.containercraft.ui.model.SimRuns;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.Locale;

/**
 * One simulated worker node: its name and state, CPU and memory meters (assigned at the end of the run
 * against capacity, with the exact numbers as text), its load over the run, and the instances placed
 * on it. Every value is a simulated estimate and the card says so.
 */
public final class NodeCard extends VBox {

    public NodeCard(SimRuns.NodeState n) {
        LucideIcon icon = new LucideIcon(Lucide.SERVER, 15);
        icon.getStyleClass().add("stat-icon");
        StackPane iconBox = new StackPane(icon);
        iconBox.getStyleClass().add("stat-icon-box");
        Label name = new Label(n.id());
        name.getStyleClass().add("card-title");
        StatusPill pill = new StatusPill();
        if (n.overloaded()) {
            pill.set(StatusPill.Kind.BAD, "Overloaded");
        } else if (n.instances().isEmpty()) {
            pill.set(StatusPill.Kind.IDLE, "Empty");
        } else {
            pill.set(StatusPill.Kind.GOOD, "Healthy");
        }
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox head = new HBox(10, iconBox, name, gap, pill);
        head.setAlignment(Pos.CENTER_LEFT);

        VBox meters = new VBox(8,
                meter("CPU", n.cpuShare(), n.usedCpu() + "m of " + n.cpuCapacity() + "m"),
                meter("Memory", n.memoryShare(), n.usedMemory() + " of " + n.memoryCapacity() + " MB"));

        Label load = new Label(n.metrics() == null ? "No load samples."
                : String.format(Locale.ROOT, "Over the run: mean load %.0f%%, peak %.0f%%, overloaded %.0f%% of the time.",
                n.metrics().meanLoad() * 100, n.metrics().peakLoad() * 100, n.metrics().overloadedFraction() * 100));
        load.getStyleClass().addAll("text-muted", "text-small");
        load.setWrapText(true);
        load.setMinHeight(Region.USE_PREF_SIZE);

        FlowPane chips = new FlowPane(6, 6);
        for (String id : n.instances()) {
            Label c = new Label(id);
            c.getStyleClass().addAll("replay-chip", "mono");
            chips.getChildren().add(c);
        }
        if (n.instances().isEmpty()) {
            Label none = new Label("No instance placed here at the end.");
            none.getStyleClass().addAll("text-muted", "text-small");
            chips.getChildren().add(none);
        }
        getChildren().addAll(head, meters, load, chips);
        setSpacing(12);
        getStyleClass().add("panel");
        setMinHeight(Region.USE_PREF_SIZE);
        setMinWidth(0);
    }

    /** A labelled meter: "CPU  [=====     ]  1500m of 4000m (38%)"; amber from 85%, red over 100%. */
    static HBox meter(String label, double share, String text) {
        Label l = new Label(label);
        l.getStyleClass().add("meter-label");
        l.setMinWidth(58);
        ProgressBar bar = new ProgressBar(Math.min(1, Math.max(0, share)));
        bar.getStyleClass().addAll("meter", share > 1 ? "meter-bad" : share >= 0.85 ? "meter-warn" : "meter-ok");
        bar.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(bar, Priority.ALWAYS);
        Label v = new Label(text + String.format(Locale.ROOT, " (%.0f%%)", share * 100));
        v.getStyleClass().add("meter-value");
        v.setMinWidth(Region.USE_PREF_SIZE);
        HBox row = new HBox(10, l, bar, v);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }
}
