package org.figspace;

import java.awt.*;
import java.lang.reflect.*;
import java.util.concurrent.*;
import javax.swing.*;

public class EasedViewTest {
    public static void main(String[] args) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Object[] state = new Object[5];
        SwingUtilities.invokeAndWait(() -> {
            try {
                Class<?> type = Class.forName("org.figspace.Fig_Space_$InfiniteCanvas");
                Constructor<?> constructor = type.getDeclaredConstructor();
                constructor.setAccessible(true);
                JComponent canvas = (JComponent) constructor.newInstance();
                JViewport viewport = new JViewport();
                viewport.setView(canvas);
                viewport.setExtentSize(new Dimension(800, 600));
                Method fit = type.getDeclaredMethod("fitBoundsInViewport", JViewport.class,
                        double.class, double.class, double.class, double.class, boolean.class, Runnable.class);
                fit.setAccessible(true);
                Field zoom = type.getDeclaredField("zoom");
                zoom.setAccessible(true);
                fit.invoke(canvas, viewport, 10, 20, 110, 70, false, (Runnable) () -> { });
                double endZoom = zoom.getDouble(canvas);
                Point endPosition = viewport.getViewPosition();
                fit.invoke(canvas, viewport, -50, -30, 150, 120, false, (Runnable) () -> { });
                double startZoom = zoom.getDouble(canvas);
                Point startPosition = viewport.getViewPosition();
                fit.invoke(canvas, viewport, 10, 20, 110, 70, true, (Runnable) done::countDown);
                if (zoom.getDouble(canvas) != startZoom || !startPosition.equals(viewport.getViewPosition()))
                    throw new AssertionError("Animation jumped at start");
                state[0] = canvas; state[1] = viewport; state[2] = zoom;
                state[3] = endZoom; state[4] = endPosition;
            } catch (ReflectiveOperationException ex) { throw new RuntimeException(ex); }
        });
        if (!done.await(3, TimeUnit.SECONDS)) throw new AssertionError("Animation did not finish");
        SwingUtilities.invokeAndWait(() -> {
            try {
                double actual = ((Field) state[2]).getDouble(state[0]);
                if (Math.abs(actual - (Double) state[3]) > 1e-9
                        || !((JViewport) state[1]).getViewPosition().equals(state[4]))
                    throw new AssertionError("Animated endpoint differs from immediate fit");
            } catch (IllegalAccessException ex) { throw new RuntimeException(ex); }
        });
        System.out.println("Eased view checks passed");
    }
}
