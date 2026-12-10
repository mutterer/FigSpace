package org.figspace;

import ij.IJ;
import ij.plugin.PlugIn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.WindowConstants;

import org.apposed.appose.Appose;
import org.apposed.appose.BuildException;
import org.apposed.appose.Environment;
import org.apposed.appose.Service;
import org.apposed.appose.Service.Task;
import org.apposed.appose.Service.TaskStatus;

/** Interactive OME-Zarr panel renderer backed by Vizarr and Appose. */
public class VizarrContentProvider implements FigureContentProvider, PlugIn {

    private static final String KEY_URL = "url";
    private static final String KEY_SHOW_SETTINGS = "show_settings";
    private static final String KEY_BACKGROUND_COLOR = "background_color";
    private static final String KEY_VIEW_STATE = "vizarr_view_state";
    private static final String DEFAULT_URL =
            "https://minio-dev.openmicroscopy.org/idr/v0.3/idr0062-blin-nuclearsegmentation/6001240.zarr";
    private static final String ENV_RESOURCE = "/vizarr/env/vizarr-mamba-env.yaml";
    private static final String SCRIPT_RESOURCE = "/vizarr/python/vizarr_provider.py";
    private static final Object ENV_LOCK = new Object();
    private static volatile Environment cachedEnv;

    private JDialog progressDialog;
    private JProgressBar progressBar;
    private JLabel progressStatusLabel;

    @Override
    public String getTypeName() {
        return "Vizarr Viewer";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                new ProviderProperty(KEY_URL, "URL", ProviderProperty.Type.TEXT, DEFAULT_URL),
                ApposeEnvironment.ENV_PROPERTY,
                new ProviderProperty(KEY_SHOW_SETTINGS, "Show settings", ProviderProperty.Type.CHECKBOX, "true"),
                new ProviderProperty(KEY_BACKGROUND_COLOR, "Background color", ProviderProperty.Type.COLOR, "#000000"),
                new ProviderProperty(KEY_VIEW_STATE, "View state", ProviderProperty.Type.HIDDEN, ""));
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        if (panelProperties == null || panelProperties.length < 11) {
            return new Object[] { null };
        }
        int width = positiveInt(panelProperties[5]);
        int height = positiveInt(panelProperties[6]);
        Map<String, String> properties = customProperties(panelProperties[10]);
        String url = valueOrDefault(properties.get(KEY_URL), DEFAULT_URL);
        boolean showSettings = Boolean.parseBoolean(valueOrDefault(properties.get(KEY_SHOW_SETTINGS), "true"));
        String backgroundColorHex = valueOrDefault(properties.get(KEY_BACKGROUND_COLOR), "#000000");
        Color backgroundColor = parseColor(backgroundColorHex, Color.BLACK);
        String viewState = valueOrDefault(properties.get(KEY_VIEW_STATE), "");

