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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalDriver;
import com.eco.bio7.gdal.GdalException;

import ij.ImagePlus;

/**
 * Saves the current image with its georeference with GDAL: GeoTIFF, Cloud
 * Optimized GeoTIFF, GeoPackage, PNG or JPEG with a world file, KMZ (Google
 * Earth), ERDAS Imagine, ENVI, ASCII Grid, NetCDF, JPEG 2000, JPEG XL, WebP,
 * MBTiles, R raster, SAGA, PCIDSK or XYZ; the values (the bands of
 * the image) or the image as shown (RGB with the LUT, the display range and the
 * overlay).
 */
final class GeoSaveImage {

	/* bands: 0 any, 1 one band; byteOnly: only Byte (UInt16 for PNG) */
	private enum Format {
		GTIFF("GeoTIFF (compressed)", "GTiff", "tif", false, 2, "COMPRESS=DEFLATE", "BIGTIFF=IF_SAFER"), //
		COG("Cloud Optimized GeoTIFF", "COG", "tif", false, 2, "COMPRESS=DEFLATE", "BIGTIFF=IF_SAFER"), //
		GPKG("GeoPackage raster (tiles; values: one band)", "GPKG", "gpkg", false, 2), //
		PNG("PNG with world file (.wld, .aux.xml)", "PNG", "png", true, 1, "WORLDFILE=YES"), //
		JPEG("JPEG with world file (.wld, .aux.xml)", "JPEG", "jpg", true, 0, "WORLDFILE=YES", "QUALITY=92"), //
		/* Image tiles in WGS84 (GDAL warps them), JPEG or PNG where transparent */
		KMZ("KMZ for Google Earth (as shown, image tiles in WGS84)", "KMLSUPEROVERLAY", "kmz", true, 0, "FORMAT=AUTO"), //
		HFA("ERDAS Imagine (.img)", "HFA", "img", false, 2, "COMPRESSED=YES"), //
		ENVI("ENVI (.dat with .hdr)", "ENVI", "dat", false, 2), //
		AAIGRID("ESRI ASCII Grid (.asc, one band)", "AAIGrid", "asc", false, 2), //
		NETCDF("NetCDF (.nc)", "netCDF", "nc", false, 2, "COMPRESS=DEFLATE"), //
		JP2("JPEG 2000 (.jp2, lossless)", "JP2OpenJPEG", "jp2", true, 1, "REVERSIBLE=YES", "QUALITY=100"), //
		JPEGXL("JPEG XL (.jxl, lossless)", "JPEGXL", "jxl", true, 2, "LOSSLESS=YES"), //
		/* WebP: RGB(A) only (as shown) */
		WEBP("WebP with world file (.webp, lossless, as shown)", "WEBP", "webp", true, 0, "LOSSLESS=YES", "WORLDFILE=YES"), //
		/* Image tiles in Web Mercator (GDAL warps them) */
		MBTILES("MBTiles (as shown, image tiles in Web Mercator)", "MBTiles", "mbtiles", true, 0, "TILE_FORMAT=PNG"), //
		RRASTER("R raster (.grd with .gri, the raster and terra packages)", "RRASTER", "grd", false, 2), //
		SAGA("SAGA GIS (.sdat, one band)", "SAGA", "sdat", false, 2), //
		PCIDSK("PCI Geomatics (.pix)", "PCIDSK", "pix", false, 2), //
		XYZ("XYZ table (.xyz, x y value, one band)", "XYZ", "xyz", false, 2);

		/* Formats of one band of values */
		boolean oneBand() {
			return this == AAIGRID || this == SAGA || this == XYZ;
		}

		/* Formats of pictures in longitude/latitude or Web Mercator (they need the coordinate system, as shown) */
		boolean tiles() {
			return this == KMZ || this == MBTILES;
		}

		final String label, driver, extension;
		final boolean picture;
		/* The highest bit depth of the values: 0 Byte, 1 UInt16, 2 any */
		final int depth;
		final String[] options;

		Format(String label, String driver, String extension, boolean picture, int depth, String... options) {
			this.label = label;
			this.driver = driver;
			this.extension = extension;
			this.picture = picture;
			this.depth = depth;
			this.options = options;
		}
	}

	private GeoSaveImage() {
	}

