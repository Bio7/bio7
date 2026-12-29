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

import java.nio.file.Path;
import java.util.Locale;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.VectorLayer;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;

/**
 * GPS tracks (GPX): the waypoints, routes and tracks as ROIs of the current
 * image, of a new image with a background map of their area or as a layer of
 * WorldWind; the ROIs as waypoints and tracks.
 */
final class GeoGpx {

	private static final String MAP = "A new image with a background map (OpenStreetMap, OpenTopoMap, satellite, ...)";
	private static final String OPEN_TITLE = "Open GPS Track (GPX)", EXPORT_TITLE = "Export ROIs as GPX";

	private GeoGpx() {
	}

	/**
	 * True for the point layers of a GPX file that repeat the routes and tracks
	 * (route_points, track_points: every point of a track as feature).
	 */
	static boolean skipLayer(Path file, String layer) {
		return file != null && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gpx") && ("track_points".equals(layer) || "route_points".equals(layer));
	}

	static void open(Shell shell) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		FileDialog fd = new FileDialog(shell, SWT.OPEN);
		fd.setText(OPEN_TITLE);
		fd.setFilterNames(new String[] { "GPX files", "All files" });
		fd.setFilterExtensions(new String[] { "*.gpx;*.GPX", "*" });
		String f = fd.open();
		if (f != null) {
			open(shell, Path.of(f));
		}
	}

	/** Opens a GPX file: on the current georeferenced image, a new map or only in WorldWind. */
	static void open(Shell shell, Path file) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		GeoFiles.remember(file, GeoFiles.Kind.GPX);
		/* The area (longitude/latitude) and the content of the waypoints, routes and tracks */
		double[] box = { Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
		StringBuilder content = new StringBuilder();
		try (GdalDataset ds = Gdal.open(file.toString())) {
			for (VectorLayer l : ds.layers()) {
				long n = l.featureCount();
				if (skipLayer(file, l.name()) || n <= 0) {
					continue;
				}
				content.append(content.length() > 0 ? ", " : "").append(n).append(' ').append(n == 1 ? l.name().replaceAll("s$", "") : l.name());
				double[] e = l.extent();
				if (e != null) {
					box[0] = Math.min(box[0], e[0]);
					box[1] = Math.min(box[1], e[1]);
					box[2] = Math.max(box[2], e[2]);
					box[3] = Math.max(box[3], e[3]);
				}
			}
		} catch (RuntimeException e) {
			GeoAnalysis.info(shell, OPEN_TITLE, file.getFileName() + " could not be read: " + e.getMessage());
			return;
		}
		if (box[0] > box[2]) {
			GeoAnalysis.info(shell, OPEN_TITLE, file.getFileName() + " has no waypoints, routes or tracks.");
			return;
		}
		ImagePlus current = WindowManager.getCurrentImage();
		boolean geo = current != null && GdalExport.geoTransform(current) != null && GdalExport.projection(current) != null;
		String[] targets = geo ? new String[] { "The current image (" + current.getTitle() + ")", MAP, "Only WorldWind" }
				: new String[] { MAP, "Only WorldWind" };
		GeoOptionsDialog d = new GeoOptionsDialog(shell, OPEN_TITLE,
				file.getFileName() + ": " + content + ". The waypoints, routes and tracks become ROIs of an image (with their GPX fields as attributes) "
						+ "and can be shown in WorldWind as a layer.",
				"Open");
		int target = d.choice("Show on:", targets, 0,
				"The current georeferenced image (it can be extended if the track reaches beyond it), a new image with a background map "
						+ "(the New Georeferenced Image dialog opens at the area of the track: choose the map and the detail) or only WorldWind");
		int ww = d.check("Also as a layer in WorldWind", false, "Adds the waypoints, routes and tracks as a layer to the WorldWind globe (opens the view)");
		if (d.open() != Window.OK) {
			return;
		}
		int t = d.index(target) + (geo ? 0 : 1);
		boolean toWorldWind = t == 2 || d.bool(ww);
		if (t == 0) {
			GdalHandler.run("ROIs of " + file.getFileName(), shell, () -> {
				if (GdalHandler.extendIfNeeded(shell, current, java.util.List.of(file))) {
					org.eclipse.swt.widgets.Display.getDefault().syncExec(() -> addRois(file, current));
				}
			});
		} else if (t == 1) {
			/* A margin around the track (at least about 200 m) */
			double mx = Math.max(0.002, (box[2] - box[0]) * 0.08), my = Math.max(0.002, (box[3] - box[1]) * 0.08);
			double[] area = { box[0] - mx, Math.max(-85, box[1] - my), box[2] + mx, Math.min(85, box[3] + my) };
			GeoNewImage.create(shell, area, imp -> addRois(file, imp));
		}
		if (toWorldWind && GdalHandler.openWorldWind(shell)) {
			GdalHandler.run("WorldWind: " + file.getFileName(), shell, () -> {
				GdalHandler.waitForWorldWind();
				int n = GdalWorldWind.addVector(file);
				System.out.println("Geo: " + n + " features of " + file.getFileName() + " in WorldWind");
			});
		}
	}

	/* The waypoints, routes and tracks as ROIs of the image (UI thread) */
	private static void addRois(Path file, ImagePlus imp) {
		try {
			RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
			int n = GdalImageJ.addVectorRois(file, imp, rm);
			rm.runCommand(imp, "Show All");
			GeoAttributes.refresh(imp);
			System.out.println("Geo: " + n + " ROIs of " + file.getFileName());
		} catch (RuntimeException e) {
			GeoAnalysis.info(org.eclipse.swt.widgets.Display.getDefault().getActiveShell(), OPEN_TITLE, e.getMessage());
		}
	}

	/* The extent of the ROIs in map coordinates {minX, minY, maxX, maxY} */
	private static double[] extent(ImagePlus imp, Roi[] rois) {
		double[] gt = GdalExport.geoTransform(imp);
		double[] e = { Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
		for (Roi r : rois) {
			java.awt.geom.Rectangle2D b = r.getFloatBounds();
			for (double[] c : new double[][] { { b.getMinX(), b.getMinY() }, { b.getMaxX(), b.getMinY() }, { b.getMinX(), b.getMaxY() }, { b.getMaxX(), b.getMaxY() } }) {
				double x = gt[0] + c[0] * gt[1] + c[1] * gt[2], y = gt[3] + c[0] * gt[4] + c[1] * gt[5];
				e[0] = Math.min(e[0], x);
				e[1] = Math.min(e[1], y);
				e[2] = Math.max(e[2], x);
				e[3] = Math.max(e[3], y);
			}
		}
		return e;
	}

	/** The ROIs of the ROI Manager (else of the overlay) of the current image as GPX: points as waypoints, lines and outlines as tracks. */
	static void export(Shell shell) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null || GdalExport.geoTransform(imp) == null || GdalExport.projection(imp) == null) {
			GeoAnalysis.info(shell, EXPORT_TITLE, (imp == null ? "No image is open." : imp.getTitle() + " has no coordinate system.")
					+ " GPX needs a georeferenced image with a coordinate system (e.g., Open GPS Track or New Georeferenced Image).");
			return;
		}
		Roi[] rois = GdalExportDialog.rois(imp);
		if (rois.length == 0) {
			GeoAnalysis.info(shell, EXPORT_TITLE, "There are no ROIs in the ROI Manager (or in the overlay of " + imp.getTitle() + ").");
			return;
		}
		/* The terrain models for the elevations: the open georeferenced images with one channel (the current one first) */
		java.util.List<ImagePlus> models = new java.util.ArrayList<>();
		if (GeoElevation.isModel(imp) && imp.getBitDepth() != 8) {
			models.add(imp);
		}
		int[] ids = WindowManager.getIDList();
		for (int id : ids == null ? new int[0] : ids) {
			ImagePlus m = WindowManager.getImage(id);
			if (m != null && m != imp && GeoElevation.isModel(m) && m.getBitDepth() != 8) {
				models.add(m);
			}
		}
		String[] sources = new String[models.size() + 2];
		sources[0] = "None (the ele attributes of the ROIs)";
		for (int i = 0; i < models.size(); i++) {
			sources[i + 1] = models.get(i).getTitle() + (models.get(i) == imp ? " (this image)" : "");
		}
		sources[sources.length - 1] = "A terrain model file (chosen after OK)";
		GeoOptionsDialog d = new GeoOptionsDialog(shell, EXPORT_TITLE,
				"The ROIs of " + imp.getTitle() + " as GPX: points as waypoints, lines and the outlines of areas as tracks (longitude/latitude), "
						+ "optionally with the elevation of a terrain model (DEM) at each waypoint and track point.",
				"Export");
		int source = d.choice("Elevation from:", sources, models.isEmpty() ? 0 : 1,
				"A terrain model (DEM): an open georeferenced image with one channel (16-bit or 32-bit, any coordinate system) or a raster file "
						+ "(GeoTIFF, ASCII grid, HGT, ...; only the area of the ROIs is read). The elevations are interpolated between the pixels");
		int spacing = d.text("Track points every (map units):", "",
				"Adds points along the lines of the ROIs so that the elevation follows the terrain (e.g., 10 for 10 m in a projected system, "
						+ "degrees in longitude/latitude); empty: only the vertices of the ROIs (e.g., of an imported GPS track)");
		if (d.open() != Window.OK) {
			return;
		}
		double step;
		try {
			String sp = d.get(spacing).trim().replace(',', '.');
			step = sp.isEmpty() ? 0 : Double.parseDouble(sp);
		} catch (NumberFormatException e) {
			GeoAnalysis.info(shell, EXPORT_TITLE, "The distance of the track points is not a number: " + d.get(spacing));
			return;
		}
		int si = d.index(source);
		ImagePlus model = si >= 1 && si <= models.size() ? models.get(si - 1) : null;
		Path modelFile = null;
		if (si == sources.length - 1) {
			FileDialog md = new FileDialog(shell, SWT.OPEN);
			md.setText("Terrain Model (DEM) for the Elevations");
			String[][] filters = GeoFormats.filters("Raster files", GeoFormats.RASTER);
			md.setFilterNames(filters[0]);
			md.setFilterExtensions(filters[1]);
			String mf = md.open();
			if (mf == null) {
				return;
			}
			modelFile = Path.of(mf);
		}
		FileDialog fd = new FileDialog(shell, SWT.SAVE);
		fd.setText(EXPORT_TITLE);
		fd.setFilterExtensions(new String[] { "*.gpx" });
		fd.setFileName(GdalExport.layerName(imp.getTitle().replaceFirst("\\.[A-Za-z0-9]{2,5}$", "")) + ".gpx");
		fd.setOverwrite(true);
		String f = fd.open();
		if (f == null) {
			return;
		}
		Path target = Path.of(f.toLowerCase(Locale.ROOT).endsWith(".gpx") ? f : f + ".gpx");
		Path demFile = modelFile;
		GdalHandler.run("GPX of " + imp.getTitle(), shell, () -> {
			String wkt = GdalExport.projection(imp);
			GeoElevation ele = model != null ? GeoElevation.of(model, wkt) : demFile != null ? GeoElevation.of(demFile, wkt, extent(imp, rois)) : null;
			GdalExport.Result r;
			try {
				r = GdalExport.exportGpx(imp, rois, target, ele, step);
			} finally {
				if (ele != null) {
					ele.close();
				}
			}
			System.out.println("Geo: " + target + ": " + r.describe());
			for (String w : r.warnings()) {
				System.out.println("Geo: " + w);
			}
		});
	}
}
