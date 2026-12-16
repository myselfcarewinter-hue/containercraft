package com.containercraft.evaluation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 8: SVG bar charts. */
class SvgChartTest {

    @Test
    void axisStepsFollowOneTwoFive() {
        assertEquals(1, SvgChart.niceStep(5), 1e-9);
        assertEquals(10, SvgChart.niceStep(28.85), 1e-9);
        assertEquals(0.1, SvgChart.niceStep(0.425), 1e-9);
        assertEquals(20, SvgChart.niceStep(100), 1e-9);
        assertEquals(1, SvgChart.niceStep(0), 1e-9);
    }

    @Test
    void barsAreSquareAtTheBaselineAndRoundedAtTheEnd() {
        assertEquals("M10.0,20.0 H96.0 A4.0,4.0 0 0 1 100.0,24.0 V36.0 A4.0,4.0 0 0 1 96.0,40.0 H10.0 Z",
                SvgChart.barPath(10, 20, 90, 20, 4));
        assertTrue(SvgChart.barPath(10, 20, 2, 20, 4).contains("A2.0,2.0"), "a short bar gets a smaller radius");
    }

    @Test
    void chartHoldsEveryLabelValueAndAccessibleText() {
        String svg = SvgChart.horizontalBars("Mean downtime <test>", "seconds", List.of(
                new SvgChart.Bar("circuit-breaker:threshold=3,window=60s,cooldown=30s", 12, 10, 15, ""),
                new SvgChart.Bar("always & co", 3, Double.NaN, Double.NaN, "tooltip text")),
                v -> v + " s", v -> String.valueOf((int) v), "Simulated. Mean of 3 runs.");
        assertTrue(svg.startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\""));
        assertTrue(svg.contains("role=\"img\" aria-label=\"Mean downtime &lt;test&gt;\""), "escaped title");
        assertTrue(svg.contains(">circuit-breaker:threshold=3,window=60s,cooldown=30s<"), "a label that fits is not shortened");
        assertTrue(svg.contains(">always &amp; co<"));
        assertTrue(svg.contains("<title>tooltip text</title>"));
        assertTrue(svg.contains(">12.0 s<") && svg.contains(">3.0 s<"), "one value at each bar end");
        assertTrue(svg.contains("(range 10.0 s to 15.0 s)"), "the range is in the description");
        assertEquals(3, countOf(svg, "class=\"whisker\""), "one whisker (line + 2 caps) for the bar with a range");
        assertTrue(svg.contains("Simulated. Mean of 3 runs."));
        assertTrue(svg.contains("prefers-color-scheme: dark"));
        assertThrows(IllegalArgumentException.class, () -> new SvgChart.Bar("x", -1, Double.NaN, Double.NaN, ""));
        assertThrows(IllegalArgumentException.class, () -> SvgChart.horizontalBars("t", "a", List.of(),
                v -> "", v -> "", ""));
    }

    private static int countOf(String s, String part) {
        int n = 0;
        for (int i = s.indexOf(part); i >= 0; i = s.indexOf(part, i + 1)) {
            n++;
        }
        return n;
    }
}
