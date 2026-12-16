package com.containercraft.ui.components;

import com.containercraft.events.DomainEvent;
import com.containercraft.ui.Format;
import com.containercraft.ui.model.EventText;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * The live event feed as a vertical timeline (newest at the top): a colored icon per event, a title in
 * plain words, the detail line and the local time. Follows an observable list of events (the
 * connection's) and can be filtered, e.g. to one workload.
 */
public final class EventTimeline extends ListView<DomainEvent> {

    private final ObservableList<DomainEvent> source;
    private final ObservableList<DomainEvent> shown = FXCollections.observableArrayList();
    private Predicate<DomainEvent> filter = e -> true;
    private final int limit;
    private boolean oldestFirst;

    /** @param limit at most this many events are shown */
    public EventTimeline(ObservableList<DomainEvent> source, int limit) {
        this.source = source;
        this.limit = limit;
        setItems(shown);
        getStyleClass().add("event-timeline");
        setCellFactory(v -> new Cell());
        setFocusTraversable(false);
        Label empty = new Label("No events yet. Deploy, stop or crash a workload and it shows up here.");
        empty.getStyleClass().add("text-muted");
        empty.setWrapText(true);
        setPlaceholder(empty);
        source.addListener((ListChangeListener<DomainEvent>) c -> reload());
        reload();
    }

    /** True: oldest at the top, read like a story (an incident's timeline); default newest first. */
    public void setOldestFirst(boolean oldestFirst) {
        this.oldestFirst = oldestFirst;
        reload();
    }

    public void setFilter(Predicate<DomainEvent> filter) {
        this.filter = filter;
        reload();
    }

    private void reload() {
        List<DomainEvent> list = new ArrayList<>();
        for (int i = source.size() - 1; i >= 0 && list.size() < limit; i--) {
            DomainEvent e = source.get(i);
            if (filter.test(e)) {
                list.add(e);
            }
        }
        if (oldestFirst) {
            java.util.Collections.reverse(list);
        }
        shown.setAll(list);
    }

    private static Lucide icon(DomainEvent e) {
        return switch (e.type()) {
            case PROCESS_STARTED, RESTART_COMPLETED, HEALTH_RECOVERED -> Lucide.CHECK;
            case PROCESS_CRASHED -> Lucide.X;
            case CRASH_LOOP_ENTERED -> Lucide.ALERT_OCTAGON;
            case RESTART_REQUESTED, RESTART_STARTED, WORKLOAD_RESTARTED -> Lucide.ROTATE_CW;
            case PROCESS_STARTING, WORKLOAD_STARTED -> Lucide.PLAY;
            case PROCESS_STOPPING, PROCESS_STOPPED, WORKLOAD_STOPPED, PROCESS_EXITED -> Lucide.SQUARE;
            case CHAOS_INJECTED -> Lucide.ZAP;
            case HEALTH_CHECK_FAILED -> Lucide.HEART_PULSE;
            case WORKLOAD_CREATED, WORKLOAD_RESTORED -> Lucide.PACKAGE_OPEN;
            case WORKLOAD_SCALED -> Lucide.LAYERS;
            case WORKLOAD_REMOVED -> Lucide.TRASH;
            case STRATEGY_CHANGED, RECOMMENDATION_MADE, RECOMMENDATION_APPROVED, RECOMMENDATION_REJECTED -> Lucide.SLIDERS;
            default -> Lucide.ACTIVITY;
        };
    }

    private static final class Cell extends ListCell<DomainEvent> {
        private final LucideIcon icon = new LucideIcon(Lucide.ACTIVITY, 14);
        private final StackPane badge = new StackPane(icon);
        private final Region rail = new Region();
        private final Label title = new Label();
        private final Label detail = new Label();
        private final Label time = new Label();
        private final HBox row;

        Cell() {
            badge.getStyleClass().add("tl-badge");
            rail.getStyleClass().add("tl-rail");
            VBox.setVgrow(rail, Priority.ALWAYS);
            VBox marker = new VBox(4, badge, rail);
            marker.setAlignment(Pos.TOP_CENTER);
            marker.setMinWidth(28);
            title.getStyleClass().add("tl-title");
            detail.getStyleClass().add("tl-detail");
            detail.setWrapText(true);
            detail.setMinHeight(Region.USE_PREF_SIZE);
            time.getStyleClass().add("tl-time");
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            HBox head = new HBox(8, title, gap, time);
            head.setAlignment(Pos.CENTER_LEFT);
            VBox text = new VBox(2, head, detail);
            HBox.setHgrow(text, Priority.ALWAYS);
            text.setMinWidth(0);
            row = new HBox(10, marker, text);
            row.getStyleClass().add("tl-row");
            getStyleClass().add("tl-cell");
            setPrefWidth(0);                                   // let the list's width decide, so text wraps
        }

        @Override
        protected void updateItem(DomainEvent e, boolean empty) {
            super.updateItem(e, empty);
            if (empty || e == null) {
                setGraphic(null);
                return;
            }
            badge.getStyleClass().removeAll("tl-good", "tl-bad", "tl-busy", "tl-warn", "tl-info");
            badge.getStyleClass().add(switch (EventText.tone(e)) {
                case GOOD -> "tl-good";
                case BAD -> "tl-bad";
                case BUSY -> "tl-busy";
                case WARN -> "tl-warn";
                case INFO -> "tl-info";
            });
            icon.setIcon(icon(e));
            title.setText(EventText.title(e));
            String d = EventText.detail(e);
            detail.setText(d);
            detail.setVisible(!d.isEmpty());
            detail.setManaged(!d.isEmpty());
            time.setText(Format.time(e.at()));
            setGraphic(row);
        }
    }
}
