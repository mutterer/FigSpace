package org.figspace;

import ij.IJ;

import java.util.ArrayList;
import java.util.List;

import omero.api.RawPixelsStorePrx;
import omero.gateway.Gateway;
import omero.gateway.SecurityContext;
import omero.gateway.exception.DSOutOfServiceException;
import omero.gateway.model.PixelsData;
import omero.api.RenderingEnginePrx;
import omero.gateway.rnd.DataSink;
import omero.gateway.rnd.Plane2D;
import omero.romio.PlaneDef;
import omero.romio.RegionDef;

/**
 * Region/tile reader for OMERO pixels with pyramid (resolution level) support.
 *
 * Backs the BigDataViewer panel mode: images are read as tiles on demand (never
 * whole planes) at the resolution level requested by the caller. Each fetching
 * thread gets its own {@link DataSink} (a bound {@link RawPixelsStorePrx}), so
 * concurrent tile requests do not race on the store's resolution-level state.
 *
 * Tile requests are chunked to the server tile size (the store rejects larger
 * requests), and regions are clipped to the image bounds; outside pixels read 0.
 */
final class OmeroTileReader {

    /**
     * Upper bound (in pixels) for a single-channel region fetch: larger regions
     * are subsampled with a stride, so deep zoom-outs of images with a shallow
     * or missing server pyramid cannot exhaust the heap.
     */
    private static final int MAX_FETCH_PIXELS = 4_000_000;

    /** Per-thread sink plus the resolution level it is currently bound to. */
    private static final class SinkRef {
        final DataSink sink;
        int level = -1;

        SinkRef(DataSink sink) {
            this.sink = sink;
        }
    }

    private final Gateway gateway;
    private final SecurityContext context;
    private final PixelsData pixels;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final int sizeT;
    private final int sizeC;
    private final int tileW;
    private final int tileH;
    private final int levelCount;
    /** Pyramid dimensions, FINEST first (level 0 = full resolution). */
    private final long[] levelWidths;
    private final long[] levelHeights;
    /** RawPixelsStore resolution level for each finest-first level index. */
    private final int[] storeLevels;

    private int failureCount;
    private boolean tileFailuresLogged;
    private RenderingEnginePrx engine;
    private double[] channelLower;
    private double[] channelUpper;
    private RawPixelsStorePrx metaStore;
    private final List<DataSink> sinks = new ArrayList<>();
    private final ThreadLocal<SinkRef> sinkCache;
    private boolean closed;

    OmeroTileReader(Gateway gateway, SecurityContext context, PixelsData pixels) throws Exception {
        this.gateway = gateway;
        this.context = context;
        this.pixels = pixels;
        this.sizeX = Math.max(1, pixels.getSizeX());
        this.sizeY = Math.max(1, pixels.getSizeY());
        this.sizeZ = Math.max(1, pixels.getSizeZ());
        this.sizeT = Math.max(1, pixels.getSizeT());
        this.sizeC = Math.max(1, pixels.getSizeC());
        this.metaStore = gateway.getPixelsStore(context);
        this.metaStore.setPixelsId(pixels.getId(), false);
        int levels;
        long[] widths;
        long[] heights;
        int[] storeLevelOf;
        try {
            levels = Math.max(1, metaStore.getResolutionLevels());
            final LevelTable table = buildLevelTable(metaStore, levels, sizeX, sizeY);
            widths = table.widths;
            heights = table.heights;
            storeLevelOf = table.storeLevels;
        } catch (Throwable ex) {
            // No pyramid support on this server/image: fall back to one level.
            levels = 1;
            widths = new long[] { sizeX };
            heights = new long[] { sizeY };
            storeLevelOf = new int[] { 0 };
        }
        this.levelCount = levels;
        this.levelWidths = widths;
        this.levelHeights = heights;
        this.storeLevels = storeLevelOf;
        if (levelCount > 1) {
            final StringBuilder levelSummary = new StringBuilder();
            for (int i = 0; i < levelCount; i++) {
                if (i > 0) {
                    levelSummary.append(", ");
                }
                levelSummary.append(getLevelWidth(i)).append("x").append(getLevelHeight(i))
                        .append(" (store level ").append(storeLevels[ i ]).append(")");
            }
            log("OMERO tile reader: pyramid levels, finest first: " + levelSummary + ".");
        }
        int tw = 1024;
        int th = 1024;
        try {
            int[] ts = metaStore.getTileSize();
            if (ts != null && ts.length >= 2 && ts[0] > 0 && ts[1] > 0) {
                tw = ts[0];
                th = ts[1];
            }
        } catch (Throwable ignored) {
            // Keep the 1024x1024 default.
        }
        this.tileW = tw;
        this.tileH = th;
        this.sinkCache = ThreadLocal.withInitial(this::createSink);
    }

