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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.prefs.Preferences;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;

import ij.ImagePlus;
import ij.WindowManager;
import ij.plugin.frame.RoiManager;

/**
 * Extends the canvas of a georeferenced (north-up) image: by a margin in map
 * units, to an extent in map coordinates or to the extent of a raster or of the
 * layers of a vector file. The image only grows (a crop is Image > Crop). The
 * new pixels get no data (white in an empty map); the georeference, the ROIs of
 * the ROI Manager, the overlay and the selection move with the image (see
 * {@link GdalVectorMap#extend}).
 */
final class GeoExtend {

	private static final String TITLE = "Extend Canvas";

	private GeoExtend() {
	}

	/** Asks how and extends the current image (in the UI thread). */
	static void open(Shell shell) {
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null) {
			GeoAnalysis.info(shell, TITLE, "Please open a georeferenced image.");
			return;
		}
		double[] gt = GdalExport.geoTransform(imp);
		if (gt == null) {
			GeoAnalysis.info(shell, TITLE, imp.getTitle() + " is not georeferenced.");
			return;
		}
		if (gt[2] != 0 || gt[4] != 0) {
			GeoAnalysis.info(shell, TITLE, imp.getTitle() + " is a rotated raster: please warp it north up first (e.g. \"Clip and Reproject\").");
			return;
		}
		GeoReference g = GeoReference.of(imp);
		String unit = g == null || g.unit.isEmpty() ? "map units" : g.unit;
		int w = imp.getWidth(), h = imp.getHeight();
		double[] e = extent(gt, w, h);
		String text = imp.getTitle() + " (" + w + " x " + h + " pixels of " + GeoAnalysis.number(Math.abs(gt[1])) + " x " + GeoAnalysis.number(Math.abs(gt[5])) + " "
				+ unit + "): X " + coord(e[0], gt) + " to " + coord(e[2], gt) + ", Y " + coord(e[1], gt) + " to " + coord(e[3], gt)
				+ ". The new pixels get no data; the georeference, the ROIs and the overlay move with the image (no undo).";
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, text, "Extend");
		/* The extent is always the one of the image (not the stored value of another image) */
		String extentLabel = "Extent (" + unit + "):";
		Preferences.userNodeForPackage(GeoOptionsDialog.class).node("tools").node(TITLE.replaceAll("[^A-Za-z0-9]", "")).remove(extentLabel.replaceAll("[^A-Za-z0-9]", ""));
		String[] modes = { "By a margin", "To an extent (coordinates)", "To the extent of a file (raster or vector)" };
		int mode = d.choice("Extend:", modes, 0, null);
		int margin = d.text("Margin (" + unit + "):", GeoAnalysis.number(niceMargin(e)), "One value for all sides, or four: west east north south");
		int extent = d.text(extentLabel, coord(e[0], gt) + " " + coord(e[1], gt) + " " + coord(e[2], gt) + " " + coord(e[3], gt),
				"West south east north (min X, min Y, max X, max Y) in the coordinates of the image; the image grows to include it");
		int file = d.file("File:", "A raster (its extent) or a vector file (the extent of all layers, in the coordinate system of the image)");
		d.onChange(x -> {
			/* The live value (index() is the result after OK) */
			int m = java.util.Arrays.asList(modes).indexOf(x.live(mode));
			x.enable(margin, m == 0);
			x.enable(extent, m == 1);
			x.enable(file, m == 2);
		});
		if (d.open() != Window.OK) {
			return;
		}
		double[] target;
		String how;
		try {
			switch (d.index(mode)) {
				case 0 -> {
					double[] m = numbers(d.get(margin), "margin");
					if (m.length != 1 && m.length != 4) {
						throw new IllegalArgumentException("Please enter one margin or four (west east north south).");
					}
					double mw = m[0], me = m.length == 4 ? m[1] : m[0], mn = m.length == 4 ? m[2] : m[0], ms = m.length == 4 ? m[3] : m[0];
					if (mw < 0 || me < 0 || mn < 0 || ms < 0) {
						throw new IllegalArgumentException("The margins can't be negative (the image only grows; a crop is Image > Crop).");
					}
					target = new double[] { e[0] - mw, e[1] - ms, e[2] + me, e[3] + mn };
					how = "a margin of " + d.get(margin).trim() + " " + unit;
				}
				case 1 -> {
					double[] v = numbers(d.get(extent), "extent");
					if (v.length != 4 || !(v[2] > v[0]) || !(v[3] > v[1])) {
						throw new IllegalArgumentException("Please enter the extent as four numbers: west south east north (min X, min Y, max X, max Y).");
					}
					target = v;
					how = "the extent " + d.get(extent).trim();
				}
				default -> {
					String f = d.get(file).trim();
					if (f.isEmpty() || !Files.exists(Path.of(f))) {
						throw new IllegalArgumentException("Please choose a raster or vector file.");
					}
					target = fileExtent(Path.of(f), GdalExport.projection(imp));
					if (target == null) {
						throw new IllegalArgumentException(Path.of(f).getFileName() + " has no extent (no georeferenced raster, no features).");
					}
					how = "the extent of " + Path.of(f).getFileName();
				}
			}
		} catch (IllegalArgumentException | GdalException ex) {
			GeoAnalysis.info(shell, TITLE, ex.getMessage());
			return;
		}
		java.awt.Rectangle area = area(gt, w, h, target);
		if (area.x == 0 && area.y == 0 && area.width == w && area.height == h) {
			GeoAnalysis.info(shell, TITLE, imp.getTitle() + " already covers " + how + ".");
			return;
		}
		try {
			GdalVectorMap.extend(imp, area, RoiManager.getInstance2());
		} catch (GdalException ex) {
			GeoAnalysis.info(shell, TITLE, ex.getMessage());
			return;
		}
		double[] n = extent(GdalExport.geoTransform(imp), imp.getWidth(), imp.getHeight());
		System.out.println("Geo: " + imp.getTitle() + " extended to " + how + ": " + w + " x " + h + " -> " + area.width + " x " + area.height + " pixels (west "
				+ -area.x + ", east " + (area.x + area.width - w) + ", north " + -area.y + ", south " + (area.y + area.height - h) + "); X " + coord(n[0], gt)
				+ " to " + coord(n[2], gt) + ", Y " + coord(n[1], gt) + " to " + coord(n[3], gt));
		GeoView.georeferenceChanged();
	}

	/** The extent {west, south, east, north} of a north-up grid. */
	static double[] extent(double[] gt, int w, int h) {
		double x0 = gt[0], x1 = gt[0] + w * gt[1], y0 = gt[3], y1 = gt[3] + h * gt[5];
		return new double[] { Math.min(x0, x1), Math.min(y0, y1), Math.max(x0, x1), Math.max(y0, y1) };
	}

	/**
	 * The area of the extended image in pixels: the image and the target extent,
	 * outwards to whole pixels (the image only grows).
	 */
	static java.awt.Rectangle area(double[] gt, int w, int h, double[] target) {
		double ax = (target[0] - gt[0]) / gt[1], bx = (target[2] - gt[0]) / gt[1];
		double ay = (target[1] - gt[3]) / gt[5], by = (target[3] - gt[3]) / gt[5];
		/* A tolerance against rounding errors (no extra pixel for an exact edge) */
		int x0 = Math.min(0, (int) Math.floor(Math.min(ax, bx) + 1e-6)), x1 = Math.max(w, (int) Math.ceil(Math.max(ax, bx) - 1e-6));
		int y0 = Math.min(0, (int) Math.floor(Math.min(ay, by) + 1e-6)), y1 = Math.max(h, (int) Math.ceil(Math.max(ay, by) - 1e-6));
		return new java.awt.Rectangle(x0, y0, x1 - x0, y1 - y0);
	}

	/* The extent of a raster or of the layers of a vector file in the coordinate system wkt */
	static double[] fileExtent(Path f, String wkt) {
		try (GdalDataset ds = Gdal.open(f.toString())) {
			double[] gt = ds.width() > 0 && ds.height() > 0 ? ds.geoTransform() : null;
			if (gt != null && !(gt[0] == 0 && gt[1] == 1 && gt[3] == 0 && gt[5] == 1)) {
				return rasterExtent(gt, ds.width(), ds.height(), ds.projection(), wkt);
			}
			return GdalVectorMap.extent(ds.layers(), wkt);
		}
	}

	/* The corners and edges of a raster (a grid of points: curved after a transformation) */
	private static double[] rasterExtent(double[] gt, int w, int h, String from, String wkt) {
		CoordinateTransform ct = null;
		if (wkt != null && from != null && !from.isBlank() && !from.equals(wkt)) {
			try (SpatialReference s = SpatialReference.fromWkt(from); SpatialReference t = SpatialReference.fromWkt(wkt)) {
				ct = s.transformTo(t);
			}
		}
		double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
		try {
			for (int i = 0; i <= 8; i++) {
				for (int j = 0; j <= 8; j++) {
					double px = w * i / 8.0, py = h * j / 8.0;
					double x = gt[0] + px * gt[1] + py * gt[2], y = gt[3] + px * gt[4] + py * gt[5];
					double[] p;
					try {
						p = ct == null ? new double[] { x, y } : ct.transform(x, y);
					} catch (GdalException ex) {
						continue;
					}
					if (p != null && Double.isFinite(p[0]) && Double.isFinite(p[1])) {
						minX = Math.min(minX, p[0]);
						maxX = Math.max(maxX, p[0]);
						minY = Math.min(minY, p[1]);
						maxY = Math.max(maxY, p[1]);
					}
				}
			}
		} finally {
			if (ct != null) {
				ct.close();
			}
		}
		return maxX >= minX && maxY >= minY ? new double[] { minX, minY, maxX, maxY } : null;
	}

	private static double[] numbers(String s, String what) {
		String[] p = s.trim().split("[\\s,;]+");
		double[] v = new double[p.length];
		try {
			for (int i = 0; i < p.length; i++) {
				v[i] = Double.parseDouble(p[i]);
			}
		} catch (NumberFormatException ex) {
			throw new IllegalArgumentException("The " + what + " is not a number: " + s.trim());
		}
		return v;
	}

	/* A round margin of about 10% of the extent (e.g. 1000 m) */
	private static double niceMargin(double[] e) {
		double m = Math.max(e[2] - e[0], e[3] - e[1]) * 0.1;
		double p = Math.pow(10, Math.floor(Math.log10(m)));
		return Math.round(m / p) * p;
	}

	/* A coordinate with the decimals of the pixel size */
	private static String coord(double v, double[] gt) {
		int d = (int) Math.max(0, Math.min(8, Math.ceil(-Math.log10(Math.abs(gt[1]))) + 2));
		return String.format(Locale.ROOT, "%." + d + "f", v);
	}
}
