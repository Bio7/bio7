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

import java.awt.Rectangle;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;

import ij.ImagePlus;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.plugin.RoiScaler;
import ij.process.ImageProcessor;

/**
 * The full resolution (level 0) of the raster of an image which holds a lower
 * resolution (a level of a large raster, the pyramid view, an overview): the
 * values at points and along lines from cached blocks, the statistics of zones
 * read in strips from the file (also zones larger than the memory).
 */
final class GeoFullRes implements AutoCloseable {

	private static final int BLOCK = 512;
	/* Pixels of a strip of a zone read at once, values kept for the exact median */
	private static final long STRIP = 16_000_000L, MEDIAN_VALUES = 50_000_000L;

	final ImagePlus imp;
	final GeoPyramid pyramid;
	/* Level 0 pixels per image pixel and the position of the image in level 0 */
	final double fx, fy, ox, oy;
	private GdalDataset ds;
	private final Map<Long, ImageProcessor> blocks = new LinkedHashMap<>(64, 0.75f, true) {
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(Map.Entry<Long, ImageProcessor> e) {
			return size() > 64;
		}
	};

	private GeoFullRes(ImagePlus imp, GeoPyramid p, double fx, double fy, double ox, double oy) {
		this.imp = imp;
		this.pyramid = p;
		this.fx = fx;
		this.fy = fy;
		this.ox = ox;
		this.oy = oy;
	}

	/**
	 * The full resolution of the raster of the image, null if the image is not read
	 * from a raster with GDAL or has its full resolution.
	 */
	static GeoFullRes of(ImagePlus imp) {
		Object src = imp == null ? null : imp.getProperty(GdalImageJ.SOURCE);
		double[] gt = imp == null ? null : GdalExport.geoTransform(imp);
		if (src == null || gt == null || imp.getProperty(GeoPyramid.DOWNSAMPLE) == null) {
			return null;
		}
		GeoPyramid p;
		try {
			p = GeoPyramid.open(src.toString());
		} catch (RuntimeException | LinkageError e) {
			return null;
		}
		p.close();
		double[] g = p.geoTransform;
		if (g == null || g[1] == 0 || g[5] == 0 || g[2] != 0 || g[4] != 0) {
			return null;
		}
		double fx = gt[1] / g[1], fy = gt[5] / g[5];
		if (fx < 1 + 1e-6 && fy < 1 + 1e-6) {
			return null;
		}
		/* The type of the image must be the type of the raster (e.g., not an 8 bit conversion) */
		if (imp.getBitDepth() != p.bitDepth) {
			return null;
		}
		return new GeoFullRes(imp, p, fx, fy, (gt[0] - g[0]) / g[1], (gt[3] - g[3]) / g[5]);
	}

	/** The band of a channel of the image (0-based; the slices of an image of GDAL are the bands). */
	int band(int c) {
		if (pyramid.rgb) {
			return 1;
		}
		int b = imp.getNChannels() > 1 ? c + 1 : pyramid.slices() > 1 ? imp.getCurrentSlice() : 1;
		return Math.max(1, Math.min(pyramid.bands, b));
	}

	/** Level 0 pixel coordinates of image pixel coordinates. */
	double[] toLevel0(double x, double y) {
		return new double[] { ox + x * fx, oy + y * fy };
	}

	/** Image pixel coordinates of level 0 pixel coordinates. */
	double[] toImage(double x, double y) {
		return new double[] { (x - ox) / fx, (y - oy) / fy };
	}

	/** A description for the tables and the console. */
	String describe() {
		return "full resolution " + pyramid.width + " x " + pyramid.height + " (" + number(fx) + " x the pixels of the image)";
	}

	private static String number(double v) {
		return v == Math.rint(v) ? String.valueOf((long) v) : String.format(java.util.Locale.ROOT, "%.3g", v);
	}

	private GdalDataset dataset() {
		if (ds == null) {
			ds = Gdal.open(pyramid.path);
		}
		return ds;
	}

	@Override
	public void close() {
		if (ds != null) {
			ds.close();
			ds = null;
		}
		blocks.clear();
	}

	/* The value of a pixel of a processor (64 bit without narrowing to float) */
	static double value(ImageProcessor ip, int x, int y) {
		return ip instanceof ij.process.DoubleProcessor dp ? dp.getd(x, y) : ip.getPixelValue(x, y);
	}

	/* ---------------- Values at points and along lines ---------------- */

