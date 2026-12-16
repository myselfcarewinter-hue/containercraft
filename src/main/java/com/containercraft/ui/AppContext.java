package com.containercraft.ui;

import javafx.application.HostServices;
import javafx.stage.Stage;

/**
 * What every screen needs: the supervisor connection, live data (step 2), background jobs, messages, the theme, and the
 * window (as owner of dialogs). Passed to each page instead of global state.
 */
public record AppContext(SupervisorConnection connection, LiveData live, BackgroundJobs jobs, Toasts toasts,
                         ThemeManager theme, HostServices host, Stage stage) {
}
