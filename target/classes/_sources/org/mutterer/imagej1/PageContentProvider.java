package org.mutterer.imagej1;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Built-in white page background provider. */
public final class PageContentProvider implements FigureContentProvider {

    public static final String TYPE_NAME = "Page";
    public static final String FORMAT_KEY = "format";
    public static final String TITLE_KEY = "title";

    private static final ProviderProperty FORMAT_PROPERTY = new ProviderProperty(
            FORMAT_KEY,
            "Format",
            ProviderProperty.Type.SELECT,
            "custom",
            Arrays.asList("custom", "A5", "A5R", "A4", "A4R", "A3", "A3R",
                    "Letter", "LetterR", "Legal", "LegalR"));

    private static final ProviderProperty TITLE_PROPERTY = new ProviderProperty(
            TITLE_KEY,
            "Title",
            ProviderProperty.Type.TEXT,
            "");

    @Override
    public String getTypeName() {
        return TYPE_NAME;
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(FORMAT_PROPERTY, TITLE_PROPERTY);
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        int width = panelProperties != null && panelProperties.length > 5
                ? toPositiveInt(panelProperties[5]) : 1;
        int height = panelProperties != null && panelProperties.length > 6
                ? toPositiveInt(panelProperties[6]) : 1;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        g2.setColor(Color.WHITE);
        g2.fillRect(0, 0, width, height);
        g2.dispose();

        Map<String, String> properties = new LinkedHashMap<>();
        if (panelProperties != null && panelProperties.length > 10 && panelProperties[10] instanceof Map) {
            Map<?, ?> raw = (Map<?, ?>) panelProperties[10];
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    properties.put(entry.getKey().toString(), entry.getValue().toString());
                }
            }
        }
        properties.putIfAbsent(FORMAT_KEY, "custom");
        return new Object[] { image, properties };
    }

    private int toPositiveInt(Object value) {
        return value instanceof Number
                ? Math.max(1, (int) Math.round(((Number) value).doubleValue()))
                : 1;
    }
}
