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

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;

import com.eco.bio7.loader3d.LasReader;

import ij.CompositeImage;
import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.process.FloatProcessor;
import ij.process.LUT;

/**
 * A raster (32 bit ImageJ image, one channel per product, each with its own display range) of a LiDAR point cloud
 * (LAS file): the surface (highest point), the terrain (mean of the ground
 * points), the canopy height (surface - terrain), the mean and the lowest
 * height, the mean intensity and the point density. The points are read once
 * without keeping them (also files larger than the memory). The image is
 * georeferenced like a raster of GDAL (geotransform, coordinate system and the
 * calibration in map units: GeoTIFF export, Geo panel), empty cells are NaN or
 * filled from the neighbors.
 */
public final class LasRaster {

	/** The products (channels of the image). */
	public enum Product {
		SURFACE("Surface (DSM, highest point)", "DSM"), TERRAIN("Terrain (DTM, mean of the ground points)", "DTM"),
		CANOPY("Canopy Height (DSM - DTM)", "CHM"), MEAN_Z("Mean Height", "Mean Z"), MIN_Z("Lowest Point", "Min Z"),
		INTENSITY("Mean Intensity", "Intensity"), DENSITY("Point Density (points per square unit)", "Density");

		public final String label, shortName;

		Product(String label, String shortName) {
			this.label = label;
			this.shortName = shortName;
		}
	}

	/** The points of the products (the terrain uses always the ground points). */
	public enum ClassFilter {
		NO_NOISE("All except Noise (7, 18)"), ALL("All Points"), GROUND("Ground (2)"),
		VEGETATION("Vegetation (3, 4, 5)"), BUILDINGS("Buildings (6)"), NON_GROUND("All except Ground and Noise"),
		FIRST_RETURNS("First Returns (except Noise)"), LAST_RETURNS("Last Returns (except Noise)");

		public final String label;

		ClassFilter(String label) {
			this.label = label;
		}
	}

	/** The settings of a raster. */
	public static class Settings {
		/** The size of a cell in the units of the file. */
		public double cellSize = 1;
		public EnumSet<Product> products = EnumSet.of(Product.SURFACE);
		public ClassFilter filter = ClassFilter.NO_NOISE;
		/** Fill empty cells from the neighbors (not the density). */
		public boolean fill = true;
		/** The largest gap which is filled (cells, 0: all). */
		public int fillDistance = 0;
	}

	/** The largest number of cells (memory: a few arrays of this size). */
	public static final long MAX_CELLS = 250_000_000L;

	private LasRaster() {
	}

	/**
	 * Returns a cell size for the density of the points (about 2 points per cell,
	 * a round value).
	 */
	public static double suggestCellSize(LasReader.Header h) {
		double area = Math.max(1e-12, (h.maxX - h.minX) * (h.maxY - h.minY));
		double spacing = Math.sqrt(area / Math.max(1, h.pointCount));
		return niceValue(spacing * Math.sqrt(2));
	}

	/* 1, 2, 2.5 or 5 times a power of 10 (at least the value) */
	static double niceValue(double v) {
		if (!(v > 0) || Double.isInfinite(v)) {
			return 1;
		}
		double p = Math.pow(10, Math.floor(Math.log10(v)));
		for (double m : new double[] { 1, 2, 2.5, 5, 10 }) {
			if (m * p >= v * 0.999) {
				return m * p;
			}
		}
		return 10 * p;
	}

	/** Returns the size (width, height) of the raster of a header and a cell size. */
	public static long[] gridSize(LasReader.Header h, double cell) {
		/*
		 * The cells on the grid of the cell size; a point on the largest edge is in the
		 * last cell (e.g., 500 cells for 0 - 500 m and not 501)
		 */
		double x0 = Math.floor(h.minX / cell) * cell, y1 = Math.ceil(h.maxY / cell) * cell;
		double y0 = Math.floor(h.minY / cell) * cell, x1 = Math.ceil(h.maxX / cell) * cell;
		long w = Math.max(1, Math.round((x1 - x0) / cell));
		long hh = Math.max(1, Math.round((y1 - y0) / cell));
		return new long[] { w, hh };
	}

