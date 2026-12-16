package com.containercraft.ui.pages;

import atlantafx.base.theme.Styles;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.control.WorkloadView;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.model.DeployForm;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;

import java.io.File;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * "Deploy workload": a form with the same options as the shell's {@code deploy} command. Fields are
 * checked as you type ({@link DeployForm}); a message appears under a field once you have left it, and
 * under every field when you press Deploy. Deploying runs in the background; the dialog closes when the
 * workload is registered and its instances are launched.
 */
public final class DeployDialog {

    /** Restart strategies offered in the list; any valid strategy text can be typed. */
    static final List<String> STRATEGIES = List.of("on-failure", "always",
            "backoff:initial=1s,max=30s,attempts=5", "circuit-breaker:threshold=3,window=60s,cooldown=30s");

    private final AppContext ctx;
    private final Dialog<ButtonType> dialog = new Dialog<>();
    private final TextField name = new TextField();
    private final TextField command = new TextField();
    private final TextField dir = new TextField();
    private final TextField instances = new TextField("1");
    private final ComboBox<String> strategy = new ComboBox<>();
    private final TextField port = new TextField();
    private final TextArea env = new TextArea();
    private final TextField cpu = new TextField("250");
    private final TextField memory = new TextField("128");
    private final Map<String, Label> errorLabels = new HashMap<>();
    private final Map<String, Node> fields = new HashMap<>();
    private final Set<String> touched = new HashSet<>();
    private final Label formError = new Label();
    private boolean showAll;
    private boolean deploying;

    private DeployDialog(AppContext ctx) {
        this.ctx = ctx;
    }

    /** Opens the dialog; returns at once (the dialog is not modal-blocking for the caller's code). */
    public static void open(AppContext ctx) {
        new DeployDialog(ctx).show();
    }

    private void show() {
        dialog.initOwner(ctx.stage());
        dialog.setTitle("Deploy workload");
        dialog.setHeaderText(null);
        ButtonType deployType = new ButtonType("Deploy", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, deployType);
        dialog.getDialogPane().setContent(form());
        com.containercraft.ui.Dialogs.styleLike(dialog.getDialogPane(), ctx.stage());
        dialog.getDialogPane().getStyleClass().add("deploy-dialog");
        dialog.setResizable(true);

        Button deploy = (Button) dialog.getDialogPane().lookupButton(deployType);
        deploy.getStyleClass().add(Styles.ACCENT);
        deploy.setGraphic(new LucideIcon(Lucide.CLOUD_UPLOAD));
        deploy.addEventFilter(ActionEvent.ACTION, e -> {
            e.consume();                                       // the dialog closes only after a successful deploy
            submit(deploy);
        });
        dialog.setOnCloseRequest(e -> {
            if (deploying) {
                e.consume();                                   // wait for the background deploy to finish
            }
        });
        name.requestFocus();
        dialog.show();
    }

