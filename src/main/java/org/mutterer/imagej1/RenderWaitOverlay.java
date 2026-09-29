package org.mutterer.imagej1;

import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.swing.JComponent;
import javax.swing.AbstractAction;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/** Canvas-only rendering indicator. All state is confined to the Swing EDT. */
final class RenderWaitOverlay extends JComponent {
    private static final long DELAY_NS = 500_000_000L;
    private static final double ORBIT_RADIUS = 22.0;
    private static final double DOT_RADIUS = 5.0;
    private static final double PERIOD_NS = 1_200_000_000.0;
    private static final Color[] COLORS = { Color.RED, Color.GREEN, Color.BLUE };
    private final Map<Object, Long> pending = new LinkedHashMap<>();
    private final Timer timer = new Timer(25, e -> updateVisibility());

    RenderWaitOverlay() {
        setOpaque(false);
        setVisible(false);
        // Work regardless of which control in the figure window has focus.
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "dismissWaitOverlay");
        getActionMap().put("dismissWaitOverlay", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                // Dismiss current waits without cancelling provider work. New renders
                // can show the overlay again; late completions remain harmless.
                if (isVisible()) reset();
            }
        });
        // Intercept canvas gestures while the mask is visible.
        MouseAdapter blocker = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { e.consume(); }
        };
        addMouseListener(blocker);
        addMouseMotionListener(blocker);
        addMouseWheelListener(e -> e.consume());
    }

    /** Call on the EDT; the returned idempotent completion may run on any thread. */
    Runnable beginRender() {
        Object token = new Object();
        pending.put(token, System.nanoTime());
        timer.start();
        return () -> {
            Runnable finish = () -> {
                pending.remove(token);
                updateVisibility();
            };
            if (SwingUtilities.isEventDispatchThread()) finish.run();
            else SwingUtilities.invokeLater(finish);
        };
    }

    void reset() {
        pending.clear();
        timer.stop();
        setVisible(false);
        repaint();
    }

    private void updateVisibility() {
        long now = System.nanoTime();
        boolean waiting = false;
        for (long started : pending.values()) {
            if (now - started >= DELAY_NS) {
                waiting = true;
                break;
            }
        }
        setVisible(waiting);
        if (waiting) repaint();
        if (pending.isEmpty()) timer.stop();
    }

    @Override public void removeNotify() {
        reset();
        super.removeNotify();
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setColor(new Color(128, 128, 128, 128));
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            double phase = (System.nanoTime() % (long) PERIOD_NS) / PERIOD_NS * Math.PI * 2;
            for (int i = 0; i < COLORS.length; i++) {
                double angle = phase + i * Math.PI * 2 / COLORS.length;
                double peakAngle = i * Math.PI * 2 / COLORS.length;
                // Radius ranges from 1x to 2x, peaking at this color's starting angle.
                double radius = DOT_RADIUS * (1.5 + 0.5 * Math.cos(angle - peakAngle));
                double x = getWidth() / 2.0 + ORBIT_RADIUS * Math.cos(angle);
                double y = getHeight() / 2.0 + ORBIT_RADIUS * Math.sin(angle);
                g.setColor(COLORS[i]);
                g.fill(new java.awt.geom.Ellipse2D.Double(x - radius, y - radius,
                        radius * 2, radius * 2));
            }
        } finally {
            g.dispose();
        }
    }
}
