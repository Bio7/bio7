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
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.eco.bio7.gdal.FieldType;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.GeometryType;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.VectorLayer;

import ij.ImagePlus;
import ij.gui.ImageRoi;
import ij.gui.PointRoi;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.gui.TextRoi;
import ij.measure.Calibration;
import ij.process.ColorProcessor;
import ij.process.FloatPolygon;
import ij.process.ImageProcessor;

/**
 * The export of a georeferenced ImageJ image and its ROIs with GDAL: the ROIs as
 * vector layers in map coordinates (a layer for each ROI group, separated into
 * points, lines and polygons if a group has several kinds), the image overlays
 * of the ROI Manager ({@link ImageRoi}) and optionally the image as raster
 * layers. A GeoPackage contains all layers; Shapefiles (a folder) and GeoJSON (a
 * file for each layer) get the raster layers as GeoTIFF files.
 */
public final class GdalExport {

	/** The vector formats. */
	public enum Format {
		GEOPACKAGE("GeoPackage (*.gpkg, all layers in one file)", "GPKG", ".gpkg"), SHAPEFILE("Shapefiles (a folder, a file for each layer)", "ESRI Shapefile", ""),
		GEOJSON("GeoJSON (a file for each layer)", "GeoJSON", ".geojson");

		public final String label, driver, extension;

		Format(String label, String driver, String extension) {
			this.label = label;
			this.driver = driver;
			this.extension = extension;
		}
	}

	/** What has been written. */
	public record Result(List<Path> files, Map<String, Integer> vectorLayers, List<String> rasterLayers, List<String> warnings) {

		public String describe() {
			StringBuilder s = new StringBuilder();
			for (Map.Entry<String, Integer> e : vectorLayers.entrySet()) {
				s.append(s.length() > 0 ? ", " : "").append(e.getKey()).append(" (").append(e.getValue()).append(e.getValue() == 1 ? " feature)" : " features)");
			}
			for (String r : rasterLayers) {
				s.append(s.length() > 0 ? ", " : "").append(r).append(" (raster)");
			}
			return s.toString();
		}
	}

	/* The kinds of geometries (a layer has one kind) */
	private static final String POINTS = "points", LINES = "lines", POLYGONS = "polygons";

	private GdalExport() {
	}

	/* ---------------------------------------------------------------- georeferencing */

	/**
	 * The geotransform of the image (pixel -> map coordinates), null if the image
	 * is not georeferenced. A north-up image uses its calibration, which ImageJ
	 * updates when the image is cropped or scaled; a rotated raster the
	 * geotransform read with GDAL.
	 */
	public static double[] geoTransform(ImagePlus imp) {
		double[] stored = null;
		Object p = imp.getProperty(GdalImageJ.GEOTRANSFORM);
		if (p instanceof String s && !s.isBlank()) {
			stored = split(s);
		}
		if (stored != null && (stored[2] != 0 || stored[4] != 0)) {
			return stored;
		}
		Calibration cal = imp.getCalibration();
		if (cal.scaled() && !"pixel".equalsIgnoreCase(cal.getUnit())) {
			double pw = cal.pixelWidth, ph = cal.pixelHeight;
			if (cal.getInvertY()) {
				return new double[] { -cal.xOrigin * pw, pw, 0, cal.yOrigin * ph, 0, -ph };
			}
			return new double[] { -cal.xOrigin * pw, pw, 0, -cal.yOrigin * ph, 0, ph };
		}
		return stored;
	}

	/** The coordinate system of the image (WKT), null if unknown. */
	public static String projection(ImagePlus imp) {
		Object p = imp.getProperty(GdalImageJ.PROJECTION);
		return p instanceof String s && !s.isBlank() ? s : null;
	}

	/** Pixel coordinates -> map coordinates. */
	static double[] world(double[] gt, double x, double y) {
		return new double[] { gt[0] + x * gt[1] + y * gt[2], gt[3] + x * gt[4] + y * gt[5] };
	}

	/* ---------------------------------------------------------------- export */

