package org.figspace;

import bdv.util.BdvFunctions;
import bdv.util.BdvOptions;
import bdv.util.BdvOverlay;
import bdv.util.BdvStackSource;
import bdv.viewer.SourceAndConverter;
import ch.epfl.biop.bdv.img.OpenersToSpimData;
import ch.epfl.biop.bdv.img.opener.OpenerSettings;
import ch.epfl.biop.kheops.SourceAndConverterFromSpimDataCreator;
import ij.IJ;
import mpicbg.spim.data.generic.AbstractSpimData;

import omero.gateway.Gateway;
import omero.gateway.SecurityContext;
import omero.gateway.model.PixelsData;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

/**
 * Interactive BigDataViewer panel mode for OMERO images (FigSpace).
 *
 * Tile sourcing is delegated to the BIOP bigdataviewer-image-loaders library
 * (the same machinery ABBA uses): OpenerSettings.OMERO() built from the
 * webclient URL of the image is turned into a multiscale SpimData whose raw
 * pixel-store pool streams pyramid tiles over the OMERO Ice gateway. Only
 * tiles covering the visible screen are fetched, at the resolution level
 * matching the current zoom.
 *
 * The window is sized to the panel aspect ratio; the view shown at
 * confirmation time becomes the panel content. Enter confirms (capturing the
 * visible source rectangle, current pyramid level and per-channel display
 * state); Escape cancels. The panel render itself is produced by
 * OmeroTileReader at the captured pyramid level, so no full plane is ever
 * downloaded.
 */
final class OmeroBdvViewer {

	/** Maximum on-screen size of the viewer window (largest edge). */
	private static final int MAX_DISPLAY_EDGE = 1200;
	/** Minimum on-screen size of the viewer window (smallest edge). */
	private static final int MIN_DISPLAY_EDGE = 400;

	/** Per-channel display state captured from the BDV converter setups. */
	static final class ChannelDisplay {
		final int color;
		final double min;
		final double max;
		final boolean visible;

		ChannelDisplay(int color, double min, double max, boolean visible) {
			this.color = color;
			this.min = min;
			this.max = max;
			this.visible = visible;
		}
	}

	/** Everything FigSpace needs to store a confirmed BDV view on the panel. */
	static final class Outcome {
		final BufferedImage image;
		final String sourceRect;
		final double[] xVals;
		final double[] yVals;
		final int z;
		final int t;
		final int channel;
		final int renderLevel;
		final ChannelDisplay[] channels;

		Outcome(BufferedImage image, String sourceRect, double[] xVals, double[] yVals,
				int z, int t, int channel, int renderLevel, ChannelDisplay[] channels) {
			this.image = image;
			this.sourceRect = sourceRect;
			this.xVals = xVals;
			this.yVals = yVals;
			this.z = z;
			this.t = t;
			this.channel = channel;
			this.renderLevel = renderLevel;
			this.channels = channels;
		}
	}

	/** Display state passed from the provider into the viewer. */
	static final class ChannelStateHolder {
		final int channelCount;
		final int[] colors;
		final double[] windowStart;
		final double[] windowEnd;
		final boolean[] active;

		ChannelStateHolder(int channelCount, int[] colors, double[] windowStart,
				double[] windowEnd, boolean[] active) {
			this.channelCount = channelCount;
			this.colors = colors;
			this.windowStart = windowStart;
			this.windowEnd = windowEnd;
			this.active = active;
		}
	}

	/** State shared between the EDT window and the waiting render thread. */
	private static final class Session {
		final CountDownLatch done = new CountDownLatch(1);
		final AtomicBoolean confirmed = new AtomicBoolean(false);
		final List< BdvStackSource< ? > > stackSources = new ArrayList<>();
		final List< SourceAndConverter< ? > > sacs = new ArrayList<>();
		bdv.viewer.ViewerPanel viewer;
		bdv.viewer.state.ViewerState state;
	}

