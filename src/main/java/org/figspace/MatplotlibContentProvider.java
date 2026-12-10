package org.figspace;

import ij.IJ;
import ij.plugin.PlugIn;

import java.awt.BorderLayout;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipException;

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

public class MatplotlibContentProvider implements FigureContentProvider, PlugIn {

    private static final String KEY_CODE = "code";
    private static final String DEFAULT_CODE =
            "import matplotlib.pyplot as plt\n"
                    + "plt.plot([1, 2, 3, 4], [1, 4, 9, 16])\n"
                    + "fs=12\n"
                    + "plt.title('My Title',fontsize=fs)\n"
                    + "plt.xlabel('Time',fontsize=fs)\n"
                    + "plt.ylabel('Intensity',fontsize=fs)\n"
                    + "plt.tick_params( labelsize=fs)\n";

    private static final String ENV_RESOURCE = "/env/fig-space-default-env.yaml";
    private static final String SCRIPT_RESOURCE = "/python/matplotlib_provider.py";

    private static final Object ENV_LOCK = new Object();
    private static volatile Environment cachedEnv;

    private JDialog progressDialog;
    private JProgressBar progressBar;
    private JLabel progressStatusLabel;

    @Override
    public String getTypeName() {
        return "Matplotlib";
    }

    @Override
    public List<ProviderProperty> getCustomProperties() {
        return Arrays.asList(
                ApposeEnvironment.ENV_PROPERTY,
                new ProviderProperty(KEY_CODE, "Code", ProviderProperty.Type.TEXTAREA, DEFAULT_CODE));
    }

    @Override
    public Object[] provide(Object[] panelProperties) {
        long started = System.nanoTime();
        debug("Render requested; thread=" + Thread.currentThread().getName());
        if (panelProperties == null || panelProperties.length < 7) {
            debug("Invalid panel properties: " + (panelProperties == null ? "null" : panelProperties.length));
            return new Object[] { null };
        }

        int panelW = toPositiveInt(panelProperties[5], 1);
        int panelH = toPositiveInt(panelProperties[6], 1);
        double figureDpi = toPositiveDouble(panelProperties.length > 4 ? panelProperties[4] : null, 300.0);
        Map<String, String> customProperties = readCustomProperties(panelProperties);
        String userCode = trimToNull(customProperties.get(KEY_CODE));
        if (userCode == null) {
            userCode = DEFAULT_CODE;
        }

        debug("Target=" + panelW + "x" + panelH + ", DPI=" + figureDpi
                + ", user code characters=" + userCode.length());
        try {
            String scriptTemplate = readTextResource(SCRIPT_RESOURCE);
            String script = scriptTemplate.replace("__USER_CODE__", indentCodeBlock(userCode, ""));

            debug("Python template characters=" + scriptTemplate.length());
            Environment env = ApposeEnvironment.openExisting(customProperties);
            if (env == null) {
                String envSpec = readTextResource(ENV_RESOURCE);
                debug("Environment specification:\n" + envSpec);
                env = getOrCreateEnvironment(envSpec);
            }
            debug("Environment ready; base=" + env.base() + ", binPaths=" + env.binPaths()
                    + ", launchArgs=" + env.launchArgs());
            Map<String, Object> inputs = new HashMap<String, Object>();
            inputs.put("figSpaceDebug", Boolean.valueOf(IJ.debugMode));
            inputs.put("panelW", Integer.valueOf(panelW));
            inputs.put("panelH", Integer.valueOf(panelH));
            inputs.put("figureDpi", Double.valueOf(figureDpi));

            // On Windows, NumPy must load on the worker's main thread before
            // Appose opens stdin; importing it first inside a task can deadlock.
            // See https://github.com/apposed/appose/issues/23.
            try (Service python = env.python().init("import numpy")) {
                // Appose protocol messages may contain the entire PNG/SVG; bound their size.
                if (IJ.debugMode) python.debug(message -> debug("Appose: " + bounded(message)));
                debug("Python service created; submitting task");
                Task task = python.task(script, inputs);
                if (IJ.debugMode) task.listen(event -> debug("Task " + task.uuid + ": "
                        + event.responseType + ", message=" + bounded(event.message)
                        + ", progress=" + event.current + "/" + event.maximum));
                try {
                    task.start();
                    debug("Task " + task.uuid + " started; waiting for completion");
                    task.waitFor();
                } finally {
                    debug("Task " + task.uuid + " status=" + task.status + ", error=" + task.error);
                    if (IJ.debugMode) {
                        debug("Python alive=" + python.isAlive());
                        for (String line : python.errorLines()) debug("Python stderr: " + bounded(line));
                        for (String line : python.invalidLines()) debug("Python non-protocol output: " + bounded(line));
                        debug("Output keys=" + task.outputs.keySet());
                        for (Map.Entry<String, Object> entry : task.outputs.entrySet()) {
                            Object value = entry.getValue();
                            debug("Output " + entry.getKey() + ": type="
                                    + (value == null ? "null" : value.getClass().getName())
                                    + ", characters=" + (value == null ? 0 : value.toString().length()));
                        }
                    }
                }

                if (task.status != TaskStatus.COMPLETE) {
                    System.err.println("Fig_Space Matplotlib provider: Python task failed: " + task.error);
                    return new Object[] { null };
                }

                Object output = task.outputs.get("image_base64");
                BufferedImage image = decodePngFromBase64(output);
                String svgFragment = extractSvgFragment(task.outputs.get("svg_fragment"));
                if (image == null) {
                    System.err.println("Fig_Space Matplotlib provider: no valid image returned from Python task.");
                    return new Object[] { null };
                }

                debug("Decoded PNG=" + image.getWidth() + "x" + image.getHeight()
                        + ", SVG characters=" + (svgFragment == null ? 0 : svgFragment.length()));
                BufferedImage sized = fitIntoTargetCanvas(image, panelW, panelH);
                debug("Returning image=" + sized.getWidth() + "x" + sized.getHeight());

                if (svgFragment != null) {
                    return new Object[] { sized, "datasource:matplotlib", "svgfragment:" + svgFragment };
                }
                return new Object[] { sized, "datasource:matplotlib" };
            }
        } catch (Throwable ex) {
            System.err.println("Fig_Space Matplotlib provider error: " + ex.getMessage());
            ex.printStackTrace();
            if (IJ.debugMode) {
                java.io.StringWriter trace = new java.io.StringWriter();
                ex.printStackTrace(new java.io.PrintWriter(trace));
                debug("Render failed:\n" + trace);
            }
            return new Object[] { null };
        } finally {
            debug("Render finished after " + ((System.nanoTime() - started) / 1000000L) + " ms");
        }
    }

