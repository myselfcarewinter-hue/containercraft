package com.containercraft.ui.pages;

import atlantafx.base.theme.Styles;
import com.containercraft.control.WorkloadView;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.LiveData;
import com.containercraft.ui.WorkloadActions;
import com.containercraft.ui.components.DottedWaves;
import com.containercraft.ui.components.EventTimeline;
import com.containercraft.ui.components.InstancesChart;
import com.containercraft.ui.components.StatTile;
import com.containercraft.ui.components.StatusPill;
import com.containercraft.ui.model.FleetSummary;
import com.containercraft.ui.model.History;
import com.containercraft.ui.model.WorkloadStatus;
import com.containercraft.util.Durations;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import com.containercraft.ui.components.ResponsiveColumns;
import com.containercraft.ui.components.MeshLettering;
import com.containercraft.ui.Fonts;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The Dashboard: a header that says in one sentence how things are (over the animated dotted waves),
 * four number tiles with trend lines, the "instances running" chart, the workloads at a glance, what
 * needs attention (with a button to act) and the live event timeline. Everything comes from
 * {@link LiveData} snapshots and the connection's events; numbers cover the time since this app
 * opened the folder, and the page says so.
 */
public final class DashboardPage {

    private final AppContext ctx;
    private final WorkloadActions actions;
    private final Consumer<String> openWorkload;
    private final Label heroTitle = new Label();
    private final Label heroText = new Label();
    private final StatTile running = new StatTile(Lucide.ACTIVITY, "Instances running");
    private final StatTile attention = new StatTile(Lucide.ALERT_TRIANGLE, "Need attention");
    private final StatTile restarts = new StatTile(Lucide.ROTATE_CW, "Automatic restarts");
    private final StatTile availability = new StatTile(Lucide.TRENDING_UP, "Availability");
    private final InstancesChart chart = new InstancesChart();
    private final VBox glance = new VBox(8);
    private final VBox attentionList = new VBox(8);
    private final ScrollPane root;

    /** @param openWorkload shows a workload on the Workloads page */
    public DashboardPage(AppContext ctx, Consumer<String> openWorkload) {
        this.ctx = ctx;
        this.actions = new WorkloadActions(ctx);
        this.openWorkload = openWorkload;

        attention.setTint("tint-pink");
        restarts.setTint("tint-blue");
        availability.setTint("tint-mint");
        // Responsive: 4 tiles in a row on wide windows, 2 x 2 on narrower ones, stacked when very narrow.
        ResponsiveColumns tiles = new ResponsiveColumns(16, List.of(running, attention, restarts, availability), List.of(
                new ResponsiveColumns.Breakpoint(900, 25, 25, 25, 25),
                new ResponsiveColumns.Breakpoint(440, 50, 50)));
        VBox left = new VBox(16,
                panel("Instances running", "Last 10 minutes, as seen by this app. Hover for exact numbers.", chart),
                panel("Workloads", "Click a workload to control it.", glance));
        EventTimeline timeline = new EventTimeline(ctx.connection().events(), 60);
        timeline.setPrefHeight(420);
        timeline.setMinHeight(260);
        VBox right = new VBox(16,
                panel("Needs attention", "Instances that stopped recovering by themselves.", attentionList),
                panel("Live events", "Newest first. The full log is events.jsonl in the data folder.", timeline));
        // Chart and workloads beside attention and events; one column below 860 px.
        ResponsiveColumns lower = new ResponsiveColumns(16, List.of(left, right), List.of(
                new ResponsiveColumns.Breakpoint(860, 62, 38)));

        VBox column = new VBox(16, hero(), tiles, lower);
        column.setMinHeight(Region.USE_PREF_SIZE);
        root = new ScrollPane(column);
        root.setFitToWidth(true);
        root.getStyleClass().add("page-scroll");

        ctx.live().snapshot().addListener((o, a, s) -> show(s));
        show(ctx.live().current());
    }

    public Node node() {
        return root;
    }

    // ------------------------------------------------------------------ layout

