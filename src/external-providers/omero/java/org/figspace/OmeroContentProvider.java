package org.figspace;

import ij.CompositeImage;
import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.RotatedRectRoi;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.FloatProcessor;
import ij.process.FloatPolygon;
import ij.process.ImageProcessor;
import ij.process.LUT;
import ij.process.ShortProcessor;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import omero.api.RenderingEnginePrx;
import omero.gateway.Gateway;
import omero.gateway.LoginCredentials;
import omero.gateway.SecurityContext;
import omero.gateway.exception.DSOutOfServiceException;
import omero.gateway.facility.BrowseFacility;
import omero.gateway.facility.RawDataFacility;
import omero.gateway.model.ExperimenterData;
import omero.gateway.model.ImageData;
import omero.gateway.model.PixelsData;
import omero.gateway.rnd.Plane2D;
import omero.log.SimpleLogger;

/**
 * FigSpace panel content provider backed by an OMERO server.
 *
 * The provider renders OMERO images client-side from raw planes so that the
 * panel display state (active channels, per-channel LUTs and display windows)
 * lives in the returned {@link DataSource}. That makes OMERO panels
 * participating citizens of FigSpace: they report a channel count, support
 * split channels, and copy/paste of LUTs and display settings.
 *
 * <p>Initial LUT colors and display windows come from the image's saved
 * rendering settings on the server (read through the rendering engine). Two
 * render modes exist: "Channels (rendering settings)" composites all active
 * channels with their LUTs, "Single plane (grayscale)" renders one channel
 * without LUTs.
 *
 * <p>An interactive render (Render button or double-click) downloads the
 * plane stack into Fiji as a composite image, overlays a rotatable viewfinder
 * rectangle, and lets the user adjust display settings with the normal ImageJ
 * tools. Double-clicking inside the viewfinder confirms the crop and captures
 * the adjusted display state. Headless re-renders (split channels, pasted
 * settings, linked panels) reproduce the stored state and crop from the
 * stored source rectangle.
 *
 * <p>Passwords are never stored with the panel or the figure file; they are
 * asked through a dialog and kept in a session-only in-memory cache.
 */
public class OmeroContentProvider implements FigureContentProvider {

    private static final String KEY_SERVER = "server";
    private static final String KEY_PORT = "port";
    private static final String KEY_USERNAME = "username";
    private static final String KEY_IMAGE_ID = "imageId";
    private static final String KEY_MODE = "mode";
    private static final String KEY_Z = "zSlice";
    private static final String KEY_T = "tFrame";
    private static final String KEY_C = "channel";

    private static final String MODE_CHANNELS = "Channels (rendering settings)";
    private static final String MODE_SINGLE = "Single plane (grayscale)";

    private static final int DEFAULT_PORT = 4064;
    private static final int DEFAULT_MAX_THUMBNAIL = 2048;

    // Prototyping defaults (EPFL OMERO server).
    private static final String DEFAULT_SERVER = "omero-server.epfl.ch";
    private static final String DEFAULT_USERNAME = "guiet";
    private static final String DEFAULT_IMAGE_ID = "199153";

    /**
     * OMERO passwords are never stored in the panel properties (which are
     * persisted inside the figure file) or on disk. They are kept in this
     * session-only in-memory cache, keyed by server, port, and user name, and
     * are asked again through the login dialog after Fiji restarts or when the
     * cached credentials stop working.
     */
    private static final ConcurrentHashMap<String, char[]> SESSION_PASSWORDS = new ConcurrentHashMap<>();

    /** Default channel colors (r, g, b) when the server state is unavailable. */
    private static final int[][] DEFAULT_CHANNEL_COLORS = {
            {255, 0, 0}, {0, 255, 0}, {0, 0, 255}, {255, 255, 255},
            {0, 255, 255}, {255, 0, 255}, {255, 255, 0} };

    private static final long VIEWFINDER_ARM_DELAY_MS = 400L;
    private static final long VIEWFINDER_DOUBLE_PRESS_MS = 400L;

