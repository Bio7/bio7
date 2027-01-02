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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;

import ij.ImageListener;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Plot;
import ij.gui.Roi;
import ij.io.FileInfo;
import ij.measure.Calibration;

/**
 * Passes the georeference of an image to an image made from it with ImageJ
 * (which doesn't copy it): the same size (a duplicate, filter, calculation or
 * mask), the size of the rectangle of the selection of the source (a crop: the
 * origin is moved) or the same extent with another size (scaled). New images
 * which are not opened from a file get it automatically (preference), other
 * images with "Georeference from Image".
 */
final class GeoTransfer {

	/** The preference (node "geo" of the Geo view) of the automatic transfer. */
	static final String PREF = "passGeoreference";

	private static final Preferences PREFS = Preferences.userNodeForPackage(GeoView.class).node("geo");
	private static boolean installed;

	private static final ImageListener LISTENER = new ImageListener() {
		@Override
		public void imageOpened(ImagePlus imp) {
			try {
				automatic(imp);
			} catch (RuntimeException | LinkageError e) {
				/* Never disturb the opening of an image */
			}
		}

		@Override
		public void imageClosed(ImagePlus imp) {
		}

		@Override
		public void imageUpdated(ImagePlus imp) {
		}
	};

	/* A source and the geotransform for the target */
	private record Match(ImagePlus source, double[] gt, String how) {
	}

	private GeoTransfer() {
	}

	/** Listens to new images (once). */
	static synchronized void install() {
		if (!installed) {
			ImagePlus.addImageListener(LISTENER);
			installed = true;
		}
	}

	static boolean isAutomatic() {
		return PREFS.getBoolean(PREF, true);
	}

	static void setAutomatic(boolean on) {
		PREFS.putBoolean(PREF, on);
	}

	/* A new image made from a georeferenced image: the georeference if the source is clear */
	private static void automatic(ImagePlus imp) {
		if (!isAutomatic() || imp == null || georeferenced(imp) || imp.getProperty(Plot.PROPERTY_KEY) != null || !created(imp)) {
			return;
		}
		List<Match> matches = new ArrayList<>();
		for (ImagePlus s : sources(imp)) {
			Match m = match(imp, s, true);
			if (m != null) {
				matches.add(m);
			}
		}
		if (matches.isEmpty()) {
			return;
		}
		Match chosen = matches.get(0);
		ImagePlus current = WindowManager.getCurrentImage();
		for (Match m : matches) {
			if (m.source() == current) {
				chosen = m;
			}
		}
		if (chosen.source() != current) {
			/* Several possible sources: only if they give the same georeference */
			for (Match m : matches) {
				if (!Arrays.equals(m.gt(), chosen.gt()) || !Objects.equals(GdalExport.projection(m.source()), GdalExport.projection(chosen.source()))) {
					System.out.println("Geo: " + imp.getTitle() + " may be made from several georeferenced images (use \"Georeference from Image\")");
					return;
				}
			}
		}
		apply(imp, chosen);
	}

