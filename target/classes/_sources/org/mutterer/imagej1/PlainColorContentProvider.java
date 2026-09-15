package org.mutterer.imagej1;

import ij.plugin.PlugIn;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.ConvolveOp;
import java.awt.image.Kernel;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

public class PlainColorContentProvider implements FigureContentProvider, PlugIn {

    private static final ProviderProperty COLOR_PROPERTY = new ProviderProperty(
            "color",
            "Color",
            ProviderProperty.Type.COLOR,
            "#4A90E2");

        private static final ProviderProperty TEXTURE_PROPERTY = new ProviderProperty(
            "texture",
            "Texture",
            ProviderProperty.Type.CHECKBOX,
            "false");

    @Override
    public String getTypeName() {
        return "Plain Color";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(COLOR_PROPERTY, TEXTURE_PROPERTY);
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length < 7) {
            return new Object[] { null };
        }

        int targetWidthPx = toPositiveInt(panelProperties[5], 1);
        int targetHeightPx = toPositiveInt(panelProperties[6], 1);
        Map<String, String> customProperties = readCustomProperties(panelProperties);

        String colorHex = customProperties.getOrDefault(COLOR_PROPERTY.getKey(), COLOR_PROPERTY.getDefaultValue());
        boolean textured = Boolean.parseBoolean(customProperties.getOrDefault(TEXTURE_PROPERTY.getKey(),
            TEXTURE_PROPERTY.getDefaultValue()));
        Color fill = parseColor(colorHex, Color.decode(COLOR_PROPERTY.getDefaultValue()));

        BufferedImage image = new BufferedImage(targetWidthPx, targetHeightPx, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        g2.setColor(fill);
        g2.fillRect(0, 0, targetWidthPx, targetHeightPx);
        g2.dispose();

        if (textured) {
            applyRandomTexture(image, fill, targetWidthPx, targetHeightPx);
        }

        return new Object[] { image };
    }

    @Override
    public void run(String arg) {
        // Content provider plugin entry point; called by host if needed.
    }

    private Map<String, String> readCustomProperties(Object[] panelProperties) {
        if (panelProperties.length <= 10 || !(panelProperties[10] instanceof Map)) {
            return new LinkedHashMap<>();
        }

        Map<?, ?> raw = (Map<?, ?>) panelProperties[10];
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            out.put(entry.getKey().toString(), entry.getValue().toString());
        }
        return out;
    }

    private int toPositiveInt(Object value, int fallback) {
        if (value instanceof Number) {
            int intValue = (int) Math.round(((Number) value).doubleValue());
            return Math.max(1, intValue);
        }
        return fallback;
    }

    private Color parseColor(String raw, Color fallback) {
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }

        String normalized = raw.trim();
        if (!normalized.startsWith("#")) {
            normalized = "#" + normalized;
        }

        try {
            return Color.decode(normalized);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private void applyRandomTexture(BufferedImage image, Color baseColor, int width, int height) {
        if (image == null || width <= 0 || height <= 0) {
            return;
        }

        Random random = new Random();
        int baseDiameter = Math.max(2, width / 10);

        Graphics2D g2 = image.createGraphics();
        for (int i = 0; i < 50; i++) {
            double sizeScale = 0.7 + 0.6 * random.nextDouble();
            int diameter = Math.max(2, (int) Math.round(baseDiameter * sizeScale));

            int centerX = random.nextInt(Math.max(1, width));
            int centerY = random.nextInt(Math.max(1, height));

            Color diskColor = varyLightness(baseColor, random);
            g2.setColor(diskColor);
            g2.fillOval(centerX - diameter / 2, centerY - diameter / 2, diameter, diameter);
        }
        g2.dispose();

        // Blur once to merge disks into a softer texture.
        float[] kernelData = {
                1f, 2f, 1f,
                2f, 4f, 2f,
                1f, 2f, 1f
        };
        for (int i = 0; i < kernelData.length; i++) {
            kernelData[i] /= 16f;
        }
        ConvolveOp blur = new ConvolveOp(new Kernel(3, 3, kernelData), ConvolveOp.EDGE_NO_OP, null);
        BufferedImage blurred = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        blur.filter(image, blurred);

        Graphics2D gBlur = image.createGraphics();
        gBlur.drawImage(blurred, 0, 0, null);
        gBlur.dispose();
    }

    private Color varyLightness(Color color, Random random) {
        float factor = 0.7f + random.nextFloat() * 0.6f;
        int r = clampColor((int) Math.round(color.getRed() * factor));
        int g = clampColor((int) Math.round(color.getGreen() * factor));
        int b = clampColor((int) Math.round(color.getBlue() * factor));
        return new Color(r, g, b, color.getAlpha());
    }

    private int clampColor(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
