package org.mutterer.imagej1;

import ij.IJ;
import ij.ImagePlus;
import ij.WindowManager;
import ij.macro.Interpreter;
import ij.plugin.PlugIn;
import ij.process.ImageConverter;
import ij.process.ColorProcessor;
import ij.process.ImageProcessor;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class IJMacroContentProvider implements FigureContentProvider, PlugIn {

    private static final String KEY_CODE = "code";
    private static final String KEY_ASPECT_MODE = "aspectMode";

    private static final String MODE_FIT = "fit";
    private static final String MODE_FILL = "fill";
    private static final String MODE_RESIZE_TO_OUTPUT = "resize to output";

    private static final String DEFAULT_CODE =
            "newImage(\"Untitled\", \"8-bit noise\", 100, 100, 1);\n" + //
                                "run(\"Median...\", \"radius=5\");\n" + //
                                "run(\"Enhance Contrast\", \"saturated=0.35\");\n" + //
                                "run(\"Apply LUT\");\n" + //
                                "run(\"Gaussian Blur...\", \"sigma=2\");\n" + //
                                "run(\"Cyan Hot\");\n";

    @Override
    public String getTypeName() {
        return "IJ Macro";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(KEY_CODE, "Code", ProviderProperty.Type.TEXTAREA, DEFAULT_CODE),
                new ProviderProperty(
                        KEY_ASPECT_MODE,
                        "Aspect",
                        ProviderProperty.Type.SELECT,
                        MODE_FILL,
                        Arrays.asList(MODE_FIT, MODE_FILL, MODE_RESIZE_TO_OUTPUT)));
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length < 7) {
            return new Object[] { null };
        }

        int targetWidthPx = toPositiveInt(panelProperties[5], 1);
        int targetHeightPx = toPositiveInt(panelProperties[6], 1);
        String dataSource = panelProperties.length > 8 ? toTrimmedString(panelProperties[8]) : null;

        Map<String, String> customProperties = extractCustomProperties(panelProperties);
        String macroCode = toTrimmedString(customProperties.get(KEY_CODE));
        if (macroCode == null) {
            macroCode = DEFAULT_CODE;
        }
        String runtimeMacroCode = "panelWidth=" + targetWidthPx + "; panelHeight=" + targetHeightPx + ";\n"
            + macroCode;

        String aspectMode = normalizeAspectMode(customProperties.get(KEY_ASPECT_MODE));
        ImagePlus input = resolveInputImage(dataSource, targetWidthPx, targetHeightPx);
        if (input == null) {
            return new Object[] { null };
        }

        ImagePlus output = runMacro(runtimeMacroCode, input);
        if (output == null || output.getProcessor() == null) {
            System.err.println("Fig_Space IJ Macro provider: macro produced no output image.");
            return new Object[] { null };
        }

        BufferedImage outputImage = toDisplayBufferedImage(output);
        if (outputImage == null) {
            System.err.println("Fig_Space IJ Macro provider: output processor could not convert to image.");
            return new Object[] { null };
        }

        if (MODE_RESIZE_TO_OUTPUT.equals(aspectMode)) {
            return new Object[] {
                    outputImage,
                    dataSource == null ? null : "datasource:" + dataSource,
                    "panelsizepx:" + outputImage.getWidth() + "," + outputImage.getHeight()
            };
        }

        BufferedImage adapted = MODE_FILL.equals(aspectMode)
                ? scaleToFill(outputImage, targetWidthPx, targetHeightPx)
                : scaleToFit(outputImage, targetWidthPx, targetHeightPx);

        return new Object[] {
                adapted,
                dataSource == null ? null : "datasource:" + dataSource
        };
    }

    @Override
    public void run(String arg) {
        // Content provider plugin entry point; called by host if needed.
    }

    private ImagePlus resolveInputImage(String dataSource, int targetWidthPx, int targetHeightPx) {
        if (dataSource != null && !dataSource.isEmpty()) {
            ImagePlus fromFile = IJ.openImage(dataSource);
            if (fromFile != null) {
                return fromFile;
            }
        }
        return new ImagePlus("Macro Input", new ColorProcessor(targetWidthPx, targetHeightPx));
    }

    private ImagePlus runMacro(String macroCode, ImagePlus input) {
        Interpreter interpreter = new Interpreter();
        try {
            WindowManager.setTempCurrentImage(input);
            ImagePlus output = interpreter.runBatchMacro(macroCode, input);
            if (output != null) {
                return output;
            }
            return WindowManager.getCurrentImage();
        } catch (RuntimeException ex) {
            System.err.println("Fig_Space IJ Macro provider: macro failed: " + ex.getMessage());
            return null;
        } finally {
            WindowManager.setTempCurrentImage(null);
        }
    }

    private BufferedImage toDisplayBufferedImage(ImagePlus imp) {
        if (imp == null) {
            return null;
        }

        ImagePlus source = imp;
        if (source.getType() == ImagePlus.COLOR_256) {
            source = source.duplicate();
            new ImageConverter(source).convertToRGB();
        }

        if (source.getOverlay() != null && !source.getHideOverlay()) {
            return source.flatten().getBufferedImage();
        }

        BufferedImage image = source.getBufferedImage();
        if (image != null) {
            return image;
        }

        ImageProcessor processor = source.getProcessor();
        return processor == null ? null : processor.convertToColorProcessor().getBufferedImage();
    }

    private BufferedImage scaleToFit(BufferedImage source, int width, int height) {
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = out.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        double scale = Math.min((double) width / source.getWidth(), (double) height / source.getHeight());
        int drawW = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int drawH = Math.max(1, (int) Math.round(source.getHeight() * scale));
        int drawX = (width - drawW) / 2;
        int drawY = (height - drawH) / 2;
        g2.drawImage(source, drawX, drawY, drawW, drawH, null);
        g2.dispose();
        return out;
    }

    private BufferedImage scaleToFill(BufferedImage source, int width, int height) {
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = out.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        double scale = Math.max((double) width / source.getWidth(), (double) height / source.getHeight());
        int drawW = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int drawH = Math.max(1, (int) Math.round(source.getHeight() * scale));
        int drawX = (width - drawW) / 2;
        int drawY = (height - drawH) / 2;
        g2.drawImage(source, drawX, drawY, drawW, drawH, null);
        g2.dispose();
        return out;
    }

    private String normalizeAspectMode(String raw) {
        String value = toTrimmedString(raw);
        if (MODE_FILL.equals(value) || MODE_RESIZE_TO_OUTPUT.equals(value)) {
            return value;
        }
        return MODE_FILL;
    }

    private String toTrimmedString(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private int toPositiveInt(Object value, int fallback) {
        if (value instanceof Number) {
            int intValue = (int) Math.round(((Number) value).doubleValue());
            return Math.max(1, intValue);
        }
        return fallback;
    }

    private Map<String, String> extractCustomProperties(Object[] panelProperties) {
        if (panelProperties.length <= 10 || !(panelProperties[10] instanceof Map<?, ?>)) {
            return Collections.emptyMap();
        }

        Map<?, ?> raw = (Map<?, ?>) panelProperties[10];
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String key = entry.getKey().toString();
            String value = entry.getValue() == null ? "" : entry.getValue().toString();
            out.put(key, value);
        }
        return out;
    }
}