    /**
     * Opens the interactive BDV window for one OMERO image and blocks the
     * calling (render) thread until the user confirms or cancels.
     *
     * @param gateway the connected OMERO gateway (unused by the loader, which
     *                manages its own session; kept for interface symmetry)
     * @return the captured view, or null when the user cancelled
     */
    static Outcome open(Gateway gateway, SecurityContext context, PixelsData pixels,
            String omeroHost, ChannelStateHolder channels, int z, int t, int selectedChannel,
            double pixelWidth, String pixelUnit, int targetWidthPx, int targetHeightPx,
            int[] restoreRect) {
        OmeroTileReader reader = null;
        final Session session = new Session();
        try {
            reader = new OmeroTileReader(gateway, context, pixels);
            log("OMERO BDV: image " + reader.getLevelWidth(0) + "x" + reader.getLevelHeight(0)
                    + " px, " + reader.getLevelCount() + " server pyramid level(s), tile size "
                    + reader.getTileWidth() + "x" + reader.getTileHeight() + ".");
        } catch (Throwable ex) {
            log("OMERO BDV: could not open the tile reader: " + ex.getMessage());
            return null;
        }
        final OmeroTileReader tileReader = reader;
        final int channelCount = channels != null ? channels.channelCount
                : Math.max(1, pixels.getSizeC());

        try {
            // BIOP bigdataviewer-image-loaders: webclient URL -> SpimData with
            // an OMERO raw-pixel store pool streaming pyramid tiles.
            final String url = "https://" + omeroHost + "/webclient/?show=image-"
                    + pixels.getId();
            // Reuse the panel's connected OMERO session for the ABBA loader:
            // seed the loader's session cache, so no second login is needed.
            try {
                final Class< ? > helperClass = Class.forName("ch.epfl.biop.bdv.img.omero.OmeroHelper");
                final java.lang.reflect.Method getInfos = helperClass
                        .getDeclaredMethod("getOMEROInfos", String.class);
                getInfos.setAccessible(true);
                getInfos.invoke(null, omeroHost);
                final Object abbaSession = Class
                        .forName("ch.epfl.biop.bdv.img.omero.DefaultOMEROSession")
                        .getConstructor(Gateway.class, SecurityContext.class)
                        .newInstance(gateway, context);
                helperClass.getMethod("registerOMEROSession",
                        Class.forName("ch.epfl.biop.bdv.img.omero.IOMEROSession"),
                        String.class).invoke(null, abbaSession, omeroHost);
                log("OMERO BDV: reusing the panel's OMERO session for the BDV loader.");
            } catch (Throwable ex) {
                log("OMERO BDV: could not reuse the panel session ("
                        + ex.getMessage() + "); the loader will ask for credentials.");
            }

            final AtomicReference< AbstractSpimData< ? > > spimDataRef = new AtomicReference<>();
            final AtomicReference< Throwable > loadError = new AtomicReference<>();
            final Thread loaderThread = new Thread(() -> {
                try {
                    final OpenerSettings settings = OpenerSettings.OMERO()
                            .context(new org.scijava.Context())
                            .location(url)
                            .unit("MILLIMETER")
                            .positionConvention("CENTER");
                    spimDataRef.set(OpenersToSpimData.getSpimData(settings));
                } catch (Throwable ex) {
                    loadError.set(ex);
                }
            }, "OMERO-BDV-dataset-loader");
            loaderThread.start();
            loaderThread.join();
            if (loadError.get() != null) {
                final Throwable error = loadError.get();
                log("OMERO BDV: could not load the OMERO dataset: " + error.getMessage());
                // The ABBA loader logs in through net.imagej.omero's OMEROService
                // (OMERO-5.5-5.6 update site). A NullPointerException raised from
                // OmeroHelper.getGatewayAndSecurityContext means the login command
                // was cancelled before execution, i.e. that dependency is missing.
                Throwable cause = error;
                while (cause != null) {
                    if (cause instanceof NullPointerException && String.valueOf(cause.getStackTrace()[0]).contains("OmeroHelper")) {
                        log("OMERO BDV: the net.imagej.omero dependency is missing. Please install"
                                + " the 'OMERO-5.5-5.6' update site in Fiji (Help > Update > Manage update sites),"
                                + " then restart Fiji.");
                        break;
                    }
                    cause = cause.getCause();
                }
                error.printStackTrace();
                tileReader.close();
                return null;
            }
            final AbstractSpimData< ? > spimData = spimDataRef.get();

            @SuppressWarnings("unchecked")
            final Map< Integer, SourceAndConverter< ? > > setupIdToSac =
                    ( Map< Integer, SourceAndConverter< ? > > ) ( Map )
                            new SourceAndConverterFromSpimDataCreator(spimData)
                                    .getSetupIdToSourceAndConverter();
            if (setupIdToSac == null || setupIdToSac.isEmpty()) {
                log("OMERO BDV: the dataset contains no viewable source.");
                tileReader.close();
                return null;
            }
            session.sacs.addAll(setupIdToSac.values());

            final java.util.concurrent.atomic.AtomicReference< Throwable > uiError =
                    new java.util.concurrent.atomic.AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> {
                try {
                    final java.awt.Dimension win = displaySize(targetWidthPx, targetHeightPx);
                    final BdvOptions options = BdvOptions.options()
                            .preferredSize(win.width, win.height)
                            .frameTitle("OMERO image " + pixels.getId()
                                    + " \u2014 FigSpace BigDataViewer");
                    final int numTimepoints = Math.max(1, pixels.getSizeT());
                    // Add each channel source into the same BDV window: the
                    // List overload of BdvFunctions returns a different type
                    // depending on the runtime generics, so per-source calls
                    // chained with addTo() are the robust way.
                    BdvStackSource< ? > first = null;
                    for (final SourceAndConverter< ? > sac : setupIdToSac.values()) {
                        @SuppressWarnings({ "unchecked", "rawtypes" })
                        final BdvStackSource< ? > stack = BdvFunctions.show(
                                (SourceAndConverter) sac, numTimepoints,
                                (first == null) ? options
                                        : BdvOptions.options().addTo(first.getBdvHandle()));
                        session.stackSources.add(stack);
                        if (first == null) {
                            first = stack;
                        }
                    }
                    session.viewer = first.getBdvHandle().getViewerPanel();
                    session.state = session.viewer.getState();
                    // Apply the OMERO rendering settings (channel LUT colors and
                    // display windows from the server) to the BDV converters.
                    if (channels != null) {
                        for (int c = 0; c < Math.min(channels.channelCount,
                                Math.min(session.stackSources.size(), session.sacs.size())); c++) {
                            try {
                                final BdvStackSource< ? > stack = session.stackSources.get( c );
                                if (!stack.getConverterSetups().isEmpty()) {
                                    final bdv.tools.brightness.ConverterSetup setup =
                                            stack.getConverterSetups().get( 0 );
                                    if (channels.colors != null && c < channels.colors.length) {
                                        setup.setColor(new net.imglib2.type.numeric.ARGBType(
                                                channels.colors[ c ]));
                                    }
                                    if (channels.windowStart != null && channels.windowEnd != null
                                            && c < channels.windowStart.length
                                            && Double.isFinite(channels.windowStart[ c ])
                                            && Double.isFinite(channels.windowEnd[ c ])
                                            && channels.windowEnd[ c ] > channels.windowStart[ c ]) {
                                        setup.setDisplayRange(channels.windowStart[ c ],
                                                channels.windowEnd[ c ]);
                                    }
                                }
                                if (channels.active != null && c < channels.active.length) {
                                    stack.setActive(channels.active[ c ]);
                                }
                                log("OMERO BDV: channel " + ( c + 1 ) + " LUT color #"
                                        + Integer.toHexString(channels.colors != null
                                                && c < channels.colors.length
                                                        ? channels.colors[ c ] : 0)
                                        + ", window ["
                                        + (channels.windowStart != null && c < channels.windowStart.length
                                                ? channels.windowStart[ c ] : Double.NaN)
                                        + ", "
                                        + (channels.windowEnd != null && c < channels.windowEnd.length
                                                ? channels.windowEnd[ c ] : Double.NaN)
                                        + "] applied.");
                            } catch (Throwable ex) {
                                log("OMERO BDV: could not apply display state for channel "
                                        + ( c + 1 ) + ": " + ex.getMessage());
                            }
                        }
                    }
                    installWindowAndKeys(session);
                    showHintOverlay(session);
                    // When the panel already has a stored view (double-click on
                    // an existing panel), restore its zoom level and position
                    // instead of the default fit-whole-image view.
                    if (restoreRect != null && restoreRect.length >= 4) {
                        restoreView(session, restoreRect, z);
                        // BDV's deferred initial auto-fit can run after this
                        // point (the display is only laid out later); re-apply
                        // the restored transform once the window is realized.
                        final javax.swing.Timer reapply = new javax.swing.Timer(250, event ->
                                restoreView(session, restoreRect, z));
                        reapply.setRepeats(false);
                        reapply.start();
                    }
                    session.viewer.requestRepaint();
                } catch (Throwable ex) {
                    uiError.set(ex);
                }
            });
            if (uiError.get() != null) {
                log("OMERO BDV: could not open the viewer window: "
                        + uiError.get().getMessage());
                uiError.get().printStackTrace();
                closeQuietly(session);
                tileReader.close();
                return null;
            }

            // Block the render thread (gateway session stays alive for tiles).
            session.done.await();

            Outcome outcome = null;
            if (session.confirmed.get()) {
                outcome = capture(session, tileReader, pixels, channelCount, z, t,
                        selectedChannel, targetWidthPx, targetHeightPx);
            } else {
                log("OMERO BDV: viewer cancelled.");
            }
            closeQuietly(session);
            return outcome;
        } catch (Throwable ex) {
            log("OMERO BDV: viewer failed: " + ex.getMessage());
            ex.printStackTrace();
            closeQuietly(session);
            return null;
        } finally {
            tileReader.close();
        }
    }

    /** Window and key setup: Enter confirms, Escape cancels, close cancels. */
    private static void installWindowAndKeys(Session session) {
        if (session.stackSources.isEmpty()) {
            return;
        }
        BdvStackSource< ? > first = session.stackSources.get( 0 );
        if (!(first.getBdvHandle() instanceof bdv.util.BdvHandleFrame)) {
            return;
        }
        bdv.util.BdvHandleFrame handle = (bdv.util.BdvHandleFrame) first.getBdvHandle();
        bdv.BigDataViewer bdv = handle.getBigDataViewer();
        final javax.swing.JFrame frame = bdv != null ? bdv.getViewerFrame() : null;
        if (frame != null) {
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            // Replace BDV's own close listeners so closing the window cancels
            // the selection instead of exiting Fiji (BVB provider pattern).
            for (WindowListener listener : frame.getWindowListeners()) {
                frame.removeWindowListener(listener);
            }
            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent event) {
                    session.confirmed.set(false);
                    session.done.countDown();
                }
            });
        }
        if (session.viewer != null && session.viewer.getDisplayComponent() != null) {
            session.viewer.getDisplayComponent().addKeyListener(new java.awt.event.KeyAdapter() {
                @Override
                public void keyPressed(java.awt.event.KeyEvent event) {
                    if (event.getKeyCode() == java.awt.event.KeyEvent.VK_ENTER) {
                        session.confirmed.set(true);
                        session.done.countDown();
                    } else if (event.getKeyCode() == java.awt.event.KeyEvent.VK_ESCAPE) {
                        session.confirmed.set(false);
                        session.done.countDown();
                    }
                }
            });
        }
    }

    /**
     * Restores the panel's stored view: the viewer transform is set so the
     * stored crop rectangle (level-0 source pixels {x0, y0, x1, y1}) fills the
     * display, keeping its center. This reproduces the zoom level and position
     * the panel was confirmed with.
     */
    private static void restoreView(Session session, int[] rect, int z) {
        if (rect == null || rect.length < 4 || session.viewer == null || session.sacs.isEmpty()) {
            return;
        }
        try {
            final java.awt.Component display = session.viewer.getDisplayComponent();
            final int dispW = Math.max(1, display != null ? display.getWidth() : 0);
            final int dispH = Math.max(1, display != null ? display.getHeight() : 0);
            if (dispW <= 1 || dispH <= 1) {
                // The window is not laid out yet; the deferred re-apply below
                // restores the view once the display has its real size.
                return;
            }
            // Level-0 source pixel corners of the stored crop, mapped through
            // the source's own transform (which carries the unit scaling,
            // origin convention and stage position) into global coordinates.
            final double rx0 = Math.min(rect[ 0 ], rect[ 2 ]);
            final double ry0 = Math.min(rect[ 1 ], rect[ 3 ]);
            final double rx1 = Math.max(rect[ 0 ], rect[ 2 ]) + 1.0;
            final double ry1 = Math.max(rect[ 1 ], rect[ 3 ]) + 1.0;
            final net.imglib2.realtransform.AffineTransform3D sourceTransform =
                    new net.imglib2.realtransform.AffineTransform3D();
            session.sacs.get( 0 ).getSpimSource().getSourceTransform(0, 0, sourceTransform);
            final double[] topLeft = { rx0, ry0, Math.max(0, z) };
            final double[] bottomRight = { rx1, ry1, Math.max(0, z) };
            sourceTransform.apply(topLeft, topLeft);
            sourceTransform.apply(bottomRight, bottomRight);
            final double globalW = Math.abs(bottomRight[ 0 ] - topLeft[ 0 ]);
            final double globalH = Math.abs(bottomRight[ 1 ] - topLeft[ 1 ]);
            if (!(globalW > 1e-12) || !(globalH > 1e-12)) {
                return;
            }
            // Frame the rectangle: scale so it fits the display, center it.
            final double scale = Math.min(dispW / globalW, dispH / globalH);
            final double centerX = 0.5 * ( topLeft[ 0 ] + bottomRight[ 0 ] );
            final double centerY = 0.5 * ( topLeft[ 1 ] + bottomRight[ 1 ] );
            final double centerZ = 0.5 * ( topLeft[ 2 ] + bottomRight[ 2 ] );
            final net.imglib2.realtransform.AffineTransform3D viewerTransform =
                    new net.imglib2.realtransform.AffineTransform3D();
            viewerTransform.set(
                    scale, 0, 0, dispW / 2.0 - scale * centerX,
                    0, scale, 0, dispH / 2.0 - scale * centerY,
                    0, 0, scale, -scale * centerZ);
            // Apply to the LIVE viewer state: ViewerPanel.getState() returns a
            // detached copy, so writing the transform through it would silently
            // do nothing and the window would stay on the fit-whole-image view.
            session.viewer.state().setViewerTransform(viewerTransform);
            session.viewer.requestRepaint();
            log("OMERO BDV: restored the stored view (crop "
                    + ( int ) Math.round(rx1 - rx0) + "x" + ( int ) Math.round(ry1 - ry0)
                    + " px at " + ( int ) rx0 + "," + ( int ) ry0 + ").");
        } catch (Throwable ex) {
            log("OMERO BDV: could not restore the stored view: " + ex.getMessage());
        }
    }

    /** Small instructions overlay drawn on the viewer canvas. */
    private static void showHintOverlay(Session session) {
        if (session.viewer == null) {
            return;
        }
        BdvOverlay hint = new BdvOverlay() {
            @Override
            protected void draw(Graphics2D g) {
                g.setColor(new Color(0, 0, 0, 160));
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
                String text = "Pan/zoom to the area for this panel \u2014 ENTER: use view as panel, ESC: cancel";
                g.drawString(text, 12, g.getClipBounds() != null
                        ? g.getClipBounds().height - 12 : 20);
            }
        };
        BdvFunctions.showOverlay(hint, "FigSpace OMERO hint", BdvOptions.options()
                .addTo(session.stackSources.get( 0 ).getBdvHandle()));
    }

    private static void closeQuietly(Session session) {
        SwingUtilities.invokeLater(() -> {
            for (BdvStackSource< ? > source : session.stackSources) {
                try {
                    if (source != null) {
                        source.removeFromBdv();
                    }
                } catch (Throwable ignored) {
                    // Window may already be gone.
                }
            }
            try {
                if (!session.stackSources.isEmpty()) {
                    session.stackSources.get( 0 ).getBdvHandle().close();
                }
            } catch (Throwable ignored) {
                // Window may already be gone.
            }
        });
    }

    /** Fits the requested panel size to the screen, keeping the aspect ratio. */
    private static java.awt.Dimension displaySize(int width, int height) {
        Rectangle available = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getMaximumWindowBounds();
        double scale = Math.min(1.0, Math.min(
                MAX_DISPLAY_EDGE / (double) Math.max(1, width),
                MAX_DISPLAY_EDGE / (double) Math.max(1, height)));
        double maxWidth = Math.max(MIN_DISPLAY_EDGE, available.width - 80);
        double maxHeight = Math.max(MIN_DISPLAY_EDGE, available.height - 100);
        double w = Math.max(1, Math.round(width * scale));
        double h = Math.max(1, Math.round(height * scale));
        double fit = Math.min(1.0, Math.min(maxWidth / w, maxHeight / h));
        return new java.awt.Dimension(
                (int) Math.max(MIN_DISPLAY_EDGE, Math.round(w * fit)),
                (int) Math.max(MIN_DISPLAY_EDGE, Math.round(h * fit)));
    }

    private static void log(String message) {
        IJ.log(message);
    }

    /** Captures the visible view: source rectangle, level and channel state. */
    private static Outcome capture(Session session, OmeroTileReader reader, PixelsData pixels,
            int channelCount, int z, int t, int selectedChannel,
            int targetWidthPx, int targetHeightPx) {
        final bdv.viewer.ViewerPanel viewer = session.viewer;
        if (viewer == null) {
            return null;
        }
        final bdv.viewer.state.ViewerState state = viewer.getState();
        final int dispW = Math.max(1, viewer.getDisplayComponent().getWidth());
        final int dispH = Math.max(1, viewer.getDisplayComponent().getHeight());

        // Map the four screen corners to level-0 SOURCE pixel coordinates:
        // screen -> global (viewer transform) -> level-0 pixels (the source's
        // own transform, which carries the unit scaling (mm/px), origin
        // convention and flips). Using the source transform inverse avoids
        // any unit/offset mismatch between the BDV global space and pixels.
        final net.imglib2.realtransform.AffineTransform3D viewerTransform =
                new net.imglib2.realtransform.AffineTransform3D();
        state.getViewerTransform(viewerTransform);
        final net.imglib2.realtransform.AffineTransform3D screenToGlobal =
                viewerTransform.inverse();
        final SourceAndConverter< ? > sac0 = session.sacs.get( 0 );
        final net.imglib2.realtransform.AffineTransform3D sourceTransform =
                new net.imglib2.realtransform.AffineTransform3D();
        sac0.getSpimSource().getSourceTransform(0, 0, sourceTransform);
        final net.imglib2.realtransform.AffineTransform3D globalToSource =
                sourceTransform.inverse();
        final double[][] corners = { { 0, 0, 0 }, { dispW, 0, 0 }, { 0, dispH, 0 },
                { dispW, dispH, 0 } };
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (final double[] corner : corners) {
            screenToGlobal.apply(corner, corner);
            globalToSource.apply(corner, corner);
            minX = Math.min(minX, corner[ 0 ]);
            maxX = Math.max(maxX, corner[ 0 ]);
            minY = Math.min(minY, corner[ 1 ]);
            maxY = Math.max(maxY, corner[ 1 ]);
        }
        final int level0W = reader.getLevelWidth(0);
        final int level0H = reader.getLevelHeight(0);
        final int x0 = ( int ) Math.max(0, Math.min(level0W - 2, Math.floor(minX)));
        final int y0 = ( int ) Math.max(0, Math.min(level0H - 2, Math.floor(minY)));
        final int x1 = ( int ) Math.max(x0 + 2, Math.min(level0W, Math.ceil(maxX)));
        final int y1 = ( int ) Math.max(y0 + 2, Math.min(level0H, Math.ceil(maxY)));
        final int cropW = x1 - x0;
        final int cropH = y1 - y0;

        // Trim the captured rectangle to the panel aspect ratio: the BDV
        // window shows the fitted view with letterbox margins when the image
        // aspect differs, and its on-screen size is not guaranteed to match
        // the panel aspect exactly (screen clamps, manual resize). Trimming
        // centered keeps the panel content free of margins and distortion.
        int viewW = cropW;
        int viewH = cropH;
        if (targetWidthPx > 0 && targetHeightPx > 0) {
            final double targetAspect = ( double ) targetWidthPx / targetHeightPx;
            final double cropAspect = ( double ) cropW / cropH;
            if (cropAspect > targetAspect) {
                viewW = ( int ) Math.min(cropW, Math.max(2,
                        Math.round(cropH * targetAspect)));
            } else {
                viewH = ( int ) Math.min(cropH, Math.max(2,
                        Math.round(cropW / targetAspect)));
            }
        }
        final int viewX0 = ( int ) Math.max(0, Math.min(level0W - viewW,
                x0 + ( cropW - viewW ) / 2));
        final int viewY0 = ( int ) Math.max(0, Math.min(level0H - viewH,
                y0 + ( cropH - viewH ) / 2));
        final int viewX1 = viewX0 + viewW;
        final int viewY1 = viewY0 + viewH;

        final int level = OmeroTileReader.chooseRenderLevel(reader, viewW, viewH,
                targetWidthPx, targetHeightPx);

        // Axis-aligned rectangle in FigSpace viewfinder format: 4 corners in
        // viewfinder order TL, BL, BR, TR (the convention every FigSpace
        // consumer assumes — Source Region get/highlight solves its affine map
        // from these corners, and the scale bar reads the top edge length from
        // corners 0 -> 3).
        final double[] xVals = { viewX0, viewX0, viewX1 - 1.0, viewX1 - 1.0 };
        final double[] yVals = { viewY0, viewY1 - 1.0, viewY1 - 1.0, viewY0 };
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(IJ.d2s(xVals[ i ], 4)).append(',').append(IJ.d2s(yVals[ i ], 4));
        }

        // Per-channel display state read from the BDV converter setups.
        final ChannelDisplay[] channels = new ChannelDisplay[ channelCount ];
        for (int c = 0; c < channelCount && c < session.stackSources.size(); c++) {
            final BdvStackSource< ? > stack = session.stackSources.get( c );
            int color = 0xffffffff;
            double min = 0;
            double max = 1;
            boolean visible = true;
            try {
                visible = state.isSourceVisible(c);
                if (!stack.getConverterSetups().isEmpty()) {
                    final bdv.tools.brightness.ConverterSetup setup =
                            stack.getConverterSetups().get( 0 );
                    min = setup.getDisplayRangeMin();
                    max = setup.getDisplayRangeMax();
                    color = setup.getColor().get();
                }
            } catch (Throwable ignored) {
                // Best effort: defaults remain.
            }
            channels[ c ] = new ChannelDisplay(color, min, max, visible);
        }

        final BufferedImage image = OmeroTileReader.renderCrop(reader, channels, z, t,
                viewX0, viewY0, viewW, viewH, level, targetWidthPx, targetHeightPx);
        if (image == null) {
            log("OMERO BDV: could not render the captured view.");
            return null;
        }
        final int channel = Math.max(0, Math.min(channelCount - 1, selectedChannel));
        log("OMERO BDV: confirmed crop " + viewW + "x" + viewH + " px at level " + level
                + " (" + viewX0 + "," + viewY0 + ").");
        return new Outcome(image, sb.toString(), xVals, yVals, z, t, channel, level, channels);
    }
}