	/**
	 * Creates the raster of a LAS file (not compressed, see
	 * PointCloudExternal.convert for LAZ).
	 *
	 * @param file     the LAS file which is read
	 * @param title    the title of the image (e.g., the name of the original file)
	 * @param crs      the coordinate system (may be null)
	 * @param settings the settings
	 * @param progress the progress (can be null)
	 * @return the image or null if canceled
	 */
	public static ImagePlus create(File file, String title, LasReader.Crs crs, Settings settings,
			LasReader.Progress progress) throws IOException {
		LasReader.Header h = LasReader.readHeader(file);
		double cell = settings.cellSize;
		if (!(cell > 0)) {
			throw new IOException("The cell size must be larger than 0");
		}
		long[] size = gridSize(h, cell);
		if (size[0] * size[1] > MAX_CELLS) {
			throw new IOException(String.format("The raster is too large (%,d x %,d cells): use a larger cell size",
					size[0], size[1]));
		}
		final int w = (int) size[0], hgt = (int) size[1];
		final double x0 = Math.floor(h.minX / cell) * cell, y1 = Math.ceil(h.maxY / cell) * cell;
		final int n = w * hgt;
		EnumSet<Product> products = settings.products.isEmpty() ? EnumSet.of(Product.SURFACE) : settings.products;
		boolean needMax = products.contains(Product.SURFACE) || products.contains(Product.CANOPY);
		boolean needMin = products.contains(Product.MIN_Z);
		boolean needMean = products.contains(Product.MEAN_Z);
		boolean needIntensity = products.contains(Product.INTENSITY);
		boolean needGround = products.contains(Product.TERRAIN) || products.contains(Product.CANOPY);
		boolean needCount = needMean || needIntensity || products.contains(Product.DENSITY);
		final float[] max = needMax ? filled(n, Float.NEGATIVE_INFINITY) : null;
		final float[] min = needMin || needGround ? filled(n, Float.POSITIVE_INFINITY) : null;
		final double[] sumZ = needMean ? new double[n] : null;
		final double[] sumI = needIntensity ? new double[n] : null;
		final int[] count = needCount ? new int[n] : null;
		final double[] groundSum = needGround ? new double[n] : null;
		final int[] groundCount = needGround ? new int[n] : null;
		final ClassFilter filter = settings.filter;
		final long[] used = { 0 }, outside = { 0 }, ground = { 0 };
		boolean done = LasReader.scan(file, 1, (x, y, z, intensity, classification, returnNumber, returns, r, g, b) -> {
			int col = (int) Math.floor((x - x0) / cell), row = (int) Math.floor((y1 - y) / cell);
			if (col < 0 || row < 0 || col >= w || row >= hgt) {
				/* On the edge of the bounds of the header (rounding), else outside */
				if (col >= -1 && row >= -1 && col <= w && row <= hgt) {
					col = Math.max(0, Math.min(w - 1, col));
					row = Math.max(0, Math.min(hgt - 1, row));
				} else {
					outside[0]++;
					return;
				}
			}
			int i = row * w + col;
			float fz = (float) z;
			if (classification == 2 && groundSum != null) {
				groundSum[i] += z;
				groundCount[i]++;
				ground[0]++;
			}
			if (!accept(filter, classification, returnNumber, returns)) {
				return;
			}
			used[0]++;
			if (max != null && fz > max[i]) {
				max[i] = fz;
			}
			if (min != null && fz < min[i]) {
				min[i] = fz;
			}
			if (sumZ != null) {
				sumZ[i] += z;
			}
			if (sumI != null) {
				sumI[i] += intensity;
			}
			if (count != null) {
				count[i]++;
			}
		}, progress);
		if (!done) {
			return null;
		}
		ImageStack stack = new ImageStack(w, hgt);
		float[] terrain = null;
		String terrainNote = "";
		if (needGround) {
			terrain = new float[n];
			if (ground[0] > 0) {
				for (int i = 0; i < n; i++) {
					terrain[i] = groundCount[i] > 0 ? (float) (groundSum[i] / groundCount[i]) : Float.NaN;
				}
			} else {
				/* No classified ground: the lowest points */
				terrainNote = " (no ground class: the lowest points)";
				for (int i = 0; i < n; i++) {
					terrain[i] = Float.isInfinite(min[i]) ? Float.NaN : min[i];
				}
			}
		}
		float[] filledTerrain = null;
		for (Product p : products) {
			float[] v = new float[n];
			switch (p) {
			case SURFACE -> copy(max, v);
			case MIN_Z -> copy(min, v);
			case MEAN_Z -> {
				for (int i = 0; i < n; i++) {
					v[i] = count[i] > 0 ? (float) (sumZ[i] / count[i]) : Float.NaN;
				}
			}
			case INTENSITY -> {
				for (int i = 0; i < n; i++) {
					v[i] = count[i] > 0 ? (float) (sumI[i] / count[i]) : Float.NaN;
				}
			}
			case DENSITY -> {
				double area = cell * cell;
				for (int i = 0; i < n; i++) {
					v[i] = (float) (count[i] / area);
				}
			}
			case TERRAIN -> System.arraycopy(terrain, 0, v, 0, n);
			case CANOPY -> {
				/* The terrain under the vegetation and the buildings is filled (all gaps) */
				if (filledTerrain == null) {
					filledTerrain = terrain.clone();
					fill(filledTerrain, w, hgt, 0);
				}
				for (int i = 0; i < n; i++) {
					float top = max[i];
					v[i] = Float.isInfinite(top) || Float.isNaN(filledTerrain[i]) ? Float.NaN
							: Math.max(0, top - filledTerrain[i]);
				}
			}
			}
			if (settings.fill && p != Product.DENSITY) {
				fill(v, w, hgt, settings.fillDistance);
			}
			stack.addSlice(p.shortName, new FloatProcessor(w, hgt, v));
		}
		String name = title.replaceAll("\\.(las|laz|LAS|LAZ)$", "");
		String cellText = formatNumber(cell);
		String imageTitle = name + (products.size() == 1 ? " " + products.iterator().next().shortName : "") + " ("
				+ cellText + ")";
		ImagePlus imp = new ImagePlus(imageTitle, stack);
		/* The display ranges without the outliers (e.g., the dense cells of the crowns) */
		double[][] ranges = new double[stack.getSize()][];
		for (int i = 0; i < ranges.length; i++) {
			ranges[i] = displayRange((float[]) stack.getPixels(i + 1));
		}
		if (stack.getSize() > 1) {
			/* The products as channels: each with its own display range (e.g., heights and density) */
			imp.setDimensions(stack.getSize(), 1, 1);
			CompositeImage composite = new CompositeImage(imp, CompositeImage.GRAYSCALE);
			for (int c = 1; c <= ranges.length; c++) {
				LUT lut = composite.getChannelLut(c);
				lut.min = ranges[c - 1][0];
				lut.max = ranges[c - 1][1];
			}
			imp = composite;
		}
		imp.getProcessor().setMinAndMax(ranges[0][0], ranges[0][1]);
		/* North up: the first row is the largest y */
		double[] gt = { x0, cell, 0, y1, 0, -cell };
		String wkt = crs != null ? crs.wkt() : null;
		String unit = unitOf(crs);
		imp.setProperty(GdalImageJ.GEOTRANSFORM, gt[0] + " " + gt[1] + " " + gt[2] + " " + gt[3] + " " + gt[4] + " " + gt[5]);
		if (wkt != null) {
			imp.setProperty(GdalImageJ.PROJECTION, wkt);
		}
		imp.setProperty(GdalImageJ.SOURCE, title);
		Calibration cal = imp.getCalibration();
		cal.pixelWidth = cell;
		cal.pixelHeight = cell;
		cal.xOrigin = -x0 / cell;
		cal.setInvertY(true);
		cal.yOrigin = y1 / cell;
		cal.setUnit(unit);
		StringBuilder info = new StringBuilder();
		info.append("LAS point cloud: ").append(title).append('\n');
		info.append(String.format(Locale.ROOT, "LAS %s, point format %d, %,d points (%,d used, filter: %s)%n",
				h.getVersion(), h.pointFormat, h.pointCount, used[0], filter.label));
		if (outside[0] > 0) {
			info.append(String.format(Locale.ROOT, "%,d points outside of the bounds of the header (ignored)%n", outside[0]));
		}
		info.append(String.format(Locale.ROOT, "Raster: %d x %d cells of %s %s, origin (upper left) %.3f, %.3f%n", w,
				hgt, cellText, unit, x0, y1));
		info.append("Coordinate system: ").append(crs != null ? crs.describe() : "unknown (unit assumed: m)")
				.append('\n');
		info.append("Channels: ");
		for (Product p : products) {
			info.append(p.shortName).append(" = ").append(p.label)
					.append(p == Product.TERRAIN || p == Product.CANOPY ? terrainNote : "").append("; ");
		}
		info.append('\n').append(settings.fill ? "Empty cells filled from the neighbors"
				+ (settings.fillDistance > 0 ? " (up to " + settings.fillDistance + " cells)" : "") : "Empty cells: NaN");
		imp.setProperty("Info", info.toString());
		return imp;
	}