        try {
            Environment env = ApposeEnvironment.openExisting(properties);
            if (env == null) {
                env = environment(readResource(ENV_RESOURCE));
            }
            Map<String, Object> inputs = new HashMap<String, Object>();
            inputs.put("sourceUrl", url);
            inputs.put("viewState", viewState);
            inputs.put("showSettings", Boolean.valueOf(showSettings));
            inputs.put("panelW", Integer.valueOf(width));
            inputs.put("panelH", Integer.valueOf(height));

            try (Service python = env.python()) {
                Task task = python.task(readResource(SCRIPT_RESOURCE), inputs);
                task.start();
                task.waitFor();
                if (task.status != TaskStatus.COMPLETE) {
                    IJ.log("Fig_Space Vizarr provider failed: " + task.error);
                    return new Object[] { null };
                }
                BufferedImage image = decodePng(task.outputs.get("image_base64"));
                if (image == null) {
                    IJ.log("Fig_Space Vizarr provider returned no screenshot.");
                    return new Object[] { null };
                }
                image = centerOnTargetCanvas(image, width, height, backgroundColor);
                Map<String, String> metadata = new LinkedHashMap<String, String>();
                metadata.put(KEY_URL, url);
                metadata.put(KEY_SHOW_SETTINGS, Boolean.toString(showSettings));
                metadata.put(KEY_BACKGROUND_COLOR, backgroundColorHex);
                Object returnedState = task.outputs.get("view_state");
                if (returnedState != null && !returnedState.toString().trim().isEmpty()) {
                    metadata.put(KEY_VIEW_STATE, returnedState.toString().trim());
                }
                return new Object[] { image, "datasource:" + url, metadata };
            }
        } catch (Throwable ex) {
            IJ.log("Fig_Space Vizarr provider error: " + ex.getMessage());
            ex.printStackTrace();
            return new Object[] { null };
        }
    }

    private Environment environment(String spec) throws BuildException {
        Environment env = cachedEnv;
        if (env != null) return env;
        synchronized (ENV_LOCK) {
            if (cachedEnv == null) {
                try {
                    cachedEnv = Appose.mamba()
                            .content(spec)
                            .subscribeProgress(this::showProgress)
                            .subscribeOutput(this::showProgress)
                            .subscribeError(this::showBuildError)
                            .build();
                } finally {
                    hideProgress();
                }
            }
            return cachedEnv;
        }
    }

    private void showProgress(String message) {
        updateProgress(message, null, null, true);
    }

    private void showProgress(String message, Long current, Long maximum) {
        updateProgress(message, current, maximum, false);
    }

    private void showBuildError(String message) {
        IJ.log(message);
        updateProgress(message, null, null, true);
    }

    private void updateProgress(String message, Long current, Long maximum,
            boolean indeterminate) {
        EventQueue.invokeLater(() -> {
            if (progressDialog == null) {
                Window owner = IJ.getInstance();
                progressDialog = new JDialog(owner, "Fig Space \u2665 Appose");
                progressDialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
                JPanel progressPanel = new JPanel(new BorderLayout(0, 6));
                progressPanel.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
                progressStatusLabel = new JLabel("Building Vizarr environment");
                progressStatusLabel.setFont(new Font("SansSerif", Font.PLAIN, 14));
                progressBar = new JProgressBar(0, 100);
                progressBar.setIndeterminate(true);
                progressBar.setPreferredSize(new java.awt.Dimension(620, 20));
                progressPanel.add(progressStatusLabel, BorderLayout.NORTH);
                progressPanel.add(progressBar, BorderLayout.CENTER);
                progressDialog.getContentPane().add(progressPanel);
                progressDialog.pack();
                progressDialog.setLocationRelativeTo(owner);
                progressDialog.setVisible(true);
            }

            String status = message == null ? "" : message.trim();
            boolean numeric = current != null && maximum != null && maximum.longValue() > 0L;
            if (numeric) {
                int percent = (int) Math.max(0L, Math.min(100L,
                        Math.round(100.0 * current.longValue() / maximum.longValue())));
                progressBar.setIndeterminate(false);
                progressBar.setValue(percent);
                progressStatusLabel.setText(status.isEmpty()
                        ? "Building Vizarr environment: " + percent + "%"
                        : "Building Vizarr environment: " + status + " (" + percent + "%)");
            } else {
                progressBar.setIndeterminate(indeterminate);
                if (!status.isEmpty()) {
                    progressStatusLabel.setText("Building Vizarr environment: " + status);
                }
            }
        });
    }

    private void hideProgress() {
        EventQueue.invokeLater(() -> {
            if (progressDialog != null) {
                progressDialog.dispose();
                progressDialog = null;
                progressBar = null;
                progressStatusLabel = null;
            }
        });
    }

    private String readResource(String path) throws IOException {
        InputStream input = VizarrContentProvider.class.getResourceAsStream(path);
        if (input == null) throw new IOException("Resource not found: " + path);
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) >= 0) out.write(buffer, 0, count);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private BufferedImage decodePng(Object value) {
        if (value == null) return null;
        try {
            return ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(value.toString())));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private BufferedImage centerOnTargetCanvas(
            BufferedImage source, int targetWidth, int targetHeight, Color backgroundColor) {
        BufferedImage canvas = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = canvas.createGraphics();
        graphics.setColor(backgroundColor == null ? Color.BLACK : backgroundColor);
        graphics.fillRect(0, 0, targetWidth, targetHeight);
        int x = (targetWidth - source.getWidth()) / 2;
        int y = (targetHeight - source.getHeight()) / 2;
        graphics.drawImage(source, x, y, null);
        graphics.dispose();
        return canvas;
    }

    private Color parseColor(String value, Color fallback) {
        if (value == null) return fallback;
        String text = value.trim();
        try {
            if (text.startsWith("#")) text = text.substring(1);
            if (text.length() == 6) {
                return new Color(Integer.parseInt(text, 16));
            }
            if (text.length() == 8) {
                long rgba = Long.parseLong(text, 16);
                return new Color(
                        (int) ((rgba >> 24) & 0xff),
                        (int) ((rgba >> 16) & 0xff),
                        (int) ((rgba >> 8) & 0xff),
                        (int) (rgba & 0xff));
            }
        } catch (RuntimeException ignored) {
            // Use the provider default for malformed persisted values.
        }
        return fallback;
    }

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
        return Math.max(1, value instanceof Number ? (int) Math.round(((Number) value).doubleValue()) : 1);
    }

    private String valueOrDefault(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }

    @Override
    public void run(String arg) {
        // ServiceLoader provider entry point.
    }
}
