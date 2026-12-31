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
import java.nio.file.Path;
import java.util.Locale;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;

import ij.IJ;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.plugin.RoiScaler;

/**
 * Large rasters: opened as a level in memory with the pyramid view (the full
 * resolution when zoomed in), and a region of the full resolution extracted as
 * georeferenced image.
 */
final class GeoLargeRaster {

	private static final String TITLE = "Open a Large Raster";

	private GeoLargeRaster() {
	}

	/** True if the raster is larger than an image read at once (more than {@link GdalImageJ#MAX_PIXELS} pixels). */
	static boolean isLarge(Path file) {
		try (GdalDataset ds = Gdal.open(file.toString())) {
			return (long) ds.width() * ds.height() > GdalImageJ.MAX_PIXELS;
		} catch (RuntimeException e) {
			return false;
		}
	}

	/** Asks for the level in memory and opens the raster with the pyramid view (UI thread). */
	static void open(Shell shell, Path file) {
		GeoPyramid p;
		try {
			p = GeoPyramid.open(file.toString());
		} catch (RuntimeException e) {
			GeoAnalysis.info(shell, TITLE, e.getMessage());
			return;
		}
		long free = IJ.maxMemory() - IJ.currentMemory();
		int n = p.levelCount();
		String[] labels = new String[n];
		int suggested = suggestedLevel(p, free);
		for (int l = n - 1; l >= 0; l--) {
			labels[l] = "Level " + l + ": " + p.width(l) + " x " + p.height(l) + " (" + mb(p.imageBytes(l)) + (l > p.overviews ? ", computed" : l == 0 ? ", full resolution" : "") + ")";
		}
		String type = p.rgb ? "RGB" : p.bitDepth + " bit" + (p.bands > 1 ? ", " + p.bands + " bands" : "");
		String overviews = p.overviews == 0
				? "The file has no overviews: the zoomed out levels are computed from the full resolution (slow for very large files)."
				: "The file has " + p.overviews + (p.overviews == 1 ? " overview." : " overviews.");
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, file.getFileName() + ": " + p.width + " x " + p.height + " pixels (" + type + ", " + mb(p.imageBytes(0))
				+ " at full resolution).\n" + overviews + "\nThe image holds the chosen level (for ROIs, measurements and the analyses); the pyramid view shows the finer levels up to the full resolution when zoomed in.", "Open");
		int level = d.choice("Level in memory:", labels, suggested, "The level read into memory; free memory: " + mb(free));
		d.fix(level);
		int pyramid = d.check("Pyramid view (the full resolution when zoomed in)", true, null);
		int build = p.overviews > 0 ? -1
				: d.check("Build overviews first (writes " + file.getFileName() + ".ovr next to the raster, which is not changed)", false,
						"Builds the overviews once (as gdaladdo; the next dialog asks how): zooming out and opening are then much faster");
		if (build >= 0) {
			/* Writes a file: never ticked from the last time */
			d.fix(build);
		}
		if (d.open() != Window.OK) {
			p.close();
			return;
		}
		if (build >= 0 && d.bool(build)) {
			p.close();
			GeoOverviews.build(shell, file, () -> open(shell, file));
			return;
		}
		int l = d.index(level);
		boolean view = d.bool(pyramid);
		if (p.imageBytes(l) > free * 0.8) {
			p.close();
			GeoAnalysis.info(shell, TITLE, "Level " + l + " (" + mb(p.imageBytes(l)) + ") does not fit into the free memory (" + mb(free) + "): choose a smaller level.");
			return;
		}
		GdalHandler.run("Open " + file.getFileName(), shell, () -> {
			String title = file.getFileName() + (view && l > 0 ? " (pyramid)" : l > 0 ? " (level " + l + ")" : "");
			ImagePlus imp;
			try {
				imp = p.image(title, l);
			} catch (RuntimeException e) {
				p.close();
				throw e;
			}
			Display.getDefault().syncExec(() -> {
				if (view && l > 0) {
					GeoPyramidView.attach(p, l, imp);
				} else {
					p.close();
				}
				imp.show();
			});
			GeoView.showFor(imp);
			System.out.println("Geo: " + file.getFileName() + ": level " + l + " (" + p.width(l) + " x " + p.height(l) + ") of " + p.width + " x " + p.height
					+ (view && l > 0 ? ", pyramid view" : ""));
		});
	}

	/* The finest level of at most 16 million pixels which fits into a quarter of the free memory */
	private static int suggestedLevel(GeoPyramid p, long free) {
		int suggested = p.levelCount() - 1;
		for (int l = p.levelCount() - 1; l >= 0; l--) {
			if ((long) p.width(l) * p.height(l) <= 16_000_000L && p.imageBytes(l) < free / 4) {
				suggested = l;
			}
		}
		return suggested;
	}

	/**
	 * Opens a large raster without asking (e.g. the results of a job): the
	 * suggested level in memory with the pyramid view. Not in the UI thread.
	 */
	static ImagePlus openWithPyramid(Path file, String title) {
		GeoPyramid p = GeoPyramid.open(file.toString());
		int l = suggestedLevel(p, IJ.maxMemory() - IJ.currentMemory());
		ImagePlus imp;
		try {
			imp = p.image(title + (l > 0 ? " (pyramid)" : ""), l);
		} catch (RuntimeException e) {
			p.close();
			throw e;
		}
		Display.getDefault().syncExec(() -> {
			if (l > 0) {
				GeoPyramidView.attach(p, l, imp);
			} else {
				p.close();
			}
			imp.show();
		});
		GeoView.showFor(imp);
		System.out.println("Geo: " + file.getFileName() + ": level " + l + " (" + p.width(l) + " x " + p.height(l) + ") of " + p.width + " x " + p.height
				+ (l > 0 ? ", pyramid view" : ""));
		return imp;
	}

	/**
	 * Extracts the selection (or the whole image) of an image read from a level or
	 * a part of a raster at the full resolution of the raster as new georeferenced
	 * image (UI thread).
	 */
	static void extract(Shell shell) {
		String title = "Extract Region at Full Resolution";
		ImagePlus imp = WindowManager.getCurrentImage();
		Object src = imp == null ? null : imp.getProperty(GdalImageJ.SOURCE);
		if (src == null) {
			GeoAnalysis.info(shell, title, "Please open a raster with GDAL (a large raster: a level of it) and select the region to extract.");
			return;
		}
		GeoPyramid p;
		try {
			p = GeoPyramid.open(src.toString());
		} catch (RuntimeException e) {
			GeoAnalysis.info(shell, title, "The raster of " + imp.getTitle() + " could not be opened: " + e.getMessage());
			return;
		}
		p.close();
		double[] gt = GdalExport.geoTransform(imp);
		if (gt == null || p.geoTransform == null) {
			GeoAnalysis.info(shell, title, imp.getTitle() + " or its raster is not georeferenced.");
			return;
		}
		/* The position of the image in the raster (from the geotransforms: also for parts read before) */
		double[] g = p.geoTransform;
		double fx = gt[1] / g[1], fy = gt[5] / g[5];
		double ox = (gt[0] - g[0]) / g[1], oy = (gt[3] - g[3]) / g[5];
		if (Math.abs(fx - 1) < 1e-9 && Math.abs(fy - 1) < 1e-9) {
			GeoAnalysis.info(shell, title, imp.getTitle() + " has the full resolution of its raster already.");
			return;
		}
		Roi roi = imp.getRoi();
		Rectangle r = roi != null && roi.isArea() ? roi.getBounds() : new Rectangle(0, 0, imp.getWidth(), imp.getHeight());
		int x0 = (int) Math.max(0, Math.floor(ox + r.x * fx)), y0 = (int) Math.max(0, Math.floor(oy + r.y * fy));
		int x1 = (int) Math.min(p.width, Math.ceil(ox + (r.x + r.width) * fx)), y1 = (int) Math.min(p.height, Math.ceil(oy + (r.y + r.height) * fy));
		int w = x1 - x0, h = y1 - y0;
		if (w < 1 || h < 1) {
			GeoAnalysis.info(shell, title, "The selection is outside of the raster.");
			return;
		}
		long bytes = (long) w * h * (p.bitDepth == 8 ? 1 : p.bitDepth == 16 ? 2 : 4) * p.slices();
		long free = IJ.maxMemory() - IJ.currentMemory();
		if (bytes > free * 0.6 || (long) w * h > Integer.MAX_VALUE - 64) {
			GeoAnalysis.info(shell, title, "The region (" + w + " x " + h + " pixels, " + mb(bytes) + ") does not fit into the free memory (" + mb(free) + "): select a smaller region.");
			return;
		}
		String name = imp.getTitle().replaceAll(" \\((pyramid|level \\d+)\\)$", "");
		String t = name.replaceAll("\\.[^.]*$", "") + "_" + x0 + "_" + y0 + "_" + w + "x" + h;
		Roi copy = roi != null && roi.isArea() && roi.getType() != Roi.RECTANGLE ? (Roi) roi.clone() : null;
		GdalHandler.run("Extract " + t, shell, () -> {
			ImagePlus out = p.image(t, x0, y0, w, h, w, h);
			if (copy != null) {
				/* The selection at the full resolution */
				Roi s = RoiScaler.scale(copy, fx, fy, false);
				s.setLocation(ox + r.x * fx - x0, oy + r.y * fy - y0);
				out.setRoi(s);
			}
			Display.getDefault().syncExec(out::show);
			GeoView.showFor(out);
			System.out.println("Geo: " + t + ": " + w + " x " + h + " pixels at full resolution of " + name);
		});
	}

	private static String mb(long bytes) {
		return bytes >= 1L << 30 ? String.format(Locale.ROOT, "%.1f GB", bytes / (double) (1L << 30)) : String.format(Locale.ROOT, "%.0f MB", Math.max(1, bytes / (double) (1L << 20)));
	}
}
