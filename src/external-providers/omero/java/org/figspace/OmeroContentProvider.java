package org.figspace;

import ij.IJ;
import ij.ImagePlus;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.ShortProcessor;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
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

import omero.api.ThumbnailStorePrx;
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
 * POC scope: loads a single image (by OMERO image ID) at render time using the
 * OMERO Java gateway bundled with the OMERO.imagej plugin (omero_ij-*-all.jar).
 * Two render modes are supported:
 * <ul>
 *   <li>Thumbnail: server-side render honoring the image's saved rendering
 *       settings (channel LUTs and display ranges as shown in OMERO viewers).
 *       Resolution is limited by the server thumbnail size.</li>
 *   <li>Raw plane: full-resolution read of one Z/T/C plane, contrast stretched
 *       to the data min/max. Rendering settings/LUTs are not applied.</li>
 * </ul>
 */
public class OmeroContentProvider implements FigureContentProvider {

    private static final String KEY_SERVER = "server";
    private static final String KEY_PORT = "port";
    private static final String KEY_USERNAME = "username";
    private static final String KEY_IMAGE_ID = "imageId";
    private static final String KEY_MODE = "mode";
    private static final String KEY_MAX_SIZE = "maxSizePx";
    private static final String KEY_Z = "zSlice";
    private static final String KEY_T = "tFrame";
    private static final String KEY_C = "channel";

    private static final String MODE_THUMBNAIL = "Thumbnail (rendering settings)";
    private static final String MODE_RAW = "Raw plane (full resolution)";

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

