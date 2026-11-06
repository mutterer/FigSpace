package org.figspace;

import java.awt.Dimension;
import java.awt.Point;
import java.lang.reflect.*;
import javax.swing.*;

/** Check the shared Reset View / setView fit geometry without opening a frame. */
public class SetViewTest {
    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                Class<?> type = Class.forName("org.figspace.Fig_Space_$InfiniteCanvas");
                Constructor<?> constructor = type.getDeclaredConstructor();
                constructor.setAccessible(true);
                JComponent canvas = (JComponent) constructor.newInstance();
                JViewport viewport = new JViewport();
                viewport.setView(canvas);
                viewport.setExtentSize(new Dimension(800, 600));
                invoke(type, canvas, "createRectAndSelect", new Class<?>[] {
                        double.class, double.class, double.class, double.class }, 10.0, 20.0, 100.0, 50.0);
                invoke(type, canvas, "fitAllFigurePanelsInViewport", new Class<?>[] { JViewport.class }, viewport);
                Field zoomField = type.getDeclaredField("zoom");
                zoomField.setAccessible(true);
                double resetZoom = zoomField.getDouble(canvas);
                Point resetPosition = viewport.getViewPosition();
                invoke(type, canvas, "fitBoundsInViewport", new Class<?>[] {
                        JViewport.class, double.class, double.class, double.class, double.class },
                        viewport, 10.0, 20.0, 110.0, 70.0);
                if (zoomField.getDouble(canvas) != resetZoom || !resetPosition.equals(viewport.getViewPosition()))
                    throw new AssertionError("Single-panel fit differs from Reset View");
                Field base = type.getDeclaredField("BASE_PIXELS_PER_MM");
                base.setAccessible(true);
                double fittedWidth = 100 * base.getDouble(null) * resetZoom;
                if (Math.abs(fittedWidth - (800 - 64)) > 0.01)
                    throw new AssertionError("Expected Reset View's 32-pixel margins");
            } catch (ReflectiveOperationException ex) {
                throw new RuntimeException(ex);
            }
        });
        System.out.println("setView fit geometry checks passed");
    }

    private static Object invoke(Class<?> type, Object target, String name, Class<?>[] types, Object... args)
            throws ReflectiveOperationException {
        Method method = type.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }
}