    private Node hero() {
        DottedWaves waves = new DottedWaves();
        waves.animatedProperty().bind(ctx.theme().reduceMotionProperty().not());
        heroTitle.getStyleClass().add("hero-title");
        heroText.getStyleClass().add("hero-text");
        heroText.setWrapText(true);
        heroText.setMaxWidth(620);
        // Always room for two lines: the text changes with every restart, and a 1 <-> 2 line change made
        // everything below (tiles, trend lines) jump up and down under the mouse.
        heroText.fontProperty().addListener((o, a, f) -> heroText.setMinHeight(twoLines(f)));
        heroText.setMinHeight(twoLines(heroText.getFont()));

        Button deploy = new Button("Deploy workload", new LucideIcon(Lucide.PLUS));
        deploy.getStyleClass().add(Styles.ACCENT);
        deploy.setOnAction(e -> DeployDialog.open(ctx));
        Button folder = new Button("Open data folder", new LucideIcon(Lucide.FOLDER));
        folder.setOnAction(e -> {
            var d = ctx.connection().dataDirProperty().get();
            if (d != null) {
                ctx.host().showDocument(d.toUri().toString());
            }
        });
        HBox buttons = new HBox(10, deploy, folder);
        buttons.setPadding(new javafx.geometry.Insets(6, 0, 0, 0));
        Label eyebrow = new Label();
        eyebrow.textProperty().bind(javafx.beans.binding.Bindings.createStringBinding(
                () -> greeting(java.time.LocalTime.now(), ctx.theme().userNameProperty().get()),
                ctx.theme().userNameProperty()));
        eyebrow.getStyleClass().add("hero-eyebrow");
        // The product name as a silk headline that ripples and billows under the mouse (MeshLettering).
        MeshLettering headline = new MeshLettering("Container Craft", Fonts.headline(46));
        headline.animatedProperty().bind(ctx.theme().reduceMotionProperty().not());
        VBox text = new VBox(6, eyebrow, headline, heroTitle, heroText, buttons);
        text.setAlignment(Pos.CENTER_LEFT);
        text.getStyleClass().add("hero-content");
        text.setPickOnBounds(false);

        StackPane hero = new StackPane(waves, text);
        StackPane.setAlignment(text, Pos.CENTER_LEFT);
        hero.getStyleClass().add("hero");
        hero.setMinHeight(Region.USE_PREF_SIZE);
        // Rounded corners: clip the canvas (not the panel, so its shadow stays) to the panel's shape.
        javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle();
        clip.setArcWidth(40);
        clip.setArcHeight(40);
        clip.widthProperty().bind(hero.widthProperty());
        clip.heightProperty().bind(hero.heightProperty());
        waves.setClip(clip);
        return hero;
    }

    private static double twoLines(javafx.scene.text.Font f) {
        javafx.scene.text.Text t = new javafx.scene.text.Text("Ag\nAg");
        t.setFont(f);
        return Math.ceil(t.getLayoutBounds().getHeight());
    }

    /** "Good evening, Katir": the local time of day and the name from Settings (left out when blank). */
    static String greeting(java.time.LocalTime t, String name) {
        int h = t.getHour();
        String g = h < 5 ? "Good evening" : h < 12 ? "Good morning" : h < 18 ? "Good afternoon" : "Good evening";
        return name == null || name.isBlank() ? g : g + ", " + name.strip();
    }

    static VBox panel(String title, String subtitle, Node body) {
        Label t = new Label(title);
        t.getStyleClass().add("card-title");
        Label s = new Label(subtitle);
        s.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        s.setWrapText(true);
        s.setMinHeight(Region.USE_PREF_SIZE);
        VBox p = new VBox(12, new VBox(2, t, s), body);
        p.getStyleClass().add("panel");
        p.setMinHeight(Region.USE_PREF_SIZE);
        p.setMinWidth(0);
        return p;
    }

    // ------------------------------------------------------------------ data

