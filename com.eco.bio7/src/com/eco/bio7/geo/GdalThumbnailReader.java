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
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDriver;
import com.eco.bio7.gdal.ui.GdalActivation;
import com.eco.bio7.gdal.ui.GdalPreferences;

import ij.ImagePlus;

/**
 * GDAL in the thumbnail viewer plugin (if GDAL is activated): GeoTIFFs and the rasters
 * of the drivers of GDAL (e.g. ASCII grids, ERDAS Imagine, NetCDF, JPEG 2000). Formats
 * which ImageJ reads (JPEG, PNG, GIF, BMP) are offered only as GeoTIFF.
 * <p>
 * The plugin needs no class of Bio7 and Bio7 none of the plugin: the reader is an
 * object in the list of the system property "ijthumbs.readers", the plugin calls its
 * public methods (name, description, isAvailable, accepts, thumbnail, open) by
 * reflection.
 */
public final class GdalThumbnailReader {

	/* The list of the readers of applications for the thumbnail viewer plugin */
	private static final String SHARED_READERS = "ijthumbs.readers";

	/* The rasters if GDAL is not loaded yet (the drivers of GDAL are used when it is loaded) */
	private static final Set<String> DEFAULT = new HashSet<String>(Arrays.asList(".asc", ".img", ".nc", ".hdf", ".h5", ".he5", ".jp2", ".vrt", ".dem",
			".grd", ".bil", ".bip", ".bsq", ".ecw", ".sid", ".ntf", ".dt0", ".dt1", ".dt2", ".hgt", ".rst", ".sdat", ".grib", ".grb", ".grb2", ".kea",
			".rsw", ".mbtiles", ".gpkg", ".xyz", ".ers", ".n1", ".mpr", ".mpl"));

	static {
		/* The rasters of the open dialog of the GDAL view */
		for (String[] group : GeoFormats.RASTER) {
			for (int i = 1; i < group.length; i++) {
				DEFAULT.add("." + group[i].toLowerCase(Locale.ROOT));
			}
		}
	}

	/* Read by ImageJ (a TIFF only as GeoTIFF, an image only with a world file) or not rasters */
	private static final Set<String> EXCLUDED = new HashSet<String>(Arrays.asList(".jpg", ".jpeg", ".png", ".gif", ".bmp", ".tif", ".tiff", ".txt",
			".xml", ".json", ".csv", ".zip", ".gz", ".pdf", ".html", ".htm", ".zarr", ".fits", ".fit", ".fts", ".dcm", ".ovr", ".aux", ".webp", ".jxl",
			".avif", ".heic", ".exr"));

	/* Images which GDAL reads georeferenced if they have a world file (or an .aux.xml file) */
	private static final Set<String> WORLD_FILE_IMAGES = new HashSet<String>(Arrays.asList(".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".jxl",
			".avif", ".heic", ".exr"));

	private static volatile Set<String> extensions;

	private static final GdalThumbnailReader INSTANCE = new GdalThumbnailReader();

	/** Adds GDAL to the readers of the thumbnail viewer plugin. */
	@SuppressWarnings("unchecked")
	public static void register() {
		synchronized (System.getProperties()) {
			Object value = System.getProperties().get(SHARED_READERS);
			List<Object> list;
			if (value instanceof List) {
				list = (List<Object>) value;
			} else {
				list = new java.util.concurrent.CopyOnWriteArrayList<Object>();
				System.getProperties().put(SHARED_READERS, list);
			}
			list.removeIf(o -> o.getClass().getName().equals(GdalThumbnailReader.class.getName()));
			list.add(INSTANCE);
		}
	}

	public String name() {
		return "GDAL";
	}

	public String description() {
		return "georeferenced, calibrated in map units";
	}

	public boolean isAvailable() {
		return Gdal.isLoaded() || GdalPreferences.isEnabled();
	}

	public boolean accepts(File file) {
		if (file.isDirectory()) {
			return false;
		}
		String name = file.getName().toLowerCase(Locale.ROOT);
		int dot = name.lastIndexOf('.');
		String ext = dot >= 0 ? name.substring(dot) : "";
		if (ext.equals(".tif") || ext.equals(".tiff")) {
			return isGeoTiff(file);
		}
		if (WORLD_FILE_IMAGES.contains(ext)) {
			return hasWorldFile(file, ext);
		}
		return !EXCLUDED.contains(ext) && extensions().contains(ext);
	}

	/*
	 * A world file of the image (e.g. name.jgw, name.jpgw, name.wld, name.pgw) or
	 * an .aux.xml file (GDAL's georeference)
	 */
	private static boolean hasWorldFile(File file, String ext) {
		String name = file.getName();
		String base = name.substring(0, name.length() - ext.length());
		File dir = file.getParentFile();
		String e = ext.substring(1);
		String short3 = e.length() >= 3 ? "" + e.charAt(0) + e.charAt(e.length() - 1) + "w" : e + "w";
		for (String suffix : new String[] { short3, e + "w", "wld" }) {
			/* The extension of the world file in lower or upper case */
			if (new File(dir, base + "." + suffix).isFile() || new File(dir, base + "." + suffix.toUpperCase(Locale.ROOT)).isFile()) {
				return true;
			}
		}
		return new File(dir, name + ".aux.xml").isFile();
	}

