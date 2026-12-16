package com.containercraft.ui.components;

import javafx.scene.Group;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.transform.Scale;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Draws a {@link Lucide} icon with JavaFX shapes: the SVG's elements (path, circle, rect, line,
 * polyline, polygon) become {@link SVGPath} strokes on Lucide's 24 x 24 grid, scaled to the size asked
 * for. Like Lucide on the web ({@code stroke="currentColor"}), the color follows the surrounding text:
 * the stroke is the looked-up color {@code -cc-icon}, which {@code app.css} sets per context (buttons,
 * navigation, status colors). Parsed SVGs are cached; icons are created on the JavaFX thread.
 */
public final class LucideIcon extends Region {

    public static final double DEFAULT_SIZE = 16;
    private static final Map<Lucide, List<String>> CACHE = new EnumMap<>(Lucide.class);

    private final Group shapes = new Group();
    private final double size;

    public LucideIcon(Lucide icon) {
        this(icon, DEFAULT_SIZE);
    }

    public LucideIcon(Lucide icon, double size) {
        this.size = size;
        getStyleClass().add("lucide");
        shapes.setManaged(false);
        shapes.getTransforms().add(new Scale(size / 24, size / 24, 0, 0));
        getChildren().add(shapes);
        setMinSize(size, size);
        setPrefSize(size, size);
        setMaxSize(size, size);
        setIcon(icon);
    }

    /** Shows another icon in the same place (used by reused list cells). */
    public void setIcon(Lucide icon) {
        shapes.getChildren().clear();
        for (String d : paths(icon)) {
            SVGPath p = new SVGPath();
            p.setContent(d);
            p.setFill(Color.TRANSPARENT);
            p.setStrokeWidth(2);
            p.setStrokeLineCap(StrokeLineCap.ROUND);
            p.setStrokeLineJoin(StrokeLineJoin.ROUND);
            p.getStyleClass().add("lucide-path");
            shapes.getChildren().add(p);
        }
    }

    public double size() {
        return size;
    }

    private static List<String> paths(Lucide icon) {
        return CACHE.computeIfAbsent(icon, LucideIcon::load);
    }

    /** Reads the SVG and turns every drawing element into SVG path data. */
    static List<String> load(Lucide icon) {
        try (InputStream in = LucideIcon.class.getResourceAsStream("/com/containercraft/ui/" + icon.resource())) {
            if (in == null) {
                throw new IllegalStateException("icon file missing: " + icon.resource());
            }
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = f.newDocumentBuilder().parse(in);
            List<String> out = new ArrayList<>();
            NodeList all = doc.getDocumentElement().getChildNodes();
            for (int i = 0; i < all.getLength(); i++) {
                Node n = all.item(i);
                if (n instanceof Element e) {
                    String d = toPath(e);
                    if (d != null) {
                        out.add(d);
                    }
                }
            }
            return List.copyOf(out);
        } catch (Exception e) {
            throw new IllegalStateException("cannot read icon " + icon.resource() + ": " + e.getMessage(), e);
        }
    }

    private static double num(Element e, String attr) {
        String v = e.getAttribute(attr);
        return v.isEmpty() ? 0 : Double.parseDouble(v);
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }

    /** SVG path data for one element, or null for elements that draw nothing. */
    static String toPath(Element e) {
        switch (e.getTagName()) {
            case "path":
                return e.getAttribute("d");
            case "circle": {
                double cx = num(e, "cx"), cy = num(e, "cy"), r = num(e, "r");
                return "M" + fmt(cx - r) + " " + fmt(cy) + "a" + fmt(r) + " " + fmt(r) + " 0 1 0 " + fmt(2 * r) + " 0"
                        + "a" + fmt(r) + " " + fmt(r) + " 0 1 0 " + fmt(-2 * r) + " 0z";
            }
            case "ellipse": {
                double cx = num(e, "cx"), cy = num(e, "cy"), rx = num(e, "rx"), ry = num(e, "ry");
                return "M" + fmt(cx - rx) + " " + fmt(cy) + "a" + fmt(rx) + " " + fmt(ry) + " 0 1 0 " + fmt(2 * rx) + " 0"
                        + "a" + fmt(rx) + " " + fmt(ry) + " 0 1 0 " + fmt(-2 * rx) + " 0z";
            }
            case "rect": {
                double x = num(e, "x"), y = num(e, "y"), w = num(e, "width"), h = num(e, "height");
                double rx = e.hasAttribute("rx") ? num(e, "rx") : num(e, "ry");
                rx = Math.min(rx, Math.min(w, h) / 2);
                if (rx <= 0) {
                    return "M" + fmt(x) + " " + fmt(y) + "h" + fmt(w) + "v" + fmt(h) + "h" + fmt(-w) + "z";
                }
                String a = "a" + fmt(rx) + " " + fmt(rx) + " 0 0 1 ";
                return "M" + fmt(x + rx) + " " + fmt(y) + "h" + fmt(w - 2 * rx) + a + fmt(rx) + " " + fmt(rx)
                        + "v" + fmt(h - 2 * rx) + a + fmt(-rx) + " " + fmt(rx)
                        + "h" + fmt(-(w - 2 * rx)) + a + fmt(-rx) + " " + fmt(-rx)
                        + "v" + fmt(-(h - 2 * rx)) + a + fmt(rx) + " " + fmt(-rx) + "z";
            }
            case "line":
                return "M" + fmt(num(e, "x1")) + " " + fmt(num(e, "y1")) + "L" + fmt(num(e, "x2")) + " " + fmt(num(e, "y2"));
            case "polyline":
            case "polygon": {
                String[] p = e.getAttribute("points").trim().split("[\\s,]+");
                StringBuilder b = new StringBuilder();
                for (int i = 0; i + 1 < p.length; i += 2) {
                    b.append(i == 0 ? "M" : "L").append(p[i]).append(' ').append(p[i + 1]);
                }
                if (e.getTagName().equals("polygon")) {
                    b.append('z');
                }
                return b.toString();
            }
            default:
                return null;
        }
    }
}
