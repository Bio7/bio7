/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/
package com.eco.bio7.geo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;

import ij.ImagePlus;
import ij.ImageStack;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.DoubleProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.LUT;
import ij.process.ShortProcessor;

/**
 * A raster of GDAL as multi-resolution pyramid: level 0 is the full resolution,
 * the further levels are the overviews of the file (and halvings of the coarsest
 * one down to about 1024 pixels if there are few or none: GDAL reads them from
 * the finest data it has). The levels are read in tiles of {@value #TILE}
 * pixels, cached (least recently used first out). Each thread reads with its
 * own dataset (a GDAL dataset must not be used by two threads at once).
 * <p>
 * The pixels of all levels have the type of the image: 8 bit (Byte), 16 bit
 * (UInt16), RGB (three Byte bands Red, Green, Blue) or 32 bit (the other types,
 * no data as NaN).
 */
final class GeoPyramid implements AutoCloseable {

	/** The level 0 pixels per pixel of the image ("fx fy"; images read from a part or a level of a raster). */
	static final String DOWNSAMPLE = "GDAL.Downsample";

	static final int TILE = 512;

	/** A tile of a level: its position and size (pixels of the level) and its pixels (byte[], short[], int[] RGB or float[]). */
	record Tile(int x, int y, int width, int height, Object pixels) {
	}

	private record Key(int level, int band, int tx, int ty) {
	}

	final String path;
	final int width, height, bands, bitDepth;
	final boolean rgb;
	/* The number of overviews of the file */
	final int overviews;
	final Double noData;
	final int[] colorTable;
	final double[] geoTransform;
	final String projection;
	private final int[] levelWidth, levelHeight;

	private final List<GdalDataset> opened = Collections.synchronizedList(new ArrayList<>());
	private final ThreadLocal<GdalDataset> local = new ThreadLocal<>();
	private final Map<Key, Tile> cache = new LinkedHashMap<>(256, 0.75f, true);
	private final long maxBytes;
	private long bytes;
	private volatile boolean closed;

	private GeoPyramid(String path, GdalDataset ds) {
		this.path = path;
		width = ds.width();
		height = ds.height();
		rgb = isRgb(ds);
		bands = rgb ? 3 : ds.bandCount();
		GdalBand b = ds.band(1);
		GdalDataType t = b.dataType();
		bitDepth = rgb ? 24 : t == GdalDataType.BYTE ? 8 : t == GdalDataType.UINT16 ? 16 : GdalImageJ.wide(b) ? 64 : 32;
		noData = b.noData();
		colorTable = bitDepth == 8 ? b.colorTable() : null;
		geoTransform = ds.geoTransform();
		projection = ds.projection();
		/* The levels: the overviews (getting smaller), then halvings to about 1024 pixels */
		List<int[]> levels = new ArrayList<>();
		levels.add(new int[] { width, height });
		int n = b.overviewCount();
		for (int i = 0; i < n; i++) {
			int[] s = b.overviewSize(i);
			int[] last = levels.get(levels.size() - 1);
			if (s[0] > 0 && s[1] > 0 && s[0] < last[0]) {
				levels.add(s);
			}
		}
		overviews = levels.size() - 1;
		while (true) {
			int[] last = levels.get(levels.size() - 1);
			if (Math.max(last[0], last[1]) <= 1024) {
				break;
			}
			levels.add(new int[] { Math.max(1, (last[0] + 1) / 2), Math.max(1, (last[1] + 1) / 2) });
		}
		levelWidth = new int[levels.size()];
		levelHeight = new int[levels.size()];
		for (int i = 0; i < levels.size(); i++) {
			levelWidth[i] = levels.get(i)[0];
			levelHeight[i] = levels.get(i)[1];
		}
		maxBytes = Math.max(64L << 20, Runtime.getRuntime().maxMemory() / 8);
	}

	/** Opens a raster (its size, type and levels; the pixels are read when needed). */
	static GeoPyramid open(String path) {
		try (GdalDataset ds = Gdal.open(path)) {
			if (ds.bandCount() == 0) {
				throw new com.eco.bio7.gdal.GdalException("The file has no raster (a vector file?): " + path);
			}
			return new GeoPyramid(path, ds);
		}
	}

	int levelCount() {
		return levelWidth.length;
	}

	int width(int level) {
		return levelWidth[level];
	}

	int height(int level) {
		return levelHeight[level];
	}

	/** Level 0 pixels per pixel of a level along x (or y). */
	double ratio(int level, boolean x) {
		return x ? (double) width / levelWidth[level] : (double) height / levelHeight[level];
	}

