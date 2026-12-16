package com.containercraft.ui;

import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;

/** The screens of the desktop app, in sidebar order (spec Module N), with their shortcut number. */
public enum Page {
    DASHBOARD("Dashboard", "Workloads, incidents and what just happened", Lucide.DASHBOARD),
    WORKLOADS("Workloads", "Deploy and control supervised processes", Lucide.LAYERS),
    NODES("Nodes", "Simulated worker nodes: estimated CPU and memory", Lucide.SERVER),
    CHAOS("Chaos Lab", "Failure experiments in the simulation", Lucide.ZAP),
    INCIDENTS("Incidents", "Failures grouped into incidents, with timelines and replay", Lucide.ALERT_TRIANGLE),
    POLICY("Policy comparison", "Compare restart strategies and approve a recommendation", Lucide.SLIDERS),
    REPORTS("Reports", "Saved reports and experiment results, as charts and tables", Lucide.CHART_COLUMN),
    SETTINGS("Settings", "Appearance, data folder and version information", Lucide.SETTINGS);

    private final String title;
    private final String subtitle;
    private final Lucide icon;

    Page(String title, String subtitle, Lucide icon) {
        this.title = title;
        this.subtitle = subtitle;
        this.icon = icon;
    }

    public String title() {
        return title;
    }

    public String subtitle() {
        return subtitle;
    }

    public Lucide icon() {
        return icon;
    }

    /** "Ctrl+1" ... "Ctrl+8". */
    public String shortcut() {
        return "Ctrl+" + (ordinal() + 1);
    }
}