	/** Asks for the format, the content and the file and saves the image (a job). */
	static void save(Shell shell, ImagePlus imp) {
		String title = "Save Georeferenced Image";
		if (imp == null) {
			GeoAnalysis.info(shell, title, "Please open the image to save.");
			return;
		}
		double[] gt = GdalExport.geoTransform(imp);
		String wkt = GdalExport.projection(imp);
		if (gt == null && !MessageDialog.openQuestion(shell, title,
				imp.getTitle() + " is not georeferenced. Save it without a georeference (use \"Georeference from Image\" for an image made from a georeferenced image)?")) {
			return;
		}
		List<Format> formats = available();
		String[] labels = formats.stream().map(f -> f.label).toArray(String[]::new);
		int slices = imp.getStackSize();
		GeoOptionsDialog d = new GeoOptionsDialog(shell, title, imp.getTitle() + " (" + imp.getWidth() + " x " + imp.getHeight() + ", " + bitDepth(imp)
				+ (slices > 1 ? ", " + slices + " slices" : "") + ")" + (wkt == null && gt != null ? ": without a coordinate system (only the map coordinates of the calibration)" : "")
				+ ". The coordinate system is written into the file or, for PNG and JPEG, into the .aux.xml file next to it.", "Save...");
		int format = d.choice("Format:", labels, 0, null);
		int content = d.choice("Content:", new String[] { "Values (the bands of the image)", "As shown (RGB: LUT, display range and overlay)" }, 0,
				"PNG and JPEG get the image as shown if their bands can't hold the values (e.g., 32 bit)");
		int slice = slices > 1 ? d.choice("Slices:", new String[] { "All slices as bands", "Current slice" }, 0, null) : -1;
		if (d.open() != Window.OK) {
			return;
		}
		Format f = formats.get(d.index(format));
		boolean shown = d.index(content) == 1;
		boolean current = slice >= 0 && d.index(slice) == 1;
		if (f.tiles() && (gt == null || wkt == null)) {
			GeoAnalysis.info(shell, title, f.label + " needs the coordinate system of the image (the tiles are reprojected).");
			return;
		}
		/* What the format can hold */
		List<String> notes = new ArrayList<>();
		int depth = imp.getBitDepth() == 24 ? 0 : imp.getBitDepth() == 8 ? 0 : imp.getBitDepth() == 16 ? 1 : 2;
		if (!shown && depth > f.depth) {
			if (!f.picture) {
				GeoAnalysis.info(shell, title, f.label + " can't hold the values of " + bitDepth(imp) + ". Choose GeoTIFF, or the content \"As shown\".");
				return;
			}
			shown = true;
			notes.add("as shown (" + f.driver + " can't hold " + bitDepth(imp) + " values)");
		}
		if ((f.tiles() || f == Format.WEBP) && !shown) {
			/* Google Earth and web maps show pictures, not values (and the LUT of 8 bit images); WebP holds RGB */
			shown = true;
			notes.add("as shown");
		}
		int bands = shown || imp.getBitDepth() == 24 ? 3 : 1;
		if (f.oneBand() && bands > 1) {
			GeoAnalysis.info(shell, title, f.label + " holds one band of values (not RGB).");
			return;
		}
		if (f.oneBand() || shown || f.picture && slices > 1) {
			current |= slices > 1;
		}
		FileDialog fd = new FileDialog(shell, SWT.SAVE);
		fd.setText(title + " (" + f.label + ")");
		fd.setFilterExtensions(new String[] { "*." + f.extension });
		fd.setFileName(imp.getTitle().replaceAll("\\.[^.]*$", "") + "." + f.extension);
		fd.setOverwrite(true);
		String file = fd.open();
		if (file == null) {
			return;
		}
		Path path = Path.of(file.toLowerCase().endsWith("." + f.extension) ? file : file + "." + f.extension);
		/* Taken now (the image can change while the job runs) */
		ImagePlus pixels = shown ? imp.flatten() : imp;
		int sl = current ? imp.getCurrentSlice() : 0;
		Double nd = noData(imp);
		boolean asShown = shown;
		GdalHandler.run("Save " + imp.getTitle(), shell, () -> {
			/* The flattened image has one slice (the current one) */
			write(pixels, asShown ? 0 : sl, gt, wkt, asShown ? null : nd, path, f);
			System.out.println("Geo: " + imp.getTitle() + " saved as " + f.label + ": " + path
					+ (notes.isEmpty() ? "" : " (" + String.join(", ", notes) + ")") + (sl > 0 && slices > 1 ? " (slice " + sl + ")" : "")
					+ (gt == null ? " without a georeference" : ""));
		});
	}

	/* GTiff directly, the other formats through a dataset in memory (gdal_translate) */
	private static void write(ImagePlus pixels, int slice, double[] gt, String wkt, Double nd, Path path, Format f) throws IOException {
		Files.deleteIfExists(path);
		if (f == Format.SAGA && gt != null && gt[2] == 0 && gt[4] == 0 && Math.abs(Math.abs(gt[1]) - Math.abs(gt[5])) <= 1e-9 * Math.abs(gt[1])) {
			/* SAGA has square cells only (else it writes no georeference): rounding differences of the cell size removed */
			gt = gt.clone();
			gt[5] = Math.signum(gt[5]) * Math.abs(gt[1]);
		}
		if (f == Format.GTIFF) {
			try (GdalDataset ds = GdalImageJ.write(pixels, slice, gt, wkt, nd, path.toString(), f.driver, f.options)) {
				ds.flush();
			}
			return;
		}
		List<String> args = new ArrayList<>(List.of("-of", f.driver));
		for (String o : f.options) {
			args.add("-co");
			args.add(o);
		}
		try (GdalDataset mem = GdalImageJ.write(pixels, slice, gt, wkt, nd, "", "MEM");
				GdalDataset out = Gdal.translate(mem, path.toString(), args.toArray(String[]::new))) {
			out.flush();
		}
	}

	/* The formats of the GDAL library */
	private static List<Format> available() {
		Set<String> names = new HashSet<>();
		try {
			for (GdalDriver d : Gdal.drivers()) {
				if (d.raster()) {
					names.add(d.shortName());
				}
			}
		} catch (GdalException | LinkageError e) {
			names.add("GTiff");
		}
		List<Format> l = new ArrayList<>();
		for (Format f : Format.values()) {
			if (names.contains(f.driver)) {
				l.add(f);
			}
		}
		if (l.isEmpty()) {
			l.add(Format.GTIFF);
		}
		return l;
	}

	/* The no data value of the image (read with GDAL), null if none */
	private static Double noData(ImagePlus imp) {
		Object p = imp.getProperty(GdalImageJ.NODATA);
		if (p == null) {
			return null;
		}
		try {
			return Double.valueOf(p.toString());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static String bitDepth(ImagePlus imp) {
		return imp.getBitDepth() == 24 ? "RGB" : imp.getBitDepth() + " bit";
	}
}