    @Override
    public String getTypeName() {
        return "OMERO";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(KEY_SERVER, "OMERO server", ProviderProperty.Type.TEXT, DEFAULT_SERVER),
                new ProviderProperty(KEY_PORT, "Port", ProviderProperty.Type.TEXT, Integer.toString(DEFAULT_PORT)),
                new ProviderProperty(KEY_USERNAME, "User name", ProviderProperty.Type.TEXT, DEFAULT_USERNAME),
                new ProviderProperty(KEY_IMAGE_ID, "Image ID", ProviderProperty.Type.TEXT, DEFAULT_IMAGE_ID),
                new ProviderProperty(KEY_MODE, "Mode", ProviderProperty.Type.SELECT, MODE_CHANNELS,
                        Arrays.asList(MODE_CHANNELS, MODE_SINGLE)),
                new ProviderProperty(KEY_Z, "Z slice", ProviderProperty.Type.TEXT, ""),
                new ProviderProperty(KEY_T, "T frame", ProviderProperty.Type.TEXT, ""),
                new ProviderProperty(KEY_C, "Channel (single plane mode)", ProviderProperty.Type.TEXT, ""));
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length < 7) {
            return new Object[] { null };
        }
        int targetWidthPx = toPositiveInt(panelProperties[5], 1);
        int targetHeightPx = toPositiveInt(panelProperties[6], 1);
        boolean headless = panelProperties.length > 12 && Boolean.TRUE.equals(panelProperties[12]);
        String sourceRect = panelProperties.length > 9 && panelProperties[9] instanceof String
                ? trim((String) panelProperties[9])
                : "";
        Map<String, String> props = extractCustomProperties(panelProperties);
        DataSource input = panelProperties.length > 11 && panelProperties[11] instanceof DataSource
                ? (DataSource) panelProperties[11]
                : null;

        String server = defaultIfBlank(trim(props.get(KEY_SERVER)), DEFAULT_SERVER);
        int port = parseInt(props.get(KEY_PORT), DEFAULT_PORT);
        String username = defaultIfBlank(trim(props.get(KEY_USERNAME)), DEFAULT_USERNAME);
        String imageIdText = defaultIfBlank(trim(props.get(KEY_IMAGE_ID)), DEFAULT_IMAGE_ID);
        boolean channelsMode = !MODE_SINGLE.equals(trim(props.get(KEY_MODE)));

        String password = cachedPassword(server, port, username);
        boolean passwordFromCache = password != null;

        if (password == null || isBlank(server) || isBlank(username) || isBlank(imageIdText)) {
            String[] answers = promptForConnection(server, port, username, imageIdText);
            if (answers == null) {
                log("OMERO provider: render canceled, connection details are incomplete.");
                return new Object[] { null };
            }
            server = answers[0];
            port = parseInt(answers[1], DEFAULT_PORT);
            username = answers[2];
            password = answers[3];
            imageIdText = answers[4];
            passwordFromCache = false;
        }

        long imageId = parseLong(imageIdText, -1L);
        if (imageId < 0 || isBlank(server) || isBlank(username)) {
            log("OMERO provider: a valid server, user name, and image ID are required.");
            return new Object[] { null };
        }

        Gateway gateway = new Gateway(new SimpleLogger());
        try {
            // Passing the connection details as command-line style arguments
            // makes the gateway build its Ice client from them, which sets the
            // omero.host/omero.port client properties. Without them the
            // gateway connects but cannot resolve its own server host later,
            // and every facility call fails with "Not logged in.".
            LoginCredentials credentials = new LoginCredentials(new String[] {
                    "--omero.host=" + server,
                    "--omero.port=" + port,
                    "--omero.user=" + username,
                    "--omero.password=" + password });
            credentials.getUser().setUsername(username);
            credentials.getUser().setPassword(password);
            credentials.getServer().setHost(server);
            credentials.getServer().setPort(port);
            credentials.setApplicationName("FigSpace");

            ExperimenterData user = gateway.connect(credentials);
            cachePassword(server, port, username, password);
            SecurityContext context = new SecurityContext(user.getGroupId());

            BrowseFacility browse = gateway.getFacility(BrowseFacility.class);
            ImageData image = browse.getImage(context, imageId);
            if (image == null) {
                log("OMERO provider: image " + imageId + " not found (or not accessible).");
                return new Object[] { null };
            }
            PixelsData pixels = image.getDefaultPixels();
            if (pixels == null) {
                log("OMERO provider: image " + imageId + " has no pixels.");
                return new Object[] { null };
            }

            ChannelState state = readChannelState(gateway, context, pixels);
            applyInputState(state, input);
            int z = resolvePlaneIndex(props.get(KEY_Z), state.defaultZ, pixels.getSizeZ());
            int t = resolvePlaneIndex(props.get(KEY_T), state.defaultT, pixels.getSizeT());
            int channel = resolveChannel(props.get(KEY_C), input, pixels.getSizeC());

            RenderOutcome outcome;
            if (headless) {
                outcome = headlessRender(gateway, context, pixels, state, z, t, channel, sourceRect,
                        targetWidthPx, targetHeightPx, channelsMode);
            } else {
                outcome = interactiveRender(gateway, context, pixels, state, z, t, channel,
                        targetWidthPx, targetHeightPx, channelsMode);
            }
            if (outcome == null || outcome.image == null) {
                return new Object[] { null };
            }

            DataSource metadata = buildMetadata(pixels, state, input, z, t, channel, channelsMode, outcome);
            String datasource = "datasource:omero://" + server + ":" + port + "/image=" + imageId;

            Map<String, String> appliedSettings = new LinkedHashMap<>();
            appliedSettings.put(KEY_SERVER, server);
            appliedSettings.put(KEY_PORT, Integer.toString(port));
            appliedSettings.put(KEY_USERNAME, username);
            appliedSettings.put(KEY_IMAGE_ID, Long.toString(imageId));

            List<Object> output = new java.util.ArrayList<>();
            output.add(outcome.image);
            output.add(metadata);
            output.add(datasource);
            if (outcome.sourceRect != null && !outcome.sourceRect.isEmpty()) {
                output.add("sourcerect:" + outcome.sourceRect);
            }
            output.add(appliedSettings);
            return output.toArray();
        } catch (DSOutOfServiceException ex) {
            // Connection or session problems: drop a cached password so the
            // next render asks again instead of failing forever.
            if (passwordFromCache) {
                forgetPassword(server, port, username);
            }
            log("OMERO provider: connection failed: " + ex.getMessage());
            return new Object[] { null };
        } catch (Throwable ex) {
            log("OMERO provider: render failed: " + ex.getMessage());
            ex.printStackTrace();
            return new Object[] { null };
        } finally {
            try {
                gateway.disconnect();
            } catch (Throwable ignored) {
                // Never propagate disconnect issues into the render flow.
            }
        }
    }

    /** Per-channel display state read from the server and/or the panel. */
    private static final class ChannelState {
        private final int channelCount;
        private final boolean[] active;
        private final int[][] colors;
        private final double[] windowStart;
        private final double[] windowEnd;
        private final byte[][][] lutTables;
        private int defaultZ;
        private int defaultT;

        private ChannelState(int channelCount) {
            this.channelCount = channelCount;
            this.active = new boolean[channelCount];
            Arrays.fill(this.active, true);
            this.colors = new int[channelCount][];
            for (int c = 0; c < channelCount; c++) {
                this.colors[c] = DEFAULT_CHANNEL_COLORS[c % DEFAULT_CHANNEL_COLORS.length].clone();
            }
            this.windowStart = new double[channelCount];
            this.windowEnd = new double[channelCount];
            Arrays.fill(this.windowStart, Double.NaN);
            Arrays.fill(this.windowEnd, Double.NaN);
            this.lutTables = new byte[channelCount][][];
        }
    }

    /** Render result: image plus the optional source rectangle. */
    private static final class RenderOutcome {
        private final BufferedImage image;
        private final String sourceRect;

        private RenderOutcome(BufferedImage image, String sourceRect) {
            this.image = image;
            this.sourceRect = sourceRect;
        }
    }

    /**
     * Reads the image's saved rendering settings (active channels, LUT colors,
     * display windows, default plane) through the server rendering engine.
     * Missing values fall back to provider defaults.
     */
    private ChannelState readChannelState(Gateway gateway, SecurityContext context, PixelsData pixels) {
        ChannelState state = new ChannelState(pixels.getSizeC());
        RenderingEnginePrx engine = null;
        try {
            engine = gateway.getRenderingService(context, pixels.getId());
            for (int c = 0; c < state.channelCount; c++) {
                state.active[c] = engine.isActive(c);
                int[] rgba = engine.getRGBA(c);
                if (rgba != null && rgba.length >= 3) {
                    state.colors[c] = new int[] { rgba[0] & 0xFF, rgba[1] & 0xFF, rgba[2] & 0xFF };
                }
                state.windowStart[c] = engine.getChannelWindowStart(c);
                state.windowEnd[c] = engine.getChannelWindowEnd(c);
            }
            state.defaultZ = engine.getDefaultZ();
            state.defaultT = engine.getDefaultT();
        } catch (Throwable ex) {
            log("OMERO provider: could not read rendering settings ("
                    + ex.getMessage() + "); using defaults.");
        } finally {
            if (engine != null) {
                try {
                    gateway.shutdownRenderingEngine(context, pixels.getId());
                } catch (Throwable ignored) {
                    // The gateway disconnect releases the session anyway.
                }
            }
        }
        return state;
    }

    /**
     * Overrides the server state with the display state stored on the panel
     * (active channels from split, pasted LUT tables and display windows).
     */
    private void applyInputState(ChannelState state, DataSource input) {
        if (input == null) {
            return;
        }
        String mask = input.getActChs();
        if (mask != null && mask.length() == state.channelCount) {
            for (int c = 0; c < state.channelCount; c++) {
                state.active[c] = mask.charAt(c) == '1';
            }
        } else {
            boolean[] active = input.getActiveChannels();
            if (active != null && active.length == state.channelCount) {
                System.arraycopy(active, 0, state.active, 0, state.channelCount);
            }
        }
        double[] mins = input.getChannelDisplayMins();
        double[] maxs = input.getChannelDisplayMaxs();
        if (mins != null && maxs != null && mins.length == state.channelCount) {
            for (int c = 0; c < state.channelCount; c++) {
                if (Double.isFinite(mins[c]) && Double.isFinite(maxs[c]) && maxs[c] > mins[c]) {
                    state.windowStart[c] = mins[c];
                    state.windowEnd[c] = maxs[c];
                }
            }
        }
        String[] luts = input.getChannelLuts();
        if (luts != null && luts.length == state.channelCount) {
            for (int c = 0; c < state.channelCount; c++) {
                byte[][] table = decodeLutTable(luts[c]);
                if (table != null) {
                    state.lutTables[c] = table;
                }
            }
        }
    }

    private int resolvePlaneIndex(String raw, int fallback, int size) {
        int value = parseInt(raw, fallback);
        return clamp(value, 0, Math.max(0, size - 1));
    }

    private int resolveChannel(String raw, DataSource input, int sizeC) {
        String mask = input == null ? null : input.getActChs();
        if (mask != null && mask.length() == sizeC) {
            for (int c = 0; c < sizeC; c++) {
                if (mask.charAt(c) == '1') {
                    return c;
                }
            }
        }
        boolean[] active = input == null ? null : input.getActiveChannels();
        if (active != null && active.length == sizeC) {
            for (int c = 0; c < sizeC; c++) {
                if (active[c]) {
                    return c;
                }
            }
        }
        int value = parseInt(raw, 0);
        return clamp(value, 0, Math.max(0, sizeC - 1));
    }

    private int firstActiveChannel(ChannelState state) {
        for (int c = 0; c < state.channelCount; c++) {
            if (state.active[c]) {
                return c;
            }
        }
        return 0;
    }

    /** Renders the stored state; applies the stored source rectangle when present. */
    private RenderOutcome headlessRender(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, int z, int t, int channel, String sourceRect,
            int targetWidthPx, int targetHeightPx, boolean channelsMode) {
        BufferedImage full = channelsMode
                ? renderChannels(gateway, context, pixels, state, z, t)
                : renderSinglePlane(gateway, context, pixels, state, z, t, channel);
        if (full == null) {
            return null;
        }
        double[][] quad = parseQuad(sourceRect);
        if (quad != null) {
            BufferedImage cropped = cropRotatedRect(full, quad, targetWidthPx, targetHeightPx);
            if (cropped != null) {
                return new RenderOutcome(cropped, formatQuad(quad));
            }
        }
        return new RenderOutcome(scaleToFill(full, targetWidthPx, targetHeightPx), "");
    }

    /**
     * Composites the active channels from raw planes, normalizing each channel
     * with its display window and coloring it with its LUT table.
     */
    private BufferedImage renderChannels(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, int z, int t) {
        try {
            RawDataFacility raw = gateway.getFacility(RawDataFacility.class);
            int width = Math.max(1, pixels.getSizeX());
            int height = Math.max(1, pixels.getSizeY());
            int[] reds = new int[width * height];
            int[] greens = new int[width * height];
            int[] blues = new int[width * height];
            boolean anyActive = false;
            for (int c = 0; c < state.channelCount; c++) {
                if (!state.active[c]) {
                    continue;
                }
                Plane2D plane = raw.getPlane(context, pixels, z, t, c);
                if (plane == null) {
                    continue;
                }
                anyActive = true;
                double[][] values = plane.getPixelValues();
                double lo = state.windowStart[c];
                double hi = state.windowEnd[c];
                if (!Double.isFinite(lo) || !Double.isFinite(hi) || hi <= lo) {
                    double[] bounds = dataBounds(values);
                    lo = bounds[0];
                    hi = bounds[1];
                }
                byte[][] table = state.lutTables[c] != null
                        ? state.lutTables[c]
                        : rampFromColor(state.colors[c]);
                double scale = 255.0 / Math.max(1e-12, hi - lo);
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int index = y * width + x;
                        int value = clampToInt((values[x][y] - lo) * scale, 0, 255);
                        reds[index] = Math.min(255, reds[index] + (table[0][value] & 0xFF));
                        greens[index] = Math.min(255, greens[index] + (table[1][value] & 0xFF));
                        blues[index] = Math.min(255, blues[index] + (table[2][value] & 0xFF));
                    }
                }
            }
            if (!anyActive) {
                log("OMERO provider: no active channels; rendering channel 1.");
                state.active[0] = true;
                return renderChannels(gateway, context, pixels, state, z, t);
            }
            int[] packed = new int[width * height];
            for (int i = 0; i < packed.length; i++) {
                packed[i] = 0xFF000000 | (reds[i] << 16) | (greens[i] << 8) | blues[i];
            }
            return new ColorProcessor(width, height, packed).getBufferedImage();
        } catch (Throwable ex) {
            log("OMERO provider: channel render failed: " + ex.getMessage());
            return null;
        }
    }

    /** Renders one channel in grayscale (single plane mode), honoring stored state. */
    private BufferedImage renderSinglePlane(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, int z, int t, int channel) {
        try {
            RawDataFacility raw = gateway.getFacility(RawDataFacility.class);
            int width = Math.max(1, pixels.getSizeX());
            int height = Math.max(1, pixels.getSizeY());
            int c = clamp(channel, 0, Math.max(0, state.channelCount - 1));
            Plane2D plane = raw.getPlane(context, pixels, z, t, c);
            if (plane == null) {
                return null;
            }
            double[][] values = plane.getPixelValues();
            double lo = state.windowStart[c];
            double hi = state.windowEnd[c];
            if (!Double.isFinite(lo) || !Double.isFinite(hi) || hi <= lo) {
                double[] bounds = dataBounds(values);
                lo = bounds[0];
                hi = bounds[1];
            }
            byte[][] table = state.lutTables[c];
            String pixelType = pixels.getPixelType() == null ? "uint8" : pixels.getPixelType().toLowerCase();
            ImageProcessor processor;
            if ("uint8".equals(pixelType)) {
                byte[] data = new byte[width * height];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        data[y * width + x] = (byte) clampToInt(values[x][y], 0, 255);
                    }
                }
                processor = new ByteProcessor(width, height, data);
            } else if ("uint16".equals(pixelType) || "int16".equals(pixelType)) {
                short[] data = new short[width * height];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        data[y * width + x] = (short) clampToInt(values[x][y], Short.MIN_VALUE, 65535);
                    }
                }
                processor = new ShortProcessor(width, height, data, null);
            } else {
                float[] data = new float[width * height];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        data[y * width + x] = (float) values[x][y];
                    }
                }
                processor = new FloatProcessor(width, height, data);
            }
            processor.setMinAndMax(lo, hi);
            if (table != null) {
                return applyLutToProcessor(processor, table, lo, hi);
            }
            return new ImagePlus("omero", processor).getBufferedImage();
        } catch (Throwable ex) {
            log("OMERO provider: single plane render failed: " + ex.getMessage());
            return null;
        }
    }

    /** Maps a grayscale processor through an RGB LUT table. */
    private BufferedImage applyLutToProcessor(ImageProcessor processor, byte[][] table, double lo, double hi) {
        int width = processor.getWidth();
        int height = processor.getHeight();
        double scale = 255.0 / Math.max(1e-12, hi - lo);
        int[] packed = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int value = clampToInt((processor.getf(x, y) - lo) * scale, 0, 255);
                packed[y * width + x] = 0xFF000000
                        | ((table[0][value] & 0xFF) << 16)
                        | ((table[1][value] & 0xFF) << 8)
                        | (table[2][value] & 0xFF);
            }
        }
        return new ColorProcessor(width, height, packed).getBufferedImage();
    }

    private double[] dataBounds(double[][] values) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (double[] column : values) {
            for (double value : column) {
                min = Math.min(min, value);
                max = Math.max(max, value);
            }
        }
        if (!Double.isFinite(min) || !Double.isFinite(max) || max <= min) {
            return new double[] { 0.0, 1.0 };
        }
        return new double[] { min, max };
    }

    /**
     * Interactive render: downloads the plane stack into Fiji as a composite
     * image with the stored LUTs and display windows, overlays a rotatable
     * viewfinder rectangle, and waits until the user double-clicks inside it.
     * Confirming captures the (possibly adjusted) display state and the
     * viewfinder geometry.
     */
    private RenderOutcome interactiveRender(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, int z, int t, int channel, int targetWidthPx, int targetHeightPx,
            boolean channelsMode) {
        ImagePlus imp = buildInteractiveImage(gateway, context, pixels, state, z, t, channel, channelsMode);
        if (imp == null) {
            return null;
        }
        imp.show();
        RotatedRectRoi roi = createInitialViewfinder(imp, targetWidthPx, targetHeightPx);
        imp.setRoi(roi);
        double[][] quad = waitForViewfinderConfirmation(imp, roi);
        if (quad == null) {
            closeInteractiveImage(imp);
            log("OMERO provider: viewfinder canceled.");
            return null;
        }
        captureInteractiveState(imp, state, channelsMode);
        closeInteractiveImage(imp);

        BufferedImage view = displayedImage(imp);
        if (view == null) {
            return null;
        }
        BufferedImage cropped = cropRotatedRect(view, quad, targetWidthPx, targetHeightPx);
        if (cropped == null) {
            return null;
        }
        return new RenderOutcome(cropped, formatQuad(quad));
    }

    /** Builds the interactive composite image with LUTs and display windows. */
    private ImagePlus buildInteractiveImage(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, int z, int t, int channel, boolean channelsMode) {
        try {
            RawDataFacility raw = gateway.getFacility(RawDataFacility.class);
            int width = Math.max(1, pixels.getSizeX());
            int height = Math.max(1, pixels.getSizeY());
            String pixelType = pixels.getPixelType() == null ? "uint8" : pixels.getPixelType().toLowerCase();
            ImageStack stack = new ImageStack(width, height);
            int channelsToLoad = channelsMode ? state.channelCount : 1;
            int singleChannel = channelsMode ? 0 : clamp(channel, 0, state.channelCount - 1);
            for (int c = 0; c < channelsToLoad; c++) {
                int planeChannel = channelsMode ? c : singleChannel;
                Plane2D plane = raw.getPlane(context, pixels, z, t, planeChannel);
                if (plane == null) {
                    log("OMERO provider: could not fetch plane for channel " + (planeChannel + 1) + ".");
                    return null;
                }
                stack.addSlice("C" + (planeChannel + 1),
                        toProcessor(plane.getPixelValues(), width, height, pixelType));
            }
            ImagePlus imp = new ImagePlus("OMERO image " + pixels.getId(), stack);
            if (!channelsMode || state.channelCount == 1) {
                int c = channelsMode ? 0 : singleChannel;
                double lo = state.windowStart[c];
                double hi = state.windowEnd[c];
                if (Double.isFinite(lo) && Double.isFinite(hi) && hi > lo) {
                    imp.getProcessor().setMinAndMax(lo, hi);
                } else {
                    imp.getProcessor().resetMinAndMax();
                }
                return imp;
            }
            CompositeImage composite = new CompositeImage(imp, CompositeImage.COMPOSITE);
            for (int c = 0; c < state.channelCount; c++) {
                LUT lut = lutFromState(state, c);
                composite.setChannelLut(lut, c + 1);
            }
            composite.setMode(CompositeImage.COMPOSITE);
            return composite;
        } catch (Throwable ex) {
            log("OMERO provider: could not build the interactive image: " + ex.getMessage());
            return null;
        }
    }

    private ImageProcessor toProcessor(double[][] values, int width, int height, String pixelType) {
        if ("uint16".equals(pixelType) || "int16".equals(pixelType)) {
            short[] data = new short[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    data[y * width + x] = (short) clampToInt(values[x][y], Short.MIN_VALUE, 65535);
                }
            }
            return new ShortProcessor(width, height, data, null);
        }
        if ("float".equals(pixelType) || "double".equals(pixelType)) {
            float[] data = new float[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    data[y * width + x] = (float) values[x][y];
                }
            }
            return new FloatProcessor(width, height, data);
        }
        byte[] data = new byte[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                data[y * width + x] = (byte) clampToInt(values[x][y], 0, 255);
            }
        }
        return new ByteProcessor(width, height, data);
    }

    /**
     * Waits until the user double-presses inside the viewfinder rectangle (or
     * closes the image window). Returns the rectangle corners ordered
     * top-left, bottom-left, bottom-right, top-right, or null when canceled.
     */
    private double[][] waitForViewfinderConfirmation(ImagePlus imp, RotatedRectRoi roi) {
        if (imp.getWindow() == null) {
            imp.show();
        }
        final ij.gui.ImageCanvas canvas = imp.getCanvas();
        if (canvas == null) {
            return currentQuad(roi);
        }
        IJ.showStatus("Adjust the OMERO viewfinder, then double-click inside it to confirm.");
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<double[]> pressPoint = new AtomicReference<>();
        AtomicReference<Long> pressTime = new AtomicReference<>(0L);
        final long armUntil = System.currentTimeMillis() + VIEWFINDER_ARM_DELAY_MS;
        MouseAdapter bridge = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                long now = System.currentTimeMillis();
                if (now < armUntil) {
                    return;
                }
                int offscreenX = canvas.offScreenX(event.getX());
                int offscreenY = canvas.offScreenY(event.getY());
                double[] previous = pressPoint.get();
                Long previousTime = pressTime.get();
                boolean doublePress = previous != null && previousTime != null
                        && now - previousTime <= VIEWFINDER_DOUBLE_PRESS_MS
                        && Math.abs(event.getX() - previous[0]) < 8
                        && Math.abs(event.getY() - previous[1]) < 8
                        && offscreenX >= 0 && offscreenY >= 0
                        && roi.contains(offscreenX, offscreenY);
                pressPoint.set(new double[] { event.getX(), event.getY() });
                pressTime.set(now);
                if (doublePress) {
                    latch.countDown();
                }
            }
        };
        canvas.addMouseListener(bridge);
        try {
            Thread watchdog = new Thread(() -> {
                try {
                    while (latch.getCount() > 0) {
                        Thread.sleep(300L);
                        if (imp.getWindow() == null) {
                            latch.countDown();
                        }
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }, "omero-viewfinder-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            canvas.removeMouseListener(bridge);
        }
        if (imp.getWindow() == null) {
            return null;
        }
        return currentQuad(roi);
    }

    private RotatedRectRoi createInitialViewfinder(ImagePlus imp, int targetWidthPx, int targetHeightPx) {
        int width = imp.getWidth();
        int height = imp.getHeight();
        double side = Math.min(width, height) * 0.6;
        double rectWidth = side;
        double rectHeight = side * targetHeightPx / (double) Math.max(1, targetWidthPx);
        if (rectHeight > height * 0.8) {
            rectHeight = height * 0.8;
            rectWidth = rectHeight * targetWidthPx / (double) Math.max(1, targetHeightPx);
        }
        double x1 = (width - rectWidth) / 2.0;
        double y1 = (height - rectHeight) / 2.0;
        double aspectRatio = rectHeight / Math.max(1e-9, rectWidth);
        return new RotatedRectRoi(x1, y1, x1 + rectWidth, y1, aspectRatio);
    }

    /** Reads the viewfinder corners as [top-left, bottom-left, bottom-right, top-right]. */
    private double[][] currentQuad(RotatedRectRoi roi) {
        FloatPolygon polygon = roi.getFloatPolygon();
        if (polygon == null || polygon.npoints < 4) {
            return null;
        }
        int topIndex = 0;
        for (int i = 1; i < 4; i++) {
            if (polygon.ypoints[i] < polygon.ypoints[topIndex]
                    || (polygon.ypoints[i] == polygon.ypoints[topIndex] && polygon.xpoints[i] < polygon.xpoints[topIndex])) {
                topIndex = i;
            }
        }
        int previous = (topIndex + 3) % 4;
        int next = (topIndex + 1) % 4;
        int bottomLeft = polygon.ypoints[previous] >= polygon.ypoints[next] ? previous : next;
        int topRight = bottomLeft == previous ? next : previous;
        int bottomRight = 6 - topIndex - bottomLeft - topRight;
        double[] xs = new double[4];
        double[] ys = new double[4];
        xs[0] = polygon.xpoints[topIndex];
        ys[0] = polygon.ypoints[topIndex];
        xs[1] = polygon.xpoints[bottomLeft];
        ys[1] = polygon.ypoints[bottomLeft];
        xs[2] = polygon.xpoints[bottomRight];
        ys[2] = polygon.ypoints[bottomRight];
        xs[3] = polygon.xpoints[topRight];
        ys[3] = polygon.ypoints[topRight];
        return new double[][] { xs, ys };
    }

    /** Captures the display state the user may have adjusted in Fiji. */
    private void captureInteractiveState(ImagePlus imp, ChannelState state, boolean channelsMode) {
        try {
            if (imp instanceof CompositeImage) {
                CompositeImage composite = (CompositeImage) imp;
                boolean[] active = composite.getActiveChannels();
                if (active != null && active.length == state.channelCount) {
                    System.arraycopy(active, 0, state.active, 0, state.channelCount);
                }
                for (int c = 0; c < state.channelCount; c++) {
                    LUT lut = composite.getChannelLut(c + 1);
                    if (lut != null) {
                        state.windowStart[c] = lut.min;
                        state.windowEnd[c] = lut.max;
                        state.lutTables[c] = lutToTable(lut);
                    }
                }
                return;
            }
            ImageProcessor processor = imp.getProcessor();
            if (processor != null) {
                state.windowStart[0] = processor.getMin();
                state.windowEnd[0] = processor.getMax();
            }
        } catch (Throwable ex) {
            log("OMERO provider: could not capture display state: " + ex.getMessage());
        }
    }

    private void closeInteractiveImage(ImagePlus imp) {
        try {
            if (SwingUtilities.isEventDispatchThread()) {
                imp.close();
            } else {
                SwingUtilities.invokeLater(imp::close);
            }
        } catch (Throwable ignored) {
            // Ignore close failures.
        }
    }

    private BufferedImage displayedImage(ImagePlus imp) {
        try {
            BufferedImage image = imp.getBufferedImage();
            if (image != null) {
                return image;
            }
        } catch (Throwable ignored) {
            // Fall through to the processor-based capture.
        }
        ImageProcessor processor = imp.getProcessor();
        return processor == null ? null : processor.convertToColorProcessor().getBufferedImage();
    }

    /** Crops the rotated rectangle (quad corners) from the full-plane image. */
    private BufferedImage cropRotatedRect(BufferedImage source, double[][] quad, int targetWidth, int targetHeight) {
        if (source == null || quad == null) {
            return null;
        }
        try {
            double x0 = quad[0][0];
            double y0 = quad[0][1];
            double x1 = quad[1][0];
            double y1 = quad[1][1];
            double x3 = quad[3][0];
            double y3 = quad[3][1];
            double baseLength = Math.max(1e-9, Math.hypot(x3 - x0, y3 - y0));
            double sideLength = Math.max(1e-9, Math.hypot(x1 - x0, y1 - y0));
            double angle = Math.atan2(y3 - y0, x3 - x0);
            BufferedImage crop = new BufferedImage(Math.max(1, targetWidth), Math.max(1, targetHeight),
                    BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = crop.createGraphics();
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            AffineTransform transform = new AffineTransform();
            transform.rotate(-angle);
            transform.scale(targetWidth / baseLength, targetHeight / sideLength);
            transform.translate(-x0, -y0);
            graphics.drawImage(source, transform, null);
            graphics.dispose();
            return crop;
        } catch (Throwable ex) {
            log("OMERO provider: crop failed: " + ex.getMessage());
            return null;
        }
    }

    private void Graphics2D_unused() {
        // Kept intentionally empty; see cropRotatedRect.
    }

    private BufferedImage scaleToFill(BufferedImage source, int targetWidth, int targetHeight) {
        if (source.getWidth() == targetWidth && source.getHeight() == targetHeight) {
            return source;
        }
        BufferedImage scaled = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = scaled.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        try {
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }

    /** LUT table for a channel: stored table, or a ramp from the channel color. */
    private LUT lutFromState(ChannelState state, int channel) {
        byte[][] table = state.lutTables[channel] != null
                ? state.lutTables[channel]
                : rampFromColor(state.colors[channel]);
        LUT lut = new LUT(table[0], table[1], table[2]);
        lut.min = state.windowStart[channel];
        lut.max = state.windowEnd[channel];
        return lut;
    }

    private byte[][] lutToTable(LUT lut) {
        byte[] bytes = lut.getBytes();
        if (bytes == null || bytes.length < 768) {
            return rampFromColor(new int[] { 255, 255, 255 });
        }
        return new byte[][] {
                Arrays.copyOfRange(bytes, 0, 256),
                Arrays.copyOfRange(bytes, 256, 512),
                Arrays.copyOfRange(bytes, 512, 768) };
    }

    private String encodeLutTable(byte[][] table) {
        byte[] all = new byte[768];
        System.arraycopy(table[0], 0, all, 0, 256);
        System.arraycopy(table[1], 0, all, 256, 256);
        System.arraycopy(table[2], 0, all, 512, 256);
        return Base64.getEncoder().encodeToString(all);
    }

    private byte[][] decodeLutTable(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return null;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (bytes.length < 768) {
                return null;
            }
            return new byte[][] {
                    Arrays.copyOfRange(bytes, 0, 256),
                    Arrays.copyOfRange(bytes, 256, 512),
                    Arrays.copyOfRange(bytes, 512, 768) };
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private byte[][] rampFromColor(int[] color) {
        byte[] reds = new byte[256];
        byte[] greens = new byte[256];
        byte[] blues = new byte[256];
        for (int i = 0; i < 256; i++) {
            reds[i] = (byte) Math.round(i * color[0] / 255.0);
            greens[i] = (byte) Math.round(i * color[1] / 255.0);
            blues[i] = (byte) Math.round(i * color[2] / 255.0);
        }
        return new byte[][] { reds, greens, blues };
    }

    /** Builds the panel metadata that enables split/LUT/display-setting features. */
    private DataSource buildMetadata(PixelsData pixels, ChannelState state, DataSource input,
            int z, int t, int channel, boolean channelsMode, RenderOutcome outcome) {
        DataSource metadata = input == null ? new DataSource() : input.clone();
        metadata.setDimensions(new int[] {
                Math.max(1, pixels.getSizeX()),
                Math.max(1, pixels.getSizeY()),
                Math.max(1, state.channelCount),
                Math.max(1, pixels.getSizeZ()),
                Math.max(1, pixels.getSizeT()) });
        metadata.setSlice(z + 1);
        metadata.setFrame(t + 1);
        if (outcome.sourceRect != null && !outcome.sourceRect.isEmpty()) {
            double[][] quad = parseQuad(outcome.sourceRect);
            if (quad != null) {
                metadata.setCoords(quad[0], quad[1]);
            }
        }
        if (!channelsMode) {
            int c = clamp(channel, 0, Math.max(0, state.channelCount - 1));
            metadata.setChannel(c + 1);
            if (Double.isFinite(state.windowStart[c]) && Double.isFinite(state.windowEnd[c])) {
                metadata.setDisplayRange(state.windowStart[c], state.windowEnd[c]);
            }
            return metadata;
        }
        String[] luts = new String[state.channelCount];
        double[] mins = new double[state.channelCount];
        double[] maxs = new double[state.channelCount];
        StringBuilder mask = new StringBuilder(state.channelCount);
        for (int c = 0; c < state.channelCount; c++) {
            luts[c] = encodeLutTable(state.lutTables[c] != null
                    ? state.lutTables[c]
                    : rampFromColor(state.colors[c]));
            mins[c] = state.windowStart[c];
            maxs[c] = state.windowEnd[c];
            mask.append(state.active[c] ? '1' : '0');
        }
        metadata.setActChs(mask.toString());
        metadata.setActiveChannels(state.active.clone());
        metadata.setCompositeDisplayState(CompositeImage.COMPOSITE, luts, mins, maxs);
        int first = firstActiveChannel(state);
        if (Double.isFinite(mins[first]) && Double.isFinite(maxs[first])) {
            metadata.setDisplayRange(mins[first], maxs[first]);
        }
        return metadata;
    }

    /** Parses "x,y;x,y;x,y;x,y" corner coordinates. */
    private double[][] parseQuad(String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        try {
            String[] parts = text.trim().split(";");
            if (parts.length != 4) {
                return null;
            }
            double[] xs = new double[4];
            double[] ys = new double[4];
            for (int i = 0; i < 4; i++) {
                String[] pair = parts[i].split(",");
                if (pair.length != 2) {
                    return null;
                }
                xs[i] = Double.parseDouble(pair[0].trim());
                ys[i] = Double.parseDouble(pair[1].trim());
            }
            return new double[][] { xs, ys };
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String formatQuad(double[][] quad) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) {
                builder.append(';');
            }
            builder.append(trimNumber(quad[0][i])).append(',').append(trimNumber(quad[1][i]));
        }
        return builder.toString();
    }

    private String trimNumber(double value) {
        double rounded = Math.round(value * 1000.0) / 1000.0;
        return Double.toString(rounded);
    }

    /**
     * Asks for the minimal connection details when the panel properties do not
     * carry them yet. Values entered here are used for this render and then
     * stored with the panel (the password is only kept in the session cache).
     */
    private String[] promptForConnection(String server, int port, String username, String imageId) {
        final JTextField serverField = new JTextField(server, 22);
        final JTextField portField = new JTextField(Integer.toString(port), 22);
        final JTextField userField = new JTextField(username, 22);
        final JPasswordField passwordField = new JPasswordField("", 22);
        final JTextField imageField = new JTextField(imageId, 22);

        final JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.anchor = GridBagConstraints.WEST;
        constraints.insets = new Insets(2, 2, 2, 2);
        addField(panel, constraints, 0, "OMERO server", serverField);
        addField(panel, constraints, 1, "Port", portField);
        addField(panel, constraints, 2, "User name", userField);
        addField(panel, constraints, 3, "Password (session only)", passwordField);
        addField(panel, constraints, 4, "Image ID", imageField);

        final boolean[] confirmed = new boolean[1];
        Runnable showDialog = () -> {
            int option = JOptionPane.showConfirmDialog(null, panel, "Connect to OMERO",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            confirmed[0] = option == JOptionPane.OK_OPTION;
        };
        try {
            if (SwingUtilities.isEventDispatchThread()) {
                showDialog.run();
            } else {
                SwingUtilities.invokeAndWait(showDialog);
            }
        } catch (Throwable ex) {
            log("OMERO provider: could not show the login dialog: " + ex.getMessage());
            return null;
        }
        if (!confirmed[0]) {
            return null;
        }
        return new String[] {
                serverField.getText().trim(),
                portField.getText().trim(),
                userField.getText().trim(),
                new String(passwordField.getPassword()),
                imageField.getText().trim() };
    }

    private void addField(JPanel panel, GridBagConstraints constraints, int row, String label, JComponent field) {
        constraints.gridx = 0;
        constraints.gridy = row;
        panel.add(new JLabel(label), constraints);
        constraints.gridx = 1;
        panel.add(field, constraints);
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> extractCustomProperties(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length <= 10 || !(panelProperties[10] instanceof Map)) {
            return Collections.emptyMap();
        }
        Map<?, ?> raw = (Map<?, ?>) panelProperties[10];
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String value = entry.getValue() == null ? "" : entry.getValue().toString();
            result.put(entry.getKey().toString(), value);
        }
        return result;
    }

    private int toPositiveInt(Object value, int fallback) {
        if (value instanceof Number) {
            return Math.max(1, (int) Math.round(((Number) value).doubleValue()));
        }
        return fallback;
    }

    private void log(String message) {
        System.out.println(message);
        try {
            IJ.log(message);
        } catch (Throwable ignored) {
            // Headless environments may not have an active ImageJ instance.
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private String defaultIfBlank(String value, String fallback) {
        return isBlank(value) ? fallback : value;
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private int parseInt(String raw, int fallback) {
        Long parsed = tryParse(raw);
        return parsed == null ? fallback : (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, parsed));
    }

    private long parseLong(String raw, long fallback) {
        Long parsed = tryParse(raw);
        return parsed == null ? fallback : parsed;
    }

    private Long tryParse(String raw) {
        if (raw == null) {
            return null;
        }
        String candidate = raw.trim();
        if (candidate.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(candidate);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int clampToInt(double value, int min, int max) {
        int rounded = (int) Math.round(value);
        return Math.max(min, Math.min(max, rounded));
    }

    private String cachedPassword(String server, int port, String username) {
        char[] cached = SESSION_PASSWORDS.get(cacheKey(server, port, username));
        return cached == null ? null : new String(cached);
    }

    private void cachePassword(String server, int port, String username, String password) {
        if (isBlank(password) || isBlank(server) || isBlank(username)) {
            return;
        }
        SESSION_PASSWORDS.put(cacheKey(server, port, username), password.toCharArray());
    }

    private void forgetPassword(String server, int port, String username) {
        SESSION_PASSWORDS.remove(cacheKey(server, port, username));
    }

    private String cacheKey(String server, int port, String username) {
        return trim(server).toLowerCase(Locale.ROOT) + ":" + port + ":" + trim(username);
    }
}
