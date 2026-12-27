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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;

import ij.ImagePlus;
import ij.WindowManager;

/**
 * Builds the overviews (pyramids) of a raster file with GDAL (as gdaladdo): an
 * external .ovr file next to the raster (the raster is not changed) or inside a
 * GeoTIFF. With overviews the zoomed out levels of a large raster are read at
 * once instead of being computed from the full resolution.
 */
final class GeoOverviews {

	private static final String TITLE = "Build Overviews";
	/* The smallest overview has at most this size (as gdaladdo) */
	private static final int MIN_SIZE = 256;
	private static final String[] RESAMPLING = { "AVERAGE", "NEAREST", "MODE", "BILINEAR", "CUBIC" };
	private static final String[] RESAMPLING_LABELS = { "Average (continuous values, e.g. elevation, images)", "Nearest (classes: the value of a pixel)",
			"Mode (classes: the most frequent value)", "Bilinear", "Cubic" };
	private static final String[] COMPRESSION = { "DEFLATE", "ZSTD", "LZW", "NONE" };

	private GeoOverviews() {
	}

	/** Chooses a raster file and builds its overviews (UI thread). */
	static void build(Shell shell) {
		FileDialog fd = new FileDialog(shell, SWT.OPEN);
		fd.setText("Build the overviews of a raster file");
		String[][] f = GeoFormats.filters("Raster files", GeoFormats.RASTER);
		fd.setFilterNames(f[0]);
		fd.setFilterExtensions(f[1]);
		String chosen = fd.open();
		if (chosen != null) {
			build(shell, Path.of(chosen), null);
		}
	}

	/** The overview factors of a raster: 2, 4, 8, ... until the overview has at most MIN_SIZE pixels in width and height. */
	static int[] factors(int width, int height) {
		List<Integer> l = new ArrayList<>();
		long max = Math.max(width, height);
		int fct = 2;
		l.add(fct);
		while ((max + fct - 1) / fct > MIN_SIZE && fct < 1 << 20) {
			fct *= 2;
			l.add(fct);
		}
		return l.stream().mapToInt(Integer::intValue).toArray();
	}

