package org.figspace;

import ij.gui.TextRoi;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;

/** Run with java -Djava.awt.headless=true after compiling main and test sources. */
public class TextContentProviderTest {
    public static void main(String[] args) throws Exception {
        Font original = new Font(TextRoi.getDefaultFontName(), TextRoi.getDefaultFontStyle(),
                TextRoi.getDefaultFontSize());
        try {
            TextRoi.setFont("SansSerif", 12, Font.PLAIN);
            Map<String, String> properties = new LinkedHashMap<>();
            properties.put("text", "# H1\n\n## H2\n\n### H3\n\n#### H4\n\n##### H5\n\n###### H6\n\n"
                    + "Paragraph **bold** *italic* ~~strike~~ `inline` [link](https://example.com).  \nBreak\n\n"
                    + "- item\n  - nested\n\n1. first\n2. second\n\n> quote\n\n```java\nint x = 1;\n```\n\n---\n\n"
                    + "| A | B |\n|---|---|\n| one | two |\n");
            Object[] output = render(properties, 96);
            String svg = output[1].toString();
            check(svg.contains("<text"), "SVG text remains editable");
            check(!svg.contains("<image") && !svg.contains("data:image/"), "SVG contains no raster images");
            Class<?> frameClass = Class.forName("org.figspace.Fig_Space_$FigSpaceFrame");
            java.lang.reflect.Method position = frameClass.getDeclaredMethod("positionSvgFragment",
                    String.class, int.class, double.class, double.class, double.class, double.class);
            position.setAccessible(true);
            String fragment = svg.substring("svgfragment:".length());
            for (String candidate : new String[] { fragment, fragment.replaceAll("</svg\\s*>", "</svg>") }) {
                String positioned = (String) position.invoke(null, candidate, 0, 10.0, 15.0, 50.0, 140.0);
                check(positioned != null && positioned.contains("<text"), "Generated SVG survives export positioning");
                check(!positioned.contains("<image"), "Positioned text remains vector");
                javax.xml.parsers.DocumentBuilderFactory xml = javax.xml.parsers.DocumentBuilderFactory.newInstance();
                xml.setNamespaceAware(true);
                xml.newDocumentBuilder().parse(new org.xml.sax.InputSource(new java.io.StringReader(
                        "<svg xmlns='http://www.w3.org/2000/svg' xmlns:xlink='http://www.w3.org/1999/xlink'>"
                                + positioned + "</svg>")));
            }
            BufferedImage rendered = (BufferedImage) output[0];
            check((rendered.getRGB(499, 1399) >>> 24) == 0, "Transparent panel background");
            check(!svg.contains("fill:white"), "No white SVG background");
            for (String word : new String[] { "H1", "H2", "H3", "H4", "H5", "H6", "bold", "italic",
                    "strike", "inline", "nested", "first", "second", "quote", "int x = 1;", "one", "two" }) {
                check(svg.contains(">" + word + "</text"), "Markdown content: " + word);
            }
            check(svg.contains("xlink:href=\"https://example.com\""), "Clickable exported hyperlink");
            check(svg.contains("font-weight:bold") && svg.contains("font-style:italic"), "Inline styling");
            check(svg.contains("clip-path:"), "Panel clipping");
            @SuppressWarnings("unchecked")
            Map<String, String> saved = (Map<String, String>) output[2];
            check("12".equals(saved.get("text.fontSize")), "Initial ImageJ font captured");
            TextRoi.setFont("Serif", 24, Font.BOLD);
            Object[] repeated = render(saved, 192);
            check("12".equals(((Map<?, ?>) repeated[2]).get("text.fontSize")), "Font retained across renders");
            check(((BufferedImage) repeated[0]).getWidth() == 1000, "DPI raster scaling");
            saved.putAll(TextContentProvider.captureFont());
            check("24".equals(((Map<?, ?>) render(saved, 96)[2]).get("text.fontSize")), "Explicit font refresh");
            saved.putAll(clearTextInCanvas());
            Object[] empty = render(saved, 96);
            BufferedImage blank = (BufferedImage) empty[0];
            for (int y = 0; y < blank.getHeight(); y++) {
                for (int x = 0; x < blank.getWidth(); x++) {
                    check((blank.getRGB(x, y) >>> 24) == 0, "Empty text is fully transparent");
                }
            }
            check(!empty[1].toString().contains("<rect"), "Empty SVG has no background rectangle");
            saved.put("text", "Unicode: café α β & <script>ignored</script>");
            check(render(saved, 96)[1].toString().contains("café"), "Unicode and escaped markup");
            saved.put("text", "Short");
            BufferedImage shortText = autoSize(saved, 96);
            saved.put("text", "A substantially longer line of text");
            BufferedImage longText = autoSize(saved, 96);
            check(longText.getWidth() > shortText.getWidth(), "Auto width follows content");
            saved.put("text", "Short\n\nSecond paragraph");
            BufferedImage multiline = autoSize(saved, 96);
            check(multiline.getHeight() > shortText.getHeight(), "Auto height follows content");
            BufferedImage highDpi = autoSize(saved, 192);
            check(Math.abs(highDpi.getWidth() - multiline.getWidth() * 2) <= 1,
                    "Auto width scales with DPI");
            check(Math.abs(highDpi.getHeight() - multiline.getHeight() * 2) <= 1,
                    "Auto height scales with DPI");
            check(((BufferedImage) render(saved, 96)[0]).getWidth() == 500,
                    "Explicit rectangle keeps its width");
            saved.put("text", "[Rotated text](https://example.com)");
            saved.put("text.color", "#FF0000");
            BufferedImage horizontal = autoSize(saved, 96);
            saved.put("text.orientation", "90");
            BufferedImage vertical = autoSize(saved, 96);
            check(vertical.getWidth() == horizontal.getHeight() && vertical.getHeight() == horizontal.getWidth(),
                    "Quarter turn swaps auto-sized dimensions");
            Object[] rotated = new TextContentProvider().provide(new Object[] {
                    0, 0, 1, 1, 96, vertical.getWidth(), vertical.getHeight(), "Text", null, null, saved });
            String rotatedSvg = rotated[1].toString();
            check(rotatedSvg.contains("<text") && rotatedSvg.contains("fill:red"),
                    "Rotated SVG retains editable colored text");
            check(rotatedSvg.contains("matrix(0.0 1.0 -1.0 0.0")
                    && rotatedSvg.contains("xlink:href=\"https://example.com\""),
                    "SVG link follows the quarter turn");
            BufferedImage rotatedPreview = (BufferedImage) rotated[0];
            boolean hasRedText = false;
            for (int y = 0; y < rotatedPreview.getHeight(); y++) {
                for (int x = 0; x < rotatedPreview.getWidth(); x++) {
                    int pixel = rotatedPreview.getRGB(x, y);
                    hasRedText |= (pixel >>> 24) > 0 && (pixel & 0xffffff) == 0xff0000;
                }
            }
            check(hasRedText, "Rotated canvas preview contains colored text");
            System.out.println("TextContentProvider checks passed");
        } finally {
            TextRoi.setFont(original.getName(), original.getSize(), original.getStyle());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> clearTextInCanvas() throws Exception {
        Class<?> type = Class.forName("org.figspace.Fig_Space_$InfiniteCanvas");
        var constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object canvas = constructor.newInstance();
        var create = type.getDeclaredMethod("createRectAndSelect", double.class, double.class,
                double.class, double.class);
        create.setAccessible(true);
        int id = (Integer) create.invoke(canvas, 0.0, 0.0, 20.0, 20.0);
        var setType = type.getDeclaredMethod("setSelectedFigurePanelType", String.class);
        setType.setAccessible(true);
        setType.invoke(canvas, TextContentProvider.TYPE_NAME);
        var selected = type.getDeclaredField("selectedFigurePanel");
        selected.setAccessible(true);
        Object panel = selected.get(canvas);
        var customProperties = panel.getClass().getDeclaredField("customProperties");
        customProperties.setAccessible(true);
        Map<String, String> properties = (Map<String, String>) customProperties.get(panel);
        var setInline = type.getDeclaredMethod("setSelectedFigurePanelCustomProperty", String.class, String.class);
        setInline.setAccessible(true);
        setInline.invoke(canvas, TextContentProvider.TEXT, "");
        check("".equals(properties.get(TextContentProvider.TEXT)), "Inline editor preserves empty text");
        setInline.invoke(canvas, TextContentProvider.TEXT, "  Markdown  ");
        check("  Markdown  ".equals(properties.get(TextContentProvider.TEXT)), "Inline editor preserves Markdown spacing");
        var setById = type.getDeclaredMethod("setFigurePanelCustomPropertyByItemId",
                int.class, String.class, String.class);
        setById.setAccessible(true);
        setById.invoke(canvas, id, TextContentProvider.TEXT, "");
        check("".equals(properties.get(TextContentProvider.TEXT)), "Editor preserves empty text");
        return java.util.Collections.singletonMap(TextContentProvider.TEXT, properties.get(TextContentProvider.TEXT));
    }

    private static BufferedImage autoSize(Map<String, String> properties, int dpi) {
        return (BufferedImage) new TextContentProvider().provideAutoSized(new Object[] {
                0, 0, 1, 1, dpi, 1, 1, "Text", null, null, properties })[0];
    }

    private static Object[] render(Map<String, String> properties, int dpi) {
        return new TextContentProvider().provide(new Object[] {
                0, 0, 100, 100, dpi, 500 * dpi / 96, 1400 * dpi / 96, "Text", null, null, properties });
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