    private Node form() {
        name.setPromptText("e.g. web");
        command.setPromptText("e.g. python app.py");   // samples/ only exists next to the project, not when installed
        command.getStyleClass().add("mono");
        dir.setPromptText("Optional: folder to run in (default: current folder)");
        port.setPromptText("Blank = process alive");
        env.setPromptText("KEY=VALUE, one per line (optional)");
        env.setPrefRowCount(3);
        env.getStyleClass().add("mono");
        strategy.getItems().setAll(STRATEGIES);
        strategy.setEditable(true);
        strategy.setValue(STRATEGIES.get(0));
        strategy.setMaxWidth(Double.MAX_VALUE);

        Button browse = new Button(null, new LucideIcon(Lucide.FOLDER));
        browse.getStyleClass().add(Styles.BUTTON_ICON);
        browse.setOnAction(e -> {
            DirectoryChooser ch = new DirectoryChooser();
            ch.setTitle("Working folder for the workload");
            File f = ch.showDialog(dialog.getDialogPane().getScene().getWindow());
            if (f != null) {
                dir.setText(f.getAbsolutePath());
            }
        });
        HBox.setHgrow(dir, Priority.ALWAYS);
        HBox dirRow = new HBox(6, dir, browse);

        MenuButton examples = new MenuButton("Use an example", new LucideIcon(Lucide.BOOK_OPEN));
        examples.getStyleClass().addAll(Styles.FLAT, Styles.SMALL);
        examples.getItems().addAll(
                example("ticker: prints a line every second (stays up)", "ticker", "python", "ticker.py", "on-failure"),
                example("flaky: crashes after 2 seconds (shows restarts)", "flaky", "python", "flaky.py",
                        "backoff:initial=1s,max=30s,attempts=5"),
                example("java: the Hello sample (exits at once)", "hello", "java", "Hello.java", "on-failure"));

        GridPane g = new GridPane();
        g.setHgap(14);
        g.setVgap(4);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setMinWidth(130);
        ColumnConstraints c2 = new ColumnConstraints();
        c2.setHgrow(Priority.ALWAYS);
        c2.setMinWidth(380);
        g.getColumnConstraints().addAll(c1, c2);
        int row = 0;
        row = add(g, row, "Name", DeployForm.NAME, name, null, name);
        row = add(g, row, "Command", DeployForm.COMMAND, command,
                "Program and arguments, quoted like in a terminal. Container Craft starts it as a normal process.", command);
        row = add(g, row, "Working folder", DeployForm.DIR, dirRow, null, dir);
        row = add(g, row, "Instances", DeployForm.INSTANCES, instances, "How many copies to keep running.", instances);
        row = add(g, row, "Restart strategy", DeployForm.STRATEGY, strategy,
                "What happens when an instance fails. You can change it later.", strategy.getEditor());
        row = add(g, row, "Health check port", DeployForm.HEALTH, port,
                "Optional TCP port; the instance counts as unhealthy while nothing answers there.", port);
        row = add(g, row, "Environment", DeployForm.ENV, env, null, env);
        HBox res = new HBox(8, cpu, new Label("millicores"), memory, new Label("MB"));
        res.setAlignment(Pos.CENTER_LEFT);
        cpu.setPrefColumnCount(6);
        memory.setPrefColumnCount(6);
        errorLabels.put(DeployForm.MEMORY, errorLabel());
        row = add(g, row, "Simulated size", DeployForm.CPU, res,
                "Estimates used only by the simulation (nodes, schedulers). Not enforced on real processes.", cpu);
        g.add(errorLabels.get(DeployForm.MEMORY), 1, row++);
        fields.put(DeployForm.MEMORY, memory);
        track(memory, DeployForm.MEMORY);

        formError.getStyleClass().add("field-error");
        formError.setWrapText(true);
        formError.setMinHeight(Region.USE_PREF_SIZE);
        formError.setVisible(false);
        formError.setManaged(false);

        Label lead = new Label("Container Craft starts the program, watches it, and restarts it with the chosen strategy. "
                + "It does not isolate the process or limit its CPU or memory.");
        lead.setWrapText(true);
        lead.setMinHeight(Region.USE_PREF_SIZE);
        lead.getStyleClass().add(Styles.TEXT_MUTED);
        HBox top = new HBox(examples);
        top.setAlignment(Pos.CENTER_RIGHT);
        VBox box = new VBox(12, lead, top, g, formError);
        box.setPadding(new Insets(4, 4, 0, 4));
        box.setPrefWidth(620);
        return box;
    }

    /** An example: program and file run in the samples folder (as the working folder). */
    private MenuItem example(String text, String n, String program, String file, String strat) {
        MenuItem m = new MenuItem(text);
        m.setOnAction(e -> {
            String free = n;
            Set<String> taken = takenNames();
            for (int i = 2; taken.contains(free); i++) {
                free = n + "-" + i;
            }
            name.setText(free);
            strategy.setValue(strat);
            // The samples folder: the project's, or the one installed with the app (AppPaths).
            java.util.Optional<Path> samples = com.containercraft.ui.AppPaths.samplesDir();
            if (samples.isPresent()) {
                command.setText(program + " " + file);
                dir.setText(samples.get().toString());
            } else {
                command.setText(program + " samples/" + file);
                ctx.toasts().info("No 'samples' folder found: this example expects the project's samples folder.");
            }
        });
        return m;
    }

    private int add(GridPane g, int row, String label, String key, Node field, String help, TextInputControl input) {
        Label l = new Label(label);
        l.getStyleClass().add("field-label");
        l.setLabelFor(input);
        GridPane.setValignment(l, javafx.geometry.VPos.TOP);
        l.setPadding(new Insets(6, 0, 0, 0));
        g.add(l, 0, row);
        g.add(field, 1, row++);
        if (help != null) {
            Label h = new Label(help);
            h.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
            h.setWrapText(true);
            h.setMinHeight(Region.USE_PREF_SIZE);
            g.add(h, 1, row++);
        }
        Label err = errorLabels.computeIfAbsent(key, k -> errorLabel());
        g.add(err, 1, row++);
        fields.put(key, input);
        track(input, key);
        return row;
    }

