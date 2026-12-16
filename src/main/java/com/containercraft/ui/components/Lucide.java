package com.containercraft.ui.components;

/**
 * The Lucide icons the app uses (https://lucide.dev, ISC license, see {@code icons/LUCIDE-LICENSE.txt}).
 * Each constant names an SVG file copied unchanged from Lucide into
 * {@code src/main/resources/com/containercraft/ui/icons/}. To add an icon: copy its SVG there and add a
 * constant here.
 */
public enum Lucide {
    ACTIVITY("activity"),
    ALERT_CIRCLE("circle-exclamation-point"),
    ALERT_OCTAGON("octagon-exclamation-point"),
    ALERT_TRIANGLE("triangle-exclamation-point"),
    ARROW_DOWN_TO_LINE("arrow-down-to-line"),
    BOOK_OPEN("book-open"),
    CHART_COLUMN("chart-column"),
    CHECK("check"),
    CHECK_CIRCLE("circle-check"),
    CHEVRON_RIGHT("chevron-right"),
    CLOUD_UPLOAD("cloud-upload"),
    DASHBOARD("layout-dashboard"),
    EXTERNAL_LINK("external-link"),
    FOLDER("folder"),
    HEART_PULSE("heart-pulse"),
    INFO("info"),
    LAYERS("layers"),
    MOON("moon"),
    PACKAGE_OPEN("package-open"),
    PLAY("play"),
    PLUS("plus"),
    REFRESH_CW("refresh-cw"),
    ROTATE_CW("rotate-cw"),
    SEARCH("search"),
    SERVER("server"),
    SETTINGS("settings"),
    SHIELD_CHECK("shield-check"),
    SLIDERS("sliders-horizontal"),
    SQUARE("square"),
    SUN("sun"),
    TRASH("trash"),
    TRENDING_UP("trending-up"),
    X("x"),
    ZAP("zap");

    private final String file;

    Lucide(String file) {
        this.file = file;
    }

    /** Resource path of the SVG, relative to the {@code com/containercraft/ui} package. */
    public String resource() {
        return "icons/" + file + ".svg";
    }
}