	/** The value of a level 0 pixel of a band (NaN outside or no data). */
	double pixel(int band, int x, int y) {
		if (x < 0 || y < 0 || x >= pyramid.width || y >= pyramid.height) {
			return Double.NaN;
		}
		int bx = x / BLOCK, by = y / BLOCK;
		long key = ((long) band << 48) | ((long) by << 24) | bx;
		ImageProcessor ip = blocks.get(key);
		if (ip == null) {
			int x0 = bx * BLOCK, y0 = by * BLOCK, w = Math.min(BLOCK, pyramid.width - x0), h = Math.min(BLOCK, pyramid.height - y0);
			ip = pyramid.processor(w, h, pyramid.pixels(dataset(), band, x0, y0, w, h, w, h));
			blocks.put(key, ip);
		}
		return value(ip, x - bx * BLOCK, y - by * BLOCK);
	}

	/**
	 * The value at level 0 pixel coordinates (the pixel, or bilinear between the
	 * centres of the four pixels around, as GeoAnalysis.interpolate).
	 */
	double value(int band, double x, double y, boolean bilinear) {
		int nx = (int) Math.floor(x), ny = (int) Math.floor(y);
		double nearest = pixel(band, nx, ny);
		if (!bilinear || pyramid.rgb || Double.isNaN(nearest)) {
			return nearest;
		}
		double fxp = x - 0.5, fyp = y - 0.5;
		int i = (int) Math.floor(fxp), j = (int) Math.floor(fyp);
		if (i < 0 || j < 0 || i + 1 >= pyramid.width || j + 1 >= pyramid.height) {
			return nearest;
		}
		double a = pixel(band, i, j), b = pixel(band, i + 1, j), c = pixel(band, i, j + 1), d = pixel(band, i + 1, j + 1);
		if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(c) || Double.isNaN(d)) {
			return nearest;
		}
		double u = fxp - i, v = fyp - j;
		return a * (1 - u) * (1 - v) + b * u * (1 - v) + c * (1 - u) * v + d * u * v;
	}

	/* ---------------- Zones ---------------- */

	/** The statistics of a zone; classes: the pixels of each class {pixels, weight} (null if not counted). */
	record Stats(long count, double mean, double sd, double min, double max, double median, double sum, Map<Integer, double[]> classes, String noClasses) {
	}

	/** An area ROI of the image at level 0 (scaled and moved). */
	Roi toLevel0(Roi roi) {
		java.awt.geom.Rectangle2D fb = roi.getFloatBounds();
		Roi s = RoiScaler.scale(roi, fx, fy, false);
		s.setLocation(ox + fb.getX() * fx, oy + fb.getY() * fy);
		return s;
	}

	/**
	 * The statistics of a band in a zone (an area ROI of the image) at the full
	 * resolution, read in strips; classes: the class counts of the values (the
	 * weight of each pixel: its area relative to the equator for
	 * longitude/latitude).
	 */
	Stats zone(int band, Roi roi, boolean classes, boolean zeroNone, boolean geographic) {
		Roi z = toLevel0(roi);
		Rectangle w = z.getBounds().intersection(new Rectangle(0, 0, pyramid.width, pyramid.height));
		if (w.isEmpty()) {
			return new Stats(0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 0, classes ? new TreeMap<>() : null, null);
		}
		boolean rectangle = z.getType() == Roi.RECTANGLE && z.getCornerDiameter() == 0;
		ShapeRoi shape = rectangle ? null : new ShapeRoi(z);
		long area = (long) w.width * w.height;
		/* 64 bit: the values as doubles (half as many kept for the exact median) */
		boolean wide = pyramid.bitDepth == 64;
		boolean keep = area <= (wide ? MEDIAN_VALUES / 2 : MEDIAN_VALUES);
		float[] values = keep && !wide ? new float[(int) area] : null;
		double[] wideValues = keep && wide ? new double[(int) area] : null;
		long n = 0;
		/* The sums of the differences to the first value (no loss of digits for large values) */
		double ref = Double.NaN, sum = 0, sum2 = 0, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
		Map<Integer, double[]> counts = classes ? new TreeMap<>() : null;
		String noClasses = null;
		int rows = (int) Math.max(1, Math.min(w.height, STRIP / Math.max(1, w.width)));
		double[] g = pyramid.geoTransform;
		for (int y0 = w.y; y0 < w.y + w.height; y0 += rows) {
			int h = Math.min(rows, w.y + w.height - y0);
			/* The part of the zone in the strip and its mask */
			Rectangle sr = new Rectangle(w.x, y0, w.width, h);
			ImageProcessor mask = null;
			Rectangle mr = sr, pb = sr;
			if (shape != null) {
				ShapeRoi part = ((ShapeRoi) shape.clone()).and(new ShapeRoi(new Roi(sr)));
				pb = part.getBounds();
				mr = pb.intersection(sr);
				mask = part.getMask();
				if (mr.isEmpty() || mask == null) {
					continue;
				}
			}
			ImageProcessor ip = pyramid.processor(mr.width, mr.height, pyramid.pixels(dataset(), band, mr.x, mr.y, mr.width, mr.height, mr.width, mr.height));
			for (int y = 0; y < mr.height; y++) {
				double wgt = 1;
				if (geographic && counts != null && g != null) {
					wgt = Math.max(0, Math.cos(Math.toRadians(g[3] + (mr.y + y + 0.5) * g[5])));
				}
				for (int x = 0; x < mr.width; x++) {
					if (mask != null) {
						int mx = mr.x + x - pb.x, my = mr.y + y - pb.y;
						if (mx < 0 || my < 0 || mx >= mask.getWidth() || my >= mask.getHeight() || mask.get(mx, my) == 0) {
							continue;
						}
					}
					double v = value(ip, x, y);
					if (Double.isNaN(v)) {
						continue;
					}
					if (keep) {
						if (wide) {
							wideValues[(int) n] = v;
						} else {
							values[(int) n] = (float) v;
						}
					}
					n++;
					if (Double.isNaN(ref)) {
						ref = v;
					}
					sum += v - ref;
					sum2 += (v - ref) * (v - ref);
					min = Math.min(min, v);
					max = Math.max(max, v);
					if (counts != null && noClasses == null) {
						if (v != Math.rint(v) || pyramid.rgb) {
							noClasses = "The image has values which are no classes (" + v + ").";
						} else if (!(zeroNone && v == 0)) {
							double[] c = counts.computeIfAbsent((int) v, k -> new double[2]);
							c[0]++;
							c[1] += wgt;
						}
					}
				}
			}
		}
		if (n == 0) {
			return new Stats(0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 0, counts, noClasses);
		}
		double dm = sum / n, mean = ref + dm;
		/* The sample standard deviation (as ImageJ) */
		double sd = n > 1 ? Math.sqrt(Math.max(0, (sum2 - n * dm * dm) / (n - 1))) : 0;
		sum = ref * n + sum;
		double median;
		if (keep) {
			if (wide) {
				double[] v = Arrays.copyOf(wideValues, (int) n);
				Arrays.sort(v);
				median = n % 2 == 1 ? v[(int) (n / 2)] : (v[(int) (n / 2) - 1] + v[(int) (n / 2)]) / 2.0;
			} else {
				float[] v = Arrays.copyOf(values, (int) n);
				Arrays.sort(v);
				median = n % 2 == 1 ? v[(int) (n / 2)] : (v[(int) (n / 2) - 1] + v[(int) (n / 2)]) / 2.0;
			}
		} else {
			median = histogramMedian(band, shape, w, rows, n, min, max);
		}
		return new Stats(n, mean, sd, min, max, median, sum, counts, noClasses);
	}

	/* The median of a zone larger than MEDIAN_VALUES from a histogram of 65536 bins between min and max (a second pass) */
	private double histogramMedian(int band, ShapeRoi shape, Rectangle w, int rows, long n, double min, double max) {
		if (max <= min) {
			return min;
		}
		int bins = 65536;
		long[] hist = new long[bins];
		double scale = bins / (max - min);
		for (int y0 = w.y; y0 < w.y + w.height; y0 += rows) {
			int h = Math.min(rows, w.y + w.height - y0);
			Rectangle sr = new Rectangle(w.x, y0, w.width, h), mr = sr;
			ImageProcessor mask = null;
			Rectangle pb = sr;
			if (shape != null) {
				ShapeRoi part = ((ShapeRoi) shape.clone()).and(new ShapeRoi(new Roi(sr)));
				pb = part.getBounds();
				mr = pb.intersection(sr);
				mask = part.getMask();
				if (mr.isEmpty() || mask == null) {
					continue;
				}
			}
			ImageProcessor ip = pyramid.processor(mr.width, mr.height, pyramid.pixels(dataset(), band, mr.x, mr.y, mr.width, mr.height, mr.width, mr.height));
			for (int y = 0; y < mr.height; y++) {
				for (int x = 0; x < mr.width; x++) {
					if (mask != null) {
						int mx = mr.x + x - pb.x, my = mr.y + y - pb.y;
						if (mx < 0 || my < 0 || mx >= mask.getWidth() || my >= mask.getHeight() || mask.get(mx, my) == 0) {
							continue;
						}
					}
					double v = value(ip, x, y);
					if (!Double.isNaN(v)) {
						hist[(int) Math.min(bins - 1, (v - min) * scale)]++;
					}
				}
			}
		}
		long half = (n + 1) / 2, acc = 0;
		for (int i = 0; i < bins; i++) {
			acc += hist[i];
			if (acc >= half) {
				return min + (i + 0.5) / scale;
			}
		}
		return max;
	}
}