	private static boolean accept(ClassFilter filter, int c, int returnNumber, int returns) {
		boolean noise = c == 7 || c == 18;
		return switch (filter) {
		case ALL -> true;
		case NO_NOISE -> !noise;
		case GROUND -> c == 2;
		case VEGETATION -> c == 3 || c == 4 || c == 5;
		case BUILDINGS -> c == 6;
		case NON_GROUND -> c != 2 && !noise;
		case FIRST_RETURNS -> returnNumber <= 1 && !noise;
		/* A single return is also the last return (some files have no number of returns: 0) */
		case LAST_RETURNS -> (returns <= 1 || returnNumber >= returns) && !noise;
		};
	}

	/* The display range of a product: 0.5 - 99.5 % of the values (NaN: empty cells) */
	static double[] displayRange(float[] pixels) {
		int n = 0;
		float[] values = new float[pixels.length];
		for (float v : pixels) {
			if (!Float.isNaN(v) && !Float.isInfinite(v)) {
				values[n++] = v;
			}
		}
		if (n == 0) {
			return new double[] { 0, 1 };
		}
		Arrays.sort(values, 0, n);
		double low = values[(int) (0.005 * (n - 1))];
		double high = values[(int) Math.ceil(0.995 * (n - 1))];
		if (high <= low) {
			low = values[0];
			high = values[n - 1] > low ? values[n - 1] : low + 1;
		}
		return new double[] { low, high };
	}