    private static void debug(String message) {
        if (IJ.debugMode) IJ.log("[Fig_Space Matplotlib][" + Thread.currentThread().getName() + "] " + message);
    }

    private static String bounded(String message) {
        if (message == null || message.length() <= 2000) return message;
        return message.substring(0, 2000) + " ... [truncated; " + message.length() + " characters]";
    }

    @Override
    public void run(String arg) {
        // Provider entry point for ImageJ.
    }

    private Environment getOrCreateEnvironment(String envSpec) throws BuildException {
        debug("Environment requested; cached=" + (cachedEnv != null));
        Environment env = cachedEnv;
        if (env != null) {
            return env;
        }

        debug("Waiting for environment build lock");
        synchronized (ENV_LOCK) {
            debug("Environment build lock acquired");
            env = cachedEnv;
            if (env == null) {
                try {
                    debug("Building managed environment; OS=" + System.getProperty("os.name")
                            + ", architecture=" + System.getProperty("os.arch")
                            + ", Java=" + System.getProperty("java.version"));
                    env = Appose
                            .mamba()
                            .content(envSpec)
                            .subscribeProgress(this::showProgress)
                            .subscribeOutput(this::showProgress)
                            .subscribeError(this::showBuildError)
                            .build();
                    cachedEnv = env;
                } finally {
                    hideProgress();
                }
            }
            return env;
        }
    }

    private void showProgress(String message) {
        debug("Build output: " + message);
        updateProgress(message, null, null, true);
    }