    /** Per-level dimensions and the RawPixelsStore level each one maps to. */
    private static final class LevelTable {
        final long[] widths;
        final long[] heights;
        final int[] storeLevels;

        LevelTable(long[] widths, long[] heights, int[] storeLevels) {
            this.widths = widths;
            this.heights = heights;
            this.storeLevels = storeLevels;
        }
    }

    /**
     * Builds the pyramid level table, finest level first. Levels are measured
     * on the store itself (setResolutionLevel + getRowSize/getPlaneSize) so the
     * table is independent of the getResolutionDescriptions() ordering; the
     * descriptions are only used as a fallback. Store levels are coarsest-first
     * (RawPixelsStore convention), so each finest-first entry remembers the
     * store level its data must be read from.
     */
    private static LevelTable buildLevelTable(RawPixelsStorePrx metaStore, int levels,
            int sizeX, int sizeY) {
        if (levels <= 1) {
            return new LevelTable(new long[] { sizeX }, new long[] { sizeY }, new int[] { 0 });
        }
        final long[] widths = new long[levels];
        final long[] heights = new long[levels];
        boolean measured = true;
        try {
            final int byteWidth = Math.max(1, metaStore.getByteWidth());
            for (int storeLevel = 0; storeLevel < levels; storeLevel++) {
                metaStore.setResolutionLevel(storeLevel);
                final long rowBytes = metaStore.getRowSize();
                final long planeBytes = metaStore.getPlaneSize();
                if (rowBytes <= 0 || planeBytes < rowBytes || rowBytes % byteWidth != 0) {
                    measured = false;
                    break;
                }
                widths[storeLevel] = rowBytes / byteWidth;
                heights[storeLevel] = planeBytes / rowBytes;
                if (widths[storeLevel] <= 0 || heights[storeLevel] <= 0) {
                    measured = false;
                    break;
                }
            }
        } catch (Throwable ex) {
            measured = false;
        }
        if (measured) {
            // Sort finest-first (descending width) and remember the store level
            // each entry came from.
            final Integer[] order = new Integer[levels];
            for (int i = 0; i < levels; i++) {
                order[ i ] = i;
            }
            java.util.Arrays.sort(order, (a, b) -> {
                final int byWidth = Long.compare(widths[ b ], widths[ a ]);
                return byWidth != 0 ? byWidth : Long.compare(heights[ b ], heights[ a ]);
            });
            final long[] sortedWidths = new long[levels];
            final long[] sortedHeights = new long[levels];
            final int[] sortedStore = new int[levels];
            for (int i = 0; i < levels; i++) {
                sortedWidths[ i ] = widths[ order[ i ] ];
                sortedHeights[ i ] = heights[ order[ i ] ];
                sortedStore[ i ] = order[ i ];
            }
            if (sortedWidths[0] != sizeX || sortedHeights[0] != sizeY) {
                log("OMERO tile reader: measured finest pyramid level " + sortedWidths[0] + "x"
                        + sortedHeights[0] + " differs from the image size " + sizeX + "x"
                        + sizeY + "; using the image size for level 0.");
                sortedWidths[0] = sizeX;
                sortedHeights[0] = sizeY;
            }
            return new LevelTable(sortedWidths, sortedHeights, sortedStore);
        }
        // Fall back to the resolution descriptions, then to halved sizes.
        final int[] storeLevelOf = new int[levels];
        try {
            final omero.api.ResolutionDescription[] desc = metaStore.getResolutionDescriptions();
            if (desc != null && desc.length == levels) {
                for (int i = 0; i < levels; i++) {
                    widths[ i ] = desc[ i ] != null && desc[ i ].sizeX > 0
                            ? desc[ i ].sizeX : Math.max(1, sizeX >> i);
                    heights[ i ] = desc[ i ] != null && desc[ i ].sizeY > 0
                            ? desc[ i ].sizeY : Math.max(1, sizeY >> i);
                }
                // The finest level must be the full-resolution plane; when the
                // list comes back coarsest-first, flip it so index 0 always is
                // the full resolution.
                if (widths[0] < widths[levels - 1]) {
                    final long[] flippedWidths = new long[levels];
                    final long[] flippedHeights = new long[levels];
                    for (int i = 0; i < levels; i++) {
                        flippedWidths[ i ] = widths[ levels - 1 - i ];
                        flippedHeights[ i ] = heights[ levels - 1 - i ];
                    }
                    System.arraycopy(flippedWidths, 0, widths, 0, levels);
                    System.arraycopy(flippedHeights, 0, heights, 0, levels);
                }
            } else {
                for (int i = 0; i < levels; i++) {
                    widths[ i ] = Math.max(1, sizeX >> i);
                    heights[ i ] = Math.max(1, sizeY >> i);
                }
            }
        } catch (Throwable ex) {
            for (int i = 0; i < levels; i++) {
                widths[ i ] = Math.max(1, sizeX >> i);
                heights[ i ] = Math.max(1, sizeY >> i);
            }
        }
        // Without per-level measurements the store levels are assumed to be
        // coarsest-first: finest-first index i maps to store level n-1-i.
        for (int i = 0; i < levels; i++) {
            storeLevelOf[ i ] = levels - 1 - i;
        }
        return new LevelTable(widths, heights, storeLevelOf);
    }