	/* The unit of the coordinate system (m if unknown) */
	static String unitOf(LasReader.Crs crs) {
		if (crs == null) {
			return "m";
		}
		String wkt = crs.wkt() != null ? crs.wkt().toLowerCase(Locale.ROOT) : "";
		int epsg = crs.epsg();
		boolean geographic = (wkt.startsWith("geogcs") || wkt.startsWith("geogcrs") || wkt.startsWith("geodcrs"))
				|| epsg == 4326 || epsg == 4258 || epsg == 4269 || epsg == 4979;
		if (geographic) {
			return "degree";
		}
		if (wkt.contains("foot") || wkt.contains("feet")) {
			return "ft";
		}
		return "m";
	}

	private static float[] filled(int n, float value) {
		float[] a = new float[n];
		Arrays.fill(a, value);
		return a;
	}

	/* Copies the extremes (infinite: no point) as values or NaN */
	private static void copy(float[] source, float[] v) {
		for (int i = 0; i < v.length; i++) {
			float s = source[i];
			v[i] = Float.isInfinite(s) ? Float.NaN : s;
		}
	}

	/**
	 * Fills the NaN cells from the neighbors: ring by ring from the cells with
	 * values (the mean of the 8 neighbors with values, which are known before the
	 * ring), up to a distance (0: all cells).
	 */
	static void fill(float[] v, int w, int h, int maxDistance) {
		int n = v.length;
		int[] queue = new int[n];
		int head = 0, tail = 0;
		boolean[] queued = new boolean[n];
		/* The first ring: the empty cells next to a value */
		for (int i = 0; i < n; i++) {
			if (Float.isNaN(v[i]) && hasNeighbor(v, w, h, i)) {
				queue[tail++] = i;
				queued[i] = true;
			}
		}
		if (tail == 0) {
			return;
		}
		float[] ring = new float[n];
		int distance = 1;
		while (head < tail && (maxDistance <= 0 || distance <= maxDistance)) {
			int end = tail;
			/* The values of the ring from the values before (not from the same ring) */
			for (int q = head; q < end; q++) {
				int i = queue[q];
				int x = i % w, y = i / w;
				double sum = 0;
				int k = 0;
				for (int dy = -1; dy <= 1; dy++) {
					int yy = y + dy;
					if (yy < 0 || yy >= h) {
						continue;
					}
					for (int dx = -1; dx <= 1; dx++) {
						int xx = x + dx;
						if ((dx == 0 && dy == 0) || xx < 0 || xx >= w) {
							continue;
						}
						float nv = v[yy * w + xx];
						if (!Float.isNaN(nv)) {
							sum += nv;
							k++;
						}
					}
				}
				ring[i] = k > 0 ? (float) (sum / k) : Float.NaN;
			}
			for (int q = head; q < end; q++) {
				int i = queue[q];
				v[i] = ring[i];
			}
			/* The next ring */
			for (int q = head; q < end; q++) {
				int i = queue[q];
				int x = i % w, y = i / w;
				for (int dy = -1; dy <= 1; dy++) {
					int yy = y + dy;
					if (yy < 0 || yy >= h) {
						continue;
					}
					for (int dx = -1; dx <= 1; dx++) {
						int xx = x + dx;
						if (xx < 0 || xx >= w) {
							continue;
						}
						int j = yy * w + xx;
						if (!queued[j] && Float.isNaN(v[j])) {
							queued[j] = true;
							queue[tail++] = j;
						}
					}
				}
			}
			head = end;
			distance++;
		}
	}

	private static boolean hasNeighbor(float[] v, int w, int h, int i) {
		int x = i % w, y = i / w;
		for (int dy = -1; dy <= 1; dy++) {
			int yy = y + dy;
			if (yy < 0 || yy >= h) {
				continue;
			}
			for (int dx = -1; dx <= 1; dx++) {
				int xx = x + dx;
				if ((dx != 0 || dy != 0) && xx >= 0 && xx < w && !Float.isNaN(v[yy * w + xx])) {
					return true;
				}
			}
		}
		return false;
	}

	/** A number without unnecessary digits (e.g., 0.5, 2, 2.5). */
	static String formatNumber(double v) {
		if (v == Math.rint(v) && Math.abs(v) < 1e15) {
			return Long.toString((long) v);
		}
		String s = String.format(Locale.ROOT, "%.6f", v);
		return s.replaceAll("0+$", "").replaceAll("\\.$", "");
	}
}
