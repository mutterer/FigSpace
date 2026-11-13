package org.figspace;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.io.InputStream;
import javax.swing.Icon;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** Renders the bundled single-rectangle SVG icons as resolution-independent shapes. */
final class SvgBarIcon implements Icon {
    private final int width;
    private final int height;
    private final Rectangle2D bar;

    SvgBarIcon(String resource) {
        try (InputStream input = SvgBarIcon.class.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalArgumentException("Missing icon: " + resource);
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Element svg = factory.newDocumentBuilder().parse(input).getDocumentElement();
            width = Integer.parseInt(svg.getAttribute("width"));
            height = Integer.parseInt(svg.getAttribute("height"));
            Element rect = (Element) svg.getElementsByTagName("rect").item(0);
            bar = new Rectangle2D.Double(
                    Double.parseDouble(rect.getAttribute("x")),
                    Double.parseDouble(rect.getAttribute("y")),
                    Double.parseDouble(rect.getAttribute("width")),
                    Double.parseDouble(rect.getAttribute("height")));
        } catch (Exception ex) {
            throw new IllegalStateException("Could not load SVG icon: " + resource, ex);
        }
    }

    public int getIconWidth() { return width; }
    public int getIconHeight() { return height; }

    public void paintIcon(Component component, Graphics graphics, int x, int y) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.translate(x, y);
            g.setColor(component.isEnabled() ? component.getForeground() : Color.LIGHT_GRAY);
            g.fill(bar);
        } finally {
            g.dispose();
        }
    }
}