    private void showProgress(String message, Long current, Long maximum) {
        debug("Build progress: " + message + " " + current + "/" + maximum);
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
                progressDialog = new JDialog(owner, "Fig Space ♥ Appose");
                progressDialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
                JPanel progressPanel = new JPanel(new BorderLayout(0, 6));
                progressPanel.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
                progressStatusLabel = new JLabel("Building Matplotlib Python environment");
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
            boolean hasNumericProgress = current != null && maximum != null && maximum.longValue() > 0L;
            if (hasNumericProgress) {
                int percent = (int) Math.max(0L, Math.min(100L,
                        Math.round(100.0 * current.longValue() / maximum.longValue())));
                progressBar.setIndeterminate(false);
                progressBar.setValue(percent);
                progressStatusLabel.setText(status.isEmpty()
                        ? "Building Matplotlib environment: " + percent + "%"
                        : "Building Matplotlib environment: " + status + " (" + percent + "%)");
            } else {
                progressBar.setIndeterminate(indeterminate);
                if (!status.isEmpty()) {
                    progressStatusLabel.setText("Building Matplotlib environment: " + status);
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

    private BufferedImage decodePngFromBase64(Object output) {
        if (output == null) {
            debug("PNG output is missing/null");
            return null;
        }

        String base64 = output.toString().trim();
        debug("PNG base64 characters=" + base64.length());
        if (base64.isEmpty()) {
            debug("PNG output is empty");
            return null;
        }

        try {
            byte[] bytes = Base64.getDecoder().decode(base64);
            debug("Decoded PNG bytes=" + bytes.length);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) debug("ImageIO found no reader for returned bytes");
            return image;
        } catch (IOException | IllegalArgumentException ex) {
            debug("PNG decode failed: " + ex);
            return null;
        }
    }

    private String extractSvgFragment(Object output) {
        if (output == null) {
            return null;
        }
        String svg = output.toString();
        if (svg == null) {
            return null;
        }
        String trimmed = svg.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed;
    }

    private BufferedImage fitIntoTargetCanvas(BufferedImage source, int targetW, int targetH) {
        if (source == null) {
            return null;
        }
        if (source.getWidth() == targetW && source.getHeight() == targetH) {
            return source;
        }

        double scale = Math.min((double) targetW / Math.max(1, source.getWidth()),
                (double) targetH / Math.max(1, source.getHeight()));
        int drawW = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int drawH = Math.max(1, (int) Math.round(source.getHeight() * scale));
        int x = (targetW - drawW) / 2;
        int y = (targetH - drawH) / 2;

        BufferedImage out = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = out.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.drawImage(source, x, y, drawW, drawH, null);
        g2.dispose();
        return out;
    }

    private String readTextResource(String resourcePath) throws IOException {
        IOException lastError = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            InputStream in = MatplotlibContentProvider.class.getResourceAsStream(resourcePath);
            if (in == null) {
                throw new IOException("Resource not found: " + resourcePath);
            }

            try (InputStream stream = in) {
                byte[] bytes = new byte[8192];
                int read;
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                while ((read = stream.read(bytes)) >= 0) {
                    out.write(bytes, 0, read);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (ZipException ex) {
                lastError = ex;
            } catch (IOException ex) {
                // Retry only transient archive read failures; propagate others immediately.
                String message = ex.getMessage();
                boolean transientArchiveRead = message != null
                        && message.toLowerCase(java.util.Locale.ROOT).contains("invalid loc header");
                if (!transientArchiveRead) {
                    throw ex;
                }
                lastError = ex;
            }

            if (attempt < 3) {
                try {
                    Thread.sleep(40L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while loading resource: " + resourcePath, ie);
                }
            }
        }

        throw new IOException("Failed to read resource after retries: " + resourcePath, lastError);
    }

    private String indentCodeBlock(String code, String indent) {
        String normalized = code.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            sb.append(indent).append(lines[i]);
            if (i < lines.length - 1) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private Map<String, String> readCustomProperties(Object[] panelProperties) {
        if (panelProperties.length <= 10 || !(panelProperties[10] instanceof Map)) {
            return new LinkedHashMap<String, String>();
        }

        Map<?, ?> raw = (Map<?, ?>) panelProperties[10];
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            out.put(entry.getKey().toString(), entry.getValue().toString());
        }
        return out;
    }

    private int toPositiveInt(Object value, int fallback) {
        if (value instanceof Number) {
            return Math.max(1, (int) Math.round(((Number) value).doubleValue()));
        }
        if (value != null) {
            try {
                return Math.max(1, (int) Math.round(Double.parseDouble(value.toString().trim())));
            } catch (NumberFormatException ignored) {
                // Ignore and use fallback.
            }
        }
        return Math.max(1, fallback);
    }

    private double toPositiveDouble(Object value, double fallback) {
        if (value instanceof Number) {
            return Math.max(1.0, ((Number) value).doubleValue());
        }
        if (value != null) {
            try {
                return Math.max(1.0, Double.parseDouble(value.toString().trim()));
            } catch (NumberFormatException ignored) {
                // Ignore and use fallback.
            }
        }
        return Math.max(1.0, fallback);
    }

    private String trimToNull(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : text;
    }
}