    @Override
    public String getTypeName() {
        return "OMERO";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(KEY_SERVER, "OMERO server", ProviderProperty.Type.TEXT,
                        DEFAULT_SERVER),
                new ProviderProperty(KEY_PORT, "Port", ProviderProperty.Type.TEXT, Integer.toString(DEFAULT_PORT)),
                new ProviderProperty(KEY_USERNAME, "User name", ProviderProperty.Type.TEXT, DEFAULT_USERNAME),
                new ProviderProperty(KEY_IMAGE_ID, "Image ID", ProviderProperty.Type.TEXT, DEFAULT_IMAGE_ID),
                new ProviderProperty(KEY_MODE, "Mode", ProviderProperty.Type.SELECT, MODE_THUMBNAIL,
                        Arrays.asList(MODE_THUMBNAIL, MODE_RAW)),
                new ProviderProperty(KEY_MAX_SIZE, "Thumbnail max side (px)", ProviderProperty.Type.TEXT,
                        Integer.toString(DEFAULT_MAX_THUMBNAIL)),
                new ProviderProperty(KEY_Z, "Z slice (raw mode)", ProviderProperty.Type.TEXT, ""),
                new ProviderProperty(KEY_T, "T frame (raw mode)", ProviderProperty.Type.TEXT, ""),
                new ProviderProperty(KEY_C, "Channel (raw mode)", ProviderProperty.Type.TEXT, ""));
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length < 7) {
            return new Object[] { null };
        }
        int targetWidthPx = toPositiveInt(panelProperties[5], 1);
        int targetHeightPx = toPositiveInt(panelProperties[6], 1);
        Map<String, String> props = extractCustomProperties(panelProperties);

        String server = defaultIfBlank(trim(props.get(KEY_SERVER)), DEFAULT_SERVER);
        int port = parseInt(props.get(KEY_PORT), DEFAULT_PORT);
        String username = defaultIfBlank(trim(props.get(KEY_USERNAME)), DEFAULT_USERNAME);
        String imageIdText = defaultIfBlank(trim(props.get(KEY_IMAGE_ID)), DEFAULT_IMAGE_ID);
        boolean useThumbnail = !MODE_RAW.equals(trim(props.get(KEY_MODE)));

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

            BufferedImage rendered = null;
            if (useThumbnail) {
                rendered = renderThumbnail(gateway, context, pixels, parseMaxSize(props));
                if (rendered == null) {
                    log("OMERO provider: thumbnail render failed, falling back to raw plane.");
                }
            }
            if (rendered == null) {
                rendered = renderRawPlane(gateway, context, pixels, props);
            }
            if (rendered == null) {
                log("OMERO provider: unable to render image " + imageId + ".");
                return new Object[] { null };
            }

            BufferedImage scaled = scaleToFill(rendered, targetWidthPx, targetHeightPx);
            String datasource = "datasource:omero://" + server + ":" + port + "/image=" + imageId;
            // Store the connection values that were actually used back into the
            // panel properties (never the password). Re-renders such as
            // double-click then reuse them without showing the dialog again.
            Map<String, String> appliedSettings = new LinkedHashMap<>();
            appliedSettings.put(KEY_SERVER, server);
            appliedSettings.put(KEY_PORT, Integer.toString(port));
            appliedSettings.put(KEY_USERNAME, username);
            appliedSettings.put(KEY_IMAGE_ID, Long.toString(imageId));
            return new Object[] { scaled, datasource, appliedSettings };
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

    /**
     * Renders through the server thumbnail service, which applies the image's
     * saved rendering settings (LUTs and display ranges).
     */
    private BufferedImage renderThumbnail(Gateway gateway, SecurityContext context, PixelsData pixels, int maxSize) {
        ThumbnailStorePrx store = null;
        try {
            store = gateway.getThumbnailService(context);
            if (!store.setPixelsId(pixels.getId())) {
                log("OMERO provider: server refused thumbnail for pixels " + pixels.getId() + ".");
                return null;
            }
            byte[] jpeg = store.getThumbnailByLongestSide(omero.rtypes.rint(maxSize));
            if (jpeg == null || jpeg.length == 0) {
                return null;
            }
            return javax.imageio.ImageIO.read(new ByteArrayInputStream(jpeg));
        } catch (Throwable ex) {
            log("OMERO provider: thumbnail fetch failed: " + ex.getMessage());
            return null;
        } finally {
            if (store != null) {
                try {
                    gateway.closeService(context, store);
                } catch (Throwable ignored) {
                    // The gateway disconnect below releases the session anyway.
                }
            }
        }
    }

    /**
     * Reads a full-resolution plane and renders it without OMERO rendering
     * settings. RGB images (uint8 with 3-4 channels) are composited from their
     * first three channels; other images render a single channel.
     */
    private BufferedImage renderRawPlane(Gateway gateway, SecurityContext context, PixelsData pixels,
            Map<String, String> props) {
        try {
            RawDataFacility raw = gateway.getFacility(RawDataFacility.class);
            int sizeX = Math.max(1, pixels.getSizeX());
            int sizeY = Math.max(1, pixels.getSizeY());
            String pixelType = pixels.getPixelType() == null ? "uint8" : pixels.getPixelType().toLowerCase();
            boolean rgb = ("uint8".equals(pixelType)) && (pixels.getSizeC() == 3 || pixels.getSizeC() == 4);

            int z = clamp(parseInt(props.get(KEY_Z), 0), 0, pixels.getSizeZ() - 1);
            int t = clamp(parseInt(props.get(KEY_T), 0), 0, pixels.getSizeT() - 1);

            if (rgb) {
                int[] rgbPixels = new int[sizeX * sizeY];
                for (int c = 0; c < 3; c++) {
                    Plane2D plane = raw.getPlane(context, pixels, z, t, c);
                    if (plane == null) {
                        return null;
                    }
                    double[][] values = plane.getPixelValues();
                    int shift = 16 - 8 * c; // c0 red, c1 green, c2 blue
                    for (int y = 0; y < sizeY; y++) {
                        for (int x = 0; x < sizeX; x++) {
                            int value = clampToInt(values[x][y], 0, 255);
                            rgbPixels[y * sizeX + x] |= value << shift;
                        }
                    }
                }
                return new ColorProcessor(sizeX, sizeY, rgbPixels).getBufferedImage();
            }

            int c = clamp(parseInt(props.get(KEY_C), 0), 0, pixels.getSizeC() - 1);
            Plane2D plane = raw.getPlane(context, pixels, z, t, c);
            if (plane == null) {
                return null;
            }
            double[][] values = plane.getPixelValues();

            ImageProcessor processor;
            if ("uint8".equals(pixelType)) {
                byte[] data = new byte[sizeX * sizeY];
                for (int y = 0; y < sizeY; y++) {
                    for (int x = 0; x < sizeX; x++) {
                        data[y * sizeX + x] = (byte) clampToInt(values[x][y], 0, 255);
                    }
                }
                processor = new ByteProcessor(sizeX, sizeY, data);
            } else if ("uint16".equals(pixelType) || "int16".equals(pixelType)) {
                short[] data = new short[sizeX * sizeY];
                double min = Double.POSITIVE_INFINITY;
                double max = Double.NEGATIVE_INFINITY;
                for (int y = 0; y < sizeY; y++) {
                    for (int x = 0; x < sizeX; x++) {
                        double value = values[x][y];
                        data[y * sizeX + x] = (short) clampToInt(value, Short.MIN_VALUE, 65535);
                        min = Math.min(min, value);
                        max = Math.max(max, value);
                    }
                }
                processor = new ShortProcessor(sizeX, sizeY, data, null);
                processor.setMinAndMax(min, max);
            } else {
                float[] data = new float[sizeX * sizeY];
                double min = Double.POSITIVE_INFINITY;
                double max = Double.NEGATIVE_INFINITY;
                for (int y = 0; y < sizeY; y++) {
                    for (int x = 0; x < sizeX; x++) {
                        double value = values[x][y];
                        data[y * sizeX + x] = (float) value;
                        min = Math.min(min, value);
                        max = Math.max(max, value);
                    }
                }
                processor = new FloatProcessor(sizeX, sizeY, data);
                processor.setMinAndMax(min, max);
            }

            ImagePlus rendered = new ImagePlus("OMERO image " + pixels.getId(), processor);
            return rendered.getBufferedImage();
        } catch (Throwable ex) {
            log("OMERO provider: raw plane fetch failed: " + ex.getMessage());
            return null;
        }
    }

    /**
     * Asks for the minimal connection details when the panel properties do not
     * carry them yet. Values entered here are used for this render only and are
     * not persisted.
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

    private int parseMaxSize(Map<String, String> props) {
        int requested = parseInt(props.get(KEY_MAX_SIZE), DEFAULT_MAX_THUMBNAIL);
        return clamp(requested, 16, 8192);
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
}
