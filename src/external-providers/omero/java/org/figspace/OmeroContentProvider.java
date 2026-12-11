package org.figspace;

import ij.CompositeImage;
import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.VirtualStack;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.LUT;
import ij.process.ShortProcessor;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
import omero.gateway.facility.MetadataFacility;
import omero.gateway.facility.RawDataFacility;
import omero.gateway.model.ExperimenterData;
import omero.gateway.model.ImageData;
import omero.gateway.model.PixelsData;
import omero.gateway.rnd.Plane2D;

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
 * rendering settings on the server (read through the rendering engine): all
 * active channels are composited with their LUTs and display windows.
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
    private static final String KEY_SCALEBAR = "scalebar_size";
    private static final String KEY_USE_BDV = "use_bdv";

    private static final int DEFAULT_PORT = 4064;

    /**
     * Largest full-resolution XY plane (in bytes) the regular viewer can
     * handle: the server rejects planes over 2 GiB with an int overflow in
     * its pixel buffer, and planes close to that limit would exhaust the
     * client heap anyway. Larger planes are routed to the tile-based
     * BigDataViewer path.
     */
    private static final long MAX_VIEWABLE_PLANE_BYTES = 1L << 30;

    // ImageJ preference keys (stored in the user's IJ_Prefs.txt, outside the
    // figure files). The password is deliberately never stored there or
    // anywhere else — see the session password cache below.
    private static final String PREF_SERVER = "figspace.omero.server";
    private static final String PREF_PORT = "figspace.omero.port";
    private static final String PREF_USERNAME = "figspace.omero.username";
    private static final String PREF_IMAGE_ID = "figspace.omero.imageId";

    /**
     * Gateway logger that keeps the console quiet: the provider logs its own
     * errors with context, while the gateway's verbose connection-retry and
     * debug messages would otherwise spam the log on every render.
     */
    private static final class QuietLogger implements omero.log.Logger {
        public void debug(Object origin, String msg) { }
        public void debug(Object origin, omero.log.LogMessage msg) { }
        public void info(Object origin, String msg) { }
        public void info(Object origin, omero.log.LogMessage msg) { }
        public void warn(Object origin, String msg) { }
        public void warn(Object origin, omero.log.LogMessage msg) { }
        public void error(Object origin, String msg) {
            System.out.println("OMERO gateway: " + msg);
        }
        public void error(Object origin, omero.log.LogMessage msg) {
            System.out.println("OMERO gateway: " + msg);
        }
        public void fatal(Object origin, String msg) {
            System.out.println("OMERO gateway: " + msg);
        }
        public void fatal(Object origin, omero.log.LogMessage msg) {
            System.out.println("OMERO gateway: " + msg);
        }
        public String getLogFile() {
            return null;
        }
    }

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

    /**
     * The connection property defaults are the values remembered in the ImageJ
     * preferences (blank until the first successful render), so new OMERO
     * panels appear pre-filled with the last-used server/port/user/image.
     */
    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(KEY_SERVER, "OMERO server", ProviderProperty.Type.TEXT,
                        trim(prefGet(PREF_SERVER))),
                new ProviderProperty(KEY_PORT, "Port", ProviderProperty.Type.TEXT,
                        trim(prefGet(PREF_PORT))),
                new ProviderProperty(KEY_USERNAME, "User name", ProviderProperty.Type.TEXT,
                        trim(prefGet(PREF_USERNAME))),
                new ProviderProperty(KEY_IMAGE_ID, "Image ID", ProviderProperty.Type.TEXT,
                        trim(prefGet(PREF_IMAGE_ID))),
                new ProviderProperty(KEY_SCALEBAR, "Scalebar", ProviderProperty.Type.SLIDER_NUMFIELD, ""),
                new ProviderProperty(KEY_USE_BDV, "Use BigDataViewer (huge images)",
                        ProviderProperty.Type.CHECKBOX, "false"));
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
        final boolean useBdv = props.containsKey(KEY_USE_BDV)
                && Boolean.parseBoolean(trim(props.get(KEY_USE_BDV)));
        DataSource input = panelProperties.length > 11 && panelProperties[11] instanceof DataSource
                ? (DataSource) panelProperties[11]
                : null;

        String server = defaultIfBlank(trim(props.get(KEY_SERVER)), trim(prefGet(PREF_SERVER)));
        int port = parseInt(defaultIfBlank(trim(props.get(KEY_PORT)), trim(prefGet(PREF_PORT))), DEFAULT_PORT);
        String username = defaultIfBlank(trim(props.get(KEY_USERNAME)), trim(prefGet(PREF_USERNAME)));
        String imageIdText = defaultIfBlank(trim(props.get(KEY_IMAGE_ID)), trim(prefGet(PREF_IMAGE_ID)));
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

        Gateway gateway = new Gateway(new QuietLogger());
        try {
            // Host and port are passed as command-line style arguments so the
            // gateway's Ice client carries the omero.host property (required
            // for the gateway to resolve its own server host later). The
            // credentials themselves are NOT passed as arguments: the client
            // property login path mangles some passwords. The gateway then
            // falls back to its own createSession(user, password) using the
            // UserCredentials set below, which is the reliable path.
            LoginCredentials credentials = new LoginCredentials(new String[] {
                    "--omero.host=" + server,
                    "--omero.port=" + port });
            credentials.getUser().setUsername(username);
            credentials.getUser().setPassword(password);
            credentials.getServer().setHost(server);
            credentials.getServer().setPort(port);
            credentials.setApplicationName("FigSpace");

            ExperimenterData user = gateway.connect(credentials);
            if (user == null) {
                log("OMERO provider: login returned no user details.");
                return new Object[] { null };
            }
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
            double pixelWidth = readPixelWidth(pixels);
            String pixelUnit = readPixelUnit(pixels);

            RenderOutcome outcome;
            // A full-resolution XY plane larger than ~1 GiB cannot be viewed in
            // the regular mode: the server rejects planes over 2 GiB (int
            // overflow in its pixel buffer) and the client heap cannot hold
            // them either. Such images are routed to the tile-based
            // BigDataViewer path instead of failing with a cryptic
            // "Converting Long ... to Integer is an overflow" server error.
            final long planeBytes = planeBytes(pixels);
            final boolean planeTooLarge = planeBytes > MAX_VIEWABLE_PLANE_BYTES;
            if (headless) {
                int z = clamp((input != null ? input.getSlice() : 1) - 1, 0, pixels.getSizeZ() - 1);
                int t = clamp((input != null ? input.getFrame() : 1) - 1, 0, pixels.getSizeT() - 1);
                int c = clamp((input != null ? input.getChannel() : 1) - 1, 0, pixels.getSizeC() - 1);
                log("OMERO provider: headless render (region="
                        + (sourceRect == null || sourceRect.isEmpty() ? "none" : "stored")
                        + ", panel=" + targetWidthPx + "x" + targetHeightPx + " px)");
                boolean useTileRender = (useBdv || planeTooLarge) && isBdvAvailable()
                        && sourceRect != null && !sourceRect.isEmpty();
                if (planeTooLarge && !isBdvAvailable()) {
                    log("OMERO provider: the full image plane is " + gibibytes(planeBytes)
                            + " GiB — too large to render without the tile-based viewer."
                            + " Install the BigDataViewer update site and re-render.");
                    return new Object[] { null };
                }
                if (planeTooLarge && (sourceRect == null || sourceRect.isEmpty())) {
                    log("OMERO provider: the full image plane is " + gibibytes(planeBytes)
                            + " GiB — headless re-renders need a stored region; open the"
                            + " panel once with BigDataViewer to define one.");
                    return new Object[] { null };
                }
                if (useTileRender) {
                    if (planeTooLarge && !useBdv) {
                        log("OMERO provider: the full image plane is " + gibibytes(planeBytes)
                                + " GiB — rendering the stored region through the tile-based"
                                + " viewer instead of a full-plane download.");
                    }
                    outcome = bdvHeadlessRender(gateway, context, pixels, state, z, t, c, sourceRect,
                            targetWidthPx, targetHeightPx);
                } else {
                    outcome = headlessRender(gateway, context, pixels, state, z, t, c, sourceRect,
                            targetWidthPx, targetHeightPx);
                }
            } else {
                log("OMERO provider: interactive render (BDV mode "
                        + (useBdv ? "ON" : "OFF")
                        + ", BigDataViewer " + (isBdvAvailable() ? "found" : "missing") + ").");
                if (planeTooLarge && !isBdvAvailable()) {
                    log("OMERO provider: the full image plane is " + gibibytes(planeBytes)
                            + " GiB — too large for the regular viewer. Install the"
                            + " BigDataViewer update site (and tick 'Use BigDataViewer"
                            + " (huge images)') to browse it.");
                    return new Object[] { null };
                }
                if (planeTooLarge && !useBdv) {
                    log("OMERO provider: the full image plane is " + gibibytes(planeBytes)
                            + " GiB — too large for the regular viewer (the server rejects"
                            + " planes over 2 GiB and the heap cannot hold them); opening"
                            + " BigDataViewer instead.");
                }
                if (useBdv || planeTooLarge) {
                    outcome = bdvInteractiveRender(gateway, context, pixels, server, state,
                            input, sourceRect, targetWidthPx, targetHeightPx,
                            pixelWidth, pixelUnit);
                } else {
                    outcome = interactiveRender(gateway, context, pixels, state, input, sourceRect,
                            targetWidthPx, targetHeightPx, pixelWidth, pixelUnit);
                }
            }
            if (outcome == null || outcome.image == null) {
                return new Object[] { null };
            }

            DataSource metadata = buildMetadata(pixels, state, input, outcome, pixelWidth, pixelUnit);
            // Effective calibration of the RENDERED view: the crop rectangle
            // (or the full source width) is scaled into the panel render, so
            // the micrometres per rendered pixel differ from the source image.
            // The scale bar uses this calibration and must reflect the zoom.
            double sourceSpanPx = pixels.getSizeX();
            if (outcome.xCoords != null && outcome.yCoords != null) {
                double cropWidth = Math.hypot(
                        outcome.xCoords[3] - outcome.xCoords[0],
                        outcome.yCoords[3] - outcome.yCoords[0]);
                if (Double.isFinite(cropWidth) && cropWidth > 1e-9) {
                    sourceSpanPx = cropWidth;
                }
            }
            double effectivePixelWidth = pixelWidth * sourceSpanPx / Math.max(1, targetWidthPx);
            if (Double.isFinite(effectivePixelWidth) && effectivePixelWidth > 0.0) {
                metadata.setPixelCalibration(effectivePixelWidth, pixelUnit);
            }
            String datasource = "datasource:omero://" + server + ":" + port + "/image=" + imageId;
            // Remember the working connection in the ImageJ preferences (never
            // the password) so future panels and sessions start pre-filled.
            saveConnectionPreferences(server, port, username, imageId);
            // Give the metadata the OMERO identity as its file fields: linked
            // view propagation, region overlays and the about-panel text all
            // read DataSource.getFilePath().
            metadata.setFileDirectory("omero://" + server + ":" + port + "/");
            metadata.setFileName("image=" + imageId);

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
        /** ImageJ composite display mode captured from the viewer
         * (COMPOSITE, COLOR, or GRAYSCALE). */
        private int displayMode = CompositeImage.COMPOSITE;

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

    /**
     * Virtual hyperstack backed by OMERO raw planes, fetched on demand. It is
     * only used by the interactive viewfinder window while the gateway session
     * is open; a small LRU cache keeps slider browsing responsive without
     * holding the whole image in memory.
     */
    private static final class OmeroVirtualStack extends VirtualStack {
        private final RawDataFacility raw;
        private final SecurityContext context;
        private final PixelsData pixels;
        private final String pixelType;
        private final int sizeC;
        private final int sizeZ;
        private final int sizeT;
        private final int width;
        private final int height;
        /** Decoded pixel arrays (byte[]/short[]/float[]) per full stack
         * index. Processors are NOT cached: ImageJ's CompositeImage
         * borrows and nulls them (setMode calls cip[i].setPixels(null)). */
        private final LinkedHashMap<Integer, Object> planeCache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, Object> eldest) {
                return size() > 16;
            }
        };

        private OmeroVirtualStack(RawDataFacility raw, SecurityContext context, PixelsData pixels,
                String pixelType) {
            super(Math.max(1, pixels.getSizeX()), Math.max(1, pixels.getSizeY()), null, null);
            this.raw = raw;
            this.context = context;
            this.pixels = pixels;
            this.pixelType = pixelType;
            this.sizeC = Math.max(1, pixels.getSizeC());
            this.sizeZ = Math.max(1, pixels.getSizeZ());
            this.sizeT = Math.max(1, pixels.getSizeT());
            this.width = Math.max(1, pixels.getSizeX());
            this.height = Math.max(1, pixels.getSizeY());
            for (int i = 0; i < sizeC * sizeZ * sizeT; i++) {
                addSlice("plane-" + (i + 1));
            }
        }

        @Override
        public ImageProcessor getProcessor(int n) {
            int c = (n - 1) % sizeC;
            int z = ((n - 1) / sizeC) % sizeZ;
            int t = (n - 1) / (sizeC * sizeZ);
            c = clamp(c, 0, sizeC - 1);
            z = clamp(z, 0, sizeZ - 1);
            t = clamp(t, 0, sizeT - 1);
            Integer key = Integer.valueOf(n);
            Object cached = planeCache.get(key);
            if (cached == null) {
                cached = fetchPlanePixels(c, z, t);
                planeCache.put(key, cached);
            }
            return wrapProcessor(cached);
        }

        private Object fetchPlanePixels(int c, int z, int t) {
            try {
                Plane2D plane = raw.getPlane(context, pixels, z, t, c);
                if (plane == null) {
                    return blankArray();
                }
                return toPixelArray(plane.getPixelValues(), pixelType);
            } catch (Throwable ex) {
                return blankArray();
            }
        }

        /** Wraps a defensive COPY of the decoded pixels in a fresh processor.
         * ImageJ's CompositeImage borrows the stack's processors (cip[i]) and
         * nulls their pixels when the display mode changes, so returning the
         * cached instances would corrupt the cache and crash later updates. */
        private ImageProcessor wrapProcessor(Object cached) {
            int len = width * height;
            if (cached instanceof byte[]) {
                byte[] arr = (byte[]) cached;
                return new ByteProcessor(width, height,
                        arr.length == len ? Arrays.copyOf(arr, len) : new byte[len], null);
            }
            if (cached instanceof short[]) {
                short[] arr = (short[]) cached;
                return new ShortProcessor(width, height,
                        arr.length == len ? Arrays.copyOf(arr, len) : new short[len], null);
            }
            float[] arr = cached instanceof float[] ? (float[]) cached : new float[len];
            return new FloatProcessor(width, height,
                    arr.length == len ? Arrays.copyOf(arr, len) : new float[len], null);
        }

        private Object blankArray() {
            if ("uint16".equals(pixelType)) {
                return new short[width * height];
            }
            if ("uint8".equals(pixelType)) {
                return new byte[width * height];
            }
            return new float[width * height];
        }

        private Object toPixelArray(double[][] values, String type) {
            if ("uint8".equals(type)) {
                byte[] data = new byte[width * height];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        data[y * width + x] = (byte) clampToInt(values[x][y], 0, 255);
                    }
                }
                return data;
            }
            if ("uint16".equals(type)) {
                short[] data = new short[width * height];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        data[y * width + x] = (short) clampToInt(values[x][y], 0, 65535);
                    }
                }
                return data;
            }
            // int8, int16, int32, uint32, float, double: keep the sampled
            // values in a float array (signed and wider types).
            float[] data = new float[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    data[y * width + x] = (float) values[x][y];
                }
            }
            return data;
        }

        @Override
        public String getSliceLabel(int n) {
            int c = (n - 1) % sizeC;
            int z = ((n - 1) / sizeC) % sizeZ;
            int t = (n - 1) / (sizeC * sizeZ);
            return "c=" + (c + 1) + ", z=" + (z + 1) + ", t=" + (t + 1);
        }
    }

    private static final class RenderOutcome {
        private final BufferedImage image;
        private final String sourceRect;
        private final double[] xCoords;
        private final double[] yCoords;
        private final int z;
        private final int t;
        private final int channel;

        private RenderOutcome(BufferedImage image, String sourceRect, double[] xCoords, double[] yCoords,
                int z, int t, int channel) {
            this.image = image;
            this.sourceRect = sourceRect;
            this.xCoords = xCoords;
            this.yCoords = yCoords;
            this.z = z;
            this.t = t;
            this.channel = channel;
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
            // The gateway hands out an uninitialized engine; it must be bound
            // to this image and loaded before any setting can be read.
            engine.lookupPixels(pixels.getId());
            if (!engine.lookupRenderingDef(pixels.getId())) {
                log("OMERO provider: image " + pixels.getId() + " has no rendering settings; using defaults.");
                return state;
            }
            engine.load();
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
                    + ex.getClass().getName() + ": " + ex.getMessage() + "); using defaults.");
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
        int savedMode = input.getCompositeDisplayMode();
        if (savedMode == CompositeImage.COMPOSITE || savedMode == CompositeImage.COLOR
                || savedMode == CompositeImage.GRAYSCALE) {
            state.displayMode = savedMode;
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

    private int firstActiveChannel(ChannelState state) {
        for (int c = 0; c < state.channelCount; c++) {
            if (state.active[c]) {
                return c;
            }
        }
        return 0;
    }

    /** Physical pixel width in the calibration unit; 1.0 when unavailable. */
    private double readPixelWidth(PixelsData pixels) {
        try {
            omero.model.Pixels raw = (omero.model.Pixels) pixels.asIObject();
            if (raw != null && raw.getPhysicalSizeX() != null) {
                double value = raw.getPhysicalSizeX().getValue();
                if (Double.isFinite(value) && value > 0.0) {
                    return value;
                }
            }
        } catch (Throwable ignored) {
            // Calibration is optional; the scale bar falls back to pixels.
        }
        return 1.0;
    }

    /** Calibration unit label for the physical pixel width. */
    private String readPixelUnit(PixelsData pixels) {
        try {
            omero.model.Pixels raw = (omero.model.Pixels) pixels.asIObject();
            if (raw != null && raw.getPhysicalSizeX() != null) {
                return unitLabel(raw.getPhysicalSizeX().getUnit());
            }
        } catch (Throwable ignored) {
            // Calibration is optional; the scale bar falls back to pixels.
        }
        return "pixel";
    }

    private String unitLabel(omero.model.enums.UnitsLength unit) {
        if (unit == null) {
            return "pixel";
        }
        switch (unit) {
            case MICROMETER:
                return "µm";
            case NANOMETER:
                return "nm";
            case MILLIMETER:
                return "mm";
            case CENTIMETER:
                return "cm";
            case METER:
                return "m";
            case PICOMETER:
                return "pm";
            case ANGSTROM:
                return "Å";
            case INCH:
                return "inch";
            default:
                return unit.toString().toLowerCase(Locale.ROOT);
        }
    }

    /** Renders the stored state; applies the stored source rectangle when present. */
    private RenderOutcome headlessRender(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, int z, int t, int channel, String sourceRect,
            int targetWidthPx, int targetHeightPx) {
        BufferedImage full = renderChannels(gateway, context, pixels, state, z, t, channel);
        if (full == null) {
            return null;
        }
        if (sourceRect != null && !sourceRect.isEmpty()) {
            // Reuse the FigureJ viewfinder geometry in headless mode: it parses
            // the stored rectangle and fits it to the panel aspect ratio.
            FigureJContentPovider figJ = new FigureJContentPovider();
            ImagePlus plane = new ImagePlus("omero-plane", full);
            FigureJContentPovider.SelectionGeometry selection = figJ.waitForViewfinderSelection(
                    plane, plane.getProcessor(), targetWidthPx, targetHeightPx, sourceRect, true);
            if (selection == null) {
                log("OMERO provider: stored region could not be restored; using the full field of view.");
            } else {
                BufferedImage cropped = figJ.transformUsingViewFinderAffine(
                        full, selection, targetWidthPx, targetHeightPx, interpolationConstant());
                if (cropped != null) {
                    return new RenderOutcome(cropped, figJ.formatSourceRectCoords(selection),
                            selection.xVals, selection.yVals, z, t, channel);
                }
                log("OMERO provider: stored region transform failed; using the full field of view.");
            }
        }
        return new RenderOutcome(scaleToFill(full, targetWidthPx, targetHeightPx), "", null, null, z, t, channel);
    }

    /** True when the BigDataViewer classes are on the classpath. */
    private boolean isBdvAvailable() {
        try {
            Class.forName("bdv.util.BdvFunctions");
            return true;
        } catch (Throwable ex) {
            log("OMERO provider: BigDataViewer classes not found (install the BigDataViewer "
                    + "and BigDataViewer Support update sites); using the ImageJ viewer instead.");
            return false;
        }
    }

    /**
     * Byte size of one full-resolution XY plane of a single channel. The
     * server stores each channel as its own plane, so the channel count does
     * not multiply the plane size.
     */
    private static long planeBytes(PixelsData pixels) {
        String type = pixels.getPixelType() == null ? "uint8" : pixels.getPixelType().toLowerCase();
        final int bytes;
        switch (type) {
            case "uint16":
            case "int16":
                bytes = 2;
                break;
            case "uint32":
            case "int32":
            case "float":
                bytes = 4;
                break;
            case "double":
            case "complex":
            case "doublecomplex":
                bytes = 8;
                break;
            case "uint8":
            case "int8":
            case "bool":
            default:
                bytes = 1;
                break;
        }
        return (long) Math.max(1, pixels.getSizeX()) * Math.max(1, pixels.getSizeY()) * bytes;
    }

    /** Human-readable GiB value for log messages. */
    private static String gibibytes(long bytes) {
        return String.format(Locale.ROOT, "%.2f", bytes / 1073741824.0);
    }


    /**
     * Interactive render through BigDataViewer: the image is browsed as lazy
     * OMERO tiles (per resolution level) and the visible view at confirmation
     * becomes the panel content. When the panel already has a stored view, the
     * BDV window opens at the stored zoom level and position. No full plane is
     * ever downloaded.
     */
    private RenderOutcome bdvInteractiveRender(Gateway gateway, SecurityContext context, PixelsData pixels,
            String server, ChannelState state, DataSource input, String previousSourceRect,
            int targetWidthPx, int targetHeightPx, double pixelWidth, String pixelUnit) {
        // Restore the stored plane when the panel already has one; otherwise
        // open at the server's default plane.
        boolean hasStoredPlane = input != null
                && trim(input.getFilePath()).startsWith("omero://");
        int z = clamp(hasStoredPlane ? input.getSlice() - 1 : state.defaultZ,
                0, Math.max(0, pixels.getSizeZ() - 1));
        int t = clamp(hasStoredPlane ? input.getFrame() - 1 : state.defaultT,
                0, Math.max(0, pixels.getSizeT() - 1));
        int channel = clamp(hasStoredPlane ? input.getChannel() - 1 : 0,
                0, Math.max(0, state.channelCount - 1));

        final int[] colors = new int[ state.channelCount ];
        final double[] windowsMin = new double[ state.channelCount ];
        final double[] windowsMax = new double[ state.channelCount ];
        for (int c = 0; c < state.channelCount; c++) {
            final int[] col = state.colors[ c ] != null ? state.colors[ c ] : new int[] { 255, 255, 255 };
            colors[ c ] = ( 0xff << 24 ) | ( col[ 0 ] << 16 ) | ( col[ 1 ] << 8 ) | col[ 2 ];
            windowsMin[ c ] = state.windowStart[ c ];
            windowsMax[ c ] = state.windowEnd[ c ];
            if (!Double.isFinite(windowsMin[ c ]) || !Double.isFinite(windowsMax[ c ])
                    || windowsMax[ c ] <= windowsMin[ c ]) {
                windowsMin[ c ] = 0;
                windowsMax[ c ] = 65535;
            }
        }
        final OmeroBdvViewer.ChannelStateHolder holder = new OmeroBdvViewer.ChannelStateHolder(
                state.channelCount, colors, windowsMin, windowsMax, state.active);

        OmeroBdvViewer.Outcome outcome;
        try {
            // When the panel already has a stored view, open BDV at the same
            // zoom level and position instead of the fit-whole-image default.
            int[] restoreRect = null;
            if (previousSourceRect != null && !previousSourceRect.isEmpty()) {
                final double[][] stored = parseRectCoords(previousSourceRect,
                        pixels.getSizeX(), pixels.getSizeY());
                if (stored != null) {
                    final int rx0 = ( int ) Math.round(Math.min(Math.min(stored[ 0 ][ 0 ], stored[ 0 ][ 1 ]),
                            Math.min(stored[ 0 ][ 2 ], stored[ 0 ][ 3 ])));
                    final int ry0 = ( int ) Math.round(Math.min(Math.min(stored[ 1 ][ 0 ], stored[ 1 ][ 1 ]),
                            Math.min(stored[ 1 ][ 2 ], stored[ 1 ][ 3 ])));
                    final int rx1 = ( int ) Math.round(Math.max(Math.max(stored[ 0 ][ 0 ], stored[ 0 ][ 1 ]),
                            Math.max(stored[ 0 ][ 2 ], stored[ 0 ][ 3 ])));
                    final int ry1 = ( int ) Math.round(Math.max(Math.max(stored[ 1 ][ 0 ], stored[ 1 ][ 1 ]),
                            Math.max(stored[ 1 ][ 2 ], stored[ 1 ][ 3 ])));
                    restoreRect = new int[] { rx0, ry0, rx1, ry1 };
                }
            }
            outcome = OmeroBdvViewer.open(gateway, context, pixels, server,
                    holder, z, t, channel, pixelWidth, pixelUnit,
                    targetWidthPx, targetHeightPx, restoreRect);
        } catch (NoClassDefFoundError ex) {
            log("OMERO provider: BigDataViewer classes are not available; using the ImageJ viewer.");
            return interactiveRender(gateway, context, pixels, state, input, previousSourceRect,
                    targetWidthPx, targetHeightPx, pixelWidth, pixelUnit);
        }
        if (outcome == null) {
            return null;
        }
        // Map the captured display state back onto the panel state: BDV panels
        // are composite renders of the visible channels with color ramps.
        state.displayMode = CompositeImage.COMPOSITE;
        for (int c = 0; c < state.channelCount && c < outcome.channels.length; c++) {
            final OmeroBdvViewer.ChannelDisplay cd = outcome.channels[ c ];
            state.active[ c ] = cd.visible;
            state.colors[ c ] = new int[] { ( cd.color >>> 16 ) & 0xff,
                    ( cd.color >>> 8 ) & 0xff, cd.color & 0xff };
            state.windowStart[ c ] = cd.min;
            state.windowEnd[ c ] = cd.max;
            state.lutTables[ c ] = null;
        }
        return new RenderOutcome(outcome.image, outcome.sourceRect, outcome.xVals, outcome.yVals,
                outcome.z, outcome.t, outcome.channel);
    }

    /**
     * Headless re-render of a BDV panel: fetches only the stored crop region
     * (at the pyramid level derived from the crop-to-panel ratio) and applies
     * the stored display state client-side.
     */
    private RenderOutcome bdvHeadlessRender(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, int z, int t, int channel, String sourceRect,
            int targetWidthPx, int targetHeightPx) {
        final double[][] coords = parseRectCoords(sourceRect, pixels.getSizeX(), pixels.getSizeY());
        if (coords == null) {
            log("OMERO provider: stored region could not be parsed; using the full-field render.");
            return headlessRender(gateway, context, pixels, state, z, t, channel, sourceRect,
                    targetWidthPx, targetHeightPx);
        }
        final int x0 = ( int ) Math.round(Math.min(Math.min(coords[ 0 ][ 0 ], coords[ 0 ][ 1 ]),
                Math.min(coords[ 0 ][ 2 ], coords[ 0 ][ 3 ])));
        final int y0 = ( int ) Math.round(Math.min(Math.min(coords[ 1 ][ 0 ], coords[ 1 ][ 1 ]),
                Math.min(coords[ 1 ][ 2 ], coords[ 1 ][ 3 ])));
        final int x1 = ( int ) Math.round(Math.max(Math.max(coords[ 0 ][ 0 ], coords[ 0 ][ 1 ]),
                Math.max(coords[ 0 ][ 2 ], coords[ 0 ][ 3 ])));
        final int y1 = ( int ) Math.round(Math.max(Math.max(coords[ 1 ][ 0 ], coords[ 1 ][ 1 ]),
                Math.max(coords[ 1 ][ 2 ], coords[ 1 ][ 3 ])));
        final int cropW = Math.max(2, x1 - x0 + 1);
        final int cropH = Math.max(2, y1 - y0 + 1);
        OmeroTileReader reader = null;
        try {
            reader = new OmeroTileReader(gateway, context, pixels);
            final int level = OmeroTileReader.chooseRenderLevel(reader, cropW, cropH,
                    targetWidthPx, targetHeightPx);
            final OmeroBdvViewer.ChannelDisplay[] channels =
                    new OmeroBdvViewer.ChannelDisplay[ state.channelCount ];
            for (int c = 0; c < state.channelCount; c++) {
                final int[] col = state.colors[ c ] != null ? state.colors[ c ] : new int[] { 255, 255, 255 };
                final int packed = ( 0xff << 24 ) | ( col[ 0 ] << 16 ) | ( col[ 1 ] << 8 ) | col[ 2 ];
                double wMin = state.windowStart[ c ];
                double wMax = state.windowEnd[ c ];
                if (!Double.isFinite(wMin) || !Double.isFinite(wMax) || wMax <= wMin) {
                    wMin = 0;
                    wMax = 65535;
                }
                channels[ c ] = new OmeroBdvViewer.ChannelDisplay(packed, wMin, wMax, state.active[ c ]);
            }
            final BufferedImage image = OmeroTileReader.renderCrop(reader, channels, z, t,
                    x0, y0, cropW, cropH, level, targetWidthPx, targetHeightPx);
            if (image == null) {
                return null;
            }
            return new RenderOutcome(image, sourceRect, coords[ 0 ], coords[ 1 ], z, t, channel);
        } catch (Throwable ex) {
            log("OMERO provider: BDV headless render failed: " + ex.getMessage());
            return null;
        } finally {
            if (reader != null) {
                reader.close();
            }
        }
    }

    /** Parses a stored "x,y;x,y;x,y;x,y" rectangle; null when malformed. */
    private static double[][] parseRectCoords(String raw, int width, int height) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        final String[] points = raw.trim().split(";");
        if (points.length != 4) {
            return null;
        }
        final double[] xs = new double[ 4 ];
        final double[] ys = new double[ 4 ];
        for (int i = 0; i < 4; i++) {
            final String[] xy = points[ i ].trim().split(",");
            if (xy.length != 2) {
                return null;
            }
            try {
                xs[ i ] = clamp(( int ) Math.round(Double.parseDouble(xy[ 0 ].trim().replace(',', '.'))),
                        0, Math.max(0, width - 1));
                ys[ i ] = clamp(( int ) Math.round(Double.parseDouble(xy[ 1 ].trim().replace(',', '.'))),
                        0, Math.max(0, height - 1));
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return new double[][] { xs, ys };
    }

    private void appendKvpLines(omero.gateway.model.MapAnnotationData kvp, List<String> lines, String filter) {
        try {
            Object content = kvp.getContent();
            if (content instanceof Map) {
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) content).entrySet()) {
                    String line = entry.getKey() + " = " + entry.getValue();
                    if (matchesFilter(line, filter)) {
                        lines.add(line);
                    }
                }
                return;
            }
            String text = kvp.getContentAsString();
            if (text == null) {
                return;
            }
            for (String line : text.split("\n")) {
                if (!line.trim().isEmpty() && matchesFilter(line, filter)) {
                    lines.add(line.trim());
                }
            }
        } catch (Throwable ex) {
            log("OMERO provider: could not read a key-value pair annotation: " + ex.getMessage());
        }
    }

    private boolean matchesFilter(String text, String filter) {
        String candidate = text == null ? "" : text.toLowerCase(Locale.ROOT);
        return filter.isEmpty() || candidate.contains(filter);
    }

    /**
     * Composites the active channels from raw planes, normalizing each channel
     * with its display window and coloring it with its LUT table.
     */
    private BufferedImage renderChannels(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, int z, int t, int selectedChannel) {
        try {
            RawDataFacility raw = gateway.getFacility(RawDataFacility.class);
            // COLOR and GRAYSCALE show only the current channel (ImageJ
            // semantics); COMPOSITE sums the active channels.
            boolean singleChannelMode = state.displayMode == CompositeImage.COLOR
                    || state.displayMode == CompositeImage.GRAYSCALE;
            int onlyChannel = singleChannelMode
                    ? clamp(selectedChannel, 0, Math.max(0, state.channelCount - 1))
                    : -1;
            int width = Math.max(1, pixels.getSizeX());
            int height = Math.max(1, pixels.getSizeY());
            int[] reds = new int[width * height];
            int[] greens = new int[width * height];
            int[] blues = new int[width * height];
            boolean anyActive = false;
            for (int c = 0; c < state.channelCount; c++) {
                if (singleChannelMode && c != onlyChannel) {
                    continue;
                }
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
                    state.windowStart[c] = lo;
                    state.windowEnd[c] = hi;
                }
                byte[][] table = state.displayMode == CompositeImage.GRAYSCALE
                        ? rampFromColor(new int[] { 255, 255, 255 })
                        : (state.lutTables[c] != null
                                ? state.lutTables[c]
                                : rampFromColor(state.colors[c]));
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
                return renderChannels(gateway, context, pixels, state, z, t, selectedChannel);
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
     * Interactive render: shows the image as a virtual hyperstack (all
     * channels, Z slices, and time points fetched on demand while the gateway
     * session is open), then reuses the FigureJ viewfinder (rotatable
     * rectangle, double-click to confirm). The plane the user is looking at
     * (Z/T/C) and the adjusted display state are captured on confirmation.
     */
    private RenderOutcome interactiveRender(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, DataSource input, String previousSourceRect, int targetWidthPx, int targetHeightPx,
            double pixelWidth, String pixelUnit) {
        ImagePlus imp = buildInteractiveImage(gateway, context, pixels, state, pixelWidth, pixelUnit);
        if (imp == null) {
            return null;
        }
        // Restore a saved OMERO view; a fresh datasource (or one created for
        // another provider) opens at the server's default plane. An initialized
        // panel datasource is recognized by its omero:// file identity, which
        // the provider sets on every successful render.
        boolean hasStoredPlane = input != null
                && trim(input.getFilePath()).startsWith("omero://");
        int restoreC = clamp(hasStoredPlane ? input.getChannel() : 1, 1, Math.max(1, state.channelCount));
        int restoreZ = clamp(hasStoredPlane ? input.getSlice() : state.defaultZ + 1, 1, Math.max(1, pixels.getSizeZ()));
        int restoreT = clamp(hasStoredPlane ? input.getFrame() : state.defaultT + 1, 1, Math.max(1, pixels.getSizeT()));
        imp.setPosition(restoreC, restoreZ, restoreT);
        FigureJContentPovider figJ = new FigureJContentPovider();
        FigureJContentPovider.SelectionGeometry selection = figJ.waitForViewfinderSelection(
                imp, imp.getProcessor(), targetWidthPx, targetHeightPx, previousSourceRect, false);
        if (selection == null) {
            closeInteractiveImage(imp);
            log("OMERO provider: viewfinder canceled.");
            return null;
        }
        captureInteractiveState(imp, state);
        int z = clamp(imp.getZ() - 1, 0, Math.max(0, pixels.getSizeZ() - 1));
        int t = clamp(imp.getT() - 1, 0, Math.max(0, pixels.getSizeT() - 1));
        int c = clamp(imp.getC() - 1, 0, Math.max(0, state.channelCount - 1));
        BufferedImage transformed = figJ.transformUsingViewFinderAffine(
                figJ.captureDisplayedImage(imp), selection, targetWidthPx, targetHeightPx,
                interpolationConstant());
        if (transformed == null) {
            transformed = scaleToFill(figJ.captureDisplayedImage(imp), targetWidthPx, targetHeightPx);
        }
        closeInteractiveImage(imp);
        return new RenderOutcome(transformed, figJ.formatSourceRectCoords(selection),
                selection.xVals, selection.yVals, z, t, c);
    }

    /** ImageScience interpolation constant used by the FigureJ transform. */
    private int interpolationConstant() {
        try {
            return Class.forName("imagescience.transform.Affine").getField("BSPLINE5").getInt(null);
        } catch (Throwable ignored) {
            return 5;
        }
    }
    /** Builds the interactive image as a virtual hyperstack: planes are
     * fetched from OMERO on demand while the viewfinder window is open (the
     * gateway session is alive during the whole interactive wait). Channels
     * mode shows a composite with the stored LUTs and display windows. */
    private ImagePlus buildInteractiveImage(Gateway gateway, SecurityContext context, PixelsData pixels,
            ChannelState state, double pixelWidth, String pixelUnit) {
        try {
            RawDataFacility raw = gateway.getFacility(RawDataFacility.class);
            String pixelType = pixels.getPixelType() == null ? "uint8" : pixels.getPixelType().toLowerCase();
            OmeroVirtualStack stack = new OmeroVirtualStack(raw, context, pixels, pixelType);
            ImagePlus imp = new ImagePlus("OMERO image " + pixels.getId(), stack);
            imp.setDimensions(state.channelCount, Math.max(1, pixels.getSizeZ()), Math.max(1, pixels.getSizeT()));
            imp.setOpenAsHyperStack(true);
            imp.getCalibration().pixelWidth = pixelWidth;
            imp.getCalibration().pixelHeight = pixelWidth;
            imp.getCalibration().setUnit(pixelUnit);
            ImagePlus result = imp;
            if (state.channelCount > 1) {
                CompositeImage composite = new CompositeImage(imp, CompositeImage.COMPOSITE);
                for (int c = 0; c < state.channelCount; c++) {
                    ensureChannelWindow(imp, state, c);
                    composite.setChannelLut(lutFromState(state, c), c + 1);
                }
                // Restore the captured display mode (composite, color, or
                // grayscale) after the LUTs, matching FigureJ's
                // applyStoredCompositeDisplayState convention.
                composite.setMode(state.displayMode);
                // Apply the stored/active channel mask so a split-channel
                // panel re-opens showing only its own channel (all channels
                // active for a fresh or full view; never an all-off mask).
                // The mask is only meaningful in composite mode.
                if (state.displayMode == CompositeImage.COMPOSITE) {
                    StringBuilder channelMask = new StringBuilder(state.channelCount);
                    for (boolean active : state.active) {
                        channelMask.append(active ? "1" : "0");
                    }
                    if (channelMask.indexOf("1") < 0) {
                        for (int c = 0; c < state.channelCount; c++) {
                            channelMask.setCharAt(c, '1');
                        }
                    }
                    // Apply the mask on the CompositeImage itself (calling it
                    // on the underlying plain ImagePlus is a no-op because
                    // ImagePlus.setActiveChannels requires isComposite()).
                    composite.setActiveChannels(channelMask.toString());
                }
                composite.updateAllChannelsAndDraw();
                result = composite;
            } else {
                // Single-channel viewer: apply the
                // server LUT color ramp and display window so the browsing
                // view matches what the panel will render and capture.
                int c = clamp(imp.getC() - 1, 0, state.channelCount - 1);
                ensureChannelWindow(imp, state, c);
                imp.getProcessor().setLut(lutFromState(state, c));
                imp.getProcessor().setMinAndMax(state.windowStart[c], state.windowEnd[c]);
            }
            return result;
        } catch (Throwable ex) {
            log("OMERO provider: could not build the interactive image: " + ex.getMessage());
            return null;
        }
    }

    /** Makes sure a channel has a finite display window before building its
     * LUT; missing windows are measured from the plane at the default position
     * (fetched through the virtual stack). */
    private void ensureChannelWindow(ImagePlus imp, ChannelState state, int channel) {
        if (Double.isFinite(state.windowStart[channel]) && Double.isFinite(state.windowEnd[channel])
                && state.windowEnd[channel] > state.windowStart[channel]) {
            return;
        }
        try {
            int stackIndex = imp.getStackIndex(channel + 1, state.defaultZ + 1, state.defaultT + 1);
            ImageProcessor processor = imp.getStack().getProcessor(stackIndex);
            if (processor != null) {
                state.windowStart[channel] = processor.getMin();
                state.windowEnd[channel] = processor.getMax();
            }
        } catch (Throwable ex) {
            state.windowStart[channel] = 0.0;
            state.windowEnd[channel] = 255.0;
        }
        if (!Double.isFinite(state.windowStart[channel]) || !Double.isFinite(state.windowEnd[channel])
                || state.windowEnd[channel] <= state.windowStart[channel]) {
            state.windowStart[channel] = 0.0;
            state.windowEnd[channel] = 255.0;
        }
    }

    private static ImageProcessor toProcessor(double[][] values, int width, int height, String pixelType) {
        if ("uint8".equals(pixelType)) {
            byte[] data = new byte[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    data[y * width + x] = (byte) clampToInt(values[x][y], 0, 255);
                }
            }
            return new ByteProcessor(width, height, data);
        }
        if ("uint16".equals(pixelType)) {
            short[] data = new short[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    data[y * width + x] = (short) clampToInt(values[x][y], 0, 65535);
                }
            }
            return new ShortProcessor(width, height, data, null);
        }
        // int8, int16, int32, uint32, float, double: keep the sampled values
        // (including negatives and values wider than 16 bits) in a float
        // processor; clipping them into an unsigned byte/short processor
        // would corrupt signed and wider data.
        float[] data = new float[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                data[y * width + x] = (float) values[x][y];
            }
        }
        return new FloatProcessor(width, height, data);
    }

    /** Captures the display state the user may have adjusted in Fiji. */
    private void captureInteractiveState(ImagePlus imp, ChannelState state) {
        try {
            if (imp instanceof CompositeImage) {
                CompositeImage composite = (CompositeImage) imp;
                state.displayMode = composite.getMode();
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
                int selectedChannel = clamp(imp.getC() - 1, 0, state.channelCount - 1);
                state.windowStart[selectedChannel] = processor.getMin();
                state.windowEnd[selectedChannel] = processor.getMax();
                if (processor.getLut() != null) {
                    state.lutTables[selectedChannel] = lutToTable(processor.getLut());
                }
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
            RenderOutcome outcome, double pixelWidth, String pixelUnit) {
        DataSource metadata = input == null ? new DataSource() : input.clone();
        metadata.setDimensions(new int[] {
                Math.max(1, pixels.getSizeX()),
                Math.max(1, pixels.getSizeY()),
                Math.max(1, state.channelCount),
                Math.max(1, pixels.getSizeZ()),
                Math.max(1, pixels.getSizeT()) });
        metadata.setSlice(outcome.z + 1);
        metadata.setFrame(outcome.t + 1);
        metadata.setChannel(clamp(outcome.channel, 0, Math.max(0, state.channelCount - 1)) + 1);
        metadata.setPixelCalibration(pixelWidth, pixelUnit);
        if (outcome.xCoords != null && outcome.yCoords != null) {
            metadata.setCoords(outcome.xCoords, outcome.yCoords);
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
        metadata.setCompositeDisplayState(state.displayMode, luts, mins, maxs);
        int rangeChannel = state.displayMode == CompositeImage.COMPOSITE
                ? firstActiveChannel(state)
                : clamp(outcome.channel, 0, Math.max(0, state.channelCount - 1));
        if (Double.isFinite(mins[rangeChannel]) && Double.isFinite(maxs[rangeChannel])) {
            metadata.setDisplayRange(mins[rangeChannel], maxs[rangeChannel]);
        }
        return metadata;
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

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int clampToInt(double value, int min, int max) {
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

    private String prefGet(String key) {
        try {
            return ij.Prefs.get(key, "");
        } catch (Throwable ex) {
            return "";
        }
    }

    private void saveConnectionPreferences(String server, int port, String username, long imageId) {
        try {
            ij.Prefs.set(PREF_SERVER, trim(server));
            ij.Prefs.set(PREF_PORT, Integer.toString(port));
            ij.Prefs.set(PREF_USERNAME, trim(username));
            ij.Prefs.set(PREF_IMAGE_ID, Long.toString(imageId));
            ij.Prefs.savePreferences();
        } catch (Throwable ignored) {
            // Preference persistence is best-effort convenience only.
        }
    }
    /**
     * Fetches the OMERO metadata of an image and returns the descriptors of
     * the FigSpace Text panels to create (used by the "Import OMERO metadata"
     * right-click action). Each descriptor is a Map with "text" (the panel's
     * Markdown content), "label" (optional panel label) and "color" (optional
     * label color, e.g. the channel LUT color).
     *
     * The optional "what" entry selects which panels are returned
     * ("Tags", "Key-value pairs", "Channel names" or "All"); blank means all.
     *
     * Connection values are resolved from the supplied map with the ImageJ
     * preferences as fallback; the password comes from the session cache or
     * the connection dialog, and is never persisted.
     */
    public List<Map<String, Object>> fetchOmeroMetadata(Map<String, String> connection) {
        String server = defaultIfBlank(trim(connection.get("server")), trim(prefGet(PREF_SERVER)));
        int port = parseInt(defaultIfBlank(trim(connection.get("port")), trim(prefGet(PREF_PORT))), DEFAULT_PORT);
        String username = defaultIfBlank(trim(connection.get("username")), trim(prefGet(PREF_USERNAME)));
        long imageId = parseLong(defaultIfBlank(trim(connection.get("imageId")), trim(prefGet(PREF_IMAGE_ID))), -1L);
        if (imageId < 0 || isBlank(server) || isBlank(username)) {
            throw new IllegalStateException("An OMERO server, user name, and image ID are required.");
        }
        String password = cachedPassword(server, port, username);
        if (password == null) {
            String[] answers = promptForConnection(server, port, username, Long.toString(imageId));
            if (answers == null) {
                throw new IllegalStateException("OMERO connection canceled.");
            }
            server = answers[0];
            port = parseInt(answers[1], DEFAULT_PORT);
            username = answers[2];
            password = answers[3];
        }

        String what = trim(connection.get("what"));
        boolean wantTags = what.isEmpty() || "All".equals(what) || "Tags".equals(what);
        boolean wantKvp = what.isEmpty() || "All".equals(what) || "Key-value pairs".equals(what);
        boolean wantChannels = what.isEmpty() || "All".equals(what) || "Channel names".equals(what);

        Gateway gateway = new Gateway(new QuietLogger());
        try {
            LoginCredentials credentials = new LoginCredentials(new String[] {
                    "--omero.host=" + server,
                    "--omero.port=" + port });
            credentials.getUser().setUsername(username);
            credentials.getUser().setPassword(password);
            credentials.getServer().setHost(server);
            credentials.getServer().setPort(port);
            credentials.setApplicationName("FigSpace");

            ExperimenterData user = gateway.connect(credentials);
            if (user == null) {
                throw new IllegalStateException("OMERO login returned no user details.");
            }
            cachePassword(server, port, username, password);
            SecurityContext context = new SecurityContext(user.getGroupId());

            BrowseFacility browse = gateway.getFacility(BrowseFacility.class);
            ImageData image = browse.getImage(context, imageId);
            if (image == null) {
                throw new IllegalStateException("OMERO image " + imageId + " not found (or not accessible).");
            }
            PixelsData pixels = image.getDefaultPixels();
            ChannelState state = readChannelState(gateway, context, pixels);
            StringBuilder colorSummary = new StringBuilder();
            for (int c = 0; c < state.channelCount; c++) {
                int[] color = state.colors[c];
                if (colorSummary.length() > 0) {
                    colorSummary.append(", ");
                }
                colorSummary.append(String.format("#%02X%02X%02X", color[0], color[1], color[2]));
            }
            log("OMERO provider: channel LUT colors resolved: [" + colorSummary + "]");

            MetadataFacility metadata = gateway.getFacility(MetadataFacility.class);
            StringBuilder tagsText = new StringBuilder();
            StringBuilder kvpText = new StringBuilder();
            List<Map<String, Object>> channelPanels = new java.util.ArrayList<>();
            for (omero.gateway.model.AnnotationData annotation : metadata.getAnnotations(context, image)) {
                if (annotation instanceof omero.gateway.model.TagAnnotationData) {
                    String value = ((omero.gateway.model.TagAnnotationData) annotation).getTagValue();
                    if (value != null && !value.trim().isEmpty()) {
                        if (tagsText.length() > 0) {
                            tagsText.append("; ");
                        }
                        tagsText.append(value.trim());
                    }
                } else if (annotation instanceof omero.gateway.model.MapAnnotationData) {
                    List<String> lines = new java.util.ArrayList<>();
                    appendKvpLines((omero.gateway.model.MapAnnotationData) annotation, lines, "");
                    for (String line : lines) {
                        if (kvpText.length() > 0) {
                            kvpText.append("; ");
                        }
                        kvpText.append(line);
                    }
                }
            }
            for (omero.gateway.model.ChannelData channel : metadata.getChannelData(context, pixels.getId())) {
                String name = channel.getName();
                if (name == null || name.trim().isEmpty()) {
                    name = "Channel " + (channel.getIndex() + 1);
                }
                int c = clamp(channel.getIndex(), 0, state.channelCount - 1);
                int[] color = state.colors[c];
                Map<String, Object> panel = new LinkedHashMap<>();
                panel.put("text", "Channel " + (channel.getIndex() + 1));
                panel.put("label", name);
                panel.put("color", String.format("#%02X%02X%02X", color[0], color[1], color[2]));
                channelPanels.add(panel);
            }
            saveConnectionPreferences(server, port, username, imageId);

            List<Map<String, Object>> panels = new java.util.ArrayList<>();
            if (wantTags && tagsText.length() > 0) {
                Map<String, Object> panel = new LinkedHashMap<>();
                panel.put("text", tagsText.toString());
                panel.put("label", "Tags");
                panels.add(panel);
            }
            if (wantKvp && kvpText.length() > 0) {
                Map<String, Object> panel = new LinkedHashMap<>();
                panel.put("text", kvpText.toString());
                panel.put("label", "Key-value pairs");
                panels.add(panel);
            }
            if (wantChannels) {
                panels.addAll(channelPanels);
            }
            return panels;
        } catch (DSOutOfServiceException ex) {
            forgetPassword(server, port, username);
            throw new IllegalStateException("OMERO connection failed: " + ex.getMessage(), ex);
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IllegalStateException("OMERO metadata fetch failed: " + ex.getMessage(), ex);
        } finally {
            try {
                gateway.disconnect();
            } catch (Throwable ignored) {
                // Never propagate disconnect issues into the UI flow.
            }
        }
    }
}
