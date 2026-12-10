package org.figspace;

import com.vladsch.flexmark.ext.gfm.strikethrough.StrikethroughExtension;
import com.vladsch.flexmark.ext.tables.TablesExtension;
import com.vladsch.flexmark.html.HtmlRenderer;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.data.MutableDataSet;
import ij.gui.TextRoi;
import ij.plugin.PlugIn;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.batik.svggen.SVGGraphics2D;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xhtmlrenderer.simple.Graphics2DRenderer;
import org.xml.sax.InputSource;

/** Markdown laid out once in CSS pixels, then painted as editable SVG and canvas pixels. */
public class TextContentProvider implements FigureContentProvider, PlugIn {
    public static final String TYPE_NAME = "Text";
    static final String TEXT = "text";
    private static final String FAMILY = "text.fontFamily";
    private static final String SIZE = "text.fontSize";
    private static final String STYLE = "text.fontStyle";
    private static final String COLOR = "text.color";
    private static final String ORIENTATION = "text.orientation";

    public String getTypeName() { return TYPE_NAME; }
    public void run(String arg) { }

    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(TEXT, "Text (Markdown)", ProviderProperty.Type.TEXTAREA, "Text"),
                new ProviderProperty(COLOR, "Text color", ProviderProperty.Type.COLOR, "#000000"),
                new ProviderProperty(ORIENTATION, "Orientation (degrees)", ProviderProperty.Type.TEXT, "0"),
                new ProviderProperty(FAMILY, "Font", ProviderProperty.Type.HIDDEN, ""),
                new ProviderProperty(SIZE, "Font size", ProviderProperty.Type.HIDDEN, ""),
                new ProviderProperty(STYLE, "Font style", ProviderProperty.Type.HIDDEN, ""));
    }

    static Map<String, String> captureFont() {
        Map<String, String> result = new LinkedHashMap<>();
        result.put(FAMILY, TextRoi.getDefaultFontName());
        result.put(SIZE, Integer.toString(TextRoi.getDefaultFontSize()));
        result.put(STYLE, Integer.toString(TextRoi.getDefaultFontStyle()));
        return result;
    }

    public Object[] provide(Object[] input) {
        return render(input, false);
    }

    Object[] provideAutoSized(Object[] input) {
        return render(input, true);
    }

    private Object[] render(Object[] input, boolean autoSize) {
        if (input == null || input.length < 7) return new Object[] { null };
        Map<String, String> properties = new LinkedHashMap<>();
        if (input.length > 10 && input[10] instanceof Map) {
            ((Map<?, ?>) input[10]).forEach((k, v) -> {
                if (k != null && v != null) properties.put(k.toString(), v.toString());
            });
        }
        if (properties.getOrDefault(FAMILY, "").isEmpty()
                || properties.getOrDefault(SIZE, "").isEmpty()) properties.putAll(captureFont());
        properties.putIfAbsent(TEXT, "Text");
        int width = Math.max(1, ((Number) input[5]).intValue());
        int height = Math.max(1, ((Number) input[6]).intValue());
        double dpi = ((Number) input[4]).doubleValue();
        double scale = dpi > 0 ? dpi / 96.0 : 1;
        String color = properties.getOrDefault(COLOR, "#000000").trim();
        if (!color.matches("#[0-9a-fA-F]{6}")) color = "#000000";
        double angle = orientationRadians(properties.get(ORIENTATION));
        AffineTransform rotation = AffineTransform.getRotateInstance(angle);
        double layoutWidth = width;
        double layoutHeight = height;
        if (!autoSize && angle != 0.0) {
            double cos = Math.abs(rotation.getScaleX());
            double sin = Math.abs(rotation.getShearY());
            if (sin > cos) {
                layoutWidth = height;
                layoutHeight = width;
            }
            // Fit the rotated layout rectangle inside the panel at the original font size.
            double fit = Math.min(width / (cos * layoutWidth + sin * layoutHeight),
                    height / (sin * layoutWidth + cos * layoutHeight));
            layoutWidth *= fit;
            layoutHeight *= fit;
        }
        try {
            MutableDataSet options = new MutableDataSet();
            options.set(Parser.EXTENSIONS, Arrays.asList(TablesExtension.create(), StrikethroughExtension.create()));
            options.set(HtmlRenderer.SUPPRESS_HTML, true);
            String html = HtmlRenderer.builder(options).build().render(
                    Parser.builder(options).build().parse(properties.get(TEXT)));
            int style = Integer.parseInt(properties.getOrDefault(STYLE, "0"));
            double size = Double.parseDouble(properties.get(SIZE));
            // ImageJ's font size is retained as points, independently of export DPI.
            String css = "body { " + (autoSize ? "display:table; " : "") + "margin:0; padding:0; font-family:'"
                    + properties.get(FAMILY).replace("\\", "\\\\").replace("'", "\\'")
                    + "'; font-size:" + size + "pt; font-weight:" + ((style & Font.BOLD) != 0 ? "bold" : "normal")
                    + "; font-style:" + ((style & Font.ITALIC) != 0 ? "italic" : "normal")
                    + "; line-height:1.25; color:" + color + "; }"
                    + "p { margin:0 0 0.65em; } h1,h2,h3,h4,h5,h6 { margin:0 0 0.5em; }"
                    + "ul,ol { margin:0 0 0.65em; padding-left:2em; }"
                    + "blockquote { margin:0 0 0.65em 1em; padding-left:0.7em; border-left:2px solid #888; }"
                    + "code,pre { font-family:monospace; } pre { white-space:pre-wrap; padding:0.4em; }"
                    + "del { text-decoration:line-through; } a { color:"
                    + (properties.containsKey(COLOR) ? color : "#0645ad") + "; text-decoration:underline; }"
                    + "table { border-collapse:collapse; margin-bottom:0.65em; } th,td { border:1px solid #888; padding:0.25em; }";
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(
                    "<html xmlns='http://www.w3.org/1999/xhtml'><head><style>" + escape(css)
                    + "</style></head><body>" + html + "</body></html>")));
            Graphics2DRenderer renderer = new Graphics2DRenderer();
            renderer.setDocument(document, null);
            renderer.getPanel().setOpaque(false);
            renderer.getSharedContext().setDPI(96);
            renderer.getSharedContext().setPrint(false);
            if (autoSize) {
                BufferedImage measuringImage = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
                Graphics2D measuring = measuringImage.createGraphics();
                try {
                    renderer.layout(measuring, new Dimension(100000, 1));
                    Element body = (Element) document.getElementsByTagNameNS(
                            "http://www.w3.org/1999/xhtml", "body").item(0);
                    org.xhtmlrenderer.render.Box bodyBox = (org.xhtmlrenderer.render.Box)
                            renderer.getPanel().getRootBox().getElementBoxes(body).get(0);
                    layoutWidth = Math.max(1, Math.ceil((bodyBox.getWidth() + 2) * scale));
                    layoutHeight = Math.max(1, Math.ceil((bodyBox.getHeight() + 2) * scale));
                    Rectangle2D bounds = rotation.createTransformedShape(
                            new Rectangle2D.Double(0, 0, layoutWidth, layoutHeight)).getBounds2D();
                    width = (int) Math.ceil(bounds.getWidth());
                    height = (int) Math.ceil(bounds.getHeight());
                } finally {
                    measuring.dispose();
                }
            }
            double cssWidth = layoutWidth / scale;
            double cssHeight = layoutHeight / scale;
            AffineTransform placement = AffineTransform.getTranslateInstance(width / 2.0, height / 2.0);
            placement.concatenate(rotation);
            placement.translate(-layoutWidth / 2.0, -layoutHeight / 2.0);
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = image.createGraphics();
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS,
                    java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            AffineTransform deviceTransform = graphics.getTransform();
            graphics.scale(scale, scale);
            renderer.layout(graphics, new Dimension(Math.max(1, (int) Math.floor(cssWidth)),
                    Math.max(1, (int) Math.ceil(cssHeight))));
            graphics.setTransform(deviceTransform);
            graphics.transform(placement);
            graphics.scale(scale, scale);
            graphics.clip(new Rectangle2D.Double(0, 0, cssWidth, cssHeight));
            renderer.render(graphics);
            graphics.dispose();
            Document svgDocument = factory.newDocumentBuilder().newDocument();
            // Explicitly retain vector text so it remains editable in Inkscape.
            SVGGraphics2D svg = new SVGGraphics2D(
                    org.apache.batik.svggen.SVGGeneratorContext.createDefault(svgDocument), false);
            svg.setSVGCanvasSize(new Dimension(width, height));
            svg.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS,
                    java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            svg.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            svg.transform(placement);
            svg.scale(scale, scale);
            svg.clip(new Rectangle2D.Double(0, 0, cssWidth, cssHeight));
            renderer.render(svg);
            Element root = svg.getRoot();
            if (root.getElementsByTagNameNS("http://www.w3.org/2000/svg", "image").getLength() != 0)
                throw new IllegalStateException("Text SVG must not contain raster images");
            root.setAttribute("viewBox", "0 0 " + width + " " + height);
            root.setAttribute("xmlns:inkscape", "http://www.inkscape.org/namespaces/inkscape");
            root.setAttribute("xml:space", "preserve");
            Element links = svgDocument.createElementNS("http://www.w3.org/2000/svg", "g");
            appendLinks(renderer.getPanel().getRootBox(), links, svgDocument, scale, layoutWidth, layoutHeight);
            if (links.hasChildNodes()) {
                if (!placement.isIdentity()) {
                    double[] matrix = new double[6];
                    placement.getMatrix(matrix);
                    links.setAttribute("transform", "matrix(" + matrix[0] + " " + matrix[1] + " "
                            + matrix[2] + " " + matrix[3] + " " + matrix[4] + " " + matrix[5] + ")");
                }
                root.appendChild(links);
            }
            StringWriter writer = new StringWriter();
            svg.stream(root, writer, true, false);
            svg.dispose();
            return autoSize
                    ? new Object[] { image, "svgfragment:" + writer, properties, new Dimension(width, height) }
                    : new Object[] { image, "svgfragment:" + writer, properties };
        } catch (Exception ex) {
            throw new IllegalStateException("Could not render Markdown text", ex);
        }
    }

    private static double orientationRadians(String degrees) {
        try {
            double angle = Double.parseDouble(degrees == null ? "0" : degrees);
            return Double.isFinite(angle) ? Math.toRadians(angle % 360.0) : 0.0;
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }

    private static void appendLinks(org.xhtmlrenderer.render.Box box, Element root,
            Document doc, double scale, double width, double height) {
        Element source = box.getElement();
        if (source != null && "a".equals(source.getLocalName()) && source.hasAttribute("href")) {
            String href = source.getAttribute("href");
            if (href.matches("(?i)^(https?://|mailto:|#).*")) {
                double x = Math.max(0, box.getAbsX() * scale);
                double y = Math.max(0, box.getAbsY() * scale);
                int boxWidth = box instanceof org.xhtmlrenderer.render.InlineLayoutBox
                        ? ((org.xhtmlrenderer.render.InlineLayoutBox) box).getInlineWidth() : box.getWidth();
                double w = Math.min(boxWidth * scale, width - x);
                double h = Math.min(box.getHeight() * scale, height - y);
                if (w > 0 && h > 0) {
                    Element link = doc.createElementNS("http://www.w3.org/2000/svg", "a");
                    link.setAttributeNS("http://www.w3.org/1999/xlink", "xlink:href", href);
                    Element rect = doc.createElementNS("http://www.w3.org/2000/svg", "rect");
                    rect.setAttribute("x", Double.toString(x));
                    rect.setAttribute("y", Double.toString(y));
                    rect.setAttribute("width", Double.toString(w));
                    rect.setAttribute("height", Double.toString(h));
                    rect.setAttribute("fill", "transparent");
                    rect.setAttribute("stroke", "none");
                    link.appendChild(rect);
                    root.appendChild(link);
                }
            }
        }
        for (Object child : box.getChildren()) {
            if (child instanceof org.xhtmlrenderer.render.Box)
                appendLinks((org.xhtmlrenderer.render.Box) child, root, doc, scale, width, height);
        }
        if (box instanceof org.xhtmlrenderer.render.InlineLayoutBox) {
            for (Object child : ((org.xhtmlrenderer.render.InlineLayoutBox) box).getInlineChildren()) {
                if (child instanceof org.xhtmlrenderer.render.Box)
                    appendLinks((org.xhtmlrenderer.render.Box) child, root, doc, scale, width, height);
            }
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