	/** "Georeference from Image": the georeference of a chosen open image for the current image. */
	static void fromImage(Shell shell) {
		ImagePlus target = WindowManager.getCurrentImage();
		if (target == null) {
			GeoAnalysis.info(shell, "Georeference from Image", "Please select the image which should get the georeference.");
			return;
		}
		List<ImagePlus> sources = sources(target);
		if (sources.isEmpty()) {
			GeoAnalysis.info(shell, "Georeference from Image", "Please open the georeferenced image which " + target.getTitle() + " was made from.");
			return;
		}
		/* The images which fit first (the current image first among them) */
		List<ImagePlus> fit = new ArrayList<>(), other = new ArrayList<>();
		for (ImagePlus s : sources) {
			(match(target, s, false) != null ? fit : other).add(s);
		}
		sources = new ArrayList<>(fit);
		sources.addAll(other);
		String[] names = new String[sources.size()];
		for (int i = 0; i < names.length; i++) {
			ImagePlus s = sources.get(i);
			names[i] = s.getTitle() + " (" + s.getWidth() + " x " + s.getHeight() + ")";
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Georeference from Image", "The georeference of an image for " + target.getTitle() + " (" + target.getWidth()
				+ " x " + target.getHeight() + " pixels): the same size, the rectangle of the selection of the image (a crop) or the same extent (scaled).", "Apply");
		/* Not the image of the last time: the first image which fits */
		Preferences.userNodeForPackage(GeoOptionsDialog.class).node("tools").node("GeoreferencefromImage").remove("From");
		int from = d.choice("From:", names, 0, fit.isEmpty() ? "None of the images fits the size of " + target.getTitle() : null);
		if (d.open() != Window.OK) {
			return;
		}
		ImagePlus source = sources.get(d.index(from));
		Match m = match(target, source, false);
		if (m == null) {
			GeoAnalysis.info(shell, "Georeference from Image", target.getTitle() + " (" + target.getWidth() + " x " + target.getHeight() + ") has neither the size of "
					+ source.getTitle() + " (" + source.getWidth() + " x " + source.getHeight()
					+ "), nor of its selection, nor the same proportions. For a crop, keep or restore the selection on " + source.getTitle() + ".");
			return;
		}
		if (GdalExport.projection(target) != null
				&& !MessageDialog.openQuestion(shell, "Georeference from Image", target.getTitle() + " is georeferenced. Replace the georeference?")) {
			return;
		}
		apply(target, m);
	}

	/* The open georeferenced images (without the target), the current image first */
	private static List<ImagePlus> sources(ImagePlus target) {
		List<ImagePlus> l = new ArrayList<>();
		ImagePlus current = WindowManager.getCurrentImage();
		if (current != null && current != target && georeferenced(current)) {
			l.add(current);
		}
		int[] ids = WindowManager.getIDList();
		if (ids != null) {
			for (int id : ids) {
				ImagePlus s = WindowManager.getImage(id);
				if (s != null && s != target && s != current && georeferenced(s)) {
					l.add(s);
				}
			}
		}
		return l;
	}

	/*
	 * The georeference of the source for the target: a crop (the size of the
	 * rectangle of the selection), the same size or scaled (the same extent).
	 * Strict (automatic): scaled only with the scaled calibration of ImageJ.
	 */
	private static Match match(ImagePlus target, ImagePlus source, boolean strict) {
		double[] g = GdalExport.geoTransform(source);
		if (g == null) {
			return null;
		}
		int w = source.getWidth(), h = source.getHeight(), tw = target.getWidth(), th = target.getHeight();
		Calibration sc = source.getCalibration(), tc = target.getCalibration();
		/*
		 * A north-up image made with ImageJ has the position in its calibration
		 * (copied and updated by ImageJ when the image is cropped or scaled): only the
		 * coordinate system is missing. The source: the same unit, the target inside.
		 */
		double[] t = calibrated(target, source);
		if (t != null) {
			if (sc.scaled() && Objects.equals(tc.getUnit(), sc.getUnit()) && inside(t, tw, th, g, w, h)) {
				return new Match(source, t, "position of the calibration");
			}
			if (strict) {
				return null;
			}
		}
		Roi roi = source.getRoi();
		if (roi != null && roi.isArea()) {
			Rectangle b = roi.getBounds();
			if (b.width == tw && b.height == th && (b.x != 0 || b.y != 0 || tw != w || th != h)) {
				double[] c = { g[0] + b.x * g[1] + b.y * g[2], g[1], g[2], g[3] + b.x * g[4] + b.y * g[5], g[4], g[5] };
				return new Match(source, c, "crop at " + b.x + ", " + b.y);
			}
		}
		if (tw == w && th == h) {
			/* Created images keep the calibration (or have none, e.g., a mask) */
			if (strict && tc.scaled() && !sameScale(tc, sc, 1, 1)) {
				return null;
			}
			return new Match(source, g.clone(), "same size");
		}
		double rx = (double) w / tw, ry = (double) h / th;
		if (Math.abs(rx - ry) > 0.02 * Math.max(rx, ry) || tw < 2 || th < 2) {
			return null;
		}
		if (strict && !(sc.scaled() && sameScale(tc, sc, rx, ry))) {
			return null;
		}
		double[] s = { g[0], g[1] * rx, g[2] * ry, g[3], g[4] * rx, g[5] * ry };
		return new Match(source, s, String.format(java.util.Locale.ROOT, "scaled by %.4g", 1 / rx));
	}

	/* Georeferenced with GDAL or a tool (not only calibrated) */
	private static boolean georeferenced(ImagePlus imp) {
		return GdalExport.projection(imp) != null || imp.getProperty(GdalImageJ.GEOTRANSFORM) != null;
	}

	/*
	 * The geotransform of the calibration of a north-up image in map units, else
	 * null; a measurement unit of the source (e.g. mm) converted to its map units
	 */
	private static double[] calibrated(ImagePlus imp, ImagePlus source) {
		Calibration c = imp.getCalibration();
		if (!c.scaled() || c.getUnit() == null || "pixel".equalsIgnoreCase(c.getUnit()) || "pixels".equalsIgnoreCase(c.getUnit())) {
			return null;
		}
		double[] t = GdalExport.geoTransform(imp);
		if (t != null && GdalExport.projection(imp) == null && source != null) {
			double f = GdalImageJ.unitSize(source, c.getUnit());
			if (f != 1) {
				for (int i = 0; i < t.length; i++) {
					t[i] *= f;
				}
			}
		}
		return t;
	}

	/* The extent of the target lies inside of the extent of the source (half a pixel of the source tolerance) */
	private static boolean inside(double[] t, int tw, int th, double[] g, int w, int h) {
		double[] tb = bounds(t, tw, th), sb = bounds(g, w, h);
		double tol = 0.5 * Math.max(Math.hypot(g[1], g[4]), Math.hypot(g[2], g[5]));
		return tb[0] >= sb[0] - tol && tb[1] >= sb[1] - tol && tb[2] <= sb[2] + tol && tb[3] <= sb[3] + tol;
	}

	/* minX, minY, maxX, maxY of a grid */
	private static double[] bounds(double[] g, int w, int h) {
		double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
		for (int[] c : new int[][] { { 0, 0 }, { w, 0 }, { 0, h }, { w, h } }) {
			double x = g[0] + c[0] * g[1] + c[1] * g[2], y = g[3] + c[0] * g[4] + c[1] * g[5];
			minX = Math.min(minX, x);
			minY = Math.min(minY, y);
			maxX = Math.max(maxX, x);
			maxY = Math.max(maxY, y);
		}
		return new double[] { minX, minY, maxX, maxY };
	}

	/* The calibration of the target is the one of the source scaled by the factors */
	private static boolean sameScale(Calibration t, Calibration s, double rx, double ry) {
		return Objects.equals(t.getUnit(), s.getUnit()) && Math.abs(t.pixelWidth - s.pixelWidth * rx) <= 1e-3 * s.pixelWidth * rx
				&& Math.abs(t.pixelHeight - s.pixelHeight * ry) <= 1e-3 * s.pixelHeight * ry;
	}

	private static void apply(ImagePlus target, Match m) {
		ImagePlus s = m.source();
		/* No data only for the same type (not, e.g., for a mask) */
		Double nd = null;
		Object p = s.getProperty(GdalImageJ.NODATA);
		if (p != null && s.getBitDepth() == target.getBitDepth()) {
			try {
				nd = Double.valueOf(p.toString());
			} catch (NumberFormatException e) {
				nd = null;
			}
		}
		/* The measurement unit of the image (e.g. mm, copied by ImageJ with the calibration) stays */
		String unit = target.getCalibration().getUnit();
		GdalImageJ.georeference(target, m.gt(), GdalExport.projection(s), nd);
		String[] units = GdalImageJ.measurementUnits(target);
		if (units != null && unit != null && !unit.equals(units[0]) && java.util.Arrays.asList(units).contains(unit)) {
			GdalImageJ.setMeasurementUnit(target, unit);
		}
		System.out.println("Geo: georeference of " + s.getTitle() + " passed to " + target.getTitle() + " (" + m.how() + ")");
		if (target.getWindow() != null) {
			target.repaintWindow();
		}
		GeoView.georeferenceChanged();
		GeoView.showFor(target);
	}

	/*
	 * Made in Bio7 (not opened from a file): derived images keep the file name, but
	 * not the folder; rasters read with GDAL have the source (not copied by ImageJ)
	 */
	private static boolean created(ImagePlus imp) {
		if (imp.getProperty(GdalImageJ.SOURCE) != null) {
			return false;
		}
		FileInfo fi = imp.getOriginalFileInfo();
		return fi == null || fi.directory == null || fi.directory.isEmpty();
	}
}