    private void show(LiveData.Snapshot snap) {
        FleetSummary s = snap.summary();
        List<History.Sample> h = ctx.live().history().samples();
        showHero(s);

        running.setValue(s.workloads() == 0 ? "-" : s.up() + " / " + s.desired());
        running.setCaption(s.workloads() == 0 ? "Nothing deployed yet."
                : s.busy() > 0 ? s.busy() + " starting or restarting" : "Running / desired, stopped workloads excluded.");
        running.setTrend(times(h), series(h, x -> (double) x.up()), 0.0,
                texts(h, x -> x.up() + " of " + x.desired() + " running"));

        attention.setValue(Integer.toString(s.problems()));
        attention.setCaption(s.problems() == 0 ? "Nothing is failing."
                : s.attention().stream().map(FleetSummary.Attention::instanceId).limit(3)
                .collect(Collectors.joining(", ")) + (s.problems() > 3 ? "..." : ""));
        attention.setBadge(s.problems() == 0 ? null : "action needed",
                s.problems() == 0 ? StatTile.Tone.GOOD : StatTile.Tone.BAD);
        attention.setTrend(times(h), series(h, x -> (double) x.problems()), 0.0,
                texts(h, x -> x.problems() + (x.problems() == 1 ? " needs" : " need") + " attention"));

        int recent = ctx.live().history().restartsWithin(Duration.ofMinutes(5));
        restarts.setValue(Integer.toString(s.restarts()));
        restarts.setCaption("Since this app opened the folder. Each one is a failure the strategy handled.");
        restarts.setBadge(recent == 0 ? null : "+" + recent + " in 5 min", StatTile.Tone.BAD);
        restarts.setTrend(times(h), series(h, x -> (double) x.restarts()), null,
                texts(h, x -> x.restarts() + (x.restarts() == 1 ? " restart" : " restarts") + " so far"));

        availability.setValue(s.availability().map(a -> String.format(Locale.ROOT, "%.1f%%", a * 100)).orElse("-"));
        availability.setCaption(s.workloads() == 0 ? "Nothing deployed yet."
                : s.availability().isEmpty() ? "No workload is running. Stopped workloads are not counted."
                : "Downtime " + Durations.format(s.downtime()) + " since the folder was opened (time stopped by you "
                + "does not count). Average of running workloads.");
        availability.setTrend(times(h), series(h, x -> (double) x.downtime().toMillis()), null,
                texts(h, x -> "downtime " + Durations.format(x.downtime()) + " so far"));

        chart.setSamples(h);
        showGlance(snap);
        showAttention(s);
    }

    private static List<Double> series(List<History.Sample> h, Function<History.Sample, Double> f) {
        return h.stream().map(f).toList();
    }

    private static List<java.time.Instant> times(List<History.Sample> h) {
        return h.stream().map(History.Sample::at).toList();
    }

    /** The text a trend point shows when pointed at, clicked or touched. */
    private static List<String> texts(List<History.Sample> h, Function<History.Sample, String> f) {
        return h.stream().map(f).toList();
    }

    private void showHero(FleetSummary s) {
        if (s.workloads() == 0) {
            heroTitle.setText("No workloads yet");
            heroText.setText("Deploy a program and Container Craft keeps it running: when it crashes, the restart "
                    + "strategy you chose decides whether and when to start it again.");
        } else if (s.problems() > 0) {
            heroTitle.setText(s.problems() + (s.problems() == 1 ? " instance needs" : " instances need") + " attention");
            heroText.setText(s.up() + " of " + s.desired() + " desired instances are running. See \"Needs attention\" "
                    + "below for what failed and what you can do.");
        } else if (s.stopped() == s.workloads()) {
            heroTitle.setText(s.workloads() == 1 ? "The workload is stopped" : "All " + s.workloads() + " workloads are stopped");
            heroText.setText("Stopped workloads stay down until you start them. Nothing restarts by itself.");
        } else if (s.healthy()) {
            int active = s.workloads() - s.stopped();
            heroTitle.setText(active == 1 ? "1 workload, all healthy" : "All " + active + " workloads healthy");
            heroText.setText(s.up() + " of " + s.desired() + " instances running · " + s.restarts()
                    + " automatic restart" + (s.restarts() == 1 ? "" : "s") + " since this app opened the folder"
                    + (s.stopped() > 0 ? " · " + s.stopped() + " stopped by you" : "") + ".");
        } else {
            heroTitle.setText("Bringing instances up");
            heroText.setText(s.up() + " of " + s.desired() + " desired instances are running; "
                    + s.busy() + " starting or restarting.");
        }
    }

