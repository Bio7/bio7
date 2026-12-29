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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.prefs.Preferences;

import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.DropTarget;
import org.eclipse.swt.dnd.DropTargetAdapter;
import org.eclipse.swt.dnd.DropTargetEvent;
import org.eclipse.swt.dnd.FileTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.ImagePlus;
import ij.WindowManager;

/**
 * The geodata files dropped on the image, the GDAL view or the Layers view, and
 * the recent files of the GDAL view: rasters open with GDAL, vector files become
 * ROIs of the current georeferenced image (else a map), GPX files and point
 * clouds open with their dialogs.
 */
public final class GeoFiles {

	/** The kinds of files. */
	enum Kind {
		RASTER, VECTOR, GPX, POINT_CLOUD
	}

	/** A recent file. */
	record Recent(Path file, Kind kind) {
	}

	private static final Preferences PREFS = Preferences.userRoot().node("com/eco/bio7/geo/recent");
	private static final int MAX = 12;

	/* Vector files (a .gpkg can hold rasters too: decided when opened) */
	private static final Set<String> VECTOR = Set.of("shp", "geojson", "geojsonl", "geojsons", "topojson", "kml", "kmz", "gml", "fgb", "parquet", "sqlite", "tab", "mif",
			"dxf", "osm", "pbf", "gpkg");
	private static final Set<String> CLOUD = Set.of("las", "laz");

	private GeoFiles() {
	}

	/** Opens the vector files, GPX files and point clouds dropped on the ImageJ canvas view. */
	public static void install() {
		com.eco.bio7.image.ui.CanvasView.fileDropHandler = GeoFiles::dropOnCanvas;
	}

	/* -------------------------------------------------------------- the kind */

	private static String extension(Path file) {
		String n = file.getFileName().toString().toLowerCase(Locale.ROOT);
		int dot = n.lastIndexOf('.');
		return dot < 0 ? "" : n.substring(dot + 1);
	}

	/**
	 * The kind of a file by its extension: null for files which are no vector
	 * files, GPX files or point clouds (rasters: see {@link #kindOrRaster}).
	 */
	static Kind kind(Path file) {
		String e = extension(file);
		if (e.equals("gpx")) {
			return Kind.GPX;
		}
		if (CLOUD.contains(e)) {
			return Kind.POINT_CLOUD;
		}
		return VECTOR.contains(e) ? Kind.VECTOR : null;
	}

	/* The kind, a raster if not another kind (the views accept all files GDAL reads) */
	private static Kind kindOrRaster(Path file) {
		Kind k = kind(file);
		return k == null ? Kind.RASTER : k;
	}

	/* A GeoPackage with vector layers (else it holds only rasters, e.g., tiles); GDAL is loaded */
	private static boolean hasVectors(Path gpkg) {
		try (GdalDataset ds = Gdal.open(gpkg.toString())) {
			return ds.layers().stream().anyMatch(l -> !GeoLayerStyle.isStylesTable(l.name()));
		} catch (RuntimeException e) {
			return false;
		}
	}

	/* ------------------------------------------------------------- opening */

	/**
	 * The handler of the files dropped on the ImageJ canvas view (any thread):
	 * true if the file is a vector file, GPX file or point cloud and opens (in
	 * the UI thread); rasters are left to the canvas (GDAL opens georeferenced
	 * rasters there).
	 */
	static boolean dropOnCanvas(File f) {
		if (f == null || f.isDirectory()) {
			return false;
		}
		Path file = f.toPath();
		Kind k = kind(file);
		if (k == null) {
			return false;
		}
		Display.getDefault().asyncExec(() -> open(Display.getDefault().getActiveShell(), file, k));
		return true;
	}

