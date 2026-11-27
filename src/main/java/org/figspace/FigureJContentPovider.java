package org.figspace;

import ij.IJ;
import ij.CompositeImage;
import ij.ImagePlus;
import ij.gui.ImageCanvas;
import ij.gui.Line;
import ij.gui.PolygonRoi;
import ij.gui.Roi;
import ij.gui.Toolbar;
import ij.macro.Interpreter;
import ij.plugin.tool.PlugInTool;
import ij.process.FloatPolygon;
import ij.process.ImageProcessor;
import ij.process.LUT;
import ij.plugin.PlugIn;

import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Point;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.SwingUtilities;

public class FigureJContentPovider implements FigureContentProvider, PlugIn {

    private static final String KEY_SOURCE_FILE = "sourceFile";
    private static final String KEY_INTERPOLATION = "interpolation";
    private static final String KEY_SCALEBAR_SIZE = "scalebar_size";
    private static final String INTERP_NEAREST = "nearest neighbor";
    private static final String INTERP_LINEAR = "linear";
    private static final String INTERP_CUBIC = "cubic convolution";
    private static final String INTERP_BSPLINE3 = "cubic B-spline";
    private static final String INTERP_OMOMS3 = "cubic O-MOMS";
    private static final String INTERP_BSPLINE5 = "quintic B-spline";
    private static final long VIEWFINDER_CLICK_ARM_DELAY_MS = 500L;

    private static final ProviderProperty SOURCE_FILE_PROPERTY = new ProviderProperty(
            KEY_SOURCE_FILE,
            "Source Image File",
            ProviderProperty.Type.FILE,
            "");

    private static final ProviderProperty INTERPOLATION_PROPERTY = new ProviderProperty(
        KEY_INTERPOLATION,
        "Interpolation",
        ProviderProperty.Type.SELECT,
        INTERP_NEAREST,
        Arrays.asList(
            INTERP_NEAREST,
            INTERP_LINEAR,
            INTERP_CUBIC,
            INTERP_BSPLINE3,
            INTERP_OMOMS3,
            INTERP_BSPLINE5));

    private static final ProviderProperty SCALEBAR_SIZE_PROPERTY = new ProviderProperty(
            KEY_SCALEBAR_SIZE,
            "Scalebar",
            ProviderProperty.Type.SLIDER_NUMFIELD,
            "");

    private static final ViewFinderDummyTool VIEW_FINDER_DUMMY_TOOL = new ViewFinderDummyTool();
    private static volatile boolean viewFinderToolRegistered = false;
    private static final Object BATCH_MODE_LOCK = new Object();
    private static int headlessBatchUsers = 0;
    private static boolean batchModeBeforeHeadless = false;

    @Override
    public String getTypeName() {
        return "FigureJ Panel Selection";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(SOURCE_FILE_PROPERTY, INTERPOLATION_PROPERTY, SCALEBAR_SIZE_PROPERTY);
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        boolean headless = panelProperties != null && panelProperties.length > 12
                && Boolean.TRUE.equals(panelProperties[12]);
        if (!headless) {
            return provideInternal(panelProperties, false);
        }

        enterHeadlessBatchMode();
        try {
            return provideInternal(panelProperties, true);
        } finally {
            leaveHeadlessBatchMode();
        }
    }

    private Object[] provideInternal(Object[] panelProperties, boolean headlessViewFinder) {
        if (panelProperties == null || panelProperties.length < 7) {
            return new Object[] { null };
        }

        int targetWidthPx = toPositiveInt(panelProperties[5], 1);
        int targetHeightPx = toPositiveInt(panelProperties[6], 1);
        String dataSource = panelProperties.length > 8 ? toTrimmedString(panelProperties[8]) : null;
        String sourceRectCoords = panelProperties.length > 9 ? toTrimmedString(panelProperties[9]) : null;
        DataSource inputDataSource = panelProperties.length > 11 && panelProperties[11] instanceof DataSource
                ? ((DataSource) panelProperties[11]).clone()
                : new DataSource();
        Map<String, String> customProperties = extractCustomProperties(panelProperties);
        String sourceFilePath = toTrimmedString(customProperties.get(KEY_SOURCE_FILE));
        String resolvedSource = firstNonEmpty(sourceFilePath, dataSource, inputDataSource.getFilePath());
        int interpolation = resolveInterpolationScheme(customProperties.get(KEY_INTERPOLATION));

        if (resolvedSource != null) {
            assignFilePath(inputDataSource, resolvedSource);
        }

        ImagePlus imp = resolveImage(resolvedSource, inputDataSource, headlessViewFinder);
        if (imp == null) {
            return new Object[] { null };
        }

        BufferedImage transformed = null;
        SelectionGeometry selection = null;
        double angleDeg = 0.0;
        double scaleFactor = 1.0;

        try {
            dataSource = normalizeDataSource(resolvedSource, imp);
            assignFilePath(inputDataSource, dataSource);
            inputDataSource.setExternalSource("");
            inputDataSource.setDimensions(imp.getDimensions());

            ImageProcessor sourceProcessor = imp.getProcessor();
            if (sourceProcessor == null) {
                System.err.println("Fig_Space provider: source processor is null.");
                return new Object[] { null };
            }

            selection = waitForViewfinderSelection(
                    imp,
                    sourceProcessor,
                    targetWidthPx,
                    targetHeightPx,
                    sourceRectCoords,
                    headlessViewFinder);
            if (selection == null || selection.bounds.width <= 0 || selection.bounds.height <= 0) {
                System.err.println("Fig_Space provider: no valid selection geometry.");
                return new Object[] { null };
            }

                TransferGeometry transferGeometry = computeTransferGeometry(selection, targetWidthPx);
                angleDeg = transferGeometry.angleDeg;
                scaleFactor = transferGeometry.scaleFactor;

                // FigureJ-style datasource metadata capture before/after transfer.
                inputDataSource.setCoords(selection.xVals.clone(), selection.yVals.clone());
                inputDataSource.setPixelCalibration(
                    imp.getCalibration().pixelWidth,
                    imp.getCalibration().getUnit());
                inputDataSource.setMacro("");
                inputDataSource.setFov(computeFov(selection, imp));
                inputDataSource.setDisplayRange(imp.getDisplayRangeMin(), imp.getDisplayRangeMax());
                inputDataSource.setSlice(imp.getSlice());
                inputDataSource.setChannel(imp.getChannel());
                inputDataSource.setFrame(imp.getFrame());
                inputDataSource.setActChs(getActiveChannels(imp));
                captureCompositeDisplayState(imp, inputDataSource);

            transformed = transformUsingImageScience(
                    imp,
                    selection,
                    targetWidthPx,
                    targetHeightPx,
                    interpolation);
            if (transformed == null) {
                Rectangle croppedBounds = cropBoundsToAspectRatio(selection.bounds, targetWidthPx, targetHeightPx);
                BufferedImage displayedImage = captureDisplayedImage(imp);
                BufferedImage sourceImage = displayedImage.getSubimage(
                        croppedBounds.x, croppedBounds.y, croppedBounds.width, croppedBounds.height);
                transformed = scaleToSize(sourceImage, targetWidthPx, targetHeightPx, interpolation);
            }

            inputDataSource.setPixelCalibration(
                    (1.0 / Math.max(1e-9, scaleFactor)) * imp.getCalibration().pixelWidth,
                    imp.getCalibration().getUnit());
            inputDataSource.setAngle(angleDeg);
            inputDataSource.setScaleFactor(scaleFactor);
        } catch (Throwable ex) {
            System.err.println("Fig_Space provider fatal error: " + ex.getMessage());
            ex.printStackTrace();
            return new Object[] { null };
        } finally {
            // Mirror FigureJ behavior: close the temporary source selection window after transfer.
            try {
                if (headlessViewFinder) {
                    Interpreter.removeBatchModeImage(imp);
                    imp.close();
                } else if (imp.getWindow() != null) {
                    SwingUtilities.invokeLater(imp::close);
                }
            } catch (Throwable ignored) {
                // Ignore cleanup failures.
            }
        }

        if (transformed == null) {
            System.err.println("Fig_Space provider: transformed image is null after all fallbacks.");
            return new Object[] { null };
        }

        return new Object[] {
            transformed,
            inputDataSource,
            "datasource:" + dataSource,
            "sourcerect:" + formatSourceRectCoords(selection),
            imp.getTitle(),
            selection.bounds
        };
    }

