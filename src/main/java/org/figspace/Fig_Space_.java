package org.figspace;

import ij.gui.TextRoi;
import ij.gui.Toolbar;
import ij.plugin.PlugIn;

import java.awt.BorderLayout;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.Dimension;
import java.awt.Desktop;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

import javax.swing.JFileChooser;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JColorChooser;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JFrame;
import javax.swing.JLayeredPane;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JMenu;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToolBar;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.event.ChangeListener;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.JTextComponent;

import javax.imageio.ImageIO;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public class Fig_Space_ implements PlugIn {

    public static final String VERSION = "0.3.1";
    private static final String ASPECT_RATIO_LOCK_PROPERTY = "figspace.aspectRatioLocked";
    private static final int FRAME_WIDTH = 1300;
    private static final int FRAME_HEIGHT = 850;
    private static final String GUIDE_ITEM_TYPE = "guide";
    private static final String FIGUREJ_PANEL_TYPE = "FigureJ Panel Selection";
    private static final String OMERO_PANEL_TYPE = "OMERO";
    private static final String PAGE_ITEM_TYPE = PageContentProvider.TYPE_NAME;
    private static final String SOURCE_FILE_PROPERTY_KEY = "sourceFile";
    private static final String INTERPOLATION_PROPERTY_KEY = "interpolation";
    private static final String SCALEBAR_SIZE_PROPERTY_KEY = "scalebar_size";
    private static final String SCALEBAR_OFFSET_X_PROPERTY_KEY = "_scalebar_offset_x_mm";
    private static final String SCALEBAR_OFFSET_Y_PROPERTY_KEY = "_scalebar_offset_y_mm";
    private static final String SCALEBAR_COLOR_PROPERTY_KEY = "_scalebar_color_hex";
    private static final String REGION_POINTS = "_sourceRegionPoints";
    private static final String REGION_COLOR = "_sourceRegionColor";
    private static final String REGION_WIDTH = "_sourceRegionWidthMm";

    private static final String REGION_LIST = "_sourceRegions";

    // Provider load failures are logged once per name: discovery runs several
    // times (one pass per class loader) and a permanently missing optional
    // dependency would otherwise repeat the same line on every pass.
    private static final java.util.Set<String> LOGGED_PROVIDER_FAILURES =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static ArrayList<Map<String, String>> readSourceRegions(Map<String, String> properties) {
        ArrayList<Map<String, String>> regions = new ArrayList<>();
        String encoded = properties.get(REGION_LIST);
        if (encoded == null) {
            if (sourceRegionPoints(properties) != null) {
                Map<String, String> region = new LinkedHashMap<>();
                region.put(REGION_POINTS, properties.get(REGION_POINTS));
                region.put(REGION_COLOR, properties.get(REGION_COLOR));
                region.put(REGION_WIDTH, properties.get(REGION_WIDTH));
                regions.add(region);
            }
            return regions;
        }
        for (String entry : encoded.split("\\|")) {
            String[] fields = entry.split("~");
            if (fields.length != 3) continue;
            Map<String, String> region = new LinkedHashMap<>();
            region.put(REGION_POINTS, fields[0]);
            region.put(REGION_COLOR, fields[1]);
            region.put(REGION_WIDTH, fields[2]);
            try {
                double width = Double.parseDouble(fields[2]);
                Color.decode(fields[1]);
                if (sourceRegionPoints(region) != null && Double.isFinite(width) && width > 0)
                    regions.add(region);
            } catch (IllegalArgumentException ignored) {
                // Ignore malformed saved overlays.
            }
        }
        return regions;
    }

    // Coordinates are fractions of the panel size, independent of canvas position/zoom.
    private static double[][] sourceRegionPoints(Map<String, String> properties) {
        String raw = properties.get(REGION_POINTS);
        if (raw == null) return null;
        String[] points = raw.split(";");
        if (points.length != 4) return null;
        double[][] result = new double[2][4];
        try {
            for (int i = 0; i < 4; i++) {
                String[] xy = points[i].split(",");
                if (xy.length != 2) return null;
                for (int j = 0; j < 2; j++) {
                    result[j][i] = Double.parseDouble(xy[j]);
                    if (!Double.isFinite(result[j][i])) return null;
                }
            }
        } catch (NumberFormatException ex) {
            return null;
        }
        return result;
    }

    private static volatile FigSpaceFrame activeFrame;

    public static String addPanel(String x, String y, String w, String h) {
        double xMm = parseCallDouble(x, "x");
        double yMm = parseCallDouble(y, "y");
        double widthMm = parseCallDouble(w, "w");
        double heightMm = parseCallDouble(h, "h");
        return Integer.toString(addPanel(xMm, yMm, widthMm, heightMm));
    }

    public static int addPanel(double xMm, double yMm, double widthMm, double heightMm) {
        final int[] createdId = new int[] { 0 };
        Runnable task = () -> {
            FigSpaceFrame frame = ensureActiveFrame();
            createdId[0] = frame.createRectFromExternalCall(xMm, yMm, widthMm, heightMm);
        };

        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(task);
            } catch (Exception ex) {
                throw new IllegalStateException("Could not create rectangle", ex);
            }
        }
        return createdId[0];
    }

    /** Adds a page 5 mm right of the last page, or an A4 page at the origin. */
    public static String addPage() {
        final int[] createdId = new int[] { 0 };
        Runnable task = () -> {
            FigSpaceFrame frame = ensureActiveFrame();
            double x = 0.0, y = 0.0, width = 210.0, height = 297.0;
            for (int i = frame.canvas.figurePanels.size() - 1; i >= 0; i--) {
                InfiniteCanvas.FigurePanelItem panel = frame.canvas.figurePanels.get(i);
                if (frame.canvas.isPage(panel)) {
                    x = panel.xMm + panel.widthMm + 5.0;
                    y = panel.yMm;
                    width = panel.widthMm;
                    height = panel.heightMm;
                    break;
                }
            }
            createdId[0] = frame.createRectFromExternalCall(x, y, width, height);
            frame.canvas.setSelectedFigurePanelType(PageContentProvider.TYPE_NAME);
        };

        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(task);
            } catch (Exception ex) {
                throw new IllegalStateException("Could not create page", ex);
            }
        }
        return Integer.toString(createdId[0]);
    }

    /** Creates a Page panel with position and size in millimetres. */
    public static String addPage(String x, String y, String w, String h) {
        return Integer.toString(addPage(parseCallDouble(x, "x"), parseCallDouble(y, "y"),
                parseCallDouble(w, "w"), parseCallDouble(h, "h")));
    }

    public static int addPage(double xMm, double yMm, double widthMm, double heightMm) {
        final int[] createdId = new int[] { 0 };
        Runnable task = () -> {
            FigSpaceFrame frame = ensureActiveFrame();
            createdId[0] = frame.createRectFromExternalCall(xMm, yMm, widthMm, heightMm);
            frame.canvas.setSelectedFigurePanelType(PageContentProvider.TYPE_NAME);
        };

        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(task);
            } catch (Exception ex) {
                throw new IllegalStateException("Could not create page", ex);
            }
        }
        return createdId[0];
    }

    /** Creates a text panel fitted to the Markdown content, at a position in millimetres. */
    public static String addText(String x, String y, String mdtext) {
        return Integer.toString(addText(parseCallDouble(x, "x"), parseCallDouble(y, "y"), mdtext));
    }

    public static int addText(double xMm, double yMm, String mdtext) {
        return addTextPanel(xMm, yMm, 1.0, 1.0, mdtext, true);
    }

    /** Creates a text panel flowing into the supplied rectangle, in millimetres. */
    public static String addText(String x, String y, String w, String h, String mdtext) {
        return Integer.toString(addText(parseCallDouble(x, "x"), parseCallDouble(y, "y"),
                parseCallDouble(w, "w"), parseCallDouble(h, "h"), mdtext));
    }

    public static int addText(double xMm, double yMm, double widthMm, double heightMm, String mdtext) {
        return addTextPanel(xMm, yMm, widthMm, heightMm, mdtext, false);
    }

    private static int addTextPanel(double xMm, double yMm, double widthMm, double heightMm,
            String mdtext, boolean autoSize) {
        final int[] createdId = new int[] { 0 };
        Runnable task = () -> {
            FigSpaceFrame frame = ensureActiveFrame();
            if (autoSize) {
                double dpi = frame.parsePositiveOrDefault(frame.figureDpiField.getText(), FigSpaceFrame.DEFAULT_FIGURE_DPI);
                Map<String, String> properties = TextContentProvider.captureFont();
                properties.put(TextContentProvider.TEXT, mdtext == null ? "" : mdtext);
                Object[] output = new TextContentProvider().provideAutoSized(new Object[] {
                        xMm, yMm, 1.0, 1.0, dpi, 1, 1, TextContentProvider.TYPE_NAME,
                        null, null, properties });
                BufferedImage image = (BufferedImage) output[0];
                createdId[0] = frame.createRectFromExternalCall(xMm, yMm,
                        image.getWidth() * 25.4 / dpi, image.getHeight() * 25.4 / dpi);
                frame.canvas.setSelectedFigurePanelType(TextContentProvider.TYPE_NAME);
                InfiniteCanvas.FigurePanelItem panel = frame.canvas.selectedFigurePanel;
                panel.customProperties.putAll(properties);
                panel.imageContent = image;
                panel.svgFragment = output[1].toString().substring("svgfragment:".length());
                panel.renderedImageWidthPx = image.getWidth();
                panel.renderedImageHeightPx = image.getHeight();
                frame.canvas.notifySelectionChanged();
                frame.canvas.repaint();
            } else {
                createdId[0] = frame.createRectFromExternalCall(xMm, yMm, widthMm, heightMm);
                frame.canvas.setSelectedFigurePanelType(TextContentProvider.TYPE_NAME);
                frame.canvas.setSelectedFigurePanelCustomProperty(TextContentProvider.TEXT, mdtext);
                frame.renderFigurePanelByItemId(createdId[0], true);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(task);
            } catch (Exception ex) {
                throw new IllegalStateException("Could not create text panel", ex);
            }
        }
        return createdId[0];
    }

    public static String getPanelIds() {
        final String[] panelIds = new String[] { "" };
        Runnable task = () -> {
            FigSpaceFrame frame = activeFrame;
            if (frame != null && frame.isDisplayable()) {
                panelIds[0] = frame.canvas.getPanelIdsString();
            }
        };

        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(task);
            } catch (Exception ex) {
                throw new IllegalStateException("Could not read panel IDs", ex);
            }
        }
        return panelIds[0];
    }

    public static String getPanelBounds(String id) {
        if (id == null || id.trim().isEmpty()) {
            return "";
        }
        try {
            return getPanelBounds(Integer.parseInt(id.trim()));
        } catch (NumberFormatException ex) {
            return "";
        }
    }

    public static String getPanelBounds(int id) {
        final String[] bounds = new String[] { "" };
        Runnable task = () -> {
            FigSpaceFrame frame = activeFrame;
            if (frame != null && frame.isDisplayable()) {
                bounds[0] = frame.canvas.getPanelBoundsCsv(id);
            }
        };

        if (SwingUtilities.isEventDispatchThread()) {
            task.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(task);
            } catch (Exception ex) {
                throw new IllegalStateException("Could not read panel bounds", ex);
            }
        }
        return bounds[0];
    }

    public static void adjustPanel(String id, String x, String y, String w, String h) {
        macroCommand("adjustPanel", () -> adjustPanel(parsePanelId(id), parseCallDouble(x, "x"),
                parseCallDouble(y, "y"), parseCallDouble(w, "w"), parseCallDouble(h, "h")));
    }

    public static void adjustPanel(int id, double xMm, double yMm, double widthMm, double heightMm) {
        figureCommand("adjustPanel", frame -> {
            if (!Double.isFinite(xMm) || !Double.isFinite(yMm) || !Double.isFinite(widthMm)
                    || !Double.isFinite(heightMm) || widthMm <= 0 || heightMm <= 0)
                throw new IllegalArgumentException("Expected finite coordinates and positive width and height");
            requireCommandSuccess(frame.canvas.adjustPanelByItemId(id, xMm, yMm, widthMm, heightMm),
                    "Panel " + id + " was not found or could not be adjusted");
        });
    }

    public static void setPanelLabel(String id, String label) {
        macroCommand("setPanelLabel", () -> setPanelLabel(parsePanelId(id), label));
    }

    public static void setPanelLabel(int id, String label) {
        figureCommand("setPanelLabel", frame -> requireCommandSuccess(
                frame.canvas.setPanelLabelByItemId(id, label), "Panel " + id + " was not found"));
    }

    /** Clears the active figure without prompting, preserving figscript tabs. */
    public static void clearFigure() {
        figureCommand("clearFigure", FigSpaceFrame::clearFigureContents);
    }

    /** Exports the active figure to the supplied SVG path without prompting. */
    public static void exportFigure(String svgpath) {
        figureCommand("exportFigure", frame -> {
            if (svgpath == null || svgpath.trim().isEmpty())
                throw new IllegalArgumentException("An SVG file path is required");
            try {
                requireCommandSuccess(frame.exportFigureToSvg(new File(svgpath)), "SVG export failed");
            } catch (java.io.IOException ex) {
                throw new IllegalStateException("Could not write SVG: " + ex.getMessage(), ex);
            }
        });
    }

    public static void resetView() {
        figureCommand("resetView", FigSpaceFrame::resetViewToOrigin);
    }

    /** Fits the viewport to one panel or page, using Reset View's margins. */
    public static void setView(String id) {
        macroCommand("setView", () -> setView(parsePanelId(id)));
    }

    public static void setView(int id) {
        setView(id, false);
    }

    public static void setView(String id, String easing) {
        macroCommand("setView", () -> {
            String value = easing == null ? "" : easing.trim();
            boolean animate;
            if ("true".equalsIgnoreCase(value) || "1".equals(value) || "1.0".equals(value)) animate = true;
            else if ("false".equalsIgnoreCase(value) || "0".equals(value) || "0.0".equals(value)) animate = false;
            else throw new IllegalArgumentException("Easing must be true or false");
            setView(parsePanelId(id), animate);
        });
    }

    public static void setView(int id, boolean easing) {
        final java.util.concurrent.CompletableFuture<Void> finished = new java.util.concurrent.CompletableFuture<>();
        figureCommand("setView", frame -> {
            if (id == 0) {
                frame.canvas.fitAllFigurePanelsInViewport(frame.scrollPane.getViewport(), easing,
                        () -> finished.complete(null));
                return;
            }
            InfiniteCanvas.FigurePanelItem panel = frame.canvas.findFigurePanelByItemId(id);
            if (panel == null) throw new IllegalArgumentException("Panel or page " + id + " was not found");
            frame.canvas.fitBoundsInViewport(frame.scrollPane.getViewport(), panel.xMm, panel.yMm,
                    panel.xMm + panel.widthMm, panel.yMm + panel.heightMm, easing, () -> finished.complete(null));
        });
        // Macro threads wait so consecutive setView calls animate in sequence; Swing remains responsive.
        if (!SwingUtilities.isEventDispatchThread()) finished.join();
    }

    public static void assignImage(String id) {
        macroCommand("assignImage", () -> {
            int panelId = parsePanelId(id);
            figureCommand("assignImage", frame -> requireCommandSuccess(
                    frame.assignActiveImageToPanel(panelId),
                    "Could not assign the active image to panel " + panelId
                            + ". Check the panel ID and that an ImageJ image is open"));
        });
    }

    public static void assignImage(String id, String filepath) {
        macroCommand("assignImage", () -> assignImage(parsePanelId(id), filepath));
    }

    public static void assignImage(int id, String filepath) {
        figureCommand("assignImage", frame -> requireCommandSuccess(frame.assignImageToPanel(id, filepath),
                "Could not assign the image file to panel " + id + ". Check the panel ID and file path"));
    }

    public static void setLabelFont(String fontName, String fontSize, String fontStyle) {
        macroCommand("setLabelFont", () -> {
            String name = fontName == null || fontName.trim().isEmpty() ? "SansSerif" : fontName.trim();
            int size;
            try {
                size = Integer.parseInt(fontSize == null ? "" : fontSize.trim());
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Font size must be a positive integer");
            }
            if (size <= 0) throw new IllegalArgumentException("Font size must be a positive integer");
            String styleText = fontStyle == null ? "" : fontStyle.trim().toLowerCase(Locale.US);
            int style = Font.PLAIN;
            if (styleText.contains("bold")) style |= Font.BOLD;
            if (styleText.contains("italic")) style |= Font.ITALIC;
            TextRoi.setFont(name, size, style, true);
        });
    }

    private static int parsePanelId(String id) {
        try {
            return Integer.parseInt(id == null ? "" : id.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid panel ID: " + id);
        }
    }

    private static void requireCommandSuccess(boolean success, String message) {
        if (!success) throw new IllegalArgumentException(message);
    }

    private static void figureCommand(String name, java.util.function.Consumer<FigSpaceFrame> command) {
        macroCommand(name, () -> {
            Runnable task = () -> {
                FigSpaceFrame frame = activeFrame;
                if (frame == null || !frame.isDisplayable())
                    throw new IllegalStateException("No active figure");
                command.accept(frame);
            };
            if (SwingUtilities.isEventDispatchThread()) task.run();
            else {
                try {
                    SwingUtilities.invokeAndWait(task);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Operation interrupted", ex);
                } catch (java.lang.reflect.InvocationTargetException ex) {
                    Throwable cause = ex.getCause();
                    throw new IllegalStateException(cause.getMessage(), cause);
                }
            }
        });
    }

    private static final ThreadLocal<Boolean> IN_MACRO_COMMAND = new ThreadLocal<>();

    private static void macroCommand(String name, Runnable command) {
        if (Boolean.TRUE.equals(IN_MACRO_COMMAND.get())) {
            command.run();
            return;
        }
        IN_MACRO_COMMAND.set(true);
        try {
            command.run();
        } catch (RuntimeException ex) {
            // Report on the calling macro thread, after any Swing work has completed.
            ij.macro.Interpreter interpreter = ij.macro.Interpreter.getInstance();
            if (interpreter != null) {
                interpreter.abort("FigSpace " + name + ": " + ex.getMessage());
            } else {
                throw ex;
            }
        } finally {
            IN_MACRO_COMMAND.remove();
        }
    }

    private static FigSpaceFrame ensureActiveFrame() {
        FigSpaceFrame frame = activeFrame;
        if (frame == null || !frame.isDisplayable()) {
            frame = new FigSpaceFrame();
            frame.setVisible(true);
            activeFrame = frame;
        }
        if (!frame.isVisible()) {
            frame.setVisible(true);
        }
        return frame;
    }

    private static double parseCallDouble(String raw, String name) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing argument: " + name);
        }
        try {
            return Double.parseDouble(raw.trim().replace(',', '.'));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid numeric argument for " + name + ": " + raw, ex);
        }
    }

    @Override
    public void run(String arg) {
        FigureJContentPovider.ensureViewFinderDummyToolInstalled();
        SwingUtilities.invokeLater(() -> ensureActiveFrame());
    }

    private static final class FigSpaceFrame extends JFrame {
        private double[][] copiedSourceRegion;

        private static final String DEFAULT_PANEL_TYPE = FIGUREJ_PANEL_TYPE;

        private final InfiniteCanvas canvas;
        private final JScrollPane scrollPane;
        private final RulerComponent topRuler;
        private final RulerComponent leftRuler;
        private final JTextField nestedSplitCountField;
        private final JTextField figureDpiField;
        private final JTextField figureNudgeField;
        private final JCheckBox figurePreviewCheckBox;
        private final JComboBox<String> panelTypeCombo;
        private final JButton clearButton;
        private final JButton renderButton;
        private final JTextField panelXField;
        private final JTextField panelYField;
        private final JTextField panelWidthField;
        private final JTextField panelHeightField;
        private final javax.swing.JToggleButton panelAspectRatioLock;
        private final JTextField panelDataSourceField;
        private final JPanel panelDataRow;
        private final JTextField panelLabelField;
        private final JLabel statusLineLabel;
        private double statusZoom = 1.0;
        private double statusMouseXmm = 0.0;
        private double statusMouseYmm = 0.0;
        private boolean suppressScriptEditorPanelSync = false;
        private final JPanel providerPropertiesPanel;
        private final Map<String, JComponent> providerPropertyEditors;
        private final Map<String, FigureContentProvider> contentProviders;
        private JFrame helpFrame;
        private JEditorPane helpEditorPane;

        private static final double DEFAULT_FIGURE_DPI = 300.0;
        private static final double DEFAULT_NUDGE_MM = 1.0;
        private static final double DROPPED_PANEL_SIZE_MM = 50.0;
        private static final double PAGE_DROP_MARGIN_MM = 10.0;

        private FigSpaceFrame() {
            super("FigSpace " + VERSION);

            activeFrame = this;
            addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    Object[] options = { "Close", "Cancel" };
                    int choice = JOptionPane.showOptionDialog(
                            FigSpaceFrame.this,
                            "Close FigSpace? Any unsaved work will be lost.",
                            "Close FigSpace",
                            JOptionPane.DEFAULT_OPTION,
                            JOptionPane.WARNING_MESSAGE,
                            null,
                            options,
                            options[1]);
                    if (choice == 0) {
                        dispose();
                    }
                }

                @Override
                public void windowClosed(java.awt.event.WindowEvent e) {
                    if (activeFrame == FigSpaceFrame.this) {
                        activeFrame = null;
                    }
                }
            });

            this.contentProviders = discoverContentProviders();

            setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
            setLayout(new BorderLayout());

            this.canvas = new InfiniteCanvas();
            this.canvas.setPanelContextMenuListener(this::showPanelContextMenu);
            this.canvas.setNestedPanelDropListener(this::handleNestedPanelSwap);
            this.canvas.setLinkedViewUpdateListener(this::handleLinkedViewUpdate);
            installCanvasFileDrop();
            this.scrollPane = new JScrollPane(canvas);
            this.scrollPane.getViewport().setScrollMode(JViewport.BLIT_SCROLL_MODE);

            this.topRuler = new RulerComponent(true, canvas, scrollPane);
            this.leftRuler = new RulerComponent(false, canvas, scrollPane);
            this.scrollPane.setColumnHeaderView(topRuler);
            this.scrollPane.setRowHeaderView(leftRuler);

            JPanel corner = new JPanel();
            corner.setBackground(new Color(235, 235, 235));
            this.scrollPane.setCorner(JScrollPane.UPPER_LEFT_CORNER, corner);

            JButton helpButton = new JButton("Help!");
            helpButton.setFocusable(false);
            helpButton.setMargin(new java.awt.Insets(2, 8, 2, 8));
            helpButton.addActionListener(e -> openHelpWindow());

            JLayeredPane canvasLayer = new JLayeredPane();
            canvasLayer.add(this.scrollPane, JLayeredPane.DEFAULT_LAYER);
            canvasLayer.add(helpButton, JLayeredPane.PALETTE_LAYER);
            canvasLayer.add(canvas.renderWaitOverlay, JLayeredPane.MODAL_LAYER);
            Runnable layoutCanvasLayer = () -> {
                Dimension size = canvasLayer.getSize();
                scrollPane.setBounds(0, 0, size.width, size.height);
                Dimension pref = helpButton.getPreferredSize();
                Rectangle viewportBounds = scrollPane.getViewport().getBounds();
                canvas.renderWaitOverlay.setBounds(SwingUtilities.convertRectangle(
                        scrollPane, viewportBounds, canvasLayer));
                int x = viewportBounds.x + 8;
                int y = viewportBounds.y + 8;
                helpButton.setBounds(x, y, pref.width, pref.height);
            };
            canvasLayer.addComponentListener(new java.awt.event.ComponentAdapter() {
                @Override
                public void componentResized(java.awt.event.ComponentEvent e) {
                    layoutCanvasLayer.run();
                }
            });
            this.scrollPane.getViewport().addComponentListener(new java.awt.event.ComponentAdapter() {
                @Override
                public void componentResized(java.awt.event.ComponentEvent e) {
                    layoutCanvasLayer.run();
                }
            });
            SwingUtilities.invokeLater(layoutCanvasLayer);
            add(canvasLayer, BorderLayout.CENTER);

            JPanel rightPanel = new JPanel();
            rightPanel.setLayout(new BoxLayout(rightPanel, BoxLayout.Y_AXIS));
            rightPanel.setPreferredSize(new Dimension(250, 100));
            rightPanel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            rightPanel.setBackground(new Color(245, 245, 245));

            JPanel figurePanel = new JPanel();
            figurePanel.setLayout(new BoxLayout(figurePanel, BoxLayout.Y_AXIS));
            figurePanel.setBorder(BorderFactory.createTitledBorder("Figure"));
            figurePanel.setBackground(Color.WHITE);
            this.figureDpiField = createEditableField("300");
            this.figureNudgeField = createEditableField("1");
                this.figurePreviewCheckBox = new JCheckBox("Preview");
                this.figurePreviewCheckBox.setOpaque(false);
                this.figurePreviewCheckBox.setSelected(false);
                this.figurePreviewCheckBox.addActionListener(e ->
                    canvas.setPreviewMode(this.figurePreviewCheckBox.isSelected()));

            figurePanel.add(Box.createVerticalStrut(4));
            figurePanel.add(createLabeledFieldRow("DPI", this.figureDpiField));
            figurePanel.add(Box.createVerticalStrut(4));
            figurePanel.add(createLabeledFieldRow("Nudge", this.figureNudgeField));
            figurePanel.add(Box.createVerticalStrut(4));
            figurePanel.add(this.figurePreviewCheckBox);
            figurePanel.add(Box.createVerticalStrut(8));

            JButton newButton = new JButton("New");
            newButton.addActionListener(e -> newFigure());
            JButton openButton = new JButton("Open");
            openButton.addActionListener(e -> openFromXml());
            JButton saveButton = new JButton("Save");
            saveButton.addActionListener(e -> saveToXml());
            JButton exportSvgButton = new JButton("Export SVG");
            exportSvgButton.addActionListener(e -> exportToSvg());
            JButton editorButton = new JButton("Editor");
            editorButton.addActionListener(e -> FigScriptEditor.openOrFocus(SwingUtilities.getWindowAncestor(this)));
            JToolBar fileToolBar = new JToolBar("Figure files");
            fileToolBar.setFloatable(false);
            fileToolBar.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
            for (JButton button : new JButton[] { newButton, openButton, saveButton, exportSvgButton, editorButton }) {
                button.setFocusable(false);
                button.setMargin(new java.awt.Insets(2, 8, 2, 8));
                fileToolBar.add(button);
            }
            add(fileToolBar, BorderLayout.NORTH);
            JButton resetViewButton = new JButton("Reset View");
            resetViewButton.addActionListener(e -> resetViewToOrigin());

            figurePanel.add(resetViewButton);

            JPanel nestedRectsPanel = new JPanel();
            nestedRectsPanel.setLayout(new BoxLayout(nestedRectsPanel, BoxLayout.Y_AXIS));
            nestedRectsPanel.setBorder(BorderFactory.createTitledBorder("Nested Rects"));
            nestedRectsPanel.setBackground(Color.WHITE);

            this.nestedSplitCountField = createEditableField("2");
            nestedRectsPanel.add(createLabeledFieldRow("Num", this.nestedSplitCountField));
            nestedRectsPanel.add(Box.createVerticalStrut(8));

            JButton horizontalSplitButton = new JButton(new SvgBarIcon("/icons/split-horizontal.svg"));
            horizontalSplitButton.setToolTipText("Split horizontally");
            horizontalSplitButton.getAccessibleContext().setAccessibleName("Split horizontally");
            horizontalSplitButton.addActionListener(e -> splitSelectedPanel(SplitOrientation.HORIZONTAL));
            JButton verticalSplitButton = new JButton(new SvgBarIcon("/icons/split-vertical.svg"));
            verticalSplitButton.setToolTipText("Split vertically");
            verticalSplitButton.getAccessibleContext().setAccessibleName("Split vertically");
            verticalSplitButton.addActionListener(e -> splitSelectedPanel(SplitOrientation.VERTICAL));
            nestedRectsPanel.add(createButtonRow(horizontalSplitButton, verticalSplitButton));
            nestedRectsPanel.add(Box.createVerticalStrut(6));
            JButton removeNestedRectButton = new JButton("remove");
            removeNestedRectButton.addActionListener(e -> removeSelectedNestedRect());
            nestedRectsPanel.add(removeNestedRectButton);

            JPanel itemPropertiesPanel = new JPanel();
            itemPropertiesPanel.setLayout(new BoxLayout(itemPropertiesPanel, BoxLayout.Y_AXIS));
            itemPropertiesPanel.setBorder(BorderFactory.createTitledBorder("Item Properties"));
            itemPropertiesPanel.setBackground(Color.WHITE);

            this.panelXField = createEditableField("");
            this.panelYField = createEditableField("");
            this.panelWidthField = createEditableField("");
            this.panelHeightField = createEditableField("");
            this.panelAspectRatioLock = new javax.swing.JToggleButton(new javax.swing.Icon() {
                public int getIconWidth() { return 20; }
                public int getIconHeight() { return 16; }
                public void paintIcon(Component component, Graphics graphics, int x, int y) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.translate(x, y);
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(component.isEnabled() ? component.getForeground() : Color.LIGHT_GRAY);
                    g.setStroke(new BasicStroke(1.5f));
                    boolean linked = ((javax.swing.JToggleButton) component).isSelected();
                    g.drawRoundRect(1, 4, 8, 7, 5, 5);
                    g.drawRoundRect(11, 4, 8, 7, 5, 5);
                    if (linked) {
                        g.drawLine(6, 8, 14, 8);
                    } else {
                        g.drawLine(8, 14, 12, 1);
                    }
                    g.dispose();
                }
            });
            this.panelAspectRatioLock.setFocusable(false);
            this.panelAspectRatioLock.setMargin(new java.awt.Insets(0, 3, 0, 3));
            this.panelAspectRatioLock.setToolTipText("Link width and height (preserve aspect ratio)");
            this.panelAspectRatioLock.getAccessibleContext().setAccessibleName("Lock aspect ratio");
            this.panelAspectRatioLock.addActionListener(e -> {
                boolean locked = this.panelAspectRatioLock.isSelected();
                if (canvas.selectedFigurePanel != null) {
                    canvas.selectedFigurePanel.customProperties.put(ASPECT_RATIO_LOCK_PROPERTY, Boolean.toString(locked));
                }
                this.panelAspectRatioLock.setToolTipText(locked
                        ? "Width and height linked (click to unlink)"
                        : "Link width and height (preserve aspect ratio)");
                this.panelAspectRatioLock.repaint();
            });
            this.panelDataSourceField = createReadOnlyField();
            this.panelLabelField = createEditableField("");
            this.providerPropertyEditors = new LinkedHashMap<>();
            this.providerPropertiesPanel = new JPanel();
            this.providerPropertiesPanel.setLayout(new BoxLayout(this.providerPropertiesPanel, BoxLayout.Y_AXIS));
            this.providerPropertiesPanel.setOpaque(false);
            this.panelTypeCombo = new JComboBox<>(contentProviders.keySet().toArray(new String[0]));
            this.panelTypeCombo.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
            selectDefaultPanelType();
            this.panelTypeCombo.addActionListener(e -> {
                Object selected = this.panelTypeCombo.getSelectedItem();
                if (selected != null) {
                    String selectedType = selected.toString();
                    if (GUIDE_ITEM_TYPE.equals(selectedType)) {
                        return;
                    }
                    canvas.setSelectedFigurePanelType(selectedType);
                    refreshProviderPropertyEditors(canvas.getSelectedFigurePanelSnapshot());
                }
            });
            this.renderButton = new JButton("Render");
            this.renderButton.addActionListener(e -> {
                if (TextContentProvider.TYPE_NAME.equals(panelTypeCombo.getSelectedItem())) {
                    TextContentProvider.captureFont().forEach(canvas::setSelectedFigurePanelCustomProperty);
                }
                renderSelectedPanelContent();
            });
            this.renderButton.setEnabled(false);
            this.clearButton = new JButton("Clear");
            this.clearButton.addActionListener(e -> clearSelectedPanelCustomProperties());
            this.clearButton.setEnabled(false);

            itemPropertiesPanel.add(createLabeledComboRow("Type", this.panelTypeCombo));
            itemPropertiesPanel.add(Box.createVerticalStrut(4));
            itemPropertiesPanel.add(createPairedGeometryFields("X", this.panelXField,
                    "Y", this.panelYField, null));
            itemPropertiesPanel.add(Box.createVerticalStrut(6));
            itemPropertiesPanel.add(createPairedGeometryFields("Width", this.panelWidthField,
                    "Height", this.panelHeightField, this.panelAspectRatioLock));
            itemPropertiesPanel.add(Box.createVerticalStrut(4));
            itemPropertiesPanel.add(createLabeledFieldRow("Label", this.panelLabelField));
            itemPropertiesPanel.add(Box.createVerticalStrut(4));
            itemPropertiesPanel.add(this.providerPropertiesPanel);
            itemPropertiesPanel.add(Box.createVerticalStrut(4));
            this.panelDataRow = createLabeledFieldRow("Data", this.panelDataSourceField);
            itemPropertiesPanel.add(this.panelDataRow);
            itemPropertiesPanel.add(Box.createVerticalStrut(4));
            itemPropertiesPanel.add(Box.createVerticalStrut(8));
            itemPropertiesPanel.add(createButtonRow(this.clearButton, this.renderButton));
            clearPanelPropertyFields();

            rightPanel.add(figurePanel);
            rightPanel.add(Box.createVerticalStrut(10));
            rightPanel.add(nestedRectsPanel);
            rightPanel.add(Box.createVerticalStrut(10));
            rightPanel.add(itemPropertiesPanel);
            rightPanel.add(Box.createVerticalGlue());
            add(rightPanel, BorderLayout.EAST);

            this.statusLineLabel = new JLabel("Selected item id: -");
            JPanel statusPanel = new JPanel(new BorderLayout());
            statusPanel.setBorder(BorderFactory.createEmptyBorder(4, 8, 6, 8));
            statusPanel.add(this.statusLineLabel, BorderLayout.WEST);
            add(statusPanel, BorderLayout.SOUTH);

            installZoomFieldBehavior();
            installMouseCoordinateBinding();
            installSelectionBinding();
            installPanelPropertyFieldBehavior();
            installNudgeFieldBehavior();
            installDeleteKeyBinding();
            installCopyPasteKeyBinding();
            installSelectAllKeyBinding();
            installArrowKeyBinding();
            installSpacePanKeyListener();
            installRepaintSync();

            setSize(FRAME_WIDTH, FRAME_HEIGHT);
            setLocationByPlatform(true);

            SwingUtilities.invokeLater(this::resetViewToOrigin);
            updateStatusLine(null);
        }

        private void openHelpWindow() {
            if (this.helpFrame == null || !this.helpFrame.isDisplayable()) {
                this.helpFrame = new JFrame("FigSpace Help");
                this.helpFrame.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
                this.helpEditorPane = new JEditorPane();
                this.helpEditorPane.setEditable(false);
                this.helpEditorPane.setContentType("text/html");
                this.helpEditorPane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
                this.helpEditorPane.addHyperlinkListener(event -> {
                    if (event.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                        openHelpLink(event.getDescription());
                    }
                });
                this.helpFrame.add(new JScrollPane(this.helpEditorPane), BorderLayout.CENTER);
                this.helpFrame.setSize(620, 520);
                this.helpFrame.setLocationRelativeTo(this);
            }

            if (this.helpEditorPane != null) {
                this.helpEditorPane.setText(renderMarkdownAsHtml(loadHelpText()));
                this.helpEditorPane.setCaretPosition(0);
                this.helpFrame.setTitle("FigSpace Help");
            }

            this.helpFrame.setVisible(true);
            this.helpFrame.toFront();
        }

        private String loadHelpText() {
            return loadHelpResource("Readme.md");
        }

        private String loadHelpResource(String resourceName) {
            String fallback = "FigSpace instructions could not be loaded from resources/" + resourceName + ".";
            try (InputStream stream = Fig_Space_.class.getResourceAsStream("/" + resourceName)) {
                if (stream == null) {
                    return fallback;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (Exception ex) {
                return fallback + "\n\n" + ex.getMessage();
            }
        }

        private void openHelpLink(String link) {
            if (link == null || link.trim().isEmpty()) {
                return;
            }
            try {
                if (link.startsWith("http://") || link.startsWith("https://")) {
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().browse(new URI(link));
                    }
                    return;
                }

                String resourceName = URLDecoder.decode(link, StandardCharsets.UTF_8.name());
                if (resourceName.startsWith("/") || resourceName.contains("..")) {
                    return;
                }
                this.helpEditorPane.setText(renderMarkdownAsHtml(loadHelpResource(resourceName)));
                this.helpEditorPane.setCaretPosition(0);
                this.helpFrame.setTitle("FigSpace Help — " + resourceName.replaceFirst("\\.md$", ""));
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Could not open link:\n" + link + "\n\n" + ex.getMessage(),
                        "FigSpace Help", JOptionPane.ERROR_MESSAGE);
            }
        }

        private String renderMarkdownAsHtml(String markdown) {
            String source = markdown == null ? "" : markdown.replace("\r\n", "\n").replace('\r', '\n');
            String[] lines = source.split("\n", -1);
            StringBuilder html = new StringBuilder();
            html.append("<html><head><style>")
                    .append("body{font-family:SansSerif;padding:12px;line-height:1.4;color:#222;}")
                    .append("h1,h2,h3,h4,h5,h6{margin:0.8em 0 0.3em 0;}")
                    .append("p{margin:0.4em 0;}")
                    .append("ul{margin:0.3em 0 0.7em 1.2em;padding:0;}")
                    .append("li{margin:0.2em 0;}")
                    .append("code{font-family:Monospaced;background:#f1f1f1;padding:1px 3px;border-radius:3px;}")
                    .append("pre{font-family:Monospaced;background:#f7f7f7;border:1px solid #ddd;padding:8px;overflow:auto;}")
                    .append("</style></head><body>");

            boolean inList = false;
            boolean inCodeBlock = false;
            for (String rawLine : lines) {
                String line = rawLine == null ? "" : rawLine;
                String trimmed = line.trim();

                if (trimmed.startsWith("```")) {
                    if (inList) {
                        html.append("</ul>");
                        inList = false;
                    }
                    html.append(inCodeBlock ? "</pre>" : "<pre>");
                    inCodeBlock = !inCodeBlock;
                    continue;
                }

                if (inCodeBlock) {
                    html.append(escapeHtml(line)).append('\n');
                    continue;
                }

                if (trimmed.isEmpty()) {
                    if (inList) {
                        html.append("</ul>");
                        inList = false;
                    }
                    continue;
                }

                int headingLevel = 0;
                while (headingLevel < trimmed.length() && trimmed.charAt(headingLevel) == '#') {
                    headingLevel++;
                }
                if (headingLevel > 0 && headingLevel <= 6
                        && headingLevel < trimmed.length()
                        && trimmed.charAt(headingLevel) == ' ') {
                    if (inList) {
                        html.append("</ul>");
                        inList = false;
                    }
                    String headingText = trimmed.substring(headingLevel + 1).trim();
                    html.append("<h").append(headingLevel).append('>')
                            .append(formatInlineMarkdown(headingText))
                            .append("</h").append(headingLevel).append('>');
                    continue;
                }

                if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                    if (!inList) {
                        html.append("<ul>");
                        inList = true;
                    }
                    html.append("<li>")
                            .append(formatInlineMarkdown(trimmed.substring(2).trim()))
                            .append("</li>");
                    continue;
                }

                if (inList) {
                    html.append("</ul>");
                    inList = false;
                }
                html.append("<p>").append(formatInlineMarkdown(trimmed)).append("</p>");
            }

            if (inList) {
                html.append("</ul>");
            }
            if (inCodeBlock) {
                html.append("</pre>");
            }

            html.append("</body></html>");
            return html.toString();
        }

        private String formatInlineMarkdown(String text) {
            String formatted = escapeHtml(text == null ? "" : text);
            formatted = formatted.replaceAll("\\*\\*([^*]+)\\*\\*", "<strong>$1</strong>");
            formatted = formatted.replaceAll("`([^`]+)`", "<code>$1</code>");
            formatted = formatted.replaceAll("\\[([^\\]]+)\\]\\(([^)]+)\\)", "<a href=\"$2\">$1</a>");
            return formatted;
        }

        private String escapeHtml(String text) {
            if (text == null) {
                return "";
            }
            return text
                    .replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;")
                    .replace("'", "&#39;");
        }

        private int createRectFromExternalCall(double xMm, double yMm, double widthMm, double heightMm) {
            return this.canvas.createRectAndSelect(xMm, yMm, widthMm, heightMm);
        }

        private void installZoomFieldBehavior() {
            this.canvas.setZoomListener(value -> {
                this.statusZoom = value;
                updateStatusLine(this.canvas.getSelectedFigurePanelSnapshot());
            });
            this.canvas.setPreviewModeListener(previewEnabled ->
                    this.figurePreviewCheckBox.setSelected(previewEnabled));
            this.canvas.setPanelDoubleClickListener(this::handlePanelDoubleClick);
        }

        private void handlePanelDoubleClick() {
            FigurePanelSnapshot snapshot = this.canvas.getSelectedFigurePanelSnapshot();
            if (snapshot == null || snapshot.isGuideSelection) {
                return;
            }

            Object selectedType = this.panelTypeCombo.getSelectedItem();
            if (selectedType == null) {
                return;
            }

            FigureContentProvider provider = this.contentProviders.get(selectedType.toString());
            if (provider == null) {
                return;
            }

            String filePropertyKey = findFirstFilePropertyKey(provider);
            if (filePropertyKey != null) {
                String currentPath = null;
                if (snapshot.customProperties != null) {
                    currentPath = snapshot.customProperties.get(filePropertyKey);
                }

                JTextField fileEditor = null;
                JComponent editor = this.providerPropertyEditors.get(filePropertyKey);
                if (editor instanceof JTextField) {
                    fileEditor = (JTextField) editor;
                    String editorValue = fileEditor.getText();
                    if ((currentPath == null || currentPath.trim().isEmpty())
                            && editorValue != null && !editorValue.trim().isEmpty()) {
                        currentPath = editorValue;
                    }
                }

                if (currentPath == null || currentPath.trim().isEmpty()) {
                    chooseProviderPathAndRender(filePropertyKey, "", fileEditor, JFileChooser.FILES_ONLY);
                    return;
                }
            }

            renderSelectedPanelContent();
        }

        private void installRepaintSync() {
            this.scrollPane.getViewport().addChangeListener(e -> {
                topRuler.repaint();
                leftRuler.repaint();
                canvas.repaint();
            });
        }

        private void installMouseCoordinateBinding() {
            this.canvas.setMousePositionListener((xMm, yMm) -> {
                this.statusMouseXmm = xMm;
                this.statusMouseYmm = yMm;
                updateStatusLine(this.canvas.getSelectedFigurePanelSnapshot());
            });
        }

        private void installSelectionBinding() {
            this.canvas.setSelectionListener(snapshot -> {
                updateStatusLine(snapshot);
                this.panelAspectRatioLock.setEnabled(snapshot != null && !snapshot.isGuideSelection);
                boolean aspectLocked = snapshot != null && !snapshot.isGuideSelection
                        && Boolean.parseBoolean(snapshot.customProperties.get(ASPECT_RATIO_LOCK_PROPERTY));
                this.panelAspectRatioLock.setSelected(aspectLocked);
                this.panelAspectRatioLock.setToolTipText(aspectLocked
                        ? "Width and height linked (click to unlink)"
                        : "Link width and height (preserve aspect ratio)");
                if (snapshot == null) {
                    this.panelTypeCombo.setEnabled(true);
                    clearPanelPropertyFields();
                    this.clearButton.setEnabled(false);
                    this.renderButton.setEnabled(false);
                    return;
                }

                if (snapshot.isGuideSelection) {
                    this.panelTypeCombo.setEnabled(false);
                    this.clearButton.setEnabled(false);
                    this.renderButton.setEnabled(false);
                    this.panelXField.setText(snapshot.guideOrientation > 0 ? formatMm(snapshot.guidePositionMm) : "-");
                    this.panelYField.setText(snapshot.guideOrientation < 0 ? formatMm(snapshot.guidePositionMm) : "-");
                    this.panelWidthField.setText("-");
                    this.panelHeightField.setText("-");
                    this.panelDataSourceField.setText("-");
                    this.panelLabelField.setText("-");
                    refreshProviderPropertyEditors(snapshot);
                    return;
                }

                this.panelTypeCombo.setEnabled(canChangePanelType(snapshot));
                this.clearButton.setEnabled(true);
                this.renderButton.setEnabled(true);
                this.panelXField.setText(formatMm(snapshot.xMm));
                this.panelYField.setText(formatMm(snapshot.yMm));
                this.panelWidthField.setText(formatMm(snapshot.widthMm));
                this.panelHeightField.setText(formatMm(snapshot.heightMm));
                this.panelDataSourceField.setText(snapshot.dataSource == null || snapshot.dataSource.trim().isEmpty()
                        ? "-"
                        : snapshot.dataSource);
                this.panelLabelField.setText(snapshot.labelText == null ? "" : snapshot.labelText);
                if (snapshot.typeName != null) {
                    this.panelTypeCombo.setSelectedItem(snapshot.typeName);
                }
                refreshProviderPropertyEditors(snapshot);
                syncScriptEditorTabSelection(snapshot);
            });
        }

        private boolean canChangePanelType(FigurePanelSnapshot snapshot) {
            if (snapshot == null || snapshot.isGuideSelection) {
                return false;
            }
            if (!canvas.canChangeSelectedFigurePanelType()) {
                return false;
            }
            FigureContentProvider provider = contentProviders.get(snapshot.typeName);
            if (provider == null || snapshot.customProperties == null) {
                return true;
            }
            List<ProviderProperty> properties = provider.getCustomProperties();
            if (properties == null) {
                return true;
            }
            for (ProviderProperty property : properties) {
                if (property == null || property.getType() != ProviderProperty.Type.FILE) {
                    continue;
                }
                String value = snapshot.customProperties.get(property.getKey());
                if (value != null && !value.trim().isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        private void syncScriptEditorTabSelection(FigurePanelSnapshot snapshot) {
            if (snapshot == null || snapshot.isGuideSelection || suppressScriptEditorPanelSync) {
                return;
            }
            FigScriptEditor.selectTabForPanel(snapshot.selectedItemId);
        }

        private void showPanelContextMenu(FigurePanelSnapshot snapshot, Component invoker, int x, int y) {
            if (snapshot == null || snapshot.isGuideSelection || invoker == null) {
                return;
            }
            JPopupMenu menu = new JPopupMenu();
            JMenuItem aboutItem = new JMenuItem("about panel");
            aboutItem.addActionListener(e -> openAboutPanelTab(snapshot));
            menu.add(aboutItem);
            JMenu sourceRegionMenu = new JMenu("Source Region");
            JMenuItem getSourceRegionItem = new JMenuItem("Get");
            getSourceRegionItem.setEnabled(canvas.getPanelSourceRegion(snapshot.selectedItemId) != null);
            getSourceRegionItem.addActionListener(e ->
                    copiedSourceRegion = canvas.getPanelSourceRegion(snapshot.selectedItemId));
            sourceRegionMenu.add(getSourceRegionItem);
            JMenuItem highlightSourceRegionItem = new JMenuItem("Highlight");
            highlightSourceRegionItem.setEnabled(copiedSourceRegion != null
                    && canvas.canHighlightSourceRegion(snapshot.selectedItemId));
            highlightSourceRegionItem.addActionListener(e -> {
                if (canvas.selectFigurePanelByItemId(snapshot.selectedItemId)) {
                    if (canvas.addSourceRegionOverlay(snapshot.selectedItemId, copiedSourceRegion)) {
                        renderFigurePanelByItemId(snapshot.selectedItemId, true);
                    }
                }
            });
            sourceRegionMenu.add(highlightSourceRegionItem);
            JMenuItem clearSourceRegionItem = new JMenuItem("Clear");
            clearSourceRegionItem.setEnabled(!readSourceRegions(snapshot.customProperties).isEmpty());
            clearSourceRegionItem.addActionListener(e ->
                    canvas.clearSourceRegionOverlay(snapshot.selectedItemId));
            sourceRegionMenu.add(clearSourceRegionItem);
            menu.add(sourceRegionMenu);
            if (OMERO_PANEL_TYPE.equalsIgnoreCase(snapshot.typeName == null ? "" : snapshot.typeName.trim())) {
                JMenu omeroMetadataMenu = new JMenu("Import OMERO metadata");
                String[] metadataActions = { "Tags", "Key-value pairs", "Channel names", "All" };
                for (String what : metadataActions) {
                    JMenuItem metadataItem = new JMenuItem(what + " as text panel"
                            + ("Channel names".equals(what) ? "s" : ""));
                    metadataItem.addActionListener(e -> importOmeroMetadata(snapshot, what));
                    omeroMetadataMenu.add(metadataItem);
                }
                menu.add(omeroMetadataMenu);
            }
            JMenu panelGeometryMenu = new JMenu("Panel Geometry");
            JMenuItem copySizeItem = new JMenuItem("Copy Size");
            copySizeItem.addActionListener(e -> canvas.copyPanelGeometry(snapshot.selectedItemId, true, true));
            panelGeometryMenu.add(copySizeItem);
            JMenuItem copyWidthItem = new JMenuItem("Copy Width");
            copyWidthItem.addActionListener(e -> canvas.copyPanelGeometry(snapshot.selectedItemId, true, false));
            panelGeometryMenu.add(copyWidthItem);
            JMenuItem copyHeightItem = new JMenuItem("Copy Height");
            copyHeightItem.addActionListener(e -> canvas.copyPanelGeometry(snapshot.selectedItemId, false, true));
            panelGeometryMenu.add(copyHeightItem);
            JMenuItem pasteGeometryItem = new JMenuItem("Paste");
            pasteGeometryItem.setEnabled(canvas.copiedPanelWidthMm != null || canvas.copiedPanelHeightMm != null);
            pasteGeometryItem.addActionListener(e -> canvas.pastePanelGeometryToSelection(snapshot.selectedItemId));
            panelGeometryMenu.add(pasteGeometryItem);
            panelGeometryMenu.addSeparator();
            int movablePanelCount = canvas.getGeometryArrangementTargets().size();
            JMenu alignMenu = new JMenu("Align");
            alignMenu.setEnabled(movablePanelCount >= 2);
            for (String edge : new String[] { "Left", "Right", "Top", "Bottom" }) {
                JMenuItem item = new JMenuItem(edge);
                item.addActionListener(e -> canvas.alignSelectedPanels(edge));
                alignMenu.add(item);
            }
            panelGeometryMenu.add(alignMenu);
            JMenu distributeMenu = new JMenu("Distribute");
            distributeMenu.setEnabled(movablePanelCount >= 3);
            JMenuItem horizontalItem = new JMenuItem("Horizontally");
            horizontalItem.addActionListener(e -> canvas.distributeSelectedPanels(true));
            distributeMenu.add(horizontalItem);
            JMenuItem verticalItem = new JMenuItem("Vertically");
            verticalItem.addActionListener(e -> canvas.distributeSelectedPanels(false));
            distributeMenu.add(verticalItem);
            panelGeometryMenu.add(distributeMenu);
            menu.add(panelGeometryMenu);
            menu.addSeparator();
            JMenuItem copyLabelStyleItem = new JMenuItem("copy label style");
            copyLabelStyleItem.setEnabled(canvas.canHavePanelLabel(snapshot.selectedItemId));
            copyLabelStyleItem.addActionListener(e -> canvas.copyPanelLabelStyle(snapshot.selectedItemId));
            menu.add(copyLabelStyleItem);
            JMenuItem pasteLabelStyleItem = new JMenuItem("paste label style");
            pasteLabelStyleItem.setEnabled(canvas.canHavePanelLabel(snapshot.selectedItemId)
                    && canvas.hasCopiedPanelLabelStyle());
            pasteLabelStyleItem.addActionListener(e -> canvas.pastePanelLabelStyle(snapshot.selectedItemId));
            menu.add(pasteLabelStyleItem);
            JMenuItem linkItem = new JMenuItem("link");
            linkItem.setEnabled(canvas.canLinkSelectedPanels(snapshot.selectedItemId));
            linkItem.addActionListener(e -> canvas.linkSelectedPanels(snapshot.selectedItemId));
            menu.add(linkItem);
            JMenuItem unlinkItem = new JMenuItem("unlink");
            unlinkItem.setEnabled(canvas.canUnlinkSelectedPanels(snapshot.selectedItemId));
            unlinkItem.addActionListener(e -> canvas.unlinkSelectedPanels(snapshot.selectedItemId));
            menu.add(unlinkItem);
            menu.addSeparator();
            JMenuItem copyDisplaySettingsItem = new JMenuItem("copy display settings");
            copyDisplaySettingsItem.setEnabled(canvas.canCopyPanelDisplaySettings(snapshot.selectedItemId));
            copyDisplaySettingsItem.addActionListener(e ->
                    canvas.copyPanelDisplaySettings(snapshot.selectedItemId));
            menu.add(copyDisplaySettingsItem);
            JMenuItem pasteDisplaySettingsItem = new JMenuItem("paste display settings");
            pasteDisplaySettingsItem.setEnabled(
                    canvas.canPastePanelDisplaySettingsToSelection(snapshot.selectedItemId));
            pasteDisplaySettingsItem.addActionListener(e -> {
                List<Integer> selectedIds = canvas.getSelectedFigurePanelIds();
                List<Integer> modifiedIds = canvas.pastePanelDisplaySettingsToSelection(snapshot.selectedItemId);
                for (Integer modifiedId : modifiedIds) {
                    if (modifiedId != null) {
                        renderFigurePanelByItemId(modifiedId.intValue(), true);
                    }
                }
                canvas.restoreFigurePanelSelection(selectedIds, snapshot.selectedItemId);
            });
            menu.add(pasteDisplaySettingsItem);
            JMenuItem copyLutsItem = new JMenuItem("copy LUTs");
            copyLutsItem.setEnabled(canvas.canCopyPanelLuts(snapshot.selectedItemId));
            copyLutsItem.addActionListener(e -> canvas.copyPanelLuts(snapshot.selectedItemId));
            menu.add(copyLutsItem);
            JMenuItem pasteLutsItem = new JMenuItem("paste LUTs");
            pasteLutsItem.setEnabled(canvas.canPastePanelLutsToSelection(snapshot.selectedItemId));
            pasteLutsItem.addActionListener(e -> {
                List<Integer> selectedIds = canvas.getSelectedFigurePanelIds();
                List<Integer> modifiedIds = canvas.pastePanelLutsToSelection(snapshot.selectedItemId);
                for (Integer modifiedId : modifiedIds) {
                    if (modifiedId != null) {
                        renderFigurePanelByItemId(modifiedId.intValue(), true);
                    }
                }
                canvas.restoreFigurePanelSelection(selectedIds, snapshot.selectedItemId);
            });
            menu.add(pasteLutsItem);
            if (canvas.canUncropFigureJPanel(snapshot.selectedItemId)) {
                JMenuItem uncropItem = new JMenuItem("uncrop");
                uncropItem.addActionListener(e -> uncropFigureJPanel(snapshot.selectedItemId));
                menu.add(uncropItem);
            }
            if (canvas.getChannelCountForPanel(snapshot.selectedItemId) > 1) {
                JMenuItem splitChannelsItem = new JMenuItem("split channels");
                splitChannelsItem.addActionListener(e -> splitPanelChannels(snapshot.selectedItemId));
                menu.add(splitChannelsItem);
            }
            menu.show(invoker, x, y);
        }

        private void uncropFigureJPanel(int panelItemId) {
            if (canvas.uncropFigureJPanel(panelItemId)) {
                renderFigurePanelByItemId(panelItemId, true);
            }
        }

        private void splitPanelChannels(int panelItemId) {
            double gapMm = getNudgeStepMm();
            List<Integer> copyIds = canvas.createChannelSplitCopies(panelItemId, gapMm);
            for (Integer copyId : copyIds) {
                if (copyId != null) {
                    renderFigurePanelByItemId(copyId.intValue(), true);
                }
            }
        }

        private void handleNestedPanelSwap(int firstPanelId, int secondPanelId) {
            renderFigurePanelByItemId(firstPanelId, true);
            renderFigurePanelByItemId(secondPanelId, true);
            canvas.selectFigurePanelByItemId(firstPanelId);
        }

        private void handleLinkedViewUpdate(int sourcePanelId) {
            List<Integer> selectedIds = canvas.getSelectedFigurePanelIds();
            List<Integer> linkedPanelIds = canvas.applyViewGeometryToLinkedPanels(sourcePanelId);
            for (Integer linkedPanelId : linkedPanelIds) {
                if (linkedPanelId != null) {
                    renderFigurePanelByItemId(linkedPanelId.intValue(), true);
                }
            }
            canvas.restoreFigurePanelSelection(selectedIds, sourcePanelId);
        }

        /**
         * Imports OMERO metadata (tags, key-value pairs, channel names) of the
         * panel's image as editable FigSpace Text panels placed next to it.
         * The metadata is fetched by the OMERO provider through reflection (the
         * provider lives in an external source tree compiled after this class).
         */
        private void importOmeroMetadata(FigurePanelSnapshot snapshot, String what) {
            FigureContentProvider provider = contentProviders.get(snapshot.typeName);
            if (provider == null) {
                return;
            }
            Map<String, String> connection = new LinkedHashMap<>();
            if (snapshot.customProperties != null) {
                for (String key : new String[] { "server", "port", "username", "imageId" }) {
                    String value = snapshot.customProperties.get(key);
                    if (value != null) {
                        connection.put(key, value);
                    }
                }
            }
            connection.put("what", what);
            List<?> descriptors;
            try {
                Method fetch = provider.getClass().getMethod("fetchOmeroMetadata", java.util.Map.class);
                descriptors = (List<?>) fetch.invoke(provider, connection);
            } catch (java.lang.reflect.InvocationTargetException ex) {
                Throwable cause = ex.getCause();
                String message = cause == null ? ex.getMessage() : cause.getMessage();
                ij.IJ.log("FigSpace: OMERO metadata import failed: " + message);
                JOptionPane.showMessageDialog(this, "OMERO metadata import failed:\n" + message,
                        "OMERO metadata", JOptionPane.ERROR_MESSAGE);
                return;
            } catch (Throwable ex) {
                ij.IJ.log("FigSpace: OMERO metadata import failed: " + ex);
                return;
            }
            if (descriptors == null || descriptors.isEmpty()) {
                JOptionPane.showMessageDialog(this, "No metadata of this kind found for the image.",
                        "OMERO metadata", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            double gapMm = 1.0;
            double xMm = snapshot.xMm + snapshot.widthMm + gapMm;
            double yMm = snapshot.yMm;
            for (Object descriptorObject : descriptors) {
                if (!(descriptorObject instanceof java.util.Map)) {
                    continue;
                }
                java.util.Map<?, ?> descriptor = (java.util.Map<?, ?>) descriptorObject;
                Object text = descriptor.get("text");
                if (text == null || String.valueOf(text).trim().isEmpty()) {
                    continue;
                }
                if ("omero-channel".equals(descriptor.get("kind"))) {
                    // Channel panel: "Channel N" as the editable text and the
                    // channel name as its LUT-colored label below the panel.
                    String label = descriptor.get("label") == null
                            ? null : String.valueOf(descriptor.get("label"));
                    String color = descriptor.get("color") == null
                            ? null : String.valueOf(descriptor.get("color"));
                    addTextPanel(xMm, yMm, snapshot.widthMm, snapshot.heightMm,
                            String.valueOf(text), false);
                    FigurePanelSnapshot createdSnapshot = canvas.getSelectedFigurePanelSnapshot();
                    if (createdSnapshot != null) {
                        canvas.setPanelLabelTextAndColor(createdSnapshot.selectedItemId, label, color);
                    }
                } else {
                    // Editable Text panel.
                    Fig_Space_.addText(xMm, yMm, String.valueOf(text));
                    Object label = descriptor.get("label");
                    Object color = descriptor.get("color");
                    if (label != null || color != null) {
                        FigurePanelSnapshot createdSnapshot = canvas.getSelectedFigurePanelSnapshot();
                        if (createdSnapshot != null) {
                            canvas.setPanelLabelTextAndColor(createdSnapshot.selectedItemId,
                                    label == null ? null : String.valueOf(label),
                                    color == null ? null : String.valueOf(color));
                        }
                    }
                }
                // Space the created panels by their own height.
                FigurePanelSnapshot createdSnapshot = canvas.getSelectedFigurePanelSnapshot();
                if (createdSnapshot != null) {
                    yMm = createdSnapshot.yMm + createdSnapshot.heightMm + gapMm;
                } else {
                    yMm += snapshot.heightMm + gapMm;
                }
            }
            canvas.restoreFigurePanelSelection(canvas.getSelectedFigurePanelIds(), snapshot.selectedItemId);
        }

        private void openAboutPanelTab(FigurePanelSnapshot snapshot) {
            if (snapshot == null || snapshot.isGuideSelection) {
                return;
            }
            String panelName = snapshot.labelText == null || snapshot.labelText.trim().isEmpty()
                    ? Integer.toString(snapshot.selectedItemId)
                    : snapshot.labelText.trim();
            FigScriptEditor.openOrFocusInfoTab(
                    SwingUtilities.getWindowAncestor(this),
                    snapshot.selectedItemId,
                    "about panel " + panelName,
                    canvas.buildSelectedPanelMetadataText(),
                    new FigScriptEditor.PanelCallbacks() {
                        @Override
                        public void onUpdateRequested(int panelItemId, String callbackPropertyKey, String updatedCode) {
                            String safeCode = updatedCode == null ? "" : updatedCode;
                            canvas.setFigurePanelCustomPropertyByItemId(panelItemId, callbackPropertyKey, safeCode);
                            FigurePanelSnapshot selected = canvas.getSelectedFigurePanelSnapshot();
                            if (selected != null
                                    && !selected.isGuideSelection
                                    && selected.selectedItemId == panelItemId) {
                                JComponent editor = providerPropertyEditors.get(callbackPropertyKey);
                                if (editor instanceof JTextArea) {
                                    ((JTextArea) editor).setText(safeCode);
                                }
                            }
                        }

                        @Override
                        public void onRenderRequested(int panelItemId, String callbackPropertyKey, String updatedCode) {
                            onUpdateRequested(panelItemId, callbackPropertyKey, updatedCode);
                            renderFigurePanelByItemId(panelItemId);
                        }

                        @Override
                        public void onTabSelected(int panelItemId) {
                            suppressScriptEditorPanelSync = true;
                            try {
                                canvas.selectFigurePanelByItemId(panelItemId);
                            } finally {
                                suppressScriptEditorPanelSync = false;
                            }
                        }
                    });
        }

        private void updateStatusLine(FigurePanelSnapshot snapshot) {
            this.statusLineLabel.setText(buildStatusLineText(snapshot, null));
        }

        private String buildStatusLineText(FigurePanelSnapshot snapshot, String extraText) {
            String selectedId;
            if (snapshot == null) {
                selectedId = "-";
            } else if (snapshot.isGuideSelection) {
                selectedId = "guide";
            } else {
                selectedId = Integer.toString(snapshot.selectedItemId);
            }
            String base = "Selected item id: " + selectedId
                    + " | Zoom: " + formatCompact(this.statusZoom * 100.0) + "%"
                    + " | Mouse: X=" + formatMm(this.statusMouseXmm) + " mm, Y=" + formatMm(this.statusMouseYmm)
                    + " mm";
            if (extraText == null || extraText.trim().isEmpty()) {
                return base;
            }
            return base + " | " + extraText.trim();
        }

        private void showScaleBarStatus(double value, String unit) {
            FigurePanelSnapshot snapshot = this.canvas.getSelectedFigurePanelSnapshot();
            String unitLabel = (unit == null || unit.trim().isEmpty()) ? "px" : unit.trim();
            String valueText = value <= 0.0 ? "off" : (formatCompact(value) + " " + unitLabel);
            this.statusLineLabel.setText(buildStatusLineText(
                    snapshot,
                "Scalebar: " + valueText));
        }

        private void installPanelPropertyFieldBehavior() {
            ActionListener applyItemBounds = e -> applySelectedPanelBoundsFromFields();
            this.panelXField.addActionListener(applyItemBounds);
            this.panelYField.addActionListener(applyItemBounds);
            for (JTextField dimensionField : new JTextField[] { this.panelWidthField, this.panelHeightField }) {
                dimensionField.addActionListener(e -> applySelectedPanelBoundsFromFields(dimensionField));
                dimensionField.addFocusListener(new FocusAdapter() {
                    @Override
                    public void focusLost(FocusEvent e) {
                        applySelectedPanelBoundsFromFields(dimensionField);
                    }
                });
            }

            this.panelLabelField.addActionListener(e -> applySelectedPanelLabelFromField());
            this.panelLabelField.addFocusListener(new FocusAdapter() {
                @Override
                public void focusLost(FocusEvent e) {
                    applySelectedPanelLabelFromField();
                }
            });
        }

        private void applySelectedPanelLabelFromField() {
            FigurePanelSnapshot snapshot = this.canvas.getSelectedFigurePanelSnapshot();
            if (snapshot == null || snapshot.isGuideSelection) {
                return;
            }
            applyNudgeFieldValue();
            this.canvas.setSelectedFigurePanelLabelText(this.panelLabelField.getText(), true);
        }

        private void installNudgeFieldBehavior() {
            ActionListener applyNudge = e -> applyNudgeFieldValue();
            this.figureNudgeField.addActionListener(applyNudge);
            this.figureNudgeField.addFocusListener(new FocusAdapter() {
                @Override
                public void focusLost(FocusEvent e) {
                    applyNudgeFieldValue();
                }
            });
            applyNudgeFieldValue();
        }

        private void applyNudgeFieldValue() {
            double nudgeMm = parsePositiveOrDefault(this.figureNudgeField.getText(), DEFAULT_NUDGE_MM);
            this.figureNudgeField.setText(formatCompact(nudgeMm));
            this.canvas.setLabelCornerSnapThresholdMm(nudgeMm);
        }

        private void applySelectedPanelBoundsFromFields() {
            applySelectedPanelBoundsFromFields(null);
        }

        private void applySelectedPanelBoundsFromFields(JTextField editedField) {
            FigurePanelSnapshot snapshot = this.canvas.getSelectedFigurePanelSnapshot();
            if (snapshot == null) {
                clearPanelPropertyFields();
                return;
            }

            if (snapshot.isGuideSelection) {
                String rawPosition = snapshot.guideOrientation > 0
                        ? this.panelXField.getText()
                        : this.panelYField.getText();
                double positionMm = parseDouble(rawPosition, snapshot.guidePositionMm);
                this.canvas.updateSelectedGuidePosition(snapshot.guideOrientation, positionMm);
                return;
            }

            double xMm = parseDouble(this.panelXField.getText(), snapshot.xMm);
            double yMm = parseDouble(this.panelYField.getText(), snapshot.yMm);
            double widthMm = parsePositiveOrDefault(this.panelWidthField.getText(), snapshot.widthMm);
            double heightMm = parsePositiveOrDefault(this.panelHeightField.getText(), snapshot.heightMm);

            if (this.panelAspectRatioLock.isSelected()) {
                if (editedField == this.panelWidthField) {
                    widthMm = Math.max(InfiniteCanvas.MIN_PANEL_SIZE_MM, widthMm);
                    heightMm = widthMm * snapshot.heightMm / snapshot.widthMm;
                } else if (editedField == this.panelHeightField) {
                    heightMm = Math.max(InfiniteCanvas.MIN_PANEL_SIZE_MM, heightMm);
                    widthMm = heightMm * snapshot.widthMm / snapshot.heightMm;
                }
            }

            this.canvas.updateSelectedFigurePanelBounds(xMm, yMm, widthMm, heightMm);
        }

        private void refreshProviderPropertyEditors(FigurePanelSnapshot snapshot) {
            this.providerPropertiesPanel.removeAll();
            this.providerPropertyEditors.clear();

            if (snapshot == null || snapshot.isGuideSelection) {
                this.providerPropertiesPanel.revalidate();
                this.providerPropertiesPanel.repaint();
                return;
            }

            Object selectedType = this.panelTypeCombo.getSelectedItem();
            if (selectedType == null) {
                this.providerPropertiesPanel.revalidate();
                this.providerPropertiesPanel.repaint();
                return;
            }

            FigureContentProvider provider = this.contentProviders.get(selectedType.toString());
            if (provider == null) {
                this.providerPropertiesPanel.revalidate();
                this.providerPropertiesPanel.repaint();
                return;
            }

            List<ProviderProperty> properties = provider.getCustomProperties();
            if (properties == null || properties.isEmpty()) {
                this.panelDataRow.setVisible(!FIGUREJ_PANEL_TYPE.equals(selectedType.toString()));
                this.providerPropertiesPanel.revalidate();
                this.providerPropertiesPanel.repaint();
                return;
            }

            this.panelDataRow.setVisible(!FIGUREJ_PANEL_TYPE.equals(selectedType.toString()));

            List<ProviderProperty> orderedProperties = new ArrayList<>(properties);
            if (FIGUREJ_PANEL_TYPE.equals(selectedType.toString())) {
                List<ProviderProperty> reordered = new ArrayList<>(orderedProperties.size());
                for (ProviderProperty property : orderedProperties) {
                    if (property != null && SOURCE_FILE_PROPERTY_KEY.equals(property.getKey())) {
                        reordered.add(property);
                    }
                }
                for (ProviderProperty property : orderedProperties) {
                    if (property == null || SOURCE_FILE_PROPERTY_KEY.equals(property.getKey())
                            || SCALEBAR_SIZE_PROPERTY_KEY.equals(property.getKey())
                            || INTERPOLATION_PROPERTY_KEY.equals(property.getKey())) {
                        continue;
                    }
                    String propertyKey = property.getKey();
                    if (propertyKey != null && propertyKey.toLowerCase(Locale.ROOT).contains("label")) {
                        reordered.add(property);
                    }
                }
                for (ProviderProperty property : orderedProperties) {
                    if (property == null || SOURCE_FILE_PROPERTY_KEY.equals(property.getKey())
                            || SCALEBAR_SIZE_PROPERTY_KEY.equals(property.getKey())
                            || INTERPOLATION_PROPERTY_KEY.equals(property.getKey())) {
                        continue;
                    }
                    String propertyKey = property.getKey();
                    if (propertyKey == null || !propertyKey.toLowerCase(Locale.ROOT).contains("label")) {
                        reordered.add(property);
                    }
                }
                for (ProviderProperty property : orderedProperties) {
                    if (property != null && SCALEBAR_SIZE_PROPERTY_KEY.equals(property.getKey())) {
                        reordered.add(property);
                    }
                }
                for (ProviderProperty property : orderedProperties) {
                    if (property != null && INTERPOLATION_PROPERTY_KEY.equals(property.getKey())) {
                        reordered.add(property);
                    }
                }
                orderedProperties = reordered;
            }

            java.util.LinkedHashSet<String> allowedKeys = new java.util.LinkedHashSet<>();
            for (ProviderProperty property : properties) {
                if (property == null || property.getKey() == null) {
                    continue;
                }
                String key = property.getKey().trim();
                if (!key.isEmpty()) {
                    allowedKeys.add(key);
                }
            }
            this.canvas.pruneSelectedFigurePanelCustomProperties(allowedKeys);

            Map<String, String> values = snapshot.customProperties != null
                    ? snapshot.customProperties
                    : new LinkedHashMap<>();

            for (ProviderProperty property : orderedProperties) {
                if (property == null || property.getKey() == null || property.getKey().trim().isEmpty()) {
                    continue;
                }

                String key = property.getKey();
                String label = property.getLabel() == null || property.getLabel().trim().isEmpty()
                        ? key
                        : property.getLabel();
                String value = values.containsKey(key)
                        ? values.get(key)
                        : property.getDefaultValue();

                if (property.getType() == ProviderProperty.Type.HIDDEN) {
                    continue;
                }

                if (property.getType() == ProviderProperty.Type.SLIDER_NUMFIELD
                        && SCALEBAR_SIZE_PROPERTY_KEY.equals(key)) {
                    addScaleBarSizeEditor(snapshot, key, value);
                } else if (property.getType() == ProviderProperty.Type.COLOR) {
                    JButton picker = new JButton();
                    picker.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                    applyColorButtonAppearance(picker, value);
                    final String propertyKey = key;
                    picker.addActionListener(e -> {
                        Color initial = parseColorOrDefault((String) picker.getClientProperty("colorHex"),
                                Color.WHITE);
                        Color chosen = JColorChooser.showDialog(this, "Choose " + label, initial);
                        if (chosen == null) {
                            return;
                        }
                        String hex = toHex(chosen);
                        applyColorButtonAppearance(picker, hex);
                        canvas.setSelectedFigurePanelCustomProperty(propertyKey, hex);
                    });
                    this.providerPropertyEditors.put(key, picker);
                    this.providerPropertiesPanel.add(createLabeledButtonRow(label, picker));
                    this.providerPropertiesPanel.add(Box.createVerticalStrut(4));
                } else if (property.getType() == ProviderProperty.Type.CHECKBOX) {
                    JCheckBox checkBox = new JCheckBox(label);
                    checkBox.setOpaque(false);
                    checkBox.setSelected(Boolean.parseBoolean(value == null ? "false" : value.trim()));
                    final String propertyKey = key;
                    checkBox.addActionListener(e ->
                            canvas.setSelectedFigurePanelCustomProperty(propertyKey,
                                    Boolean.toString(checkBox.isSelected())));
                    this.providerPropertyEditors.put(key, checkBox);
                    this.providerPropertiesPanel.add(checkBox);
                    this.providerPropertiesPanel.add(Box.createVerticalStrut(4));
                } else if (property.getType() == ProviderProperty.Type.SLIDER) {
                    int initial = parseIntInRange(value, 0, 90, 0);
                    JSlider slider = new JSlider(0, 90, initial);
                    slider.setMajorTickSpacing(5);
                    slider.setMinorTickSpacing(5);
                    slider.setSnapToTicks(true);
                    slider.setPaintTicks(false);
                    slider.setPaintLabels(false);
                    JLabel valueLabel = new JLabel(Integer.toString(initial) + " deg");
                    final String propertyKey = key;
                    ChangeListener sliderListener = e -> {
                        int current = slider.getValue();
                        valueLabel.setText(Integer.toString(current) + " deg");
                        if (!slider.getValueIsAdjusting()) {
                            canvas.setSelectedFigurePanelCustomProperty(propertyKey, Integer.toString(current));
                        }
                    };
                    slider.addChangeListener(sliderListener);
                    this.providerPropertyEditors.put(key, slider);
                    this.providerPropertiesPanel.add(createLabeledSliderRow(label, slider, valueLabel));
                    this.providerPropertiesPanel.add(Box.createVerticalStrut(4));
                } else if (property.getType() == ProviderProperty.Type.SELECT) {
                    List<String> options = property.getOptions() == null
                            ? Collections.emptyList()
                            : property.getOptions();
                    if (options.isEmpty()) {
                        options = Collections.singletonList(value == null ? "" : value);
                    }
                    JComboBox<String> select = new JComboBox<>(options.toArray(new String[0]));
                    select.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                    if (value != null && !value.trim().isEmpty()) {
                        select.setSelectedItem(value);
                    }
                    final String propertyKey = key;
                    select.addActionListener(e -> {
                        Object selected = select.getSelectedItem();
                        String selectedValue = selected == null ? "" : selected.toString().trim();
                        canvas.setSelectedFigurePanelCustomProperty(propertyKey, selectedValue);
                        if (PAGE_ITEM_TYPE.equals(selectedType.toString())
                                && PageContentProvider.FORMAT_KEY.equals(propertyKey)) {
                            canvas.applySelectedPageFormat(selectedValue);
                        }
                    });
                    this.providerPropertyEditors.put(key, select);
                    this.providerPropertiesPanel.add(createLabeledComboRow(label, select));
                    this.providerPropertiesPanel.add(Box.createVerticalStrut(4));
                } else if (property.getType() == ProviderProperty.Type.FILE
                        || property.getType() == ProviderProperty.Type.DIRECTORY) {
                    JTextField field = createEditableField(value == null ? "" : value);
                    JButton browseButton = new JButton("Browse...");
                    browseButton.setMaximumSize(new Dimension(120, 28));
                    final String propertyKey = key;
                    int selectionMode = property.getType() == ProviderProperty.Type.DIRECTORY
                            ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY;
                    browseButton.addActionListener(e ->
                            chooseProviderPathAndRender(
                                    propertyKey,
                                    field.getText() == null ? "" : field.getText().trim(),
                                    field,
                                    selectionMode));
                    field.addActionListener(e ->
                            canvas.setSelectedFigurePanelCustomProperty(propertyKey, field.getText().trim()));
                    field.addFocusListener(new FocusAdapter() {
                        @Override
                        public void focusLost(FocusEvent e) {
                            canvas.setSelectedFigurePanelCustomProperty(propertyKey, field.getText().trim());
                        }
                    });
                    this.providerPropertyEditors.put(key, field);
                    this.providerPropertiesPanel.add(createLabeledFileRow(label, field, browseButton));
                    this.providerPropertiesPanel.add(Box.createVerticalStrut(4));
                } else if (property.getType() == ProviderProperty.Type.TEXTAREA) {
                    JTextArea area = new JTextArea(value == null ? "" : value, 6, 20);
                    area.setLineWrap(true);
                    area.setWrapStyleWord(true);
                    final String propertyKey = key;
                    final String propertyLabel = label;
                    area.addFocusListener(new FocusAdapter() {
                        @Override
                        public void focusLost(FocusEvent e) {
                            canvas.setSelectedFigurePanelCustomProperty(propertyKey, area.getText());
                        }
                    });
                    JButton editButton = new JButton("Edit");
                    editButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                    editButton.addActionListener(e -> openScriptEditorForProperty(propertyKey, propertyLabel, area));
                    this.providerPropertyEditors.put(key, area);
                    this.providerPropertiesPanel.add(createLabeledTextAreaRow(label, area, editButton));
                    this.providerPropertiesPanel.add(Box.createVerticalStrut(4));
                } else {
                    JTextField field = createEditableField(value == null ? "" : value);
                    final String propertyKey = key;
                    field.addActionListener(e ->
                            canvas.setSelectedFigurePanelCustomProperty(propertyKey, field.getText().trim()));
                    field.addFocusListener(new FocusAdapter() {
                        @Override
                        public void focusLost(FocusEvent e) {
                            canvas.setSelectedFigurePanelCustomProperty(propertyKey, field.getText().trim());
                        }
                    });
                    this.providerPropertyEditors.put(key, field);
                    this.providerPropertiesPanel.add(createLabeledFieldRow(label, field));
                    this.providerPropertiesPanel.add(Box.createVerticalStrut(4));
                }
            }

            this.providerPropertiesPanel.revalidate();
            this.providerPropertiesPanel.repaint();
        }

        private void installCanvasFileDrop() {
            this.canvas.setTransferHandler(new TransferHandler() {
                @Override
                public boolean canImport(TransferSupport support) {
                    if (support == null || !support.isDrop() || !support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        return false;
                    }
                    Point dropPoint = support.getDropLocation() == null
                            ? null
                            : support.getDropLocation().getDropPoint();
                    if (dropPoint != null) {
                        support.setDropAction(COPY);
                    }
                    return dropPoint != null;
                }

                @Override
                public boolean importData(TransferSupport support) {
                    if (!canImport(support)) {
                        return false;
                    }

                    try {
                        Transferable transferable = support.getTransferable();
                        if (transferable == null) {
                            return false;
                        }

                        @SuppressWarnings("unchecked")
                        List<File> files = (List<File>) transferable.getTransferData(DataFlavor.javaFileListFlavor);
                        if (files == null || files.isEmpty() || files.get(0) == null) {
                            return false;
                        }

                        Point dropPoint = support.getDropLocation() == null
                                ? null
                                : support.getDropLocation().getDropPoint();
                        if (!canvas.selectDroppableFigurePanelAtCanvasPoint(dropPoint)) {
                            return createFigureJPanelsForDroppedFiles(files, dropPoint);
                        }

                        String droppedPath = files.get(0).getAbsolutePath();
                        return applyDroppedFileLikeBrowse(droppedPath);
                    } catch (Throwable ignored) {
                        return false;
                    }
                }
            });
        }

        private boolean createFigureJPanelsForDroppedFiles(List<File> files, Point dropPoint) {
            if (files == null || files.isEmpty() || dropPoint == null) {
                return false;
            }

            FigureContentProvider provider = this.contentProviders.get(FIGUREJ_PANEL_TYPE);
            if (provider == null) {
                return false;
            }

            List<File> droppedFiles = new ArrayList<>();
            for (File file : files) {
                if (file != null && file.isFile()) {
                    droppedFiles.add(file);
                }
            }
            if (droppedFiles.isEmpty()) {
                return false;
            }

            double xMm = canvas.xPixelToMm(dropPoint.x);
            double yMm = canvas.yPixelToMm(dropPoint.y);
            double panelSizeMm = DROPPED_PANEL_SIZE_MM;
            double gapMm = getNudgeStepMm();
            int fileCount = droppedFiles.size();
            int columnCount = (int) Math.ceil(Math.sqrt(fileCount));
            InfiniteCanvas.FigurePanelItem page = canvas.findFigurePanelAt(xMm, yMm);
            if (fileCount > 1 && canvas.isPage(page)) {
                double usableWidthMm = page.widthMm - 2 * PAGE_DROP_MARGIN_MM;
                double usableHeightMm = page.heightMm - 2 * PAGE_DROP_MARGIN_MM;
                DroppedFileGrid grid = fitDroppedFileGrid(fileCount, usableWidthMm, usableHeightMm, gapMm);
                if (grid.panelSizeMm < InfiniteCanvas.MIN_PANEL_SIZE_MM) {
                    grid = fitDroppedFileGrid(fileCount, usableWidthMm, usableHeightMm, 0.0);
                }
                if (grid.panelSizeMm < InfiniteCanvas.MIN_PANEL_SIZE_MM) {
                    return false;
                }
                xMm = page.xMm + PAGE_DROP_MARGIN_MM;
                yMm = page.yMm + PAGE_DROP_MARGIN_MM;
                columnCount = grid.columns;
                panelSizeMm = grid.panelSizeMm;
                gapMm = grid.gapMm;
            }
            for (int index = 0; index < fileCount; index++) {
                File file = droppedFiles.get(index);
                int column = index % columnCount;
                int row = index / columnCount;
                double panelXmm = xMm + column * (panelSizeMm + gapMm);
                double panelYmm = yMm + row * (panelSizeMm + gapMm);

                canvas.createFigureJRectAndSelect(panelXmm, panelYmm, panelSizeMm, panelSizeMm);
                canvas.setSelectedFigurePanelLabelText(alphabeticPanelLabel(index), true);
                canvas.setSelectedFigurePanelCustomProperty(SOURCE_FILE_PROPERTY_KEY, file.getAbsolutePath());
                renderSelectedPanelContent(provider, FIGUREJ_PANEL_TYPE, true);
            }
            return true;
        }

        private static DroppedFileGrid fitDroppedFileGrid(int fileCount, double widthMm, double heightMm,
                double gapMm) {
            int bestColumns = 1;
            int bestImbalance = Integer.MAX_VALUE;
            double bestSizeMm = 0.0;
            double bestGapMm = gapMm;
            for (int columns = 1; columns <= fileCount; columns++) {
                int rows = 1 + (fileCount - 1) / columns;
                double candidateGapMm = gapMm;
                double spareWidthMm = widthMm - columns * DROPPED_PANEL_SIZE_MM;
                double spareHeightMm = heightMm - rows * DROPPED_PANEL_SIZE_MM;
                if (spareWidthMm >= 0.0 && spareHeightMm >= 0.0) {
                    // Prefer 5 cm panels when a narrower gap makes them fit.
                    if (columns > 1) {
                        candidateGapMm = Math.min(candidateGapMm, spareWidthMm / (columns - 1));
                    }
                    if (rows > 1) {
                        candidateGapMm = Math.min(candidateGapMm, spareHeightMm / (rows - 1));
                    }
                }
                double widthPerPanelMm = (widthMm - (columns - 1) * candidateGapMm) / columns;
                double heightPerPanelMm = (heightMm - (rows - 1) * candidateGapMm) / rows;
                double sizeMm = Math.min(DROPPED_PANEL_SIZE_MM, Math.min(widthPerPanelMm, heightPerPanelMm));
                int imbalance = Math.abs(columns - rows);
                if (sizeMm > bestSizeMm || (sizeMm == bestSizeMm && imbalance < bestImbalance)) {
                    bestColumns = columns;
                    bestImbalance = imbalance;
                    bestSizeMm = sizeMm;
                    bestGapMm = candidateGapMm;
                }
            }
            return new DroppedFileGrid(bestColumns, bestSizeMm, bestGapMm);
        }

        private static final class DroppedFileGrid {
            private final int columns;
            private final double panelSizeMm;
            private final double gapMm;

            private DroppedFileGrid(int columns, double panelSizeMm, double gapMm) {
                this.columns = columns;
                this.panelSizeMm = panelSizeMm;
                this.gapMm = gapMm;
            }
        }

        private String alphabeticPanelLabel(int zeroBasedIndex) {
            int value = Math.max(0, zeroBasedIndex) + 1;
            StringBuilder label = new StringBuilder();
            while (value > 0) {
                value--;
                label.append((char) ('A' + value % 26));
                value /= 26;
            }
            return label.reverse().toString();
        }

        private boolean applyDroppedFileLikeBrowse(String selectedPath) {
            if (selectedPath == null || selectedPath.trim().isEmpty()) {
                return false;
            }

            InfiniteCanvas.FigurePanelItem panel = canvas.selectedFigurePanel;
            if (panel != null && panel.linkGroupId > 0 && canvas.isLinkedImagePanel(panel)) {
                FigureContentProvider provider = contentProviders.get(FIGUREJ_PANEL_TYPE);
                if (provider == null) {
                    return false;
                }
                double dpi = parsePositiveOrDefault(figureDpiField.getText(), DEFAULT_FIGURE_DPI);
                figureDpiField.setText(formatCompact(dpi));
                canvas.renderFigurePanelContent(panel, provider, FIGUREJ_PANEL_TYPE, dpi, false, selectedPath);
                return true;
            }

            Object selectedType = this.panelTypeCombo.getSelectedItem();
            if (selectedType == null) {
                return false;
            }

            FigureContentProvider provider = this.contentProviders.get(selectedType.toString());
            if (provider == null) {
                return false;
            }

            String filePropertyKey = findFirstFilePropertyKey(provider);

            if (filePropertyKey == null) {
                return false;
            }

            applySelectedFilePathAndRender(filePropertyKey, selectedPath);
            return true;
        }

        private void applySelectedFilePathAndRender(String propertyKey, String selectedPath) {
            if (propertyKey == null || propertyKey.trim().isEmpty()) {
                return;
            }
            if (selectedPath == null || selectedPath.trim().isEmpty()) {
                return;
            }
            canvas.setSelectedFigurePanelCustomProperty(propertyKey, selectedPath);
            renderSelectedPanelContent();
        }

        private String findFirstFilePropertyKey(FigureContentProvider provider) {
            if (provider == null) {
                return null;
            }
            List<ProviderProperty> properties = provider.getCustomProperties();
            if (properties == null) {
                return null;
            }
            for (ProviderProperty property : properties) {
                if (property != null && property.getType() == ProviderProperty.Type.FILE
                        && property.getKey() != null && !property.getKey().trim().isEmpty()) {
                    return property.getKey();
                }
            }
            return null;
        }

        private void chooseProviderPathAndRender(String propertyKey, String currentPath, JTextField fieldToUpdate,
                int selectionMode) {
            if (propertyKey == null || propertyKey.trim().isEmpty()) {
                return;
            }
            JFileChooser chooser = new JFileChooser();
            chooser.setFileSelectionMode(selectionMode);
            if (currentPath != null && !currentPath.trim().isEmpty()) {
                chooser.setSelectedFile(new File(currentPath.trim()));
            }
            int choice = chooser.showOpenDialog(this);
            if (choice != JFileChooser.APPROVE_OPTION || chooser.getSelectedFile() == null) {
                return;
            }
            String selectedPath = chooser.getSelectedFile().getAbsolutePath();
            if (fieldToUpdate != null) {
                fieldToUpdate.setText(selectedPath);
            }
            applySelectedFilePathAndRender(propertyKey, selectedPath);
        }

        private void applyColorButtonAppearance(JButton button, String rawHex) {
            String hex = normalizeHex(rawHex, "#4A90E2");
            Color color = parseColorOrDefault(hex, Color.decode("#4A90E2"));
            button.putClientProperty("colorHex", hex);
            button.setText(hex);
            button.setBackground(color);
            button.setOpaque(true);
            button.setForeground(idealTextColor(color));
        }

        private String normalizeHex(String raw, String fallback) {
            if (raw == null || raw.trim().isEmpty()) {
                return fallback;
            }
            String candidate = raw.trim();
            if (!candidate.startsWith("#")) {
                candidate = "#" + candidate;
            }
            try {
                Color.decode(candidate);
                return candidate.toUpperCase(Locale.US);
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }

        private Color parseColorOrDefault(String hex, Color fallback) {
            if (hex == null || hex.trim().isEmpty()) {
                return fallback;
            }
            try {
                return Color.decode(hex.trim());
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }

        private Color idealTextColor(Color bg) {
            double luminance = (0.2126 * bg.getRed() + 0.7152 * bg.getGreen() + 0.0722 * bg.getBlue()) / 255.0;
            return luminance < 0.45 ? Color.WHITE : Color.BLACK;
        }

        private String toHex(Color color) {
            return String.format(Locale.US, "#%02X%02X%02X", color.getRed(), color.getGreen(), color.getBlue());
        }

        private void openScriptEditorForProperty(String propertyKey, String propertyLabel, JTextArea sourceArea) {
            if (propertyKey == null || sourceArea == null) {
                return;
            }

            FigurePanelSnapshot snapshot = this.canvas.getSelectedFigurePanelSnapshot();
            if (snapshot == null || snapshot.isGuideSelection) {
                return;
            }
            final int editTargetItemId = snapshot.selectedItemId;

            Object selectedType = this.panelTypeCombo.getSelectedItem();
            String providerType = selectedType == null ? "" : selectedType.toString();
            String syntaxStyle = inferScriptSyntaxStyle(providerType, propertyKey);
            Window owner = SwingUtilities.getWindowAncestor(this);
            FigScriptEditor.openOrFocusTab(
                    owner,
                    editTargetItemId,
                    providerType,
                    propertyKey,
                    propertyLabel,
                    sourceArea.getText(),
                    syntaxStyle,
                    new FigScriptEditor.PanelCallbacks() {
                        @Override
                        public void onUpdateRequested(int panelItemId, String callbackPropertyKey, String updatedCode) {
                            String safeCode = updatedCode == null ? "" : updatedCode;
                            canvas.setFigurePanelCustomPropertyByItemId(panelItemId, callbackPropertyKey, safeCode);
                            FigurePanelSnapshot selected = canvas.getSelectedFigurePanelSnapshot();
                            if (selected != null
                                    && !selected.isGuideSelection
                                    && selected.selectedItemId == panelItemId) {
                                JComponent editor = providerPropertyEditors.get(callbackPropertyKey);
                                if (editor instanceof JTextArea) {
                                    ((JTextArea) editor).setText(safeCode);
                                }
                            }
                        }

                        @Override
                        public void onRenderRequested(int panelItemId, String callbackPropertyKey, String updatedCode) {
                            onUpdateRequested(panelItemId, callbackPropertyKey, updatedCode);
                            if (TextContentProvider.TYPE_NAME.equals(providerType)) {
                                TextContentProvider.captureFont().forEach((key, value) ->
                                        canvas.setFigurePanelCustomPropertyByItemId(panelItemId, key, value));
                            }
                            renderFigurePanelByItemId(panelItemId);
                        }

                        @Override
                        public void onTabSelected(int panelItemId) {
                            suppressScriptEditorPanelSync = true;
                            try {
                                canvas.selectFigurePanelByItemId(panelItemId);
                            } finally {
                                suppressScriptEditorPanelSync = false;
                            }
                        }
                    });
        }

        private String inferScriptSyntaxStyle(String providerType, String propertyKey) {
            if (!"code".equalsIgnoreCase(propertyKey == null ? "" : propertyKey.trim())) {
                return FigScriptEditor.SYNTAX_PLAIN_TEXT;
            }
            if ("Matplotlib".equalsIgnoreCase(providerType == null ? "" : providerType.trim())) {
                return FigScriptEditor.SYNTAX_PYTHON;
            }
            return FigScriptEditor.SYNTAX_PLAIN_TEXT;
        }

        private Map<String, FigureContentProvider> discoverContentProviders() {
            Map<String, FigureContentProvider> providers = new LinkedHashMap<>();
            loadProvidersFromServiceLoader(providers, null);
            loadProvidersFromServiceLoader(providers, FigureContentProvider.class.getClassLoader());
            loadProvidersFromServiceLoader(providers, Thread.currentThread().getContextClassLoader());

            // Ensure built-in providers are always used for canonical type names,
            // even when older duplicate providers are found via ServiceLoader.
            FigureContentProvider figurejProvider = new FigureJContentPovider();
            providers.put(figurejProvider.getTypeName(), figurejProvider);
            FigureContentProvider textProvider = new TextContentProvider();
            providers.put(textProvider.getTypeName(), textProvider);
            FigureContentProvider plainColorProvider = new PlainColorContentProvider();
            providers.put(plainColorProvider.getTypeName(), plainColorProvider);
            FigureContentProvider activeImageProvider = new ActiveImageContentProvider();
            providers.put(activeImageProvider.getTypeName(), activeImageProvider);
            FigureContentProvider macroProvider = new IJMacroContentProvider();
            providers.put(macroProvider.getTypeName(), macroProvider);
            FigureContentProvider pageProvider = new PageContentProvider();
            providers.put(pageProvider.getTypeName(), pageProvider);

            if (providers.isEmpty()) {
                providers.put("None", null);
            }

            return Collections.unmodifiableMap(providers);
        }

        private void loadProvidersFromServiceLoader(Map<String, FigureContentProvider> providers,
                ClassLoader classLoader) {
            try {
                ServiceLoader<FigureContentProvider> loader = classLoader == null
                        ? ServiceLoader.load(FigureContentProvider.class)
                        : ServiceLoader.load(FigureContentProvider.class, classLoader);
                java.util.Iterator<ServiceLoader.Provider<FigureContentProvider>> entries =
                        loader.stream().iterator();
                int consecutiveFailures = 0;
                while (consecutiveFailures < 25) {
                    ServiceLoader.Provider<FigureContentProvider> entry;
                    try {
                        // The service iterator instantiates eagerly; a provider
                        // with missing runtime dependencies (for example
                        // BigVolumeBrowser on a machine without that update
                        // site) throws here. The failed name is already
                        // consumed, so the remaining providers can be resumed.
                        if (!entries.hasNext()) {
                            break;
                        }
                        entry = entries.next();
                        consecutiveFailures = 0;
                    } catch (Throwable ex) {
                        consecutiveFailures++;
                        // Dedupe on the message: a permanently missing optional
                        // dependency must not repeat on every discovery pass.
                        String message = "FigSpace: skipping a content provider that could not be loaded: " + ex;
                        if (LOGGED_PROVIDER_FAILURES.add(message)) {
                            logDiscoveryIssue(message);
                        }
                        continue;
                    }
                    try {
                        FigureContentProvider provider = entry.get();
                        if (provider == null || provider.getTypeName() == null
                                || provider.getTypeName().trim().isEmpty()) {
                            continue;
                        }
                        providers.put(provider.getTypeName(), provider);
                    } catch (Throwable ex) {
                        logDiscoveryIssue("FigSpace: skipping content provider "
                                + entry.type().getName() + ": " + ex);
                    }
                }
            } catch (Throwable ex) {
                logDiscoveryIssue("FigSpace: content provider discovery failed: " + ex);
            }
        }

        private void logDiscoveryIssue(String message) {
            System.err.println(message);
            try {
                ij.IJ.log(message);
            } catch (Throwable ignored) {
                // Headless environments may not have an active ImageJ instance.
            }
        }

        private void renderSelectedPanelContent() {
            Object selectedType = this.panelTypeCombo.getSelectedItem();
            if (selectedType == null) {
                return;
            }

            FigureContentProvider provider = this.contentProviders.get(selectedType.toString());
            if (provider == null) {
                return;
            }

            double dpi = parsePositiveOrDefault(this.figureDpiField.getText(), DEFAULT_FIGURE_DPI);
            this.figureDpiField.setText(formatCompact(dpi));
            canvas.renderSelectedFigurePanelContent(provider, selectedType.toString(), dpi, false);
        }

        private void renderSelectedPanelContent(FigureContentProvider provider, String typeName,
                boolean headlessViewFinder) {
            if (provider == null || typeName == null) {
                return;
            }
            double dpi = parsePositiveOrDefault(this.figureDpiField.getText(), DEFAULT_FIGURE_DPI);
            this.figureDpiField.setText(formatCompact(dpi));
            canvas.renderSelectedFigurePanelContent(provider, typeName, dpi, headlessViewFinder);
        }

        private void renderFigurePanelByItemId(int panelItemId) {
            renderFigurePanelByItemId(panelItemId, false);
        }

        private void renderFigurePanelByItemId(int panelItemId, boolean headlessViewFinder) {
            suppressScriptEditorPanelSync = true;
            try {
                if (!canvas.selectFigurePanelByItemId(panelItemId)) {
                    return;
                }
            } finally {
                suppressScriptEditorPanelSync = false;
            }
            if (!headlessViewFinder) {
                renderSelectedPanelContent();
                return;
            }
            FigurePanelSnapshot snapshot = canvas.getSelectedFigurePanelSnapshot();
            if (snapshot == null || snapshot.typeName == null) {
                return;
            }
            FigureContentProvider provider = contentProviders.get(snapshot.typeName);
            if (provider != null) {
                renderSelectedPanelContent(provider, snapshot.typeName, true);
            }
        }

        private boolean assignActiveImageToPanel(int panelItemId) {
            FigureContentProvider provider = contentProviders.get("Active Image");
            if (provider == null || ij.WindowManager.getCurrentImage() == null) {
                return false;
            }
            InfiniteCanvas.FigurePanelItem previousSelection = canvas.selectedFigurePanel;
            suppressScriptEditorPanelSync = true;
            try {
                if (!canvas.selectFigurePanelByItemId(panelItemId)) {
                    return false;
                }
                canvas.setSelectedFigurePanelType(provider.getTypeName());
                renderSelectedPanelContent(provider, provider.getTypeName(), true);
                return true;
            } finally {
                canvas.setSelectedFigurePanel(previousSelection);
                suppressScriptEditorPanelSync = false;
            }
        }

        private boolean assignImageToPanel(int panelItemId, String filepath) {
            if (filepath == null || filepath.trim().isEmpty()) {
                return false;
            }
            FigureContentProvider provider = contentProviders.get(FIGUREJ_PANEL_TYPE);
            if (provider == null) {
                return false;
            }

            InfiniteCanvas.FigurePanelItem previousSelection = canvas.selectedFigurePanel;
            suppressScriptEditorPanelSync = true;
            try {
                if (!canvas.selectFigurePanelByItemId(panelItemId)
                        || !canvas.configureSelectedPanelImage(filepath.trim())) {
                    return false;
                }
                renderSelectedPanelContent(provider, FIGUREJ_PANEL_TYPE, true);
                return true;
            } finally {
                canvas.setSelectedFigurePanel(previousSelection);
                suppressScriptEditorPanelSync = false;
            }
        }

        private void clearSelectedPanelCustomProperties() {
            this.canvas.clearSelectedFigurePanelCustomProperties();
        }

        private void splitSelectedPanel(SplitOrientation orientation) {
            int count = parseSplitCount(this.nestedSplitCountField.getText(), 2);
            this.nestedSplitCountField.setText(Integer.toString(count));
            boolean applied = this.canvas.splitSelectedFigurePanel(count, orientation);
            if (!applied) {
                JOptionPane.showMessageDialog(this,
                        "Select a panel that can be split into " + count + " rectangles.",
                        "Split Unavailable",
                        JOptionPane.WARNING_MESSAGE);
            }
        }

        private int parseSplitCount(String raw, int fallback) {
            if (raw == null || raw.trim().isEmpty()) {
                return fallback;
            }
            try {
                int parsed = Integer.parseInt(raw.trim());
                return Math.max(2, parsed);
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }

        private void removeSelectedNestedRect() {
            boolean removed = this.canvas.removeSelectedFigurePanelByMerge();
            if (!removed) {
                JOptionPane.showMessageDialog(this,
                        "Select a nested rectangle to remove.",
                        "Remove Unavailable",
                        JOptionPane.WARNING_MESSAGE);
            }
        }

        private void installDeleteKeyBinding() {
            JComponent root = getRootPane();
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke("DELETE"), "delete-selected-item");
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke("BACK_SPACE"), "delete-selected-item");
            root.getActionMap().put("delete-selected-item", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    canvas.deleteSelectedItem();
                }
            });
        }

        private void installCopyPasteKeyBinding() {
            JComponent root = getRootPane();
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke("meta C"), "copy-selected-item");
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke("ctrl C"), "copy-selected-item");
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke("meta V"), "paste-selected-item");
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke("ctrl V"), "paste-selected-item");

            root.getActionMap().put("copy-selected-item", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    if (isTextInputFocused()) {
                        return;
                    }
                    canvas.copySelectedFigurePanels();
                }
            });

            root.getActionMap().put("paste-selected-item", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    if (isTextInputFocused()) {
                        return;
                    }
                    canvas.pasteCopiedFigurePanels(5.0, 5.0);
                }
            });
        }

        private void installSelectAllKeyBinding() {
            JComponent root = getRootPane();
            root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke("ctrl A"), "select-all-panels");
            root.getActionMap().put("select-all-panels", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    if (!isTextInputFocused()) {
                        canvas.selectAllFigurePanels();
                    }
                }
            });
        }

        private boolean isTextInputFocused() {
            Component focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            return focusOwner instanceof JTextComponent;
        }

        private void installSpacePanKeyListener() {
            KeyboardFocusManager manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
            java.awt.KeyEventDispatcher dispatcher = event -> {
                if (event.getKeyCode() != java.awt.event.KeyEvent.VK_SPACE) {
                    return false;
                }
                if (event.getID() == java.awt.event.KeyEvent.KEY_RELEASED) {
                    canvas.spacePanDown = false;
                }
                if (manager.getFocusedWindow() != this || isTextInputFocused()) {
                    return false;
                }
                if (event.getID() == java.awt.event.KeyEvent.KEY_PRESSED) {
                    canvas.spacePanDown = true;
                }
                return true;
            };
            manager.addKeyEventDispatcher(dispatcher);
            addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowDeactivated(java.awt.event.WindowEvent event) {
                    canvas.spacePanDown = false;
                }

                @Override
                public void windowClosed(java.awt.event.WindowEvent event) {
                    manager.removeKeyEventDispatcher(dispatcher);
                }
            });
        }

        private void installArrowKeyBinding() {
            JComponent target = this.canvas;
            target.getInputMap(JComponent.WHEN_FOCUSED)
                    .put(KeyStroke.getKeyStroke("LEFT"), "nudge-selected-left");
            target.getInputMap(JComponent.WHEN_FOCUSED)
                    .put(KeyStroke.getKeyStroke("RIGHT"), "nudge-selected-right");
            target.getInputMap(JComponent.WHEN_FOCUSED)
                    .put(KeyStroke.getKeyStroke("UP"), "nudge-selected-up");
            target.getInputMap(JComponent.WHEN_FOCUSED)
                    .put(KeyStroke.getKeyStroke("DOWN"), "nudge-selected-down");

            target.getActionMap().put("nudge-selected-left", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    canvas.nudgeSelectedFigurePanel(-getNudgeStepMm(), 0.0);
                }
            });
            target.getActionMap().put("nudge-selected-right", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    canvas.nudgeSelectedFigurePanel(getNudgeStepMm(), 0.0);
                }
            });
            target.getActionMap().put("nudge-selected-up", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    canvas.nudgeSelectedFigurePanel(0.0, -getNudgeStepMm());
                }
            });
            target.getActionMap().put("nudge-selected-down", new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    canvas.nudgeSelectedFigurePanel(0.0, getNudgeStepMm());
                }
            });
        }

        private double getNudgeStepMm() {
            double nudgeMm = parsePositiveOrDefault(this.figureNudgeField.getText(), DEFAULT_NUDGE_MM);
            this.figureNudgeField.setText(formatCompact(nudgeMm));
            return nudgeMm;
        }

        private void resetViewToOrigin() {
            JViewport viewport = scrollPane.getViewport();
            canvas.fitAllFigurePanelsInViewport(viewport);
        }

        private void newFigure() {
            Object[] options = { "New Figure", "Cancel" };
            int choice = JOptionPane.showOptionDialog(this,
                    "Start a new figure? All current panels, guides, and unsaved changes will be discarded.",
                    "New Figure", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                    null, options, options[1]);
            if (choice != 0) return;

            FigScriptEditor.clearFigureTabs();
            clearFigureContents();
        }

        private void clearFigureContents() {
            canvas.renderWaitOverlay.reset();
            copiedSourceRegion = null;
            canvas.copiedFigurePanelStates.clear();
            canvas.copiedPanelLabelStyle = null;
            canvas.copiedDisplaySettings = null;
            canvas.copiedLutSettings = null;
            canvas.activeFigurePanel = null;
            canvas.lastClickedPanel = null;
            canvas.marqueeClickPanel = null;
            canvas.marqueeStartPointPx = null;
            canvas.marqueeCurrentPointPx = null;
            canvas.nestedDragStartPointPx = null;
            canvas.nestedDragCurrentPointPx = null;
            canvas.nestedDragStarted = false;
            canvas.drawStartPointPx = null;
            canvas.activeSplitHandle = null;
            canvas.draggedGuideOrientation = 0;
            canvas.activeGuideOrientation = 0;
            canvas.activeGuideIndex = -1;
            canvas.panAnchorView = null;
            canvas.panAnchorPointer = null;
            figureDpiField.setText(formatCompact(DEFAULT_FIGURE_DPI));
            figureNudgeField.setText(formatCompact(DEFAULT_NUDGE_MM));
            canvas.setLabelCornerSnapThresholdMm(DEFAULT_NUDGE_MM);
            nestedSplitCountField.setText("2");
            figurePreviewCheckBox.setSelected(false);
            canvas.setPreviewMode(false);
            canvas.applyStateSnapshot(new InfiniteCanvas.CanvasStateSnapshot(1.0,
                    Collections.emptyList(), Collections.emptyList(), Collections.emptyList()));
            statusMouseXmm = 0.0;
            statusMouseYmm = 0.0;
            updateStatusLine(canvas.getSelectedFigurePanelSnapshot());
            resetViewToOrigin();
        }

        private void saveToXml() {
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Save FigSpace XML");
            chooser.setFileFilter(new FileNameExtensionFilter("FigSpace XML (*.xml)", "xml"));

            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }

            File file = chooser.getSelectedFile();
            if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".xml")) {
                file = new File(file.getParentFile(), file.getName() + ".xml");
            }

            try {
                InfiniteCanvas.CanvasStateSnapshot snapshot = canvas.captureStateSnapshot();
                Point viewPos = scrollPane.getViewport().getViewPosition();

                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                DocumentBuilder builder = factory.newDocumentBuilder();
                Document document = builder.newDocument();

                Element root = document.createElement("fig_space");
                root.setAttribute("version", "1");
                root.setAttribute("applicationVersion", VERSION);
                document.appendChild(root);

                Element figureElement = document.createElement("figure");
                figureElement.setAttribute("dpi",
                        formatCompact(parsePositiveOrDefault(this.figureDpiField.getText(), DEFAULT_FIGURE_DPI)));
                figureElement.setAttribute("nudgeMm",
                        formatCompact(parsePositiveOrDefault(this.figureNudgeField.getText(), DEFAULT_NUDGE_MM)));
                root.appendChild(figureElement);

                Element viewElement = document.createElement("view");
                viewElement.setAttribute("zoom", formatCompact(snapshot.zoom));
                viewElement.setAttribute("viewX", Integer.toString(viewPos.x));
                viewElement.setAttribute("viewY", Integer.toString(viewPos.y));
                root.appendChild(viewElement);

                Element guidesElement = document.createElement("guides");
                for (double xMm : snapshot.verticalGuidesMm) {
                    Element guide = document.createElement("guide");
                    guide.setAttribute("orientation", "vertical");
                    guide.setAttribute("valueMm", formatCompact(xMm));
                    guidesElement.appendChild(guide);
                }
                for (double yMm : snapshot.horizontalGuidesMm) {
                    Element guide = document.createElement("guide");
                    guide.setAttribute("orientation", "horizontal");
                    guide.setAttribute("valueMm", formatCompact(yMm));
                    guidesElement.appendChild(guide);
                }
                root.appendChild(guidesElement);

                Element panelsElement = document.createElement("figure_panels");
                for (InfiniteCanvas.FigurePanelState panel : snapshot.figurePanels) {
                    Element panelElement = document.createElement("panel");
                    panelElement.setAttribute("xMm", formatCompact(panel.xMm));
                    panelElement.setAttribute("yMm", formatCompact(panel.yMm));
                    panelElement.setAttribute("widthMm", formatCompact(panel.widthMm));
                    panelElement.setAttribute("heightMm", formatCompact(panel.heightMm));
                    panelElement.setAttribute("imageId", Integer.toString(panel.internalImageId));
                    if (panel.linkGroupId > 0) {
                        panelElement.setAttribute("linkGroup", Integer.toString(panel.linkGroupId));
                    }
                    if (panel.parentPanelIndex >= 0) {
                        panelElement.setAttribute("parentIndex", Integer.toString(panel.parentPanelIndex));
                    }
                    if (panel.splitOrientation != null) {
                        panelElement.setAttribute("splitOrientation", panel.splitOrientation.name());
                        panelElement.setAttribute("splitGapMm", formatCompact(panel.splitGapMm));
                    }
                    if (panel.typeName != null) {
                        panelElement.setAttribute("type", panel.typeName);
                    }
                    String dataSourcePath = panel.imageData != null
                            ? panel.imageData.getFilePath()
                            : panel.dataSource;
                    if (dataSourcePath != null && !dataSourcePath.trim().isEmpty()) {
                        panelElement.setAttribute("dataSource", dataSourcePath);
                    }
                    if (panel.sourceRectCoords != null && !panel.sourceRectCoords.trim().isEmpty()) {
                        panelElement.setAttribute("sourceRectCoords", panel.sourceRectCoords);
                    }
                    if (!Double.isNaN(panel.sourceRectPanelWidthMm)) {
                        panelElement.setAttribute("sourceRectPanelWidthMm", formatCompact(panel.sourceRectPanelWidthMm));
                    }
                    if (!Double.isNaN(panel.sourceRectPanelHeightMm)) {
                        panelElement.setAttribute("sourceRectPanelHeightMm", formatCompact(panel.sourceRectPanelHeightMm));
                    }
                    if (panel.customProperties != null && !panel.customProperties.isEmpty()) {
                        Element customPropertiesElement = document.createElement("custom_properties");
                        for (Map.Entry<String, String> entry : panel.customProperties.entrySet()) {
                            if (entry.getKey() == null || entry.getKey().trim().isEmpty() || entry.getValue() == null) {
                                continue;
                            }
                            Element propertyElement = document.createElement("property");
                            propertyElement.setAttribute("key", entry.getKey());
                            propertyElement.setAttribute("value", entry.getValue());
                            customPropertiesElement.appendChild(propertyElement);
                        }
                        panelElement.appendChild(customPropertiesElement);
                    }
                    if (panel.labelText != null && !panel.labelText.trim().isEmpty()) {
                        panelElement.setAttribute("labelText", panel.labelText);
                    }
                    panelElement.setAttribute("labelOffsetXmm", formatCompact(panel.labelOffsetXmm));
                    panelElement.setAttribute("labelOffsetYmm", formatCompact(panel.labelOffsetYmm));
                    if (panel.labelFontName != null && !panel.labelFontName.trim().isEmpty()) {
                        panelElement.setAttribute("labelFontName", panel.labelFontName);
                    }
                    panelElement.setAttribute("labelFontStyle", Integer.toString(panel.labelFontStyle));
                    panelElement.setAttribute("labelFontSize", Integer.toString(panel.labelFontSize));
                    if (panel.labelColorHex != null && !panel.labelColorHex.trim().isEmpty()) {
                        panelElement.setAttribute("labelColorHex", panel.labelColorHex);
                    }
                    if (panel.imageContent != null) {
                        panelElement.setAttribute("imageFormat", "png");
                        panelElement.setAttribute("imageBase64", encodeImageToBase64(panel.imageContent));
                    }
                    if (panel.svgFragment != null && !panel.svgFragment.trim().isEmpty()) {
                        Element svgFragmentElement = document.createElement("svgFragment");
                        svgFragmentElement.setTextContent(panel.svgFragment);
                        panelElement.appendChild(svgFragmentElement);
                    }
                    if (panel.renderedImageWidthPx > 0) {
                        panelElement.setAttribute("renderedImageWidthPx", Integer.toString(panel.renderedImageWidthPx));
                    }
                    if (panel.renderedImageHeightPx > 0) {
                        panelElement.setAttribute("renderedImageHeightPx", Integer.toString(panel.renderedImageHeightPx));
                    }
                    writeDataSourceElement(document, panelElement, panel.imageData);
                    panelsElement.appendChild(panelElement);
                }
                root.appendChild(panelsElement);

                TransformerFactory transformerFactory = TransformerFactory.newInstance();
                Transformer transformer = transformerFactory.newTransformer();
                transformer.setOutputProperty(OutputKeys.INDENT, "yes");
                transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
                try (java.io.OutputStream output = new java.io.BufferedOutputStream(
                        new java.io.FileOutputStream(file))) {
                    transformer.transform(new DOMSource(document), new StreamResult(output));
                }
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this,
                        "Failed to save XML:\n" + ex.getMessage(),
                        "Save Failed",
                        JOptionPane.ERROR_MESSAGE);
            }
        }

        private void exportToSvg() {
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Export Figure as SVG");
            chooser.setFileFilter(new FileNameExtensionFilter("Scalable Vector Graphics (*.svg)", "svg"));

            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }

            File file = chooser.getSelectedFile();
            if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".svg")) {
                file = new File(file.getParentFile(), file.getName() + ".svg");
            }

            try {
                if (!exportFigureToSvg(file)) {
                    JOptionPane.showMessageDialog(this,
                            "No panels available to export.",
                            "Export SVG",
                            JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this,
                        "Failed to export SVG:\n" + ex.getMessage(),
                        "Export Failed",
                        JOptionPane.ERROR_MESSAGE);
            }
        }

        private boolean exportFigureToSvg(File file) throws java.io.IOException {
            InfiniteCanvas.CanvasStateSnapshot snapshot = canvas.captureStateSnapshot();
            if (snapshot == null || snapshot.figurePanels == null || snapshot.figurePanels.isEmpty()) return false;
            if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".svg")) {
                file = new File(file.getParentFile(), file.getName() + ".svg");
            }
            double dpi = parsePositiveOrDefault(this.figureDpiField.getText(), DEFAULT_FIGURE_DPI);
            writeFigureSvg(file, snapshot, dpi);
            return true;
        }

        private void writeFigureSvg(File file, InfiniteCanvas.CanvasStateSnapshot snapshot, double dpi) throws java.io.IOException {
            double minXmm = Double.POSITIVE_INFINITY;
            double minYmm = Double.POSITIVE_INFINITY;
            double maxXmm = Double.NEGATIVE_INFINITY;
            double maxYmm = Double.NEGATIVE_INFINITY;
            List<InfiniteCanvas.FigurePanelState> pageStates = new ArrayList<>();

            for (InfiniteCanvas.FigurePanelState panel : snapshot.figurePanels) {
                if (panel == null) {
                    continue;
                }
                if (isPageState(panel)) {
                    pageStates.add(panel);
                }
                minXmm = Math.min(minXmm, panel.xMm);
                minYmm = Math.min(minYmm, panel.yMm);
                maxXmm = Math.max(maxXmm, panel.xMm + panel.widthMm);
                maxYmm = Math.max(maxYmm, panel.yMm + panel.heightMm);
            }

            if (!Double.isFinite(minXmm) || !Double.isFinite(minYmm)
                    || !Double.isFinite(maxXmm) || !Double.isFinite(maxYmm)) {
                throw new java.io.IOException("Could not determine figure bounds.");
            }

            double figureWidthMm = Math.max(1e-6, maxXmm - minXmm);
            double figureHeightMm = Math.max(1e-6, maxYmm - minYmm);
            double a4WidthMm = 210.0;
            double a4HeightMm = 297.0;
            boolean hasPages = !pageStates.isEmpty();
            InfiniteCanvas.FigurePanelState firstPage = hasPages ? pageStates.get(0) : null;
            double documentWidthMm = hasPages ? Math.max(1e-6, firstPage.widthMm) : a4WidthMm;
            double documentHeightMm = hasPages ? Math.max(1e-6, firstPage.heightMm) : a4HeightMm;
            double translateXmm = hasPages
                    ? -firstPage.xMm
                    : (a4WidthMm - figureWidthMm) * 0.5 - minXmm;
            double translateYmm = hasPages
                    ? -firstPage.yMm
                    : (a4HeightMm - figureHeightMm) * 0.5 - minYmm;

            boolean[] panelsWithChildren = new boolean[snapshot.figurePanels.size()];
            for (int i = 0; i < snapshot.figurePanels.size(); i++) {
                InfiniteCanvas.FigurePanelState panel = snapshot.figurePanels.get(i);
                if (panel == null) {
                    continue;
                }
                if (panel.parentPanelIndex >= 0 && panel.parentPanelIndex < panelsWithChildren.length) {
                    panelsWithChildren[panel.parentPanelIndex] = true;
                }
            }

            StringBuilder svg = new StringBuilder(8192);
            svg.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" xmlns:sodipodi=\"http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd\" xmlns:inkscape=\"http://www.inkscape.org/namespaces/inkscape\"");
            svg.append(" version=\"1.1\"");
            svg.append(" width=\"").append(formatCompact(documentWidthMm)).append("mm\"");
            svg.append(" height=\"").append(formatCompact(documentHeightMm)).append("mm\"");
            svg.append(" viewBox=\"0 0 ").append(formatCompact(documentWidthMm)).append(' ')
                    .append(formatCompact(documentHeightMm)).append("\">\n");
            if (hasPages) {
                svg.append("  <sodipodi:namedview id=\"namedview1\" pagecolor=\"#ffffff\" bordercolor=\"#666666\" inkscape:deskcolor=\"#d1d1d1\">\n");
                for (int pageIndex = 0; pageIndex < pageStates.size(); pageIndex++) {
                    InfiniteCanvas.FigurePanelState page = pageStates.get(pageIndex);
                    String pageTitle = page.customProperties == null
                            ? null : page.customProperties.get(PageContentProvider.TITLE_KEY);
                    if (pageTitle == null || pageTitle.trim().isEmpty()) {
                        pageTitle = "page_" + (pageIndex + 1);
                    }
                    svg.append("    <inkscape:page x=\"")
                            .append(formatCompact(page.xMm + translateXmm))
                            .append("\" y=\"").append(formatCompact(page.yMm + translateYmm))
                            .append("\" width=\"").append(formatCompact(Math.max(1e-6, page.widthMm)))
                            .append("\" height=\"").append(formatCompact(Math.max(1e-6, page.heightMm)))
                            .append("\" label=\"").append(escapeXml(pageTitle.trim())).append("\"/>\n");
                }
                svg.append("  </sodipodi:namedview>\n");
            } else {
                svg.append("  <rect x=\"0\" y=\"0\" width=\"100%\" height=\"100%\" fill=\"white\"/>\n");
            }

            svg.append("  <g inkscape:groupmode=\"layer\" inkscape:label=\"panel-content\">\n");
            for (int i = 0; i < snapshot.figurePanels.size(); i++) {
                InfiniteCanvas.FigurePanelState panel = snapshot.figurePanels.get(i);
                if (panel == null || isPageState(panel)) {
                    continue;
                }

                double xMm = panel.xMm + translateXmm;
                double yMm = panel.yMm + translateYmm;
                double wMm = Math.max(1e-6, panel.widthMm);
                double hMm = Math.max(1e-6, panel.heightMm);

                if (panel.svgFragment != null && !panel.svgFragment.trim().isEmpty()
                        && (!TextContentProvider.TYPE_NAME.equals(panel.typeName)
                                || (!panel.svgFragment.contains("<image")
                                        && !panel.svgFragment.contains("data:image/")))) {
                    String positioned = positionSvgFragment(panel.svgFragment, i, xMm, yMm, wMm, hMm);
                    if (positioned != null && !positioned.trim().isEmpty()) {
                        svg.append("  ").append(positioned).append('\n');
                        continue;
                    }
                }

                if (TextContentProvider.TYPE_NAME.equals(panel.typeName)) {
                    // A text panel must never fall back to the canvas preview PNG.
                    try {
                        Object[] output = new TextContentProvider().provide(new Object[] {
                                panel.xMm, panel.yMm, wMm, hMm, dpi,
                                Math.max(1, (int) Math.round(wMm / 25.4 * dpi)),
                                Math.max(1, (int) Math.round(hMm / 25.4 * dpi)),
                                panel.typeName, null, null, panel.customProperties });
                        String fragment = output[1].toString().substring("svgfragment:".length());
                        String positioned = positionSvgFragment(fragment, i, xMm, yMm, wMm, hMm);
                        if (positioned == null) throw new IllegalStateException("Invalid text SVG fragment");
                        svg.append("  ").append(positioned).append('\n');
                        continue;
                    } catch (RuntimeException ex) {
                        throw new java.io.IOException("Could not export vector text for panel "
                                + panel.internalImageId, ex);
                    }
                }

                if (panel.imageContent != null) {
                    String imageBase64 = encodeImageToBase64(panel.imageContent);
                    svg.append("    <image x=\"").append(formatCompact(xMm))
                            .append("\" y=\"").append(formatCompact(yMm))
                            .append("\" width=\"").append(formatCompact(wMm))
                            .append("\" height=\"").append(formatCompact(hMm))
                            .append("\" preserveAspectRatio=\"none\" xlink:href=\"data:image/png;base64,")
                            .append(imageBase64)
                            .append("\" href=\"data:image/png;base64,")
                            .append(imageBase64)
                            .append("\"/>\n");
                }
            }

            svg.append("  </g>\n");
            svg.append("  <g inkscape:groupmode=\"layer\" inkscape:label=\"panel-borders\">\n");
            for (InfiniteCanvas.FigurePanelState panel : snapshot.figurePanels) {
                if (panel == null || isPageState(panel)) {
                    continue;
                }
                double xMm = panel.xMm + translateXmm;
                double yMm = panel.yMm + translateYmm;
                double wMm = Math.max(1e-6, panel.widthMm);
                double hMm = Math.max(1e-6, panel.heightMm);
                svg.append("    <rect x=\"").append(formatCompact(xMm))
                        .append("\" y=\"").append(formatCompact(yMm))
                        .append("\" width=\"").append(formatCompact(wMm))
                        .append("\" height=\"").append(formatCompact(hMm))
                        .append("\" fill=\"none\" stroke=\"#0066ff\" stroke-width=\"0.2\"/>\n");
            }
            svg.append("  </g>\n");

            double nudgeMm = parsePositiveOrDefault(this.figureNudgeField.getText(), DEFAULT_NUDGE_MM);
            svg.append("  <g inkscape:groupmode=\"layer\" inkscape:label=\"scalebars\">\n");
            for (int i = 0; i < snapshot.figurePanels.size(); i++) {
                InfiniteCanvas.FigurePanelState panel = snapshot.figurePanels.get(i);
                if (panel == null || isPageState(panel) || panelsWithChildren[i]) {
                    continue;
                }
                String trimmedTypeName = panel.typeName == null ? "" : panel.typeName.trim();
                if (!FIGUREJ_PANEL_TYPE.equalsIgnoreCase(trimmedTypeName)
                        && !OMERO_PANEL_TYPE.equalsIgnoreCase(trimmedTypeName)) {
                    continue;
                }
                if (panel.customProperties == null) {
                    continue;
                }

                String rawSize = panel.customProperties.get(SCALEBAR_SIZE_PROPERTY_KEY);
                if (rawSize == null || rawSize.trim().isEmpty()) {
                    continue;
                }
                double requestedSize = parseDouble(rawSize, Double.NaN);
                if (!Double.isFinite(requestedSize) || requestedSize <= 0.0) {
                    continue;
                }

                String unit = panel.imageData == null ? null : panel.imageData.getUnit();
                boolean usePixels = unit == null
                        || unit.trim().isEmpty()
                        || "pixel".equalsIgnoreCase(unit.trim())
                        || "pixels".equalsIgnoreCase(unit.trim())
                        || "px".equalsIgnoreCase(unit.trim());
                    String unitLabel = usePixels ? "px" : unit.trim();

                double pixelWidth = 1.0;
                if (!usePixels && panel.imageData != null) {
                    pixelWidth = panel.imageData.getPixelWidth();
                    if (!Double.isFinite(pixelWidth) || pixelWidth <= 0.0) {
                        pixelWidth = 1.0;
                    }
                }

                int renderedWidthPx = panel.renderedImageWidthPx > 0
                        ? panel.renderedImageWidthPx
                        : (panel.imageContent == null ? 0 : panel.imageContent.getWidth());
                if (renderedWidthPx <= 0) {
                    continue;
                }

                int barWidthPx = usePixels
                        ? (int) Math.round(requestedSize)
                        : (int) Math.round(requestedSize / Math.max(1e-9, pixelWidth));
                int maxBarWidthPx = Math.max(1, (int) Math.floor(renderedWidthPx * (2.0 / 3.0)));
                barWidthPx = Math.max(1, Math.min(maxBarWidthPx, barWidthPx));

                double barWidthMm = panel.widthMm * (barWidthPx / (double) renderedWidthPx);
                double barHeightMm = Math.max(0.05, 2.0 * nudgeMm);
                double marginMm = Math.max(0.0, nudgeMm);
                double baseXmm = Math.max(0.0, panel.widthMm - marginMm - barWidthMm);
                double baseYmm = Math.max(0.0, panel.heightMm - marginMm - barHeightMm);
                double offsetXmm = parseDouble(panel.customProperties.get(SCALEBAR_OFFSET_X_PROPERTY_KEY), 0.0);
                double offsetYmm = parseDouble(panel.customProperties.get(SCALEBAR_OFFSET_Y_PROPERTY_KEY), 0.0);

                double maxBarXmm = Math.max(0.0, panel.widthMm - barWidthMm);
                double maxBarYmm = Math.max(0.0, panel.heightMm - barHeightMm);
                double xMm = Math.max(0.0, Math.min(maxBarXmm, baseXmm + offsetXmm));
                double yMm = Math.max(0.0, Math.min(maxBarYmm, baseYmm + offsetYmm));

                double outXmm = panel.xMm + xMm + translateXmm;
                double outYmm = panel.yMm + yMm + translateYmm;
                String scalebarId = buildSvgScaleBarId(panel.internalImageId, requestedSize, unitLabel);
                String scalebarColorHex = resolveSnapshotScaleBarColorHex(panel);
                svg.append("    <rect x=\"").append(formatCompact(outXmm))
                        .append("\" y=\"").append(formatCompact(outYmm))
                        .append("\" width=\"").append(formatCompact(Math.max(0.05, barWidthMm)))
                        .append("\" height=\"").append(formatCompact(Math.max(0.05, barHeightMm)))
                    .append("\" id=\"").append(escapeXml(scalebarId))
                    .append("\" fill=\"").append(escapeXml(scalebarColorHex)).append("\" stroke=\"none\"/>\n");
            }
            svg.append("  </g>\n");

            svg.append("  <g inkscape:groupmode=\"layer\" inkscape:label=\"source-regions\">\n");
            for (int i = 0; i < snapshot.figurePanels.size(); i++) {
                InfiniteCanvas.FigurePanelState panel = snapshot.figurePanels.get(i);
                if (panel == null || isPageState(panel) || panelsWithChildren[i]) continue;
                int regionIndex = 0;
                for (Map<String, String> region : readSourceRegions(panel.customProperties)) {
                    int currentRegionIndex = regionIndex++;
                        double[][] points = sourceRegionPoints(region);
                        if (points == null) continue;
                        double x = panel.xMm + translateXmm;
                        double y = panel.yMm + translateYmm;
                        String clipId = "source-region-clip-" + i + "-" + currentRegionIndex;
                        svg.append("    <defs><clipPath id=\"").append(clipId)
                                .append("\"><rect x=\"").append(formatCompact(x))
                                .append("\" y=\"").append(formatCompact(y))
                                .append("\" width=\"").append(formatCompact(panel.widthMm))
                                .append("\" height=\"").append(formatCompact(panel.heightMm))
                                .append("\"/></clipPath></defs>\n");
                        svg.append("    <polygon id=\"source-region-").append(panel.internalImageId).append("-").append(currentRegionIndex)
                                .append("\" clip-path=\"url(#").append(clipId).append(")\" points=\"");
                        for (int j = 0; j < 4; j++) {
                            if (j > 0) svg.append(' ');
                            svg.append(formatCompact(x + points[0][j] * panel.widthMm)).append(',')
                                    .append(formatCompact(y + points[1][j] * panel.heightMm));
                        }
                        svg.append("\" fill=\"none\" stroke=\"")
                                .append(escapeXml(region.get(REGION_COLOR)))
                                .append("\" stroke-width=\"")
                                .append(escapeXml(region.get(REGION_WIDTH))).append("\"/>\n");
                    }
                }
                svg.append("  </g>\n");

                svg.append("  <g inkscape:groupmode=\"layer\" inkscape:label=\"labels\">\n");
                for (int i = 0; i < snapshot.figurePanels.size(); i++) {
                    InfiniteCanvas.FigurePanelState panel = snapshot.figurePanels.get(i);
                    if (panel == null || isPageState(panel) || panelsWithChildren[i]) {
                        continue;
                    }
                    if (panel.labelText == null || panel.labelText.trim().isEmpty()) {
                        continue;
                    }

                    double textXmm = panel.xMm + panel.labelOffsetXmm + translateXmm;
                    double textYmm = panel.yMm + panel.labelOffsetYmm + translateYmm;
                    String fillColor = (panel.labelColorHex == null || panel.labelColorHex.trim().isEmpty())
                            ? "#000000"
                            : panel.labelColorHex.trim();
                    int fontStyle = panel.labelFontStyle;
                    String fontWeight = (fontStyle & Font.BOLD) != 0 ? "bold" : "normal";
                    String fontStyleName = (fontStyle & Font.ITALIC) != 0 ? "italic" : "normal";
                    String fontName = (panel.labelFontName == null || panel.labelFontName.trim().isEmpty())
                            ? "SansSerif"
                            : panel.labelFontName.trim();
                    int fontSizePt = Math.max(6, panel.labelFontSize);
                    // Swing renders the stored font size as pixels at zoom 1. Match that
                    // canvas geometry instead of treating the value as physical points.
                    double fontSizeUserUnits = fontSizePt / InfiniteCanvas.BASE_PIXELS_PER_MM;
                    Font exportFont = new Font(fontName, fontStyle, fontSizePt);
                    FontMetrics exportMetrics = getFontMetrics(exportFont);
                    double textBaselineYmm = textYmm
                            + exportMetrics.getAscent() / InfiniteCanvas.BASE_PIXELS_PER_MM;
                    String textStyle = "font-family:'" + escapeCssText(fontName) + "' !important;"
                        + "font-size:" + formatCompact(fontSizeUserUnits) + "px !important;"
                        + "font-style:" + fontStyleName + " !important;"
                        + "font-weight:" + fontWeight + " !important;"
                        + "fill:" + escapeCssText(fillColor) + " !important;";

                    svg.append("    <text x=\"").append(formatCompact(textXmm))
                            .append("\" y=\"").append(formatCompact(textBaselineYmm))
                        .append("\" style=\"").append(escapeXml(textStyle)).append("\"")
                            .append(" dominant-baseline=\"alphabetic\">")
                            .append(escapeXml(panel.labelText))
                            .append("</text>\n");
                }
                svg.append("  </g>\n");

                svg.append("</svg>\n");
                java.nio.file.Files.write(file.toPath(), svg.toString().getBytes(StandardCharsets.UTF_8));
            }

            private boolean isPageState(InfiniteCanvas.FigurePanelState panel) {
                return panel != null && PAGE_ITEM_TYPE.equals(panel.typeName);
            }

            private static String positionSvgFragment(String fragment, int panelIndex, double xMm, double yMm, double wMm, double hMm) {
                if (fragment == null) {
                    return null;
                }

                String svg = fragment.trim();
                if (svg.isEmpty()) {
                    return null;
                }

                if (svg.startsWith("<?xml")) {
                    int end = svg.indexOf("?>");
                    if (end >= 0 && end + 2 < svg.length()) {
                        svg = svg.substring(end + 2).trim();
                    }
                }

                int svgStart = svg.indexOf("<svg");
                if (svgStart < 0) {
                    return null;
                }
                if (svgStart > 0) {
                    svg = svg.substring(svgStart);
                }

                int openEnd = svg.indexOf('>');
                if (openEnd < 0) {
                    return null;
                }

                java.util.regex.Matcher closingTag = java.util.regex.Pattern.compile("</svg\\s*>").matcher(svg);
                int closeStart = -1;
                while (closingTag.find()) closeStart = closingTag.start();
                if (closeStart < 0 || closeStart <= openEnd) {
                    return null;
                }

                String openTag = svg.substring(0, openEnd + 1);
                String innerContent = svg.substring(openEnd + 1, closeStart);
                if (innerContent.trim().isEmpty()) {
                    return null;
                }

                double[] viewBoxSize = extractSvgViewBoxSize(openTag);
                if (viewBoxSize == null || viewBoxSize[0] <= 0.0 || viewBoxSize[1] <= 0.0) {
                    return null;
                }

                String idPrefix = "panel" + panelIndex + "_";
                String rewrittenContent = prefixSvgIds(innerContent, idPrefix);

                double sx = wMm / viewBoxSize[0];
                double sy = hMm / viewBoxSize[1];
                StringBuilder out = new StringBuilder();
                out.append("    <g transform=\"translate(")
                        .append(formatCompact(xMm)).append(' ').append(formatCompact(yMm))
                        .append(") scale(")
                        .append(formatCompact(sx)).append(' ').append(formatCompact(sy))
                        .append(")\">\n")
                        .append(rewrittenContent).append('\n')
                        .append("    </g>");
                return out.toString();
            }

            private static double[] extractSvgViewBoxSize(String svgOpenTag) {
                if (svgOpenTag == null) {
                    return null;
                }
                String viewBox = extractSvgAttribute(svgOpenTag, "viewBox");
                if (viewBox == null || viewBox.trim().isEmpty()) {
                    return null;
                }
                String[] parts = viewBox.trim().split("[ ,]+");
                if (parts.length != 4) {
                    return null;
                }
                try {
                    double width = Double.parseDouble(parts[2]);
                    double height = Double.parseDouble(parts[3]);
                    return new double[] { width, height };
                } catch (NumberFormatException ex) {
                    return null;
                }
            }

            private static String extractSvgAttribute(String svgOpenTag, String attributeName) {
                if (svgOpenTag == null || attributeName == null || attributeName.trim().isEmpty()) {
                    return null;
                }
                String patternDouble = attributeName + "=\"";
                int idx = svgOpenTag.indexOf(patternDouble);
                if (idx >= 0) {
                    int start = idx + patternDouble.length();
                    int end = svgOpenTag.indexOf('"', start);
                    if (end > start) {
                        return svgOpenTag.substring(start, end);
                    }
                }

                String patternSingle = attributeName + "='";
                idx = svgOpenTag.indexOf(patternSingle);
                if (idx >= 0) {
                    int start = idx + patternSingle.length();
                    int end = svgOpenTag.indexOf('\'', start);
                    if (end > start) {
                        return svgOpenTag.substring(start, end);
                    }
                }
                return null;
            }

            private static String prefixSvgIds(String raw, String prefix) {
                if (raw == null || raw.isEmpty() || prefix == null || prefix.isEmpty()) {
                    return raw;
                }

                java.util.regex.Pattern idPattern = java.util.regex.Pattern.compile("id\\s*=\\s*\"([^\"]+)\"");
                java.util.regex.Matcher matcher = idPattern.matcher(raw);
                java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
                while (matcher.find()) {
                    String id = matcher.group(1);
                    if (id != null && !id.trim().isEmpty()) {
                        ids.add(id);
                    }
                }

                String rewritten = raw;
                for (String id : ids) {
                    String prefixed = prefix + id;
                    rewritten = rewritten.replace("id=\"" + id + "\"", "id=\"" + prefixed + "\"");
                    rewritten = rewritten.replace("id='" + id + "'", "id='" + prefixed + "'");
                    rewritten = rewritten.replace("url(#" + id + ")", "url(#" + prefixed + ")");
                    rewritten = rewritten.replace("\"#" + id + "\"", "\"#" + prefixed + "\"");
                    rewritten = rewritten.replace("'#" + id + "'", "'#" + prefixed + "'");
                }

                return rewritten;
            }

            private String escapeXml(String text) {
                if (text == null) {
                    return "";
                }
                return text
                        .replace("&", "&amp;")
                        .replace("<", "&lt;")
                        .replace(">", "&gt;")
                        .replace("\"", "&quot;")
                        .replace("'", "&apos;");
            }

            private String escapeCssText(String text) {
                if (text == null) {
                    return "";
                }
                return text.replace("\\", "\\\\").replace("'", "\\'");
            }

            private String buildSvgScaleBarId(int panelId, double value, String unit) {
                String valueText = formatCompact(value);
                String safeValue = valueText.replace('.', '_').replace('-', '_');
                String safeUnit = sanitizeSvgIdToken(unit);
                return "scalebar_" + panelId + "_" + safeValue + "_" + safeUnit;
            }

            private String resolveSnapshotScaleBarColorHex(InfiniteCanvas.FigurePanelState panel) {
                String fallback = toHexColor(Toolbar.getForegroundColor());
                if (panel == null || panel.customProperties == null) {
                    return fallback;
                }
                String rawHex = panel.customProperties.get(SCALEBAR_COLOR_PROPERTY_KEY);
                return normalizeHex(rawHex, fallback);
            }

            private String sanitizeSvgIdToken(String raw) {
                if (raw == null || raw.trim().isEmpty()) {
                    return "unit";
                }
                String trimmed = raw.trim();
                StringBuilder out = new StringBuilder(trimmed.length());
                for (int i = 0; i < trimmed.length(); i++) {
                    char c = trimmed.charAt(i);
                    if ((c >= 'a' && c <= 'z')
                            || (c >= 'A' && c <= 'Z')
                            || (c >= '0' && c <= '9')
                            || c == '_' || c == '-') {
                        out.append(c);
                    } else {
                        out.append('_');
                    }
                }
                return out.length() == 0 ? "unit" : out.toString();
            }

            private void openFromXml() {
                JFileChooser chooser = new JFileChooser();
                chooser.setDialogTitle("Open FigSpace XML");
                chooser.setFileFilter(new FileNameExtensionFilter("FigSpace XML (*.xml)", "xml"));

                if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
                    return;
                }

                File file = chooser.getSelectedFile();

                try {
                    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                    DocumentBuilder builder = factory.newDocumentBuilder();
                    Document document = builder.parse(file);
                    document.getDocumentElement().normalize();

                    Element root = document.getDocumentElement();
                    if (root == null || !"fig_space".equals(root.getTagName())) {
                        throw new IllegalArgumentException("Invalid root element.");
                    }

                    Element figureElement = firstChildElement(root, "figure");
                    if (figureElement != null) {
                        this.figureDpiField.setText(formatCompact(parsePositiveOrDefault(
                                figureElement.getAttribute("dpi"), DEFAULT_FIGURE_DPI)));
                        this.figureNudgeField.setText(formatCompact(parsePositiveOrDefault(
                                figureElement.getAttribute("nudgeMm"), DEFAULT_NUDGE_MM)));
                    }

                    List<Double> vertical = new ArrayList<>();
                    List<Double> horizontal = new ArrayList<>();
                    Element guidesElement = firstChildElement(root, "guides");
                    if (guidesElement != null) {
                        NodeList guideNodes = guidesElement.getElementsByTagName("guide");
                        for (int i = 0; i < guideNodes.getLength(); i++) {
                            Node node = guideNodes.item(i);
                            if (!(node instanceof Element)) {
                                continue;
                            }
                            Element guide = (Element) node;
                            double valueMm = parsePositiveOrDefault(guide.getAttribute("valueMm"), 0.0);
                            String orientation = guide.getAttribute("orientation");
                            if ("vertical".equalsIgnoreCase(orientation)) {
                                vertical.add(valueMm);
                            } else if ("horizontal".equalsIgnoreCase(orientation)) {
                                horizontal.add(valueMm);
                            }
                        }
                    }

                    List<InfiniteCanvas.FigurePanelState> panels = new ArrayList<>();
                    Element panelsElement = firstChildElement(root, "figure_panels");
                    if (panelsElement != null) {
                        NodeList panelNodes = panelsElement.getElementsByTagName("panel");
                        for (int i = 0; i < panelNodes.getLength(); i++) {
                            Node node = panelNodes.item(i);
                            if (!(node instanceof Element)) {
                                continue;
                            }
                            Element panel = (Element) node;
                            double xMm = parseDouble(panel.getAttribute("xMm"), 0.0);
                            double yMm = parseDouble(panel.getAttribute("yMm"), 0.0);
                            double widthMm = parsePositiveOrDefault(panel.getAttribute("widthMm"), 1.0);
                            double heightMm = parsePositiveOrDefault(panel.getAttribute("heightMm"), 1.0);
                            int internalImageId = (int) Math.round(parseDouble(panel.getAttribute("imageId"), 0.0));
                            int linkGroupId = Math.max(0,
                                    (int) Math.round(parseDouble(panel.getAttribute("linkGroup"), 0.0)));
                            String typeName = panel.getAttribute("type");
                            if (typeName != null && typeName.trim().isEmpty()) {
                                typeName = null;
                            }
                            String dataSource = panel.getAttribute("dataSource");
                            if (dataSource != null && dataSource.trim().isEmpty()) {
                                dataSource = null;
                            }
                            String sourceRectCoords = panel.getAttribute("sourceRectCoords");
                            if (sourceRectCoords != null && sourceRectCoords.trim().isEmpty()) {
                                sourceRectCoords = null;
                            }
                            double sourceRectPanelWidthMm = parseDouble(panel.getAttribute("sourceRectPanelWidthMm"),
                                Double.NaN);
                            double sourceRectPanelHeightMm = parseDouble(panel.getAttribute("sourceRectPanelHeightMm"),
                                Double.NaN);
                            int parentPanelIndex = (int) Math.round(parseDouble(panel.getAttribute("parentIndex"), -1.0));
                            SplitOrientation splitOrientation = null;
                            String splitOrientationValue = panel.getAttribute("splitOrientation");
                            if (splitOrientationValue != null && !splitOrientationValue.trim().isEmpty()) {
                                try {
                                    splitOrientation = SplitOrientation.valueOf(splitOrientationValue.trim());
                                } catch (IllegalArgumentException ignored) {
                                    splitOrientation = null;
                                }
                            }
                            double splitGapMm = parsePositiveOrDefault(panel.getAttribute("splitGapMm"), 1.0);
                            Map<String, String> customProperties = new LinkedHashMap<>();
                            Element customPropertiesElement = firstChildElement(panel, "custom_properties");
                            if (customPropertiesElement != null) {
                                NodeList propertyNodes = customPropertiesElement.getElementsByTagName("property");
                                for (int p = 0; p < propertyNodes.getLength(); p++) {
                                    Node propertyNode = propertyNodes.item(p);
                                    if (!(propertyNode instanceof Element)) {
                                        continue;
                                    }
                                    Element propertyElement = (Element) propertyNode;
                                    String key = propertyElement.getAttribute("key");
                                    String value = propertyElement.getAttribute("value");
                                    if (key == null || key.trim().isEmpty()) {
                                        continue;
                                    }
                                    customProperties.put(key, value == null ? "" : value);
                                }
                            }
                            BufferedImage imageContent = decodeImageFromBase64(panel.getAttribute("imageBase64"));
                            DataSource imageData = readDataSourceElement(panel);
                            if (imageData == null) {
                                imageData = new DataSource();
                            }
                            if (dataSource != null && !dataSource.trim().isEmpty()) {
                                assignDataSourcePath(imageData, dataSource);
                            }
                            if (sourceRectCoords != null) {
                                double[][] coords = parseSourceRectCoords(sourceRectCoords);
                                if (coords != null) {
                                    imageData.setCoords(coords[0], coords[1]);
                                }
                            }
                            String labelText = panel.getAttribute("labelText");
                            if (labelText != null && labelText.trim().isEmpty()) {
                                labelText = null;
                            }
                            double labelOffsetXmm = parseDouble(panel.getAttribute("labelOffsetXmm"), 0.0);
                            double labelOffsetYmm = parseDouble(panel.getAttribute("labelOffsetYmm"), 0.0);
                            String labelFontName = panel.getAttribute("labelFontName");
                            if (labelFontName != null && labelFontName.trim().isEmpty()) {
                                labelFontName = null;
                            }
                            int labelFontStyle = (int) Math.round(parseDouble(panel.getAttribute("labelFontStyle"), Font.PLAIN));
                            int labelFontSize = (int) Math.round(parseDouble(panel.getAttribute("labelFontSize"), 12.0));
                            String labelColorHex = panel.getAttribute("labelColorHex");
                            if (labelColorHex != null && labelColorHex.trim().isEmpty()) {
                                labelColorHex = null;
                            }
                            String svgFragment = readOptionalChildText(panel, "svgFragment");
                            if (svgFragment != null && svgFragment.trim().isEmpty()) {
                                svgFragment = null;
                            }
                            int renderedImageWidthPx = (int) Math.round(parseDouble(panel.getAttribute("renderedImageWidthPx"), -1.0));
                            int renderedImageHeightPx = (int) Math.round(parseDouble(panel.getAttribute("renderedImageHeightPx"), -1.0));
                            panels.add(new InfiniteCanvas.FigurePanelState(xMm, yMm, widthMm, heightMm,
                                internalImageId,
                                    typeName,
                                    dataSource,
                                    sourceRectCoords,
                                sourceRectPanelWidthMm,
                                sourceRectPanelHeightMm,
                                    imageData,
                                    customProperties,
                                    imageContent,
                                    labelText,
                                    labelOffsetXmm,
                                    labelOffsetYmm,
                                    labelFontName,
                                    labelFontStyle,
                                    labelFontSize,
                                    labelColorHex,
                                    svgFragment,
                                    renderedImageWidthPx,
                                    renderedImageHeightPx,
                                    linkGroupId,
                                    parentPanelIndex,
                                    splitOrientation,
                                    splitGapMm));
                        }
                    }

                    Element viewElement = firstChildElement(root, "view");
                    double zoomValue = canvas.getZoom();
                    int viewX = 0;
                    int viewY = 0;
                    if (viewElement != null) {
                        zoomValue = parsePositiveOrDefault(viewElement.getAttribute("zoom"), canvas.getZoom());
                        viewX = (int) Math.round(parseDouble(viewElement.getAttribute("viewX"), 0.0));
                        viewY = (int) Math.round(parseDouble(viewElement.getAttribute("viewY"), 0.0));
                    }

                    canvas.applyStateSnapshot(new InfiniteCanvas.CanvasStateSnapshot(zoomValue, vertical, horizontal, panels));

                    JViewport viewport = scrollPane.getViewport();
                    viewport.setViewPosition(canvas.clampViewPosition(new Point(viewX, viewY), viewport));
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(this,
                            "Failed to open XML:\n" + ex.getMessage(),
                            "Open Failed",
                            JOptionPane.ERROR_MESSAGE);
                }
            }

            private Element firstChildElement(Element root, String tagName) {
                NodeList nodes = root.getElementsByTagName(tagName);
                if (nodes.getLength() == 0) {
                    return null;
                }
                Node node = nodes.item(0);
                return node instanceof Element ? (Element) node : null;
            }

            private String readOptionalChildText(Element parent, String tagName) {
                Element child = firstChildElement(parent, tagName);
                if (child == null) {
                    return null;
                }
                String text = child.getTextContent();
                return text == null ? null : text;
            }

            private double parseDouble(String raw, double fallback) {
                if (raw == null || raw.trim().isEmpty()) {
                    return fallback;
                }
                try {
                    return Double.parseDouble(raw.trim().replace(',', '.'));
                } catch (NumberFormatException ex) {
                    return fallback;
                }
            }

            private String encodeImageToBase64(BufferedImage image) {
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    ImageIO.write(image, "png", out);
                    return Base64.getEncoder().encodeToString(out.toByteArray());
                } catch (Exception ex) {
                    return "";
                }
            }

            private BufferedImage decodeImageFromBase64(String base64) {
                if (base64 == null || base64.trim().isEmpty()) {
                    return null;
                }
                try {
                    byte[] bytes = Base64.getDecoder().decode(base64.getBytes(StandardCharsets.UTF_8));
                    return ImageIO.read(new ByteArrayInputStream(bytes));
                } catch (Exception ex) {
                    return null;
                }
            }

            private double parsePositiveOrDefault(String raw, double fallback) {
                if (raw == null || raw.trim().isEmpty()) {
                    return fallback;
                }

                try {
                    double value = Double.parseDouble(raw.trim().replace(',', '.'));
                    return value > 0.0 ? value : fallback;
                } catch (NumberFormatException ex) {
                    return fallback;
                }
            }

            private void writeDataSourceElement(Document document, Element panelElement, DataSource dataSource) {
                if (document == null || panelElement == null || dataSource == null) {
                    return;
                }

                Element element = document.createElement("datasource");
                element.setAttribute("fileDirectory", safe(dataSource.getFileDirectory()));
                element.setAttribute("fileName", safe(dataSource.getFileName()));
                element.setAttribute("externalSource", safe(dataSource.getExternalSource()));
                element.setAttribute("dimensions", serializeIntArray(dataSource.getDimensions()));
                element.setAttribute("selectedSerie", Integer.toString(dataSource.getSelectedSerie()));
                element.setAttribute("channel", Integer.toString(dataSource.getChannel()));
                element.setAttribute("slice", Integer.toString(dataSource.getSlice()));
                element.setAttribute("frame", Integer.toString(dataSource.getFrame()));
                element.setAttribute("actChs", safe(dataSource.getActChs()));
                element.setAttribute("compositeDisplayMode", Integer.toString(dataSource.getCompositeDisplayMode()));
                element.setAttribute("pixelWidth", Double.toString(dataSource.getPixelWidth()));
                element.setAttribute("unit", safe(dataSource.getUnit()));
                element.setAttribute("angle", Double.toString(dataSource.getAngle()));
                element.setAttribute("scaleFactor", Double.toString(dataSource.getScaleFactor()));
                double[] range = dataSource.getDisplayRange();
                element.setAttribute("displayMin", Double.toString(range[0]));
                element.setAttribute("displayMax", Double.toString(range[1]));
                element.setAttribute("label", safe(dataSource.getLabel()));
                element.setAttribute("scalebarInfo", safe(dataSource.getScalebarInfo()));
                element.setAttribute("fov", safe(dataSource.getFov()));

                Element sourceX = document.createElement("sourceX");
                sourceX.setTextContent(serializeDoubleArray(dataSource.getSourceX()));
                element.appendChild(sourceX);

                Element sourceY = document.createElement("sourceY");
                sourceY.setTextContent(serializeDoubleArray(dataSource.getSourceY()));
                element.appendChild(sourceY);

                Element notes = document.createElement("notes");
                notes.setTextContent(safe(dataSource.getNotes()));
                element.appendChild(notes);

                Element macro = document.createElement("macro");
                macro.setTextContent(safe(dataSource.getMacro()));
                element.appendChild(macro);

                String[] channelLuts = dataSource.getChannelLuts();
                double[] channelMins = dataSource.getChannelDisplayMins();
                double[] channelMaxs = dataSource.getChannelDisplayMaxs();
                if (channelLuts != null) {
                    for (int i = 0; i < channelLuts.length; i++) {
                        Element channelDisplay = document.createElement("channelDisplay");
                        channelDisplay.setAttribute("index", Integer.toString(i));
                        channelDisplay.setAttribute("lut", safe(channelLuts[i]));
                        if (channelMins != null && i < channelMins.length) {
                            channelDisplay.setAttribute("min", Double.toString(channelMins[i]));
                        }
                        if (channelMaxs != null && i < channelMaxs.length) {
                            channelDisplay.setAttribute("max", Double.toString(channelMaxs[i]));
                        }
                        element.appendChild(channelDisplay);
                    }
                }

                panelElement.appendChild(element);
            }

            private DataSource readDataSourceElement(Element panelElement) {
                if (panelElement == null) {
                    return null;
                }
                Element element = firstChildElement(panelElement, "datasource");
                if (element == null) {
                    return null;
                }

                DataSource dataSource = new DataSource();
                dataSource.setFileDirectory(element.getAttribute("fileDirectory"));
                dataSource.setFileName(element.getAttribute("fileName"));
                dataSource.setExternalSource(element.getAttribute("externalSource"));
                dataSource.setDimensions(parseIntArray(element.getAttribute("dimensions")));
                dataSource.setSelectedSerie((int) Math.round(parseDouble(element.getAttribute("selectedSerie"), 0.0)));
                dataSource.setChannel((int) Math.round(parseDouble(element.getAttribute("channel"), 1.0)));
                dataSource.setSlice((int) Math.round(parseDouble(element.getAttribute("slice"), 1.0)));
                dataSource.setFrame((int) Math.round(parseDouble(element.getAttribute("frame"), 1.0)));
                String activeChannelMask = element.getAttribute("actChs");
                dataSource.setActChs(activeChannelMask);
                dataSource.setActiveChannels(parseActiveChannelMask(activeChannelMask));
                dataSource.setPixelCalibration(
                        parseDouble(element.getAttribute("pixelWidth"), 1.0),
                        element.getAttribute("unit"));
                dataSource.setAngle(parseDouble(element.getAttribute("angle"), 0.0));
                dataSource.setScaleFactor(parseDouble(element.getAttribute("scaleFactor"), 1.0));
                dataSource.setDisplayRange(
                        parseDouble(element.getAttribute("displayMin"), -1.0),
                        parseDouble(element.getAttribute("displayMax"), -1.0));
                dataSource.setLabel(element.getAttribute("label"));
                dataSource.setFov(element.getAttribute("fov"));

                NodeList channelDisplays = element.getElementsByTagName("channelDisplay");
                if (channelDisplays.getLength() > 0) {
                    int count = channelDisplays.getLength();
                    String[] luts = new String[count];
                    double[] mins = new double[count];
                    double[] maxs = new double[count];
                    Arrays.fill(mins, Double.NaN);
                    Arrays.fill(maxs, Double.NaN);
                    for (int i = 0; i < count; i++) {
                        Element channelDisplay = (Element) channelDisplays.item(i);
                        int index = (int) Math.round(parseDouble(channelDisplay.getAttribute("index"), i));
                        if (index >= 0 && index < count) {
                            luts[index] = channelDisplay.getAttribute("lut");
                            mins[index] = parseDouble(channelDisplay.getAttribute("min"), Double.NaN);
                            maxs[index] = parseDouble(channelDisplay.getAttribute("max"), Double.NaN);
                        }
                    }
                    int mode = (int) Math.round(parseDouble(element.getAttribute("compositeDisplayMode"), -1.0));
                    dataSource.setCompositeDisplayState(mode, luts, mins, maxs);
                }

                String scalebarInfo = element.getAttribute("scalebarInfo");
                if (scalebarInfo != null && !scalebarInfo.trim().isEmpty()) {
                    dataSource.setScalebarLength(1.0);
                }

                Element sourceX = firstChildElement(element, "sourceX");
                Element sourceY = firstChildElement(element, "sourceY");
                double[] x = sourceX == null ? null : parseDoubleArray(sourceX.getTextContent());
                double[] y = sourceY == null ? null : parseDoubleArray(sourceY.getTextContent());
                if (x != null && y != null && x.length == y.length) {
                    dataSource.setCoords(x, y);
                }

                Element notes = firstChildElement(element, "notes");
                if (notes != null) {
                    dataSource.setNotes(notes.getTextContent());
                }
                Element macro = firstChildElement(element, "macro");
                if (macro != null) {
                    dataSource.setMacro(macro.getTextContent());
                }

                return dataSource;
            }

            private String serializeDoubleArray(double[] values) {
                if (values == null || values.length == 0) {
                    return "";
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < values.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(values[i]);
                }
                return sb.toString();
            }

            private String serializeIntArray(int[] values) {
                if (values == null || values.length == 0) {
                    return "";
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < values.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(values[i]);
                }
                return sb.toString();
            }

            private int[] parseIntArray(String raw) {
                if (raw == null || raw.trim().isEmpty()) {
                    return null;
                }
                String[] tokens = raw.split(",");
                int[] values = new int[tokens.length];
                try {
                    for (int i = 0; i < tokens.length; i++) {
                        values[i] = Integer.parseInt(tokens[i].trim());
                    }
                    return values;
                } catch (NumberFormatException ex) {
                    return null;
                }
            }

            private boolean[] parseActiveChannelMask(String raw) {
                if (raw == null || raw.trim().isEmpty()) {
                    return null;
                }
                String mask = raw.trim();
                boolean[] active = new boolean[mask.length()];
                for (int i = 0; i < mask.length(); i++) {
                    active[i] = mask.charAt(i) == '1';
                }
                return active;
            }

            private double[] parseDoubleArray(String raw) {
                if (raw == null || raw.trim().isEmpty()) {
                    return null;
                }
                String[] parts = raw.split(",");
                double[] values = new double[parts.length];
                for (int i = 0; i < parts.length; i++) {
                    values[i] = parseDouble(parts[i], Double.NaN);
                    if (Double.isNaN(values[i])) {
                        return null;
                    }
                }
                return values;
            }

            private double[][] parseSourceRectCoords(String raw) {
                if (raw == null || raw.trim().isEmpty()) {
                    return null;
                }
                String[] points = raw.trim().split(";");
                if (points.length != 4) {
                    return null;
                }
                double[] xVals = new double[4];
                double[] yVals = new double[4];
                for (int i = 0; i < points.length; i++) {
                    String[] xy = points[i].trim().split(",");
                    if (xy.length != 2) {
                        return null;
                    }
                    xVals[i] = parseDouble(xy[0], Double.NaN);
                    yVals[i] = parseDouble(xy[1], Double.NaN);
                    if (Double.isNaN(xVals[i]) || Double.isNaN(yVals[i])) {
                        return null;
                    }
                }
                return new double[][] { xVals, yVals };
            }

            private void assignDataSourcePath(DataSource dataSource, String path) {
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

            private String safe(String value) {
                return value == null ? "" : value;
            }

            private String formatMm(double value) {
                DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.US);
                DecimalFormat fmt = new DecimalFormat("0.00", symbols);
                return fmt.format(value);
            }

            private static String formatCompact(double value) {
                DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.US);
                DecimalFormat fmt = new DecimalFormat("0.###", symbols);
                return fmt.format(value);
            }

            private String toHexColor(Color color) {
                if (color == null) {
                    return "#000000";
                }
                return String.format(Locale.US, "#%02X%02X%02X", color.getRed(), color.getGreen(), color.getBlue());
            }

            private JTextField createEditableField(String initialValue) {
                JTextField field = new JTextField(initialValue);
                field.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                return field;
            }

            private JTextField createReadOnlyField() {
                JTextField field = new JTextField();
                field.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                field.setEditable(false);
                return field;
            }

            private JPanel createPairedGeometryFields(String leftLabel, JTextField leftField,
                    String rightLabel, JTextField rightField, JComponent middleControl) {
                JPanel row = new JPanel(new java.awt.GridBagLayout());
                row.setOpaque(false);
                java.awt.GridBagConstraints constraints = new java.awt.GridBagConstraints();
                constraints.weightx = 1.0;
                constraints.fill = java.awt.GridBagConstraints.HORIZONTAL;
                constraints.anchor = java.awt.GridBagConstraints.WEST;
                constraints.gridx = 0;
                constraints.gridy = 0;
                constraints.insets = new java.awt.Insets(0, 0, 2, 0);
                JLabel left = new JLabel(leftLabel);
                left.setLabelFor(leftField);
                row.add(left, constraints);
                constraints.gridx = 2;
                JLabel right = new JLabel(rightLabel);
                right.setLabelFor(rightField);
                row.add(right, constraints);
                constraints.gridy = 1;
                constraints.insets = new java.awt.Insets(0, 0, 0, 0);
                row.add(rightField, constraints);
                constraints.gridx = 0;
                row.add(leftField, constraints);
                constraints.gridx = 1;
                constraints.weightx = 0.0;
                constraints.fill = java.awt.GridBagConstraints.NONE;
                constraints.insets = new java.awt.Insets(0, 4, 0, 4);
                row.add(middleControl == null ? Box.createHorizontalStrut(0) : middleControl, constraints);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
                return row;
            }

            private JPanel createLabeledFieldRow(String labelText, JTextField field) {
                JPanel row = new JPanel(new GridLayout(1, 2, 6, 0));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                row.add(new JLabel(labelText));
                row.add(field);
                return row;
            }

            private JPanel createLabeledComboRow(String labelText, JComboBox<String> comboBox) {
                JPanel row = new JPanel(new GridLayout(1, 2, 6, 0));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                row.add(new JLabel(labelText));
                row.add(comboBox);
                return row;
            }

            private JPanel createLabeledButtonRow(String labelText, JButton button) {
                JPanel row = new JPanel(new GridLayout(1, 2, 6, 0));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                row.add(new JLabel(labelText));
                row.add(button);
                return row;
            }

            private JPanel createLabeledTextAreaRow(String labelText, JTextArea textArea, JButton editButton) {
                JPanel row = new JPanel(new BorderLayout(0, 4));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 184));
                row.add(new JLabel(labelText), BorderLayout.NORTH);
                JScrollPane scrollPane = new JScrollPane(textArea);
                scrollPane.setPreferredSize(new Dimension(200, 120));
                row.add(scrollPane, BorderLayout.CENTER);
                if (editButton != null) {
                    row.add(editButton, BorderLayout.SOUTH);
                }
                return row;
            }

            private JPanel createLabeledFileRow(String labelText, JTextField field, JButton browseButton) {
                JPanel row = new JPanel(new BorderLayout(0, 4));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 56));
                row.add(new JLabel(labelText), BorderLayout.NORTH);

                JPanel pickerRow = new JPanel(new BorderLayout(6, 0));
                pickerRow.setOpaque(false);
                pickerRow.add(field, BorderLayout.CENTER);
                pickerRow.add(browseButton, BorderLayout.EAST);

                row.add(pickerRow, BorderLayout.CENTER);
                return row;
            }

            private JPanel createLabeledSliderRow(String labelText, JSlider slider, JLabel valueLabel) {
                JPanel row = new JPanel(new BorderLayout(0, 4));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
                row.add(new JLabel(labelText), BorderLayout.NORTH);

                JPanel sliderRow = new JPanel(new BorderLayout(6, 0));
                sliderRow.setOpaque(false);
                sliderRow.add(slider, BorderLayout.CENTER);
                sliderRow.add(valueLabel, BorderLayout.EAST);

                row.add(sliderRow, BorderLayout.CENTER);
                return row;
            }

            private JPanel createLabeledSliderOnlyRow(JLabel label, JSlider slider) {
                JPanel row = new JPanel(new BorderLayout(0, 4));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
                row.add(label, BorderLayout.NORTH);

                row.add(slider, BorderLayout.CENTER);
                return row;
            }

            private void addScaleBarSizeEditor(FigurePanelSnapshot snapshot, String key, String value) {
                ScaleBarControlModel model = buildScaleBarControlModel(snapshot, value);
                JLabel label = new JLabel();
                JSlider slider = new JSlider(0, model.stepValues.size() - 1, model.selectedIndex);
                slider.setSnapToTicks(false);
                slider.setPaintTicks(false);
                slider.setPaintLabels(false);

                final String propertyKey = key;
                Runnable updateLabel = () -> {
                    int idx = Math.max(0, Math.min(model.stepValues.size() - 1, slider.getValue()));
                    double selected = model.stepValues.get(idx);
                    if (selected <= 0.0) {
                        label.setText("scalebar (0 " + model.unitLabel + ")");
                    } else {
                        label.setText("scalebar (" + formatCompact(selected) + " " + model.unitLabel + ")");
                    }
                };
                Runnable applySliderSelection = () -> {
                    int idx = Math.max(0, Math.min(model.stepValues.size() - 1, slider.getValue()));
                    double selected = model.stepValues.get(idx);
                    updateLabel.run();
                    showScaleBarStatus(selected, model.unitLabel);
                    if (!slider.getValueIsAdjusting()) {
                        boolean wasVisible = false;
                        InfiniteCanvas.FigurePanelItem selectedPanel = this.canvas.selectedFigurePanel;
                        if (selectedPanel != null && selectedPanel.customProperties != null) {
                            String previous = selectedPanel.customProperties.get(SCALEBAR_SIZE_PROPERTY_KEY);
                            double previousValue = parseDouble(previous, Double.NaN);
                            wasVisible = Double.isFinite(previousValue) && previousValue > 0.0;
                        }

                        String storedValue = selected <= 0.0 ? "" : formatCompact(selected);
                        canvas.setSelectedFigurePanelCustomProperty(propertyKey, storedValue);

                        if (selected <= 0.0) {
                            if (selectedPanel != null && selectedPanel.customProperties != null) {
                                selectedPanel.customProperties.remove(SCALEBAR_COLOR_PROPERTY_KEY);
                            }
                        } else {
                            boolean hasStoredColor = selectedPanel != null
                                    && selectedPanel.customProperties != null
                                    && selectedPanel.customProperties.get(SCALEBAR_COLOR_PROPERTY_KEY) != null
                                    && !selectedPanel.customProperties.get(SCALEBAR_COLOR_PROPERTY_KEY).trim().isEmpty();
                            if (!wasVisible || !hasStoredColor) {
                                String foregroundHex = toHexColor(Toolbar.getForegroundColor());
                                canvas.setSelectedFigurePanelCustomProperty(SCALEBAR_COLOR_PROPERTY_KEY, foregroundHex);
                            }
                        }
                    }
                    canvas.repaint();
                };

                updateLabel.run();
                slider.addChangeListener(e -> applySliderSelection.run());

                this.providerPropertyEditors.put(key, slider);
                this.providerPropertiesPanel.add(createLabeledSliderOnlyRow(label, slider));
                this.providerPropertiesPanel.add(Box.createVerticalStrut(4));
            }

            private ScaleBarControlModel buildScaleBarControlModel(FigurePanelSnapshot snapshot, String rawValue) {
                InfiniteCanvas.FigurePanelItem panel = this.canvas.selectedFigurePanel;
                String unit = "px";
                double pixelWidth = 1.0;
                int renderedWidthPx = 1;

                if (panel != null && panel.imageData != null) {
                    String sourceUnit = panel.imageData.getUnit();
                    if (sourceUnit != null && !sourceUnit.trim().isEmpty()
                            && !"pixel".equalsIgnoreCase(sourceUnit.trim())
                            && !"pixels".equalsIgnoreCase(sourceUnit.trim())
                            && !"px".equalsIgnoreCase(sourceUnit.trim())) {
                        unit = sourceUnit.trim();
                        pixelWidth = panel.imageData.getPixelWidth();
                        if (!Double.isFinite(pixelWidth) || pixelWidth <= 0.0) {
                            pixelWidth = 1.0;
                        }
                    }
                }

                if (panel != null) {
                    if (panel.renderedImageWidthPx > 0) {
                        renderedWidthPx = panel.renderedImageWidthPx;
                    } else if (panel.imageContent != null) {
                        renderedWidthPx = Math.max(1, panel.imageContent.getWidth());
                    } else {
                        double dpi = parsePositiveOrDefault(this.figureDpiField.getText(), DEFAULT_FIGURE_DPI);
                        renderedWidthPx = Math.max(1, (int) Math.round(panel.widthMm / 25.4 * dpi));
                    }
                }

                int maxWidthPx = Math.max(1, (int) Math.floor(renderedWidthPx * (2.0 / 3.0)));
                double maxValue = Math.max(1e-6, "px".equals(unit) ? maxWidthPx : maxWidthPx * pixelWidth);
                List<Double> steps = buildScaleBarStepValues(maxValue);

                double selectedValue = Double.NaN;
                if (rawValue != null && !rawValue.trim().isEmpty()) {
                    selectedValue = parseDouble(rawValue.trim(), Double.NaN);
                }
                int selectedIndex = 0;
                if (Double.isFinite(selectedValue) && selectedValue > 0.0) {
                    double clamped = Math.max(steps.get(0), Math.min(maxValue, selectedValue));
                    selectedIndex = findClosestScaleBarStepIndex(steps, clamped);
                }

                return new ScaleBarControlModel(unit, maxValue, steps, selectedIndex);
            }

            private List<Double> buildScaleBarStepValues(double maxValue) {
                List<Double> candidates = new ArrayList<>();
                if (!Double.isFinite(maxValue) || maxValue <= 0.0) {
                    candidates.add(1.0);
                    candidates.add(2.0);
                    candidates.add(5.0);
                    candidates.add(10.0);
                    candidates.add(20.0);
                    return candidates;
                }

                for (int exp = -6; exp <= 9; exp++) {
                    double base = Math.pow(10.0, exp);
                    double[] factors = { 1.0, 2.0, 5.0 };
                    for (double factor : factors) {
                        double value = factor * base;
                        if (value <= maxValue + 1e-9) {
                            candidates.add(value);
                        }
                    }
                }

                if (candidates.isEmpty()) {
                    candidates.add(maxValue);
                }

                int from = Math.max(0, candidates.size() - 5);
                List<Double> steps = new ArrayList<>(candidates.subList(from, candidates.size()));
                while (steps.size() < 5) {
                    double smallest = steps.get(0);
                    double next = smallest / (smallest >= 1.0 ? 2.0 : 2.5);
                    if (!Double.isFinite(next) || next <= 0.0) {
                        next = smallest;
                    }
                    steps.add(0, next);
                }

                steps.add(0, 0.0);
                return steps;
            }

            private int findClosestScaleBarStepIndex(List<Double> steps, double value) {
                int closest = 0;
                double bestDistance = Double.POSITIVE_INFINITY;
                for (int i = 0; i < steps.size(); i++) {
                    double distance = Math.abs(steps.get(i) - value);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        closest = i;
                    }
                }
                return closest;
            }

            private static final class ScaleBarControlModel {
                private final String unitLabel;
                private final List<Double> stepValues;
                private final int selectedIndex;

                private ScaleBarControlModel(String unitLabel,
                        double maxValue,
                        List<Double> stepValues,
                        int selectedIndex) {
                    this.unitLabel = unitLabel;
                    this.stepValues = stepValues;
                    this.selectedIndex = selectedIndex;
                }
            }

            private int parseIntInRange(String raw, int min, int max, int fallback) {
                if (raw == null || raw.trim().isEmpty()) {
                    return fallback;
                }
                try {
                    int value = Integer.parseInt(raw.trim());
                    if (value < min) {
                        return min;
                    }
                    if (value > max) {
                        return max;
                    }
                    return value;
                } catch (NumberFormatException ex) {
                    return fallback;
                }
            }

            private JPanel createButtonRow(JButton... buttons) {
                JPanel row = new JPanel(new GridLayout(1, buttons.length, 6, 0));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                for (JButton button : buttons) {
                    row.add(button);
                }
                return row;
            }

            private void clearPanelPropertyFields() {
                this.panelXField.setText("-");
                this.panelYField.setText("-");
                this.panelWidthField.setText("-");
                this.panelHeightField.setText("-");
                this.panelDataSourceField.setText("-");
                this.panelLabelField.setText("");
                this.providerPropertiesPanel.removeAll();
                this.providerPropertyEditors.clear();
                this.providerPropertiesPanel.revalidate();
                this.providerPropertiesPanel.repaint();
                selectDefaultPanelType();
            }

            private void selectDefaultPanelType() {
                if (this.panelTypeCombo.getItemCount() == 0) {
                    return;
                }
                if (this.contentProviders.containsKey(DEFAULT_PANEL_TYPE)) {
                    this.panelTypeCombo.setSelectedItem(DEFAULT_PANEL_TYPE);
                } else {
                    this.panelTypeCombo.setSelectedIndex(0);
                }
            }
        }

        private interface ZoomListener {
            void zoomChanged(double newZoom);
        }

        private interface MousePositionListener {
            void mousePositionChanged(double xMm, double yMm);
        }

        private interface SelectionListener {
            void selectionChanged(FigurePanelSnapshot snapshot);
        }

        private interface PreviewModeListener {
            void previewModeChanged(boolean previewEnabled);
        }

        private interface PanelDoubleClickListener {
            void panelDoubleClicked();
        }

        private interface PanelContextMenuListener {
            void showContextMenu(FigurePanelSnapshot snapshot, Component invoker, int x, int y);
        }

        private interface NestedPanelDropListener {
            void nestedPanelsSwapped(int firstPanelId, int secondPanelId);
        }

        private interface LinkedViewUpdateListener {
            void linkedViewUpdated(int sourcePanelId);
        }

        private enum SplitOrientation {
            HORIZONTAL,
            VERTICAL
        }

        private static final class FigurePanelSnapshot {
            private final double xMm;
            private final double yMm;
            private final double widthMm;
            private final double heightMm;
            private final String typeName;
            private final String dataSource;
            private final String labelText;
            private final int selectedItemId;
            private final Map<String, String> customProperties;
            private final boolean isGuideSelection;
            private final int guideOrientation;
            private final double guidePositionMm;

            private FigurePanelSnapshot(double xMm, double yMm, double widthMm, double heightMm, String typeName,
                    int selectedItemId,
                String dataSource, String labelText, Map<String, String> customProperties) {
                this.xMm = xMm;
                this.yMm = yMm;
                this.widthMm = widthMm;
                this.heightMm = heightMm;
                this.typeName = typeName;
                this.selectedItemId = selectedItemId;
                this.dataSource = dataSource;
                this.labelText = labelText;
                this.customProperties = customProperties;
                this.isGuideSelection = false;
                this.guideOrientation = 0;
                this.guidePositionMm = Double.NaN;
            }

            private FigurePanelSnapshot(int guideOrientation, double guidePositionMm) {
                this.xMm = 0.0;
                this.yMm = 0.0;
                this.widthMm = 0.0;
                this.heightMm = 0.0;
                this.typeName = GUIDE_ITEM_TYPE;
                this.selectedItemId = 0;
                this.dataSource = null;
                this.labelText = null;
                this.customProperties = new LinkedHashMap<>();
                this.isGuideSelection = true;
                this.guideOrientation = guideOrientation;
                this.guidePositionMm = guidePositionMm;
            }
        }

        private static final class InfiniteCanvas extends JPanel {

            private static final int MIN_CANVAS_SIZE_MM = 1000;
            private boolean spacePanDown;
            private double canvasCenterXmm;
            private double canvasCenterYmm;
            private static final double BASE_PIXELS_PER_MM = 4.0;
            private static final double MIN_ZOOM = 0.05;
            private static final double MAX_ZOOM = 16.0;
            private static final double MIN_PANEL_SIZE_MM = 1.0;
            private static final double CHILD_SPLIT_GAP_MM = 1.0;
            private static final int HANDLE_SIZE_PX = 8;
            private static final int PANEL_ACTION_HANDLE_SIZE_PX = 10;
            private static final int SPLIT_HANDLE_RADIUS_PX = 6;
            private static final int GUIDE_HANDLE_SIZE_PX = 10;
            private static final int GUIDE_HANDLE_OFFSET_PX = 12;
            private static final int SNAP_DISTANCE_PX = 10;
            private static final int DRAW_CREATE_THRESHOLD_PX = 4;
            private static final BufferedImage EMPTY_CANVAS_ROCKET = loadEmptyCanvasRocket();
            private static final List<String> REQUIRED_UPDATE_SITES = loadRequiredUpdateSites();
            private static final String OMERO_INSTALL_GUIDE =
                    "https://omero-guides.readthedocs.io/projects/fiji/en/latest/installation.html";

            private final RenderWaitOverlay renderWaitOverlay = new RenderWaitOverlay();
            private final List<Double> verticalGuidesMm = new ArrayList<>();
            private final List<Double> horizontalGuidesMm = new ArrayList<>();
            private final List<FigurePanelItem> figurePanels = new ArrayList<>();
            private int nextPanelInternalImageId = -1;

            private double zoom = 1.0;
            private int draggedGuideOrientation = 0;
            private double draggedGuideMm = 0.0;
            private Point panAnchorView;
            private Point panAnchorPointer;
            private ZoomListener zoomListener;
            private MousePositionListener mousePositionListener;
            private SelectionListener selectionListener;
            private FigurePanelItem selectedFigurePanel;
            private final Set<FigurePanelItem> selectedFigurePanels = new LinkedHashSet<>();
            private InteractionMode interactionMode = InteractionMode.NONE;
            private double dragOffsetXmm;
            private double dragOffsetYmm;
            private double drawStartXmm;
            private double drawStartYmm;
            private boolean drawStartedOnPage;
            private Point drawStartPointPx;
            private Point marqueeStartPointPx;
            private Point marqueeCurrentPointPx;
            private FigurePanelItem marqueeClickPanel;
            private FigurePanelItem lastClickedPanel;
            private Point nestedDragStartPointPx;
            private Point nestedDragCurrentPointPx;
            private boolean nestedDragStarted;
            private FigurePanelItem activeFigurePanel;
            private double resizeAnchorXmm;
            private double resizeAnchorYmm;
            private double resizeAspectRatio = 1.0;
            private int activeGuideOrientation = 0;
            private int activeGuideIndex = -1;
            private SplitHandleHit activeSplitHandle;
            private int selectedGuideOrientation = 0;
            private int selectedGuideIndex = -1;
            private final List<FigurePanelState> copiedFigurePanelStates = new ArrayList<>();
            private LabelStyle copiedPanelLabelStyle;
            private Double copiedPanelWidthMm;
            private Double copiedPanelHeightMm;
            private DisplaySettings copiedDisplaySettings;
            private LutSettings copiedLutSettings;
            private boolean previewMode = false;
            private PreviewModeListener previewModeListener;
            private PanelDoubleClickListener panelDoubleClickListener;
            private PanelContextMenuListener panelContextMenuListener;
            private NestedPanelDropListener nestedPanelDropListener;
            private LinkedViewUpdateListener linkedViewUpdateListener;
            private double labelCornerSnapThresholdMm = 1.0;
            private final Rectangle updateSitesLinkBounds = new Rectangle();
            private final Rectangle omeroInstallLinkBounds = new Rectangle();
            private final boolean omeroImageJInstalled = ij.IJ.getClassLoader()
                    .getResource("org/openmicroscopy/shoola/MainIJPlugin.class") != null;
            private final Map<String, Boolean> updateSiteStatuses = new LinkedHashMap<>();
            private Object updateService;

            private InfiniteCanvas() {
                setOpaque(true);
                setBackground(Color.WHITE);
                setFocusable(true);
                setRequestFocusEnabled(true);
                updatePreferredSize();
                installMouseControls();
            }

            private void setZoomListener(ZoomListener listener) {
                this.zoomListener = listener;
            }

            private void setMousePositionListener(MousePositionListener listener) {
                this.mousePositionListener = listener;
            }

            private void setSelectionListener(SelectionListener listener) {
                this.selectionListener = listener;
            }

            private void setPreviewModeListener(PreviewModeListener listener) {
                this.previewModeListener = listener;
            }

            private void setPanelDoubleClickListener(PanelDoubleClickListener listener) {
                this.panelDoubleClickListener = listener;
            }

            private void setPanelContextMenuListener(PanelContextMenuListener listener) {
                this.panelContextMenuListener = listener;
            }

            private void setNestedPanelDropListener(NestedPanelDropListener listener) {
                this.nestedPanelDropListener = listener;
            }

            private void setLinkedViewUpdateListener(LinkedViewUpdateListener listener) {
                this.linkedViewUpdateListener = listener;
            }

            private void setLabelCornerSnapThresholdMm(double thresholdMm) {
                this.labelCornerSnapThresholdMm = Math.max(0.0, thresholdMm);
            }

            private void setPreviewMode(boolean previewMode) {
                if (this.previewMode == previewMode) {
                    return;
                }
                this.previewMode = previewMode;
                if (this.previewModeListener != null) {
                    this.previewModeListener.previewModeChanged(this.previewMode);
                }
                repaint();
            }

            private double getZoom() {
                return zoom;
            }

            private double getPixelsPerMm() {
                return BASE_PIXELS_PER_MM * zoom;
            }

            private int allocatePanelInternalImageId() {
                int candidate = nextPanelInternalImageId;
                while (candidate >= 0 || isPanelInternalImageIdInUse(candidate)) {
                    candidate = nextMoreNegative(candidate);
                }
                nextPanelInternalImageId = nextMoreNegative(candidate);
                return candidate;
            }

            private String getPanelIdsString() {
                StringBuilder ids = new StringBuilder();
                for (FigurePanelItem panel : figurePanels) {
                    if (panel == null) {
                        continue;
                    }
                    if (ids.length() > 0) {
                        ids.append(';');
                    }
                    ids.append(panel.internalImageId);
                }
                return ids.toString();
            }

            private String getPanelBoundsCsv(int panelItemId) {
                FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
                if (panel == null) {
                    return "";
                }
                return Double.toString(panel.xMm) + ";"
                        + Double.toString(panel.yMm) + ";"
                        + Double.toString(panel.widthMm) + ";"
                        + Double.toString(panel.heightMm);
            }

            private boolean adjustPanelByItemId(int panelItemId, double xMm, double yMm,
                    double widthMm, double heightMm) {
                FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
                if (panel == null) {
                    return false;
                }

                double oldWidth = panel.widthMm;
                double oldHeight = panel.heightMm;
                panel.xMm = xMm;
                panel.yMm = yMm;
                panel.widthMm = Math.max(MIN_PANEL_SIZE_MM, widthMm);
                panel.heightMm = Math.max(MIN_PANEL_SIZE_MM, heightMm);
                clearScaleBarAttachmentOnResize(panel, oldWidth, oldHeight, panel.widthMm, panel.heightMm);
                relayoutContainerDescendants(panel);
                notifySelectionChanged();
                repaint();
                return true;
            }

            private int normalizePanelInternalImageId(int candidate, java.util.Set<Integer> usedIds) {
                if (candidate < 0 && !usedIds.contains(candidate)) {
                    usedIds.add(candidate);
                    return candidate;
                }
                int replacement = nextPanelInternalImageId;
                while (replacement >= 0 || usedIds.contains(replacement)) {
                    replacement = nextMoreNegative(replacement);
                }
                usedIds.add(replacement);
                nextPanelInternalImageId = nextMoreNegative(replacement);
                return replacement;
            }

            private boolean isPanelInternalImageIdInUse(int candidate) {
                for (FigurePanelItem panel : figurePanels) {
                    if (panel.internalImageId == candidate) {
                        return true;
                    }
                }
                return false;
            }

            private int nextMoreNegative(int value) {
                return value == Integer.MIN_VALUE ? -1 : value - 1;
            }

            private javax.swing.Timer viewTransition;
            private Runnable viewTransitionFinished;
            private boolean updatingViewTransition;

            private void stopViewTransition() {
                if (viewTransition != null) {
                    viewTransition.stop();
                    viewTransition = null;
                    Runnable finished = viewTransitionFinished;
                    viewTransitionFinished = null;
                    if (finished != null) finished.run();
                }
            }

            private void setZoom(double targetZoom, Point viewportPoint) {
                if (!updatingViewTransition) stopViewTransition();
                double clamped = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, targetZoom));
                double oldZoom = this.zoom;
                if (Math.abs(clamped - oldZoom) < 1e-9) {
                    return;
                }

                JViewport viewport = getViewport();
                Point viewPos = viewport != null ? viewport.getViewPosition() : new Point(0, 0);
                Point anchor = viewportPoint;
                if (anchor == null && viewport != null) {
                    anchor = new Point(viewport.getWidth() / 2, viewport.getHeight() / 2);
                }

                double anchorMmX = 0.0;
                double anchorMmY = 0.0;
                if (anchor != null) {
                    int anchorViewX = viewPos.x + anchor.x;
                    int anchorViewY = viewPos.y + anchor.y;
                    anchorMmX = xPixelToMm(anchorViewX);
                    anchorMmY = yPixelToMm(anchorViewY);
                }

                this.zoom = clamped;
                updatePreferredSize();
                revalidate();

                if (viewport != null && anchor != null) {
                    int anchorViewX = mmToXPixel(anchorMmX);
                    int anchorViewY = mmToYPixel(anchorMmY);
                    int newX = anchorViewX - anchor.x;
                    int newY = anchorViewY - anchor.y;
                    viewport.setViewPosition(clampToViewport(new Point(newX, newY), viewport));
                }

                if (zoomListener != null) {
                    zoomListener.zoomChanged(this.zoom);
                }

                repaint();
            }

            private void setDraggedGuide(boolean active, int orientation, double guideMm) {
                if (!active) {
                    this.draggedGuideOrientation = 0;
                    repaint();
                    return;
                }
                this.draggedGuideOrientation = orientation;
                this.draggedGuideMm = guideMm;
                repaint();
            }

            private void commitGuide(int orientation, double guideMm) {
                if (orientation > 0) {
                    verticalGuidesMm.add(guideMm);
                } else {
                    horizontalGuidesMm.add(guideMm);
                }
                repaint();
            }

            private CanvasStateSnapshot captureStateSnapshot() {
                List<Double> vertical = new ArrayList<>(verticalGuidesMm);
                List<Double> horizontal = new ArrayList<>(horizontalGuidesMm);
                List<FigurePanelState> panels = new ArrayList<>();
                Map<FigurePanelItem, Integer> panelIndexes = new HashMap<>();
                for (int i = 0; i < figurePanels.size(); i++) {
                    panelIndexes.put(figurePanels.get(i), i);
                }
                for (FigurePanelItem panel : figurePanels) {
                    int parentIndex = -1;
                    if (panel.parentContainer != null) {
                        Integer mapped = panelIndexes.get(panel.parentContainer);
                        parentIndex = mapped == null ? -1 : mapped.intValue();
                    }
                    panels.add(new FigurePanelState(panel.xMm, panel.yMm, panel.widthMm, panel.heightMm,
                        panel.internalImageId,
                            panel.typeName,
                            panel.dataSource,
                            panel.sourceRectCoords,
                            panel.sourceRectPanelWidthMm,
                            panel.sourceRectPanelHeightMm,
                            panel.imageData == null ? new DataSource() : panel.imageData.clone(),
                            new LinkedHashMap<>(panel.customProperties),
                            panel.imageContent,
                            panel.labelText,
                            panel.labelOffsetXmm,
                            panel.labelOffsetYmm,
                            panel.labelFontName,
                            panel.labelFontStyle,
                            panel.labelFontSize,
                            panel.labelColorHex,
                            panel.svgFragment,
                            panel.renderedImageWidthPx,
                            panel.renderedImageHeightPx,
                            panel.linkGroupId,
                            parentIndex,
                            panel.splitOrientation,
                            panel.splitGapMm));
                }
                return new CanvasStateSnapshot(zoom, vertical, horizontal, panels);
            }

            private void applyStateSnapshot(CanvasStateSnapshot snapshot) {
                if (snapshot == null) {
                    return;
                }

                renderWaitOverlay.reset();
                setZoom(snapshot.zoom, null);

                verticalGuidesMm.clear();
                verticalGuidesMm.addAll(snapshot.verticalGuidesMm);

                horizontalGuidesMm.clear();
                horizontalGuidesMm.addAll(snapshot.horizontalGuidesMm);

                figurePanels.clear();
                nextPanelInternalImageId = -1;
                java.util.Set<Integer> usedIds = new java.util.HashSet<>();
                for (FigurePanelState panel : snapshot.figurePanels) {
                    int normalizedId = normalizePanelInternalImageId(panel.internalImageId, usedIds);
                    FigurePanelItem item = new FigurePanelItem(panel.xMm, panel.yMm, panel.widthMm, panel.heightMm,
                            normalizedId);
                    item.typeName = panel.typeName;
                    item.dataSource = panel.dataSource;
                    item.sourceRectCoords = panel.sourceRectCoords;
                    item.sourceRectPanelWidthMm = panel.sourceRectPanelWidthMm;
                    item.sourceRectPanelHeightMm = panel.sourceRectPanelHeightMm;
                    item.imageData = panel.imageData == null ? new DataSource() : panel.imageData.clone();
                    item.customProperties = new LinkedHashMap<>(panel.customProperties);
                    item.imageContent = panel.imageContent;
                    item.labelText = panel.labelText;
                    item.labelOffsetXmm = panel.labelOffsetXmm;
                    item.labelOffsetYmm = panel.labelOffsetYmm;
                    item.labelFontName = panel.labelFontName;
                    item.labelFontStyle = panel.labelFontStyle;
                    item.labelFontSize = panel.labelFontSize;
                    item.labelColorHex = panel.labelColorHex;
                    item.svgFragment = panel.svgFragment;
                    item.renderedImageWidthPx = panel.renderedImageWidthPx;
                    item.renderedImageHeightPx = panel.renderedImageHeightPx;
                    item.linkGroupId = isLinkedImagePanel(item) ? panel.linkGroupId : 0;
                    item.splitOrientation = panel.splitOrientation;
                    item.splitGapMm = panel.splitGapMm;
                    if (item.imageContent != null && (item.renderedImageWidthPx <= 0 || item.renderedImageHeightPx <= 0)) {
                        item.renderedImageWidthPx = item.imageContent.getWidth();
                        item.renderedImageHeightPx = item.imageContent.getHeight();
                    }
                    figurePanels.add(item);
                }

                for (int i = 0; i < snapshot.figurePanels.size(); i++) {
                    FigurePanelState state = snapshot.figurePanels.get(i);
                    if (state.parentPanelIndex < 0 || state.parentPanelIndex >= figurePanels.size()) {
                        continue;
                    }
                    FigurePanelItem child = figurePanels.get(i);
                    FigurePanelItem parent = figurePanels.get(state.parentPanelIndex);
                    child.parentContainer = parent;
                    if (!parent.childPanels.contains(child)) {
                        parent.childPanels.add(child);
                    }
                }

                for (FigurePanelItem panel : figurePanels) {
                    if (panel != null && !panel.childPanels.isEmpty()) {
                        clearPanelLabel(panel);
                    }
                }
                Set<Integer> loadedLinkGroups = new LinkedHashSet<>();
                for (FigurePanelItem panel : figurePanels) {
                    if (panel != null && panel.linkGroupId > 0) {
                        loadedLinkGroups.add(panel.linkGroupId);
                    }
                }
                dissolveSingletonLinkGroups(loadedLinkGroups);

                selectedFigurePanel = null;
                selectedFigurePanels.clear();
                clearGuideSelectionInternal();
                interactionMode = InteractionMode.NONE;
                notifySelectionChanged();
                repaint();
            }

            private void installMouseControls() {
                MouseAdapter adapter = new MouseAdapter() {
                    private FigurePanelItem pressedPanel;

                    @Override
                    public void mousePressed(MouseEvent e) {
                        pressedPanel = null;
                        reportMousePosition(e.getPoint());

                        // macOS also marks Ctrl + left press as a popup trigger.
                        if (SwingUtilities.isLeftMouseButton(e) && e.isControlDown()
                                && !e.isAltDown() && !spacePanDown) {
                            requestCanvasFocusForShortcuts();
                            marqueeStartPointPx = e.getPoint();
                            marqueeCurrentPointPx = e.getPoint();
                            marqueeClickPanel = findFigurePanelAt(xPixelToMm(e.getX()), yPixelToMm(e.getY()));
                            interactionMode = InteractionMode.MARQUEE;
                            repaint();
                            return;
                        }

                        if (!spacePanDown && figurePanels.isEmpty() && SwingUtilities.isLeftMouseButton(e)) {
                            if (omeroInstallLinkBounds.contains(e.getPoint())) {
                                String error = ij.plugin.BrowserLauncher.open(OMERO_INSTALL_GUIDE);
                                if (error != null && !error.isEmpty()) ij.IJ.error("OMERO.imagej", error);
                                e.consume();
                                return;
                            }
                            if (updateSitesLinkBounds.contains(e.getPoint())) {
                                ij.IJ.doCommand("Update...");
                                e.consume();
                                return;
                            }
                        }

                        if (SwingUtilities.isRightMouseButton(e) || e.isPopupTrigger()) {
                            double popupXmm = xPixelToMm(e.getX());
                            double popupYmm = yPixelToMm(e.getY());
                            FigurePanelItem popupPanel = findFigurePanelAt(popupXmm, popupYmm);
                            if (popupPanel != null) {
                                requestCanvasFocusForShortcuts();
                                selectFigurePanelForMove(popupPanel);
                                if (panelContextMenuListener != null) {
                                    panelContextMenuListener.showContextMenu(
                                            getSelectedFigurePanelSnapshot(), InfiniteCanvas.this, e.getX(), e.getY());
                                }
                                e.consume();
                            }
                            return;
                        }

                        if (SwingUtilities.isMiddleMouseButton(e)
                                || (SwingUtilities.isLeftMouseButton(e) && (e.isAltDown() || spacePanDown))) {
                            requestCanvasFocusForShortcuts();
                            JViewport vp = getViewport();
                            if (vp != null) {
                                panAnchorView = vp.getViewPosition();
                                panAnchorPointer = e.getPoint();
                                interactionMode = InteractionMode.PAN;
                            }
                            return;
                        }

                        if (!SwingUtilities.isLeftMouseButton(e)) {
                            return;
                        }

                        double xMm = xPixelToMm(e.getX());
                        double yMm = yPixelToMm(e.getY());
                        FigurePanelItem clickedPanel = findFigurePanelAt(xMm, yMm);

                        GuideHandleHit guideHandleHit = findGuideHandleHit(e.getPoint());
                        if (guideHandleHit != null) {
                            selectGuide(guideHandleHit.orientation, guideHandleHit.index);
                            interactionMode = InteractionMode.GUIDE_ADJUST;
                            activeGuideOrientation = guideHandleHit.orientation;
                            activeGuideIndex = guideHandleHit.index;
                            return;
                        }

                        PanelActionHandleHit panelActionHandleHit = findPanelActionHandleHit(e.getPoint());
                        if (panelActionHandleHit != null) {
                            requestCanvasFocusForShortcuts();
                            if (panelActionHandleHit.handleType == PanelActionHandleType.SELECT_PANEL) {
                                selectFigurePanelForMove(panelActionHandleHit.panel);
                                activeFigurePanel = panelActionHandleHit.panel;
                                interactionMode = InteractionMode.MOVE;
                                dragOffsetXmm = xMm - panelActionHandleHit.panel.xMm;
                                dragOffsetYmm = yMm - panelActionHandleHit.panel.yMm;
                            } else {
                                interactionMode = InteractionMode.NONE;
                            }
                            return;
                        }

                        HandleHit handleHit = findHandleHit(e.getPoint());
                        if (handleHit != null) {
                            requestCanvasFocusForShortcuts();
                            setSelectedFigurePanel(handleHit.panel);
                            activeFigurePanel = handleHit.panel;
                            interactionMode = InteractionMode.RESIZE;
                            initializeResizeAnchor(handleHit.panel, handleHit.handleType);
                            return;
                        }

                        SplitHandleHit splitHandleHit = findSplitHandleHit(e.getPoint());
                        if (splitHandleHit != null) {
                            requestCanvasFocusForShortcuts();
                            setSelectedFigurePanel(splitHandleHit.targetChildPanel);
                            activeSplitHandle = splitHandleHit;
                            interactionMode = InteractionMode.SPLIT_ADJUST;
                            return;
                        }

                        LabelHit labelHit = findLabelHit(e.getPoint());
                        if (labelHit != null) {
                            requestCanvasFocusForShortcuts();
                            setSelectedFigurePanel(labelHit.parentPanel);
                            activeFigurePanel = labelHit.parentPanel;
                            interactionMode = InteractionMode.LABEL_MOVE;
                            dragOffsetXmm = xMm - (labelHit.parentPanel.xMm + labelHit.parentPanel.labelOffsetXmm);
                            dragOffsetYmm = yMm - (labelHit.parentPanel.yMm + labelHit.parentPanel.labelOffsetYmm);
                            return;
                        }

                        ScaleBarHit scaleBarHit = findScaleBarHit(e.getPoint());
                        if (scaleBarHit != null) {
                            requestCanvasFocusForShortcuts();
                            setSelectedFigurePanel(scaleBarHit.parentPanel);
                            activeFigurePanel = scaleBarHit.parentPanel;
                            interactionMode = InteractionMode.SCALEBAR_MOVE;
                            dragOffsetXmm = xMm - (scaleBarHit.parentPanel.xMm + scaleBarHit.geometry.xMm);
                            dragOffsetYmm = yMm - (scaleBarHit.parentPanel.yMm + scaleBarHit.geometry.yMm);
                            return;
                        }

                        FigurePanelItem hitPanel = clickedPanel;
                        if (isPage(hitPanel)) {
                            drawStartedOnPage = true;
                            hitPanel = null;
                        }
                        if (hitPanel != null) {
                            requestCanvasFocusForShortcuts();
                            selectFigurePanelForMove(hitPanel);
                            pressedPanel = hitPanel;
                            if (hitPanel.parentContainer != null) {
                                activeFigurePanel = hitPanel;
                                nestedDragStartPointPx = e.getPoint();
                                nestedDragCurrentPointPx = e.getPoint();
                                nestedDragStarted = false;
                                interactionMode = InteractionMode.NESTED_PANEL_DRAG;
                                return;
                            }
                            activeFigurePanel = hitPanel;
                            interactionMode = InteractionMode.MOVE;
                            dragOffsetXmm = xMm - hitPanel.xMm;
                            dragOffsetYmm = yMm - hitPanel.yMm;
                            return;
                        }

                        setSelectedFigurePanel(null);
                        activeFigurePanel = null;
                        drawStartXmm = xMm;
                        drawStartYmm = yMm;
                        drawStartPointPx = e.getPoint();
                        interactionMode = InteractionMode.DRAW;
                    }

                    @Override
                    public void mouseClicked(MouseEvent e) {
                        FigurePanelItem panel = pressedPanel;
                        pressedPanel = null;
                        if (!SwingUtilities.isLeftMouseButton(e) || e.isAltDown() || e.isControlDown()
                                || panel == null || panel != selectedFigurePanel) {
                            lastClickedPanel = null;
                            return;
                        }
                        boolean doubleClick = e.getClickCount() == 2 && panel == lastClickedPanel;
                        // Only completed clicks count; opening must not leave a stale click behind.
                        lastClickedPanel = e.getClickCount() == 1 ? panel : null;
                        if (doubleClick && panelDoubleClickListener != null) {
                            panelDoubleClickListener.panelDoubleClicked();
                        }
                    }

                    @Override
                    public void mouseReleased(MouseEvent e) {
                        if (interactionMode == InteractionMode.DRAW && activeFigurePanel != null) {
                            updateDrawRectangle(e);
                            notifySelectionChanged();
                        }
                        if (interactionMode == InteractionMode.MARQUEE) {
                            finishMarqueeSelection(e.getPoint());
                        } else if (interactionMode == InteractionMode.NESTED_PANEL_DRAG) {
                            finishNestedPanelDrag(e.getPoint());
                        }
                        panAnchorView = null;
                        panAnchorPointer = null;
                        activeFigurePanel = null;
                        drawStartedOnPage = false;
                        drawStartPointPx = null;
                        marqueeStartPointPx = null;
                        marqueeCurrentPointPx = null;
                        marqueeClickPanel = null;
                        nestedDragStartPointPx = null;
                        nestedDragCurrentPointPx = null;
                        nestedDragStarted = false;
                        activeGuideOrientation = 0;
                        activeGuideIndex = -1;
                        activeSplitHandle = null;
                        interactionMode = InteractionMode.NONE;
                        updatePreferredSize();
                        repaint();
                    }

                    @Override
                    public void mouseDragged(MouseEvent e) {
                        reportMousePosition(e.getPoint());

                        if (interactionMode == InteractionMode.PAN) {
                            if (panAnchorView == null || panAnchorPointer == null) {
                                return;
                            }

                            JViewport vp = getViewport();
                            if (vp == null) {
                                return;
                            }

                            int dx = e.getX() - panAnchorPointer.x;
                            int dy = e.getY() - panAnchorPointer.y;
                            Point next = new Point(panAnchorView.x - dx, panAnchorView.y - dy);
                            vp.setViewPosition(clampToViewport(next, vp));
                            return;
                        }

                        double xMm = xPixelToMm(e.getX());
                        double yMm = yPixelToMm(e.getY());

                        if (interactionMode == InteractionMode.MARQUEE) {
                            marqueeCurrentPointPx = e.getPoint();
                            repaint();
                            return;
                        }

                        if (interactionMode == InteractionMode.NESTED_PANEL_DRAG) {
                            if (nestedDragStartPointPx == null) {
                                return;
                            }
                            nestedDragCurrentPointPx = e.getPoint();
                            nestedDragStarted = nestedDragStarted
                                    || nestedDragStartPointPx.distance(nestedDragCurrentPointPx) >= DRAW_CREATE_THRESHOLD_PX;
                            repaint();
                            return;
                        }

                        if (interactionMode == InteractionMode.GUIDE_ADJUST) {
                            if (activeGuideOrientation > 0 && activeGuideIndex >= 0
                                    && activeGuideIndex < verticalGuidesMm.size()) {
                                verticalGuidesMm.set(activeGuideIndex, xMm);
                                notifySelectionChanged();
                                repaint();
                            } else if (activeGuideOrientation < 0 && activeGuideIndex >= 0
                                    && activeGuideIndex < horizontalGuidesMm.size()) {
                                horizontalGuidesMm.set(activeGuideIndex, yMm);
                                notifySelectionChanged();
                                repaint();
                            }
                            return;
                        }

                        if (interactionMode == InteractionMode.DRAW && activeFigurePanel != null) {
                            updateDrawRectangle(e);
                            notifySelectionChanged();
                            repaint();
                            return;
                        }

                        if (interactionMode == InteractionMode.DRAW && activeFigurePanel == null) {
                            if (drawStartPointPx == null) {
                                return;
                            }

                            int dx = e.getX() - drawStartPointPx.x;
                            int dy = e.getY() - drawStartPointPx.y;
                            if (Math.hypot(dx, dy) < DRAW_CREATE_THRESHOLD_PX) {
                                return;
                            }

                            FigurePanelItem panel = new FigurePanelItem(drawStartXmm, drawStartYmm,
                                MIN_PANEL_SIZE_MM, MIN_PANEL_SIZE_MM, allocatePanelInternalImageId());
                            if (drawStartedOnPage) {
                                panel.typeName = FIGUREJ_PANEL_TYPE;
                            }
                            figurePanels.add(panel);
                            activeFigurePanel = panel;
                            setSelectedFigurePanel(panel);
                            updateDrawRectangle(e);
                            notifySelectionChanged();
                            repaint();
                            return;
                        }

                        if (interactionMode == InteractionMode.MOVE && activeFigurePanel != null) {
                            double rawXmm = xMm - dragOffsetXmm;
                            double rawYmm = yMm - dragOffsetYmm;
                            double snapOffsetMm = e.isShiftDown() ? 0.0 : labelCornerSnapThresholdMm;
                            SnapPosition snapped = snapPanelPosition(activeFigurePanel, rawXmm, rawYmm, snapOffsetMm);
                            double deltaXmm = snapped.xMm - activeFigurePanel.xMm;
                            double deltaYmm = snapped.yMm - activeFigurePanel.yMm;
                            moveSelectedFigurePanels(deltaXmm, deltaYmm);
                            notifySelectionChanged();
                            repaint();
                            return;
                        }

                        if (interactionMode == InteractionMode.LABEL_MOVE && activeFigurePanel != null) {
                            double candidateOffsetXmm = xMm - activeFigurePanel.xMm - dragOffsetXmm;
                            double candidateOffsetYmm = yMm - activeFigurePanel.yMm - dragOffsetYmm;
                            SnapPosition snappedLabelOffset = snapLabelOffsetForDrag(
                                activeFigurePanel,
                                candidateOffsetXmm,
                                candidateOffsetYmm,
                                e.isShiftDown(),
                                labelCornerSnapThresholdMm);
                            activeFigurePanel.labelOffsetXmm = snappedLabelOffset.xMm;
                            activeFigurePanel.labelOffsetYmm = snappedLabelOffset.yMm;
                            notifySelectionChanged();
                            repaint();
                            return;
                        }

                        if (interactionMode == InteractionMode.SCALEBAR_MOVE && activeFigurePanel != null) {
                            double candidateXmm = xMm - activeFigurePanel.xMm - dragOffsetXmm;
                            double candidateYmm = yMm - activeFigurePanel.yMm - dragOffsetYmm;
                            updateScaleBarOffsetForDrag(activeFigurePanel, candidateXmm, candidateYmm);
                            notifySelectionChanged();
                            repaint();
                            return;
                        }

                        if (interactionMode == InteractionMode.RESIZE && activeFigurePanel != null) {
                            boolean constrainSquare = e.isShiftDown();
                            double snapOffsetMm = constrainSquare ? labelCornerSnapThresholdMm : 0.0;
                            SnapPosition snappedCorner = snapResizeCorner(activeFigurePanel, xMm, yMm, snapOffsetMm);
                            resizePanelFromCorner(activeFigurePanel, snappedCorner.xMm, snappedCorner.yMm, constrainSquare);
                            relayoutContainerDescendants(activeFigurePanel);
                            notifySelectionChanged();
                            repaint();
                            return;
                        }

                        if (interactionMode == InteractionMode.SPLIT_ADJUST && activeSplitHandle != null) {
                            if (activeSplitHandle.orientation == SplitOrientation.VERTICAL) {
                                adjustContainerSplitBoundary(activeSplitHandle, xMm);
                            } else {
                                adjustContainerSplitBoundary(activeSplitHandle, yMm);
                            }
                            notifySelectionChanged();
                            repaint();
                        }
                    }

                    @Override
                    public void mouseWheelMoved(MouseWheelEvent e) {
                        double factor = e.getPreciseWheelRotation() < 0 ? 1.1 : 1.0 / 1.1;
                        Point viewportPoint = e.getPoint();
                        JViewport vp = getViewport();
                        if (vp != null) {
                            viewportPoint = SwingUtilities.convertPoint(InfiniteCanvas.this, e.getPoint(), vp);
                        }
                        setZoom(zoom * factor, viewportPoint);
                        reportMousePositionFromViewportPoint(viewportPoint);
                    }

                    @Override
                    public void mouseMoved(MouseEvent e) {
                        reportMousePosition(e.getPoint());
                        boolean overStartupLink = figurePanels.isEmpty()
                                && (updateSitesLinkBounds.contains(e.getPoint())
                                        || omeroInstallLinkBounds.contains(e.getPoint()));
                        setCursor(overStartupLink
                                ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                                : Cursor.getDefaultCursor());
                    }
                };

                addMouseListener(adapter);
                addMouseMotionListener(adapter);
                addMouseWheelListener(adapter);
            }

            private void reportMousePosition(Point canvasPoint) {
                if (mousePositionListener == null || canvasPoint == null) {
                    return;
                }

                // MouseEvent coordinates for this component are already in canvas/view coordinates.
                double xMm = xPixelToMm(canvasPoint.x);
                double yMm = yPixelToMm(canvasPoint.y);
                mousePositionListener.mousePositionChanged(xMm, yMm);
            }

            private void reportMousePositionFromViewportPoint(Point viewportPoint) {
                if (mousePositionListener == null || viewportPoint == null) {
                    return;
                }

                JViewport vp = getViewport();
                if (vp == null) {
                    return;
                }

                Point viewPos = vp.getViewPosition();
                double xMm = xPixelToMm(viewPos.x + viewportPoint.x);
                double yMm = yPixelToMm(viewPos.y + viewportPoint.y);
                mousePositionListener.mousePositionChanged(xMm, yMm);
            }

            @Override
            protected void paintComponent(Graphics g) {
                setBackground(hasPages() ? new Color(226, 226, 226) : Color.WHITE);
                super.paintComponent(g);

                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

                Rectangle clip = g2.getClipBounds();
                drawPageBackgrounds(g2);
                drawGrid(g2, clip);
                drawGuides(g2);
                drawFigurePanels(g2);
                drawNestedPanelDragPreview(g2);
                drawSelectionMarquee(g2);
                drawEmptyCanvasMessage(g2, clip);

                g2.dispose();
            }

            private void drawEmptyCanvasMessage(Graphics2D g2, Rectangle clip) {
                if (!figurePanels.isEmpty()) {
                    return;
                }

                JViewport viewport = getViewport();
                Rectangle visible = viewport != null ? viewport.getViewRect() : clip;
                if (visible == null || visible.width <= 0 || visible.height <= 0) {
                    return;
                }

                String title = "FigSpace";
                String subtitle = "The next version of FigureJ";
                String[] instructions = {
                        "* Draw figure panels as rectangles",
                        "* Adujst their sizes and organise them",
                        "* Assign panels with content providers",
                        "* Render panels",
                        "* Export the figure as SVG"
                };
                int centerX = visible.x + visible.width / 2;
                int titleBaseline = visible.y + visible.height / 2 - 36;

                Font originalFont = g2.getFont();
                Font titleFont = originalFont.deriveFont(Font.BOLD, 26f);
                Font subtitleFont = originalFont.deriveFont(Font.ITALIC, 17f);
                Font instructionFont = originalFont.deriveFont(Font.PLAIN, 16f);
                Font updateSiteFont = originalFont.deriveFont(Font.PLAIN, 14f);
                if (!omeroImageJInstalled) {
                    titleBaseline -= 2 * (g2.getFontMetrics(updateSiteFont).getHeight() + 2);
                }

                g2.setColor(new Color(105, 105, 105));
                g2.setFont(titleFont);
                FontMetrics titleMetrics = g2.getFontMetrics();
                if (EMPTY_CANVAS_ROCKET != null) {
                    int messageLeft = centerX - titleMetrics.stringWidth(title) / 2;
                    int rocketX = messageLeft - EMPTY_CANVAS_ROCKET.getWidth() - 50;
                    int rocketY = titleBaseline - titleMetrics.getAscent();
                    g2.drawImage(EMPTY_CANVAS_ROCKET, rocketX, rocketY, null);
                }
                g2.drawString(title, centerX - titleMetrics.stringWidth(title) / 2, titleBaseline);

                g2.setFont(subtitleFont);
                FontMetrics subtitleMetrics = g2.getFontMetrics();
                int subtitleBaseline = titleBaseline + 28;
                g2.drawString(subtitle,
                        centerX - subtitleMetrics.stringWidth(subtitle) / 2,
                        subtitleBaseline);

                g2.setFont(instructionFont);
                FontMetrics instructionMetrics = g2.getFontMetrics();
                int baseline = subtitleBaseline + 38;
                int lineSpacing = instructionMetrics.getHeight() + 6;
                for (String instruction : instructions) {
                    g2.drawString(instruction,
                            centerX - instructionMetrics.stringWidth(instruction) / 2,
                            baseline);
                    baseline += lineSpacing;
                }

                if (!omeroImageJInstalled) {
                    g2.setFont(updateSiteFont);
                    FontMetrics metrics = g2.getFontMetrics();
                    g2.setColor(new Color(190, 55, 55));
                    String warning = "Install OMERO.imagej manually to use OMERO panels.";
                    g2.drawString(warning, centerX - metrics.stringWidth(warning) / 2, baseline);
                    baseline += metrics.getHeight() + 2;
                    String link = "OMERO.imagej installation guide";
                    int linkWidth = metrics.stringWidth(link);
                    int linkX = centerX - linkWidth / 2;
                    g2.drawString(link, linkX, baseline);
                    g2.drawLine(linkX, baseline + 2, linkX + linkWidth, baseline + 2);
                    omeroInstallLinkBounds.setBounds(linkX, baseline - metrics.getAscent(),
                            linkWidth, metrics.getHeight() + 3);
                    baseline += metrics.getHeight() + 2;
                }

                refreshUpdateSiteStatuses();
                if (allRequiredUpdateSitesActive()) {
                    updateSitesLinkBounds.setBounds(0, 0, 0, 0);
                } else {
                    g2.setFont(updateSiteFont);
                    FontMetrics updateSiteMetrics = g2.getFontMetrics();
                    baseline += 12;
                    String warning = "Warning: Some features require these Fiji update sites:";
                    g2.setColor(new Color(170, 105, 20));
                    g2.drawString(warning,
                            centerX - updateSiteMetrics.stringWidth(warning) / 2,
                            baseline);

                    int updateSiteLineSpacing = updateSiteMetrics.getHeight() + 2;
                    for (String site : REQUIRED_UPDATE_SITES) {
                        baseline += updateSiteLineSpacing;
                        boolean active = Boolean.TRUE.equals(updateSiteStatuses.get(site));
                        String status = site + (active ? " (active)" : " (missing)");
                        g2.setColor(active ? new Color(35, 140, 65) : new Color(190, 55, 55));
                        g2.drawString(status,
                                centerX - updateSiteMetrics.stringWidth(status) / 2,
                                baseline);
                    }

                    baseline += updateSiteLineSpacing + 5;
                    String updateLink = "Activate missing update sites";
                    int linkWidth = updateSiteMetrics.stringWidth(updateLink);
                    int linkX = centerX - linkWidth / 2;
                    g2.setColor(new Color(35, 95, 180));
                    g2.drawString(updateLink, linkX, baseline);
                    g2.drawLine(linkX, baseline + 2, linkX + linkWidth, baseline + 2);
                    updateSitesLinkBounds.setBounds(
                            linkX,
                            baseline - updateSiteMetrics.getAscent(),
                            linkWidth,
                            updateSiteMetrics.getHeight() + 3);
                }

                g2.setFont(originalFont);
            }

            private static BufferedImage loadEmptyCanvasRocket() {
                try (InputStream stream = Fig_Space_.class.getResourceAsStream("/imgs/rocket.png")) {
                    return stream == null ? null : ImageIO.read(stream);
                } catch (Exception ex) {
                    return null;
                }
            }

            private static List<String> loadRequiredUpdateSites() {
                List<String> sites = new ArrayList<>();
                try (InputStream stream = Fig_Space_.class.getResourceAsStream("/sites_dependencies.txt")) {
                    if (stream == null) {
                        return sites;
                    }
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            String site = line.trim();
                            if (!site.isEmpty() && !site.startsWith("#")) {
                                sites.add(site);
                            }
                        }
                    }
                } catch (Exception ex) {
                    sites.clear();
                }
                return Collections.unmodifiableList(sites);
            }

            private void refreshUpdateSiteStatuses() {
                updateSiteStatuses.clear();
                for (String site : REQUIRED_UPDATE_SITES) {
                    updateSiteStatuses.put(site, false);
                }

                try {
                    Object service = getUpdateService();
                    if (service == null) {
                        return;
                    }
                    Class<?> updateServiceClass = Class.forName("net.imagej.updater.UpdateService");
                    java.lang.reflect.Method getUpdateSite = updateServiceClass.getMethod(
                            "getUpdateSite", String.class);
                    for (String site : REQUIRED_UPDATE_SITES) {
                        Object updateSite = getUpdateSite.invoke(service, site);
                        boolean active = updateSite != null
                                && Boolean.TRUE.equals(updateSite.getClass().getMethod("isActive").invoke(updateSite));
                        updateSiteStatuses.put(site, active);
                    }
                } catch (Exception ex) {
                    // Keep all sites marked missing when Fiji's updater service is unavailable.
                }
            }

            private boolean allRequiredUpdateSitesActive() {
                for (String site : REQUIRED_UPDATE_SITES) {
                    if (!Boolean.TRUE.equals(updateSiteStatuses.get(site))) {
                        return false;
                    }
                }
                return true;
            }

            private Object getUpdateService() {
                if (updateService != null) {
                    return updateService;
                }
                try {
                    Class<?> legacyServiceClass = Class.forName("net.imagej.legacy.LegacyService");
                    Object legacyService = legacyServiceClass.getMethod("getInstance").invoke(null);
                    if (legacyService == null) {
                        return null;
                    }
                    Object context = legacyServiceClass.getMethod("getContext").invoke(legacyService);
                    Class<?> updateServiceClass = Class.forName("net.imagej.updater.UpdateService");
                    updateService = context.getClass().getMethod("service", Class.class)
                            .invoke(context, updateServiceClass);
                } catch (Exception ex) {
                    updateService = null;
                }
                return updateService;
            }

            private void drawGrid(Graphics2D g2, Rectangle clip) {
                double ppm = getPixelsPerMm();
                int spacingMm = chooseGridSpacingMm();
                int spacingPx = Math.max(2, (int) Math.round(spacingMm * ppm));

                g2.setColor(new Color(244, 244, 244));

                int startX = (clip.x / spacingPx) * spacingPx;
                int endX = clip.x + clip.width;
                for (int x = startX; x <= endX; x += spacingPx) {
                    g2.drawLine(x, clip.y, x, clip.y + clip.height);
                }

                int startY = (clip.y / spacingPx) * spacingPx;
                int endY = clip.y + clip.height;
                for (int y = startY; y <= endY; y += spacingPx) {
                    g2.drawLine(clip.x, y, clip.x + clip.width, y);
                }
            }

            private int chooseGridSpacingMm() {
                double ppm = getPixelsPerMm();
                int[] candidates = { 1, 2, 5, 10, 20, 50, 100, 200, 500, 1000 };
                for (int mm : candidates) {
                    if (mm * ppm >= 28.0) {
                        return mm;
                    }
                }
                return 1000;
            }

            private void drawGuides(Graphics2D g2) {
                JViewport viewport = getViewport();
                int viewX = viewport != null ? viewport.getViewPosition().x : 0;
                int viewY = viewport != null ? viewport.getViewPosition().y : 0;

                for (int i = 0; i < verticalGuidesMm.size(); i++) {
                    double xMm = verticalGuidesMm.get(i);
                    int x = mmToXPixel(xMm);
                    boolean selected = isGuideSelected(1, i);
                    drawGuideLine(g2, true, x, selected);
                    drawGuideHandle(g2, x, viewY + GUIDE_HANDLE_OFFSET_PX, selected);
                }

                for (int i = 0; i < horizontalGuidesMm.size(); i++) {
                    double yMm = horizontalGuidesMm.get(i);
                    int y = mmToYPixel(yMm);
                    boolean selected = isGuideSelected(-1, i);
                    drawGuideLine(g2, false, y, selected);
                    drawGuideHandle(g2, viewX + GUIDE_HANDLE_OFFSET_PX, y, selected);
                }

                if (draggedGuideOrientation > 0) {
                    g2.setColor(new Color(220, 20, 20));
                    int x = mmToXPixel(draggedGuideMm);
                    g2.drawLine(x, 0, x, getHeight());
                } else if (draggedGuideOrientation < 0) {
                    g2.setColor(new Color(220, 20, 20));
                    int y = mmToYPixel(draggedGuideMm);
                    g2.drawLine(0, y, getWidth(), y);
                }
            }

            private void drawGuideLine(Graphics2D g2, boolean vertical, int pos, boolean selected) {
                Stroke previousStroke = g2.getStroke();
                g2.setColor(selected ? new Color(180, 0, 0) : new Color(220, 20, 20));
                if (selected) {
                    g2.setStroke(new BasicStroke(2f));
                }

                if (vertical) {
                    g2.drawLine(pos, 0, pos, getHeight());
                } else {
                    g2.drawLine(0, pos, getWidth(), pos);
                }

                g2.setStroke(previousStroke);
            }

            private void drawGuideHandle(Graphics2D g2, int centerX, int centerY, boolean selected) {
                int h = GUIDE_HANDLE_SIZE_PX / 2;
                g2.setColor(selected ? new Color(255, 230, 230) : Color.WHITE);
                g2.fillRect(centerX - h, centerY - h, GUIDE_HANDLE_SIZE_PX, GUIDE_HANDLE_SIZE_PX);
                g2.setColor(selected ? new Color(180, 0, 0) : new Color(220, 20, 20));
                g2.drawRect(centerX - h, centerY - h, GUIDE_HANDLE_SIZE_PX, GUIDE_HANDLE_SIZE_PX);
            }

            private boolean isGuideSelected(int orientation, int index) {
                return selectedGuideOrientation == orientation && selectedGuideIndex == index;
            }

            private void drawFigurePanels(Graphics2D g2) {
                for (FigurePanelItem panel : figurePanels) {
                    if (isPage(panel)) {
                        drawFigurePanel(g2, panel);
                    }
                }
                for (FigurePanelItem panel : figurePanels) {
                    if (!isPage(panel)) {
                        drawFigurePanel(g2, panel);
                    }
                }
            }

            private void drawPageBackgrounds(Graphics2D g2) {
                g2.setColor(Color.WHITE);
                for (FigurePanelItem panel : figurePanels) {
                    if (isPage(panel)) {
                        Rectangle bounds = panelToPixelRect(panel);
                        g2.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
                    }
                }
            }

            private void drawFigurePanel(Graphics2D g2, FigurePanelItem panel) {
                    Rectangle px = panelToPixelRect(panel);
                    if (!isPage(panel) && panel.imageContent != null) {
                        g2.drawImage(panel.imageContent, px.x, px.y, px.width, px.height, null);
                    }
                    if (!isPage(panel)) {
                        drawAspectRatioMismatchHint(g2, panel, px);
                        drawSourceRegionOverlay(g2, panel);
                        drawPanelLabel(g2, panel);
                        drawPanelScaleBar(g2, panel);
                    }
                    if (!previewMode && interactionMode == InteractionMode.LABEL_MOVE && activeFigurePanel == panel) {
                        drawLabelStickPoints(g2, panel);
                    }
                    if (!previewMode) {
                        Stroke previousStroke = g2.getStroke();
                        boolean multiSelected = selectedFigurePanels.size() > 1
                                && selectedFigurePanels.contains(panel);
                        g2.setColor(new Color(0, 102, 255));
                        if (multiSelected) {
                            g2.setStroke(new BasicStroke(2f));
                        }
                        if (panel == selectedFigurePanel && panel.parentContainer != null) {
                            g2.setStroke(new BasicStroke(2f));
                        }
                        g2.drawRect(px.x, px.y, px.width, px.height);
                        g2.setStroke(previousStroke);

                        if (hasSvgFragment(panel)) {
                            drawSvgBadge(g2, px);
                        }

                        if (isPage(panel)) {
                            drawPageBadge(g2, panel, px);
                        }

                        if (panel.linkGroupId > 0) {
                            drawLinkBadge(g2, panel, px);
                        }

                        drawPanelActionHandles(g2, panel, px);
                    }

                    if (!previewMode && panel == selectedFigurePanel) {
                        Rectangle labelBounds = getLabelBoundsPx(panel, resolveRenderedLabelFont(panel));
                        if (labelBounds != null) {
                            g2.setColor(new Color(230, 110, 25));
                            g2.drawRect(labelBounds.x - 2, labelBounds.y - 2,
                                    Math.max(1, labelBounds.width + 4), Math.max(1, labelBounds.height + 4));
                        }
                        if (interactionMode == InteractionMode.SCALEBAR_MOVE && activeFigurePanel == panel) {
                            ScaleBarGeometry geometry = computeScaleBarGeometry(panel);
                            if (geometry != null && geometry.boundsPx != null) {
                                g2.setColor(new Color(230, 110, 25));
                                Rectangle b = geometry.boundsPx;
                                g2.drawRect(b.x - 2, b.y - 2, Math.max(1, b.width + 4), Math.max(1, b.height + 4));
                            }
                        }
                        if (panel.parentContainer != null) {
                            drawSplitAdjustmentHandles(g2, panel);
                        } else {
                            drawHandle(g2, px.x, px.y);
                            drawHandle(g2, px.x + px.width, px.y);
                            drawHandle(g2, px.x, px.y + px.height);
                            drawHandle(g2, px.x + px.width, px.y + px.height);
                        }
                    }
            }

            private void drawSelectionMarquee(Graphics2D g2) {
                Rectangle marquee = getMarqueeRectangle();
                if (previewMode || interactionMode != InteractionMode.MARQUEE || marquee == null) {
                    return;
                }
                g2.setColor(new Color(200, 0, 0, 35));
                g2.fillRect(marquee.x, marquee.y, marquee.width, marquee.height);
                Stroke previousStroke = g2.getStroke();
                g2.setStroke(new BasicStroke(1.5f));
                g2.setColor(new Color(200, 0, 0));
                g2.drawRect(marquee.x, marquee.y, marquee.width, marquee.height);
                g2.setStroke(previousStroke);
            }

            private void drawNestedPanelDragPreview(Graphics2D g2) {
                if (interactionMode != InteractionMode.NESTED_PANEL_DRAG || !nestedDragStarted
                        || activeFigurePanel == null || nestedDragCurrentPointPx == null) {
                    return;
                }
                Rectangle sourceBounds = panelToPixelRect(activeFigurePanel);
                double scale = Math.min(0.65,
                        Math.min(140.0 / Math.max(1, sourceBounds.width), 100.0 / Math.max(1, sourceBounds.height)));
                int width = Math.max(1, (int) Math.round(sourceBounds.width * scale));
                int height = Math.max(1, (int) Math.round(sourceBounds.height * scale));
                int x = nestedDragCurrentPointPx.x - width / 2;
                int y = nestedDragCurrentPointPx.y - height / 2;

                if (activeFigurePanel.imageContent != null) {
                    g2.drawImage(activeFigurePanel.imageContent, x, y, width, height, null);
                } else {
                    g2.setColor(new Color(235, 240, 255));
                    g2.fillRect(x, y, width, height);
                }
                Stroke previousStroke = g2.getStroke();
                g2.setStroke(new BasicStroke(2f));
                g2.setColor(new Color(0, 102, 255));
                g2.drawRect(x, y, width, height);
                g2.setStroke(previousStroke);
            }

            private void finishNestedPanelDrag(Point releasePoint) {
                FigurePanelItem source = activeFigurePanel;
                if (!nestedDragStarted || source == null || source.parentContainer == null || releasePoint == null) {
                    return;
                }
                double xMm = xPixelToMm(releasePoint.x);
                double yMm = yPixelToMm(releasePoint.y);
                FigurePanelItem dropPanel = findFigurePanelAt(xMm, yMm);

                if (dropPanel == null) {
                    FigurePanelItem copy = new FigurePanelItem(
                            Math.max(0.0, xMm - source.widthMm / 2.0),
                            Math.max(0.0, yMm - source.heightMm / 2.0),
                            source.widthMm,
                            source.heightMm,
                            allocatePanelInternalImageId());
                    applyPanelContentState(copy, capturePanelContentState(source), true);
                    copy.labelText = source.labelText;
                    copy.labelOffsetXmm = source.labelOffsetXmm;
                    copy.labelOffsetYmm = source.labelOffsetYmm;
                    copy.labelFontName = source.labelFontName;
                    copy.labelFontStyle = source.labelFontStyle;
                    copy.labelFontSize = source.labelFontSize;
                    copy.labelColorHex = source.labelColorHex;
                    copy.imageContent = duplicateBufferedImage(source.imageContent);
                    figurePanels.add(copy);
                    setSelectedFigurePanel(copy);
                    return;
                }

                if (dropPanel == source || dropPanel.parentContainer == null || !dropPanel.childPanels.isEmpty()) {
                    return;
                }
                PanelContentState sourceState = capturePanelContentState(source);
                PanelContentState targetState = capturePanelContentState(dropPanel);
                applyPanelContentState(source, targetState, true);
                applyPanelContentState(dropPanel, sourceState, true);
                notifySelectionChanged();
                repaint();
                if (nestedPanelDropListener != null) {
                    nestedPanelDropListener.nestedPanelsSwapped(source.internalImageId, dropPanel.internalImageId);
                }
            }

            private PanelContentState capturePanelContentState(FigurePanelItem panel) {
                return new PanelContentState(
                        panel.typeName,
                        panel.dataSource,
                        panel.sourceRectCoords,
                        panel.imageData == null ? new DataSource() : panel.imageData.clone(),
                        new LinkedHashMap<>(panel.customProperties),
                        panel.imageContent,
                        panel.svgFragment,
                        panel.renderedImageWidthPx,
                        panel.renderedImageHeightPx);
            }

            private void applyPanelContentState(FigurePanelItem panel, PanelContentState state,
                    boolean fitSourceRectToPanel) {
                if (panel == null || state == null) {
                    return;
                }
                panel.typeName = state.typeName;
                panel.dataSource = state.dataSource;
                panel.sourceRectCoords = state.sourceRectCoords;
                panel.sourceRectPanelWidthMm = fitSourceRectToPanel && state.sourceRectCoords != null
                        ? panel.widthMm : Double.NaN;
                panel.sourceRectPanelHeightMm = fitSourceRectToPanel && state.sourceRectCoords != null
                        ? panel.heightMm : Double.NaN;
                panel.imageData = state.imageData == null ? new DataSource() : state.imageData.clone();
                panel.customProperties = new LinkedHashMap<>(state.customProperties);
                panel.imageContent = state.imageContent;
                panel.svgFragment = state.svgFragment;
                panel.renderedImageWidthPx = state.renderedImageWidthPx;
                panel.renderedImageHeightPx = state.renderedImageHeightPx;
            }

            private Rectangle getMarqueeRectangle() {
                if (marqueeStartPointPx == null || marqueeCurrentPointPx == null) {
                    return null;
                }
                int left = Math.min(marqueeStartPointPx.x, marqueeCurrentPointPx.x);
                int top = Math.min(marqueeStartPointPx.y, marqueeCurrentPointPx.y);
                int width = Math.abs(marqueeCurrentPointPx.x - marqueeStartPointPx.x);
                int height = Math.abs(marqueeCurrentPointPx.y - marqueeStartPointPx.y);
                return new Rectangle(left, top, width, height);
            }

            private void finishMarqueeSelection(Point releasePoint) {
                if (marqueeStartPointPx == null || releasePoint == null) {
                    return;
                }
                marqueeCurrentPointPx = releasePoint;
                Rectangle marquee = getMarqueeRectangle();
                if (marquee == null) {
                    return;
                }
                if (Math.hypot(marquee.width, marquee.height) < DRAW_CREATE_THRESHOLD_PX) {
                    if (!isPage(marqueeClickPanel)) {
                        toggleFigurePanelSelection(marqueeClickPanel);
                    }
                    return;
                }

                FigurePanelItem lastAdded = null;
                for (FigurePanelItem panel : figurePanels) {
                    if (isPage(panel)) {
                        continue;
                    }
                    Rectangle bounds = panelToPixelRect(panel);
                    boolean touches = marquee.x <= bounds.x + bounds.width
                            && marquee.x + marquee.width >= bounds.x
                            && marquee.y <= bounds.y + bounds.height
                            && marquee.y + marquee.height >= bounds.y;
                    if (touches) {
                        selectedFigurePanels.add(panel);
                        lastAdded = panel;
                    }
                }
                if (lastAdded != null) {
                    selectedFigurePanel = lastAdded;
                    clearGuideSelectionInternal();
                    if (previewMode) {
                        setPreviewMode(false);
                    }
                }
                notifySelectionChanged();
                repaint();
            }

            private boolean hasSvgFragment(FigurePanelItem panel) {
                return panel != null && panel.svgFragment != null && !panel.svgFragment.trim().isEmpty();
            }

            private void drawSvgBadge(Graphics2D g2, Rectangle panelBounds) {
                if (panelBounds == null) {
                    return;
                }

                Graphics2D badgeG = (Graphics2D) g2.create();
                String text = "svg";
                Font badgeFont = new Font("SansSerif", Font.BOLD, 9);
                badgeG.setFont(badgeFont);
                FontMetrics fm = badgeG.getFontMetrics();

                int padX = 4;
                int padY = 2;
                int badgeW = fm.stringWidth(text) + padX * 2;
                int badgeH = fm.getAscent() + fm.getDescent() + padY * 2;
                int x = panelBounds.x + panelBounds.width - badgeW - 4;
                int y = panelBounds.y + 4;

                badgeG.setColor(new Color(0x00, 0xB9, 0x13));
                badgeG.fillRoundRect(x, y, badgeW, badgeH, 6, 6);
                badgeG.setColor(Color.WHITE);
                int baseline = y + padY + fm.getAscent();
                badgeG.drawString(text, x + padX, baseline);
                badgeG.dispose();
            }

            private void drawPageBadge(Graphics2D g2, FigurePanelItem panel, Rectangle panelBounds) {
                Rectangle badge = getPageBadgeBounds(panel, panelBounds);
                String text = getPageBadgeText(panel);
                Graphics2D badgeG = (Graphics2D) g2.create();
                Font font = new Font("SansSerif", Font.BOLD, 9);
                badgeG.setFont(font);
                badgeG.setColor(new Color(0, 102, 255));
                badgeG.fillRoundRect(badge.x, badge.y, badge.width, badge.height, 6, 6);
                badgeG.setColor(Color.WHITE);
                FontMetrics metrics = badgeG.getFontMetrics();
                badgeG.drawString(text, badge.x + 4, badge.y + 2 + metrics.getAscent());
                badgeG.dispose();
            }

            private void drawLinkBadge(Graphics2D g2, FigurePanelItem panel, Rectangle panelBounds) {
                Graphics2D badgeG = (Graphics2D) g2.create();
                String text = Integer.toString(panel.linkGroupId);
                Font font = new Font("SansSerif", Font.BOLD, 10);
                badgeG.setFont(font);
                FontMetrics metrics = badgeG.getFontMetrics();
                int padX = 4;
                int padY = 2;
                int iconWidth = 14;
                int iconGap = 3;
                int width = iconWidth + iconGap + metrics.stringWidth(text) + padX * 2;
                int height = metrics.getAscent() + metrics.getDescent() + padY * 2;
                int x = panelBounds.x + panelBounds.width - width - 4;
                int y = panelBounds.y + 4 + (hasSvgFragment(panel) ? height + 3 : 0);
                badgeG.setColor(new Color(255, 215, 0));
                badgeG.fillRoundRect(x, y, width, height, 6, 6);
                badgeG.setColor(Color.BLACK);
                Stroke previousStroke = badgeG.getStroke();
                badgeG.setStroke(new BasicStroke(1.4f));
                Graphics2D iconG = (Graphics2D) badgeG.create();
                iconG.translate(x + padX + iconWidth / 2.0, y + height / 2.0);
                iconG.rotate(-Math.PI / 4.0);
                iconG.drawRoundRect(-7, -4, 9, 6, 5, 5);
                iconG.drawRoundRect(-2, -2, 9, 6, 5, 5);
                iconG.dispose();
                badgeG.setStroke(previousStroke);
                badgeG.drawString(text, x + padX + iconWidth + iconGap,
                        y + padY + metrics.getAscent());
                badgeG.dispose();
            }

            private String getPageBadgeText(FigurePanelItem page) {
                String title = page.customProperties.get(PageContentProvider.TITLE_KEY);
                if (title != null && !title.trim().isEmpty()) {
                    return title.trim();
                }
                int number = 0;
                for (FigurePanelItem panel : figurePanels) {
                    if (isPage(panel)) {
                        number++;
                    }
                    if (panel == page) {
                        break;
                    }
                }
                return "page_" + Math.max(1, number);
            }

            private Rectangle getPageBadgeBounds(FigurePanelItem page, Rectangle panelBounds) {
                Font font = new Font("SansSerif", Font.BOLD, 9);
                FontMetrics metrics = getFontMetrics(font);
                String text = getPageBadgeText(page);
                int width = metrics.stringWidth(text) + 8;
                int height = metrics.getAscent() + metrics.getDescent() + 4;
                return new Rectangle(panelBounds.x, panelBounds.y - height, width, height);
            }

            private boolean isPage(FigurePanelItem panel) {
                return panel != null && PAGE_ITEM_TYPE.equals(panel.typeName);
            }

            private boolean hasPages() {
                for (FigurePanelItem panel : figurePanels) {
                    if (isPage(panel)) {
                        return true;
                    }
                }
                return false;
            }

            private void drawPanelLabel(Graphics2D g2, FigurePanelItem panel) {
                if (panel == null || !panel.childPanels.isEmpty()
                        || panel.labelText == null || panel.labelText.trim().isEmpty()) {
                    return;
                }

                Font font = resolveRenderedLabelFont(panel);
                Rectangle labelBounds = getLabelBoundsPx(panel, font);
                if (labelBounds == null) {
                    return;
                }

                Graphics2D textG = (Graphics2D) g2.create();
                textG.setFont(font);
                textG.setColor(resolveLabelColor(panel));
                FontMetrics fm = textG.getFontMetrics();
                int baseline = labelBounds.y + fm.getAscent();
                textG.drawString(panel.labelText, labelBounds.x, baseline);
                textG.dispose();
            }

            private void drawPanelScaleBar(Graphics2D g2, FigurePanelItem panel) {
                ScaleBarGeometry geometry = computeScaleBarGeometry(panel);
                if (geometry == null || geometry.boundsPx == null) {
                    return;
                }

                Graphics2D barG = (Graphics2D) g2.create();
                barG.setColor(resolveScaleBarColor(panel));
                Rectangle bounds = geometry.boundsPx;
                barG.fillRect(bounds.x, bounds.y, Math.max(1, bounds.width), Math.max(1, bounds.height));
                barG.dispose();
            }

            private Color resolveScaleBarColor(FigurePanelItem panel) {
                Color fallback = Toolbar.getForegroundColor();
                if (fallback == null) {
                    fallback = Color.BLACK;
                }

                if (panel == null || panel.customProperties == null) {
                    return fallback;
                }

                String rawHex = panel.customProperties.get(SCALEBAR_COLOR_PROPERTY_KEY);
                if (rawHex == null || rawHex.trim().isEmpty()) {
                    panel.customProperties.put(SCALEBAR_COLOR_PROPERTY_KEY, toHexColor(fallback));
                    return fallback;
                }

                try {
                    return Color.decode(rawHex.trim());
                } catch (NumberFormatException ex) {
                    panel.customProperties.put(SCALEBAR_COLOR_PROPERTY_KEY, toHexColor(fallback));
                    return fallback;
                }
            }

            private void drawAspectRatioMismatchHint(Graphics2D g2, FigurePanelItem panel, Rectangle px) {
                if (!shouldShowAspectRatioMismatchHint(panel, px)) {
                    return;
                }

                Graphics2D crossG = (Graphics2D) g2.create();
                Stroke previous = crossG.getStroke();
                crossG.setColor(new Color(220, 20, 20, 200));
                crossG.setStroke(new BasicStroke(2f));
                crossG.drawLine(px.x, px.y, px.x + px.width, px.y + px.height);
                crossG.drawLine(px.x + px.width, px.y, px.x, px.y + px.height);
                crossG.setStroke(previous);
                crossG.dispose();
            }

            private boolean shouldShowAspectRatioMismatchHint(FigurePanelItem panel, Rectangle px) {
                if (panel == null || panel.imageContent == null || px == null) {
                    return false;
                }
                if (panel.renderedImageWidthPx <= 0 || panel.renderedImageHeightPx <= 0) {
                    return false;
                }

                double renderedAspect = panel.renderedImageWidthPx / (double) panel.renderedImageHeightPx;
                double panelAspect = panel.widthMm / Math.max(1e-9, panel.heightMm);
                double relativeDelta = Math.abs(renderedAspect - panelAspect)
                        / Math.max(1e-9, Math.max(renderedAspect, panelAspect));
                return relativeDelta > 0.005;
            }

            private void drawLabelStickPoints(Graphics2D g2, FigurePanelItem panel) {
                if (panel == null) {
                    return;
                }

                double[] labelSizeMm = measureLabelSizeMm(panel);
                List<SnapPosition> stickPoints = collectPreferredLabelPositions(panel, labelSizeMm[0], labelSizeMm[1]);
                if (stickPoints.isEmpty()) {
                    return;
                }

                Graphics2D pointsG = (Graphics2D) g2.create();
                int radiusPx = 4;
                for (SnapPosition stick : stickPoints) {
                    int cx = mmToXPixel(panel.xMm + stick.xMm);
                    int cy = mmToYPixel(panel.yMm + stick.yMm);
                    pointsG.setColor(new Color(255, 140, 0, 120));
                    pointsG.fillOval(cx - radiusPx, cy - radiusPx, radiusPx * 2, radiusPx * 2);
                    pointsG.setColor(new Color(255, 140, 0));
                    pointsG.drawOval(cx - radiusPx, cy - radiusPx, radiusPx * 2, radiusPx * 2);
                }
                pointsG.dispose();
            }

            private double[] measureLabelSizeMm(FigurePanelItem panel) {
                if (panel == null || panel.labelText == null || panel.labelText.trim().isEmpty()) {
                    return new double[] { 0.0, 0.0 };
                }

                FontMetrics fm = getFontMetrics(resolveRenderedLabelFont(panel));
                if (fm == null) {
                    return new double[] { 0.0, 0.0 };
                }

                double pixelsPerMm = Math.max(1e-9, getPixelsPerMm());
                double widthMm = Math.max(0.0, fm.stringWidth(panel.labelText) / pixelsPerMm);
                double heightMm = Math.max(0.0, fm.getHeight() / pixelsPerMm);
                return new double[] { widthMm, heightMm };
            }

            private Font resolveLabelFont(FigurePanelItem panel) {
                if (panel != null && panel.labelFontName != null && !panel.labelFontName.trim().isEmpty()) {
                    int safeStyle = panel.labelFontStyle;
                    int safeSize = Math.max(6, panel.labelFontSize);
                    try {
                        return new Font(panel.labelFontName, safeStyle, safeSize);
                    } catch (Throwable ignored) {
                        // Fall back to current Text tool font.
                    }
                }
                return resolveCurrentTextToolFont();
            }

            private Font resolveRenderedLabelFont(FigurePanelItem panel) {
                Font base = resolveLabelFont(panel);
                float scaledSize = (float) Math.max(1.0, base.getSize2D() * zoom);
                return base.deriveFont(scaledSize);
            }

            private Color resolveLabelColor(FigurePanelItem panel) {
                if (panel != null) {
                    Color stored = parseHexColor(panel.labelColorHex);
                    if (stored != null) {
                        return stored;
                    }
                }
                return Color.BLACK;
            }

            private Color parseHexColor(String rawHex) {
                if (rawHex == null || rawHex.trim().isEmpty()) {
                    return null;
                }
                String candidate = rawHex.trim();
                if (!candidate.startsWith("#")) {
                    candidate = "#" + candidate;
                }
                try {
                    return Color.decode(candidate);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }

            private Font resolveCurrentTextToolFont() {
                try {
                    Class<?> textRoiClass = TextRoi.class;
                    String name = (String) textRoiClass.getMethod("getFont").invoke(null);
                    Number styleValue = (Number) textRoiClass.getMethod("getStyle").invoke(null);
                    Number sizeValue = (Number) textRoiClass.getMethod("getSize").invoke(null);
                    int style = styleValue == null ? Font.PLAIN : styleValue.intValue();
                    int size = Math.max(6, sizeValue == null ? 12 : sizeValue.intValue());
                    if (name == null || name.trim().isEmpty()) {
                        name = "SansSerif";
                    }
                    return new Font(name, style, size);
                } catch (Throwable ignored) {
                    return new Font("SansSerif", Font.PLAIN, 12);
                }
            }

            private Color resolveCurrentTextToolColor() {
                try {
                    Color color = ij.gui.Toolbar.getForegroundColor();
                    return color == null ? Color.BLACK : color;
                } catch (Throwable ignored) {
                    return Color.BLACK;
                }
            }

            private void drawSplitAdjustmentHandles(Graphics2D g2, FigurePanelItem panel) {
                List<SplitHandleHit> splitHandles = getSplitHandlesForSelectedPanel(panel);
                for (SplitHandleHit handle : splitHandles) {
                    g2.setColor(new Color(255, 255, 255));
                    g2.fillOval(handle.centerXpx - SPLIT_HANDLE_RADIUS_PX,
                            handle.centerYpx - SPLIT_HANDLE_RADIUS_PX,
                            SPLIT_HANDLE_RADIUS_PX * 2,
                            SPLIT_HANDLE_RADIUS_PX * 2);
                    g2.setColor(new Color(230, 110, 25));
                    g2.drawOval(handle.centerXpx - SPLIT_HANDLE_RADIUS_PX,
                            handle.centerYpx - SPLIT_HANDLE_RADIUS_PX,
                            SPLIT_HANDLE_RADIUS_PX * 2,
                            SPLIT_HANDLE_RADIUS_PX * 2);
                }
            }

            private void drawHandle(Graphics2D g2, int centerX, int centerY) {
                int h = HANDLE_SIZE_PX / 2;
                g2.setColor(Color.WHITE);
                g2.fillRect(centerX - h, centerY - h, HANDLE_SIZE_PX, HANDLE_SIZE_PX);
                g2.setColor(new Color(0, 102, 255));
                g2.drawRect(centerX - h, centerY - h, HANDLE_SIZE_PX, HANDLE_SIZE_PX);
            }

            private void drawPanelActionHandles(Graphics2D g2, FigurePanelItem panel, Rectangle panelRectPx) {
                for (PanelActionHandle handle : getPanelActionHandles(panel, panelRectPx)) {
                    if (handle.handleType == PanelActionHandleType.SELECT_PANEL) {
                        if (isPage(panel)) {
                            continue;
                        }
                        g2.setColor(new Color(0, 102, 255));
                        g2.fillRect(handle.boundsPx.x, handle.boundsPx.y, handle.boundsPx.width, handle.boundsPx.height);
                        g2.setColor(Color.WHITE);
                        g2.drawRect(handle.boundsPx.x, handle.boundsPx.y, handle.boundsPx.width, handle.boundsPx.height);
                    }
                }
            }

            private void updatePreferredSize() {
                JViewport viewport = getViewport();
                Point oldPosition = viewport == null ? null : viewport.getViewPosition();
                int oldOriginX = getOriginXPixel();
                int oldOriginY = getOriginYPixel();
                double minX = Double.POSITIVE_INFINITY;
                double minY = Double.POSITIVE_INFINITY;
                double maxX = Double.NEGATIVE_INFINITY;
                double maxY = Double.NEGATIVE_INFINITY;
                for (FigurePanelItem panel : figurePanels) {
                    minX = Math.min(minX, panel.xMm);
                    minY = Math.min(minY, panel.yMm);
                    maxX = Math.max(maxX, panel.xMm + panel.widthMm);
                    maxY = Math.max(maxY, panel.yMm + panel.heightMm);
                }
                boolean hasPanels = !figurePanels.isEmpty();
                canvasCenterXmm = hasPanels ? (minX + maxX) / 2.0 : 0.0;
                canvasCenterYmm = hasPanels ? (minY + maxY) / 2.0 : 0.0;
                double widthMm = hasPanels ? Math.max(MIN_CANVAS_SIZE_MM, 3.0 * (maxX - minX))
                        : MIN_CANVAS_SIZE_MM;
                double heightMm = hasPanels ? Math.max(MIN_CANVAS_SIZE_MM, 3.0 * (maxY - minY))
                        : MIN_CANVAS_SIZE_MM;
                Dimension size = new Dimension(canvasSizePixels(widthMm), canvasSizePixels(heightMm));
                if (!size.equals(getPreferredSize())
                        || oldOriginX != (int) Math.round(size.width / 2 - canvasCenterXmm * getPixelsPerMm())
                        || oldOriginY != (int) Math.round(size.height / 2 - canvasCenterYmm * getPixelsPerMm())) {
                    setPreferredSize(size);
                    revalidate();
                    if (viewport != null) {
                        viewport.setViewSize(size);
                        viewport.setViewPosition(clampToViewport(new Point(
                                oldPosition.x + getOriginXPixel() - oldOriginX,
                                oldPosition.y + getOriginYPixel() - oldOriginY), viewport));
                    }
                }
            }

            private int canvasSizePixels(double sizeMm) {
                return (int) Math.max(1, Math.min(Integer.MAX_VALUE / 4,
                        Math.round(sizeMm * getPixelsPerMm())));
            }

            private JViewport getViewport() {
                return (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
            }

            private int getOriginXPixel() {
                return (int) Math.round(getPreferredSize().width / 2 - canvasCenterXmm * getPixelsPerMm());
            }

            private int getOriginYPixel() {
                return (int) Math.round(getPreferredSize().height / 2 - canvasCenterYmm * getPixelsPerMm());
            }

            private int mmToXPixel(double mm) {
                return (int) Math.round(getOriginXPixel() + mm * getPixelsPerMm());
            }

            private int mmToYPixel(double mm) {
                return (int) Math.round(getOriginYPixel() + mm * getPixelsPerMm());
            }

            private double xPixelToMm(int xPixel) {
                return (xPixel - getOriginXPixel()) / getPixelsPerMm();
            }

            private double yPixelToMm(int yPixel) {
                return (yPixel - getOriginYPixel()) / getPixelsPerMm();
            }

            private Point getCenteredViewPositionForMm(double xMm, double yMm, JViewport viewport) {
                Dimension extent = viewport.getExtentSize();
                int x = mmToXPixel(xMm) - extent.width / 2;
                int y = mmToYPixel(yMm) - extent.height / 2;
                return clampToViewport(new Point(x, y), viewport);
            }

            private void fitAllFigurePanelsInViewport(JViewport viewport) {
                fitAllFigurePanelsInViewport(viewport, false, () -> { });
            }

            private void fitAllFigurePanelsInViewport(JViewport viewport, boolean easing, Runnable finished) {
                if (viewport == null || figurePanels.isEmpty()) {
                    setZoom(1.0, null);
                    if (viewport != null) {
                        viewport.setViewPosition(getCenteredViewPositionForMm(0.0, 0.0, viewport));
                    }
                    finished.run();
                    return;
                }

                double minXmm = Double.POSITIVE_INFINITY;
                double minYmm = Double.POSITIVE_INFINITY;
                double maxXmm = Double.NEGATIVE_INFINITY;
                double maxYmm = Double.NEGATIVE_INFINITY;
                for (FigurePanelItem panel : figurePanels) {
                    if (panel == null) {
                        continue;
                    }
                    minXmm = Math.min(minXmm, panel.xMm);
                    minYmm = Math.min(minYmm, panel.yMm);
                    maxXmm = Math.max(maxXmm, panel.xMm + panel.widthMm);
                    maxYmm = Math.max(maxYmm, panel.yMm + panel.heightMm);
                }

                if (!Double.isFinite(minXmm) || !Double.isFinite(minYmm)
                        || !Double.isFinite(maxXmm) || !Double.isFinite(maxYmm)) {
                    finished.run();
                    return;
                }

                fitBoundsInViewport(viewport, minXmm, minYmm, maxXmm, maxYmm, easing, finished);
            }

            @SuppressWarnings("unused")
            private void fitBoundsInViewport(JViewport viewport, double minXmm, double minYmm,
                    double maxXmm, double maxYmm) {
                fitBoundsInViewport(viewport, minXmm, minYmm, maxXmm, maxYmm, false, () -> { });
            }

            private void fitBoundsInViewport(JViewport viewport, double minXmm, double minYmm,
                    double maxXmm, double maxYmm, boolean easing, Runnable finished) {
                stopViewTransition();
                if (viewport == null) { finished.run(); return; }
                Dimension extent = viewport.getExtentSize();
                int paddingPx = 32;
                double availableWidthPx = Math.max(1.0, extent.width - 2.0 * paddingPx);
                double availableHeightPx = Math.max(1.0, extent.height - 2.0 * paddingPx);
                double boundsWidthMm = Math.max(MIN_PANEL_SIZE_MM, maxXmm - minXmm);
                double boundsHeightMm = Math.max(MIN_PANEL_SIZE_MM, maxYmm - minYmm);
                double fitZoom = Math.min(
                        availableWidthPx / (boundsWidthMm * BASE_PIXELS_PER_MM),
                        availableHeightPx / (boundsHeightMm * BASE_PIXELS_PER_MM));

                double centerXmm = (minXmm + maxXmm) * 0.5;
                double centerYmm = (minYmm + maxYmm) * 0.5;
                if (!easing) {
                    setZoom(fitZoom, null);
                    viewport.setViewPosition(getCenteredViewPositionForMm(centerXmm, centerYmm, viewport));
                    finished.run();
                    return;
                }
                Point startPosition = viewport.getViewPosition();
                double startX = xPixelToMm(startPosition.x + extent.width / 2);
                double startY = yPixelToMm(startPosition.y + extent.height / 2);
                double startZoom = zoom;
                double endZoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, fitZoom));
                long started = System.nanoTime();
                viewTransitionFinished = finished;
                viewTransition = new javax.swing.Timer(15, event -> {
                    double t = Math.min(1.0, (System.nanoTime() - started) / 350000000.0);
                    double eased = t * t * (3.0 - 2.0 * t);
                    updatingViewTransition = true;
                    try {
                        setZoom(startZoom * Math.pow(endZoom / startZoom, eased), null);
                        viewport.setViewPosition(getCenteredViewPositionForMm(
                                startX + (centerXmm - startX) * eased,
                                startY + (centerYmm - startY) * eased, viewport));
                    } finally {
                        updatingViewTransition = false;
                    }
                    if (t >= 1.0) stopViewTransition();
                });
                viewTransition.start();
            }

            private Point clampToViewport(Point target, JViewport viewport) {
                Dimension extent = viewport.getExtentSize();
                Dimension content = getPreferredSize();
                int maxX = Math.max(0, content.width - extent.width);
                int maxY = Math.max(0, content.height - extent.height);
                int x = Math.max(0, Math.min(maxX, target.x));
                int y = Math.max(0, Math.min(maxY, target.y));
                return new Point(x, y);
            }

            private Point clampViewPosition(Point target, JViewport viewport) {
                return clampToViewport(target, viewport);
            }

            private Rectangle panelToPixelRect(FigurePanelItem panel) {
                int x1 = mmToXPixel(panel.xMm);
                int y1 = mmToYPixel(panel.yMm);
                int x2 = mmToXPixel(panel.xMm + panel.widthMm);
                int y2 = mmToYPixel(panel.yMm + panel.heightMm);

                int left = Math.min(x1, x2);
                int top = Math.min(y1, y2);
                int width = Math.max(1, Math.abs(x2 - x1));
                int height = Math.max(1, Math.abs(y2 - y1));
                return new Rectangle(left, top, width, height);
            }

            private FigurePanelItem findFigurePanelAt(double xMm, double yMm) {
                for (int i = figurePanels.size() - 1; i >= 0; i--) {
                    FigurePanelItem panel = figurePanels.get(i);
                    if (isPage(panel)) {
                        continue;
                    }
                    if (xMm >= panel.xMm && xMm <= panel.xMm + panel.widthMm
                            && yMm >= panel.yMm && yMm <= panel.yMm + panel.heightMm) {
                        return panel;
                    }
                }
                for (int i = figurePanels.size() - 1; i >= 0; i--) {
                    FigurePanelItem panel = figurePanels.get(i);
                    if (isPage(panel)
                            && xMm >= panel.xMm && xMm <= panel.xMm + panel.widthMm
                            && yMm >= panel.yMm && yMm <= panel.yMm + panel.heightMm) {
                        return panel;
                    }
                }
                return null;
            }

            private boolean selectDroppableFigurePanelAtCanvasPoint(Point canvasPoint) {
                if (canvasPoint == null) {
                    return false;
                }

                double xMm = xPixelToMm(canvasPoint.x);
                double yMm = yPixelToMm(canvasPoint.y);
                FigurePanelItem hitPanel = findFigurePanelAt(xMm, yMm);
                // Pages are canvas backgrounds, not content drop targets. Returning false
                // delegates the payload to the canvas-level drop workflow.
                if (hitPanel == null || isPage(hitPanel) || !hitPanel.childPanels.isEmpty()) {
                    return false;
                }

                setSelectedFigurePanel(hitPanel);
                return true;
            }

            private LabelHit findLabelHit(Point canvasPoint) {
                if (canvasPoint == null || previewMode) {
                    return null;
                }

                for (int i = figurePanels.size() - 1; i >= 0; i--) {
                    FigurePanelItem panel = figurePanels.get(i);
                    if (panel == null || !panel.childPanels.isEmpty()) {
                        continue;
                    }
                    Rectangle labelBounds = getLabelBoundsPx(panel, resolveRenderedLabelFont(panel));
                    if (labelBounds != null && labelBounds.contains(canvasPoint)) {
                        return new LabelHit(panel);
                    }
                }
                return null;
            }

            private ScaleBarHit findScaleBarHit(Point canvasPoint) {
                if (canvasPoint == null || previewMode) {
                    return null;
                }

                for (int i = figurePanels.size() - 1; i >= 0; i--) {
                    FigurePanelItem panel = figurePanels.get(i);
                    ScaleBarGeometry geometry = computeScaleBarGeometry(panel);
                    if (geometry != null && geometry.boundsPx != null && geometry.boundsPx.contains(canvasPoint)) {
                        return new ScaleBarHit(panel, geometry);
                    }
                }
                return null;
            }

            private Rectangle getLabelBoundsPx(FigurePanelItem panel, Font font) {
                if (panel == null || !panel.childPanels.isEmpty()
                        || panel.labelText == null || panel.labelText.trim().isEmpty() || font == null) {
                    return null;
                }

                FontMetrics fm = getFontMetrics(font);
                if (fm == null) {
                    return null;
                }

                int x = mmToXPixel(panel.xMm + panel.labelOffsetXmm);
                int yTop = mmToYPixel(panel.yMm + panel.labelOffsetYmm);
                int width = Math.max(1, fm.stringWidth(panel.labelText));
                int height = Math.max(1, fm.getHeight());
                return new Rectangle(x, yTop, width, height);
            }

            private ScaleBarGeometry computeScaleBarGeometry(FigurePanelItem panel) {
                if (panel == null || !isLinkedImagePanel(panel) || !panel.childPanels.isEmpty()) {
                    return null;
                }

                double scaleBarValue = resolveScaleBarValue(panel);
                if (!Double.isFinite(scaleBarValue) || scaleBarValue <= 0.0) {
                    return null;
                }

                int renderedWidthPx = resolveRenderedPanelWidthPx(panel);
                if (renderedWidthPx <= 0) {
                    return null;
                }

                String unitLabel = resolveScaleBarUnitLabel(panel);
                double pixelWidth = resolveScaleBarPixelWidth(panel, unitLabel);
                int barWidthPx = "px".equals(unitLabel)
                        ? (int) Math.round(scaleBarValue)
                        : (int) Math.round(scaleBarValue / Math.max(1e-9, pixelWidth));
                int maxWidthPx = Math.max(1, (int) Math.floor(renderedWidthPx * (2.0 / 3.0)));
                barWidthPx = Math.max(1, Math.min(maxWidthPx, barWidthPx));

                double barWidthMm = panel.widthMm * (barWidthPx / (double) renderedWidthPx);
                double marginMm = Math.max(0.0, labelCornerSnapThresholdMm);
                double barHeightMm = Math.max(0.05, 2.0 * marginMm);

                double baseXmm = Math.max(0.0, panel.widthMm - marginMm - barWidthMm);
                double baseYmm = Math.max(0.0, panel.heightMm - marginMm - barHeightMm);

                    double storedOffsetXmm = parseDoubleSafe(
                        panel.customProperties.get(SCALEBAR_OFFSET_X_PROPERTY_KEY), 0.0);
                    double storedOffsetYmm = parseDoubleSafe(
                        panel.customProperties.get(SCALEBAR_OFFSET_Y_PROPERTY_KEY), 0.0);

                double maxXmm = Math.max(0.0, panel.widthMm - barWidthMm);
                double maxYmm = Math.max(0.0, panel.heightMm - barHeightMm);
                double xMm = Math.max(0.0, Math.min(maxXmm, baseXmm + storedOffsetXmm));
                double yMm = Math.max(0.0, Math.min(maxYmm, baseYmm + storedOffsetYmm));

                int xPx1 = mmToXPixel(panel.xMm + xMm);
                int yPx1 = mmToYPixel(panel.yMm + yMm);
                int xPx2 = mmToXPixel(panel.xMm + xMm + barWidthMm);
                int yPx2 = mmToYPixel(panel.yMm + yMm + barHeightMm);
                Rectangle bounds = new Rectangle(
                        Math.min(xPx1, xPx2),
                        Math.min(yPx1, yPx2),
                        Math.max(1, Math.abs(xPx2 - xPx1)),
                        Math.max(1, Math.abs(yPx2 - yPx1)));

                return new ScaleBarGeometry(xMm, yMm, barWidthMm, barHeightMm, baseXmm, baseYmm, bounds);
            }

            private void updateScaleBarOffsetForDrag(FigurePanelItem panel, double candidateXmm, double candidateYmm) {
                ScaleBarGeometry geometry = computeScaleBarGeometry(panel);
                if (geometry == null) {
                    return;
                }

                double maxXmm = Math.max(0.0, panel.widthMm - geometry.widthMm);
                double maxYmm = Math.max(0.0, panel.heightMm - geometry.heightMm);
                double xMm = Math.max(0.0, Math.min(maxXmm, candidateXmm));
                double yMm = Math.max(0.0, Math.min(maxYmm, candidateYmm));

                double offsetXmm = xMm - geometry.baseXmm;
                double offsetYmm = yMm - geometry.baseYmm;
                panel.customProperties.put(SCALEBAR_OFFSET_X_PROPERTY_KEY, Double.toString(offsetXmm));
                panel.customProperties.put(SCALEBAR_OFFSET_Y_PROPERTY_KEY, Double.toString(offsetYmm));
            }

            private boolean isFigureJPanel(FigurePanelItem panel) {
                if (panel == null || panel.typeName == null) {
                    return false;
                }
                return FIGUREJ_PANEL_TYPE.equalsIgnoreCase(panel.typeName.trim());
            }

            private boolean isOmeroPanel(FigurePanelItem panel) {
                return panel != null && OMERO_PANEL_TYPE.equalsIgnoreCase(
                        panel.typeName == null ? "" : panel.typeName.trim());
            }

            /** Panels backed by a croppable source image: they support the
             * viewfinder link/linked-view flow and canvas scale bars. */
            private boolean isLinkedImagePanel(FigurePanelItem panel) {
                return isFigureJPanel(panel) || isOmeroPanel(panel);
            }

            private String resolveScaleBarUnitLabel(FigurePanelItem panel) {
                if (panel == null || panel.imageData == null) {
                    return "px";
                }
                String unit = panel.imageData.getUnit();
                if (unit == null || unit.trim().isEmpty()) {
                    return "px";
                }
                String normalized = unit.trim();
                if ("pixel".equalsIgnoreCase(normalized)
                        || "pixels".equalsIgnoreCase(normalized)
                        || "px".equalsIgnoreCase(normalized)) {
                    return "px";
                }
                return normalized;
            }

            private double resolveScaleBarPixelWidth(FigurePanelItem panel, String unitLabel) {
                if (panel == null || panel.imageData == null || "px".equals(unitLabel)) {
                    return 1.0;
                }
                double pixelWidth = panel.imageData.getPixelWidth();
                if (!Double.isFinite(pixelWidth) || pixelWidth <= 0.0) {
                    return 1.0;
                }
                return pixelWidth;
            }

            private int resolveRenderedPanelWidthPx(FigurePanelItem panel) {
                if (panel == null) {
                    return 0;
                }
                if (panel.renderedImageWidthPx > 0) {
                    return panel.renderedImageWidthPx;
                }
                if (panel.imageContent != null) {
                    return Math.max(1, panel.imageContent.getWidth());
                }
                return 0;
            }

            private double resolveScaleBarValue(FigurePanelItem panel) {
                if (panel == null || panel.customProperties == null) {
                    return Double.NaN;
                }
                String raw = panel.customProperties.get(SCALEBAR_SIZE_PROPERTY_KEY);
                if (raw == null || raw.trim().isEmpty()) {
                    return Double.NaN;
                }
                return parseDoubleSafe(raw.trim(), Double.NaN);
            }

            private void clearScaleBarAttachmentOnResize(FigurePanelItem panel,
                    double oldWidthMm,
                    double oldHeightMm,
                    double newWidthMm,
                    double newHeightMm) {
                if (!isLinkedImagePanel(panel) || panel.customProperties == null) {
                    return;
                }

                double eps = 1e-6;
                boolean resized = Math.abs(oldWidthMm - newWidthMm) > eps || Math.abs(oldHeightMm - newHeightMm) > eps;
                if (!resized) {
                    return;
                }

                panel.customProperties.remove(SCALEBAR_SIZE_PROPERTY_KEY);
                panel.customProperties.remove(SCALEBAR_OFFSET_X_PROPERTY_KEY);
                panel.customProperties.remove(SCALEBAR_OFFSET_Y_PROPERTY_KEY);
                panel.customProperties.remove(SCALEBAR_COLOR_PROPERTY_KEY);
            }

            private double parseDoubleSafe(String raw, double fallback) {
                if (raw == null || raw.trim().isEmpty()) {
                    return fallback;
                }
                try {
                    return Double.parseDouble(raw.trim().replace(',', '.'));
                } catch (NumberFormatException ex) {
                    return fallback;
                }
            }

            private PanelActionHandleHit findPanelActionHandleHit(Point canvasPoint) {
                if (canvasPoint == null || previewMode) {
                    return null;
                }

                for (int i = figurePanels.size() - 1; i >= 0; i--) {
                    FigurePanelItem panel = figurePanels.get(i);
                    Rectangle panelRectPx = panelToPixelRect(panel);
                    List<PanelActionHandle> handles = getPanelActionHandles(panel, panelRectPx);
                    for (int h = handles.size() - 1; h >= 0; h--) {
                        PanelActionHandle handle = handles.get(h);
                        if (handle.boundsPx.contains(canvasPoint)) {
                            return new PanelActionHandleHit(panel, handle.handleType);
                        }
                    }
                }
                return null;
            }

            private List<PanelActionHandle> getPanelActionHandles(FigurePanelItem panel, Rectangle panelRectPx) {
                List<PanelActionHandle> handles = new ArrayList<>();
                if (panel == null || panelRectPx == null || previewMode) {
                    return handles;
                }

                // Action handles are reserved for top-level panels to avoid overlap with nested layouts.
                if (panel.parentContainer != null) {
                    return handles;
                }

                handles.add(new PanelActionHandle(
                        PanelActionHandleType.SELECT_PANEL,
                        isPage(panel) ? getPageBadgeBounds(panel, panelRectPx) : getSelectPanelHandleBounds(panelRectPx)));
                return handles;
            }

            private Rectangle getSelectPanelHandleBounds(Rectangle panelRectPx) {
                return new Rectangle(
                        panelRectPx.x,
                        panelRectPx.y - PANEL_ACTION_HANDLE_SIZE_PX,
                        PANEL_ACTION_HANDLE_SIZE_PX,
                        PANEL_ACTION_HANDLE_SIZE_PX);
            }

            private HandleHit findHandleHit(Point canvasPoint) {
                if (selectedFigurePanel == null || canvasPoint == null) {
                    return null;
                }

                if (selectedFigurePanel.parentContainer != null) {
                    return null;
                }

                Rectangle px = panelToPixelRect(selectedFigurePanel);
                if (isOnHandle(canvasPoint, px.x, px.y)) {
                    return new HandleHit(selectedFigurePanel, HandleType.TOP_LEFT);
                }
                if (isOnHandle(canvasPoint, px.x + px.width, px.y)) {
                    return new HandleHit(selectedFigurePanel, HandleType.TOP_RIGHT);
                }
                if (isOnHandle(canvasPoint, px.x, px.y + px.height)) {
                    return new HandleHit(selectedFigurePanel, HandleType.BOTTOM_LEFT);
                }
                if (isOnHandle(canvasPoint, px.x + px.width, px.y + px.height)) {
                    return new HandleHit(selectedFigurePanel, HandleType.BOTTOM_RIGHT);
                }
                return null;
            }

            private SplitHandleHit findSplitHandleHit(Point canvasPoint) {
                if (canvasPoint == null || selectedFigurePanel == null || selectedFigurePanel.parentContainer == null) {
                    return null;
                }

                for (SplitHandleHit handle : getSplitHandlesForSelectedPanel(selectedFigurePanel)) {
                    int dx = canvasPoint.x - handle.centerXpx;
                    int dy = canvasPoint.y - handle.centerYpx;
                    int radius = SPLIT_HANDLE_RADIUS_PX + 2;
                    if (dx * dx + dy * dy <= radius * radius) {
                        return handle;
                    }
                }

                return null;
            }

            private List<SplitHandleHit> getSplitHandlesForSelectedPanel(FigurePanelItem selectedPanel) {
                List<SplitHandleHit> handles = new ArrayList<>();
                if (selectedPanel == null || selectedPanel.parentContainer == null) {
                    return handles;
                }

                handles.addAll(getSplitHandlesForChildPanel(selectedPanel, selectedPanel));

                FigurePanelItem parentPanel = selectedPanel.parentContainer;
                if (parentPanel.parentContainer != null) {
                    handles.addAll(getSplitHandlesForChildPanel(parentPanel, selectedPanel));
                }

                return handles;
            }

            private List<SplitHandleHit> getSplitHandlesForChildPanel(FigurePanelItem childPanel,
                    FigurePanelItem selectedTargetPanel) {
                List<SplitHandleHit> handles = new ArrayList<>();
                if (childPanel == null || childPanel.parentContainer == null) {
                    return handles;
                }

                FigurePanelItem container = childPanel.parentContainer;
                SplitOrientation orientation = container.splitOrientation;
                if (orientation == null || container.childPanels.size() < 2) {
                    return handles;
                }

                int index = container.childPanels.indexOf(childPanel);
                if (index < 0) {
                    return handles;
                }

                if (index > 0) {
                    handles.add(createSplitHandle(container, selectedTargetPanel, index - 1, orientation));
                }
                if (index < container.childPanels.size() - 1) {
                    handles.add(createSplitHandle(container, selectedTargetPanel, index, orientation));
                }

                return handles;
            }

            private SplitHandleHit createSplitHandle(FigurePanelItem container,
                    FigurePanelItem targetChildPanel,
                    int boundaryIndex,
                    SplitOrientation orientation) {
                FigurePanelItem leftOrTop = container.childPanels.get(boundaryIndex);
                double boundaryCenterMm;
                int centerX;
                int centerY;

                if (orientation == SplitOrientation.VERTICAL) {
                    boundaryCenterMm = leftOrTop.xMm + leftOrTop.widthMm + container.splitGapMm * 0.5;
                    centerX = mmToXPixel(boundaryCenterMm);
                    centerY = mmToYPixel(container.yMm + container.heightMm * 0.5);
                } else {
                    boundaryCenterMm = leftOrTop.yMm + leftOrTop.heightMm + container.splitGapMm * 0.5;
                    centerX = mmToXPixel(container.xMm + container.widthMm * 0.5);
                    centerY = mmToYPixel(boundaryCenterMm);
                }

                return new SplitHandleHit(container, targetChildPanel, boundaryIndex, orientation, centerX, centerY);
            }

            private void adjustContainerSplitBoundary(SplitHandleHit splitHandle, double targetAxisMm) {
                if (splitHandle == null || splitHandle.containerPanel == null) {
                    return;
                }

                FigurePanelItem container = splitHandle.containerPanel;
                int boundaryIndex = splitHandle.boundaryIndex;
                if (boundaryIndex < 0 || boundaryIndex >= container.childPanels.size() - 1) {
                    return;
                }

                FigurePanelItem beforePanel = container.childPanels.get(boundaryIndex);
                FigurePanelItem afterPanel = container.childPanels.get(boundaryIndex + 1);
                double gapMm = Math.max(0.0, container.splitGapMm);

                if (splitHandle.orientation == SplitOrientation.VERTICAL) {
                    double beforeOldWidth = beforePanel.widthMm;
                    double beforeOldHeight = beforePanel.heightMm;
                    double afterOldWidth = afterPanel.widthMm;
                    double afterOldHeight = afterPanel.heightMm;
                    double pairStartMm = beforePanel.xMm;
                    double pairEndMm = afterPanel.xMm + afterPanel.widthMm;
                    double minBoundaryMm = pairStartMm + MIN_PANEL_SIZE_MM + gapMm * 0.5;
                    double maxBoundaryMm = pairEndMm - MIN_PANEL_SIZE_MM - gapMm * 0.5;
                    double boundaryMm = Math.max(minBoundaryMm, Math.min(maxBoundaryMm, targetAxisMm));

                    beforePanel.xMm = pairStartMm;
                    beforePanel.widthMm = (boundaryMm - gapMm * 0.5) - pairStartMm;
                    beforePanel.yMm = container.yMm;
                    beforePanel.heightMm = container.heightMm;

                    afterPanel.xMm = boundaryMm + gapMm * 0.5;
                    afterPanel.widthMm = pairEndMm - afterPanel.xMm;
                    afterPanel.yMm = container.yMm;
                    afterPanel.heightMm = container.heightMm;
                    clearScaleBarAttachmentOnResize(beforePanel,
                        beforeOldWidth,
                        beforeOldHeight,
                        beforePanel.widthMm,
                        beforePanel.heightMm);
                    clearScaleBarAttachmentOnResize(afterPanel,
                        afterOldWidth,
                        afterOldHeight,
                        afterPanel.widthMm,
                        afterPanel.heightMm);
                } else {
                    double beforeOldWidth = beforePanel.widthMm;
                    double beforeOldHeight = beforePanel.heightMm;
                    double afterOldWidth = afterPanel.widthMm;
                    double afterOldHeight = afterPanel.heightMm;
                    double pairStartMm = beforePanel.yMm;
                    double pairEndMm = afterPanel.yMm + afterPanel.heightMm;
                    double minBoundaryMm = pairStartMm + MIN_PANEL_SIZE_MM + gapMm * 0.5;
                    double maxBoundaryMm = pairEndMm - MIN_PANEL_SIZE_MM - gapMm * 0.5;
                    double boundaryMm = Math.max(minBoundaryMm, Math.min(maxBoundaryMm, targetAxisMm));

                    beforePanel.yMm = pairStartMm;
                    beforePanel.heightMm = (boundaryMm - gapMm * 0.5) - pairStartMm;
                    beforePanel.xMm = container.xMm;
                    beforePanel.widthMm = container.widthMm;

                    afterPanel.yMm = boundaryMm + gapMm * 0.5;
                    afterPanel.heightMm = pairEndMm - afterPanel.yMm;
                    afterPanel.xMm = container.xMm;
                    afterPanel.widthMm = container.widthMm;
                    clearScaleBarAttachmentOnResize(beforePanel,
                        beforeOldWidth,
                        beforeOldHeight,
                        beforePanel.widthMm,
                        beforePanel.heightMm);
                    clearScaleBarAttachmentOnResize(afterPanel,
                        afterOldWidth,
                        afterOldHeight,
                        afterPanel.widthMm,
                        afterPanel.heightMm);
                }

                relayoutNestedChildrenRecursively(beforePanel);
                relayoutNestedChildrenRecursively(afterPanel);
            }

            private GuideHandleHit findGuideHandleHit(Point canvasPoint) {
                if (canvasPoint == null) {
                    return null;
                }

                JViewport viewport = getViewport();
                int viewX = viewport != null ? viewport.getViewPosition().x : 0;
                int viewY = viewport != null ? viewport.getViewPosition().y : 0;
                int half = GUIDE_HANDLE_SIZE_PX / 2;

                for (int i = verticalGuidesMm.size() - 1; i >= 0; i--) {
                    int x = mmToXPixel(verticalGuidesMm.get(i));
                    int y = viewY + GUIDE_HANDLE_OFFSET_PX;
                    if (canvasPoint.x >= x - half && canvasPoint.x <= x + half
                            && canvasPoint.y >= y - half && canvasPoint.y <= y + half) {
                        return new GuideHandleHit(1, i);
                    }
                }

                for (int i = horizontalGuidesMm.size() - 1; i >= 0; i--) {
                    int x = viewX + GUIDE_HANDLE_OFFSET_PX;
                    int y = mmToYPixel(horizontalGuidesMm.get(i));
                    if (canvasPoint.x >= x - half && canvasPoint.x <= x + half
                            && canvasPoint.y >= y - half && canvasPoint.y <= y + half) {
                        return new GuideHandleHit(-1, i);
                    }
                }

                return null;
            }

            private boolean isOnHandle(Point p, int hx, int hy) {
                int half = HANDLE_SIZE_PX;
                return p.x >= hx - half && p.x <= hx + half && p.y >= hy - half && p.y <= hy + half;
            }

            private void initializeResizeAnchor(FigurePanelItem panel, HandleType handleType) {
                resizeAspectRatio = panel.widthMm / panel.heightMm;
                double x1 = panel.xMm;
                double y1 = panel.yMm;
                double x2 = panel.xMm + panel.widthMm;
                double y2 = panel.yMm + panel.heightMm;

                switch (handleType) {
                case TOP_LEFT:
                    resizeAnchorXmm = x2;
                    resizeAnchorYmm = y2;
                    break;
                case TOP_RIGHT:
                    resizeAnchorXmm = x1;
                    resizeAnchorYmm = y2;
                    break;
                case BOTTOM_LEFT:
                    resizeAnchorXmm = x2;
                    resizeAnchorYmm = y1;
                    break;
                case BOTTOM_RIGHT:
                    resizeAnchorXmm = x1;
                    resizeAnchorYmm = y1;
                    break;
                default:
                    resizeAnchorXmm = x1;
                    resizeAnchorYmm = y1;
                    break;
                }
            }

            private void resizePanelFromCorner(FigurePanelItem panel, double xMm, double yMm, boolean constrainSquare) {
                if (constrainSquare || Boolean.parseBoolean(panel.customProperties.get(ASPECT_RATIO_LOCK_PROPERTY))) {
                    double aspectRatio = constrainSquare ? 1.0 : resizeAspectRatio;
                    double dx = xMm - resizeAnchorXmm;
                    double dy = yMm - resizeAnchorYmm;
                    // The farther-moving axis drives the size; the opposite corner stays fixed.
                    double height = Math.max(Math.abs(dy), Math.abs(dx) / aspectRatio);
                    height = Math.max(height, Math.max(MIN_PANEL_SIZE_MM, MIN_PANEL_SIZE_MM / aspectRatio));
                    xMm = resizeAnchorXmm + Math.copySign(height * aspectRatio, dx);
                    yMm = resizeAnchorYmm + Math.copySign(height, dy);
                }
                updateRectFromTwoPoints(panel, resizeAnchorXmm, resizeAnchorYmm, xMm, yMm);
            }

            private void updateDrawRectangle(MouseEvent e) {
                double xMm = xPixelToMm(e.getX());
                double yMm = yPixelToMm(e.getY());
                if (e.isShiftDown()) {
                    double dx = xMm - drawStartXmm;
                    double dy = yMm - drawStartYmm;
                    // Keep the starting corner fixed in every drag direction.
                    double side = Math.max(MIN_PANEL_SIZE_MM, Math.max(Math.abs(dx), Math.abs(dy)));
                    xMm = drawStartXmm + Math.copySign(side, dx);
                    yMm = drawStartYmm + Math.copySign(side, dy);
                }
                updateRectFromTwoPoints(activeFigurePanel, drawStartXmm, drawStartYmm, xMm, yMm);
            }

            private void updateRectFromTwoPoints(FigurePanelItem panel, double x1, double y1, double x2, double y2) {
                double oldLeft = panel.xMm;
                double oldTop = panel.yMm;
                double oldWidth = panel.widthMm;
                double oldHeight = panel.heightMm;
                double oldRight = oldLeft + oldWidth;
                double oldBottom = oldTop + oldHeight;

                double left = Math.min(x1, x2);
                double top = Math.min(y1, y2);
                double width = Math.max(MIN_PANEL_SIZE_MM, Math.abs(x2 - x1));
                double height = Math.max(MIN_PANEL_SIZE_MM, Math.abs(y2 - y1));
                double right = left + width;
                double bottom = top + height;

                panel.xMm = left;
                panel.yMm = top;
                panel.widthMm = width;
                panel.heightMm = height;

                preserveLabelOffsetOnResize(panel,
                        oldLeft,
                        oldTop,
                        oldRight,
                        oldBottom,
                        left,
                        top,
                        right,
                        bottom,
                        oldWidth,
                        oldHeight,
                        width,
                        height);
                    clearScaleBarAttachmentOnResize(panel, oldWidth, oldHeight, width, height);
            }

            private void preserveLabelOffsetOnResize(FigurePanelItem panel,
                    double oldLeftMm,
                    double oldTopMm,
                    double oldRightMm,
                    double oldBottomMm,
                    double newLeftMm,
                    double newTopMm,
                    double newRightMm,
                    double newBottomMm,
                    double oldWidthMm,
                    double oldHeightMm,
                    double newWidthMm,
                    double newHeightMm) {
                if (panel == null || panel.labelText == null || panel.labelText.trim().isEmpty()) {
                    return;
                }

                double[] labelSize = measureLabelSizeMm(panel);
                double labelWidthMm = Math.max(0.0, labelSize[0]);
                double labelHeightMm = Math.max(0.0, labelSize[1]);

                double oldMaxX = Math.max(0.0, oldWidthMm - labelWidthMm);
                double oldMaxY = Math.max(0.0, oldHeightMm - labelHeightMm);
                double oldOffsetX = Math.max(0.0, Math.min(oldMaxX, panel.labelOffsetXmm));
                double oldOffsetY = Math.max(0.0, Math.min(oldMaxY, panel.labelOffsetYmm));

                double rightDistanceMm = Math.max(0.0, oldWidthMm - (oldOffsetX + labelWidthMm));
                double bottomDistanceMm = Math.max(0.0, oldHeightMm - (oldOffsetY + labelHeightMm));

                boolean anchorRight = rightDistanceMm < oldOffsetX;
                boolean anchorBottom = bottomDistanceMm < oldOffsetY;

                double epsilon = 1e-9;
                boolean leftChanged = Math.abs(newLeftMm - oldLeftMm) > epsilon;
                boolean topChanged = Math.abs(newTopMm - oldTopMm) > epsilon;
                boolean rightChanged = Math.abs(newRightMm - oldRightMm) > epsilon;
                boolean bottomChanged = Math.abs(newBottomMm - oldBottomMm) > epsilon;

                double newMaxX = Math.max(0.0, newWidthMm - labelWidthMm);
                double newMaxY = Math.max(0.0, newHeightMm - labelHeightMm);

                double newOffsetX = oldOffsetX;
                if (anchorRight && rightChanged) {
                    newOffsetX = newWidthMm - labelWidthMm - rightDistanceMm;
                } else if (!anchorRight && leftChanged) {
                    newOffsetX = oldOffsetX;
                }

                double newOffsetY = oldOffsetY;
                if (anchorBottom && bottomChanged) {
                    newOffsetY = newHeightMm - labelHeightMm - bottomDistanceMm;
                } else if (!anchorBottom && topChanged) {
                    newOffsetY = oldOffsetY;
                }

                panel.labelOffsetXmm = Math.max(0.0, Math.min(newMaxX, newOffsetX));
                panel.labelOffsetYmm = Math.max(0.0, Math.min(newMaxY, newOffsetY));
            }

            private boolean splitSelectedFigurePanel(int count, SplitOrientation orientation) {
                if (selectedFigurePanel == null || count < 2 || orientation == null) {
                    return false;
                }

                FigurePanelItem container = selectedFigurePanel;
                double axisLengthMm = orientation == SplitOrientation.VERTICAL ? container.widthMm : container.heightMm;
                double requiredMinimumMm = count * MIN_PANEL_SIZE_MM + (count - 1) * CHILD_SPLIT_GAP_MM;
                if (axisLengthMm < requiredMinimumMm) {
                    return false;
                }

                removeAllChildrenFromContainer(container);
                container.splitOrientation = orientation;
                container.splitGapMm = CHILD_SPLIT_GAP_MM;
                container.imageContent = null;
                clearPanelLabel(container);

                int containerIndex = figurePanels.indexOf(container);
                if (containerIndex < 0) {
                    return false;
                }

                for (int i = 0; i < count; i++) {
                    FigurePanelItem child = new FigurePanelItem(container.xMm, container.yMm,
                            MIN_PANEL_SIZE_MM, MIN_PANEL_SIZE_MM, allocatePanelInternalImageId());
                    child.typeName = container.typeName;
                    child.dataSource = container.dataSource;
                    child.imageData = container.imageData == null ? new DataSource() : container.imageData.clone();
                    child.customProperties = new LinkedHashMap<>(container.customProperties);
                    child.labelText = container.labelText;
                    child.labelOffsetXmm = container.labelOffsetXmm;
                    child.labelOffsetYmm = container.labelOffsetYmm;
                    child.labelFontName = container.labelFontName;
                    child.labelFontStyle = container.labelFontStyle;
                    child.labelFontSize = container.labelFontSize;
                    child.labelColorHex = container.labelColorHex;
                    child.parentContainer = container;
                    container.childPanels.add(child);
                    figurePanels.add(containerIndex + 1 + i, child);
                }

                relayoutContainerChildrenEqual(container);
                setSelectedFigurePanel(container.childPanels.isEmpty() ? container : container.childPanels.get(0));
                notifySelectionChanged();
                repaint();
                return true;
            }

            private void removeAllChildrenFromContainer(FigurePanelItem container) {
                if (container == null) {
                    return;
                }

                if (container.childPanels.isEmpty()) {
                    container.splitOrientation = null;
                    return;
                }

                List<FigurePanelItem> children = new ArrayList<>(container.childPanels);
                for (FigurePanelItem child : children) {
                    removePanelRecursively(child);
                }
                container.childPanels.clear();
                container.splitOrientation = null;
            }

            private void removePanelRecursively(FigurePanelItem panel) {
                if (panel == null) {
                    return;
                }

                List<FigurePanelItem> children = new ArrayList<>(panel.childPanels);
                for (FigurePanelItem child : children) {
                    removePanelRecursively(child);
                }
                panel.childPanels.clear();

                if (panel.parentContainer != null) {
                    panel.parentContainer.childPanels.remove(panel);
                    panel.parentContainer = null;
                }

                figurePanels.remove(panel);
                selectedFigurePanels.remove(panel);
                if (selectedFigurePanel == panel) {
                    selectedFigurePanel = null;
                    for (FigurePanelItem remaining : selectedFigurePanels) {
                        selectedFigurePanel = remaining;
                    }
                }
            }

            private void relayoutContainerChildrenEqual(FigurePanelItem container) {
                if (container == null || container.childPanels.isEmpty() || container.splitOrientation == null) {
                    return;
                }

                int count = container.childPanels.size();
                double gapMm = Math.max(0.0, container.splitGapMm);
                double axisLengthMm = container.splitOrientation == SplitOrientation.VERTICAL
                        ? container.widthMm
                        : container.heightMm;
                double usableMm = axisLengthMm - (count - 1) * gapMm;

                if (usableMm < count * MIN_PANEL_SIZE_MM) {
                    return;
                }

                double eachMm = usableMm / count;
                double cursorMm = container.splitOrientation == SplitOrientation.VERTICAL ? container.xMm : container.yMm;
                for (FigurePanelItem child : container.childPanels) {
                    double oldWidth = child.widthMm;
                    double oldHeight = child.heightMm;
                    if (container.splitOrientation == SplitOrientation.VERTICAL) {
                        child.xMm = cursorMm;
                        child.yMm = container.yMm;
                        child.widthMm = eachMm;
                        child.heightMm = container.heightMm;
                    } else {
                        child.xMm = container.xMm;
                        child.yMm = cursorMm;
                        child.widthMm = container.widthMm;
                        child.heightMm = eachMm;
                    }
                    clearScaleBarAttachmentOnResize(child, oldWidth, oldHeight, child.widthMm, child.heightMm);
                    cursorMm += eachMm + gapMm;
                }
            }

            private void relayoutContainerChildrenPreserveDistribution(FigurePanelItem container) {
                if (container == null || container.childPanels.isEmpty() || container.splitOrientation == null) {
                    return;
                }

                int count = container.childPanels.size();
                double gapMm = Math.max(0.0, container.splitGapMm);
                double axisLengthMm = container.splitOrientation == SplitOrientation.VERTICAL
                        ? container.widthMm
                        : container.heightMm;
                double usableMm = axisLengthMm - (count - 1) * gapMm;

                if (usableMm < count * MIN_PANEL_SIZE_MM) {
                    relayoutContainerChildrenEqual(container);
                    return;
                }

                double[] currentSizes = new double[count];
                double sumSizes = 0.0;
                for (int i = 0; i < count; i++) {
                    FigurePanelItem child = container.childPanels.get(i);
                    currentSizes[i] = container.splitOrientation == SplitOrientation.VERTICAL
                            ? Math.max(MIN_PANEL_SIZE_MM, child.widthMm)
                            : Math.max(MIN_PANEL_SIZE_MM, child.heightMm);
                    sumSizes += currentSizes[i];
                }

                if (sumSizes <= 0.0) {
                    relayoutContainerChildrenEqual(container);
                    return;
                }

                double minTotalMm = count * MIN_PANEL_SIZE_MM;
                double remainderMm = usableMm - minTotalMm;
                double[] weights = new double[count];
                double totalWeight = 0.0;
                for (int i = 0; i < count; i++) {
                    weights[i] = Math.max(0.0, currentSizes[i] - MIN_PANEL_SIZE_MM);
                    totalWeight += weights[i];
                }

                double cursorMm = container.splitOrientation == SplitOrientation.VERTICAL ? container.xMm : container.yMm;
                for (int i = 0; i < count; i++) {
                    FigurePanelItem child = container.childPanels.get(i);
                    double oldWidth = child.widthMm;
                    double oldHeight = child.heightMm;
                    double extraMm;
                    if (remainderMm <= 0.0) {
                        extraMm = 0.0;
                    } else if (totalWeight <= 0.0) {
                        extraMm = remainderMm / count;
                    } else {
                        extraMm = remainderMm * (weights[i] / totalWeight);
                    }

                    double childSizeMm = MIN_PANEL_SIZE_MM + extraMm;
                    if (container.splitOrientation == SplitOrientation.VERTICAL) {
                        child.xMm = cursorMm;
                        child.yMm = container.yMm;
                        child.widthMm = childSizeMm;
                        child.heightMm = container.heightMm;
                    } else {
                        child.xMm = container.xMm;
                        child.yMm = cursorMm;
                        child.widthMm = container.widthMm;
                        child.heightMm = childSizeMm;
                    }
                    clearScaleBarAttachmentOnResize(child, oldWidth, oldHeight, child.widthMm, child.heightMm);
                    cursorMm += childSizeMm + gapMm;
                }
            }

            private void rebalanceContainerSiblingsAroundChild(FigurePanelItem child) {
                if (child == null || child.parentContainer == null) {
                    return;
                }

                FigurePanelItem container = child.parentContainer;
                SplitOrientation orientation = container.splitOrientation;
                if (orientation == null || container.childPanels.isEmpty()) {
                    return;
                }

                int count = container.childPanels.size();
                int childIndex = container.childPanels.indexOf(child);
                if (childIndex < 0) {
                    return;
                }

                double gapMm = Math.max(0.0, container.splitGapMm);
                double axisLengthMm = orientation == SplitOrientation.VERTICAL ? container.widthMm : container.heightMm;
                double usableMm = axisLengthMm - (count - 1) * gapMm;
                if (usableMm < count * MIN_PANEL_SIZE_MM) {
                    relayoutContainerChildrenEqual(container);
                    return;
                }

                int beforeCount = childIndex;
                int afterCount = count - childIndex - 1;

                double beforeMinMm = beforeCount * MIN_PANEL_SIZE_MM;
                double afterMinMm = afterCount * MIN_PANEL_SIZE_MM;
                double childMaxMm = usableMm - beforeMinMm - afterMinMm;

                double requestedChildSizeMm = orientation == SplitOrientation.VERTICAL ? child.widthMm : child.heightMm;
                double childSizeMm = Math.max(MIN_PANEL_SIZE_MM, Math.min(childMaxMm, requestedChildSizeMm));

                double parentStartMm = orientation == SplitOrientation.VERTICAL ? container.xMm : container.yMm;
                double requestedBeforeMm = (orientation == SplitOrientation.VERTICAL ? child.xMm : child.yMm) - parentStartMm;
                double remainingForSiblingsMm = usableMm - childSizeMm;
                double beforeMaxMm = remainingForSiblingsMm - afterMinMm;
                double beforeMm = Math.max(beforeMinMm, Math.min(beforeMaxMm, requestedBeforeMm));
                double afterMm = remainingForSiblingsMm - beforeMm;

                double beforeEachMm = beforeCount > 0 ? beforeMm / beforeCount : 0.0;
                double afterEachMm = afterCount > 0 ? afterMm / afterCount : 0.0;
                double cursorMm = parentStartMm;

                for (int i = 0; i < count; i++) {
                    FigurePanelItem panel = container.childPanels.get(i);
                    double oldWidth = panel.widthMm;
                    double oldHeight = panel.heightMm;
                    double panelSizeMm;
                    if (i < childIndex) {
                        panelSizeMm = beforeEachMm;
                    } else if (i == childIndex) {
                        panelSizeMm = childSizeMm;
                    } else {
                        panelSizeMm = afterEachMm;
                    }

                    if (orientation == SplitOrientation.VERTICAL) {
                        panel.xMm = cursorMm;
                        panel.yMm = container.yMm;
                        panel.widthMm = panelSizeMm;
                        panel.heightMm = container.heightMm;
                    } else {
                        panel.xMm = container.xMm;
                        panel.yMm = cursorMm;
                        panel.widthMm = container.widthMm;
                        panel.heightMm = panelSizeMm;
                    }
                    clearScaleBarAttachmentOnResize(panel, oldWidth, oldHeight, panel.widthMm, panel.heightMm);
                    cursorMm += panelSizeMm + gapMm;
                }
            }

            private void relayoutContainerDescendants(FigurePanelItem panel) {
                if (panel == null) {
                    return;
                }

                if (!panel.childPanels.isEmpty()) {
                    relayoutNestedChildrenRecursively(panel);
                }

                if (panel.parentContainer != null) {
                    rebalanceContainerSiblingsAroundChild(panel);
                }
            }

            private void relayoutNestedChildrenRecursively(FigurePanelItem panel) {
                if (panel == null || panel.childPanels.isEmpty()) {
                    return;
                }

                relayoutContainerChildrenPreserveDistribution(panel);
                for (FigurePanelItem child : panel.childPanels) {
                    relayoutNestedChildrenRecursively(child);
                }
            }

            private void collapseContainerIfTooFewChildren(FigurePanelItem container) {
                if (container == null || container.childPanels.size() >= 2) {
                    return;
                }

                List<FigurePanelItem> remainingChildren = new ArrayList<>(container.childPanels);
                for (FigurePanelItem child : remainingChildren) {
                    removePanelRecursively(child);
                }
                container.childPanels.clear();
                container.splitOrientation = null;
            }

            private boolean removeSelectedFigurePanelByMerge() {
                if (selectedFigurePanel == null || selectedFigurePanel.parentContainer == null) {
                    return false;
                }

                FigurePanelItem selectedChild = selectedFigurePanel;
                FigurePanelItem container = selectedChild.parentContainer;
                int selectedIndex = container.childPanels.indexOf(selectedChild);
                if (selectedIndex < 0) {
                    return false;
                }

                if (container.childPanels.size() == 1) {
                    container.childPanels.clear();
                    container.splitOrientation = null;
                    container.imageContent = selectedChild.imageContent;
                    container.typeName = selectedChild.typeName;
                    container.dataSource = selectedChild.dataSource;
                    container.sourceRectCoords = selectedChild.sourceRectCoords;
                    container.sourceRectPanelWidthMm = selectedChild.sourceRectPanelWidthMm;
                    container.sourceRectPanelHeightMm = selectedChild.sourceRectPanelHeightMm;
                    container.imageData = selectedChild.imageData == null ? new DataSource() : selectedChild.imageData.clone();
                    container.customProperties = new LinkedHashMap<>(selectedChild.customProperties);
                    container.labelText = selectedChild.labelText;
                    container.labelOffsetXmm = selectedChild.labelOffsetXmm;
                    container.labelOffsetYmm = selectedChild.labelOffsetYmm;
                    container.labelFontName = selectedChild.labelFontName;
                    container.labelFontStyle = selectedChild.labelFontStyle;
                    container.labelFontSize = selectedChild.labelFontSize;
                    container.labelColorHex = selectedChild.labelColorHex;
                    figurePanels.remove(selectedChild);
                    selectedChild.parentContainer = null;
                    setSelectedFigurePanel(container);
                    notifySelectionChanged();
                    repaint();
                    return true;
                }

                FigurePanelItem mergeTarget = chooseClosestSibling(container, selectedIndex);
                if (mergeTarget == null) {
                    return false;
                }

                double gapMm = Math.max(0.0, container.splitGapMm);
                boolean mergeWithPrevious = container.childPanels.indexOf(mergeTarget) == selectedIndex - 1;
                boolean vertical = container.splitOrientation == SplitOrientation.VERTICAL;

                if (mergeWithPrevious) {
                    if (vertical) {
                        mergeTarget.widthMm += selectedChild.widthMm + gapMm;
                    } else {
                        mergeTarget.heightMm += selectedChild.heightMm + gapMm;
                    }
                } else {
                    if (vertical) {
                        mergeTarget.xMm -= selectedChild.widthMm + gapMm;
                        mergeTarget.widthMm += selectedChild.widthMm + gapMm;
                    } else {
                        mergeTarget.yMm -= selectedChild.heightMm + gapMm;
                        mergeTarget.heightMm += selectedChild.heightMm + gapMm;
                    }
                }

                container.childPanels.remove(selectedChild);
                selectedChild.parentContainer = null;
                figurePanels.remove(selectedChild);

                relayoutNestedChildrenRecursively(mergeTarget);
                setSelectedFigurePanel(mergeTarget);
                notifySelectionChanged();
                repaint();
                return true;
            }

            private FigurePanelItem chooseClosestSibling(FigurePanelItem container, int childIndex) {
                if (container == null || childIndex < 0 || childIndex >= container.childPanels.size()) {
                    return null;
                }

                FigurePanelItem selectedChild = container.childPanels.get(childIndex);
                FigurePanelItem previousSibling = childIndex > 0 ? container.childPanels.get(childIndex - 1) : null;
                FigurePanelItem nextSibling = childIndex < container.childPanels.size() - 1
                        ? container.childPanels.get(childIndex + 1)
                        : null;

                if (previousSibling == null) {
                    return nextSibling;
                }
                if (nextSibling == null) {
                    return previousSibling;
                }

                double selectedCenter = container.splitOrientation == SplitOrientation.VERTICAL
                        ? selectedChild.xMm + selectedChild.widthMm * 0.5
                        : selectedChild.yMm + selectedChild.heightMm * 0.5;
                double previousCenter = container.splitOrientation == SplitOrientation.VERTICAL
                        ? previousSibling.xMm + previousSibling.widthMm * 0.5
                        : previousSibling.yMm + previousSibling.heightMm * 0.5;
                double nextCenter = container.splitOrientation == SplitOrientation.VERTICAL
                        ? nextSibling.xMm + nextSibling.widthMm * 0.5
                        : nextSibling.yMm + nextSibling.heightMm * 0.5;

                double previousDistance = Math.abs(selectedCenter - previousCenter);
                double nextDistance = Math.abs(nextCenter - selectedCenter);
                return previousDistance <= nextDistance ? previousSibling : nextSibling;
            }

            private void setSelectedFigurePanelType(String typeName) {
                if (selectedFigurePanel == null) {
                    return;
                }
                boolean typeChanged = selectedFigurePanel.typeName == null
                        ? typeName != null
                        : !selectedFigurePanel.typeName.equals(typeName);
                if (typeChanged
                        && !canChangeSelectedFigurePanelType()) {
                    notifySelectionChanged();
                    return;
                }
                int previousLinkGroupId = selectedFigurePanel.linkGroupId;
                selectedFigurePanel.typeName = typeName;
                if (typeChanged && TextContentProvider.TYPE_NAME.equals(typeName)) {
                    selectedFigurePanel.customProperties.putAll(TextContentProvider.captureFont());
                }
                if (!isLinkedImagePanel(selectedFigurePanel) && previousLinkGroupId > 0) {
                    selectedFigurePanel.linkGroupId = 0;
                    dissolveSingletonLinkGroups(Collections.singleton(previousLinkGroupId));
                }
                if (isPage(selectedFigurePanel)) {
                    selectedFigurePanel.customProperties.putIfAbsent(PageContentProvider.FORMAT_KEY, "custom");
                    selectedFigurePanel.imageContent = null;
                    selectedFigurePanel.svgFragment = null;
                    selectedFigurePanel.renderedImageWidthPx = -1;
                    selectedFigurePanel.renderedImageHeightPx = -1;
                    selectedFigurePanel.labelText = null;
                }
                notifySelectionChanged();
                repaint();
            }

            private boolean canChangeSelectedFigurePanelType() {
                FigurePanelItem panel = selectedFigurePanel;
                if (panel == null) {
                    return true;
                }
                if (panel.dataSource != null && !panel.dataSource.trim().isEmpty()) {
                    return false;
                }
                if (panel.sourceRectCoords != null && !panel.sourceRectCoords.trim().isEmpty()) {
                    return false;
                }
                if (panel.imageContent != null || hasSvgFragment(panel)) {
                    return false;
                }
                if (panel.imageData != null) {
                    String filePath = panel.imageData.getFilePath();
                    String externalSource = panel.imageData.getExternalSource();
                    if ((filePath != null && !filePath.trim().isEmpty())
                            || (externalSource != null && !externalSource.trim().isEmpty())) {
                        return false;
                    }
                }
                return true;
            }

            private void applySelectedPageFormat(String format) {
                if (!isPage(selectedFigurePanel)) {
                    return;
                }
                double[] sizeMm = getPageFormatSizeMm(format);
                if (sizeMm == null) {
                    repaint();
                    return;
                }
                selectedFigurePanel.widthMm = sizeMm[0];
                selectedFigurePanel.heightMm = sizeMm[1];
                selectedFigurePanel.imageContent = null;
                selectedFigurePanel.renderedImageWidthPx = -1;
                selectedFigurePanel.renderedImageHeightPx = -1;
                notifySelectionChanged();
                repaint();
            }

            private double[] getPageFormatSizeMm(String format) {
                if (format == null) {
                    return null;
                }
                switch (format.trim().toUpperCase(Locale.ROOT)) {
                    case "A5": return new double[] { 148.0, 210.0 };
                    case "A5R": return new double[] { 210.0, 148.0 };
                    case "A4": return new double[] { 210.0, 297.0 };
                    case "A4R": return new double[] { 297.0, 210.0 };
                    case "A3": return new double[] { 297.0, 420.0 };
                    case "A3R": return new double[] { 420.0, 297.0 };
                    case "LETTER": return new double[] { 215.9, 279.4 };
                    case "LETTERR": return new double[] { 279.4, 215.9 };
                    case "LEGAL": return new double[] { 215.9, 355.6 };
                    case "LEGALR": return new double[] { 355.6, 215.9 };
                    default: return null;
                }
            }

            private FigurePanelSnapshot getSelectedFigurePanelSnapshot() {
                if (selectedGuideOrientation > 0
                        && selectedGuideIndex >= 0
                        && selectedGuideIndex < verticalGuidesMm.size()) {
                    return new FigurePanelSnapshot(1, verticalGuidesMm.get(selectedGuideIndex));
                }
                if (selectedGuideOrientation < 0
                        && selectedGuideIndex >= 0
                        && selectedGuideIndex < horizontalGuidesMm.size()) {
                    return new FigurePanelSnapshot(-1, horizontalGuidesMm.get(selectedGuideIndex));
                }
                if (selectedFigurePanel == null) {
                    return null;
                }
                return new FigurePanelSnapshot(
                        selectedFigurePanel.xMm,
                        selectedFigurePanel.yMm,
                        selectedFigurePanel.widthMm,
                        selectedFigurePanel.heightMm,
                        selectedFigurePanel.typeName,
                        selectedFigurePanel.internalImageId,
                        selectedFigurePanel.imageData != null
                            ? selectedFigurePanel.imageData.getFilePath()
                            : selectedFigurePanel.dataSource,
                        selectedFigurePanel.labelText,
                        new LinkedHashMap<>(selectedFigurePanel.customProperties));
            }

            private String buildSelectedPanelMetadataText() {
                FigurePanelItem panel = selectedFigurePanel;
                if (panel == null) {
                    return "No panel selected.\n";
                }

                StringBuilder out = new StringBuilder();
                out.append("PANEL\n");
                appendMetadata(out, "id", panel.internalImageId);
                appendMetadata(out, "type", panel.typeName);
                appendMetadata(out, "xMm", panel.xMm);
                appendMetadata(out, "yMm", panel.yMm);
                appendMetadata(out, "widthMm", panel.widthMm);
                appendMetadata(out, "heightMm", panel.heightMm);
                appendMetadata(out, "linkGroup", panel.linkGroupId > 0 ? panel.linkGroupId : null);
                appendMetadata(out, "parentPanelId",
                        panel.parentContainer == null ? null : panel.parentContainer.internalImageId);
                List<Integer> childIds = new ArrayList<>();
                for (FigurePanelItem child : panel.childPanels) {
                    if (child != null) {
                        childIds.add(child.internalImageId);
                    }
                }
                appendMetadata(out, "childPanelIds", childIds);
                appendMetadata(out, "splitOrientation", panel.splitOrientation);
                appendMetadata(out, "splitGapMm", panel.splitGapMm);
                appendMetadata(out, "renderedImageWidthPx", panel.renderedImageWidthPx);
                appendMetadata(out, "renderedImageHeightPx", panel.renderedImageHeightPx);
                appendMetadata(out, "bufferedImageWidthPx",
                        panel.imageContent == null ? null : panel.imageContent.getWidth());
                appendMetadata(out, "bufferedImageHeightPx",
                        panel.imageContent == null ? null : panel.imageContent.getHeight());
                appendMetadata(out, "svgFragmentLength",
                        panel.svgFragment == null ? 0 : panel.svgFragment.length());

                out.append("\nLABEL\n");
                appendMetadata(out, "text", panel.labelText);
                appendMetadata(out, "offsetXmm", panel.labelOffsetXmm);
                appendMetadata(out, "offsetYmm", panel.labelOffsetYmm);
                appendMetadata(out, "fontName", panel.labelFontName);
                appendMetadata(out, "fontStyle", panel.labelFontStyle);
                appendMetadata(out, "fontSize", panel.labelFontSize);
                appendMetadata(out, "color", panel.labelColorHex);

                out.append("\nSOURCE SELECTION\n");
                appendMetadata(out, "dataSource", panel.dataSource);
                appendMetadata(out, "sourceRectCoords", panel.sourceRectCoords);
                appendMetadata(out, "sourceRectPanelWidthMm", panel.sourceRectPanelWidthMm);
                appendMetadata(out, "sourceRectPanelHeightMm", panel.sourceRectPanelHeightMm);

                out.append("\nCUSTOM PROPERTIES\n");
                if (panel.customProperties == null || panel.customProperties.isEmpty()) {
                    out.append("(none)\n");
                } else {
                    for (Map.Entry<String, String> entry : panel.customProperties.entrySet()) {
                        appendMetadata(out, entry.getKey(), entry.getValue());
                    }
                }

                DataSource source = panel.imageData;
                out.append("\nIMAGE DATASOURCE\n");
                if (source == null) {
                    out.append("(none)\n");
                    return out.toString();
                }
                appendMetadata(out, "filePath", source.getFilePath());
                appendMetadata(out, "fileDirectory", source.getFileDirectory());
                appendMetadata(out, "fileName", source.getFileName());
                appendMetadata(out, "externalSource", source.getExternalSource());
                appendMetadata(out, "dimensions [width, height, channels, slices, frames]",
                        Arrays.toString(source.getDimensions()));
                appendMetadata(out, "selectedSerie", source.getSelectedSerie());
                appendMetadata(out, "channel", source.getChannel());
                appendMetadata(out, "slice", source.getSlice());
                appendMetadata(out, "frame", source.getFrame());
                appendMetadata(out, "activeChannels", Arrays.toString(source.getActiveChannels()));
                appendMetadata(out, "actChs", source.getActChs());
                appendMetadata(out, "compositeDisplayMode", source.getCompositeDisplayMode());
                appendMetadata(out, "channelLuts", Arrays.toString(source.getChannelLuts()));
                appendMetadata(out, "channelDisplayMins", Arrays.toString(source.getChannelDisplayMins()));
                appendMetadata(out, "channelDisplayMaxs", Arrays.toString(source.getChannelDisplayMaxs()));
                appendMetadata(out, "sourceX", Arrays.toString(source.getSourceX()));
                appendMetadata(out, "sourceY", Arrays.toString(source.getSourceY()));
                appendMetadata(out, "pixelWidth", source.getPixelWidth());
                appendMetadata(out, "unit", source.getUnit());
                appendMetadata(out, "displayRange", Arrays.toString(source.getDisplayRange()));
                appendMetadata(out, "angle", source.getAngle());
                appendMetadata(out, "scaleFactor", source.getScaleFactor());
                appendMetadata(out, "label", source.getLabel());
                appendMetadata(out, "scalebarInfo", source.getScalebarInfo());
                appendMetadata(out, "fov", source.getFov());
                appendMetadata(out, "notes", source.getNotes());
                appendMetadata(out, "macro", source.getMacro());
                return out.toString();
            }

            private void appendMetadata(StringBuilder out, String key, Object value) {
                out.append(key).append(": ").append(value == null ? "" : value).append('\n');
            }

            private void setSelectedFigurePanelCustomProperty(String key, String value) {
                if (selectedFigurePanel == null || key == null || key.trim().isEmpty()) {
                    return;
                }
                storeFigurePanelCustomProperty(selectedFigurePanel, key, value, true);
                notifySelectionChanged();
                repaint();
            }

            private boolean configureSelectedPanelImage(String filepath) {
                if (selectedFigurePanel == null || !selectedFigurePanel.childPanels.isEmpty()
                        || filepath == null || filepath.trim().isEmpty()) {
                    return false;
                }
                String path = filepath.trim();
                selectedFigurePanel.typeName = FIGUREJ_PANEL_TYPE;
                selectedFigurePanel.dataSource = path;
                selectedFigurePanel.customProperties.put(SOURCE_FILE_PROPERTY_KEY, path);
                selectedFigurePanel.imageData = new DataSource();
                assignDataSourcePath(selectedFigurePanel.imageData, path);
                selectedFigurePanel.sourceRectCoords = null;
                selectedFigurePanel.sourceRectPanelWidthMm = Double.NaN;
                selectedFigurePanel.sourceRectPanelHeightMm = Double.NaN;
                selectedFigurePanel.imageContent = null;
                selectedFigurePanel.svgFragment = null;
                selectedFigurePanel.renderedImageWidthPx = -1;
                selectedFigurePanel.renderedImageHeightPx = -1;
                notifySelectionChanged();
                repaint();
                return true;
            }

            private void setSelectedFigurePanelLabelText(String labelText, boolean forceRepaint) {
                if (selectedFigurePanel == null) {
                    return;
                }

                if (!selectedFigurePanel.childPanels.isEmpty()) {
                    clearPanelLabel(selectedFigurePanel);
                    notifySelectionChanged();
                    if (forceRepaint) {
                        repaint();
                    }
                    return;
                }

                String normalized = labelText == null ? "" : labelText;
                if (normalized.trim().isEmpty()) {
                    normalized = null;
                }

                boolean styleUpdated = false;
                if (normalized != null && forceRepaint) {
                    styleUpdated = captureCurrentTextToolStyleForSelectedLabel();
                }

                if ((selectedFigurePanel.labelText == null && normalized == null)
                        || (selectedFigurePanel.labelText != null && selectedFigurePanel.labelText.equals(normalized))) {
                    if (styleUpdated) {
                        notifySelectionChanged();
                    }
                    if (forceRepaint) {
                        repaint();
                    }
                    return;
                }

                selectedFigurePanel.labelText = normalized;
                if (normalized == null) {
                    clearPanelLabel(selectedFigurePanel);
                }
                notifySelectionChanged();
                if (forceRepaint) {
                    repaint();
                }
            }

            private void clearPanelLabel(FigurePanelItem panel) {
                if (panel == null) {
                    return;
                }
                panel.labelText = null;
                panel.labelOffsetXmm = 0.0;
                panel.labelOffsetYmm = 0.0;
                panel.labelFontName = null;
                panel.labelFontStyle = Font.PLAIN;
                panel.labelFontSize = 12;
                panel.labelColorHex = null;
            }

            private boolean setPanelLabelByItemId(int panelItemId, String label) {
                FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
                if (panel == null || !panel.childPanels.isEmpty()) {
                    return false;
                }
                String normalized = label == null ? "" : label.trim();
                if (normalized.isEmpty()) {
                    clearPanelLabel(panel);
                } else {
                    panel.labelText = normalized;
                    Font currentFont = resolveCurrentTextToolFont();
                    panel.labelFontName = currentFont.getName();
                    panel.labelFontStyle = currentFont.getStyle();
                    panel.labelFontSize = currentFont.getSize();
                    panel.labelColorHex = toHexColor(resolveCurrentTextToolColor());
                }
                if (selectedFigurePanel == panel) {
                    notifySelectionChanged();
                }
                repaint();
                return true;
            }

            private boolean captureCurrentTextToolStyleForSelectedLabel() {
                if (selectedFigurePanel == null) {
                    return false;
                }

                Font currentFont = resolveCurrentTextToolFont();
                Color currentColor = resolveCurrentTextToolColor();
                String currentColorHex = toHexColor(currentColor);

                boolean changed = false;
                if (!safeEquals(selectedFigurePanel.labelFontName, currentFont.getName())) {
                    selectedFigurePanel.labelFontName = currentFont.getName();
                    changed = true;
                }
                if (selectedFigurePanel.labelFontStyle != currentFont.getStyle()) {
                    selectedFigurePanel.labelFontStyle = currentFont.getStyle();
                    changed = true;
                }
                if (selectedFigurePanel.labelFontSize != currentFont.getSize()) {
                    selectedFigurePanel.labelFontSize = currentFont.getSize();
                    changed = true;
                }
                if (!safeEquals(selectedFigurePanel.labelColorHex, currentColorHex)) {
                    selectedFigurePanel.labelColorHex = currentColorHex;
                    changed = true;
                }
                return changed;
            }

            private String toHexColor(Color color) {
                if (color == null) {
                    return "#000000";
                }
                return String.format(Locale.US, "#%02X%02X%02X", color.getRed(), color.getGreen(), color.getBlue());
            }

            private boolean safeEquals(String a, String b) {
                return a == null ? b == null : a.equals(b);
            }

            private void setFigurePanelCustomPropertyByItemId(int itemId, String key, String value) {
                if (key == null || key.trim().isEmpty()) {
                    return;
                }

                FigurePanelItem target = null;
                for (FigurePanelItem panel : figurePanels) {
                    if (panel.internalImageId == itemId) {
                        target = panel;
                        break;
                    }
                }
                if (target == null) {
                    return;
                }

                storeFigurePanelCustomProperty(target, key, value, false);
                notifySelectionChanged();
                repaint();
            }

            private void storeFigurePanelCustomProperty(FigurePanelItem panel, String key, String value,
                    boolean trimValue) {
                if (TextContentProvider.TYPE_NAME.equals(panel.typeName) && TextContentProvider.TEXT.equals(key)) {
                    panel.customProperties.put(key, value == null ? "" : value);
                } else if (value == null || value.trim().isEmpty()) {
                    panel.customProperties.remove(key);
                } else {
                    panel.customProperties.put(key, trimValue ? value.trim() : value);
                }
            }

            private boolean selectFigurePanelByItemId(int itemId) {
                for (FigurePanelItem panel : figurePanels) {
                    if (panel.internalImageId == itemId) {
                        setSelectedFigurePanel(panel);
                        return true;
                    }
                }
                return false;
            }

            private void pruneSelectedFigurePanelCustomProperties(java.util.Set<String> allowedKeys) {
                if (selectedFigurePanel == null || selectedFigurePanel.customProperties == null) {
                    return;
                }
                boolean changed = selectedFigurePanel.customProperties.keySet().removeIf(key ->
                        key == null || ((allowedKeys == null || !allowedKeys.contains(key))
                                && !ASPECT_RATIO_LOCK_PROPERTY.equals(key)
                                && !key.startsWith("_scalebar_")
                                && !REGION_LIST.equals(key)
                                && !REGION_POINTS.equals(key)
                                && !REGION_COLOR.equals(key)
                                && !REGION_WIDTH.equals(key)));
                if (changed) {
                    notifySelectionChanged();
                }
            }

            private void clearSelectedFigurePanelCustomProperties() {
                if (selectedFigurePanel == null || selectedFigurePanel.customProperties == null) {
                    return;
                }

                boolean hadCustomProperties = !selectedFigurePanel.customProperties.isEmpty();
                String aspectRatioLock = selectedFigurePanel.customProperties.get(ASPECT_RATIO_LOCK_PROPERTY);
                selectedFigurePanel.customProperties.clear();
                if (aspectRatioLock != null) {
                    selectedFigurePanel.customProperties.put(ASPECT_RATIO_LOCK_PROPERTY, aspectRatioLock);
                }

                // Also clear per-item provider cache that can bypass empty custom props on next render.
                boolean hadProviderState = selectedFigurePanel.dataSource != null
                        || selectedFigurePanel.sourceRectCoords != null
                        || !Double.isNaN(selectedFigurePanel.sourceRectPanelWidthMm)
                        || !Double.isNaN(selectedFigurePanel.sourceRectPanelHeightMm)
                        || selectedFigurePanel.imageContent != null
                        || selectedFigurePanel.svgFragment != null;
                selectedFigurePanel.dataSource = null;
                selectedFigurePanel.sourceRectCoords = null;
                selectedFigurePanel.sourceRectPanelWidthMm = Double.NaN;
                selectedFigurePanel.sourceRectPanelHeightMm = Double.NaN;
                    selectedFigurePanel.imageData = new DataSource();
                selectedFigurePanel.imageContent = null;
                    selectedFigurePanel.svgFragment = null;
                selectedFigurePanel.renderedImageWidthPx = -1;
                selectedFigurePanel.renderedImageHeightPx = -1;

                if (hadCustomProperties || hadProviderState) {
                    notifySelectionChanged();
                    repaint();
                }
            }

            private void updateSelectedFigurePanelBounds(double xMm, double yMm, double widthMm, double heightMm) {
                if (selectedFigurePanel == null) {
                    return;
                }

                if (selectedFigurePanel.parentContainer != null) {
                    double oldWidth = selectedFigurePanel.widthMm;
                    double oldHeight = selectedFigurePanel.heightMm;
                    if (selectedFigurePanel.parentContainer.splitOrientation == SplitOrientation.VERTICAL) {
                        selectedFigurePanel.widthMm = Math.max(MIN_PANEL_SIZE_MM, widthMm);
                    } else {
                        selectedFigurePanel.heightMm = Math.max(MIN_PANEL_SIZE_MM, heightMm);
                    }
                    clearScaleBarAttachmentOnResize(selectedFigurePanel,
                            oldWidth,
                            oldHeight,
                            selectedFigurePanel.widthMm,
                            selectedFigurePanel.heightMm);
                    relayoutContainerDescendants(selectedFigurePanel);
                    notifySelectionChanged();
                    repaint();
                    return;
                }

                double oldWidth = selectedFigurePanel.widthMm;
                double oldHeight = selectedFigurePanel.heightMm;
                selectedFigurePanel.xMm = xMm;
                selectedFigurePanel.yMm = yMm;
                selectedFigurePanel.widthMm = Math.max(MIN_PANEL_SIZE_MM, widthMm);
                selectedFigurePanel.heightMm = Math.max(MIN_PANEL_SIZE_MM, heightMm);
                clearScaleBarAttachmentOnResize(selectedFigurePanel,
                        oldWidth,
                        oldHeight,
                        selectedFigurePanel.widthMm,
                        selectedFigurePanel.heightMm);
                relayoutContainerDescendants(selectedFigurePanel);
                notifySelectionChanged();
                repaint();
            }

            private void renderSelectedFigurePanelContent(FigureContentProvider provider, String typeName, double dpi,
                    boolean headlessViewFinder) {
                renderFigurePanelContent(selectedFigurePanel, provider, typeName, dpi, headlessViewFinder, null);
            }

            private void renderFigurePanelContent(FigurePanelItem targetPanel, FigureContentProvider provider,
                    String typeName, double dpi, boolean headlessViewFinder, String droppedPath) {
                if (targetPanel == null || provider == null || !targetPanel.childPanels.isEmpty()) {
                    return;
                }

                int targetWidthPx = Math.max(1, (int) Math.round(targetPanel.widthMm / 25.4 * dpi));
                int targetHeightPx = Math.max(1, (int) Math.round(targetPanel.heightMm / 25.4 * dpi));
                boolean canReuseSourceRect = hasCurrentSizedSourceRect(targetPanel)
                        || (isOmeroPanel(targetPanel) && targetPanel.sourceRectCoords != null
                                && !targetPanel.sourceRectCoords.trim().isEmpty());
                if (!canReuseSourceRect && targetPanel.sourceRectCoords != null) {
                    ij.IJ.log("FigSpace: stored source region ignored (panel size changed since it"
                            + " was validated); re-validate the crop to restore it.");
                }
                String sourceRectCoordsInput = canReuseSourceRect ? targetPanel.sourceRectCoords : null;
                if (!canReuseSourceRect) {
                    targetPanel.sourceRectCoords = null;
                    if (targetPanel.imageData != null) {
                        targetPanel.imageData.setCoords(null, null);
                    }
                }

                String panelSourcePath = targetPanel.imageData != null
                        ? targetPanel.imageData.getFilePath()
                        : targetPanel.dataSource;
                Map<String, String> properties = new LinkedHashMap<>(targetPanel.customProperties);
                if (droppedPath != null) {
                    properties.put(SOURCE_FILE_PROPERTY_KEY, droppedPath);
                }

                final Object[] input = {
                        targetPanel.xMm,
                        targetPanel.yMm,
                        targetPanel.widthMm,
                        targetPanel.heightMm,
                        dpi,
                        targetWidthPx,
                        targetHeightPx,
                        typeName,
                            panelSourcePath,
                            sourceRectCoordsInput,
                            properties,
                            targetPanel.imageData == null ? new DataSource() : targetPanel.imageData.clone(),
                            headlessViewFinder
                };

                // The interactive viewfinder needs the UI thread for mouse feedback;
                // do not start the overlay's repaint timer while it is in use.
                boolean interactiveViewfinder = (provider instanceof FigureJContentPovider
                        || OMERO_PANEL_TYPE.equalsIgnoreCase(typeName == null ? "" : typeName.trim()))
                        && !headlessViewFinder;
                final Runnable finishWaiting = interactiveViewfinder
                        ? () -> { }
                        : renderWaitOverlay.beginRender();
                Thread renderThread = new Thread(() -> {
                    try {
                        Object[] output = provider.provide(input);
                        BufferedImage image = extractImageFromProviderOutput(output);
                        DataSource imageData = extractDataSourceObjectFromProviderOutput(output);
                        String dataSource = extractDataSourceFromProviderOutput(output);
                        String sourceRectCoords = extractSourceRectFromProviderOutput(output);
                        String svgFragment = extractSvgFragmentFromProviderOutput(output);
                        Dimension panelSizePx = extractPanelSizeFromProviderOutput(output);
                        Map<String, String> returnedProperties = extractCustomPropertiesFromProviderOutput(output);
                        SwingUtilities.invokeLater(() -> {
                            if (!figurePanels.contains(targetPanel)) {
                                return;
                            }
                            if (image != null) {
                                targetPanel.imageContent = image;
                                targetPanel.typeName = typeName;
                                if (panelSizePx != null && dpi > 0.0) {
                                    double widthMm = panelSizePx.width * 25.4 / dpi;
                                    double heightMm = panelSizePx.height * 25.4 / dpi;
                                    targetPanel.widthMm = Math.max(MIN_PANEL_SIZE_MM, widthMm);
                                    targetPanel.heightMm = Math.max(MIN_PANEL_SIZE_MM, heightMm);
                                }
                                if (dpi > 0.0) {
                                    targetPanel.renderedImageWidthPx = Math.max(1,
                                            (int) Math.round(targetPanel.widthMm / 25.4 * dpi));
                                    targetPanel.renderedImageHeightPx = Math.max(1,
                                            (int) Math.round(targetPanel.heightMm / 25.4 * dpi));
                                } else {
                                    targetPanel.renderedImageWidthPx = Math.max(1, image.getWidth());
                                    targetPanel.renderedImageHeightPx = Math.max(1, image.getHeight());
                                }
                                targetPanel.svgFragment = svgFragment;
                                if (returnedProperties != null) {
                                    targetPanel.customProperties.putAll(returnedProperties);
                                }
                                if (droppedPath != null) {
                                    targetPanel.customProperties.put(SOURCE_FILE_PROPERTY_KEY, droppedPath);
                                }
                                if (dataSource != null) {
                                    targetPanel.dataSource = dataSource;
                                }
                                if (imageData != null) {
                                    targetPanel.imageData = imageData.clone();
                                } else if (dataSource != null) {
                                    if (targetPanel.imageData == null) {
                                        targetPanel.imageData = new DataSource();
                                    }
                                    assignDataSourcePath(targetPanel.imageData, dataSource);
                                }
                                if (sourceRectCoords != null) {
                                    targetPanel.sourceRectCoords = sourceRectCoords;
                                    targetPanel.sourceRectPanelWidthMm = targetPanel.widthMm;
                                    targetPanel.sourceRectPanelHeightMm = targetPanel.heightMm;
                                    if (targetPanel.imageData != null) {
                                        double[][] coords = parseSourceRectCoords(sourceRectCoords);
                                        if (coords != null) {
                                            targetPanel.imageData.setCoords(coords[0], coords[1]);
                                        }
                                    }
                                }
                                if (selectedFigurePanel == targetPanel) {
                                    notifySelectionChanged();
                                }
                                repaint();
                                if (droppedPath != null) {
                                    for (FigurePanelItem linkedPanel : applyDroppedSourceToLinkedPanels(targetPanel)) {
                                        renderFigurePanelContent(linkedPanel, provider, typeName, dpi, true, null);
                                    }
                                } else if (!headlessViewFinder
                                        && targetPanel.linkGroupId > 0
                                        && isLinkedImagePanel(targetPanel)
                                        && linkedViewUpdateListener != null) {
                                    linkedViewUpdateListener.linkedViewUpdated(targetPanel.internalImageId);
                                }
                            } else {
                                System.err.println("FigSpace render: provider returned no image for type " + typeName);
                            }
                        });
                    } catch (Throwable ex) {
                        ex.printStackTrace();
                        SwingUtilities.invokeLater(() -> {
                            finishWaiting.run();
                            JOptionPane.showMessageDialog(this,
                                    "Rendering failed:\n" + ex.getMessage(),
                                    "Render Failed", JOptionPane.ERROR_MESSAGE);
                        });
                    }
                    finally {
                        finishWaiting.run();
                    }
                }, "fig-space-render");
                renderThread.setDaemon(true);
                try {
                    renderThread.start();
                } catch (RuntimeException | Error ex) {
                    finishWaiting.run();
                    throw ex;
                }
            }

            private BufferedImage extractImageFromProviderOutput(Object[] output) {
                if (output == null) {
                    return null;
                }
                for (Object value : output) {
                    if (value instanceof BufferedImage) {
                        return (BufferedImage) value;
                    }
                }
                return null;
            }

            private Map<String, String> extractCustomPropertiesFromProviderOutput(Object[] output) {
                if (output == null) {
                    return null;
                }
                for (Object value : output) {
                    if (!(value instanceof Map)) {
                        continue;
                    }
                    Map<?, ?> raw = (Map<?, ?>) value;
                    Map<String, String> result = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> entry : raw.entrySet()) {
                        if (entry.getKey() == null || entry.getValue() == null) {
                            continue;
                        }
                        String key = entry.getKey().toString().trim();
                        if (!key.isEmpty()) {
                            result.put(key, entry.getValue().toString());
                        }
                    }
                    return result;
                }
                return null;
            }

            private String extractDataSourceFromProviderOutput(Object[] output) {
                if (output == null) {
                    return null;
                }
                for (Object value : output) {
                    if (!(value instanceof String)) {
                        continue;
                    }
                    String text = (String) value;
                    if (text.startsWith("datasource:")) {
                        String path = text.substring("datasource:".length()).trim();
                        return path.isEmpty() ? null : path;
                    }
                }
                return null;
            }

            private DataSource extractDataSourceObjectFromProviderOutput(Object[] output) {
                if (output == null) {
                    return null;
                }
                for (Object value : output) {
                    if (value instanceof DataSource) {
                        return (DataSource) value;
                    }
                }
                return null;
            }

            private void assignDataSourcePath(DataSource dataSource, String path) {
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

            private void clearSourceRegionOverlay(int panelItemId) {
                FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
                if (panel == null) return;
                panel.sourceRegions.clear();
                panel.storeSourceRegions();
                notifySelectionChanged();
                repaint();
            }

            private boolean addSourceRegionOverlay(int panelItemId, double[][] region) {
                FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
                double[][] source = getPanelSourceRegion(panelItemId);
                if (panel == null || source == null || region == null) return false;
                // Viewfinder order: top-left, bottom-left, bottom-right, top-right.
                double ax = source[0][3] - source[0][0];
                double ay = source[1][3] - source[1][0];
                double bx = source[0][1] - source[0][0];
                double by = source[1][1] - source[1][0];
                double determinant = ax * by - ay * bx;
                if (!Double.isFinite(determinant) || Math.abs(determinant) < 1e-12) return false;
                StringBuilder points = new StringBuilder();
                for (int i = 0; i < 4; i++) {
                    double dx = region[0][i] - source[0][0];
                    double dy = region[1][i] - source[1][0];
                    double u = (dx * by - dy * bx) / determinant;
                    double v = (ax * dy - ay * dx) / determinant;
                    if (!Double.isFinite(u) || !Double.isFinite(v)) return false;
                    if (i > 0) points.append(';');
                    points.append(u).append(',').append(v);
                }
                Map<String, String> overlay = new LinkedHashMap<>();
                overlay.put(REGION_POINTS, points.toString());
                overlay.put(REGION_COLOR, String.format(Locale.ROOT, "#%06x",
                        Toolbar.getForegroundColor().getRGB() & 0xffffff));
                overlay.put(REGION_WIDTH, Double.toString(
                        Math.max(1, ij.gui.Line.getWidth()) * panel.widthMm / Math.hypot(ax, ay)));
                panel.getSourceRegions().add(overlay);
                panel.storeSourceRegions();
                repaint();
                return true;
            }

            private void drawSourceRegionOverlay(Graphics2D graphics, FigurePanelItem panel) {
                if (!panel.childPanels.isEmpty()) return;
                for (Map<String, String> region : panel.getSourceRegions()) {
                double[][] points = sourceRegionPoints(region);
                if (points == null) continue;
                Rectangle bounds = panelToPixelRect(panel);
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.clip(bounds);
                    java.awt.geom.Path2D.Double polygon = new java.awt.geom.Path2D.Double();
                    for (int i = 0; i < 4; i++) {
                        double x = bounds.x + points[0][i] * bounds.width;
                        double y = bounds.y + points[1][i] * bounds.height;
                        if (i == 0) polygon.moveTo(x, y); else polygon.lineTo(x, y);
                    }
                    polygon.closePath();
                    g.setColor(Color.decode(region.get(REGION_COLOR)));
                    double widthMm = Double.parseDouble(region.get(REGION_WIDTH));
                    g.setStroke(new BasicStroke((float) (widthMm * bounds.width / panel.widthMm)));
                    g.draw(polygon);
                } finally {
                    g.dispose();
                }
            }
        }

        private double[][] getPanelSourceRegion(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            return panel == null ? null : parseSourceRectCoords(panel.sourceRectCoords);
        }

        /** Panels that can display a highlighted source region overlay. */
        private boolean canHighlightSourceRegion(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            return panel != null && isLinkedImagePanel(panel)
                    && getPanelSourceRegion(panelItemId) != null;
        }

        /** Sets the label text and/or color of a panel (used by metadata import). */
        void setPanelLabelTextAndColor(int panelItemId, String labelText, String colorHex) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            if (panel == null) {
                return;
            }
            if (labelText != null && !labelText.trim().isEmpty()) {
                panel.labelText = labelText.trim();
            }
            if (colorHex != null && !colorHex.trim().isEmpty()) {
                panel.labelColorHex = colorHex.trim();
            }
            notifySelectionChanged();
            repaint();
        }

        /** Adds/replaces custom properties on the currently selected panel. */
        void setSelectedPanelCustomProperties(java.util.Map<String, String> properties) {
            if (selectedFigurePanel == null || properties == null) {
                return;
            }
            selectedFigurePanel.customProperties.putAll(properties);
        }
        private double[][] parseSourceRectCoords(String raw) {
            if (raw == null || raw.trim().isEmpty()) {
                return null;
            }
            String[] points = raw.trim().split(";");
            if (points.length != 4) {
                return null;
            }
            double[] xVals = new double[4];
            double[] yVals = new double[4];
            for (int i = 0; i < points.length; i++) {
                String[] xy = points[i].trim().split(",");
                if (xy.length != 2) {
                    return null;
                }
                try {
                    xVals[i] = Double.parseDouble(xy[0].trim().replace(',', '.'));
                    yVals[i] = Double.parseDouble(xy[1].trim().replace(',', '.'));
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
            return new double[][] { xVals, yVals };
        }

        private String extractSourceRectFromProviderOutput(Object[] output) {
            if (output == null) {
                return null;
            }
            for (Object value : output) {
                if (!(value instanceof String)) {
                    continue;
                }
                String text = (String) value;
                if (text.startsWith("sourcerect:")) {
                    String data = text.substring("sourcerect:".length()).trim();
                    return data.isEmpty() ? null : data;
                }
            }
            return null;
        }

        private String extractSvgFragmentFromProviderOutput(Object[] output) {
            if (output == null) {
                return null;
            }
            for (Object value : output) {
                if (!(value instanceof String)) {
                    continue;
                }
                String text = (String) value;
                if (text.startsWith("svgfragment:")) {
                    String fragment = text.substring("svgfragment:".length()).trim();
                    return fragment.isEmpty() ? null : fragment;
                }
            }
            return null;
        }

        private Dimension extractPanelSizeFromProviderOutput(Object[] output) {
            if (output == null) {
                return null;
            }
            for (Object value : output) {
                if (!(value instanceof String)) {
                    continue;
                }
                String text = (String) value;
                if (!text.startsWith("panelsizepx:")) {
                    continue;
                }
                String raw = text.substring("panelsizepx:".length()).trim();
                String[] parts = raw.split(",");
                if (parts.length != 2) {
                    return null;
                }
                try {
                    int width = Math.max(1, Integer.parseInt(parts[0].trim()));
                    int height = Math.max(1, Integer.parseInt(parts[1].trim()));
                    return new Dimension(width, height);
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
            return null;
        }

        private boolean hasCurrentSizedSourceRect(FigurePanelItem panel) {
            if (panel == null || panel.sourceRectCoords == null || panel.sourceRectCoords.trim().isEmpty()) {
                return false;
            }
            if (Double.isNaN(panel.sourceRectPanelWidthMm) || Double.isNaN(panel.sourceRectPanelHeightMm)) {
                return false;
            }
            double epsilonMm = 1e-6;
            return Math.abs(panel.widthMm - panel.sourceRectPanelWidthMm) <= epsilonMm
                    && Math.abs(panel.heightMm - panel.sourceRectPanelHeightMm) <= epsilonMm;
        }

        private SnapPosition snapPanelPosition(FigurePanelItem movingPanel, double targetXmm, double targetYmm,
                double snapOffsetMm) {
            if (isPage(movingPanel)) {
                snapOffsetMm = 10.0;
            }
            double snapDistanceMm = SNAP_DISTANCE_PX / getPixelsPerMm();
            double effectiveSnapDistanceMm = Math.max(snapDistanceMm, snapOffsetMm + 0.1);
            double snappedXmm = targetXmm + findBestSnapDeltaX(movingPanel, targetXmm, effectiveSnapDistanceMm,
                    snapOffsetMm);
            double snappedYmm = targetYmm + findBestSnapDeltaY(movingPanel, targetYmm, effectiveSnapDistanceMm,
                    snapOffsetMm);
            return new SnapPosition(snappedXmm, snappedYmm);
        }

        private SnapPosition snapResizeCorner(FigurePanelItem resizingPanel, double cornerXmm, double cornerYmm,
                double snapOffsetMm) {
            double snapDistanceMm = SNAP_DISTANCE_PX / getPixelsPerMm();
            double effectiveSnapDistanceMm = Math.max(snapDistanceMm, snapOffsetMm + 0.1);
            double snappedXmm = cornerXmm + findBestCornerSnapDeltaX(resizingPanel, cornerXmm,
                    effectiveSnapDistanceMm, snapOffsetMm);
            double snappedYmm = cornerYmm + findBestCornerSnapDeltaY(resizingPanel, cornerYmm,
                    effectiveSnapDistanceMm, snapOffsetMm);
            return new SnapPosition(snappedXmm, snappedYmm);
        }

        private double findBestSnapDeltaX(FigurePanelItem movingPanel, double targetXmm, double maxDeltaMm,
                double snapOffsetMm) {
            double left = targetXmm;
            double right = targetXmm + movingPanel.widthMm;
            double bestDelta = Double.NaN;

            if (!isPage(movingPanel)) for (double guideX : verticalGuidesMm) {
                // Keep guide alignment exact even with Shift.
                bestDelta = considerSnapDelta(bestDelta, guideX - left, maxDeltaMm);
                bestDelta = considerSnapDelta(bestDelta, guideX - right, maxDeltaMm);
            }

            for (FigurePanelItem panel : figurePanels) {
                if (panel == movingPanel || (selectedFigurePanels.size() > 1
                        && selectedFigurePanels.contains(movingPanel)
                        && selectedFigurePanels.contains(panel))) {
                    continue;
                }
                if (isPage(movingPanel) && !isPage(panel)) {
                    continue;
                }

                double panelLeft = panel.xMm;
                double panelRight = panel.xMm + panel.widthMm;
                // Alignment candidates (left-left, right-right): keep exact.
                bestDelta = considerSnapDelta(bestDelta, panelLeft - left, maxDeltaMm);
                bestDelta = considerSnapDelta(bestDelta, panelRight - right, maxDeltaMm);
                // Contact candidates (left-right, right-left): apply Shift gap.
                bestDelta = considerSnapDeltaWithOptionalOffset(bestDelta, left, panelRight, maxDeltaMm,
                        snapOffsetMm, true);
                bestDelta = considerSnapDeltaWithOptionalOffset(bestDelta, right, panelLeft, maxDeltaMm,
                        snapOffsetMm, true);
            }

            return Double.isNaN(bestDelta) ? 0.0 : bestDelta;
        }

        private double findBestSnapDeltaY(FigurePanelItem movingPanel, double targetYmm, double maxDeltaMm,
                double snapOffsetMm) {
            double top = targetYmm;
            double bottom = targetYmm + movingPanel.heightMm;
            double bestDelta = Double.NaN;

            if (!isPage(movingPanel)) for (double guideY : horizontalGuidesMm) {
                // Keep guide alignment exact even with Shift.
                bestDelta = considerSnapDelta(bestDelta, guideY - top, maxDeltaMm);
                bestDelta = considerSnapDelta(bestDelta, guideY - bottom, maxDeltaMm);
            }

            for (FigurePanelItem panel : figurePanels) {
                if (panel == movingPanel || (selectedFigurePanels.size() > 1
                        && selectedFigurePanels.contains(movingPanel)
                        && selectedFigurePanels.contains(panel))) {
                    continue;
                }
                if (isPage(movingPanel) && !isPage(panel)) {
                    continue;
                }

                double panelTop = panel.yMm;
                double panelBottom = panel.yMm + panel.heightMm;
                // Alignment candidates (top-top, bottom-bottom): keep exact.
                bestDelta = considerSnapDelta(bestDelta, panelTop - top, maxDeltaMm);
                bestDelta = considerSnapDelta(bestDelta, panelBottom - bottom, maxDeltaMm);
                // Contact candidates (top-bottom, bottom-top): apply Shift gap.
                bestDelta = considerSnapDeltaWithOptionalOffset(bestDelta, top, panelBottom, maxDeltaMm,
                        snapOffsetMm, true);
                bestDelta = considerSnapDeltaWithOptionalOffset(bestDelta, bottom, panelTop, maxDeltaMm,
                        snapOffsetMm, true);
            }

            return Double.isNaN(bestDelta) ? 0.0 : bestDelta;
        }

        private double findBestCornerSnapDeltaX(FigurePanelItem resizingPanel, double cornerXmm, double maxDeltaMm,
                double snapOffsetMm) {
            double bestDelta = Double.NaN;

            for (double guideX : verticalGuidesMm) {
                // Keep guide alignment exact.
                bestDelta = considerSnapDelta(bestDelta, guideX - cornerXmm, maxDeltaMm);
            }

            for (FigurePanelItem panel : figurePanels) {
                if (panel == resizingPanel) {
                    continue;
                }

                double panelLeft = panel.xMm;
                double panelRight = panel.xMm + panel.widthMm;
                // For resize corner snaps to other panel edges, allow Shift gap.
                bestDelta = considerSnapDeltaWithOptionalOffset(bestDelta, cornerXmm, panelLeft, maxDeltaMm,
                        snapOffsetMm, true);
                bestDelta = considerSnapDeltaWithOptionalOffset(bestDelta, cornerXmm, panelRight, maxDeltaMm,
                        snapOffsetMm, true);
            }

            return Double.isNaN(bestDelta) ? 0.0 : bestDelta;
        }

        private double findBestCornerSnapDeltaY(FigurePanelItem resizingPanel, double cornerYmm, double maxDeltaMm,
                double snapOffsetMm) {
            double bestDelta = Double.NaN;

            for (double guideY : horizontalGuidesMm) {
                // Keep guide alignment exact.
                bestDelta = considerSnapDelta(bestDelta, guideY - cornerYmm, maxDeltaMm);
            }

            for (FigurePanelItem panel : figurePanels) {
                if (panel == resizingPanel) {
                    continue;
                }

                double panelTop = panel.yMm;
                double panelBottom = panel.yMm + panel.heightMm;
                // For resize corner snaps to other panel edges, allow Shift gap.
                bestDelta = considerSnapDeltaWithOptionalOffset(bestDelta, cornerYmm, panelTop, maxDeltaMm,
                        snapOffsetMm, true);
                bestDelta = considerSnapDeltaWithOptionalOffset(bestDelta, cornerYmm, panelBottom, maxDeltaMm,
                        snapOffsetMm, true);
            }

            return Double.isNaN(bestDelta) ? 0.0 : bestDelta;
        }

        private double considerSnapDeltaWithOptionalOffset(double bestDelta, double movingPositionMm,
                double snapTargetMm, double maxDeltaMm, double snapOffsetMm, boolean applyOffset) {
            if (!applyOffset || snapOffsetMm <= 0.0) {
                return considerSnapDelta(bestDelta, snapTargetMm - movingPositionMm, maxDeltaMm);
            }

            bestDelta = considerSnapDelta(bestDelta, (snapTargetMm + snapOffsetMm) - movingPositionMm, maxDeltaMm);
            bestDelta = considerSnapDelta(bestDelta, (snapTargetMm - snapOffsetMm) - movingPositionMm, maxDeltaMm);
            return bestDelta;
        }

        private double considerSnapDelta(double bestDelta, double candidateDelta, double maxDeltaMm) {
            if (Math.abs(candidateDelta) > maxDeltaMm) {
                return bestDelta;
            }

            if (Double.isNaN(bestDelta) || Math.abs(candidateDelta) < Math.abs(bestDelta)) {
                return candidateDelta;
            }

            return bestDelta;
        }

        private SnapPosition snapLabelOffsetForDrag(FigurePanelItem panel,
                double candidateOffsetXmm,
                double candidateOffsetYmm,
                boolean shiftDown,
                double nudgeMm) {
            if (panel == null) {
                return new SnapPosition(candidateOffsetXmm, candidateOffsetYmm);
            }

            // Shift always disables sticking.
            if (shiftDown) {
                return new SnapPosition(candidateOffsetXmm, candidateOffsetYmm);
            }

            Font labelFont = resolveRenderedLabelFont(panel);
            FontMetrics fm = getFontMetrics(labelFont);
            double pixelsPerMm = Math.max(1e-9, getPixelsPerMm());
            double labelWidthMm = 0.0;
            double labelHeightMm = 0.0;
            if (fm != null && panel.labelText != null) {
                labelWidthMm = Math.max(0.0, fm.stringWidth(panel.labelText) / pixelsPerMm);
                labelHeightMm = Math.max(0.0, fm.getHeight() / pixelsPerMm);
            }

            List<SnapPosition> preferredPositions = collectPreferredLabelPositions(panel, labelWidthMm, labelHeightMm);
            if (preferredPositions.isEmpty()) {
                // No other labels exist: free placement.
                return new SnapPosition(candidateOffsetXmm, candidateOffsetYmm);
            }

            double snapThresholdMm = Math.max(0.0, nudgeMm);
            double bestDistance = Double.POSITIVE_INFINITY;
            SnapPosition best = null;
            for (SnapPosition preferred : preferredPositions) {
                double dx = preferred.xMm - candidateOffsetXmm;
                double dy = preferred.yMm - candidateOffsetYmm;
                double d = Math.hypot(dx, dy);
                if (d < bestDistance) {
                    bestDistance = d;
                    best = preferred;
                }
            }

            if (best == null) {
                return new SnapPosition(candidateOffsetXmm, candidateOffsetYmm);
            }
            if (snapThresholdMm <= 0.0 || bestDistance <= snapThresholdMm) {
                return best;
            }
            return new SnapPosition(candidateOffsetXmm, candidateOffsetYmm);
        }

        private List<SnapPosition> collectPreferredLabelPositions(FigurePanelItem targetPanel,
                double targetLabelWidthMm,
                double targetLabelHeightMm) {
            List<SnapPosition> candidates = new ArrayList<>();
            if (targetPanel == null) {
                return candidates;
            }

            double targetMaxX = Math.max(0.0, targetPanel.widthMm - targetLabelWidthMm);
            double targetMaxY = Math.max(0.0, targetPanel.heightMm - targetLabelHeightMm);

            for (FigurePanelItem other : figurePanels) {
                if (other == null || other == targetPanel || other.labelText == null || other.labelText.trim().isEmpty()) {
                    continue;
                }

                LabelCornerOffset preferred = computeClosestCornerOffset(other);
                if (preferred == null) {
                    continue;
                }

                double offsetX = Math.max(0.0, preferred.offsetXmm);
                double offsetY = Math.max(0.0, preferred.offsetYmm);

                // Project the same corner-offset pair onto all 4 target corners.
                addStickCandidate(candidates, targetMaxX, targetMaxY, offsetX, offsetY);
                addStickCandidate(candidates, targetMaxX, targetMaxY,
                        targetPanel.widthMm - targetLabelWidthMm - offsetX, offsetY);
                addStickCandidate(candidates, targetMaxX, targetMaxY,
                        offsetX, targetPanel.heightMm - targetLabelHeightMm - offsetY);
                addStickCandidate(candidates, targetMaxX, targetMaxY,
                        targetPanel.widthMm - targetLabelWidthMm - offsetX,
                        targetPanel.heightMm - targetLabelHeightMm - offsetY);
            }

            return candidates;
        }

        private void addStickCandidate(List<SnapPosition> candidates,
                double targetMaxX,
                double targetMaxY,
                double x,
                double y) {
            if (candidates == null) {
                return;
            }
            double clampedX = Math.max(0.0, Math.min(targetMaxX, x));
            double clampedY = Math.max(0.0, Math.min(targetMaxY, y));
            double eps = 1e-6;
            for (SnapPosition existing : candidates) {
                if (Math.abs(existing.xMm - clampedX) <= eps && Math.abs(existing.yMm - clampedY) <= eps) {
                    return;
                }
            }
            candidates.add(new SnapPosition(clampedX, clampedY));
        }

        private LabelCornerOffset computeClosestCornerOffset(FigurePanelItem panel) {
            if (panel == null || panel.labelText == null || panel.labelText.trim().isEmpty()) {
                return null;
            }

            Font labelFont = resolveRenderedLabelFont(panel);
            FontMetrics fm = getFontMetrics(labelFont);
            double pixelsPerMm = Math.max(1e-9, getPixelsPerMm());
            double labelWidthMm = 0.0;
            double labelHeightMm = 0.0;
            if (fm != null) {
                labelWidthMm = Math.max(0.0, fm.stringWidth(panel.labelText) / pixelsPerMm);
                labelHeightMm = Math.max(0.0, fm.getHeight() / pixelsPerMm);
            }

            double x = panel.labelOffsetXmm;
            double y = panel.labelOffsetYmm;
            double maxX = Math.max(0.0, panel.widthMm - labelWidthMm);
            double maxY = Math.max(0.0, panel.heightMm - labelHeightMm);
            x = Math.max(0.0, Math.min(maxX, x));
            y = Math.max(0.0, Math.min(maxY, y));

            double[][] offsets = new double[][] {
                    { x, y },
                    { Math.max(0.0, panel.widthMm - (x + labelWidthMm)), y },
                    { x, Math.max(0.0, panel.heightMm - (y + labelHeightMm)) },
                    { Math.max(0.0, panel.widthMm - (x + labelWidthMm)), Math.max(0.0, panel.heightMm - (y + labelHeightMm)) }
            };

            int bestCorner = 0;
            double bestDistance = Double.POSITIVE_INFINITY;
            for (int i = 0; i < offsets.length; i++) {
                double d = Math.hypot(offsets[i][0], offsets[i][1]);
                if (d < bestDistance) {
                    bestDistance = d;
                    bestCorner = i;
                }
            }
            return new LabelCornerOffset(offsets[bestCorner][0], offsets[bestCorner][1]);
        }

        private void setSelectedFigurePanel(FigurePanelItem panel) {
            if (panel != null) {
                requestCanvasFocusForShortcuts();
            }

            if (selectedFigurePanel == panel && selectedGuideOrientation == 0
                    && ((panel == null && selectedFigurePanels.isEmpty())
                            || (panel != null && selectedFigurePanels.size() == 1
                                    && selectedFigurePanels.contains(panel)))) {
                return;
            }

            if (panel != null && previewMode) {
                setPreviewMode(false);
            }

            selectedFigurePanel = panel;
            selectedFigurePanels.clear();
            if (panel != null) {
                selectedFigurePanels.add(panel);
            }
            clearGuideSelectionInternal();
            notifySelectionChanged();
            repaint();
        }

        private void selectFigurePanelForMove(FigurePanelItem panel) {
            if (panel != null && selectedFigurePanels.size() > 1 && selectedFigurePanels.contains(panel)) {
                selectedFigurePanel = panel;
                clearGuideSelectionInternal();
                notifySelectionChanged();
                repaint();
                return;
            }
            setSelectedFigurePanel(panel);
        }

        private void moveSelectedFigurePanels(double deltaXmm, double deltaYmm) {
            if (selectedFigurePanel == null || selectedFigurePanel.parentContainer != null) {
                return;
            }
            if (selectedFigurePanels.size() <= 1) {
                selectedFigurePanel.xMm += deltaXmm;
                selectedFigurePanel.yMm += deltaYmm;
                relayoutContainerDescendants(selectedFigurePanel);
                return;
            }
            for (FigurePanelItem panel : selectedFigurePanels) {
                if (panel == null || panel.parentContainer != null) {
                    continue;
                }
                panel.xMm += deltaXmm;
                panel.yMm += deltaYmm;
                relayoutContainerDescendants(panel);
            }
        }

        private void selectAllFigurePanels() {
            selectedFigurePanels.clear();
            selectedFigurePanel = null;
            for (FigurePanelItem panel : figurePanels) {
                if (!isPage(panel)) {
                    selectedFigurePanels.add(panel);
                    selectedFigurePanel = panel;
                }
            }
            clearGuideSelectionInternal();
            if (selectedFigurePanel != null && previewMode) {
                setPreviewMode(false);
            }
            requestCanvasFocusForShortcuts();
            notifySelectionChanged();
            repaint();
        }

        private void toggleFigurePanelSelection(FigurePanelItem panel) {
            if (panel == null) {
                return;
            }
            if (previewMode) {
                setPreviewMode(false);
            }
            if (selectedFigurePanels.remove(panel)) {
                if (selectedFigurePanel == panel) {
                    selectedFigurePanel = null;
                    for (FigurePanelItem remaining : selectedFigurePanels) {
                        selectedFigurePanel = remaining;
                    }
                }
            } else {
                selectedFigurePanels.add(panel);
                selectedFigurePanel = panel;
            }
            clearGuideSelectionInternal();
            notifySelectionChanged();
            repaint();
        }

        private void requestCanvasFocusForShortcuts() {
            if (!isFocusOwner()) {
                requestFocusInWindow();
            }
        }

        private void selectGuide(int orientation, int index) {
            requestCanvasFocusForShortcuts();
            selectedGuideOrientation = orientation;
            selectedGuideIndex = index;
            selectedFigurePanel = null;
            selectedFigurePanels.clear();
            notifySelectionChanged();
            repaint();
        }

        private void clearGuideSelectionInternal() {
            selectedGuideOrientation = 0;
            selectedGuideIndex = -1;
        }

        private void deleteSelectedItem() {
            if (selectedGuideOrientation > 0
                    && selectedGuideIndex >= 0
                    && selectedGuideIndex < verticalGuidesMm.size()) {
                verticalGuidesMm.remove(selectedGuideIndex);
                clearGuideSelectionInternal();
                repaint();
                return;
            }

            if (selectedGuideOrientation < 0
                    && selectedGuideIndex >= 0
                    && selectedGuideIndex < horizontalGuidesMm.size()) {
                horizontalGuidesMm.remove(selectedGuideIndex);
                clearGuideSelectionInternal();
                repaint();
                return;
            }

            if (selectedFigurePanel != null) {
                FigurePanelItem target = selectedFigurePanel;
                FigurePanelItem parentContainer = target.parentContainer;
                if (!target.childPanels.isEmpty()) {
                    removeAllChildrenFromContainer(target);
                }
                removePanelRecursively(target);
                if (parentContainer != null) {
                    collapseContainerIfTooFewChildren(parentContainer);
                    relayoutContainerChildrenEqual(parentContainer);
                }
                notifySelectionChanged();
                repaint();
            }
        }

        private void copySelectedFigurePanels() {
            if (selectedFigurePanels.isEmpty()) {
                return;
            }

            // Keep the original stacking order, regardless of selection order.
            List<FigurePanelItem> panels = new ArrayList<>();
            Map<FigurePanelItem, Integer> panelIndexes = new HashMap<>();
            for (FigurePanelItem panel : figurePanels) {
                if (selectedFigurePanels.contains(panel)) {
                    panelIndexes.put(panel, panels.size());
                    panels.add(panel);
                }
            }

            copiedFigurePanelStates.clear();
            for (FigurePanelItem panel : panels) {
                copiedFigurePanelStates.add(new FigurePanelState(
                        panel.xMm,
                        panel.yMm,
                        panel.widthMm,
                        panel.heightMm,
                        panel.internalImageId,
                        panel.typeName,
                        panel.dataSource,
                        panel.sourceRectCoords,
                        panel.sourceRectPanelWidthMm,
                        panel.sourceRectPanelHeightMm,
                        panel.imageData == null ? new DataSource() : panel.imageData.clone(),
                        new LinkedHashMap<>(panel.customProperties),
                        duplicateBufferedImage(panel.imageContent),
                        panel.labelText,
                        panel.labelOffsetXmm,
                        panel.labelOffsetYmm,
                        panel.labelFontName,
                        panel.labelFontStyle,
                        panel.labelFontSize,
                        panel.labelColorHex,
                        panel.svgFragment,
                        panel.renderedImageWidthPx,
                        panel.renderedImageHeightPx,
                        panel.linkGroupId,
                        panelIndexes.getOrDefault(panel.parentContainer, -1),
                        panel.splitOrientation,
                        panel.splitGapMm));
            }
        }

        private boolean canHavePanelLabel(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            return panel != null && panel.childPanels.isEmpty();
        }

        private boolean hasCopiedPanelLabelStyle() {
            return copiedPanelLabelStyle != null;
        }

        private void copyPanelLabelStyle(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            if (panel == null || !panel.childPanels.isEmpty()) {
                return;
            }
            Font font = resolveRenderedLabelFont(panel);
            copiedPanelLabelStyle = new LabelStyle(
                    font.getName(),
                    font.getStyle(),
                    font.getSize(),
                    toHexColor(resolveLabelColor(panel)));
        }

        private void pastePanelLabelStyle(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            if (panel == null || !panel.childPanels.isEmpty() || copiedPanelLabelStyle == null) {
                return;
            }

            if (selectedFigurePanels.size() > 1 && selectedFigurePanels.contains(panel)) {
                for (FigurePanelItem selectedPanel : selectedFigurePanels) {
                    applyCopiedPanelLabelStyle(selectedPanel);
                }
            } else {
                applyCopiedPanelLabelStyle(panel);
            }
            notifySelectionChanged();
            repaint();
        }

        private void applyCopiedPanelLabelStyle(FigurePanelItem panel) {
            if (panel == null || !panel.childPanels.isEmpty() || copiedPanelLabelStyle == null) {
                return;
            }
            panel.labelFontName = copiedPanelLabelStyle.fontName;
            panel.labelFontStyle = copiedPanelLabelStyle.fontStyle;
            panel.labelFontSize = copiedPanelLabelStyle.fontSize;
            panel.labelColorHex = copiedPanelLabelStyle.colorHex;
        }

        private boolean canLinkSelectedPanels(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            if (panel == null || !isLinkedImagePanel(panel) || !selectedFigurePanels.contains(panel)) {
                return false;
            }
            int eligibleCount = 0;
            for (FigurePanelItem selected : selectedFigurePanels) {
                if (isLinkedImagePanel(selected)) {
                    eligibleCount++;
                }
            }
            return eligibleCount > 1;
        }

        private void linkSelectedPanels(int panelItemId) {
            if (!canLinkSelectedPanels(panelItemId)) {
                return;
            }
            int linkGroupId = nextLinkGroupId();
            for (FigurePanelItem panel : selectedFigurePanels) {
                if (isLinkedImagePanel(panel)) {
                    panel.linkGroupId = linkGroupId;
                }
            }
            notifySelectionChanged();
            repaint();
        }

        private boolean canUnlinkSelectedPanels(int panelItemId) {
            FigurePanelItem clickedPanel = findFigurePanelByItemId(panelItemId);
            if (clickedPanel == null) {
                return false;
            }
            if (selectedFigurePanels.size() > 1 && selectedFigurePanels.contains(clickedPanel)) {
                for (FigurePanelItem panel : selectedFigurePanels) {
                    if (panel != null && panel.linkGroupId > 0) {
                        return true;
                    }
                }
            }
            return clickedPanel.linkGroupId > 0;
        }

        private void unlinkSelectedPanels(int panelItemId) {
            FigurePanelItem clickedPanel = findFigurePanelByItemId(panelItemId);
            if (clickedPanel == null) {
                return;
            }
            Set<Integer> affectedGroups = new LinkedHashSet<>();
            if (selectedFigurePanels.size() > 1 && selectedFigurePanels.contains(clickedPanel)) {
                for (FigurePanelItem panel : selectedFigurePanels) {
                    if (panel != null && panel.linkGroupId > 0) {
                        affectedGroups.add(panel.linkGroupId);
                        panel.linkGroupId = 0;
                    }
                }
            } else if (clickedPanel.linkGroupId > 0) {
                affectedGroups.add(clickedPanel.linkGroupId);
                clickedPanel.linkGroupId = 0;
            }
            dissolveSingletonLinkGroups(affectedGroups);
            notifySelectionChanged();
            repaint();
        }

        private int nextLinkGroupId() {
            int maximum = 0;
            for (FigurePanelItem panel : figurePanels) {
                if (panel != null) {
                    maximum = Math.max(maximum, panel.linkGroupId);
                }
            }
            return maximum + 1;
        }

        private void dissolveSingletonLinkGroups(Set<Integer> groupIds) {
            for (Integer groupId : groupIds) {
                if (groupId == null || groupId.intValue() <= 0) {
                    continue;
                }
                FigurePanelItem remaining = null;
                int count = 0;
                for (FigurePanelItem panel : figurePanels) {
                    if (panel != null && panel.linkGroupId == groupId.intValue()) {
                        remaining = panel;
                        count++;
                    }
                }
                if (count == 1 && remaining != null) {
                    remaining.linkGroupId = 0;
                }
            }
        }

        private List<FigurePanelItem> applyDroppedSourceToLinkedPanels(FigurePanelItem source) {
            if (source.linkGroupId <= 0 || source.imageData == null) {
                return Collections.emptyList();
            }
            String path = source.imageData.getFilePath();
            if (path == null || path.trim().isEmpty()) {
                return Collections.emptyList();
            }
            List<FigurePanelItem> targets = new ArrayList<>();
            for (FigurePanelItem target : figurePanels) {
                if (target == source || target.linkGroupId != source.linkGroupId
                        || !isLinkedImagePanel(target) || !target.childPanels.isEmpty()) {
                    continue;
                }
                target.typeName = FIGUREJ_PANEL_TYPE;
                target.dataSource = path;
                target.customProperties.put(SOURCE_FILE_PROPERTY_KEY, path);
                if (target.imageData == null) {
                    target.imageData = new DataSource();
                }
                assignDataSourcePath(target.imageData, path);
                target.imageData.setExternalSource("");
                target.imageData.setSelectedSerie(source.imageData.getSelectedSerie());
                target.sourceRectCoords = source.sourceRectCoords;
                target.sourceRectPanelWidthMm = target.widthMm;
                target.sourceRectPanelHeightMm = target.heightMm;
                targets.add(target);
            }
            return targets;
        }

        private List<Integer> applyViewGeometryToLinkedPanels(int sourcePanelId) {
            FigurePanelItem source = findFigurePanelByItemId(sourcePanelId);
            if (source == null || source.linkGroupId <= 0 || !isLinkedImagePanel(source)
                    || source.sourceRectCoords == null || source.sourceRectCoords.trim().isEmpty()) {
                return Collections.emptyList();
            }
            double[][] coordinates = parseSourceRectCoords(source.sourceRectCoords);
            if (coordinates == null) {
                return Collections.emptyList();
            }

            List<Integer> targetIds = new ArrayList<>();
            for (FigurePanelItem target : figurePanels) {
                if (target == null || target == source
                        || target.linkGroupId != source.linkGroupId
                        || !isLinkedImagePanel(target)
                        || target.imageData == null
                        || target.imageData.getFilePath() == null
                        || target.imageData.getFilePath().trim().isEmpty()) {
                    continue;
                }
                target.sourceRectCoords = source.sourceRectCoords;
                target.sourceRectPanelWidthMm = target.widthMm;
                target.sourceRectPanelHeightMm = target.heightMm;
                target.imageData.setCoords(coordinates[0].clone(), coordinates[1].clone());
                if (isOmeroPanel(target) && isOmeroPanel(source) && source.imageData != null) {
                    // Linked OMERO panels share the same image view: propagate
                    // the plane selection (Z/T) and the display state (LUTs +
                    // windows) captured by the source panel's last viewfinder
                    // confirmation. Channel visibility stays per panel, so
                    // split-channel members keep rendering their own channel.
                    DataSource viewState = source.imageData;
                    int[] sourceDimensions = viewState.getDimensions();
                    int[] targetDimensions = target.imageData.getDimensions();
                    boolean sameChannels = sourceDimensions != null && targetDimensions != null
                            && sourceDimensions.length >= 3 && targetDimensions.length >= 3
                            && sourceDimensions[2] == targetDimensions[2];
                    if (sameChannels) {
                        target.imageData.setSlice(viewState.getSlice());
                        target.imageData.setFrame(viewState.getFrame());
                        String[] luts = viewState.getChannelLuts();
                        double[] mins = viewState.getChannelDisplayMins();
                        double[] maxs = viewState.getChannelDisplayMaxs();
                        if (luts != null && mins != null && maxs != null) {
                            target.imageData.setCompositeDisplayState(
                                    viewState.getCompositeDisplayMode(), luts, mins, maxs);
                        }
                    }
                }
                targetIds.add(target.internalImageId);
            }
            if (!targetIds.isEmpty()) {
                notifySelectionChanged();
                repaint();
            }
            return targetIds;
        }

        private boolean canCopyPanelDisplaySettings(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            return getPanelChannelCount(panel) > 0 && panel.imageData != null;
        }

        private void copyPanelDisplaySettings(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            int channelCount = getPanelChannelCount(panel);
            if (panel == null || panel.imageData == null || channelCount <= 0) {
                return;
            }
            double[] displayRange = panel.imageData.getDisplayRange();
            copiedDisplaySettings = new DisplaySettings(
                    channelCount,
                    panel.imageData.getChannelDisplayMins(),
                    panel.imageData.getChannelDisplayMaxs(),
                    displayRange == null ? null : displayRange.clone());
        }

        private boolean canPastePanelDisplaySettings(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            return copiedDisplaySettings != null
                    && panel != null
                    && panel.imageData != null
                    && getPanelChannelCount(panel) == copiedDisplaySettings.channelCount;
        }

        private boolean canPastePanelDisplaySettingsToSelection(int panelItemId) {
            FigurePanelItem clickedPanel = findFigurePanelByItemId(panelItemId);
            if (clickedPanel != null && selectedFigurePanels.size() > 1
                    && selectedFigurePanels.contains(clickedPanel)) {
                for (FigurePanelItem panel : selectedFigurePanels) {
                    if (panel != null && canPastePanelDisplaySettings(panel.internalImageId)) {
                        return true;
                    }
                }
                return false;
            }
            return canPastePanelDisplaySettings(panelItemId);
        }

        private boolean pastePanelDisplaySettings(int panelItemId) {
            if (!canPastePanelDisplaySettings(panelItemId)) {
                return false;
            }
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            DataSource target = panel.imageData;
            double[] targetMins = target.getChannelDisplayMins();
            double[] targetMaxs = target.getChannelDisplayMaxs();
            double[] appliedMins = copiedDisplaySettings.channelDisplayMins != null
                    ? copiedDisplaySettings.channelDisplayMins : targetMins;
            double[] appliedMaxs = copiedDisplaySettings.channelDisplayMaxs != null
                    ? copiedDisplaySettings.channelDisplayMaxs : targetMaxs;
            boolean compositeChanged = (copiedDisplaySettings.channelDisplayMins != null
                    && !Arrays.equals(targetMins, copiedDisplaySettings.channelDisplayMins))
                    || (copiedDisplaySettings.channelDisplayMaxs != null
                    && !Arrays.equals(targetMaxs, copiedDisplaySettings.channelDisplayMaxs));
            if (compositeChanged) {
                target.setCompositeDisplayState(
                        target.getCompositeDisplayMode(), target.getChannelLuts(), appliedMins, appliedMaxs);
            }

            boolean rangeChanged = copiedDisplaySettings.displayRange != null
                    && copiedDisplaySettings.displayRange.length >= 2
                    && !Arrays.equals(target.getDisplayRange(), copiedDisplaySettings.displayRange);
            if (rangeChanged) {
                target.setDisplayRange(
                        copiedDisplaySettings.displayRange[0], copiedDisplaySettings.displayRange[1]);
            }
            if (!compositeChanged && !rangeChanged) {
                return false;
            }
            if (selectedFigurePanel == panel) {
                notifySelectionChanged();
            }
            repaint();
            return true;
        }

        private List<Integer> pastePanelDisplaySettingsToSelection(int panelItemId) {
            FigurePanelItem clickedPanel = findFigurePanelByItemId(panelItemId);
            List<FigurePanelItem> targets = new ArrayList<>();
            if (clickedPanel != null && selectedFigurePanels.size() > 1
                    && selectedFigurePanels.contains(clickedPanel)) {
                targets.addAll(selectedFigurePanels);
            } else if (clickedPanel != null) {
                targets.add(clickedPanel);
            }

            List<Integer> modifiedIds = new ArrayList<>();
            for (FigurePanelItem target : targets) {
                if (target != null && pastePanelDisplaySettings(target.internalImageId)) {
                    modifiedIds.add(target.internalImageId);
                }
            }
            return modifiedIds;
        }

        private boolean canCopyPanelLuts(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            return panel != null
                    && panel.imageData != null
                    && getPanelChannelCount(panel) > 0
                    && panel.imageData.getChannelLuts() != null;
        }

        private void copyPanelLuts(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            if (!canCopyPanelLuts(panelItemId)) {
                return;
            }
            copiedLutSettings = new LutSettings(
                    getPanelChannelCount(panel), panel.imageData.getChannelLuts());
        }

        private boolean canPastePanelLuts(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            return copiedLutSettings != null
                    && panel != null
                    && panel.imageData != null
                    && getPanelChannelCount(panel) == copiedLutSettings.channelCount;
        }

        private boolean canPastePanelLutsToSelection(int panelItemId) {
            FigurePanelItem clickedPanel = findFigurePanelByItemId(panelItemId);
            if (clickedPanel != null && selectedFigurePanels.size() > 1
                    && selectedFigurePanels.contains(clickedPanel)) {
                for (FigurePanelItem panel : selectedFigurePanels) {
                    if (panel != null && canPastePanelLuts(panel.internalImageId)) {
                        return true;
                    }
                }
                return false;
            }
            return canPastePanelLuts(panelItemId);
        }

        private boolean pastePanelLuts(int panelItemId) {
            if (!canPastePanelLuts(panelItemId)) {
                return false;
            }
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            DataSource target = panel.imageData;
            if (Arrays.equals(target.getChannelLuts(), copiedLutSettings.channelLuts)) {
                return false;
            }
            target.setCompositeDisplayState(
                    target.getCompositeDisplayMode(),
                    copiedLutSettings.channelLuts,
                    target.getChannelDisplayMins(),
                    target.getChannelDisplayMaxs());
            if (selectedFigurePanel == panel) {
                notifySelectionChanged();
            }
            repaint();
            return true;
        }

        private List<Integer> pastePanelLutsToSelection(int panelItemId) {
            FigurePanelItem clickedPanel = findFigurePanelByItemId(panelItemId);
            List<FigurePanelItem> targets = new ArrayList<>();
            if (clickedPanel != null && selectedFigurePanels.size() > 1
                    && selectedFigurePanels.contains(clickedPanel)) {
                targets.addAll(selectedFigurePanels);
            } else if (clickedPanel != null) {
                targets.add(clickedPanel);
            }

            List<Integer> modifiedIds = new ArrayList<>();
            for (FigurePanelItem target : targets) {
                if (target != null && pastePanelLuts(target.internalImageId)) {
                    modifiedIds.add(target.internalImageId);
                }
            }
            return modifiedIds;
        }

        private List<FigurePanelItem> getGeometryArrangementTargets() {
            List<FigurePanelItem> targets = new ArrayList<>();
            for (FigurePanelItem panel : selectedFigurePanels) {
                // Nested panels follow their container's layout, as with group dragging.
                if (panel != null && panel.parentContainer == null) {
                    targets.add(panel);
                }
            }
            return targets;
        }

        private void alignSelectedPanels(String edge) {
            List<FigurePanelItem> targets = getGeometryArrangementTargets();
            if (targets.size() < 2) {
                return;
            }
            double left = Double.POSITIVE_INFINITY;
            double top = Double.POSITIVE_INFINITY;
            double right = Double.NEGATIVE_INFINITY;
            double bottom = Double.NEGATIVE_INFINITY;
            for (FigurePanelItem panel : targets) {
                left = Math.min(left, panel.xMm);
                top = Math.min(top, panel.yMm);
                right = Math.max(right, panel.xMm + panel.widthMm);
                bottom = Math.max(bottom, panel.yMm + panel.heightMm);
            }
            for (FigurePanelItem panel : targets) {
                switch (edge) {
                    case "Left": panel.xMm = left; break;
                    case "Right": panel.xMm = right - panel.widthMm; break;
                    case "Top": panel.yMm = top; break;
                    case "Bottom": panel.yMm = bottom - panel.heightMm; break;
                    default: return;
                }
                relayoutContainerDescendants(panel);
            }
            notifySelectionChanged();
            repaint();
        }

        private void distributeSelectedPanels(boolean horizontal) {
            List<FigurePanelItem> targets = getGeometryArrangementTargets();
            if (targets.size() < 3) {
                return;
            }
            targets.sort(java.util.Comparator.comparingDouble(panel -> horizontal ? panel.xMm : panel.yMm));
            FigurePanelItem first = targets.get(0);
            FigurePanelItem last = targets.get(targets.size() - 1);
            double start = horizontal ? first.xMm : first.yMm;
            double end = horizontal ? last.xMm + last.widthMm : last.yMm + last.heightMm;
            double totalSize = 0.0;
            for (FigurePanelItem panel : targets) {
                totalSize += horizontal ? panel.widthMm : panel.heightMm;
            }
            double gap = (end - start - totalSize) / (targets.size() - 1);
            double position = start + (horizontal ? first.widthMm : first.heightMm) + gap;
            // Keep the first and last panels fixed and space the others equally between them.
            for (int i = 1; i < targets.size() - 1; i++) {
                FigurePanelItem panel = targets.get(i);
                if (horizontal) {
                    panel.xMm = position;
                } else {
                    panel.yMm = position;
                }
                relayoutContainerDescendants(panel);
                position += (horizontal ? panel.widthMm : panel.heightMm) + gap;
            }
            notifySelectionChanged();
            repaint();
        }

        private void copyPanelGeometry(int panelItemId, boolean copyWidth, boolean copyHeight) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            if (panel == null) {
                return;
            }
            copiedPanelWidthMm = copyWidth ? panel.widthMm : null;
            copiedPanelHeightMm = copyHeight ? panel.heightMm : null;
        }

        private void pastePanelGeometryToSelection(int panelItemId) {
            FigurePanelItem clickedPanel = findFigurePanelByItemId(panelItemId);
            if (clickedPanel == null || (copiedPanelWidthMm == null && copiedPanelHeightMm == null)) {
                return;
            }
            List<FigurePanelItem> targets = new ArrayList<>();
            if (selectedFigurePanels.size() > 1 && selectedFigurePanels.contains(clickedPanel)) {
                targets.addAll(selectedFigurePanels);
            } else {
                targets.add(clickedPanel);
            }
            FigurePanelItem activePanel = selectedFigurePanel;
            try {
                for (FigurePanelItem target : targets) {
                    selectedFigurePanel = target;
                    // Use the same resize rules as the geometry fields, including nested layouts.
                    updateSelectedFigurePanelBounds(target.xMm, target.yMm,
                            copiedPanelWidthMm == null ? target.widthMm : copiedPanelWidthMm,
                            copiedPanelHeightMm == null ? target.heightMm : copiedPanelHeightMm);
                }
            } finally {
                selectedFigurePanel = activePanel;
                notifySelectionChanged();
                repaint();
            }
        }

        private List<Integer> getSelectedFigurePanelIds() {
            List<Integer> ids = new ArrayList<>();
            for (FigurePanelItem panel : selectedFigurePanels) {
                if (panel != null) {
                    ids.add(panel.internalImageId);
                }
            }
            return ids;
        }

        private void restoreFigurePanelSelection(List<Integer> panelIds, int activePanelId) {
            selectedFigurePanels.clear();
            if (panelIds != null) {
                for (Integer panelId : panelIds) {
                    if (panelId == null) {
                        continue;
                    }
                    FigurePanelItem panel = findFigurePanelByItemId(panelId.intValue());
                    if (panel != null) {
                        selectedFigurePanels.add(panel);
                    }
                }
            }
            selectedFigurePanel = findFigurePanelByItemId(activePanelId);
            if (selectedFigurePanel != null) {
                selectedFigurePanels.add(selectedFigurePanel);
            }
            clearGuideSelectionInternal();
            notifySelectionChanged();
            repaint();
        }

        private int getPanelChannelCount(FigurePanelItem panel) {
            if (panel == null || panel.imageData == null) {
                return 0;
            }
            int[] dimensions = panel.imageData.getDimensions();
            return dimensions != null && dimensions.length >= 3 ? Math.max(0, dimensions[2]) : 0;
        }

        private void pasteCopiedFigurePanels(double dxMm, double dyMm) {
            if (copiedFigurePanelStates.isEmpty()) {
                return;
            }

            int sourceLinkGroupId = copiedFigurePanelStates.get(0).linkGroupId;
            boolean sharesLinkGroup = copiedFigurePanelStates.size() > 1 && sourceLinkGroupId > 0
                    && copiedFigurePanelStates.stream().allMatch(state -> state.linkGroupId == sourceLinkGroupId);
            int pastedLinkGroupId = sharesLinkGroup ? Math.max(nextLinkGroupId(), sourceLinkGroupId + 1) : 0;

            List<FigurePanelItem> pastedPanels = new ArrayList<>();
            List<Integer> pastedIds = new ArrayList<>();
            for (FigurePanelState state : copiedFigurePanelStates) {
                FigurePanelItem pasted = createPanelFromClipboard(state, dxMm, dyMm);
                pasted.linkGroupId = sharesLinkGroup ? pastedLinkGroupId : state.linkGroupId;
                pastedPanels.add(pasted);
                pastedIds.add(pasted.internalImageId);
            }
            int activePanelId = pastedIds.get(0);
            for (int i = 0; i < pastedPanels.size(); i++) {
                FigurePanelState state = copiedFigurePanelStates.get(i);
                FigurePanelItem child = pastedPanels.get(i);
                if (state.parentPanelIndex >= 0) {
                    FigurePanelItem parent = pastedPanels.get(state.parentPanelIndex);
                    child.parentContainer = parent;
                    parent.childPanels.add(child);
                    parent.splitOrientation = copiedFigurePanelStates.get(state.parentPanelIndex).splitOrientation;
                    parent.splitGapMm = copiedFigurePanelStates.get(state.parentPanelIndex).splitGapMm;
                } else {
                    activePanelId = child.internalImageId;
                }
            }
            figurePanels.addAll(pastedPanels);

            requestCanvasFocusForShortcuts();
            if (previewMode) {
                setPreviewMode(false);
            }
            restoreFigurePanelSelection(pastedIds, activePanelId);
        }

        private FigurePanelItem createPanelFromClipboard(FigurePanelState state, double dxMm, double dyMm) {
            FigurePanelItem pasted = new FigurePanelItem(
                    state.xMm + dxMm,
                    state.yMm + dyMm,
                    state.widthMm,
                    state.heightMm,
                    allocatePanelInternalImageId());
            pasted.typeName = state.typeName;
            pasted.dataSource = state.dataSource;
            pasted.sourceRectCoords = state.sourceRectCoords;
            pasted.sourceRectPanelWidthMm = state.sourceRectPanelWidthMm;
            pasted.sourceRectPanelHeightMm = state.sourceRectPanelHeightMm;
            pasted.imageData = state.imageData == null
                    ? new DataSource()
                    : state.imageData.clone();
            pasted.customProperties = new LinkedHashMap<>(state.customProperties);
            pasted.imageContent = duplicateBufferedImage(state.imageContent);
            pasted.labelText = state.labelText;
            pasted.labelOffsetXmm = state.labelOffsetXmm;
            pasted.labelOffsetYmm = state.labelOffsetYmm;
            pasted.labelFontName = state.labelFontName;
            pasted.labelFontStyle = state.labelFontStyle;
            pasted.labelFontSize = state.labelFontSize;
            pasted.labelColorHex = state.labelColorHex;
            pasted.svgFragment = state.svgFragment;
            pasted.renderedImageWidthPx = state.renderedImageWidthPx;
            pasted.renderedImageHeightPx = state.renderedImageHeightPx;

            return pasted;
        }

        private int getChannelCountForPanel(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            if (panel == null || !panel.childPanels.isEmpty() || panel.imageData == null) {
                return 0;
            }
            int[] dimensions = panel.imageData.getDimensions();
            return dimensions != null && dimensions.length >= 3 ? Math.max(0, dimensions[2]) : 0;
        }

        private boolean canUncropFigureJPanel(int panelItemId) {
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            if (panel == null || !panel.childPanels.isEmpty() || !isFigureJPanel(panel) || panel.imageData == null) {
                return false;
            }
            int[] dimensions = panel.imageData.getDimensions();
            return dimensions != null && dimensions.length >= 2 && dimensions[0] > 0 && dimensions[1] > 0;
        }

        private boolean uncropFigureJPanel(int panelItemId) {
            if (!canUncropFigureJPanel(panelItemId)) {
                return false;
            }
            FigurePanelItem panel = findFigurePanelByItemId(panelItemId);
            int[] dimensions = panel.imageData.getDimensions();
            int sourceWidth = dimensions[0];
            int sourceHeight = dimensions[1];
            double oldWidth = panel.widthMm;
            double oldHeight = panel.heightMm;
            panel.widthMm = Math.max(MIN_PANEL_SIZE_MM,
                    panel.heightMm * sourceWidth / (double) sourceHeight);
            panel.sourceRectCoords = fullImageSourceRect(sourceWidth, sourceHeight);
            panel.sourceRectPanelWidthMm = panel.widthMm;
            panel.sourceRectPanelHeightMm = panel.heightMm;
            panel.imageData.setCoords(
                    new double[] { 0.0, 0.0, sourceWidth - 1.0, sourceWidth - 1.0 },
                    new double[] { 0.0, sourceHeight - 1.0, sourceHeight - 1.0, 0.0 });
            clearScaleBarAttachmentOnResize(panel, oldWidth, oldHeight, panel.widthMm, panel.heightMm);
            relayoutContainerDescendants(panel);
            if (selectedFigurePanel == panel) {
                notifySelectionChanged();
            }
            repaint();
            return true;
        }

        private String fullImageSourceRect(int width, int height) {
            double maxX = Math.max(0, width - 1);
            double maxY = Math.max(0, height - 1);
            return "0,0;0," + Double.toString(maxY)
                    + ";" + Double.toString(maxX) + "," + Double.toString(maxY)
                    + ";" + Double.toString(maxX) + ",0";
        }

        private List<Integer> createChannelSplitCopies(int panelItemId, double gapMm) {
            FigurePanelItem sourcePanel = findFigurePanelByItemId(panelItemId);
            int channelCount = getChannelCountForPanel(panelItemId);
            if (sourcePanel == null || channelCount <= 1) {
                return Collections.emptyList();
            }

            int previousLinkGroupId = sourcePanel.linkGroupId;
            int linkGroupId = nextLinkGroupId();
            List<FigurePanelItem> copies = new ArrayList<>();
            List<Integer> createdIds = new ArrayList<>();
            double safeGapMm = Math.max(0.0, gapMm);
            for (int channel = 1; channel <= channelCount; channel++) {
                double copyXmm = sourcePanel.xMm + channel * (sourcePanel.widthMm + safeGapMm);
                FigurePanelItem copy = duplicatePanelForChannel(sourcePanel, copyXmm, sourcePanel.yMm, channel,
                        channelCount);
                copy.linkGroupId = linkGroupId;
                copies.add(copy);
                createdIds.add(copy.internalImageId);
            }
            sourcePanel.linkGroupId = linkGroupId;
            figurePanels.addAll(copies);
            dissolveSingletonLinkGroups(Collections.singleton(previousLinkGroupId));
            setSelectedFigurePanel(copies.get(copies.size() - 1));
            repaint();
            return createdIds;
        }

        private FigurePanelItem duplicatePanelForChannel(FigurePanelItem sourcePanel, double xMm, double yMm,
                int selectedChannel, int channelCount) {
            FigurePanelItem copy = new FigurePanelItem(
                    xMm, yMm, sourcePanel.widthMm, sourcePanel.heightMm, allocatePanelInternalImageId());
            copy.typeName = sourcePanel.typeName;
            copy.dataSource = sourcePanel.dataSource;
            copy.sourceRectCoords = sourcePanel.sourceRectCoords;
            copy.sourceRectPanelWidthMm = sourcePanel.sourceRectPanelWidthMm;
            copy.sourceRectPanelHeightMm = sourcePanel.sourceRectPanelHeightMm;
            copy.imageData = sourcePanel.imageData == null ? new DataSource() : sourcePanel.imageData.clone();
            boolean[] activeChannels = new boolean[channelCount];
            activeChannels[selectedChannel - 1] = true;
            copy.imageData.setActiveChannels(activeChannels);
            copy.imageData.setActChs(buildSingleActiveChannelMask(selectedChannel, channelCount));
            double[] mins = copy.imageData.getChannelDisplayMins();
            double[] maxs = copy.imageData.getChannelDisplayMaxs();
            int channelIndex = selectedChannel - 1;
            if (mins != null && maxs != null && channelIndex < mins.length && channelIndex < maxs.length
                    && Double.isFinite(mins[channelIndex]) && Double.isFinite(maxs[channelIndex])
                    && maxs[channelIndex] >= mins[channelIndex]) {
                copy.imageData.setDisplayRange(mins[channelIndex], maxs[channelIndex]);
            } else if (selectedChannel != copy.imageData.getChannel()) {
                copy.imageData.setDisplayRange(-1.0, -1.0);
            }
            copy.imageData.setChannel(selectedChannel);
            copy.customProperties = new LinkedHashMap<>(sourcePanel.customProperties);
            copy.imageContent = duplicateBufferedImage(sourcePanel.imageContent);
            String sourceLabel = sourcePanel.labelText == null ? "" : sourcePanel.labelText.trim();
            copy.labelText = sourceLabel.isEmpty()
                    ? "ch" + selectedChannel
                    : sourceLabel + " ch" + selectedChannel;
            copy.labelOffsetXmm = sourcePanel.labelOffsetXmm;
            copy.labelOffsetYmm = sourcePanel.labelOffsetYmm;
            copy.labelFontName = sourcePanel.labelFontName;
            copy.labelFontStyle = sourcePanel.labelFontStyle;
            copy.labelFontSize = sourcePanel.labelFontSize;
            copy.labelColorHex = sourceLabel.isEmpty()
                    ? toHexColor(Toolbar.getForegroundColor())
                    : sourcePanel.labelColorHex;
            copy.svgFragment = sourcePanel.svgFragment;
            copy.renderedImageWidthPx = sourcePanel.renderedImageWidthPx;
            copy.renderedImageHeightPx = sourcePanel.renderedImageHeightPx;
            copy.splitOrientation = sourcePanel.splitOrientation;
            copy.splitGapMm = sourcePanel.splitGapMm;
            return copy;
        }

        private String buildSingleActiveChannelMask(int selectedChannel, int channelCount) {
            StringBuilder mask = new StringBuilder(channelCount);
            for (int channel = 1; channel <= channelCount; channel++) {
                mask.append(channel == selectedChannel ? '1' : '0');
            }
            return mask.toString();
        }

        private FigurePanelItem findFigurePanelByItemId(int itemId) {
            for (FigurePanelItem panel : figurePanels) {
                if (panel != null && panel.internalImageId == itemId) {
                    return panel;
                }
            }
            return null;
        }

        private BufferedImage duplicateBufferedImage(BufferedImage source) {
            if (source == null) {
                return null;
            }
            BufferedImage copy = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = copy.createGraphics();
            g2.drawImage(source, 0, 0, null);
            g2.dispose();
            return copy;
        }

        private void nudgeSelectedFigurePanel(double dxMm, double dyMm) {
            if (selectedFigurePanel == null) {
                return;
            }

            if (selectedFigurePanel.parentContainer != null) {
                return;
            }

            selectedFigurePanel.xMm += dxMm;
            selectedFigurePanel.yMm += dyMm;
            relayoutContainerDescendants(selectedFigurePanel);
            notifySelectionChanged();
            repaint();
        }

        private int createRectAndSelect(double xMm, double yMm, double widthMm, double heightMm) {
            double left = widthMm >= 0.0 ? xMm : xMm + widthMm;
            double top = heightMm >= 0.0 ? yMm : yMm + heightMm;
            double normalizedWidthMm = Math.max(MIN_PANEL_SIZE_MM, Math.abs(widthMm));
            double normalizedHeightMm = Math.max(MIN_PANEL_SIZE_MM, Math.abs(heightMm));

            FigurePanelItem panel = new FigurePanelItem(left, top, normalizedWidthMm, normalizedHeightMm,
                    allocatePanelInternalImageId());
            figurePanels.add(panel);
            setSelectedFigurePanel(panel);
            notifySelectionChanged();
            repaint();
            return panel.internalImageId;
        }

        private int createFigureJRectAndSelect(double xMm, double yMm, double widthMm, double heightMm) {
            int panelId = createRectAndSelect(xMm, yMm, widthMm, heightMm);
            if (selectedFigurePanel != null) {
                selectedFigurePanel.typeName = FIGUREJ_PANEL_TYPE;
                notifySelectionChanged();
            }
            return panelId;
        }

        private void updateSelectedGuidePosition(int orientation, double positionMm) {
            if (orientation > 0
                    && selectedGuideOrientation > 0
                    && selectedGuideIndex >= 0
                    && selectedGuideIndex < verticalGuidesMm.size()) {
                verticalGuidesMm.set(selectedGuideIndex, positionMm);
                notifySelectionChanged();
                repaint();
                return;
            }

            if (orientation < 0
                    && selectedGuideOrientation < 0
                    && selectedGuideIndex >= 0
                    && selectedGuideIndex < horizontalGuidesMm.size()) {
                horizontalGuidesMm.set(selectedGuideIndex, positionMm);
                notifySelectionChanged();
                repaint();
            }
        }

        private void notifySelectionChanged() {
            if (interactionMode == InteractionMode.NONE) {
                updatePreferredSize();
            }
            if (selectionListener == null) {
                return;
            }

            if (selectedGuideOrientation > 0
                    && selectedGuideIndex >= 0
                    && selectedGuideIndex < verticalGuidesMm.size()) {
                selectionListener.selectionChanged(new FigurePanelSnapshot(1, verticalGuidesMm.get(selectedGuideIndex)));
                return;
            }

            if (selectedGuideOrientation < 0
                    && selectedGuideIndex >= 0
                    && selectedGuideIndex < horizontalGuidesMm.size()) {
                selectionListener
                        .selectionChanged(new FigurePanelSnapshot(-1, horizontalGuidesMm.get(selectedGuideIndex)));
                return;
            }

            if (selectedFigurePanel == null) {
                selectionListener.selectionChanged(null);
                return;
            }

            selectionListener.selectionChanged(new FigurePanelSnapshot(selectedFigurePanel.xMm, selectedFigurePanel.yMm,
                    selectedFigurePanel.widthMm, selectedFigurePanel.heightMm, selectedFigurePanel.typeName,
                    selectedFigurePanel.internalImageId,
                    selectedFigurePanel.imageData != null
                        ? selectedFigurePanel.imageData.getFilePath()
                        : selectedFigurePanel.dataSource,
                    selectedFigurePanel.labelText,
                    new LinkedHashMap<>(selectedFigurePanel.customProperties)));
        }

        private enum InteractionMode {
            NONE,
            PAN,
            GUIDE_ADJUST,
            DRAW,
            MARQUEE,
            NESTED_PANEL_DRAG,
            MOVE,
            LABEL_MOVE,
            SCALEBAR_MOVE,
            RESIZE,
            SPLIT_ADJUST
        }

        private enum HandleType {
            NONE,
            TOP_LEFT,
            TOP_RIGHT,
            BOTTOM_LEFT,
            BOTTOM_RIGHT
        }

        private static final class FigurePanelItem {
            private double xMm;
            private double yMm;
            private double widthMm;
            private double heightMm;
            private final int internalImageId;
            private String typeName;
            private String dataSource;
            private String sourceRectCoords;
            private double sourceRectPanelWidthMm;
            private double sourceRectPanelHeightMm;
            private DataSource imageData;
            private final ArrayList<Map<String, String>> sourceRegions = new ArrayList<>();

            private ArrayList<Map<String, String>> getSourceRegions() {
                // Rehydrate from properties so snapshots, copies, and XML use the same state.
                sourceRegions.clear();
                sourceRegions.addAll(readSourceRegions(customProperties));
                return sourceRegions;
            }

            private void storeSourceRegions() {
                StringBuilder encoded = new StringBuilder();
                for (Map<String, String> region : sourceRegions) {
                    if (encoded.length() > 0) encoded.append('|');
                    encoded.append(region.get(REGION_POINTS)).append('~')
                            .append(region.get(REGION_COLOR)).append('~')
                            .append(region.get(REGION_WIDTH));
                }
                customProperties.remove(REGION_POINTS);
                customProperties.remove(REGION_COLOR);
                customProperties.remove(REGION_WIDTH);
                if (sourceRegions.isEmpty()) customProperties.remove(REGION_LIST);
                else customProperties.put(REGION_LIST, encoded.toString());
            }

            private Map<String, String> customProperties;
            private BufferedImage imageContent;
            private String labelText;
            private double labelOffsetXmm;
            private double labelOffsetYmm;
            private String labelFontName;
            private int labelFontStyle;
            private int labelFontSize;
            private String labelColorHex;
            private String svgFragment;
            private int renderedImageWidthPx;
            private int renderedImageHeightPx;
            private int linkGroupId;
            private FigurePanelItem parentContainer;
            private final List<FigurePanelItem> childPanels;
            private SplitOrientation splitOrientation;
            private double splitGapMm;

            private FigurePanelItem(double xMm, double yMm, double widthMm, double heightMm, int internalImageId) {
                this.xMm = xMm;
                this.yMm = yMm;
                this.widthMm = widthMm;
                this.heightMm = heightMm;
                this.internalImageId = internalImageId;
                this.typeName = null;
                this.dataSource = null;
                this.sourceRectCoords = null;
                this.sourceRectPanelWidthMm = Double.NaN;
                this.sourceRectPanelHeightMm = Double.NaN;
                this.imageData = new DataSource();
                this.customProperties = new LinkedHashMap<>();
                this.imageContent = null;
                this.labelText = null;
                this.labelOffsetXmm = 0.0;
                this.labelOffsetYmm = 0.0;
                this.labelFontName = null;
                this.labelFontStyle = Font.PLAIN;
                this.labelFontSize = 12;
                this.labelColorHex = null;
                this.svgFragment = null;
                this.renderedImageWidthPx = -1;
                this.renderedImageHeightPx = -1;
                this.linkGroupId = 0;
                this.parentContainer = null;
                this.childPanels = new ArrayList<>();
                this.splitOrientation = null;
                this.splitGapMm = CHILD_SPLIT_GAP_MM;
            }
        }

        private static final class LabelStyle {
            private final String fontName;
            private final int fontStyle;
            private final int fontSize;
            private final String colorHex;

            private LabelStyle(String fontName, int fontStyle, int fontSize, String colorHex) {
                this.fontName = fontName;
                this.fontStyle = fontStyle;
                this.fontSize = fontSize;
                this.colorHex = colorHex;
            }
        }

        private static final class DisplaySettings {
            private final int channelCount;
            private final double[] channelDisplayMins;
            private final double[] channelDisplayMaxs;
            private final double[] displayRange;

            private DisplaySettings(int channelCount, double[] channelDisplayMins,
                    double[] channelDisplayMaxs, double[] displayRange) {
                this.channelCount = channelCount;
                this.channelDisplayMins = channelDisplayMins == null
                        ? null : channelDisplayMins.clone();
                this.channelDisplayMaxs = channelDisplayMaxs == null
                        ? null : channelDisplayMaxs.clone();
                this.displayRange = displayRange == null ? null : displayRange.clone();
            }
        }

        private static final class LutSettings {
            private final int channelCount;
            private final String[] channelLuts;

            private LutSettings(int channelCount, String[] channelLuts) {
                this.channelCount = channelCount;
                this.channelLuts = channelLuts == null ? null : channelLuts.clone();
            }
        }

        private static final class PanelContentState {
            private final String typeName;
            private final String dataSource;
            private final String sourceRectCoords;
            private final DataSource imageData;
            private final Map<String, String> customProperties;
            private final BufferedImage imageContent;
            private final String svgFragment;
            private final int renderedImageWidthPx;
            private final int renderedImageHeightPx;

            private PanelContentState(String typeName, String dataSource, String sourceRectCoords,
                    DataSource imageData, Map<String, String> customProperties, BufferedImage imageContent,
                    String svgFragment, int renderedImageWidthPx, int renderedImageHeightPx) {
                this.typeName = typeName;
                this.dataSource = dataSource;
                this.sourceRectCoords = sourceRectCoords;
                this.imageData = imageData;
                this.customProperties = customProperties;
                this.imageContent = imageContent;
                this.svgFragment = svgFragment;
                this.renderedImageWidthPx = renderedImageWidthPx;
                this.renderedImageHeightPx = renderedImageHeightPx;
            }
        }

        private static final class FigurePanelState {
            private final double xMm;
            private final double yMm;
            private final double widthMm;
            private final double heightMm;
            private final int internalImageId;
            private final String typeName;
            private final String dataSource;
            private final String sourceRectCoords;
            private final double sourceRectPanelWidthMm;
            private final double sourceRectPanelHeightMm;
            private final DataSource imageData;
            private final Map<String, String> customProperties;
            private final BufferedImage imageContent;
            private final String labelText;
            private final double labelOffsetXmm;
            private final double labelOffsetYmm;
            private final String labelFontName;
            private final int labelFontStyle;
            private final int labelFontSize;
            private final String labelColorHex;
            private final String svgFragment;
            private final int renderedImageWidthPx;
            private final int renderedImageHeightPx;
            private final int linkGroupId;
            private final int parentPanelIndex;
            private final SplitOrientation splitOrientation;
            private final double splitGapMm;

            private FigurePanelState(double xMm, double yMm, double widthMm, double heightMm,
                    int internalImageId,
                    String typeName,
                    String dataSource,
                    String sourceRectCoords,
                    double sourceRectPanelWidthMm,
                    double sourceRectPanelHeightMm,
                    DataSource imageData,
                    Map<String, String> customProperties,
                    BufferedImage imageContent,
                    String labelText,
                    double labelOffsetXmm,
                    double labelOffsetYmm,
                    String labelFontName,
                    int labelFontStyle,
                    int labelFontSize,
                    String labelColorHex,
                    String svgFragment,
                    int renderedImageWidthPx,
                    int renderedImageHeightPx,
                    int linkGroupId,
                    int parentPanelIndex,
                    SplitOrientation splitOrientation,
                    double splitGapMm) {
                this.xMm = xMm;
                this.yMm = yMm;
                this.widthMm = widthMm;
                this.heightMm = heightMm;
                this.internalImageId = internalImageId;
                this.typeName = typeName;
                this.dataSource = dataSource;
                this.sourceRectCoords = sourceRectCoords;
                this.sourceRectPanelWidthMm = sourceRectPanelWidthMm;
                this.sourceRectPanelHeightMm = sourceRectPanelHeightMm;
                this.imageData = imageData == null ? new DataSource() : imageData;
                this.customProperties = customProperties != null
                        ? customProperties
                        : new LinkedHashMap<>();
                this.imageContent = imageContent;
                this.labelText = labelText;
                this.labelOffsetXmm = labelOffsetXmm;
                this.labelOffsetYmm = labelOffsetYmm;
                this.labelFontName = labelFontName;
                this.labelFontStyle = labelFontStyle;
                this.labelFontSize = labelFontSize;
                this.labelColorHex = labelColorHex;
                this.svgFragment = svgFragment;
                this.renderedImageWidthPx = renderedImageWidthPx;
                this.renderedImageHeightPx = renderedImageHeightPx;
                this.linkGroupId = linkGroupId;
                this.parentPanelIndex = parentPanelIndex;
                this.splitOrientation = splitOrientation;
                this.splitGapMm = splitGapMm;
            }
        }

        private static final class LabelHit {
            private final FigurePanelItem parentPanel;

            private LabelHit(FigurePanelItem parentPanel) {
                this.parentPanel = parentPanel;
            }
        }

        private static final class ScaleBarHit {
            private final FigurePanelItem parentPanel;
            private final ScaleBarGeometry geometry;

            private ScaleBarHit(FigurePanelItem parentPanel, ScaleBarGeometry geometry) {
                this.parentPanel = parentPanel;
                this.geometry = geometry;
            }
        }

        private static final class ScaleBarGeometry {
            private final double xMm;
            private final double yMm;
            private final double widthMm;
            private final double heightMm;
            private final double baseXmm;
            private final double baseYmm;
            private final Rectangle boundsPx;

            private ScaleBarGeometry(double xMm,
                    double yMm,
                    double widthMm,
                    double heightMm,
                    double baseXmm,
                    double baseYmm,
                    Rectangle boundsPx) {
                this.xMm = xMm;
                this.yMm = yMm;
                this.widthMm = widthMm;
                this.heightMm = heightMm;
                this.baseXmm = baseXmm;
                this.baseYmm = baseYmm;
                this.boundsPx = boundsPx;
            }
        }

        private static final class LabelCornerOffset {
            private final double offsetXmm;
            private final double offsetYmm;

            private LabelCornerOffset(double offsetXmm, double offsetYmm) {
                this.offsetXmm = offsetXmm;
                this.offsetYmm = offsetYmm;
            }
        }

        private static final class CanvasStateSnapshot {
            private final double zoom;
            private final List<Double> verticalGuidesMm;
            private final List<Double> horizontalGuidesMm;
            private final List<FigurePanelState> figurePanels;

            private CanvasStateSnapshot(double zoom,
                    List<Double> verticalGuidesMm,
                    List<Double> horizontalGuidesMm,
                    List<FigurePanelState> figurePanels) {
                this.zoom = zoom;
                this.verticalGuidesMm = verticalGuidesMm;
                this.horizontalGuidesMm = horizontalGuidesMm;
                this.figurePanels = figurePanels;
            }
        }

        private static final class HandleHit {
            private final FigurePanelItem panel;
            private final HandleType handleType;

            private HandleHit(FigurePanelItem panel, HandleType handleType) {
                this.panel = panel;
                this.handleType = handleType;
            }
        }

        private static final class GuideHandleHit {
            private final int orientation;
            private final int index;

            private GuideHandleHit(int orientation, int index) {
                this.orientation = orientation;
                this.index = index;
            }
        }

        private static final class SnapPosition {
            private final double xMm;
            private final double yMm;

            private SnapPosition(double xMm, double yMm) {
                this.xMm = xMm;
                this.yMm = yMm;
            }
        }

        private static final class SplitHandleHit {
            private final FigurePanelItem containerPanel;
            private final FigurePanelItem targetChildPanel;
            private final int boundaryIndex;
            private final SplitOrientation orientation;
            private final int centerXpx;
            private final int centerYpx;

            private SplitHandleHit(FigurePanelItem containerPanel,
                    FigurePanelItem targetChildPanel,
                    int boundaryIndex,
                    SplitOrientation orientation,
                    int centerXpx,
                    int centerYpx) {
                this.containerPanel = containerPanel;
                this.targetChildPanel = targetChildPanel;
                this.boundaryIndex = boundaryIndex;
                this.orientation = orientation;
                this.centerXpx = centerXpx;
                this.centerYpx = centerYpx;
            }
        }

        private enum PanelActionHandleType {
            SELECT_PANEL
        }

        private static final class PanelActionHandle {
            private final PanelActionHandleType handleType;
            private final Rectangle boundsPx;

            private PanelActionHandle(PanelActionHandleType handleType, Rectangle boundsPx) {
                this.handleType = handleType;
                this.boundsPx = boundsPx;
            }
        }

        private static final class PanelActionHandleHit {
            private final FigurePanelItem panel;
            private final PanelActionHandleType handleType;

            private PanelActionHandleHit(FigurePanelItem panel, PanelActionHandleType handleType) {
                this.panel = panel;
                this.handleType = handleType;
            }
        }
    }

    private static final class RulerComponent extends JPanel {

        private final boolean horizontal;
        private final InfiniteCanvas canvas;
        private final JScrollPane scrollPane;
        private boolean draggingGuide;

        private RulerComponent(boolean horizontal, InfiniteCanvas canvas, JScrollPane scrollPane) {
            this.horizontal = horizontal;
            this.canvas = canvas;
            this.scrollPane = scrollPane;

            setOpaque(true);
            setBackground(new Color(235, 235, 235));

            if (horizontal) {
                setPreferredSize(new Dimension(10, 32));
            } else {
                setPreferredSize(new Dimension(56, 10));
            }

            MouseAdapter dragAdapter = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    draggingGuide = true;
                    updateGuideDrag(e, true, false);
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (!draggingGuide) {
                        return;
                    }
                    updateGuideDrag(e, true, false);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (!draggingGuide) {
                        return;
                    }
                    draggingGuide = false;
                    updateGuideDrag(e, false, true);
                }
            };

            addMouseListener(dragAdapter);
            addMouseMotionListener(dragAdapter);
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            drawRuler(g2);

            g2.dispose();
        }

        private void drawRuler(Graphics2D g2) {
            Rectangle vr = scrollPane.getViewport().getViewRect();
            double ppm = canvas.getPixelsPerMm();
            int majorStepMm = chooseMajorStepMm(ppm);
            int minorStepMm = Math.max(1, majorStepMm / 10);

            g2.setColor(new Color(210, 210, 210));
            if (horizontal) {
                g2.drawLine(0, getHeight() - 1, getWidth(), getHeight() - 1);
            } else {
                g2.drawLine(getWidth() - 1, 0, getWidth() - 1, getHeight());
            }

            FontMetrics fm = g2.getFontMetrics();
                int startMm = horizontal
                    ? (int) Math.floor(canvas.xPixelToMm(vr.x))
                    : (int) Math.floor(canvas.yPixelToMm(vr.y));
                int endMm = horizontal
                    ? (int) Math.ceil(canvas.xPixelToMm(vr.x + vr.width))
                    : (int) Math.ceil(canvas.yPixelToMm(vr.y + vr.height));

                int fromMm = Math.min(startMm, endMm);
                int toMm = Math.max(startMm, endMm);
                int mm = (int) Math.floor((double) fromMm / (double) minorStepMm) * minorStepMm;
            while (mm <= endMm) {
                int pix = horizontal ? canvas.mmToXPixel(mm) : canvas.mmToYPixel(mm);
                int local = horizontal ? pix - vr.x : pix - vr.y;

                boolean major = (mm % majorStepMm) == 0;
                int tick = major ? 13 : 7;

                g2.setColor(new Color(120, 120, 120));
                if (horizontal) {
                    g2.drawLine(local, getHeight(), local, getHeight() - tick);
                    if (major) {
                        String label = Integer.toString(mm);
                        int lw = fm.stringWidth(label);
                        g2.drawString(label, local - lw / 2, 12);
                    }
                } else {
                    g2.drawLine(getWidth(), local, getWidth() - tick, local);
                    if (major) {
                        String label = Integer.toString(mm);
                        int baseline = local + fm.getAscent() / 2;
                        g2.drawString(label, 4, baseline);
                    }
                }

                mm += minorStepMm;
                if (mm > toMm) {
                    break;
                }
            }
        }

        private int chooseMajorStepMm(double ppm) {
            int[] candidates = { 1, 2, 5, 10, 20, 50, 100, 200, 500, 1000 };
            for (int mm : candidates) {
                if (mm * ppm >= 45.0) {
                    return mm;
                }
            }
            return 1000;
        }

        private void updateGuideDrag(MouseEvent e, boolean preview, boolean commit) {
            Rectangle vr = scrollPane.getViewport().getViewRect();

            int orientation = horizontal ? -1 : 1;
            double guideMm;
            if (horizontal) {
                guideMm = canvas.yPixelToMm(vr.y + e.getY());
            } else {
                guideMm = canvas.xPixelToMm(vr.x + e.getX());
            }

            if (preview) {
                canvas.setDraggedGuide(true, orientation, guideMm);
            }
            if (commit) {
                canvas.setDraggedGuide(false, orientation, guideMm);
                canvas.commitGuide(orientation, guideMm);
            }
        }
    }
}
