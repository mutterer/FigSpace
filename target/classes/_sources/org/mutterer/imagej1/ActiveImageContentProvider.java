package org.mutterer.imagej1;

import ij.ImagePlus;
import ij.WindowManager;
import ij.plugin.PlugIn;
import ij.process.ImageConverter;
import ij.process.ImageProcessor;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ActiveImageContentProvider implements FigureContentProvider, PlugIn {

    private static final String KEY_INTERPOLATION = "interpolation";
    private static final String INTERP_NEAREST = "nearest neighbor";
    private static final String INTERP_LINEAR = "linear";
    private static final String INTERP_CUBIC = "cubic convolution";
    private static final String INTERP_BSPLINE3 = "cubic B-spline";
    private static final String INTERP_OMOMS3 = "cubic O-MOMS";
    private static final String INTERP_BSPLINE5 = "quintic B-spline";

    private static final ProviderProperty INTERPOLATION_PROPERTY = new ProviderProperty(
            KEY_INTERPOLATION,
            "Interpolation",
            ProviderProperty.Type.SELECT,
            INTERP_BSPLINE5,
            Arrays.asList(
                    INTERP_NEAREST,
                    INTERP_LINEAR,
                    INTERP_CUBIC,
                    INTERP_BSPLINE3,
                    INTERP_OMOMS3,
                    INTERP_BSPLINE5));

    @Override
    public String getTypeName() {
        return "Active Image";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(INTERPOLATION_PROPERTY);
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length < 7) {
            return new Object[] { null };
        }

        int targetWidthPx = toPositiveInt(panelProperties[5], 1);
        int targetHeightPx = toPositiveInt(panelProperties[6], 1);
        Map<String, String> customProperties = extractCustomProperties(panelProperties);
        int interpolation = resolveInterpolationScheme(customProperties.get(KEY_INTERPOLATION));

        ImagePlus active = WindowManager.getCurrentImage();
        if (active == null || active.getProcessor() == null) {
            return new Object[] { null };
        }

        // Use display-based extraction so composite/channel images are captured as the
        // visible RGB view (matching FigureJ behavior expectations).
        BufferedImage sourceView = toDisplayBufferedImage(active);
        if (sourceView == null) {
            return new Object[] { null };
        }
        ImagePlus sourceViewImage = new ImagePlus("Active Image View", sourceView);

        BufferedImage image = transformFillUsingImageScience(sourceViewImage, targetWidthPx, targetHeightPx, interpolation);
        if (image == null) {
            image = scaleToFill(sourceView,
                    targetWidthPx,
                    targetHeightPx,
                    interpolation);
        }

        if (image == null) {
            return new Object[] { null };
        }

        return new Object[] {
                image,
                "datasource:active:" + active.getTitle()
        };
    }

    @Override
    public void run(String arg) {
        // Content provider plugin entry point; called by host if needed.
    }

    private BufferedImage transformFillUsingImageScience(
            ImagePlus sourceImage,
            int panelW,
            int panelH,
            int interpolation) {
        if (sourceImage == null || sourceImage.getProcessor() == null || panelW <= 0 || panelH <= 0) {
            return null;
        }

        try {
            int srcW = Math.max(1, sourceImage.getWidth());
            int srcH = Math.max(1, sourceImage.getHeight());
            double scale = Math.max((double) panelW / (double) srcW, (double) panelH / (double) srcH);

            Class<?> axesClass = Class.forName("imagescience.image.Axes");
            Class<?> transformClass = Class.forName("imagescience.transform.Transform");
            Class<?> affineClass = Class.forName("imagescience.transform.Affine");
            Class<?> imageClass = Class.forName("imagescience.image.Image");

            Object transform = transformClass.getDeclaredConstructor().newInstance();
            Field axesX = axesClass.getField("X");
            Field axesY = axesClass.getField("Y");

            Method scaleMethod = transformClass.getMethod("scale", double.class, int.class);
            scaleMethod.invoke(transform, scale, axesX.getInt(null));
            scaleMethod.invoke(transform, scale, axesY.getInt(null));

            Method wrapMethod = imageClass.getMethod("wrap", ImagePlus.class);
            Object imageScienceImage = wrapMethod.invoke(null, sourceImage);

            Object affine = affineClass.getDeclaredConstructor().newInstance();
            Method runMethod = affineClass.getMethod(
                    "run",
                    imageClass,
                    transformClass,
                    int.class,
                    boolean.class,
                    boolean.class,
                    boolean.class);

            imageScienceImage = runMethod.invoke(
                    affine,
                    imageScienceImage,
                    transform,
                    interpolation,
                    true,
                    false,
                    false);

            Method imageplusMethod = imageClass.getMethod("imageplus");
            ImagePlus result = (ImagePlus) imageplusMethod.invoke(imageScienceImage);
            if (result == null || result.getProcessor() == null) {
                return null;
            }

            int roiX = Math.max(0, (result.getWidth() - panelW) / 2);
            int roiY = Math.max(0, (result.getHeight() - panelH) / 2);
            int roiW = Math.min(panelW, result.getWidth());
            int roiH = Math.min(panelH, result.getHeight());
            result.setRoi(roiX, roiY, roiW, roiH);

            ImageProcessor cropped = result.getProcessor().crop();
            if (roiW != panelW || roiH != panelH) {
                cropped = cropped.resize(panelW, panelH);
            }
            return cropped.convertToColorProcessor().getBufferedImage();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private BufferedImage scaleToFill(BufferedImage source, int width, int height, int interpolation) {
        if (source == null || width <= 0 || height <= 0) {
            return null;
        }

        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = out.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, toAwtInterpolation(interpolation));

        double scale = Math.max((double) width / source.getWidth(), (double) height / source.getHeight());
        int drawW = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int drawH = Math.max(1, (int) Math.round(source.getHeight() * scale));
        int drawX = (width - drawW) / 2;
        int drawY = (height - drawH) / 2;
        g2.drawImage(source, drawX, drawY, drawW, drawH, null);
        g2.dispose();
        return out;
    }

    private Object toAwtInterpolation(int interpolation) {
        int nearest = getImageScienceInterpolationConstant("NEAREST", 0);
        int linear = getImageScienceInterpolationConstant("LINEAR", 1);
        if (interpolation == nearest) {
            return RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR;
        }
        if (interpolation == linear) {
            return RenderingHints.VALUE_INTERPOLATION_BILINEAR;
        }
        return RenderingHints.VALUE_INTERPOLATION_BICUBIC;
    }

    private int resolveInterpolationScheme(String interpolationLabel) {
        String normalized = interpolationLabel == null
                ? INTERP_BSPLINE5
                : interpolationLabel.trim();

        if (INTERP_NEAREST.equalsIgnoreCase(normalized)) {
            return getImageScienceInterpolationConstant("NEAREST", 0);
        }
        if (INTERP_LINEAR.equalsIgnoreCase(normalized)) {
            return getImageScienceInterpolationConstant("LINEAR", 1);
        }
        if (INTERP_CUBIC.equalsIgnoreCase(normalized)) {
            return getImageScienceInterpolationConstant("CUBIC", 2);
        }
        if (INTERP_BSPLINE3.equalsIgnoreCase(normalized)) {
            return getImageScienceInterpolationConstant("BSPLINE3", 3);
        }
        if (INTERP_OMOMS3.equalsIgnoreCase(normalized)) {
            return getImageScienceInterpolationConstant("OMOMS3", 4);
        }
        if (INTERP_BSPLINE5.equalsIgnoreCase(normalized)) {
            return getImageScienceInterpolationConstant("BSPLINE5", 5);
        }
        return getImageScienceInterpolationConstant("BSPLINE5", 5);
    }

    private int getImageScienceInterpolationConstant(String constantName, int fallback) {
        try {
            Class<?> affineClass = Class.forName("imagescience.transform.Affine");
            Field field = affineClass.getField(constantName);
            return field.getInt(null);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private int toPositiveInt(Object value, int fallback) {
        if (value instanceof Number) {
            int intValue = (int) Math.round(((Number) value).doubleValue());
            return Math.max(1, intValue);
        }
        return fallback;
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
