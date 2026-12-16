package com.containercraft.ui.components;

import org.junit.jupiter.api.Test;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.w3c.dom.Element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The bundled Lucide SVGs load, and every element kind becomes path data. No JavaFX needed. */
class LucideIconTest {

    @Test
    void everyIconFileExistsAndHasShapes() {
        for (Lucide icon : Lucide.values()) {
            List<String> paths = LucideIcon.load(icon);
            assertFalse(paths.isEmpty(), icon + " draws nothing");
            paths.forEach(d -> assertFalse(d.isBlank(), icon + " has an empty path"));
        }
    }

    private static Element element(String xml) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
    }

    @Test
    void shapesBecomePaths() throws Exception {
        assertEquals("M2.000 4.000L20.000 4.000", LucideIcon.toPath(element("<line x1='2' y1='4' x2='20' y2='4'/>")));
        assertEquals("M2.000 12.000a10.000 10.000 0 1 0 20.000 0a10.000 10.000 0 1 0 -20.000 0z",
                LucideIcon.toPath(element("<circle cx='12' cy='12' r='10'/>")));
        assertEquals("M3.000 3.000h18.000v4.000h-18.000z",
                LucideIcon.toPath(element("<rect x='3' y='3' width='18' height='4'/>")));
        assertEquals("M1 2L3 4L5 6", LucideIcon.toPath(element("<polyline points='1 2 3 4 5,6'/>")));
        assertEquals("M12 22v-9", LucideIcon.toPath(element("<path d='M12 22v-9'/>")));
    }
}