    private void showGlance(LiveData.Snapshot snap) {
        glance.getChildren().clear();
        if (snap.workloads().isEmpty()) {
            Label none = new Label("No workloads deployed.");
            none.getStyleClass().add(Styles.TEXT_MUTED);
            glance.getChildren().add(none);
            return;
        }
        Map<String, WorkloadMetrics> m = snap.metrics().stream()
                .collect(Collectors.toMap(WorkloadMetrics::workload, Function.identity(), (a, b) -> b));
        for (WorkloadView v : snap.workloads()) {
            WorkloadStatus st = WorkloadStatus.of(v);
            StatusPill pill = new StatusPill();
            pill.set(StatusPill.Kind.valueOf(st.level().name()), st.label());
            Label name = new Label(v.name());
            name.getStyleClass().add("glance-name");
            Label strategy = new Label(v.config().restartStrategy());
            strategy.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
            VBox who = new VBox(1, name, strategy);
            who.setMinWidth(0);
            HBox.setHgrow(who, Priority.ALWAYS);
            Label count = new Label(v.running() + "/" + v.config().desiredInstances());
            count.getStyleClass().add("glance-num");
            WorkloadMetrics wm = m.get(v.name());
            Label restartsLabel = new Label(wm == null ? "-" : wm.restarts() + " restarts");
            restartsLabel.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
            restartsLabel.setMinWidth(80);
            LucideIcon go = new LucideIcon(Lucide.CHEVRON_RIGHT);
            go.getStyleClass().add("icon-muted");
            // Running / desired as a bar; red while something fails, green when all are up.
            int desired = v.config().desiredInstances();
            ProgressBar bar = new ProgressBar(desired == 0 ? 0 : Math.min(1.0, (double) v.running() / desired));
            bar.getStyleClass().add("glance-bar");
            if (st.level() == WorkloadStatus.Level.BAD) {
                bar.getStyleClass().add("bar-bad");
            } else if (desired > 0 && v.running() >= desired) {
                bar.getStyleClass().add("bar-full");
            }
            bar.setVisible(desired > 0);
            javafx.scene.control.Tooltip.install(bar, new javafx.scene.control.Tooltip(
                    v.running() + " of " + desired + " instances running"));
            HBox row = new HBox(12, who, restartsLabel, bar, count, pill, go);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("glance-row");
            row.setOnMouseClicked(e -> openWorkload.accept(v.name()));
            glance.getChildren().add(row);
        }
    }

    private void showAttention(FleetSummary s) {
        attentionList.getChildren().clear();
        if (s.attention().isEmpty()) {
            LucideIcon ok = new LucideIcon(Lucide.CHECK_CIRCLE);
            ok.getStyleClass().add("icon-success");
            Label l = new Label(s.workloads() == 0 ? "Nothing to watch yet." : "All clear: nothing is failing.", ok);
            l.getStyleClass().add(Styles.TEXT_MUTED);
            HBox box = new HBox(l);
            box.getStyleClass().add("all-clear");
            attentionList.getChildren().add(box);
            return;
        }
        for (FleetSummary.Attention a : s.attention().stream().limit(6).toList()) {
            StatusPill pill = StatusPill.of(a.state());
            Label id = new Label(a.instanceId());
            id.getStyleClass().add("glance-name");
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            HBox head = new HBox(8, id, gap, pill);
            head.setAlignment(Pos.CENTER_LEFT);
            Label d = new Label(a.detail());
            d.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
            d.setWrapText(true);
            d.setMinHeight(Region.USE_PREF_SIZE);
            boolean unhealthy = a.state() == com.containercraft.lifecycle.LifecycleState.UNHEALTHY;
            Button start = unhealthy ? new Button("Restart " + a.workload(), new LucideIcon(Lucide.ROTATE_CW))
                    : new Button("Start again", new LucideIcon(Lucide.PLAY));
            start.getStyleClass().add(Styles.SMALL);
            start.setOnAction(e -> {
                if (unhealthy) {
                    actions.restart(a.workload());
                } else {
                    actions.start(a.workload());
                }
            });
            Button open = new Button("Open " + a.workload());
            open.getStyleClass().addAll(Styles.SMALL, Styles.FLAT);
            open.setOnAction(e -> openWorkload.accept(a.workload()));
            HBox btns = new HBox(6, start, open);
            VBox item = new VBox(6, head, d, btns);
            item.getStyleClass().add("attention-item");
            attentionList.getChildren().add(item);
        }
    }
}