	/** The bytes of one band of a level in memory (RGB: the whole image). */
	long bytes(int level) {
		return (long) levelWidth[level] * levelHeight[level] * (bitDepth == 8 ? 1 : bitDepth == 16 ? 2 : bitDepth == 64 ? 8 : 4);
	}

	/** The bytes of a level as image (all bands). */
	long imageBytes(int level) {
		return bytes(level) * (rgb ? 1 : bands);
	}

	/** The number of slices of the image (the bands; RGB one). */
	int slices() {
		return rgb ? 1 : bands;
	}

	/* ---------------- Tiles ---------------- */

	int tilesX(int level) {
		return (levelWidth[level] + TILE - 1) / TILE;
	}

	int tilesY(int level) {
		return (levelHeight[level] + TILE - 1) / TILE;
	}

	/** A tile from the cache, null if it is not loaded. */
	Tile cached(int level, int band, int tx, int ty) {
		synchronized (cache) {
			return cache.get(new Key(level, rgb ? 1 : band, tx, ty));
		}
	}

	/** Reads a tile (with the dataset of the thread) and caches it. */
	Tile read(int level, int band, int tx, int ty) {
		Tile t = cached(level, band, tx, ty);
		if (t != null) {
			return t;
		}
		if (closed) {
			throw new IllegalStateException("The pyramid is closed: " + path);
		}
		int x = tx * TILE, y = ty * TILE;
		int w = Math.min(TILE, levelWidth[level] - x), h = Math.min(TILE, levelHeight[level] - y);
		t = new Tile(x, y, w, h, region(dataset(), level, band, x, y, w, h));
		synchronized (cache) {
			Key k = new Key(level, rgb ? 1 : band, tx, ty);
			if (cache.put(k, t) == null) {
				bytes += (long) w * h * (bitDepth == 8 ? 1 : bitDepth == 16 ? 2 : bitDepth == 64 ? 8 : 4);
			}
			var it = cache.entrySet().iterator();
			while (bytes > maxBytes && it.hasNext()) {
				Map.Entry<Key, Tile> e = it.next();
				if (e.getKey().equals(k)) {
					break;
				}
				bytes -= (long) e.getValue().width * e.getValue().height * (bitDepth == 8 ? 1 : bitDepth == 16 ? 2 : bitDepth == 64 ? 8 : 4);
				it.remove();
			}
		}
		return t;
	}

	void clearCache() {
		synchronized (cache) {
			cache.clear();
			bytes = 0;
		}
	}

	private GdalDataset dataset() {
		GdalDataset ds = local.get();
		if (ds == null || ds.isClosed()) {
			ds = Gdal.open(path);
			local.set(ds);
			opened.add(ds);
		}
		return ds;
	}

	/**
	 * Closes the datasets of the threads: call it when no thread reads anymore
	 * (the loader of the view has stopped).
	 */
	@Override
	public void close() {
		closed = true;
		synchronized (opened) {
			for (GdalDataset ds : opened) {
				ds.close();
			}
			opened.clear();
		}
		clearCache();
	}

	/* ---------------- Reading ---------------- */

	/**
	 * The pixels of a region of a level (x, y, w, h: pixels of the level) of a band
	 * (1-based; RGB: the three bands) read from the dataset: byte[], short[], int[]
	 * (RGB), float[] or double[] (64 bit; no data as NaN).
	 */
	Object region(GdalDataset ds, int level, int band, int x, int y, int w, int h) {
		/* The window of level 0 */
		double fx = ratio(level, true), fy = ratio(level, false);
		int x0 = (int) Math.round(x * fx), y0 = (int) Math.round(y * fy);
		int x1 = Math.min(width, (int) Math.round((x + w) * fx)), y1 = Math.min(height, (int) Math.round((y + h) * fy));
		int ww = Math.max(1, x1 - x0), wh = Math.max(1, y1 - y0);
		return pixels(ds, band, x0, y0, ww, wh, w, h);
	}

	/** The pixels of a window of level 0 (x, y, w, h) resampled to bw x bh (GDAL uses the overviews). */
	Object pixels(GdalDataset ds, int band, int x, int y, int w, int h, int bw, int bh) {
		if (rgb) {
			byte[] r = ds.band(1).readBytes(x, y, w, h, bw, bh), g = ds.band(2).readBytes(x, y, w, h, bw, bh), b = ds.band(3).readBytes(x, y, w, h, bw, bh);
			int[] px = new int[bw * bh];
			for (int i = 0; i < px.length; i++) {
				px[i] = 0xff000000 | (r[i] & 0xff) << 16 | (g[i] & 0xff) << 8 | (b[i] & 0xff);
			}
			return px;
		}
		GdalBand b = ds.band(band);
		if (bitDepth == 8) {
			return b.readBytes(x, y, w, h, bw, bh);
		}
		if (bitDepth == 16) {
			return b.readShorts(x, y, w, h, bw, bh);
		}
		if (bitDepth == 64) {
			double[] d = b.readDoubles(x, y, w, h, bw, bh);
			Double nd = b.noData();
			if (nd != null) {
				for (int i = 0; i < d.length; i++) {
					if (d[i] == nd) {
						d[i] = Double.NaN;
					}
				}
			}
			return d;
		}
		float[] f = b.readFloats(x, y, w, h, bw, bh);
		Double nd = b.noData();
		if (nd != null) {
			float v = nd.floatValue();
			for (int i = 0; i < f.length; i++) {
				if (f[i] == v) {
					f[i] = Float.NaN;
				}
			}
		}
		return f;
	}