	/**
	 * Writes the ROIs as vector layers and the image overlays (and optionally the
	 * image) as raster layers.
	 *
	 * @param target      the file (GeoPackage, GeoJSON: the name of the files) or
	 *                    the folder (Shapefiles)
	 * @param groupLayers a layer for each ROI group (else one layer for each kind)
	 * @param withImage   the image as raster layer
	 * @param overlays    the image overlays of the ROIs as raster layers
	 */
	public static Result export(ImagePlus imp, Roi[] rois, Path target, Format format, boolean groupLayers, boolean withImage, boolean overlays) throws IOException {
		double[] gt = geoTransform(imp);
		if (gt == null) {
			throw new GdalException("The image is not georeferenced (open the raster with GDAL, or calibrate the image in map units)");
		}
		String wkt = projection(imp);
		List<String> warnings = new ArrayList<String>();
		if (wkt == null) {
			warnings.add("The image has no coordinate system: the layers are written without (only the map coordinates of the calibration)");
		}
		/* The features of the layers, the image overlays */
		Map<String, List<Item>> layers = layers(rois, gt, groupLayers);
		List<ImageRoi> images = new ArrayList<ImageRoi>();
		for (Roi r : rois) {
			if (r instanceof ImageRoi ir && overlays) {
				images.add(ir);
			}
		}
		List<Path> files = new ArrayList<Path>();
		Map<String, Integer> written = new LinkedHashMap<String, Integer>();
		List<String> rasters = new ArrayList<String>();
		SpatialReference srs = wkt == null ? null : SpatialReference.fromWkt(wkt);
		try {
			switch (format) {
				case GEOPACKAGE -> {
					Path file = withExtension(target, ".gpkg");
					Files.deleteIfExists(file);
					if (!layers.isEmpty()) {
						try (GdalDataset ds = Gdal.createVector(file.toString(), format.driver)) {
							for (Map.Entry<String, List<Item>> e : layers.entrySet()) {
								written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs));
							}
						}
					}
					Set<String> names = new LinkedHashSet<String>(layers.keySet());
					if (withImage) {
						String name = unique(names, layerName(imp.getShortTitle()));
						writeImageGpkg(imp, gt, wkt, file, name, !Files.exists(file), warnings);
						rasters.add(name);
					}
					for (ImageRoi ir : images) {
						String name = unique(names, layerName(ir.getName() != null ? ir.getName() : "overlay"));
						writeOverlay(ir, gt, wkt, file, "GPKG", !Files.exists(file), name);
						rasters.add(name);
					}
					files.add(file);
				}
				case SHAPEFILE -> {
					Path folder = target;
					Files.createDirectories(folder);
					if (!layers.isEmpty()) {
						for (String name : layers.keySet()) {
							for (String ext : new String[] { ".shp", ".shx", ".dbf", ".prj", ".cpg" }) {
								Files.deleteIfExists(folder.resolve(name + ext));
							}
						}
						try (GdalDataset ds = Gdal.createVector(folder.toString(), format.driver)) {
							for (Map.Entry<String, List<Item>> e : layers.entrySet()) {
								written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs));
								files.add(folder.resolve(e.getKey() + ".shp"));
							}
						}
					}
					rasterFiles(imp, gt, wkt, images, withImage, folder, "", files, rasters, warnings);
				}
				case GEOJSON -> {
					String base = baseName(target);
					Path dir = target.toAbsolutePath().getParent();
					for (Map.Entry<String, List<Item>> e : layers.entrySet()) {
						Path file = dir.resolve(layers.size() == 1 ? base + ".geojson" : base + "_" + e.getKey() + ".geojson");
						Files.deleteIfExists(file);
						try (GdalDataset ds = Gdal.createVector(file.toString(), format.driver)) {
							written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs));
						}
						files.add(file);
					}
					rasterFiles(imp, gt, wkt, images, withImage, dir, base + "_", files, rasters, warnings);
				}
			}
		} finally {
			if (srs != null) {
				srs.close();
			}
		}
		return new Result(files, written, rasters, warnings);
	}

	/* The raster layers as GeoTIFF files (Shapefiles, GeoJSON) */
	private static void rasterFiles(ImagePlus imp, double[] gt, String wkt, List<ImageRoi> images, boolean withImage, Path dir, String prefix, List<Path> files,
			List<String> rasters, List<String> warnings) throws IOException {
		Set<String> names = new LinkedHashSet<String>();
		if (withImage) {
			String name = unique(names, layerName(imp.getShortTitle()));
			Path f = dir.resolve(prefix + name + ".tif");
			Files.deleteIfExists(f);
			GdalImageJ.exportGeoTiff(imp, f);
			files.add(f);
			rasters.add(name);
		}
		for (ImageRoi ir : images) {
			String name = unique(names, layerName(ir.getName() != null ? ir.getName() : "overlay"));
			Path f = dir.resolve(prefix + name + ".tif");
			Files.deleteIfExists(f);
			writeOverlay(ir, gt, wkt, f, "GTiff", true, name);
			files.add(f);
			rasters.add(name);
		}
	}

	/* ---------------------------------------------------------------- vector layers */

	/* A feature: the ROI and its geometry (WKT in map coordinates) */
	record Item(Roi roi, String kind, String wkt) {
	}

	/*
	 * The features of the layers: a layer for each group (group 0: "rois"), divided
	 * into points, lines and polygons if the group has several kinds
	 */
	private static Map<String, List<Item>> layers(Roi[] rois, double[] gt, boolean groupLayers) {
		Map<String, List<Item>> byGroup = new LinkedHashMap<String, List<Item>>();
		for (Roi r : rois) {
			if (r == null || r instanceof ImageRoi) {
				continue;
			}
			Item item = item(r, gt);
			if (item == null) {
				continue;
			}
			String group = groupLayers ? groupLayerName(r.getGroup()) : "rois";
			byGroup.computeIfAbsent(group, k -> new ArrayList<Item>()).add(item);
		}
		Map<String, List<Item>> layers = new LinkedHashMap<String, List<Item>>();
		Set<String> names = new LinkedHashSet<String>();
		for (Map.Entry<String, List<Item>> e : byGroup.entrySet()) {
			Set<String> kinds = new LinkedHashSet<String>();
			for (Item i : e.getValue()) {
				kinds.add(i.kind);
			}
			for (String kind : kinds) {
				List<Item> items = new ArrayList<Item>();
				for (Item i : e.getValue()) {
					if (i.kind.equals(kind)) {
						items.add(i);
					}
				}
				String name = unique(names, layerName(kinds.size() > 1 || !groupLayers ? e.getKey() + "_" + kind : e.getKey()));
				layers.put(name, items);
			}
		}
		return layers;
	}

	static String groupLayerName(int group) {
		if (group <= 0) {
			return "rois";
		}
		String name = null;
		try {
			name = Roi.getGroupName(group);
		} catch (RuntimeException | LinkageError e) {
			/* Without group names */
		}
		return name != null && !name.isBlank() ? name : "group_" + group;
	}

	private static int writeLayer(GdalDataset ds, String name, List<Item> items, SpatialReference srs) {
		String kind = items.get(0).kind;
		GeometryType type = kind.equals(POINTS) ? GeometryType.MULTIPOINT : kind.equals(LINES) ? GeometryType.MULTILINESTRING : GeometryType.MULTIPOLYGON;
		VectorLayer layer = ds.createLayer(name, srs, type);
		layer.createField("name", FieldType.STRING);
		layer.createField("group", FieldType.INTEGER);
		layer.createField("group_name", FieldType.STRING);
		layer.createField("type", FieldType.STRING);
		layer.createField("c", FieldType.INTEGER);
		layer.createField("z", FieldType.INTEGER);
		layer.createField("t", FieldType.INTEGER);
		layer.createField("stroke", FieldType.STRING);
		layer.createField("fill", FieldType.STRING);
		layer.createField("text", FieldType.STRING);
		int n = 0;
		for (Item i : items) {
			Roi r = i.roi;
			Map<String, Object> a = new LinkedHashMap<String, Object>();
			a.put("name", r.getName());
			a.put("group", r.getGroup());
			a.put("group_name", r.getGroup() > 0 ? groupLayerName(r.getGroup()) : null);
			a.put("type", r.getTypeAsString());
			a.put("c", r.getCPosition());
			a.put("z", r.getZPosition());
			a.put("t", r.getTPosition());
			a.put("stroke", color(r.getStrokeColor()));
			a.put("fill", color(r.getFillColor()));
			a.put("text", r instanceof TextRoi t ? t.getText() : null);
			layer.addFeature(a, i.wkt);
			n++;
		}
		layer.sync();
		return n;
	}

	private static String color(java.awt.Color c) {
		return c == null ? null : String.format(Locale.ROOT, "#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
	}

	/* The geometry of a ROI in map coordinates (always a multi geometry), null if empty */
	static Item item(Roi r, double[] gt) {
		if (r instanceof TextRoi) {
			java.awt.geom.Rectangle2D b = r.getFloatBounds();
			return new Item(r, POINTS, "MULTIPOINT ((" + xy(gt, b.getCenterX(), b.getCenterY()) + "))");
		}
		if (r instanceof PointRoi || r.getType() == Roi.POINT) {
			FloatPolygon p = r.getFloatPolygon();
			if (p.npoints == 0) {
				return null;
			}
			StringBuilder s = new StringBuilder("MULTIPOINT (");
			for (int i = 0; i < p.npoints; i++) {
				s.append(i > 0 ? ", " : "").append('(').append(xy(gt, p.xpoints[i], p.ypoints[i])).append(')');
			}
			return new Item(r, POINTS, s.append(')').toString());
		}
		if (r.isLine()) {
			FloatPolygon p = r.getFloatPolygon();
			if (p.npoints < 2) {
				return null;
			}
			return new Item(r, LINES, "MULTILINESTRING ((" + coords(gt, p, false) + "))");
		}
		if (!r.isArea()) {
			return null;
		}
		List<FloatPolygon> rings = new ArrayList<FloatPolygon>();
		if (r instanceof ShapeRoi shape) {
			for (Roi part : shape.getRois()) {
				FloatPolygon p = part.getFloatPolygon();
				if (p.npoints >= 3) {
					rings.add(p);
				}
			}
		} else {
			FloatPolygon p = r.getFloatPolygon();
			if (p.npoints >= 3) {
				rings.add(p);
			}
		}
		if (rings.isEmpty()) {
			return null;
		}
		return new Item(r, POLYGONS, multiPolygon(rings, gt));
	}

	/*
	 * Polygons with holes: a ring inside an odd number of other rings is a hole of
	 * the smallest ring which contains it.
	 */
	private static String multiPolygon(List<FloatPolygon> rings, double[] gt) {
		int n = rings.size();
		int[] depth = new int[n], parent = new int[n];
		double[] area = new double[n];
		for (int i = 0; i < n; i++) {
			area[i] = Math.abs(signedArea(rings.get(i)));
		}
		for (int i = 0; i < n; i++) {
			parent[i] = -1;
			FloatPolygon ri = rings.get(i);
			double px = ri.xpoints[0], py = ri.ypoints[0];
			for (int j = 0; j < n; j++) {
				if (i != j && area[j] > area[i] && contains(rings.get(j), px, py)) {
					depth[i]++;
					if (parent[i] < 0 || area[j] < area[parent[i]]) {
						parent[i] = j;
					}
				}
			}
		}
		StringBuilder s = new StringBuilder("MULTIPOLYGON (");
		boolean first = true;
		for (int i = 0; i < n; i++) {
			if (depth[i] % 2 != 0) {
				continue;
			}
			s.append(first ? "" : ", ").append("((").append(coords(gt, rings.get(i), true)).append(')');
			for (int j = 0; j < n; j++) {
				if (depth[j] % 2 != 0 && parent[j] == i) {
					s.append(", (").append(coords(gt, rings.get(j), true)).append(')');
				}
			}
			s.append(')');
			first = false;
		}
		return s.append(')').toString();
	}

	static double signedArea(FloatPolygon p) {
		double a = 0;
		for (int i = 0, j = p.npoints - 1; i < p.npoints; j = i++) {
			a += (double) p.xpoints[j] * p.ypoints[i] - (double) p.xpoints[i] * p.ypoints[j];
		}
		return a / 2;
	}

	static boolean contains(FloatPolygon p, double x, double y) {
		boolean in = false;
		for (int i = 0, j = p.npoints - 1; i < p.npoints; j = i++) {
			double xi = p.xpoints[i], yi = p.ypoints[i], xj = p.xpoints[j], yj = p.ypoints[j];
			if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
				in = !in;
			}
		}
		return in;
	}

	/* The coordinates of a path (a ring is closed) */
	private static String coords(double[] gt, FloatPolygon p, boolean ring) {
		StringBuilder s = new StringBuilder();
		for (int i = 0; i < p.npoints; i++) {
			s.append(i > 0 ? ", " : "").append(xy(gt, p.xpoints[i], p.ypoints[i]));
		}
		if (ring && (p.xpoints[0] != p.xpoints[p.npoints - 1] || p.ypoints[0] != p.ypoints[p.npoints - 1])) {
			s.append(", ").append(xy(gt, p.xpoints[0], p.ypoints[0]));
		}
		return s.toString();
	}

	private static String xy(double[] gt, double x, double y) {
		double[] w = world(gt, x, y);
		/* Rounded to 1/10000 of a pixel (the ROIs have float coordinates) */
		double step = Math.max(Math.hypot(gt[1], gt[4]), Math.hypot(gt[2], gt[5])) * 1e-4;
		return number(w[0], step) + " " + number(w[1], step);
	}

	private static String number(double d, double step) {
		if (Double.isNaN(d) || Double.isInfinite(d)) {
			return "0";
		}
		BigDecimal b = BigDecimal.valueOf(d);
		if (step > 0) {
			int scale = Math.max(0, (int) Math.ceil(-Math.log10(step)));
			b = b.setScale(scale, java.math.RoundingMode.HALF_UP);
		}
		return b.stripTrailingZeros().toPlainString();
	}

	/* ---------------------------------------------------------------- raster layers */

	/*
	 * An image overlay as RGBA raster (the opacity as alpha, black transparent if
	 * "zero transparent"): a GeoTIFF or a table of a GeoPackage
	 */
	private static void writeOverlay(ImageRoi ir, double[] gt, String wkt, Path file, String driver, boolean newFile, String name) {
		ImageProcessor ip = ir.getProcessor();
		int w = ip.getWidth(), h = ip.getHeight();
		double[] g = overlayGeoTransform(ir, gt);
		int[] px = (int[]) (ip instanceof ColorProcessor ? ip : ip.convertToRGB()).getPixels();
		int alpha = (int) Math.round(Math.max(0, Math.min(1, ir.getOpacity())) * 255);
		boolean zeroTransparent = ir.getZeroTransparent();
		byte[][] bands = new byte[4][px.length];
		for (int i = 0; i < px.length; i++) {
			int c = px[i];
			bands[0][i] = (byte) (c >> 16);
			bands[1][i] = (byte) (c >> 8);
			bands[2][i] = (byte) c;
			bands[3][i] = (byte) (zeroTransparent && (c & 0xffffff) == 0 ? 0 : alpha);
		}
		String[] options = driver.equals("GPKG") ? gpkgOptions(newFile, name) : new String[] { "COMPRESS=DEFLATE", "ALPHA=YES" };
		try (GdalDataset ds = Gdal.create(file.toString(), driver, w, h, 4, GdalDataType.BYTE, options)) {
			ds.setGeoTransform(g);
			if (wkt != null) {
				ds.setProjection(wkt);
			}
			for (int k = 0; k < 4; k++) {
				ds.band(k + 1).write(bands[k]);
			}
		}
	}

	/** The geotransform of an image overlay (its position and size on the image). */
	static double[] overlayGeoTransform(ImageRoi ir, double[] gt) {
		ImageProcessor ip = ir.getProcessor();
		java.awt.Rectangle b = ir.getBounds();
		double sx = (double) b.width / ip.getWidth(), sy = (double) b.height / ip.getHeight();
		double[] o = world(gt, b.x, b.y);
		return new double[] { o[0], gt[1] * sx, gt[2] * sy, o[1], gt[4] * sx, gt[5] * sy };
	}

	private static String[] gpkgOptions(boolean newFile, String table) {
		return newFile ? new String[] { "RASTER_TABLE=" + table } : new String[] { "APPEND_SUBDATASET=YES", "RASTER_TABLE=" + table };
	}

	/*
	 * The image as raster table of a GeoPackage: 8 bit and RGB as they are, 16 and
	 * 32 bit as a gridded coverage (one band of the first slice), else as shown (RGB)
	 */
	private static void writeImageGpkg(ImagePlus imp, double[] gt, String wkt, Path file, String table, boolean newFile, List<String> warnings) {
		ImageProcessor ip = imp.getProcessor();
		int w = imp.getWidth(), h = imp.getHeight();
		int depth = imp.getBitDepth();
		if (imp.getStackSize() > 1) {
			warnings.add("Only the current slice of the image is written to the GeoPackage (a GeoTIFF has all slices)");
		}
		if (depth == 16 || depth == 32) {
			try (GdalDataset ds = Gdal.create(file.toString(), "GPKG", w, h, 1, depth == 16 ? GdalDataType.UINT16 : GdalDataType.FLOAT32,
					gpkgOptions(newFile, table))) {
				ds.setGeoTransform(gt);
				if (wkt != null) {
					ds.setProjection(wkt);
				}
				GdalBand b = ds.band(1);
				if (depth == 16) {
					b.write((short[]) ip.getPixels());
				} else {
					b.write((float[]) ip.getPixels());
				}
				return;
			} catch (GdalException e) {
				warnings.add("The image is written as shown (RGB): " + e.getMessage());
				newFile = !Files.exists(file);
			}
		}
		boolean rgb = depth != 8 || ip.isColorLut() || ip.isInvertedLut();
		int[] px = rgb ? (int[]) (depth == 24 ? ip : ip.convertToRGB()).getPixels() : null;
		try (GdalDataset ds = Gdal.create(file.toString(), "GPKG", w, h, rgb ? 3 : 1, GdalDataType.BYTE, gpkgOptions(newFile, table))) {
			ds.setGeoTransform(gt);
			if (wkt != null) {
				ds.setProjection(wkt);
			}
			if (!rgb) {
				ds.band(1).write((byte[]) ip.getPixels());
			} else {
				for (int k = 0; k < 3; k++) {
					byte[] band = new byte[px.length];
					int shift = 16 - 8 * k;
					for (int i = 0; i < px.length; i++) {
						band[i] = (byte) (px[i] >> shift);
					}
					ds.band(k + 1).write(band);
				}
			}
		}
	}

	/* ---------------------------------------------------------------- names */

	/* A layer name of letters, digits, '_' and '-' */
	static String layerName(String s) {
		String n = s == null ? "" : s.trim().replaceAll("[^A-Za-z0-9_\\-]+", "_").replaceAll("^_+|_+$", "");
		return n.isEmpty() ? "layer" : n;
	}

	private static String unique(Set<String> used, String name) {
		String n = name;
		for (int i = 2; !used.add(n.toLowerCase(Locale.ROOT)); i++) {
			n = name + "_" + i;
		}
		return n;
	}

	private static Path withExtension(Path p, String ext) {
		return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(ext) ? p : p.resolveSibling(p.getFileName() + ext);
	}

	private static String baseName(Path p) {
		return p.getFileName().toString().replaceAll("\\.[^.]*$", "");
	}

	private static double[] split(String s) {
		String[] p = s.trim().split("\\s+");
		double[] v = new double[p.length];
		for (int i = 0; i < p.length; i++) {
			v[i] = Double.parseDouble(p[i]);
		}
		return v;
	}
}
