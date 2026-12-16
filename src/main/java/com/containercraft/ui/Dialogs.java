package com.containercraft.ui;

import atlantafx.base.theme.Styles;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.stage.Window;

import java.util.Optional;

/**
 * Confirmation dialogs for actions that cannot be undone (stopping processes, chaos crashes, closing
 * the app). The confirm button names the action ("Stop 3 processes", not "OK"); a dangerous action's
 * button is red; Cancel is the default for Enter on dangerous actions, so a stray key press is safe.
 */
public final class Dialogs {

    private Dialogs() {
    }

    /** @return true if the user chose {@code confirmLabel} */
    public static boolean confirm(Window owner, String title, String header, String text, String confirmLabel,
                                  boolean dangerous) {
        ButtonType ok = new ButtonType(confirmLabel, ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert a = new Alert(dangerous ? Alert.AlertType.WARNING : Alert.AlertType.CONFIRMATION, text, ok, cancel);
        a.initOwner(owner);
        styleLike(a.getDialogPane(), owner);
        a.setTitle(title);
        a.setHeaderText(header);
        Button okButton = (Button) a.getDialogPane().lookupButton(ok);
        Button cancelButton = (Button) a.getDialogPane().lookupButton(cancel);
        if (dangerous) {
            okButton.getStyleClass().add(Styles.DANGER);
            okButton.setDefaultButton(false);
            cancelButton.setDefaultButton(true);
        } else {
            okButton.getStyleClass().add(Styles.ACCENT);
        }
        Optional<ButtonType> r = a.showAndWait();
        return r.isPresent() && r.get() == ok;
    }

    /**
     * Gives a dialog the app's stylesheet and the current theme tokens (the theme-dark / theme-light
     * class of the owner window's root). The theme cannot change while a modal dialog is open, so a
     * copy is enough.
     */
    public static void styleLike(DialogPane pane, Window owner) {
        if (owner == null || owner.getScene() == null) {
            return;
        }
        pane.getStylesheets().setAll(owner.getScene().getStylesheets());
        for (String c : owner.getScene().getRoot().getStyleClass()) {
            if (c.startsWith("theme-") && !pane.getStyleClass().contains(c)) {
                pane.getStyleClass().add(c);
            }
        }
    }
}