	/** Opens a file of a kind (UI thread). */
	static void open(Shell shell, Path file, Kind kind) {
		if (shell == null) {
			shell = Display.getDefault().getActiveShell();
		}
		if (!Files.exists(file)) {
			GeoAnalysis.info(shell, "Open", file + " doesn't exist (anymore).");
			forget(file);
			return;
		}
		switch (kind) {
			case POINT_CLOUD -> LasRasterHandler.open(shell, file.toFile());
			case GPX -> GeoGpx.open(shell, file);
			case RASTER -> {
				if (GdalActivation.ensureLoaded(shell)) {
					GdalHandler.openRaster(shell, file);
				}
			}
			case VECTOR -> {
				if (!GdalActivation.ensureLoaded(shell)) {
					return;
				}
				if (extension(file).equals("gpkg") && !hasVectors(file)) {
					GdalHandler.openRaster(shell, file);
					return;
				}
				/* On the current georeferenced image, else as a new map */
				ImagePlus imp = WindowManager.getCurrentImage();
				if (imp != null && GdalExport.geoTransform(imp) != null) {
					GdalHandler.vectorRois(shell, imp, file);
				} else {
					GdalHandler.vectorMap(shell, file);
				}
			}
		}
	}

	/**
	 * Accepts files dropped on a control and its children (rasters, vector files,
	 * GPX files, point clouds). Controls with their own drop target are left out.
	 */
	static void dropTarget(Control c) {
		if (c.getData(DND.DROP_TARGET_KEY) == null) {
			DropTarget dt = new DropTarget(c, DND.DROP_COPY | DND.DROP_DEFAULT);
			dt.setTransfer(new Transfer[] { FileTransfer.getInstance() });
			dt.addDropListener(new DropTargetAdapter() {
				@Override
				public void dragEnter(DropTargetEvent e) {
					if (e.detail == DND.DROP_DEFAULT || e.detail == DND.DROP_MOVE) {
						e.detail = DND.DROP_COPY;
					}
				}

				@Override
				public void drop(DropTargetEvent e) {
					dropped(c.getShell(), e.data);
				}
			});
		}
		if (c instanceof Composite p) {
			for (Control child : p.getChildren()) {
				dropTarget(child);
			}
		}
	}

	/** Opens the dropped files (the data of a FileTransfer). */
	static void dropped(Shell shell, Object data) {
		if (!(data instanceof String[] files)) {
			return;
		}
		for (String f : files) {
			Path file = Path.of(f);
			if (!Files.isDirectory(file)) {
				Kind k = kindOrRaster(file);
				/* One after the other (each may show a dialog) */
				Display.getDefault().asyncExec(() -> open(shell, file, k));
			}
		}
	}

	/* -------------------------------------------------------------- recent */

	/** Remembers a file opened as kind (the first of the recent files). */
	static void remember(Path file, Kind kind) {
		if (file == null) {
			return;
		}
		Path abs = file.toAbsolutePath().normalize();
		/* Not the temporary files (e.g., the points of a table) */
		if (abs.startsWith(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize())) {
			return;
		}
		List<Recent> l = recent();
		l.removeIf(r -> r.file().equals(abs));
		l.add(0, new Recent(abs, kind));
		save(l);
	}

	private static void forget(Path file) {
		List<Recent> l = recent();
		l.removeIf(r -> r.file().equals(file.toAbsolutePath().normalize()));
		save(l);
	}

	/** The recent files, the last opened first. */
	static List<Recent> recent() {
		List<Recent> l = new ArrayList<>();
		for (String line : PREFS.get("files", "").split("\n")) {
			int tab = line.indexOf('\t');
			if (tab <= 0) {
				continue;
			}
			try {
				l.add(new Recent(Path.of(line.substring(tab + 1)), Kind.valueOf(line.substring(0, tab))));
			} catch (RuntimeException e) {
				/* Not readable */
			}
		}
		return l;
	}

	static void clear() {
		save(List.of());
	}

	private static void save(List<Recent> l) {
		StringBuilder s = new StringBuilder();
		for (int i = 0; i < Math.min(MAX, l.size()); i++) {
			s.append(s.length() > 0 ? "\n" : "").append(l.get(i).kind().name()).append('\t').append(l.get(i).file());
		}
		PREFS.put("files", s.toString());
	}

	/** The text of a recent file in a menu: the name and the folder. */
	static String menuText(Recent r) {
		Path parent = r.file().getParent();
		String kind = switch (r.kind()) {
			case RASTER -> "raster";
			case VECTOR -> "vectors";
			case GPX -> "GPX";
			case POINT_CLOUD -> "point cloud";
		};
		return r.file().getFileName() + "  (" + kind + (parent == null || parent.getFileName() == null ? "" : ", " + parent.getFileName()) + ")";
	}
}