    private synchronized SinkRef createSink() {
        try {
            SinkRef ref = new SinkRef(new DataSink(context, pixels, gateway));
            sinks.add(ref.sink);
            return ref;
        } catch (DSOutOfServiceException ex) {
            log("OMERO tile reader: could not open a data sink: " + ex.getMessage());
            return null;
        }
    }

    int getLevelCount() {
        return levelCount;
    }

    int getLevelWidth(int level) {
        return (int) levelWidths[clampLevel(level)];
    }

    int getLevelHeight(int level) {
        return (int) levelHeights[clampLevel(level)];
    }

    int getTileWidth() {
        return tileW;
    }

    int getTileHeight() {
        return tileH;
    }

    int getSizeZ() {
        return sizeZ;
    }

    int getSizeT() {
        return sizeT;
    }

    private int clampLevel(int level) {
        return Math.max(0, Math.min(levelCount - 1, level));
    }

    /** RawPixelsStore resolution level (coarsest-first) for a table index. */
    private int storeLevel(int level) {
        return storeLevels[clampLevel(level)];
    }

    /**
     * Reads a rectangular region of one channel/plane at the given pyramid
     * level as raw (unnormalized) sample values in row-major order
     * (index = y * w + x). Pixels outside the image bounds read as 0.
     */
    double[] readRegion(int level, int z, int t, int c, int x, int y, int w, int h) {
        return readRegion(level, z, t, c, x, y, w, h, 1);
    }

