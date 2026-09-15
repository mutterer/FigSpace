package org.mutterer.imagej1;

import ij.IJ;
import ij.ImagePlus;
import ij.gui.ImageWindow;
import ij.gui.Toolbar;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/** Interactive FigSpace renderer backed by 3DScript's Interactive Raycaster. */
public class ThreeDScriptInteractiveContentProvider implements FigureContentProvider {

    private static final String KEY_FILE_PATH = "file_path";
    private static final String KEY_BOOKMARK = "3dscript_bookmark";

    @Override
    public String getTypeName() {
        return "3DScript interactive";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(KEY_FILE_PATH, "File", ProviderProperty.Type.FILE, ""),
                new ProviderProperty(KEY_BOOKMARK, "Bookmark", ProviderProperty.Type.HIDDEN, ""));
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length < 11) return new Object[] { null };

        int panelWidth = positiveInt(panelProperties[5]);
        int panelHeight = positiveInt(panelProperties[6]);
        Map<String, String> properties = customProperties(panelProperties[10]);
        String filePath = trim(properties.get(KEY_FILE_PATH));
        String savedBookmark = trim(properties.get(KEY_BOOKMARK));
        if (filePath.isEmpty()) {
            IJ.log("Fig_Space 3DScript interactive provider: select an image file first.");
            return new Object[] { null };
        }

        File sourceFile = new File(filePath);
        if (!sourceFile.isFile()) {
            IJ.log("Fig_Space 3DScript interactive provider: file does not exist: " + filePath);
            return new Object[] { null };
        }

        ImagePlus source = IJ.openImage(filePath);
        if (source == null || source.getProcessor() == null) {
            IJ.log("Fig_Space 3DScript interactive provider: ImageJ could not open: " + filePath);
            return new Object[] { null };
        }

        final BufferedImage[] captured = new BufferedImage[1];
        final String[] bookmark = new String[1];
        final CountDownLatch closed = new CountDownLatch(1);
        try {
            // InteractiveRaycaster uses the input image canvas magnification when it
            // chooses its initial output size, so the datasource must have a window.
            source.show();
            if (source.getCanvas() == null) {
                throw new IllegalStateException("ImageJ did not create a canvas for the datasource image");
            }

            Class<?> raycasterClass = Class.forName("animation3d.main.InteractiveRaycaster");
            Object interactive = raycasterClass.getDeclaredConstructor().newInstance();
            raycasterClass.getMethod("setup", String.class, ImagePlus.class).invoke(interactive, "", source);
            raycasterClass.getMethod("run", ij.process.ImageProcessor.class)
                    .invoke(interactive, source.getProcessor());

            Object renderer = field(interactive, "renderer");
            ImagePlus output = (ImagePlus) field(interactive, "outputImage");
            java.awt.Window dialog = (java.awt.Window) field(interactive, "dialog");
            if (renderer == null || output == null || output.getWindow() == null) {
                closeDialog(dialog);
                throw new IllegalStateException("3DScript did not create its interactive image window");
            }

            if (!savedBookmark.isEmpty()) restoreBookmark(interactive, renderer, savedBookmark, output);

            ImageWindow outputWindow = output.getWindow();
            outputWindow.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent event) {
                    bookmark[0] = captureBookmark(renderer);
                    captured[0] = fitWithBackground(output, panelWidth, panelHeight);
                    closeDialog(dialog);
                    closeSource(source);
                }

                @Override
                public void windowClosed(WindowEvent event) {
                    closed.countDown();
                }
            });

            outputWindow.toFront();
            closed.await();
            if (captured[0] == null) captured[0] = fitWithBackground(output, panelWidth, panelHeight);
            if (bookmark[0] == null) bookmark[0] = captureBookmark(renderer);

            Map<String, String> metadata = new LinkedHashMap<String, String>();
            metadata.put(KEY_FILE_PATH, filePath);
            if (bookmark[0] != null && !bookmark[0].isEmpty()) metadata.put(KEY_BOOKMARK, bookmark[0]);
            return new Object[] { captured[0], "datasource:" + filePath, metadata };
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            closeSource(source);
            IJ.log("Fig_Space 3DScript interactive provider was interrupted.");
            return new Object[] { null };
        } catch (ClassNotFoundException missing) {
            closeSource(source);
            IJ.log("Fig_Space 3DScript interactive provider: 3DScript is not installed. "
                    + "Enable the 3Dscript Fiji update site and restart Fiji.");
            return new Object[] { null };
        } catch (Throwable error) {
            closeSource(source);
            Throwable cause = error.getCause() == null ? error : error.getCause();
            IJ.log("Fig_Space 3DScript interactive provider error: " + cause.getMessage());
            cause.printStackTrace();
            return new Object[] { null };
        }
    }

    private void restoreBookmark(Object interactive, Object renderer, String text, ImagePlus output) throws Exception {
        Object bookmarkPanel = field(interactive, "bookmarkPanel");
        String animation = text.replaceFirst("(?m)^\\s*At bookmark [^:]*:", "At frame 0:");
        Method compute = bookmarkPanel.getClass().getMethod("computeAnimations", String.class, int.class, int.class);
        List<?> states = (List<?>) compute.invoke(bookmarkPanel, animation, 0, 0);
        if (states == null || states.isEmpty()) return;

        Object state = states.get(0);
        Object current = renderer.getClass().getMethod("getRenderingState").invoke(renderer);
        invokeCompatible(current, "setFrom", state);
        invokeCompatible(interactive, "setGUIFromRenderingState", state);
        interactive.getClass().getMethod("setOutputSize", int.class, int.class)
                .invoke(interactive, output.getWidth(), output.getHeight());
    }

    private String captureBookmark(Object renderer) {
        try {
            Object state = renderer.getClass().getMethod("getRenderingState").invoke(renderer);
            Class<?> recordingsClass = Class.forName("animation3d.renderer3d.RecordingProvider");
            Object recordings = recordingsClass.getMethod("getInstance").invoke(null);
            Object body = invokeCompatible(recordings, "getRecordingForEverything", state);
            return "At bookmark FigSpace:\n" + (body == null ? "" : body.toString());
        } catch (Throwable error) {
            IJ.log("Fig_Space 3DScript interactive provider: bookmark could not be captured: "
                    + error.getMessage());
            return "";
        }
    }

    private BufferedImage fitWithBackground(ImagePlus output, int width, int height) {
        BufferedImage source = output == null ? null : output.getBufferedImage();
        if (source == null) return null;

        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = target.createGraphics();
        Color background = Toolbar.getBackgroundColor();
        graphics.setColor(background == null ? Color.WHITE : background);
        graphics.fillRect(0, 0, width, height);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        double scale = Math.min(width / (double) source.getWidth(), height / (double) source.getHeight());
        int drawWidth = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int drawHeight = Math.max(1, (int) Math.round(source.getHeight() * scale));
        graphics.drawImage(source, (width - drawWidth) / 2, (height - drawHeight) / 2,
                drawWidth, drawHeight, null);
        graphics.dispose();
        return target;
    }

    private void closeDialog(java.awt.Window dialog) {
        if (dialog == null || !dialog.isDisplayable()) return;
        java.awt.EventQueue.invokeLater(() ->
                dialog.dispatchEvent(new WindowEvent(dialog, WindowEvent.WINDOW_CLOSING)));
    }

    private void closeSource(ImagePlus source) {
        if (source == null || source.getWindow() == null) return;
        source.changes = false;
        java.awt.EventQueue.invokeLater(source::close);
    }

    private Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private Object invokeCompatible(Object owner, String name, Object argument) throws Exception {
        for (Method method : owner.getClass().getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == 1
                    && method.getParameterTypes()[0].isAssignableFrom(argument.getClass())) {
                return method.invoke(owner, argument);
            }
        }
        throw new NoSuchMethodException(owner.getClass().getName() + "." + name);
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> customProperties(Object value) {
        Map<String, String> result = new LinkedHashMap<String, String>();
        if (!(value instanceof Map)) return result;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                result.put(entry.getKey().toString(), entry.getValue().toString());
            }
        }
        return result;
    }

    private int positiveInt(Object value) {
        if (value instanceof Number) return Math.max(1, ((Number) value).intValue());
        try {
            return Math.max(1, Integer.parseInt(String.valueOf(value)));
        } catch (RuntimeException ignored) {
            return 1;
        }
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
