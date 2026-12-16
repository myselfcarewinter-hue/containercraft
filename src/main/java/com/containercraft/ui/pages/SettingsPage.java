package com.containercraft.ui.pages;

import atlantafx.base.controls.ToggleSwitch;
import atlantafx.base.theme.Styles;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.Dialogs;
import javafx.beans.binding.Bindings;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;

import java.io.File;
import java.nio.file.Path;

/** Settings: appearance, the data folder (open it, switch to another one), startup notes, about. */
public final class SettingsPage {

    private SettingsPage() {
    }

    public static Node create(AppContext ctx) {
        VBox column = new VBox(16, appearance(ctx), dataFolder(ctx), startupNotes(ctx), about());
        column.setMaxWidth(760);
        column.setMinHeight(Region.USE_PREF_SIZE);
        column.setPadding(new Insets(0, 0, 24, 0));
        ScrollPane scroll = new ScrollPane(column);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("page-scroll");
        return scroll;
    }

    /**
     * A card: a styled VBox. (AtlantaFX's Card control measures its body without the width, so wrapped
     * text was cut off; a VBox lays out wrapping labels correctly.)
     */
    private static VBox card(String title, String subtitle, Node body) {
        Label t = new Label(title);
        t.getStyleClass().add("card-title");
        Label s = new Label(subtitle);
        s.getStyleClass().add(Styles.TEXT_MUTED);
        s.setWrapText(true);
        s.setMinHeight(Region.USE_PREF_SIZE);
        VBox c = new VBox(12, new VBox(2, t, s), body);
        c.getStyleClass().add("panel");
        c.setMinHeight(Region.USE_PREF_SIZE);
        return c;
    }

    private static Node appearance(AppContext ctx) {
        ToggleSwitch dark = new ToggleSwitch();
        dark.selectedProperty().bindBidirectional(ctx.theme().darkProperty());
        Label l = new Label("Dark mode");
        Label hint = new Label("Shortcut: Ctrl+T. Remembered for your Windows user.");
        hint.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox row = new HBox(12, new VBox(2, l, hint), gap, dark);
        row.setAlignment(Pos.CENTER_LEFT);

        ToggleSwitch motion = new ToggleSwitch();
        motion.selectedProperty().bindBidirectional(ctx.theme().reduceMotionProperty());
        Label ml = new Label("Reduce motion");
        Label mh = new Label("Shows the Dashboard's dotted waves as a still picture.");
        mh.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        Region gap2 = new Region();
        HBox.setHgrow(gap2, Priority.ALWAYS);
        HBox row2 = new HBox(12, new VBox(2, ml, mh), gap2, motion);
        row2.setAlignment(Pos.CENTER_LEFT);
        TextField name = new TextField();
        name.setPrefColumnCount(14);
        name.textProperty().bindBidirectional(ctx.theme().userNameProperty());
        Label nl = new Label("Your name");
        Label nh = new Label("Used in the Dashboard greeting. Leave it empty for no name.");
        nh.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        Region gap3 = new Region();
        HBox.setHgrow(gap3, Priority.ALWAYS);
        HBox row3 = new HBox(12, new VBox(2, nl, nh), gap3, name);
        row3.setAlignment(Pos.CENTER_LEFT);
        return card("Appearance", "Theme, animation and greeting for the whole app.", new VBox(14, row3, row, row2));
    }

    private static Node dataFolder(AppContext ctx) {
        TextField path = new TextField();
        path.setEditable(false);
        path.textProperty().bind(Bindings.createStringBinding(
                () -> ctx.connection().dataDirProperty().get() == null ? "" : ctx.connection().dataDirProperty().get().toString(),
                ctx.connection().dataDirProperty()));
        HBox.setHgrow(path, Priority.ALWAYS);

        Button open = new Button("Open in Explorer", new LucideIcon(Lucide.EXTERNAL_LINK));
        open.setOnAction(e -> {
            Path dir = ctx.connection().dataDirProperty().get();
            if (dir != null) {
                ctx.host().showDocument(dir.toUri().toString());
            }
        });
        Button other = new Button("Use another folder...", new LucideIcon(Lucide.FOLDER));
        other.setOnAction(e -> chooseFolder(ctx));

        Label note = new Label("The folder holds the saved workloads, the event log (events.jsonl), process logs and "
                + "reports. Only one Container Craft (this app or the shell) can use a folder at a time.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        HBox buttons = new HBox(8, open, other);
        VBox body = new VBox(10, new HBox(8, path), buttons, note);
        return card("Data folder", "Where this app keeps its state.", body);
    }

    /** Lets the user pick another folder; stops the current processes only after a confirmation. */
    public static void chooseFolder(AppContext ctx) {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Choose a Container Craft data folder");
        Path current = ctx.connection().dataDirProperty().get();
        if (current != null && current.getParent() != null && current.getParent().toFile().isDirectory()) {
            chooser.setInitialDirectory(current.getParent().toFile());
        }
        File picked = chooser.showDialog(ctx.stage());
        if (picked == null || picked.toPath().toAbsolutePath().equals(current)) {
            return;
        }
        boolean supervising = ctx.connection().service() != null;
        if (supervising && !Dialogs.confirm(ctx.stage(), "Switch data folder", "Switch to " + picked.getName() + "?",
                "The processes supervised from the current folder are stopped first. They are started again "
                        + "the next time this folder is opened.", "Stop and switch", true)) {
            return;
        }
        ctx.connection().connect(picked.toPath());
    }

    private static Node startupNotes(AppContext ctx) {
        VBox list = new VBox(6);
        Runnable refresh = () -> {
            list.getChildren().clear();
            if (ctx.connection().startupNotes().isEmpty()) {
                Label none = new Label("Nothing to report: no saved workloads, leftover processes or warnings.");
                none.getStyleClass().add(Styles.TEXT_MUTED);
                list.getChildren().add(none);
            }
            for (String n : ctx.connection().startupNotes()) {
                LucideIcon icon = new LucideIcon(n.startsWith("Warning") ? Lucide.ALERT_TRIANGLE : Lucide.INFO);
                icon.getStyleClass().add(n.startsWith("Warning") ? "icon-warning" : "icon-muted");
                Label l = new Label(n, icon);
                l.setWrapText(true);
                l.setMinHeight(Region.USE_PREF_SIZE);
                list.getChildren().add(l);
            }
        };
        ctx.connection().startupNotes().addListener((ListChangeListener<String>) c -> refresh.run());
        refresh.run();
        return card("Last start", "What was found when the data folder was opened.", list);
    }

    private static Node about() {
        String javafx = System.getProperty("javafx.runtime.version", "?");
        Label l = new Label("Container Craft 0.1.0\nJava " + System.getProperty("java.version")
                + " · JavaFX " + javafx + "\n\nA process supervisor, not a container runtime: no isolation and no CPU "
                + "or memory enforcement. CPU and memory values exist only in the simulation and are estimates. "
                + "Recommendations are a weighted score of measured metrics, not machine learning.");
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        return card("About", "Version and what this tool is.", l);
    }
}
