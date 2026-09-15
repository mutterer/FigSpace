package org.mutterer.imagej1;

import bvb.core.BigVolumeBrowser;
import bvb.core.BVBSettings;
import bvb.animation.SceneView;
import bvb.animation.utils.PropertyBinding;
import bvb.io.codecs.ValueCodec;
import bvb.io.dto.ObjectStateDTO;
import bvb.io.dto.PropertyStateDTO;
import bvb.io.dto.SceneStateDTO;
import bvb.io.dto.SerializationIO;
import bvb.registry.PropertyRegistry;
import ij.IJ;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import javax.swing.SwingUtilities;

/** Interactive FigSpace renderer backed by BigVolumeBrowser. */
public class BigVolumeBrowserContentProvider implements FigureContentProvider {

    private static final String KEY_FILE_PATH = "file_path";
    private static final String KEY_SCENE_STATE = "bvb_scene_state";
    private static final int MAX_DISPLAY_EDGE = 1200;
    private static final int MIN_DISPLAY_EDGE = 360;

    @Override
    public String getTypeName() {
        return "BigVolumeBrowser";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(KEY_FILE_PATH, "File", ProviderProperty.Type.FILE, ""),
                new ProviderProperty(KEY_SCENE_STATE, "Scene state", ProviderProperty.Type.HIDDEN, ""));
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length < 11) {
            return new Object[] { null };
        }

        final int panelWidth = positiveInt(panelProperties[5]);
        final int panelHeight = positiveInt(panelProperties[6]);
        final Map<String, String> properties = customProperties(panelProperties[10]);
        final String filePath = trim(properties.get(KEY_FILE_PATH));
        final String savedState = trim(properties.get(KEY_SCENE_STATE));
        if (filePath.isEmpty()) {
            IJ.log("Fig_Space BigVolumeBrowser provider: select a file first.");
            return new Object[] { null };
        }
        if (!new File(filePath).exists()) {
            IJ.log("Fig_Space BigVolumeBrowser provider: file does not exist: " + filePath);
            return new Object[] { null };
        }

        final BigVolumeBrowser browser = new BigVolumeBrowser();
        final CountDownLatch closed = new CountDownLatch(1);
        final BufferedImage[] image = new BufferedImage[1];
        final String[] sceneJson = new String[1];
        try {
            runOnEdtAndWait(() -> {
                browser.startBVB("BigVolumeBrowser — FigSpace");
                browser.bvvFrame.setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
                WindowListener[] bvbCloseListeners = browser.bvvFrame.getWindowListeners();
                for (WindowListener listener : bvbCloseListeners) {
                    browser.bvvFrame.removeWindowListener(listener);
                }
                browser.bvvFrame.addWindowListener(new WindowAdapter() {
                    @Override
                    public void windowClosing(WindowEvent event) {
                        sceneJson[0] = captureSceneState(browser);
                        image[0] = captureDisplay(browser, panelWidth, panelHeight);
                    }

                    @Override
                    public void windowClosed(WindowEvent event) {
                        closed.countDown();
                    }
                });
                // Window listeners are invoked in registration order. Capture
                // the live OpenGL-backed canvas before BVV's listener stops it.
                for (WindowListener listener : bvbCloseListeners) {
                    browser.bvvFrame.addWindowListener(listener);
                }
            });

            loadDataSource(browser, filePath);
            if (!savedState.isEmpty()) {
                runOnEdtAndWait(() -> restoreSceneState(browser, savedState));
            }
            // Loading a source can trigger additional BVB layout work. Apply
            // the final viewer/controls geometry only after that has finished.
            runOnEdtAndWait(() -> {
                setDisplayAspect(browser, panelWidth, panelHeight);
                browser.bvvFrame.toFront();
            });

            closed.await();

            if (image[0] == null || sceneJson[0] == null) {
                runOnEdtAndWait(() -> {
                    if (sceneJson[0] == null) sceneJson[0] = captureSceneState(browser);
                    if (image[0] == null) image[0] = captureDisplay(browser, panelWidth, panelHeight);
                });
            }

            Map<String, String> metadata = new LinkedHashMap<String, String>();
            metadata.put(KEY_FILE_PATH, filePath);
            if (sceneJson[0] != null && !sceneJson[0].isEmpty()) {
                metadata.put(KEY_SCENE_STATE, sceneJson[0]);
            }
            return new Object[] { image[0], "datasource:" + filePath, metadata };
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            IJ.log("Fig_Space BigVolumeBrowser provider was interrupted.");
            return new Object[] { null };
        } catch (Throwable error) {
            IJ.log("Fig_Space BigVolumeBrowser provider error: " + error.getMessage());
            error.printStackTrace();
            return new Object[] { null };
        }
    }

    private void loadDataSource(BigVolumeBrowser browser, String filePath) throws Exception {
        final Throwable[] failure = new Throwable[1];
        runOnEdtAndWait(() -> {
            try {
                if (filePath.toLowerCase().endsWith(".xml")) {
                    browser.loadBDVHDF5(filePath);
                } else {
                    browser.loadBioFormats(filePath);
                }
            } catch (Throwable error) {
                failure[0] = error;
            }
        });
        if (failure[0] != null) {
            throw new Exception("Could not open datasource in BigVolumeBrowser", failure[0]);
        }
    }

    private void restoreSceneState(BigVolumeBrowser browser, String json) {
        try {
            SceneStateDTO state = SerializationIO.MAPPER.readValue(json, SceneStateDTO.class);
            SceneStateDTO.restoreState(browser, state, null);
            browser.repaintBVV();
        } catch (Throwable error) {
            IJ.log("Fig_Space BigVolumeBrowser provider: stored scene state could not be restored: "
                    + error.getMessage());
        }
    }

    private String captureSceneState(BigVolumeBrowser browser) {
        try {
            return SerializationIO.MAPPER.writeValueAsString(captureValidSceneState(browser));
        } catch (Throwable error) {
            IJ.log("Fig_Space BigVolumeBrowser provider: scene state could not be captured: "
                    + error.getMessage());
            return "";
        }
    }

    /**
     * BVB 0.1.3 can expose a clip_range property before its bounds have been
     * initialized. Its stock capture method then fails the entire scene. Keep
     * the same DTO format, but omit only individual properties that cannot be
     * read or encoded.
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    private SceneStateDTO captureValidSceneState(BigVolumeBrowser browser) {
        SceneStateDTO scene = new SceneStateDTO();
        scene.BVBVersion = BVBSettings.sVersion;
        scene.bvbObjects = browser.objectHashStorage.toDTO();

        SceneView view = SceneView.getCurrentSceneView(browser.bvvViewer);
        scene.timePoint = view.getTimeFrame();
        view.getViewerTransform().toArray(scene.transformMatrix);

        for (String objectId : scene.bvbObjects.presentObjectsNames) {
            ObjectStateDTO objectState = new ObjectStateDTO();
            objectState.objectId = objectId;
            Object object = browser.objectHashStorage.getObjectFromHash(objectId);
            for (String propertyName : PropertyRegistry.getPropertyNames(object)) {
                try {
                    PropertyBinding binding = browser.propertyRegistry.get(objectId, propertyName);
                    if (binding == null) continue;
                    Object value = binding.property.get();
                    if (value == null) continue;
                    ValueCodec codec = BigVolumeBrowser.registry.getByClass(value.getClass());
                    if (codec == null) continue;

                    PropertyStateDTO propertyState = new PropertyStateDTO();
                    propertyState.propertyName = propertyName;
                    propertyState.valueType = codec.getTypeId();
                    propertyState.value = codec.encode(value);
                    objectState.properties.add(propertyState);
                } catch (Throwable invalidProperty) {
                    // BVB 0.1.3 exposes some optional properties before their
                    // backing bounds/source has been initialized. They are
                    // intentionally absent from the saved DTO.
                }
            }
            scene.objects.add(objectState);
        }
        return scene;
    }

    private BufferedImage captureDisplay(BigVolumeBrowser browser, int width, int height) {
        // Match BVB's own AnimationSnapshot implementation. Painting only the
        // display component can omit the volume-rendered framebuffer.
        Component display = browser.bvvViewer;
        BufferedImage source = new BufferedImage(
                Math.max(1, display.getWidth()), Math.max(1, display.getHeight()), BufferedImage.TYPE_INT_ARGB);
        Graphics2D sourceGraphics = source.createGraphics();
        display.paint(sourceGraphics);
        sourceGraphics.dispose();

        BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D outputGraphics = output.createGraphics();
        int sourceWidth = source.getWidth();
        int sourceHeight = source.getHeight();
        double sourceAspect = sourceWidth / (double) sourceHeight;
        double targetAspect = width / (double) height;
        int cropX = 0;
        int cropY = 0;
        int cropWidth = sourceWidth;
        int cropHeight = sourceHeight;
        if (sourceAspect > targetAspect) {
            cropWidth = Math.max(1, (int) Math.round(sourceHeight * targetAspect));
            cropX = (sourceWidth - cropWidth) / 2;
        } else if (sourceAspect < targetAspect) {
            cropHeight = Math.max(1, (int) Math.round(sourceWidth / targetAspect));
            cropY = (sourceHeight - cropHeight) / 2;
        }
        outputGraphics.drawImage(source,
                0, 0, width, height,
                cropX, cropY, cropX + cropWidth, cropY + cropHeight,
                null);
        outputGraphics.dispose();
        return output;
    }

    private void setDisplayAspect(BigVolumeBrowser browser, int panelWidth, int panelHeight) {
        final int controlsWidth = 360;
        Dimension size = fitDisplayOnScreen(displaySize(panelWidth, panelHeight), controlsWidth);
        Component display = browser.bvvViewer;
        bdv.ui.splitpanel.SplitPanel splitPanel = browser.bvvFrame.getSplitPanel();

        // Force expansion before computing preferred sizes. BVB's default card
        // scroll pane prefers about 800 px, so bound it explicitly.
        splitPanel.setCollapsed(true);
        splitPanel.setCollapsed(false);
        Component controls = splitPanel.getRightComponent();
        if (controls != null) {
            controls.setPreferredSize(new Dimension(controlsWidth, size.height));
        }
        splitPanel.setResizeWeight(1.0);
        display.setPreferredSize(size);
        int dividerWidth = Math.max(1, splitPanel.getDividerSize());
        splitPanel.setPreferredSize(new Dimension(
                size.width + controlsWidth + dividerWidth,
                size.height));
        browser.bvvFrame.pack();
        splitPanel.setCollapsed(false);
        splitPanel.setDividerLocation(size.width);

        // pack() can still allocate a few extra pixels to the viewer because
        // BVB's split pane and borders participate in layout. Resize the frame
        // by the measured difference so the component we snapshot has the
        // panel's exact aspect ratio.
        browser.bvvFrame.validate();
        int widthCorrection = size.width - display.getWidth();
        int heightCorrection = size.height - display.getHeight();
        if (widthCorrection != 0 || heightCorrection != 0) {
            browser.bvvFrame.setSize(
                    Math.max(1, browser.bvvFrame.getWidth() + widthCorrection),
                    Math.max(1, browser.bvvFrame.getHeight() + heightCorrection));
            browser.bvvFrame.validate();
        }
        splitPanel.setDividerLocation(size.width);
    }

    private Dimension fitDisplayOnScreen(Dimension requested, int controlsWidth) {
        Rectangle available = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int maxWidth = Math.max(MIN_DISPLAY_EDGE, available.width - controlsWidth - 80);
        int maxHeight = Math.max(MIN_DISPLAY_EDGE, available.height - 100);
        double scale = Math.min(1.0, Math.min(
                maxWidth / (double) requested.width,
                maxHeight / (double) requested.height));
        return new Dimension(
                Math.max(1, (int) Math.floor(requested.width * scale)),
                Math.max(1, (int) Math.floor(requested.height * scale)));
    }

    private Dimension displaySize(int width, int height) {
        double scale = Math.min(1.0, MAX_DISPLAY_EDGE / (double) Math.max(width, height));
        int scaledWidth = Math.max(1, (int) Math.round(width * scale));
        int scaledHeight = Math.max(1, (int) Math.round(height * scale));
        if (Math.min(scaledWidth, scaledHeight) < MIN_DISPLAY_EDGE) {
            double grow = MIN_DISPLAY_EDGE / (double) Math.min(scaledWidth, scaledHeight);
            scaledWidth = Math.max(1, (int) Math.round(scaledWidth * grow));
            scaledHeight = Math.max(1, (int) Math.round(scaledHeight * grow));
        }
        return new Dimension(scaledWidth, scaledHeight);
    }

    private void runOnEdtAndWait(Runnable action) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) {
            action.run();
        } else {
            SwingUtilities.invokeAndWait(action);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> customProperties(Object value) {
        if (!(value instanceof Map)) return new LinkedHashMap<String, String>();
        Map<String, String> result = new LinkedHashMap<String, String>();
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