    private static Label errorLabel() {
        Label err = new Label();
        err.getStyleClass().add("field-error");
        err.setWrapText(true);
        err.setMinHeight(Region.USE_PREF_SIZE);
        err.setVisible(false);
        err.setManaged(false);
        return err;
    }

    private void track(TextInputControl input, String key) {
        input.textProperty().addListener((o, a, b) -> refresh());
        input.focusedProperty().addListener((o, was, now) -> {
            if (!now) {
                touched.add(key);
                refresh();
            }
        });
    }

    private Set<String> takenNames() {
        return ctx.live().current().workloads().stream().map(WorkloadView::name).collect(Collectors.toSet());
    }

    private DeployForm read() {
        String strat = strategy.getEditor().getText();
        return new DeployForm(name.getText(), command.getText(), dir.getText(), instances.getText(),
                strat == null ? "" : strat, port.getText(), env.getText(), cpu.getText(), memory.getText());
    }

    /** Shows the messages of the fields that were left (or all of them after Deploy was pressed). */
    private DeployForm.Result refresh() {
        DeployForm.Result r = read().validate(takenNames());
        errorLabels.forEach((key, label) -> {
            String m = r.errors().get(key);
            boolean show = m != null && (showAll || touched.contains(key));
            label.setText(show ? m : "");
            label.setVisible(show);
            label.setManaged(show);
            Node f = fields.get(key);
            if (f != null) {
                f.pseudoClassStateChanged(Styles.STATE_DANGER, show);
            }
        });
        String fe = r.errors().get(DeployForm.FORM);
        formError.setText(fe == null ? "" : fe);
        formError.setVisible(fe != null && showAll);
        formError.setManaged(fe != null && showAll);
        javafx.application.Platform.runLater(this::growToFit);
        return r;
    }

    /**
     * Makes the window taller when error lines were added, so the Deploy and Cancel buttons stay
     * visible (in the installed app they were pushed out of the window). Never taller than the screen.
     */
    private void growToFit() {
        var scene = dialog.getDialogPane().getScene();
        javafx.stage.Window w = scene == null ? null : scene.getWindow();
        if (w == null || !w.isShowing()) {
            return;
        }
        double chrome = w.getHeight() - scene.getHeight();
        double need = dialog.getDialogPane().prefHeight(scene.getWidth()) + chrome;
        if (need > w.getHeight() + 1) {
            var screens = javafx.stage.Screen.getScreensForRectangle(w.getX(), w.getY(), w.getWidth(), w.getHeight());
            var bounds = (screens.isEmpty() ? javafx.stage.Screen.getPrimary() : screens.get(0)).getVisualBounds();
            double h = Math.min(need, bounds.getHeight());
            if (w.getY() + h > bounds.getMaxY()) {
                w.setY(Math.max(bounds.getMinY(), bounds.getMaxY() - h));
            }
            w.setHeight(h);
        }
    }

    private void submit(Button deploy) {
        if (deploying) {
            return;
        }
        showAll = true;
        DeployForm.Result r = refresh();
        if (!r.ok()) {
            r.errors().keySet().stream().map(fields::get).filter(n -> n != null).findFirst().ifPresent(Node::requestFocus);
            return;
        }
        WorkloadConfig config = r.config().orElseThrow();
        deploying = true;
        deploy.setDisable(true);
        deploy.setText("Deploying...");
        ctx.jobs().run("Deploying " + config.name() + "...", p -> {
            var s = ctx.connection().openService();
            if (s == null) {
                throw new IllegalStateException("no data folder is open");
            }
            return s.deploy(config);
        }, v -> {
            deploying = false;
            ctx.toasts().success("Deployed " + v.name() + " (" + v.instances().size() + " instance"
                    + (v.instances().size() == 1 ? "" : "s") + ").");
            ctx.live().refreshNow();
            dialog.setResult(ButtonType.OK);
            dialog.close();
        }, err -> {
            deploying = false;
            deploy.setDisable(false);
            deploy.setText("Deploy");
            String m = err.getMessage() == null ? err.toString() : err.getMessage();
            formError.setText("Could not deploy: " + m);
            formError.setVisible(true);
            formError.setManaged(true);
            javafx.application.Platform.runLater(this::growToFit);
        });
    }
}