    /**
     * Reads a rectangular region of one channel/plane at the given pyramid
     * level with a sampling stride: only every stride-th pixel of the region
     * (relative to the region origin) is stored, so deep zoom-outs of images
     * with a shallow or missing server pyramid cannot exhaust the heap. The
     * output is ceil(w/stride) x ceil(h/stride) samples, row-major. Pixels
     * outside the image bounds read as 0.
     */
    double[] readRegion(int level, int z, int t, int c, int x, int y, int w, int h, int stride) {
        final int step = Math.max(1, stride);
        final int outW = Math.max(1, (w + step - 1) / step);
        final int outH = Math.max(1, (h + step - 1) / step);
        final int lvl = clampLevel(level);
        final int lw = getLevelWidth(lvl);
        final int lh = getLevelHeight(lvl);
        final int x0 = Math.max(0, x);
        final int y0 = Math.max(0, y);
        final int x1 = Math.min(lw, x + w);
        final int y1 = Math.min(lh, y + h);
        final double[] out = new double[outW * outH];
        if (w <= 0 || h <= 0 || x1 <= x0 || y1 <= y0) {
            return out;
        }
        final SinkRef ref = sinkCache.get();
        if (ref == null) {
            return out;
        }
        try {
            if (ref.level != lvl) {
                // The level table is finest-first; ref.sink must be bound to
                // the matching RawPixelsStore level (coarsest-first).
                ref.sink.setResolutionLevel(storeLevel(lvl));
                ref.level = lvl;
            }
            // Assemble the region from server-size tiles.
            for (int ty = y0; ty < y1; ty += tileH) {
                final int th = Math.min(tileH, y1 - ty);
                for (int tx = x0; tx < x1; tx += tileW) {
                    final int tw = Math.min(tileW, x1 - tx);
                    // DataSink.getTile signature is (z, t, c, x, y, w, h): it
                    // forwards to RawPixelsStorePrx.getTile(z, c, t, x, y, w, h).
                    final Plane2D tile = ref.sink.getTile(
                            clampIndex(z, sizeZ), clampIndex(t, sizeT), clampIndex(c, sizeC),
                            tx, ty, tw, th);
                    if (tile == null) {
                        continue;
                    }
                    final double[][] values = tile.getPixelValues();
                    if (values == null) {
                        continue;
                    }
                    // Plane2D exposes TILE-relative values[x][y] (x < tw,
                    // y < th); the region buffer is row-major and only holds
                    // every step-th pixel of the region grid.
                    for (int yy = 0; yy < th; yy++) {
                        final int relY = ty + yy - y;
                        if (relY < 0 || relY % step != 0) {
                            continue;
                        }
                        final int outRow = (relY / step) * outW;
                        for (int xx = 0; xx < tw; xx++) {
                            final int relX = tx + xx - x;
                            if (relX < 0 || relX % step != 0) {
                                continue;
                            }
                            out[outRow + relX / step] =
                                    (values.length > xx && values[xx].length > yy)
                                            ? values[xx][yy]
                                            : 0.0;
                        }
                    }
                }
            }
        } catch (Throwable ex) {
            failureCount++;
            // Log the first few failures with the full server-side cause chain:
            // the gateway wraps the real reason (e.g. pyramid not materialized)
            // in nested exceptions.
            if (failureCount <= 3 || failureCount % 200 == 0) {
                final StringBuilder message = new StringBuilder("region fetch failed: "
                        + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                Throwable cause = ex.getCause();
                int depth = 0;
                while (cause != null && depth < 5) {
                    message.append(" <- ").append(cause.getClass().getSimpleName())
                            .append(": ").append(cause.getMessage());
                    cause = cause.getCause();
                    depth++;
                }
                log("OMERO tile reader: " + message);
            }
            // The server's raw getTile path is failing (InternalException):
            // fall back to the RenderingEngine, which reads the pyramid through
            // a different server subsystem and works for these images. The
            // fallback renders the whole clamped region in one call.
            if (renderRegionFallback(lvl, clampIndex(z, sizeZ), clampIndex(t, sizeT),
                    clampIndex(c, sizeC), x0, y0, x1 - x0, y1 - y0,
                    x0 - x, y0 - y, outW, step, out)) {
                return out;
            }
        }
        return out;
    }

    /** Lazily binds the rendering engine and reads the pixel-type bounds. */
    private synchronized boolean ensureEngine() {
        if (engine != null) {
            return true;
        }
        try {
            engine = gateway.getRenderingService(context, pixels.getId());
            engine.lookupPixels(pixels.getId());
            if (!engine.lookupRenderingDef(pixels.getId())) {
                log("OMERO tile reader: no rendering definition for this image.");
                return false;
            }
            engine.load();
            channelLower = new double[sizeC];
            channelUpper = new double[sizeC];
            for (int c = 0; c < sizeC; c++) {
                channelLower[ c ] = engine.getPixelsTypeLowerBound(c);
                channelUpper[ c ] = engine.getPixelsTypeUpperBound(c);
            }
            return true;
        } catch (Throwable ex) {
            log("OMERO tile reader: could not bind the rendering engine: "
                    + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            engine = null;
            return false;
        }
    }

    /**
     * Renders one region of one channel through the RenderingEngine with a
     * full-range display window, so the returned values are the raw sample
     * values normalized to the pixel type range. The region is written into
     * {@code out} (which holds the strided region grid: outW samples per row,
     * every {@code stride}-th pixel of the region). Returns false when this
     * fallback is unavailable or fails.
     */
    private synchronized boolean renderRegionFallback(int level, int z, int t, int c,
            int rx, int ry, int rw, int rh, int offsetX, int offsetY, int outWidth,
            int stride, double[] out) {
        final int step = Math.max(1, stride);
        if (!ensureEngine() || rw <= 0 || rh <= 0) {
            return false;
        }
        try {
            engine.setResolutionLevel(storeLevel(clampLevel(level)));
            for (int c2 = 0; c2 < sizeC; c2++) {
                engine.setActive(c2, c2 == c);
            }
            engine.setChannelWindow(c, channelLower[ c ], channelUpper[ c ]);
            // Render the region in horizontal strips: a single render call
            // with a huge region (deep zoom-out of an image with a shallow or
            // missing pyramid) overflows the server's int-sized pixel buffer
            // ("Converting Long ... to Integer is an overflow").
            final int stripRows = Math.max(1, ( int ) ( 64_000_000L / Math.max(1, rw) ));
            final double lower = channelLower[ c ];
            final double span = Math.max(1e-12, channelUpper[ c ] - lower);
            for (int stripY = 0; stripY < rh; stripY += stripRows) {
                final int rows = Math.min(stripRows, rh - stripY);
                final PlaneDef def = new PlaneDef();
                def.slice = 0; // XY plane
                def.z = clampIndex(z, sizeZ);
                def.t = clampIndex(t, sizeT);
                def.region = new RegionDef(rx, ry + stripY, rw, rows);
                def.stride = 1;
                final int[] packed = engine.renderAsPackedInt(def);
                if (packed == null || packed.length < rw * rows) {
                    return false;
                }
                for (int yy = 0; yy < rows; yy++) {
                    final int relY = offsetY + stripY + yy;
                    if (relY % step != 0) {
                        continue;
                    }
                    final int outRow = ( relY / step ) * outWidth;
                    final int srcRow = yy * rw;
                    for (int xx = 0; xx < rw; xx++) {
                        final int relX = offsetX + xx;
                        if (relX % step != 0) {
                            continue;
                        }
                        final int argb = packed[ srcRow + xx ];
                        // Single active channel rendered white: red = intensity.
                        final int intensity = ( argb >>> 16 ) & 0xff;
                        out[ outRow + relX / step ] = lower + ( intensity / 255.0 ) * span;
                    }
                }
            }
            if (!tileFailuresLogged) {
                log("OMERO tile reader: getTile is failing server-side; "
                        + "tiles are served through the RenderingEngine instead.");
                tileFailuresLogged = true;
            }
            return true;
        } catch (Throwable ex) {
            if (failureCount <= 3 || failureCount % 200 == 0) {
                log("OMERO tile reader: rendering-engine fallback failed: "
                        + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
            return false;
        }
    }

    private int clampIndex(int v, int size) {
        return Math.max(0, Math.min(size - 1, v));
    }

    synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (DataSink sink : sinks) {
            try {
                sink.close();
            } catch (Throwable ignored) {
                // Never propagate sink close failures.
            }
        }
        sinks.clear();
        if (metaStore != null) {
            try {
                metaStore.close();
            } catch (Throwable ignored) {
                // The gateway disconnect releases the session anyway.
            }
            metaStore = null;
        }
    }

    private static void log(String message) {
        IJ.log(message);
    }

    /**
     * Deterministic render level for a crop: use the coarsest level that still
     * holds at least twice the panel's pixel count (so re-renders reproduce the
     * same level without extra stored state).
     */
    static int chooseRenderLevel(OmeroTileReader reader, int cropW, int cropH,
            int targetWidthPx, int targetHeightPx) {
        final int maxLevel = reader.getLevelCount() - 1;
        double cropPx = ( double ) Math.max(1, cropW) * Math.max(1, cropH);
        final double targetPx = ( double ) Math.max(1, targetWidthPx) * Math.max(1, targetHeightPx);
        int level = 0;
        while (level < maxLevel && cropPx / 4.0 >= targetPx * 2.0) {
            cropPx /= 4.0;
            level++;
        }
        return level;
    }

    /**
     * Renders a panel image from OMERO tiles: the crop is fetched at the given
     * pyramid level for every visible channel, normalized with its display
     * window, colored with its color ramp, composited, and scaled to the panel.
     * When the fetched region would exceed {@link #MAX_FETCH_PIXELS} (shallow
     * or missing server pyramid under a deep zoom-out), it is subsampled with a
     * stride so the fetch stays bounded.
     */
    static java.awt.image.BufferedImage renderCrop(OmeroTileReader reader, OmeroBdvViewer.ChannelDisplay[] channels,
            int z, int t, int cropX, int cropY, int cropW, int cropH,
            int level, int targetWidthPx, int targetHeightPx) {
        try {
            final double downsample = ( double ) reader.getLevelWidth( 0 )
                    / Math.max( 1, reader.getLevelWidth( level ) );
            final int lw = reader.getLevelWidth( level );
            final int lh = reader.getLevelHeight( level );
            final int lx = ( int ) Math.max( 0, Math.min( lw - 1, Math.floor( cropX / downsample ) ) );
            final int ly = ( int ) Math.max( 0, Math.min( lh - 1, Math.floor( cropY / downsample ) ) );
            final int lwid = Math.max( 1, ( int ) Math.min( lw - lx, Math.ceil( cropW / downsample ) ) );
            final int lhei = Math.max( 1, ( int ) Math.min( lh - ly, Math.ceil( cropH / downsample ) ) );

            // Keep each channel fetch bounded: sample the region grid with a
            // stride when the level image is much larger than the panel.
            final double fetchPixels = ( double ) lwid * lhei;
            final int step = Math.max( 1, ( int ) Math.ceil(
                    Math.sqrt( fetchPixels / MAX_FETCH_PIXELS ) ) );
            final int swid = Math.max( 1, ( lwid + step - 1 ) / step );
            final int shei = Math.max( 1, ( lhei + step - 1 ) / step );

            final int[] reds = new int[ swid * shei ];
            final int[] greens = new int[ swid * shei ];
            final int[] blues = new int[ swid * shei ];
            boolean any = false;
            int firstColor = 0xffffffff;
            double firstMin = 0, firstMax = 1;
            for ( int c = 0; c < channels.length; c++ ) {
                final OmeroBdvViewer.ChannelDisplay cd = channels[ c ];
                if ( cd == null ) {
                    continue;
                }
                if ( c == 0 ) {
                    firstColor = cd.color;
                    firstMin = cd.min;
                    firstMax = cd.max;
                }
                if ( !cd.visible ) {
                    continue;
                }
                final double[] region = reader.readRegion( level, z, t, c, lx, ly, lwid, lhei, step );
                double lo = cd.min;
                double hi = cd.max;
                if ( !Double.isFinite( lo ) || !Double.isFinite( hi ) || hi <= lo ) {
                    lo = 0;
                    hi = 1;
                }
                final int color = cd.color;
                final int cr = ( color >>> 16 ) & 0xff;
                final int cg = ( color >>> 8 ) & 0xff;
                final int cb = color & 0xff;
                final double scale = 255.0 / Math.max( 1e-12, hi - lo );
                any = true;
                for ( int i = 0; i < region.length; i++ ) {
                    final int value = ( int ) Math.max( 0, Math.min( 255,
                            Math.round( ( region[ i ] - lo ) * scale ) ) );
                    reds[ i ] = Math.min( 255, reds[ i ] + value * cr / 255 );
                    greens[ i ] = Math.min( 255, greens[ i ] + value * cg / 255 );
                    blues[ i ] = Math.min( 255, blues[ i ] + value * cb / 255 );
                }
            }
            if ( !any ) {
                final double[] region = reader.readRegion( level, z, t, 0, lx, ly, lwid, lhei, step );
                double lo = firstMin;
                double hi = firstMax;
                if ( !Double.isFinite( lo ) || !Double.isFinite( hi ) || hi <= lo ) {
                    lo = 0;
                    hi = 1;
                }
                final int cr = ( firstColor >>> 16 ) & 0xff;
                final int cg = ( firstColor >>> 8 ) & 0xff;
                final int cb = firstColor & 0xff;
                final double scale = 255.0 / Math.max( 1e-12, hi - lo );
                for ( int i = 0; i < region.length; i++ ) {
                    final int value = ( int ) Math.max( 0, Math.min( 255,
                            Math.round( ( region[ i ] - lo ) * scale ) ) );
                    reds[ i ] = value * cr / 255;
                    greens[ i ] = value * cg / 255;
                    blues[ i ] = value * cb / 255;
                }
            }
            final int[] packed = new int[ swid * shei ];
            for ( int i = 0; i < packed.length; i++ ) {
                packed[ i ] = 0xFF000000 | ( reds[ i ] << 16 ) | ( greens[ i ] << 8 ) | blues[ i ];
            }
            final ij.process.ColorProcessor processor =
                    new ij.process.ColorProcessor( swid, shei, packed );
            final java.awt.image.BufferedImage crop = processor.getBufferedImage();
            if ( targetWidthPx <= 0 || targetHeightPx <= 0
                    || ( targetWidthPx == swid && targetHeightPx == shei ) ) {
                return crop;
            }
            final java.awt.image.BufferedImage outimg = new java.awt.image.BufferedImage(
                    Math.max( 1, targetWidthPx ), Math.max( 1, targetHeightPx ),
                    java.awt.image.BufferedImage.TYPE_INT_RGB );
            final java.awt.Graphics2D g = outimg.createGraphics();
            g.setRenderingHint( java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR );
            g.drawImage( crop, 0, 0, outimg.getWidth(), outimg.getHeight(), null );
            g.dispose();
            return outimg;
        } catch ( Throwable ex ) {
            log( "OMERO tile reader: crop render failed: " + ex.getMessage() );
            return null;
        }
    }
}