	/** A processor of the type of the pyramid with the pixels. */
	ImageProcessor processor(int w, int h, Object pixels) {
		ImageProcessor ip = switch (bitDepth) {
			case 8 -> new ByteProcessor(w, h, (byte[]) pixels);
			case 16 -> new ShortProcessor(w, h, (short[]) pixels, null);
			case 24 -> new ColorProcessor(w, h, (int[]) pixels);
			case 64 -> new DoubleProcessor(w, h, (double[]) pixels);
			default -> new FloatProcessor(w, h, (float[]) pixels);
		};
		if (colorTable != null) {
			ip.setLut(lut(colorTable));
		}
		return ip;
	}

	/** An empty processor of the type of the pyramid. */
	ImageProcessor processor(int w, int h) {
		return switch (bitDepth) {
			case 8 -> new ByteProcessor(w, h);
			case 16 -> new ShortProcessor(w, h);
			case 24 -> new ColorProcessor(w, h);
			case 64 -> new DoubleProcessor(w, h);
			default -> new FloatProcessor(w, h);
		};
	}

	/**
	 * A window of level 0 (x, y, w, h) read as image at the scale 1/factor (1: the
	 * full resolution): the bands as slices, georeferenced.
	 */
	ImagePlus image(String title, int x, int y, int w, int h, int bw, int bh) {
		try (GdalDataset ds = Gdal.open(path)) {
			ImageStack stack = new ImageStack(bw, bh);
			for (int i = 1; i <= slices(); i++) {
				String desc = rgb ? "" : ds.band(i).description();
				String label = rgb ? null : !desc.isBlank() ? desc : "Band " + i + ("Undefined".equals(ds.band(i).colorInterpretation()) ? "" : " (" + ds.band(i).colorInterpretation() + ")");
				stack.addSlice(label, processor(bw, bh, pixels(ds, i, x, y, w, h, bw, bh)));
			}
			ImagePlus imp = new ImagePlus(title, stack);
			if (colorTable != null) {
				imp.getProcessor().setLut(lut(colorTable));
			}
			double sx = (double) w / bw, sy = (double) h / bh;
			if (geoTransform != null) {
				double[] g = geoTransform;
				/* The geotransform of the window at its scale */
				double[] gw = { g[0] + x * g[1] + y * g[2], g[1] * sx, g[2] * sy, g[3] + x * g[4] + y * g[5], g[4] * sx, g[5] * sy };
				GdalImageJ.georeference(imp, gw, projection, noData);
			}
			imp.setProperty(GdalImageJ.SOURCE, path);
			imp.setProperty(DOWNSAMPLE, sx + " " + sy);
			imp.setProperty("Info", ds.info() + "\nRead: level 0 window " + x + ", " + y + ", " + w + " x " + h + " as " + bw + " x " + bh + " pixels\n");
			if (bitDepth != 24) {
				imp.resetDisplayRange();
			}
			return imp;
		}
	}

	/** A level as image (the whole raster at the size of the level). */
	ImagePlus image(String title, int level) {
		return image(title, 0, 0, width, height, levelWidth[level], levelHeight[level]);
	}

	private static boolean isRgb(GdalDataset ds) {
		int n = ds.bandCount();
		if ((n != 3 && n != 4) || ds.band(1).dataType() != GdalDataType.BYTE) {
			return false;
		}
		return "Red".equals(ds.band(1).colorInterpretation()) && "Green".equals(ds.band(2).colorInterpretation()) && "Blue".equals(ds.band(3).colorInterpretation());
	}

	private static LUT lut(int[] argb) {
		byte[] r = new byte[256], g = new byte[256], b = new byte[256];
		for (int i = 0; i < Math.min(256, argb.length); i++) {
			r[i] = (byte) (argb[i] >> 16);
			g[i] = (byte) (argb[i] >> 8);
			b[i] = (byte) argb[i];
		}
		return new LUT(r, g, b);
	}
}