    @Override
    public void run(String arg) {
        // Content provider plugin entry point; called by host if needed.
    }

    public static void ensureViewFinderDummyToolInstalled() {
        try {
            Toolbar toolbar = Toolbar.getInstance();
            if (toolbar == null) {
                viewFinderToolRegistered = false;
                return;
            }
            int toolId = toolbar.getToolId(VIEW_FINDER_DUMMY_TOOL.getToolName());
            if (toolId < 0) {
                Toolbar.addPlugInTool(VIEW_FINDER_DUMMY_TOOL);
                toolId = toolbar.getToolId(VIEW_FINDER_DUMMY_TOOL.getToolName());
            }
            viewFinderToolRegistered = toolId >= 0;
        } catch (Throwable ex) {
            viewFinderToolRegistered = false;
            System.err.println("Fig_Space provider: could not pre-install viewfinder dummy tool: " + ex.getMessage());
        }
    }

    public static void selectViewFinderDummyTool() {
        try {
            Runnable selectTool = () -> {
                ensureViewFinderDummyToolInstalled();
                Toolbar toolbar = Toolbar.getInstance();
                int toolId = toolbar == null
                        ? -1
                        : toolbar.getToolId(VIEW_FINDER_DUMMY_TOOL.getToolName());
                if (!viewFinderToolRegistered || toolId < 0) {
                    throw new IllegalStateException("Fig_Space Viewfinder tool is not installed");
                }
                IJ.setTool(toolId);
                if (Toolbar.getToolId() != toolId) {
                    toolbar.setTool(toolId);
                }
            };
            if (SwingUtilities.isEventDispatchThread()) {
                selectTool.run();
            } else {
                SwingUtilities.invokeAndWait(selectTool);
            }
        } catch (Throwable ex) {
            System.err.println("Fig_Space provider: could not activate viewfinder dummy tool: " + ex.getMessage());
        }
    }

    private Rectangle resolveSourceBounds(ImagePlus imp, ImageProcessor processor) {
        Roi roi = imp.getRoi();
        Rectangle full = new Rectangle(0, 0, processor.getWidth(), processor.getHeight());
        if (roi == null) {
            return full;
        }

        Rectangle roiBounds = roi.getBounds();
        int x = clamp(roiBounds.x, 0, full.width - 1);
        int y = clamp(roiBounds.y, 0, full.height - 1);
        int w = Math.max(1, Math.min(roiBounds.width, full.width - x));
        int h = Math.max(1, Math.min(roiBounds.height, full.height - y));
        return new Rectangle(x, y, w, h);
    }

    private ImagePlus resolveImage(String dataSource, DataSource metadata, boolean headless) {
        if (dataSource == null || dataSource.isEmpty()) {
            System.err.println("Fig_Space provider: no source image configured. Set Source Image File first.");
            return null;
        }

        ImagePlus fromBioFormats = openWithBioFormatsWhenNeeded(dataSource, metadata);
        if (fromBioFormats != null) {
            if (!headless) {
                fromBioFormats.show();
            }
            applyStoredPlaneSelection(fromBioFormats, metadata);
            return fromBioFormats;
        }

        ImagePlus fromFile = IJ.openImage(dataSource);
        if (fromFile != null) {
            if (!headless) {
                fromFile.show();
            }
            applyStoredPlaneSelection(fromFile, metadata);
            return fromFile;
        }

        IJ.error("Could not open image file: " + dataSource);
        return null;
    }

    private static void enterHeadlessBatchMode() {
        synchronized (BATCH_MODE_LOCK) {
            if (headlessBatchUsers == 0) {
                batchModeBeforeHeadless = Interpreter.batchMode;
                Interpreter.batchMode = true;
            }
            headlessBatchUsers++;
        }
    }

