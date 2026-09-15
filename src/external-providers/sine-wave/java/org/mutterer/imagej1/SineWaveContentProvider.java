package org.mutterer.imagej1;

import ij.plugin.PlugIn;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class SineWaveContentProvider implements FigureContentProvider, PlugIn {

    private static final String KEY_PERIOD_MM = "periodMm";
    private static final String KEY_ORIENTATION_DEG = "orientationDeg";
    private static final double DEFAULT_AMPLITUDE = 96.0;
    private static final double DEFAULT_PERIOD_MM = 5.0;
    private static final double DEFAULT_ORIENTATION_DEG = 0.0;

    @Override
    public String getTypeName() {
        return "Sine Wave";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(KEY_PERIOD_MM, "Period (mm)", ProviderProperty.Type.TEXT, "5"),
                new ProviderProperty(KEY_ORIENTATION_DEG, "Orientation (deg)", ProviderProperty.Type.SLIDER, "0"));
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        int targetWidthPx = toPositiveInt(panelProperties, 5, 1);
        int targetHeightPx = toPositiveInt(panelProperties, 6, 1);
        double dpi = toPositiveDouble(panelProperties, 4, 300.0);

        Map<String, String> customProperties = extractCustomProperties(panelProperties);
        double periodMm = Math.abs(parseDouble(customProperties.get(KEY_PERIOD_MM), DEFAULT_PERIOD_MM));
        if (periodMm < 1e-6) {
            periodMm = DEFAULT_PERIOD_MM;
        }
        double orientationDeg = parseDouble(customProperties.get(KEY_ORIENTATION_DEG), DEFAULT_ORIENTATION_DEG);
        orientationDeg = clamp(orientationDeg, 0.0, 90.0);

        double amplitude = DEFAULT_AMPLITUDE;
        double periodPx = periodMm / 25.4 * dpi;
        if (periodPx < 1e-6) {
            periodPx = DEFAULT_PERIOD_MM / 25.4 * dpi;
        }

        BufferedImage image = renderSineImage(targetWidthPx, targetHeightPx, amplitude, periodPx, orientationDeg);
        return new Object[] { image, "datasource:sinewave" };
    }

    @Override
    public void run(String arg) {
        // Provider entry point for ImageJ; the host loads this via ServiceLoader.
    }

    private BufferedImage renderSineImage(int width, int height, double amplitude, double periodPx,
            double orientationDeg) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        double orientationRad = Math.toRadians(orientationDeg);
        double directionX = Math.cos(orientationRad);
        double directionY = Math.sin(orientationRad);

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double axisProjection = x * directionX + y * directionY;
                double phase = 2.0 * Math.PI * (axisProjection / periodPx);
                double value = 128.0 + amplitude * Math.sin(phase);
                int gray = clampToByte(value);
                int argb = (255 << 24) | (gray << 16) | (gray << 8) | gray;
                image.setRGB(x, y, argb);
            }
        }
        return image;
    }

    private int clampToByte(double value) {
        int rounded = (int) Math.round(value);
        return Math.max(0, Math.min(255, rounded));
    }

    private int toPositiveInt(Object[] values, int index, int fallback) {
        if (values == null || index < 0 || index >= values.length) {
            return fallback;
        }
        Object value = values[index];
        if (value instanceof Number) {
            return Math.max(1, (int) Math.round(((Number) value).doubleValue()));
        }
        return fallback;
    }

    private double toPositiveDouble(Object[] values, int index, double fallback) {
        if (values == null || index < 0 || index >= values.length) {
            return fallback;
        }
        Object value = values[index];
        if (value instanceof Number) {
            double parsed = ((Number) value).doubleValue();
            return parsed > 0.0 ? parsed : fallback;
        }
        return fallback;
    }

    private Map<String, String> extractCustomProperties(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length <= 10) {
            return Collections.emptyMap();
        }
        Object raw = panelProperties[10];
        if (!(raw instanceof Map<?, ?>)) {
            return Collections.emptyMap();
        }

        Map<?, ?> map = (Map<?, ?>) raw;
        java.util.LinkedHashMap<String, String> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String key = entry.getKey().toString();
            String value = entry.getValue() == null ? "" : entry.getValue().toString();
            result.put(key, value);
        }
        return result;
    }

    private double parseDouble(String raw, double fallback) {
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Double.parseDouble(raw.trim().replace(',', '.'));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