	/**
	 * Asks how to build the overviews of a raster file and builds them in a job
	 * (UI thread); then: run on the UI thread after a successful build (may be null).
	 */
	static void build(Shell shell, Path file, Runnable then) {
		int width, height, bands, existing;
		String driver, own;
		boolean classes, floating;
		try (GdalDataset ds = Gdal.open(file.toString())) {
			if (ds.bandCount() == 0) {
				GeoAnalysis.info(shell, TITLE, file.getFileName() + " has no raster bands.");
				return;
			}
			width = ds.width();
			height = ds.height();
			bands = ds.bandCount();
			existing = ds.band(1).overviewCount();
			driver = ds.driverName();
			/* A raster with a colour table holds classes */
			classes = ds.band(1).colorTable() != null;
			floating = ds.band(1).dataType().isFloat();
			own = ds.metadata("IMAGE_STRUCTURE").getOrDefault("COMPRESSION", "");
		} catch (RuntimeException | LinkageError e) {
			GeoAnalysis.info(shell, TITLE, file.getFileName() + " could not be opened: " + e.getMessage());
			return;
		}
		int[] factors = factors(width, height);
		boolean tiff = "GTiff".equals(driver) && Files.isWritable(file);
		Path ovr = Path.of(file + ".ovr");
		StringBuilder levels = new StringBuilder();
		for (int fct : factors) {
			levels.append(levels.length() == 0 ? "" : ", ").append(fct).append(" (").append((width + fct - 1) / fct).append(" x ").append((height + fct - 1) / fct).append(')');
		}
		String text = file.getFileName() + ": " + width + " x " + height + " pixels, " + bands + (bands == 1 ? " band" : " bands") + " (" + driver + ").\n"
				+ (existing > 0 ? "The file has " + existing + (existing == 1 ? " overview" : " overviews") + ": they are computed again.\n" : "The file has no overviews.\n")
				+ "Overviews (factor and size): " + levels + ".\n"
				+ "The external file " + ovr.getFileName() + " is written next to the raster; the raster itself is not changed (delete the .ovr file to remove the overviews).";
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, text, "Build");
		String[] where = tiff ? new String[] { "External file (" + ovr.getFileName() + ", the raster is not changed)", "Inside the GeoTIFF (changes the raster file)" }
				: new String[] { "External file (" + ovr.getFileName() + ", the raster is not changed)" };
		int place = d.choice("Write:", where, 0, "Inside the GeoTIFF: the overviews are added to the file itself (it can't be undone easily; programs which can't read overviews ignore them)");
		d.fix(place);
		int resampling = d.choice("Resampling:", RESAMPLING_LABELS, classes ? 1 : 0, "Average for continuous values; nearest or mode for classified rasters (no new class values)");
		d.fix(resampling);
		/* The compression of the raster if it is one of the list */
		int ownIndex = java.util.Arrays.asList(COMPRESSION).indexOf(own.toUpperCase(Locale.ROOT));
		int compression = d.choice("Compression (external file):", COMPRESSION, Math.max(0, ownIndex), "The compression of the .ovr file (inside a GeoTIFF the overviews get the compression of the file)");
		d.fix(compression);
		if (d.open() != Window.OK) {
			return;
		}
		boolean inside = d.index(place) == 1;
		String method = RESAMPLING[d.index(resampling)];
		String compress = COMPRESSION[d.index(compression)];
		if (inside && isOpen(file)) {
			GeoAnalysis.info(shell, TITLE, file.getFileName() + " is open in ImageJ: please close its images first (or write an external .ovr file).");
			return;
		}
		boolean isFloat = floating;
		Job job = new Job("GDAL: " + TITLE + " of " + file.getFileName()) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask(TITLE + " of " + file.getFileName(), 1000);
				int[] done = { 0 };
				long start = System.nanoTime();
				boolean[] ok = { false };
				try {
					if (!inside) {
						set("COMPRESS_OVERVIEW", compress);
						set("PREDICTOR_OVERVIEW", "NONE".equals(compress) ? null : isFloat ? "3" : "2");
						set("BIGTIFF_OVERVIEW", "IF_SAFER");
					}
					set("GDAL_NUM_THREADS", "ALL_CPUS");
					try (GdalDataset ds = inside ? Gdal.openForUpdate(file.toString()) : Gdal.open(file.toString())) {
						ds.buildOverviews(method, factors, complete -> {
							int w = (int) Math.round(Math.max(0, Math.min(1, complete)) * 1000);
							if (w > done[0]) {
								monitor.worked(w - done[0]);
								done[0] = w;
							}
							return !monitor.isCanceled();
						});
					}
					ok[0] = true;
				} catch (RuntimeException | LinkageError e) {
					String msg = monitor.isCanceled() ? "Cancelled: the overviews of " + file.getFileName() + " are incomplete" + (inside ? "." : " (delete " + ovr.getFileName() + ").")
							: e.getMessage() == null ? e.toString() : e.getMessage();
					Display.getDefault().asyncExec(() -> MessageDialog.openError(shell, TITLE, msg));
				} finally {
					set("COMPRESS_OVERVIEW", null);
					set("PREDICTOR_OVERVIEW", null);
					set("BIGTIFF_OVERVIEW", null);
					set("GDAL_NUM_THREADS", null);
					monitor.done();
				}
				if (ok[0]) {
					double s = (System.nanoTime() - start) / 1e9;
					System.out.println(String.format(Locale.ROOT, "Geo: %d overviews of %s (%s, %s) in %.1f s%s", factors.length, file.getFileName(), method.toLowerCase(Locale.ROOT),
							inside ? "inside the file" : ovr.getFileName() + ", " + compress.toLowerCase(Locale.ROOT), s,
							isOpen(file) ? "; images of the file opened before don't use them until opened again" : ""));
					if (then != null) {
						Display.getDefault().asyncExec(then);
					}
				}
				return monitor.isCanceled() ? Status.CANCEL_STATUS : Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	private static void set(String key, String value) {
		try {
			Gdal.setConfigOption(key, value);
		} catch (RuntimeException e) {
			/* Not set */
		}
	}

	/* Is an image of the file open (read with GDAL)? */
	private static boolean isOpen(Path file) {
		int[] ids = WindowManager.getIDList();
		if (ids == null) {
			return false;
		}
		String p = file.toAbsolutePath().normalize().toString();
		for (int id : ids) {
			ImagePlus imp = WindowManager.getImage(id);
			Object src = imp == null ? null : imp.getProperty(GdalImageJ.SOURCE);
			if (src != null) {
				try {
					if (Path.of(src.toString()).toAbsolutePath().normalize().toString().equals(p)) {
						return true;
					}
				} catch (RuntimeException e) {
					/* Not a path */
				}
			}
		}
		return false;
	}
}