	/* The extensions of the raster drivers of GDAL (if it is loaded) */
	private static Set<String> extensions() {
		Set<String> s = extensions;
		if (s != null) {
			return s;
		}
		if (!Gdal.isLoaded()) {
			return DEFAULT;
		}
		s = new HashSet<String>(DEFAULT);
		try {
			for (GdalDriver d : Gdal.drivers()) {
				if (d.raster()) {
					for (String e : d.extensions().split("\\s+")) {
						if (!e.isBlank()) {
							s.add("." + e.toLowerCase(Locale.ROOT));
						}
					}
				}
			}
		} catch (RuntimeException e) {
		}
		s.removeAll(EXCLUDED);
		extensions = s;
		return s;
	}

	public ImagePlus thumbnail(File file, int size) {
		if (!Gdal.isLoaded()) {
			loadQuietly();
		}
		/* Reduced while reading (from the overviews of the file if it has some): also for large rasters */
		return GdalImageJ.preview(file.toPath(), size);
	}

	/* The result of loading GDAL in a loader thread: null (not tried yet), "" loaded, or the reason */
	private static String loadError;

	/*
	 * Loads GDAL in a loader thread of the viewer (no dialogs) if it is enabled in the
	 * preferences; tried once
	 */
	private static synchronized void loadQuietly() {
		if (Gdal.isLoaded()) {
			return;
		}
		if (loadError == null) {
			if (!GdalPreferences.isEnabled()) {
				throw new IllegalStateException("GDAL is not enabled (GDAL preferences)");
			}
			List<java.nio.file.Path> libs = GdalActivation.libraries();
			String error = libs.isEmpty() ? "no GDAL library found (GDAL preferences)" : GdalActivation.loadFirstWorking(libs);
			loadError = error == null ? "" : error;
			/* The drivers of GDAL are used for the extensions now */
			extensions = null;
		}
		if (!Gdal.isLoaded()) {
			throw new IllegalStateException("GDAL is not loaded: " + loadError);
		}
	}

	/**
	 * True if the file is a GeoTIFF: the first image has a tag of the georeferencing
	 * (ModelPixelScale, ModelTiepoint, ModelTransformation, GeoKeyDirectory).
	 */
	public static boolean isGeoTiff(File file) {
		try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
			byte[] h = new byte[16];
			if (f.read(h) < 16) {
				return false;
			}
			boolean little = h[0] == 'I' && h[1] == 'I';
			if (!little && !(h[0] == 'M' && h[1] == 'M')) {
				return false;
			}
			ByteOrder order = little ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
			ByteBuffer b = ByteBuffer.wrap(h).order(order);
			int magic = b.getShort(2) & 0xffff;
			boolean big = magic == 43;
			if (!big && magic != 42) {
				return false;
			}
			long ifd = big ? b.getLong(8) : b.getInt(4) & 0xffffffffL;
			if (ifd <= 0 || ifd >= f.length()) {
				return false;
			}
			int countSize = big ? 8 : 2, entrySize = big ? 20 : 12;
			byte[] c = new byte[countSize];
			f.seek(ifd);
			f.readFully(c);
			ByteBuffer cb = ByteBuffer.wrap(c).order(order);
			long n = big ? cb.getLong(0) : cb.getShort(0) & 0xffff;
			if (n <= 0 || n > 10000) {
				return false;
			}
			byte[] e = new byte[(int) (n * entrySize)];
			f.readFully(e);
			ByteBuffer eb = ByteBuffer.wrap(e).order(order);
			for (int i = 0; i < n; i++) {
				int tag = eb.getShort(i * entrySize) & 0xffff;
				if (tag == 33550 || tag == 33922 || tag == 34264 || tag == 34735) {
					return true;
				}
			}
			return false;
		} catch (Exception e) {
			return false;
		}
	}

	public void open(File file) {
		Shell shell = Display.getCurrent() != null ? Display.getCurrent().getActiveShell() : null;
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		GeoFiles.remember(file.toPath(), GeoFiles.Kind.RASTER);
		/* A raster larger than the memory limit: the dialog of a level and the pyramid view */
		if (GeoLargeRaster.isLarge(file.toPath())) {
			GeoLargeRaster.open(shell != null ? shell : Display.getDefault().getActiveShell(), file.toPath());
			return;
		}
		GdalHandler.run("Open " + file.getName(), shell, () -> {
			ImagePlus imp = GdalImageJ.open(file.toPath());
			Display.getDefault().syncExec(imp::show);
			GeoView.showFor(imp);
		});
	}
}