    private static void leaveHeadlessBatchMode() {
        synchronized (BATCH_MODE_LOCK) {
            if (headlessBatchUsers <= 0) {
                return;
            }
            headlessBatchUsers--;
            if (headlessBatchUsers == 0) {
                Interpreter.batchMode = batchModeBeforeHeadless;
            }
        }
    }

    private ImagePlus openWithBioFormatsWhenNeeded(String path, DataSource metadata) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".czi") || lower.endsWith(".zvi")) {
            return openWithBioFormatsDirect(path);
        }
        if (lower.endsWith(".lif")) {
            return openWithBioFormatsLif(path, metadata);
        }
        return null;
    }

    private ImagePlus openWithBioFormatsDirect(String path) {
        try {
            Class<?> bfClass = Class.forName("loci.plugins.BF");
            Method openImagePlus = bfClass.getMethod("openImagePlus", String.class);
            Object images = openImagePlus.invoke(null, path);
            return firstImagePlus(images);
        } catch (Throwable ex) {
            IJ.log("Bio-Formats could not open file: " + path);
            System.err.println("Bio-Formats direct open failed: " + ex.getMessage());
            return null;
        }
    }

    private ImagePlus openWithBioFormatsLif(String path, DataSource metadata) {
        try {
            Class<?> importerOptionsClass = Class.forName("loci.plugins.in.ImporterOptions");
            Class<?> importProcessClass = Class.forName("loci.plugins.in.ImportProcess");
            Class<?> importerPrompterClass = Class.forName("loci.plugins.in.ImporterPrompter");
            Class<?> bfClass = Class.forName("loci.plugins.BF");

            Object options = importerOptionsClass.getDeclaredConstructor().newInstance();
            importerOptionsClass.getMethod("setId", String.class).invoke(options, path);
            importerOptionsClass.getMethod("setFirstTime", boolean.class).invoke(options, false);
            importerOptionsClass.getMethod("setUpgradeCheck", boolean.class).invoke(options, false);

            int viewHyperstack = importerOptionsClass.getField("VIEW_HYPERSTACK").getInt(null);
            importerOptionsClass.getMethod("setStackFormat", int.class).invoke(options, viewHyperstack);

            Object selectedOptions;
            int rememberedSerie = metadata == null ? 0 : metadata.getSelectedSerie();
            if (metadata != null && rememberedSerie > 0) {
                selectedOptions = options;
                importerOptionsClass.getMethod("clearSeries").invoke(selectedOptions);
                importerOptionsClass.getMethod("setSeriesOn", int.class, boolean.class)
                        .invoke(selectedOptions, rememberedSerie, true);
            } else {
                Object process = importProcessClass.getConstructor(importerOptionsClass).newInstance(options);
                importerPrompterClass.getConstructor(importProcessClass).newInstance(process);
                importProcessClass.getMethod("execute").invoke(process);

                selectedOptions = importProcessClass.getMethod("getOptions").invoke(process);
                importerOptionsClass.getMethod("setStackFormat", int.class).invoke(selectedOptions, viewHyperstack);

                int seriesCount = ((Number) importProcessClass.getMethod("getSeriesCount").invoke(process)).intValue();
                Method isSeriesOn = importerOptionsClass.getMethod("isSeriesOn", int.class);
                int selectedSerie = 0;
                for (int i = 0; i < seriesCount; i++) {
                    if (Boolean.TRUE.equals(isSeriesOn.invoke(selectedOptions, i))) {
                        selectedSerie = i;
                        break;
                    }
                }
                if (metadata != null) {
                    metadata.setSelectedSerie(selectedSerie);
                }
                importerOptionsClass.getMethod("clearSeries").invoke(selectedOptions);
                importerOptionsClass.getMethod("setSeriesOn", int.class, boolean.class)
                        .invoke(selectedOptions, selectedSerie, true);
            }

            Method openImagePlusWithOptions = bfClass.getMethod("openImagePlus", importerOptionsClass);
            Object images = openImagePlusWithOptions.invoke(null, selectedOptions);
            return lastImagePlus(images);
        } catch (Throwable ex) {
            IJ.log("Bio-Formats could not open LIF file: " + path);
            System.err.println("Bio-Formats LIF open failed: " + ex.getMessage());
            return null;
        }
    }

    private ImagePlus firstImagePlus(Object images) {
        if (!(images instanceof ImagePlus[])) {
            return null;
        }
        ImagePlus[] imps = (ImagePlus[]) images;
        return imps.length > 0 ? imps[0] : null;
    }

    private ImagePlus lastImagePlus(Object images) {
        if (!(images instanceof ImagePlus[])) {
            return null;
        }
        ImagePlus[] imps = (ImagePlus[]) images;
        return imps.length > 0 ? imps[imps.length - 1] : null;
    }

    private TransferGeometry computeTransferGeometry(SelectionGeometry selection, int panelWidthPx) {
        double[] xVals = selection.xVals;
        double[] yVals = selection.yVals;
        double angleDeg = Math.atan((yVals[3] - yVals[0]) / (xVals[3] - xVals[0])) * 180.0 / Math.PI
                + ((xVals[3] < xVals[0]) ? 180.0 : 0.0);
        Line top = new Line(xVals[0], yVals[0], xVals[3], yVals[3]);
        double scaleFactor = panelWidthPx / Math.max(1e-9, top.getRawLength());
        return new TransferGeometry(angleDeg, scaleFactor);
    }

    private String computeFov(SelectionGeometry selection, ImagePlus imp) {
        double pixelWidth = imp.getCalibration().pixelWidth;
        double width = pixelWidth * Math.sqrt(
                (selection.xVals[0] - selection.xVals[3]) * (selection.xVals[0] - selection.xVals[3])
                        + (selection.yVals[0] - selection.yVals[3]) * (selection.yVals[0] - selection.yVals[3]));
        double height = pixelWidth * Math.sqrt(
                (selection.xVals[0] - selection.xVals[1]) * (selection.xVals[0] - selection.xVals[1])
                        + (selection.yVals[0] - selection.yVals[1]) * (selection.yVals[0] - selection.yVals[1]));
        return "(width:" + IJ.d2s(width, 2) + " , height:" + IJ.d2s(height, 2) + ")";
    }

    // Package-private: reused by sibling providers in this package (e.g. the
    // OMERO provider) so they share the same viewfinder behavior.
    String getActiveChannels(ImagePlus imp) {
        if (!imp.isComposite()) {
            return "";
        }
        try {
            Method getActiveChannels = imp.getClass().getMethod("getActiveChannels");
            Object activeObj = getActiveChannels.invoke(imp);
            if (!(activeObj instanceof boolean[])) {
                return "";
            }
            boolean[] active = (boolean[]) activeObj;
            int n = active.length;
            char[] chars = new char[n];
            int nChannels = imp.getNChannels();
            for (int i = 0; i < n; i++) {
                chars[i] = (i < nChannels && active[i]) ? '1' : '0';
            }
            return new String(chars);
        } catch (Throwable ignored) {
            return "";
        }
    }

    // Package-private: reused by sibling providers in this package.
    void captureCompositeDisplayState(ImagePlus imp, DataSource metadata) {
        if (!(imp instanceof CompositeImage) || metadata == null) {
            return;
        }
        CompositeImage composite = (CompositeImage) imp;
        int count = Math.max(1, imp.getNChannels());
        String[] encodedLuts = new String[count];
        double[] mins = new double[count];
        double[] maxs = new double[count];
        for (int channel = 1; channel <= count; channel++) {
            LUT lut = composite.getChannelLut(channel);
            if (lut != null) {
                encodedLuts[channel - 1] = Base64.getEncoder().encodeToString(lut.getBytes());
                mins[channel - 1] = lut.min;
                maxs[channel - 1] = lut.max;
            } else {
                mins[channel - 1] = Double.NaN;
                maxs[channel - 1] = Double.NaN;
            }
        }
        metadata.setCompositeDisplayState(composite.getMode(), encodedLuts, mins, maxs);
    }

    private void assignFilePath(DataSource dataSource, String path) {
        if (dataSource == null || path == null || path.trim().isEmpty()) {
            return;
        }
        String trimmed = path.trim();
        int unix = trimmed.lastIndexOf('/');
        int windows = trimmed.lastIndexOf('\\');
        int split = Math.max(unix, windows);
        if (split < 0) {
            dataSource.setFileDirectory("");
            dataSource.setFileName(trimmed);
            return;
        }
        dataSource.setFileDirectory(trimmed.substring(0, split + 1));
        dataSource.setFileName(trimmed.substring(split + 1));
    }

    private String firstNonEmpty(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return null;
    }

    // Package-private: reused by sibling providers in this package.
    SelectionGeometry waitForViewfinderSelection(ImagePlus imp, ImageProcessor processor, int targetWidthPx,
            int targetHeightPx, String initialSourceRectCoords, boolean headless) {
        if (headless) {
            ViewFinder viewFinder = new ViewFinder(targetWidthPx, targetHeightPx, true);
            viewFinder.init(imp);
            double[][] restoredCoords = parseSourceRectCoords(initialSourceRectCoords, processor);
            if (restoredCoords != null) {
                restoredCoords = fitViewFinderCoordsToAspect(restoredCoords, targetWidthPx, targetHeightPx);
                viewFinder.setCoords(restoredCoords[0], restoredCoords[1]);
            }
            return geometryFromViewFinder(viewFinder, processor);
        }

        if (imp.getWindow() == null) {
            imp.show();
        }

        ViewFinder viewFinder = new ViewFinder(targetWidthPx, targetHeightPx);
        viewFinder.init(imp);
        double[][] restoredCoords = parseSourceRectCoords(initialSourceRectCoords, processor);
        if (restoredCoords != null) {
            viewFinder.setCoords(restoredCoords[0], restoredCoords[1]);
        }
        viewFinder.drawRect(imp);
        IJ.showStatus("Adjust the FigureJ viewfinder, then double-click inside it to confirm.");

        ImageCanvas canvas = imp.getCanvas();
        if (canvas == null) {
            return geometryFromBounds(resolveSourceBounds(imp, processor));
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<SelectionGeometry> selectedGeometry = new AtomicReference<>();
        // Set when the image window is closed before confirmation: the wait
        // must end as a cancellation, otherwise the render thread (and its
        // OMERO gateway session, if any) would block indefinitely.
        java.util.concurrent.atomic.AtomicBoolean windowClosedByUser =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final long[] lastPressMillis = { 0L };
        final Point[] lastPressPoint = { null };
        final long acceptClicksAfterMillis = System.currentTimeMillis() + VIEWFINDER_CLICK_ARM_DELAY_MS;
        int previousTool = activateViewFinderDummyTool();

        MouseAdapter viewFinderMouseBridge = new MouseAdapter() {
            private boolean clicksArmed() {
                return System.currentTimeMillis() >= acceptClicksAfterMillis;
            }

            @Override
            public void mousePressed(MouseEvent e) {
                e.consume();
                if (!clicksArmed()) {
                    return;
                }
                viewFinder.mousePressed(imp, e);
                confirmSelectionOnDoublePress(e, canvas, viewFinder, processor, selectedGeometry, latch,
                        lastPressMillis, lastPressPoint);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                e.consume();
                if (!clicksArmed()) {
                    return;
                }
                viewFinder.mouseReleased(imp, e);
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                e.consume();
                if (!clicksArmed()) {
                    return;
                }
                viewFinder.mouseDragged(imp, e);
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                e.consume();
                viewFinder.mouseMoved(imp, e);
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                e.consume();
            }
        };

        canvas.addMouseListener(viewFinderMouseBridge);
        canvas.addMouseMotionListener(viewFinderMouseBridge);
        // Cancel the wait when the image window is closed: otherwise the
        // render thread would block indefinitely with its gateway session
        // (and, for remote providers, the server login) still open.
        Thread windowWatchdog = new Thread(() -> {
            try {
                while (latch.getCount() > 0 && !windowClosedByUser.get()) {
                    Thread.sleep(200L);
                    if (imp.getWindow() == null) {
                        windowClosedByUser.set(true);
                        latch.countDown();
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }, "Fig_Space viewfinder window watchdog");
        windowWatchdog.setDaemon(true);
        windowWatchdog.start();
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            canvas.removeMouseListener(viewFinderMouseBridge);
            canvas.removeMouseMotionListener(viewFinderMouseBridge);
            restoreTool(previousTool);
            windowWatchdog.interrupt();
        }

        if (windowClosedByUser.get()) {
            IJ.showStatus("Viewfinder canceled (image window closed).");
            return null;
        }

        return selectedGeometry.get();
    }

    private double[][] fitViewFinderCoordsToAspect(double[][] coords, int targetWidthPx, int targetHeightPx) {
        if (coords == null || coords.length < 2 || coords[0] == null || coords[1] == null
                || coords[0].length < 4 || coords[1].length < 4
                || targetWidthPx <= 0 || targetHeightPx <= 0) {
            return coords;
        }

        double centerX = 0.0;
        double centerY = 0.0;
        for (int i = 0; i < 4; i++) {
            centerX += coords[0][i];
            centerY += coords[1][i];
        }
        centerX /= 4.0;
        centerY /= 4.0;

        // Average opposite edges so slightly non-parallelogram legacy selections
        // still produce a stable orientation and center.
        double horizontalX = ((coords[0][3] - coords[0][0]) + (coords[0][2] - coords[0][1])) / 2.0;
        double horizontalY = ((coords[1][3] - coords[1][0]) + (coords[1][2] - coords[1][1])) / 2.0;
        double verticalX = ((coords[0][1] - coords[0][0]) + (coords[0][2] - coords[0][3])) / 2.0;
        double verticalY = ((coords[1][1] - coords[1][0]) + (coords[1][2] - coords[1][3])) / 2.0;

        double horizontalLength = Math.hypot(horizontalX, horizontalY);
        double verticalLength = Math.hypot(verticalX, verticalY);
        if (horizontalLength <= 1e-9 || verticalLength <= 1e-9) {
            return coords;
        }

        double targetAspect = targetWidthPx / (double) targetHeightPx;
        double currentAspect = horizontalLength / verticalLength;
        if (currentAspect > targetAspect) {
            double scale = targetAspect / currentAspect;
            horizontalX *= scale;
            horizontalY *= scale;
        } else {
            double scale = currentAspect / targetAspect;
            verticalX *= scale;
            verticalY *= scale;
        }

        double[] x = new double[4];
        double[] y = new double[4];
        x[0] = centerX - horizontalX / 2.0 - verticalX / 2.0;
        y[0] = centerY - horizontalY / 2.0 - verticalY / 2.0;
        x[1] = centerX - horizontalX / 2.0 + verticalX / 2.0;
        y[1] = centerY - horizontalY / 2.0 + verticalY / 2.0;
        x[2] = centerX + horizontalX / 2.0 + verticalX / 2.0;
        y[2] = centerY + horizontalY / 2.0 + verticalY / 2.0;
        x[3] = centerX + horizontalX / 2.0 - verticalX / 2.0;
        y[3] = centerY + horizontalY / 2.0 - verticalY / 2.0;
        return new double[][] { x, y };
    }

    private void confirmSelectionOnDoublePress(
            MouseEvent e,
            ImageCanvas canvas,
            ViewFinder viewFinder,
            ImageProcessor processor,
            AtomicReference<SelectionGeometry> selectedGeometry,
            CountDownLatch latch,
            long[] lastPressMillis,
            Point[] lastPressPoint) {
        if (latch.getCount() == 0) {
            return;
        }

        long now = System.currentTimeMillis();
        Point current = new Point(e.getX(), e.getY());
        boolean closeInTime = (now - lastPressMillis[0]) <= 450;
        boolean closeInSpace = lastPressPoint[0] != null && lastPressPoint[0].distance(current) <= 8.0;

        lastPressMillis[0] = now;
        lastPressPoint[0] = current;

        if (!closeInTime || !closeInSpace) {
            return;
        }

        int offscreenX = canvas.offScreenX(e.getX());
        int offscreenY = canvas.offScreenY(e.getY());
        if (!isInsideViewFinder(viewFinder, offscreenX, offscreenY)) {
            IJ.showStatus("Double-click inside the selected viewfinder area to confirm.");
            System.err.println("Fig_Space ViewFinder confirm rejected: second press outside ROI at "
                    + offscreenX + "," + offscreenY);
            return;
        }

        selectedGeometry.set(geometryFromViewFinder(viewFinder, processor));
        latch.countDown();
    }

    private boolean isInsideViewFinder(ViewFinder viewFinder, int x, int y) {
        double[] xv = viewFinder.getXVals();
        double[] yv = viewFinder.getYVals();
        if (xv == null || yv == null || xv.length < 4 || yv.length < 4) {
            return false;
        }

        Polygon polygon = new Polygon();
        for (int i = 0; i < 4; i++) {
            polygon.addPoint((int) Math.round(xv[i]), (int) Math.round(yv[i]));
        }
        return polygon.contains(x, y);
    }

    private SelectionGeometry geometryFromViewFinder(ViewFinder viewFinder, ImageProcessor processor) {
        double[] xv = viewFinder.getXVals();
        double[] yv = viewFinder.getYVals();
        if (xv == null || yv == null || xv.length < 4 || yv.length < 4) {
            return geometryFromBounds(new Rectangle(0, 0, processor.getWidth(), processor.getHeight()));
        }

        double minX = xv[0];
        double maxX = xv[0];
        double minY = yv[0];
        double maxY = yv[0];
        for (int i = 1; i < 4; i++) {
            minX = Math.min(minX, xv[i]);
            maxX = Math.max(maxX, xv[i]);
            minY = Math.min(minY, yv[i]);
            maxY = Math.max(maxY, yv[i]);
        }

        int x = clamp((int) Math.floor(minX), 0, Math.max(0, processor.getWidth() - 1));
        int y = clamp((int) Math.floor(minY), 0, Math.max(0, processor.getHeight() - 1));
        int x2 = clamp((int) Math.ceil(maxX), x + 1, processor.getWidth());
        int y2 = clamp((int) Math.ceil(maxY), y + 1, processor.getHeight());

        int w = Math.max(1, x2 - x);
        int h = Math.max(1, y2 - y);
        Rectangle bounds = new Rectangle(x, y, w, h);

        double[] clampedX = new double[4];
        double[] clampedY = new double[4];
        for (int i = 0; i < 4; i++) {
            clampedX[i] = clamp((int) Math.round(xv[i]), 0, Math.max(0, processor.getWidth() - 1));
            clampedY[i] = clamp((int) Math.round(yv[i]), 0, Math.max(0, processor.getHeight() - 1));
        }
        return new SelectionGeometry(clampedX, clampedY, bounds);
    }

    private SelectionGeometry geometryFromBounds(Rectangle bounds) {
        if (bounds == null) {
            return null;
        }

        double x0 = bounds.x;
        double y0 = bounds.y;
        double x3 = bounds.x + bounds.width;
        double y1 = bounds.y + bounds.height;

        double[] xVals = { x0, x0, x3, x3 };
        double[] yVals = { y0, y1, y1, y0 };
        return new SelectionGeometry(xVals, yVals, bounds);
    }

    private BufferedImage transformUsingImageScience(
            ImagePlus openedImage,
            SelectionGeometry selection,
            int panelW,
            int panelH,
            int interpolation) {
        if (openedImage == null || selection == null || selection.xVals == null || selection.yVals == null) {
            return null;
        }

        try {
            double[] xVals = selection.xVals;
            double[] yVals = selection.yVals;
            float[] xRect = new float[xVals.length];
            float[] yRect = new float[xVals.length];
            for (int i = 0; i < xRect.length; i++) {
                xRect[i] = (float) xVals[i];
                yRect[i] = (float) yVals[i];
            }

            PolygonRoi boundingRect = new PolygonRoi(new FloatPolygon(xRect, yRect), PolygonRoi.POLYGON);
            double angle = Math.atan((yVals[3] - yVals[0]) / (xVals[3] - xVals[0])) * 180.0 / Math.PI
                    + ((xVals[3] < xVals[0]) ? 180.0 : 0.0);
            Line top = new Line(xVals[0], yVals[0], xVals[3], yVals[3]);
            double scaleFactor = panelW / Math.max(1e-9, top.getRawLength());

            // Transform the displayed RGB view, not the raw current-channel processor.
            // ImagePlus overlays (including the viewfinder) are canvas decorations and
            // therefore are not included in getImage().
            ImagePlus imp = new ImagePlus(openedImage.getTitle(), captureDisplayedImage(openedImage));
            imp.setRoi(boundingRect);
            ImageProcessor ip = imp.getProcessor().crop();
            imp.setProcessor(ip);
            imp.updateImage();
            if (Double.isNaN(imp.getCalibration().pixelDepth)) {
                imp.getCalibration().pixelDepth = 1.0;
            }

            Class<?> axesClass = Class.forName("imagescience.image.Axes");
            Class<?> transformClass = Class.forName("imagescience.transform.Transform");
            Class<?> affineClass = Class.forName("imagescience.transform.Affine");
            Class<?> imageClass = Class.forName("imagescience.image.Image");

            Object transform = transformClass.getDeclaredConstructor().newInstance();
            Field axesZ = axesClass.getField("Z");
            Field axesX = axesClass.getField("X");
            Field axesY = axesClass.getField("Y");

            Method rotateMethod = transformClass.getMethod("rotate", double.class, int.class);
            Method scaleMethod = transformClass.getMethod("scale", double.class, int.class);
            rotateMethod.invoke(transform, angle * -1.0, axesZ.getInt(null));
            scaleMethod.invoke(transform, scaleFactor, axesX.getInt(null));
            scaleMethod.invoke(transform, scaleFactor, axesY.getInt(null));

            Method wrapMethod = imageClass.getMethod("wrap", ImagePlus.class);
            Object imageScienceImage = wrapMethod.invoke(null, imp);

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

            int roiX = Math.max(0, (result.getWidth() - panelW) / 2);
            int roiY = Math.max(0, (result.getHeight() - panelH) / 2);
            int roiW = Math.min(panelW, result.getWidth());
            int roiH = Math.min(panelH, result.getHeight());
            result.setRoi(roiX, roiY, roiW, roiH);
            BufferedImage cropped = result.getProcessor().crop().convertToColorProcessor().getBufferedImage();
            return scaleToSize(cropped, panelW, panelH, interpolation);
        } catch (Throwable ex) {
            System.err.println("FigureJ ImageScience transform fallback: " + ex.getMessage());
            try {
                BufferedImage sourceImage = captureDisplayedImage(openedImage);
                return transformUsingViewFinderAffine(sourceImage, selection, panelW, panelH, interpolation);
            } catch (Throwable secondary) {
                System.err.println("FigureJ affine fallback failed: " + secondary.getMessage());
                return null;
            }
        }
    }

    // Package-private: reused by sibling providers in this package.
    BufferedImage captureDisplayedImage(ImagePlus imp) {
        imp.updateImage();
        Image displayed = imp.getImage();
        int width = Math.max(1, imp.getWidth());
        int height = Math.max(1, imp.getHeight());
        BufferedImage copy = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = copy.createGraphics();
        graphics.drawImage(displayed, 0, 0, null);
        graphics.dispose();
        return copy;
    }

    // Package-private: reused by sibling providers in this package.
    BufferedImage transformUsingViewFinderAffine(
            BufferedImage sourceImage,
            SelectionGeometry selection,
            int panelW,
            int panelH,
            int interpolation) {
        if (sourceImage == null || selection == null
                || selection.xVals == null || selection.yVals == null
                || selection.xVals.length < 4 || selection.yVals.length < 4
                || panelW <= 0 || panelH <= 0) {
            return null;
        }

        // Point order: 0=top-left, 1=bottom-left, 3=top-right.
        // Build dest->src from viewfinder edge vectors, then invert for drawImage.
        double x0 = selection.xVals[0];
        double y0 = selection.yVals[0];
        double x1 = selection.xVals[1];
        double y1 = selection.yVals[1];
        double x3 = selection.xVals[3];
        double y3 = selection.yVals[3];

        AffineTransform destToSrc = new AffineTransform(
                (x3 - x0) / (double) panelW,
                (y3 - y0) / (double) panelW,
                (x1 - x0) / (double) panelH,
                (y1 - y0) / (double) panelH,
                x0,
                y0);

        final AffineTransform srcToDest;
        try {
            srcToDest = destToSrc.createInverse();
        } catch (NoninvertibleTransformException ex) {
            System.err.println("FigureJ affine transform fallback: " + ex.getMessage());
            return null;
        }

        BufferedImage out = new BufferedImage(panelW, panelH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = out.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, renderingHintFor(interpolation));
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setClip(0, 0, panelW, panelH);
        g2.drawImage(sourceImage, srcToDest, null);
        g2.dispose();
        return out;
    }

    private Rectangle cropBoundsToAspectRatio(Rectangle source, int targetWidth, int targetHeight) {
        double targetRatio = (double) targetWidth / (double) targetHeight;
        double sourceRatio = (double) source.width / (double) source.height;

        int cropX = source.x;
        int cropY = source.y;
        int cropW = source.width;
        int cropH = source.height;

        if (sourceRatio > targetRatio) {
            cropW = Math.max(1, (int) Math.round(source.height * targetRatio));
            cropX = source.x + (source.width - cropW) / 2;
        } else if (sourceRatio < targetRatio) {
            cropH = Math.max(1, (int) Math.round(source.width / targetRatio));
            cropY = source.y + (source.height - cropH) / 2;
        }

        return new Rectangle(cropX, cropY, cropW, cropH);
    }

    private BufferedImage scaleToSize(BufferedImage source, int width, int height, int interpolation) {
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = out.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, renderingHintFor(interpolation));
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.drawImage(source, 0, 0, width, height, null);
        g2.dispose();
        return out;
    }

    private Object renderingHintFor(int interpolation) {
        return interpolation == getImageScienceInterpolationConstant("NEAREST", 0)
                ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
                : RenderingHints.VALUE_INTERPOLATION_BICUBIC;
    }

    private int getImageScienceQuinticBSplineInterpolation() {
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

    private int resolveInterpolationScheme(String interpolationLabel) {
        String normalized = interpolationLabel == null
            ? INTERP_NEAREST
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
        return getImageScienceQuinticBSplineInterpolation();
    }

    private int toPositiveInt(Object value, int fallback) {
        if (value instanceof Number) {
            return Math.max(1, (int) Math.round(((Number) value).doubleValue()));
        }
        return fallback;
    }

    private String toTrimmedString(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private Map<String, String> extractCustomProperties(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length <= 10 || !(panelProperties[10] instanceof Map)) {
            return Collections.emptyMap();
        }

        Map<?, ?> raw = (Map<?, ?>) panelProperties[10];
        Map<String, String> parsed = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            parsed.put(entry.getKey().toString(), entry.getValue().toString());
        }
        return parsed;
    }

    // Package-private: reused by sibling providers in this package.
    String formatSourceRectCoords(SelectionGeometry selection) {
        if (selection == null || selection.xVals == null || selection.yVals == null
                || selection.xVals.length < 4 || selection.yVals.length < 4) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(IJ.d2s(selection.xVals[i], 4));
            sb.append(',');
            sb.append(IJ.d2s(selection.yVals[i], 4));
        }
        return sb.toString();
    }

    // Package-private: reused by sibling providers in this package.
    double[][] parseSourceRectCoords(String raw, ImageProcessor processor) {
        if (raw == null || raw.trim().isEmpty() || processor == null) {
            return null;
        }

        String[] points = raw.trim().split(";");
        if (points.length != 4) {
            return null;
        }

        double[] xVals = new double[4];
        double[] yVals = new double[4];
        for (int i = 0; i < 4; i++) {
            String[] xy = points[i].trim().split(",");
            if (xy.length != 2) {
                return null;
            }
            try {
                double x = Double.parseDouble(xy[0].trim().replace(',', '.'));
                double y = Double.parseDouble(xy[1].trim().replace(',', '.'));
                xVals[i] = clamp((int) Math.round(x), 0, Math.max(0, processor.getWidth() - 1));
                yVals[i] = clamp((int) Math.round(y), 0, Math.max(0, processor.getHeight() - 1));
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return new double[][] { xVals, yVals };
    }

    private String normalizeDataSource(String dataSource, ImagePlus imp) {
        if (dataSource != null && !dataSource.isEmpty()) {
            return dataSource;
        }

        if (imp != null && imp.getOriginalFileInfo() != null && imp.getOriginalFileInfo().directory != null
                && imp.getOriginalFileInfo().fileName != null) {
            return imp.getOriginalFileInfo().directory + imp.getOriginalFileInfo().fileName;
        }

        return imp != null ? imp.getTitle() : "";
    }

    private void applyStoredPlaneSelection(ImagePlus imp, DataSource metadata) {
        if (imp == null || metadata == null) {
            return;
        }
        applyPlaneSelection(imp, metadata.getChannel(), metadata.getSlice(), metadata.getFrame());
        applyStoredDisplayRange(imp, metadata);
        applyStoredCompositeDisplayState(imp, metadata);
    }

    private void applyStoredCompositeDisplayState(ImagePlus imp, DataSource metadata) {
        if (!(imp instanceof CompositeImage)) {
            return;
        }
        CompositeImage composite = (CompositeImage) imp;
        int savedMode = metadata.getCompositeDisplayMode();
        String encodedChannels = metadata.getActChs();
        if (encodedChannels == null || encodedChannels.isEmpty()) {
            boolean[] activeChannels = metadata.getActiveChannels();
            if (activeChannels != null && activeChannels.length > 0) {
                StringBuilder channelMask = new StringBuilder(activeChannels.length);
                for (boolean active : activeChannels) {
                    channelMask.append(active ? '1' : '0');
                }
                encodedChannels = channelMask.toString();
            }
        }
        String[] encodedLuts = metadata.getChannelLuts();
        double[] mins = metadata.getChannelDisplayMins();
        double[] maxs = metadata.getChannelDisplayMaxs();
        if (encodedLuts != null) {
            int count = Math.min(encodedLuts.length, imp.getNChannels());
            for (int channel = 1; channel <= count; channel++) {
                String encoded = encodedLuts[channel - 1];
                if (encoded == null || encoded.isEmpty()) {
                    continue;
                }
                try {
                    byte[] bytes = Base64.getDecoder().decode(encoded);
                    if (bytes.length < 768) {
                        continue;
                    }
                    byte[] reds = Arrays.copyOfRange(bytes, 0, 256);
                    byte[] greens = Arrays.copyOfRange(bytes, 256, 512);
                    byte[] blues = Arrays.copyOfRange(bytes, 512, 768);
                    LUT lut = new LUT(reds, greens, blues);
                    if (mins != null && maxs != null && channel <= mins.length && channel <= maxs.length
                            && Double.isFinite(mins[channel - 1]) && Double.isFinite(maxs[channel - 1])) {
                        lut.min = mins[channel - 1];
                        lut.max = maxs[channel - 1];
                    }
                    composite.setChannelLut(lut, channel);
                } catch (IllegalArgumentException ignored) {
                    // Ignore malformed saved LUT data and retain the Bio-Formats LUT.
                }
            }
        }
        // Restore mode after LUTs, then apply the channel mask: switching to
        // composite mode resets the active channels.
        if (savedMode == CompositeImage.COMPOSITE || savedMode == CompositeImage.COLOR
                || savedMode == CompositeImage.GRAYSCALE) {
            composite.setMode(savedMode);
        }
        // A windowless composite does not update its current processor in setChannelLut.
        // Apply the restored channel range there before rendering the composite.
        LUT currentLut = composite.getChannelLut(composite.getChannel());
        composite.setDisplayRange(currentLut.min, currentLut.max);
        if (savedMode == CompositeImage.COMPOSITE && encodedChannels != null && !encodedChannels.isEmpty()) {
            imp.setActiveChannels(encodedChannels.indexOf('1') < 0 ? "11111111" : encodedChannels);
        }
        // ImageJ's updateAllChannelsAndDraw copies the current range to every channel.
        composite.updateAndDraw();
    }

    private void applyStoredDisplayRange(ImagePlus imp, DataSource metadata) {
        double lower = metadata.getLowerDisplayRange();
        double upper = metadata.getUpperDisplayRange();
        if (!Double.isFinite(lower) || !Double.isFinite(upper) || upper < lower
                || (lower == -1.0 && upper == -1.0)) {
            return;
        }

        try {
            imp.setDisplayRange(lower, upper);
            imp.updateAndDraw();
        } catch (Throwable ignored) {
            // Keep the opened image state when the display range cannot be applied.
        }
    }

    private void applyPlaneSelection(ImagePlus imp, int channel, int slice, int frame) {
        if (imp == null) {
            return;
        }

        int safeChannel = Math.max(1, channel);
        int safeSlice = Math.max(1, slice);
        int safeFrame = Math.max(1, frame);

        try {
            if (imp.isHyperStack() || imp.isComposite() || imp.getNDimensions() > 3) {
                int c = Math.min(safeChannel, Math.max(1, imp.getNChannels()));
                int z = Math.min(safeSlice, Math.max(1, imp.getNSlices()));
                int t = Math.min(safeFrame, Math.max(1, imp.getNFrames()));
                imp.setPosition(c, z, t);
            } else {
                int stackSize = Math.max(1, imp.getStackSize());
                imp.setSlice(Math.min(safeSlice, stackSize));
            }
        } catch (Throwable ignored) {
            try {
                int stackSize = Math.max(1, imp.getStackSize());
                imp.setSlice(Math.min(safeSlice, stackSize));
            } catch (Throwable ignoredAgain) {
                // Ignore position-application failures and keep current plane.
            }
        }
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int activateViewFinderDummyTool() {
        int previousTool = Toolbar.getToolId();
        selectViewFinderDummyTool();
        return previousTool;
    }

    private void restoreTool(int previousTool) {
        try {
            if (previousTool >= 0) {
                Toolbar toolbar = Toolbar.getInstance();
                if (toolbar != null) {
                    toolbar.setTool(previousTool);
                }
            }
        } catch (Throwable ex) {
            System.err.println("Fig_Space provider: could not restore previous toolbar tool: " + ex.getMessage());
        }
    }

    private static final class ViewFinderDummyTool extends PlugInTool {

        private static final String TOOL_NAME = "Fig_Space Viewfinder";

        @Override
        public String getToolName() {
            return TOOL_NAME;
        }

        @Override
        public String getToolIcon() {
            return "CfffF00ff Cf00F50a9 C00fF0a56 Cff0Fbd33 C000 L404f L0444 L09f9 La9af Lacfc Lf0ff";
        }
    }

    // Package-private: reused by sibling providers in this package.
    static final class SelectionGeometry {
        final double[] xVals;
        final double[] yVals;
        final Rectangle bounds;

        SelectionGeometry(double[] xVals, double[] yVals, Rectangle bounds) {
            this.xVals = xVals;
            this.yVals = yVals;
            this.bounds = bounds;
        }
    }

    private static final class TransferGeometry {
        private final double angleDeg;
        private final double scaleFactor;

        private TransferGeometry(double angleDeg, double scaleFactor) {
            this.angleDeg = angleDeg;
            this.scaleFactor = scaleFactor;
        }
    }
}
