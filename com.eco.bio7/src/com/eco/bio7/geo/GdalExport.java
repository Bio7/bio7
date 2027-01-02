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
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.eco.bio7.gdal.FieldType;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalDriver;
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
 * file for each layer) get the raster layers as GeoTIFF files. KML/KMZ (Google
 * Earth, Google My Maps) has all vector layers in one document in longitude and
 * latitude, with the colours of the ROIs; its raster layers are KMZ files (image
 * tiles as shown).
 */
public final class GdalExport {

	/** The vector formats. */
	public enum Format {
		GEOPACKAGE("GeoPackage (*.gpkg, all layers in one file)", "GPKG", ".gpkg"), SHAPEFILE("Shapefiles (a folder, a file for each layer)", "ESRI Shapefile", ""),
		GEOJSON("GeoJSON (a file for each layer)", "GeoJSON", ".geojson"),
		KML("KML/KMZ for Google Earth and Google My Maps (all layers in one file)", "LIBKML", ".kmz"),
		/* The other formats: all layers in one file (oneFile) or a file for each layer */
		FLATGEOBUF("FlatGeobuf (*.fgb, a file for each layer)", "FlatGeobuf", ".fgb"), //
		GEOPARQUET("GeoParquet (*.parquet, a file for each layer)", "Parquet", ".parquet"), //
		GML("GML (*.gml, all layers in one file)", "GML", ".gml", true, null, null), //
		SPATIALITE("SpatiaLite (*.sqlite, all layers in one file)", "SQLite", ".sqlite", true, new String[] { "SPATIALITE=YES" }, null), //
		MAPINFO("MapInfo TAB (*.tab, a file for each layer)", "MapInfo File", ".tab"), //
		DXF("DXF for CAD (*.dxf, a file for each layer, without attributes)", "DXF", ".dxf"), //
		CSV("CSV with the geometries as WKT (*.csv, a file for each layer)", "CSV", ".csv", false, null, new String[] { "GEOMETRY=AS_WKT" }),
		/* Points as waypoints, lines and the outlines of polygons as tracks (in longitude/latitude) */
		GPX("GPX for GPS devices and apps (*.gpx, waypoints and tracks)", "GPX", ".gpx", true, new String[] { "GPX_USE_EXTENSIONS=YES" }, null);

		public final String label, driver, extension;
		final boolean oneFile;
		final String[] datasetOptions, layerOptions;

		Format(String label, String driver, String extension) {
			this(label, driver, extension, false, null, null);
		}

		Format(String label, String driver, String extension, boolean oneFile, String[] datasetOptions, String[] layerOptions) {
			this.label = label;
			this.driver = driver;
			this.extension = extension;
			this.oneFile = oneFile;
			this.datasetOptions = datasetOptions == null ? new String[0] : datasetOptions;
			this.layerOptions = layerOptions == null ? new String[0] : layerOptions;
		}

		/** The formats the GDAL library can write. */
		public static List<Format> available() {
			Set<String> names = new HashSet<String>();
			try {
				for (com.eco.bio7.gdal.GdalDriver d : Gdal.drivers()) {
					if (d.vector() && d.create()) {
						names.add(d.shortName());
					}
				}
			} catch (RuntimeException | LinkageError e) {
				return List.of(GEOPACKAGE, SHAPEFILE, GEOJSON, KML);
			}
			List<Format> l = new ArrayList<Format>();
			for (Format f : values()) {
				/* KML: LIBKML or the KML driver */
				if (names.contains(f.driver) || f == KML && names.contains("KML")) {
					l.add(f);
				}
			}
			return l;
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

	/* The icon of points in KML (Google Earth colours it with the ROI colour) */
	private static final String KML_ICON = "http://maps.google.com/mapfiles/kml/shapes/placemark_circle.png";

	/* The kinds of geometries (a layer has one kind) */
	static final String POINTS = "points", LINES = "lines", POLYGONS = "polygons";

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
			/* A measurement unit other than the one of the coordinate system (e.g. mm): in map units */
			double size = GdalImageJ.unitSize(imp, cal.getUnit());
			double pw = cal.pixelWidth * size, ph = cal.pixelHeight * size;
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
		return export(imp, rois, target, format, groupLayers, withImage, overlays, false);
	}

	/**
	 * Like {@link #export(ImagePlus, Roi[], Path, Format, boolean, boolean, boolean)},
	 * ids: with the field {@value #ROI_ID} (the id of each ROI, see
	 * {@link GeoAttributes#id(Roi)}: the layers of R and Python update the ROIs
	 * they came from).
	 */
	static Result export(ImagePlus imp, Roi[] rois, Path target, Format format, boolean groupLayers, boolean withImage, boolean overlays, boolean ids) throws IOException {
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
			if (r instanceof ImageRoi ir && overlays && !GeoImageLayers.hidden(ir)) {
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
								written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs, false, 0, ids));
							}
							/* The styles for QGIS (and the import) */
							try {
								GeoLayerStyle.writeGpkg(ds, styles(layers, gt));
							} catch (RuntimeException ex) {
								warnings.add("The styles of the layers could not be written: " + ex.getMessage());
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
								written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs, false, 10, ids));
								files.add(folder.resolve(e.getKey() + ".shp"));
								sidecar(folder.resolve(e.getKey() + ".shp"), e.getValue(), gt, warnings);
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
							written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs, false, 0, ids));
						}
						sidecar(file, e.getValue(), gt, warnings);
						files.add(file);
					}
					rasterFiles(imp, gt, wkt, images, withImage, dir, base + "_", files, rasters, warnings);
				}
				case GML, SPATIALITE -> {
					Path file = withExtension(target, format.extension);
					Files.deleteIfExists(file);
					if (!layers.isEmpty()) {
						try (GdalDataset ds = Gdal.createVector(file.toString(), format.driver, format.datasetOptions)) {
							for (Map.Entry<String, List<Item>> e : layers.entrySet()) {
								written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs, false, 0, ids, format.layerOptions));
							}
						}
						files.add(file);
					}
					rasterFiles(imp, gt, wkt, images, withImage, file.toAbsolutePath().getParent(), baseName(file) + "_", files, rasters, warnings);
				}
				case FLATGEOBUF, GEOPARQUET, MAPINFO, DXF, CSV -> {
					String base = baseName(target);
					Path dir = target.toAbsolutePath().getParent();
					for (Map.Entry<String, List<Item>> e : layers.entrySet()) {
						Path file = dir.resolve(layers.size() == 1 ? base + format.extension : base + "_" + e.getKey() + format.extension);
						deleteWithSidecars(file);
						try (GdalDataset ds = Gdal.createVector(file.toString(), format.driver, format.datasetOptions)) {
							written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs, false, format == Format.MAPINFO ? 31 : format == Format.DXF ? -1 : 0, ids, format.layerOptions));
						}
						if (format != Format.DXF) {
							sidecar(file, e.getValue(), gt, warnings);
						}
						files.add(file);
					}
					if (format == Format.DXF && !layers.isEmpty()) {
						warnings.add("DXF has no attributes: only the geometries are written");
					}
					rasterFiles(imp, gt, wkt, images, withImage, dir, base + "_", files, rasters, warnings);
				}
				case GPX -> {
					if (srs == null) {
						throw new GdalException("GPX needs the coordinate system of the image (it is written in longitude/latitude)");
					}
					Path file = withExtension(target, ".gpx");
					Files.deleteIfExists(file);
					if (!layers.isEmpty()) {
						writeGpx(layers, srs, file, written, warnings, null, 0);
						files.add(file);
					}
					if (withImage || !images.isEmpty()) {
						warnings.add("GPX has no rasters: only the waypoints and tracks are written");
					}
				}
				case KML -> {
					if (srs == null) {
						throw new GdalException("KML needs the coordinate system of the image (it is written in longitude/latitude)");
					}
					boolean kmz = !target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".kml");
					Path file = kmz ? withExtension(target, ".kmz") : target;
					Path dir = file.toAbsolutePath().getParent();
					Files.deleteIfExists(file);
					if (!layers.isEmpty()) {
						writeKml(layers, srs, file, kmz, written);
						files.add(file);
					}
					kmzFiles(imp, gt, wkt, images, withImage, dir, baseName(file) + "_", files, rasters);
				}
			}
		} finally {
			if (srs != null) {
				srs.close();
			}
		}
		return new Result(files, written, rasters, warnings);
	}

	/*
	 * The layers as one KML document (the LIBKML driver, else KML: they reproject
	 * to WGS84); a KMZ is the zipped document (doc.kml). The LIBKML driver writes
	 * the layers of a KMZ into separate files (network links), which Google My
	 * Maps doesn't import.
	 */
	private static void writeKml(Map<String, List<Item>> layers, SpatialReference srs, Path file, boolean kmz, Map<String, Integer> written) throws IOException {
		Path tmp = kmz ? Files.createTempDirectory("geo-kml") : null;
		Path kml = kmz ? tmp.resolve("doc.kml") : file;
		try {
			try (GdalDataset ds = Gdal.createVector(kml.toString(), kmlDriver())) {
				for (Map.Entry<String, List<Item>> e : layers.entrySet()) {
					written.put(e.getKey(), writeLayer(ds, e.getKey(), e.getValue(), srs, true, 0, false));
				}
			}
			if (kmz) {
				try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(file))) {
					z.putNextEntry(new ZipEntry("doc.kml"));
					Files.copy(kml, z);
					z.closeEntry();
				}
			}
		} finally {
			if (tmp != null) {
				Files.deleteIfExists(kml);
				Files.deleteIfExists(tmp);
			}
		}
	}

	/* The GPX fields of the waypoints and tracks (the others are written as extensions) */
	private static final Set<String> GPX_WAYPOINT = Set.of("ele", "time", "magvar", "geoidheight", "name", "cmt", "desc", "src", "link1_href", "link1_text", "link1_type",
			"link2_href", "link2_text", "link2_type", "sym", "type", "fix", "sat", "hdop", "vdop", "pdop", "ageofdgpsdata", "dgpsid");
	private static final Set<String> GPX_TRACK = Set.of("name", "cmt", "desc", "src", "link1_href", "link1_text", "link1_type", "link2_href", "link2_text", "link2_type",
			"number", "type");

	/*
	 * GPX: the points as waypoints (a point of a multi point ROI each), the lines
	 * and the outlines of the polygons as tracks (a segment for each ring),
	 * transformed to longitude/latitude (the GPX driver doesn't reproject); the
	 * name of the ROI, its text as description and its attributes (GPX fields,
	 * the others as extensions)
	 */
	/**
	 * The ROIs of a georeferenced image as GPX (see {@link Format#GPX}); ele: the
	 * terrain model for the elevations of the waypoints and track points (null:
	 * the ele attributes of the ROIs); spacing: the largest distance of the track
	 * points in map units (0: only the vertices of the ROIs).
	 */
	static Result exportGpx(ImagePlus imp, Roi[] rois, Path target, GeoElevation ele, double spacing) throws IOException {
		double[] gt = geoTransform(imp);
		String wkt = projection(imp);
		if (gt == null || wkt == null) {
			throw new GdalException("GPX needs a georeferenced image with a coordinate system (it is written in longitude/latitude)");
		}
		Path file = withExtension(target, ".gpx");
		Files.deleteIfExists(file);
		Map<String, List<Item>> layers = layers(rois, gt, false);
		Map<String, Integer> written = new LinkedHashMap<String, Integer>();
		List<String> warnings = new ArrayList<String>();
		try (SpatialReference srs = SpatialReference.fromWkt(wkt)) {
			if (!layers.isEmpty()) {
				writeGpx(layers, srs, file, written, warnings, ele, spacing);
			}
		}
		return new Result(layers.isEmpty() ? List.of() : List.of(file), written, List.of(), warnings);
	}

	static void writeGpx(Map<String, List<Item>> layers, SpatialReference srs, Path file, Map<String, Integer> written, List<String> warnings, GeoElevation ele,
			double spacing) {
		int[] noElevation = new int[1];
		List<Item> points = new ArrayList<Item>(), tracks = new ArrayList<Item>();
		int polygons = 0;
		for (List<Item> items : layers.values()) {
			for (Item i : items) {
				/* Not the attribution of a background map (a text of the overlay) */
				if ("Map attribution".equals(i.roi.getName())) {
					continue;
				}
				if (i.kind.equals(POINTS)) {
					points.add(i);
				} else {
					tracks.add(i);
					if (i.kind.equals(POLYGONS)) {
						polygons++;
					}
				}
			}
		}
		try (SpatialReference wgs = SpatialReference.fromEpsg(4326); com.eco.bio7.gdal.CoordinateTransform ct = srs.transformTo(wgs);
				GdalDataset ds = Gdal.createVector(file.toString(), Format.GPX.driver, Format.GPX.datasetOptions)) {
			if (!points.isEmpty()) {
				VectorLayer layer = ds.createLayer("waypoints", wgs, GeometryType.POINT);
				Map<String, String> fields = gpxFields(layer, points, GPX_WAYPOINT);
				int n = 0;
				for (Item i : points) {
					List<double[]> pts = com.eco.bio7.gdal.Geometry.parse(i.wkt).allPoints();
					for (int k = 0; k < pts.size(); k++) {
						double[] ll = ct.transform(pts.get(k)[0], pts.get(k)[1]);
						Map<String, Object> a = gpxAttributes(i.roi, fields);
						if (ele != null) {
							double z = ele.at(pts.get(k)[0], pts.get(k)[1]);
							if (Double.isNaN(z)) {
								noElevation[0]++;
							} else {
								a.put("ele", Math.round(z * 100) / 100.0);
							}
						}
						String name = i.roi.getName();
						if (name != null && pts.size() > 1) {
							a.put("name", name + " " + (k + 1));
						}
						layer.addFeature(a, "POINT (" + ll[0] + " " + ll[1] + ")");
						n++;
					}
				}
				written.put("waypoints", n);
			}
			if (!tracks.isEmpty()) {
				VectorLayer layer = ds.createLayer("tracks", wgs, GeometryType.MULTILINESTRING);
				Map<String, String> fields = gpxFields(layer, tracks, GPX_TRACK);
				int n = 0;
				for (Item i : tracks) {
					StringBuilder w = new StringBuilder("MULTILINESTRING (");
					int segments = 0;
					for (List<double[][]> part : com.eco.bio7.gdal.Geometry.parse(i.wkt).parts()) {
						for (double[][] vertices : part) {
							double[][] path = spacing > 0 ? densify(vertices, spacing) : vertices;
							double[] z = ele == null ? null : elevations(path, ele, noElevation);
							w.append(segments++ > 0 ? ", (" : "(");
							for (int k = 0; k < path.length; k++) {
								double[] ll = ct.transform(path[k][0], path[k][1]);
								w.append(k > 0 ? ", " : "").append(ll[0]).append(' ').append(ll[1]);
								if (z != null) {
									w.append(' ').append(Math.round(z[k] * 100) / 100.0);
								}
							}
							w.append(')');
						}
					}
					if (segments > 0) {
						String geometry = w.append(')').toString();
						/* With elevations: 3D (the ele of each track point) */
						layer.addFeature(gpxAttributes(i.roi, fields), ele != null ? geometry.replaceFirst("MULTILINESTRING", "MULTILINESTRING Z") : geometry);
						n++;
					}
				}
				written.put("tracks", n);
			}
		}
		if (noElevation[0] > 0) {
			warnings.add(noElevation[0] + (noElevation[0] == 1 ? " point is" : " points are") + " outside of the terrain model or at no data: "
					+ "waypoints without elevation, track points with the elevation of the nearest point");
		}
		if (polygons > 0) {
			warnings.add("GPX has no polygons: the outlines of " + polygons + (polygons == 1 ? " area ROI were" : " area ROIs were") + " written as tracks");
		}
	}

	/* The points of a path with at most spacing between them (map units) */
	private static double[][] densify(double[][] path, double spacing) {
		List<double[]> out = new ArrayList<double[]>();
		for (int k = 0; k < path.length; k++) {
			if (k > 0) {
				double dx = path[k][0] - path[k - 1][0], dy = path[k][1] - path[k - 1][1];
				int n = (int) Math.min(100_000, Math.ceil(Math.hypot(dx, dy) / spacing));
				for (int j = 1; j < n; j++) {
					out.add(new double[] { path[k - 1][0] + dx * j / n, path[k - 1][1] + dy * j / n });
				}
			}
			out.add(path[k]);
		}
		return out.toArray(new double[0][]);
	}

	/* The elevations of the points of a path: a point outside of the model gets the one of the nearest point inside (all NaN: 0) */
	private static double[] elevations(double[][] path, GeoElevation ele, int[] missing) {
		double[] z = new double[path.length];
		for (int k = 0; k < path.length; k++) {
			z[k] = ele.at(path[k][0], path[k][1]);
			if (Double.isNaN(z[k])) {
				missing[0]++;
			}
		}
		double[] measured = z.clone();
		for (int k = 0; k < z.length; k++) {
			if (Double.isNaN(measured[k])) {
				double best = Double.NaN;
				for (int d = 1; d < z.length && Double.isNaN(best); d++) {
					if (k - d >= 0 && !Double.isNaN(measured[k - d])) {
						best = measured[k - d];
					} else if (k + d < z.length && !Double.isNaN(measured[k + d])) {
						best = measured[k + d];
					}
				}
				z[k] = Double.isNaN(best) ? 0 : best;
			}
		}
		return z;
	}

	/* The fields of a GPX layer: the GPX fields by name, the other attributes as extensions (key: attribute, value: field) */
	private static Map<String, String> gpxFields(VectorLayer layer, List<Item> items, Set<String> standard) {
		Map<String, String> fields = new LinkedHashMap<String, String>();
		Set<String> used = new HashSet<String>(standard);
		for (Item i : items) {
			for (String k : attributes(i.roi).keySet()) {
				if (fields.containsKey(k)) {
					continue;
				}
				String lower = k.toLowerCase(Locale.ROOT);
				if (standard.contains(lower)) {
					fields.put(k, lower);
				} else {
					/* An extension imported from a GPX file comes back as ogr_name */
					String f = (lower.startsWith("ogr_") ? k.substring(4) : k).replaceAll("[^A-Za-z0-9_]", "_");
					if (f.isEmpty() || Character.isDigit(f.charAt(0))) {
						f = "a_" + f;
					}
					String name = f;
					for (int n = 2; used.contains(name.toLowerCase(Locale.ROOT)); n++) {
						name = f + "_" + n;
					}
					used.add(name.toLowerCase(Locale.ROOT));
					layer.createField(name, FieldType.STRING);
					fields.put(k, name);
				}
			}
		}
		return fields;
	}

	private static Map<String, Object> gpxAttributes(Roi r, Map<String, String> fields) {
		Map<String, Object> a = new LinkedHashMap<String, Object>();
		if (r.getName() != null) {
			a.put("name", r.getName());
		}
		if (r instanceof TextRoi t && t.getText() != null && !t.getText().isBlank()) {
			a.put("desc", t.getText().trim());
		}
		for (Map.Entry<String, String> e : attributes(r).entrySet()) {
			String v = e.getValue();
			if (v != null && !v.isBlank()) {
				a.put(fields.get(e.getKey()), v);
			}
		}
		return a;
	}

	private static String kmlDriver() {
		for (GdalDriver d : Gdal.drivers()) {
			if (d.vector() && d.create() && "LIBKML".equals(d.shortName())) {
				return "LIBKML";
			}
		}
		return "KML";
	}

	/* The raster layers as KMZ files (image tiles as shown, warped to WGS84) */
	private static void kmzFiles(ImagePlus imp, double[] gt, String wkt, List<ImageRoi> images, boolean withImage, Path dir, String prefix, List<Path> files,
			List<String> rasters) throws IOException {
		Set<String> names = new LinkedHashSet<String>();
		if (withImage) {
			String name = unique(names, layerName(imp.getShortTitle()));
			Path f = dir.resolve(prefix + name + ".kmz");
			Files.deleteIfExists(f);
			ImagePlus shown = imp.flatten();
			try (GdalDataset mem = GdalImageJ.write(shown, 0, gt, wkt, null, "", "MEM")) {
				kmz(mem, f);
			}
			files.add(f);
			rasters.add(name);
		}
		for (ImageRoi ir : images) {
			String name = unique(names, layerName(ir.getName() != null ? ir.getName() : "overlay"));
			Path f = dir.resolve(prefix + name + ".kmz");
			Files.deleteIfExists(f);
			Path tif = Files.createTempFile("geo-overlay", ".tif");
			try {
				Files.deleteIfExists(tif);
				writeOverlay(ir, gt, wkt, tif, "GTiff", true, name);
				try (GdalDataset ds = Gdal.open(tif.toString())) {
					kmz(ds, f);
				}
			} finally {
				Files.deleteIfExists(tif);
			}
			files.add(f);
			rasters.add(name);
		}
	}

	private static void kmz(GdalDataset source, Path f) {
		try (GdalDataset out = Gdal.translate(source, f.toString(), "-of", "KMLSUPEROVERLAY", "-co", "FORMAT=AUTO")) {
			out.flush();
		}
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
	/* The QGIS styles of the layers (layer name: QML) from their first features */
	private static Map<String, String> styles(Map<String, List<Item>> layers, double[] gt) {
		Map<String, String> m = new LinkedHashMap<String, String>();
		for (Map.Entry<String, List<Item>> e : layers.entrySet()) {
			Item first = e.getValue().get(0);
			m.put(e.getKey(), GeoLayerStyle.qml(first.roi, first.kind, Math.abs(gt[1])));
		}
		return m;
	}

	/* The QGIS style next to a data file of one layer */
	private static void sidecar(Path file, List<Item> items, double[] gt, List<String> warnings) {
		try {
			GeoLayerStyle.writeSidecar(file, GeoLayerStyle.qml(items.get(0).roi, items.get(0).kind, Math.abs(gt[1])));
		} catch (IOException ex) {
			warnings.add("The style " + GeoLayerStyle.sidecar(file).getFileName() + " could not be written: " + ex.getMessage());
		}
	}

	static Map<String, List<Item>> layers(Roi[] rois, double[] gt, boolean groupLayers) {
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

	/* The fields of every layer (written from the ROI, not from its properties) */
	/** The field of the ids of the ROIs (the layers for R and Python) */
	static final String ROI_ID = "roi_id";
	private static final List<String> FIXED = List.of("name", "group", "group_name", "type", "c", "z", "t", "stroke", "fill", "text", ROI_ID);

	/* True for the fields written from the ROI itself */
	static boolean isFixed(String field) {
		return field != null && FIXED.contains(field.toLowerCase(Locale.ROOT));
	}

	/*
	 * styles: the colours of the ROIs as OGR style strings (KML); maxName: the
	 * length of the field names (Shapefiles: 10), 0 without limit; ids: the field
	 * of the ids of the ROIs
	 */
	private static int writeLayer(GdalDataset ds, String name, List<Item> items, SpatialReference srs, boolean styles, int maxName, boolean ids) {
		return writeLayer(ds, name, items, srs, styles, maxName, ids, new String[0]);
	}

	/* options: the layer creation options of the driver; maxName < 0: only the geometries (DXF) */
	private static int writeLayer(GdalDataset ds, String name, List<Item> items, SpatialReference srs, boolean styles, int maxName, boolean ids, String[] options) {
		String kind = items.get(0).kind;
		GeometryType type = kind.equals(POINTS) ? GeometryType.MULTIPOINT : kind.equals(LINES) ? GeometryType.MULTILINESTRING : GeometryType.MULTIPOLYGON;
		VectorLayer layer = ds.createLayer(name, srs, type, options);
		if (maxName < 0) {
			for (Item i : items) {
				layer.addFeature(new LinkedHashMap<String, Object>(), i.wkt, styles ? style(i.roi, i.kind) : null);
			}
			layer.sync();
			return items.size();
		}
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
		if (ids) {
			layer.createField(ROI_ID, FieldType.STRING);
		}
		/* The properties of the ROIs as fields (the attributes of imported layers, of the table, of R and Python) */
		List<Map<String, String>> props = new ArrayList<Map<String, String>>();
		Map<String, String> fields = new LinkedHashMap<String, String>();
		Set<String> used = new LinkedHashSet<String>();
		for (String f : FIXED) {
			used.add(f.toLowerCase(Locale.ROOT));
		}
		/* The declared fields of a vector layer (see GeoVectorLayer): written with their types, also when empty */
		Map<String, FieldType> declared = new LinkedHashMap<String, FieldType>();
		for (Item i : items) {
			for (Map.Entry<String, String> d : GeoVectorLayer.types(i.roi).entrySet()) {
				declared.putIfAbsent(d.getKey(), GeoVectorLayer.fieldType(d.getValue()));
				if (!fields.containsKey(d.getKey())) {
					fields.put(d.getKey(), fieldName(d.getKey(), used, maxName));
				}
			}
		}
		for (Item i : items) {
			Map<String, String> p = attributes(i.roi);
			props.add(p);
			for (String k : p.keySet()) {
				if (!fields.containsKey(k)) {
					fields.put(k, fieldName(k, used, maxName));
				}
			}
		}
		Map<String, FieldType> types = new LinkedHashMap<String, FieldType>();
		for (Map.Entry<String, String> f : fields.entrySet()) {
			List<String> values = new ArrayList<String>();
			for (Map<String, String> p : props) {
				values.add(p.get(f.getKey()));
			}
			FieldType declaredType = declared.get(f.getKey());
			if (declaredType != null) {
				/* The values must fit the declared type */
				for (int k = 0; k < values.size(); k++) {
					try {
						GeoVectorLayer.value(declaredType, values.get(k));
					} catch (IllegalArgumentException e) {
						throw new GdalException(e.getMessage() + " (field " + f.getKey() + ", ROI " + items.get(k).roi.getName() + ")");
					}
				}
			}
			types.put(f.getKey(), declaredType != null ? declaredType : fieldType(values));
			layer.createField(f.getValue(), types.get(f.getKey()));
		}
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
			if (ids) {
				a.put(ROI_ID, GeoAttributes.id(r));
			}
			Map<String, String> p = props.get(n);
			for (Map.Entry<String, String> f : fields.entrySet()) {
				String v = p.get(f.getKey());
				FieldType t = types.get(f.getKey());
				a.put(f.getValue(), v == null || v.isEmpty() ? null : t == FieldType.STRING ? v : GeoVectorLayer.value(t, v));
			}
			layer.addFeature(a, i.wkt, styles ? style(r, i.kind) : null);
			n++;
		}
		layer.sync();
		return n;
	}

	/**
	 * The properties of a ROI (key: value lines of {@link Roi#getProperties()})
	 * without the grid tags (geo_*) and without the fixed fields (written from the
	 * ROI itself; an imported layer has them as properties too).
	 */
	static Map<String, String> attributes(Roi r) {
		Map<String, String> m = new LinkedHashMap<String, String>();
		String s = r.getPropertyCount() > 0 ? r.getProperties() : null;
		if (s == null) {
			return m;
		}
		for (String line : s.split("\n")) {
			int i = line.indexOf(": ");
			if (i <= 0) {
				continue;
			}
			String k = line.substring(0, i);
			if (k.startsWith("geo_") || FIXED.contains(k.toLowerCase(Locale.ROOT))) {
				continue;
			}
			/* The value itself (getProperties() joins key and value) */
			String v = r.getProperty(k);
			if (v != null) {
				m.put(k, v);
			}
		}
		return m;
	}

	/*
	 * The type of a field: integers (no leading zeros: codes like 007 stay text),
	 * real numbers, else strings; empty values don't count
	 */
	static FieldType fieldType(List<String> values) {
		boolean integer = true, real = true, any = false;
		for (String v : values) {
			if (v == null || v.trim().isEmpty()) {
				continue;
			}
			any = true;
			String t = v.trim();
			boolean leadingZero = t.matches("-?0\\d.*");
			if (leadingZero || !t.matches("-?\\d+")) {
				integer = false;
			} else {
				try {
					Long.parseLong(t);
				} catch (NumberFormatException e) {
					integer = false;
				}
			}
			if (leadingZero || !t.matches("[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?")) {
				real = false;
			}
			if (!integer && !real) {
				return FieldType.STRING;
			}
		}
		return !any ? FieldType.STRING : integer ? FieldType.INTEGER64 : FieldType.REAL;
	}

	/* A field name: unique (case ignored), not reserved (fid, geom), at most maxName characters (0: any) */
	private static String fieldName(String key, Set<String> used, int maxName) {
		String n = key.trim().replaceAll("\\s+", "_");
		String lower = n.toLowerCase(Locale.ROOT);
		if (n.isEmpty() || lower.equals("fid") || lower.equals("geom") || lower.equals("geometry") || lower.equals("ogc_fid")) {
			n = "attr_" + n;
		}
		String base = maxName > 0 && n.length() > maxName ? n.substring(0, maxName) : n;
		String name = base;
		for (int k = 2; used.contains(name.toLowerCase(Locale.ROOT)); k++) {
			String suffix = "_" + k;
			name = (maxName > 0 && base.length() + suffix.length() > maxName ? base.substring(0, maxName - suffix.length()) : base) + suffix;
		}
		used.add(name.toLowerCase(Locale.ROOT));
		return name;
	}

	/*
	 * The OGR style of a ROI: points an icon (a SYMBOL needs an id, the LIBKML
	 * driver crashes without), lines a pen, polygons a pen and a brush
	 * (transparent without fill colour)
	 */
	static String style(Roi r, String kind) {
		java.awt.Color stroke = r.getStrokeColor() != null ? r.getStrokeColor() : Roi.getColor();
		if (kind.equals(POINTS)) {
			return "SYMBOL(id:\"" + KML_ICON + "\",c:" + rgba(stroke) + ")";
		}
		String pen = "PEN(c:" + rgba(stroke) + ",w:" + Math.max(2, Math.round(r.getStrokeWidth())) + "px)";
		if (kind.equals(LINES)) {
			return pen;
		}
		java.awt.Color fill = r.getFillColor();
		return pen + ";BRUSH(fc:" + (fill == null ? "#00000000" : rgba(fill)) + ")";
	}

	private static String rgba(java.awt.Color c) {
		return String.format(Locale.ROOT, "#%02X%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue(), c.getAlpha());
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
		/* Simple rings which touch only at vertices (valid polygons) */
		List<FloatPolygon> simple = new ArrayList<FloatPolygon>();
		if (r instanceof ShapeRoi) {
			simple = cleanRings(rings);
		} else {
			for (FloatPolygon p : rings) {
				simple.addAll(simpleRings(p));
			}
		}
		if (simple.isEmpty()) {
			return null;
		}
		/* Repaired with GEOS if still not valid (a hole touching its outer ring at several vertices) */
		return new Item(r, POLYGONS, Gdal.makeValidPolygon(multiPolygon(simple, gt)));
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
			/* A point inside the ring (a vertex can lie on the boundary of another ring) */
			double[] in = insidePoint(rings.get(i));
			for (int j = 0; j < n; j++) {
				if (i != j && area[j] > area[i] && contains(rings.get(j), in[0], in[1])) {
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

	/*
	 * The rings of a composite selection (java.awt.geom.Area) rebuilt from their
	 * edges: the subpaths of an Area can share edges (pieces of one area) and
	 * touch themselves. Shared edges in opposite directions cancel, the rest is
	 * traced (the interior on the left) and split into simple rings which touch
	 * only at vertices.
	 */
	static List<FloatPolygon> cleanRings(List<FloatPolygon> input) {
		List<FloatPolygon> rings = new ArrayList<FloatPolygon>();
		for (FloatPolygon p : input) {
			rings.addAll(simpleRings(p));
		}
		int n = rings.size();
		if (n == 0) {
			return rings;
		}
		/*
		 * The orientation of the subpaths is not reliable (a pixel touching at a
		 * corner): the nesting depth decides, outer rings get a positive area.
		 */
		boolean[] reverse = new boolean[n];
		for (int i = 0; i < n; i++) {
			double[] in = insidePoint(rings.get(i));
			double ai = Math.abs(signedArea(rings.get(i)));
			int depth = 0;
			for (int j = 0; j < n; j++) {
				if (i != j && Math.abs(signedArea(rings.get(j))) > ai && contains(rings.get(j), in[0], in[1])) {
					depth++;
				}
			}
			reverse[i] = (signedArea(rings.get(i)) > 0) != (depth % 2 == 0);
		}
		/* The directed edges (outer rings with a positive area), split at the vertices on them */
		java.util.Map<Float, java.util.TreeSet<Float>> onX = new java.util.HashMap<Float, java.util.TreeSet<Float>>();
		java.util.Map<Float, java.util.TreeSet<Float>> onY = new java.util.HashMap<Float, java.util.TreeSet<Float>>();
		for (FloatPolygon p : rings) {
			for (int i = 0; i < p.npoints; i++) {
				onX.computeIfAbsent(p.xpoints[i], k -> new java.util.TreeSet<Float>()).add(p.ypoints[i]);
				onY.computeIfAbsent(p.ypoints[i], k -> new java.util.TreeSet<Float>()).add(p.xpoints[i]);
			}
		}
		java.util.Map<Long, java.util.Map<Long, Integer>> out = new java.util.HashMap<Long, java.util.Map<Long, Integer>>();
		for (int r = 0; r < n; r++) {
			FloatPolygon p = rings.get(r);
			int m = p.npoints;
			boolean forward = !reverse[r];
			for (int k = 0; k < m; k++) {
				int i = forward ? k : m - 1 - k, j = forward ? (k + 1) % m : (2 * m - 2 - k) % m;
				float x0 = p.xpoints[i], y0 = p.ypoints[i], x1 = p.xpoints[j], y1 = p.ypoints[j];
				List<float[]> pts = new ArrayList<float[]>();
				pts.add(new float[] { x0, y0 });
				if (x0 == x1) {
					java.util.NavigableSet<Float> ys = onX.get(x0).subSet(Math.min(y0, y1), false, Math.max(y0, y1), false);
					for (float y : y0 < y1 ? ys : ys.descendingSet()) {
						pts.add(new float[] { x0, y });
					}
				} else if (y0 == y1) {
					java.util.NavigableSet<Float> xs = onY.get(y0).subSet(Math.min(x0, x1), false, Math.max(x0, x1), false);
					for (float x : x0 < x1 ? xs : xs.descendingSet()) {
						pts.add(new float[] { x, y0 });
					}
				}
				pts.add(new float[] { x1, y1 });
				for (int t = 0; t + 1 < pts.size(); t++) {
					long a = key(pts.get(t)[0], pts.get(t)[1]), b = key(pts.get(t + 1)[0], pts.get(t + 1)[1]);
					java.util.Map<Long, Integer> back = out.get(b);
					Integer c = back == null ? null : back.get(a);
					if (c != null) {
						/* The same edge in the opposite direction: inside the area */
						if (c == 1) {
							back.remove(a);
						} else {
							back.put(a, c - 1);
						}
					} else {
						out.computeIfAbsent(a, v -> new java.util.HashMap<Long, Integer>()).merge(b, 1, Integer::sum);
					}
				}
			}
		}
		/* The rings: the leftmost turn at each vertex (rings touch only at vertices) */
		List<FloatPolygon> result = new ArrayList<FloatPolygon>();
		while (true) {
			long start = 0, next = 0;
			boolean found = false;
			for (java.util.Map.Entry<Long, java.util.Map<Long, Integer>> e : out.entrySet()) {
				if (!e.getValue().isEmpty()) {
					start = e.getKey();
					next = e.getValue().keySet().iterator().next();
					found = true;
					break;
				}
			}
			if (!found) {
				break;
			}
			List<float[]> ring = new ArrayList<float[]>();
			long prev = start, cur = start;
			ring.add(point(start));
			take(out, start, next);
			prev = start;
			cur = next;
			int guard = 0;
			while (cur != start && guard++ < 10000000) {
				ring.add(point(cur));
				java.util.Map<Long, Integer> targets = out.get(cur);
				if (targets == null || targets.isEmpty()) {
					break;
				}
				float[] a = point(prev), b = point(cur);
				double dx = b[0] - a[0], dy = b[1] - a[1], best = -10;
				long choice = 0;
				for (long t : targets.keySet()) {
					float[] c = point(t);
					double ex = c[0] - b[0], ey = c[1] - b[1];
					double turn = Math.atan2(dx * ey - dy * ex, dx * ex + dy * ey);
					if (turn >= Math.PI - 1e-12) {
						turn = -2 * Math.PI;
					}
					if (turn > best) {
						best = turn;
						choice = t;
					}
				}
				take(out, cur, choice);
				prev = cur;
				cur = choice;
			}
			/* Without the vertices inside straight edges */
			FloatPolygon f = new FloatPolygon();
			int m = ring.size();
			for (int i = 0; i < m; i++) {
				float[] a = ring.get((i + m - 1) % m), b = ring.get(i), c = ring.get((i + 1) % m);
				double cross = (double) (b[0] - a[0]) * (c[1] - b[1]) - (double) (b[1] - a[1]) * (c[0] - b[0]);
				double dot = (double) (b[0] - a[0]) * (c[0] - b[0]) + (double) (b[1] - a[1]) * (c[1] - b[1]);
				if (cross != 0 || dot <= 0) {
					f.addPoint(b[0], b[1]);
				}
			}
			result.addAll(simpleRings(f));
		}
		return result;
	}

	private static long key(float x, float y) {
		return ((long) Float.floatToIntBits(x) << 32) | (Float.floatToIntBits(y) & 0xffffffffL);
	}

	private static float[] point(long key) {
		return new float[] { Float.intBitsToFloat((int) (key >>> 32)), Float.intBitsToFloat((int) key) };
	}

	private static void take(java.util.Map<Long, java.util.Map<Long, Integer>> out, long a, long b) {
		java.util.Map<Long, Integer> t = out.get(a);
		int c = t.get(b);
		if (c == 1) {
			t.remove(b);
		} else {
			t.put(b, c - 1);
		}
	}

	/*
	 * Splits a ring at its repeated vertices into simple rings: a ring which
	 * touches itself is not valid (OGC), two rings touching at a vertex are.
	 */
	static List<FloatPolygon> simpleRings(FloatPolygon p) {
		int n = p.npoints;
		if (n > 1 && p.xpoints[0] == p.xpoints[n - 1] && p.ypoints[0] == p.ypoints[n - 1]) {
			n--;
		}
		List<FloatPolygon> out = new ArrayList<FloatPolygon>();
		List<float[]> path = new ArrayList<float[]>();
		java.util.Map<Long, Integer> index = new java.util.HashMap<Long, Integer>();
		for (int i = 0; i < n; i++) {
			float x = p.xpoints[i], y = p.ypoints[i];
			if (!path.isEmpty()) {
				float[] last = path.get(path.size() - 1);
				if (last[0] == x && last[1] == y) {
					continue;
				}
			}
			long key = key(x, y);
			Integer k = index.get(key);
			if (k != null) {
				/* A loop from the first visit of the vertex to here */
				List<float[]> loop = new ArrayList<float[]>(path.subList(k, path.size()));
				for (int j = k + 1; j < path.size(); j++) {
					float[] q = path.get(j);
					index.remove(key(q[0], q[1]));
				}
				path.subList(k + 1, path.size()).clear();
				addRing(out, loop);
			} else {
				index.put(key, path.size());
				path.add(new float[] { x, y });
			}
		}
		addRing(out, path);
		return out;
	}

	private static void addRing(List<FloatPolygon> out, List<float[]> pts) {
		if (pts.size() < 3) {
			return;
		}
		FloatPolygon f = new FloatPolygon();
		for (float[] q : pts) {
			f.addPoint(q[0], q[1]);
		}
		if (signedArea(f) != 0) {
			out.add(f);
		}
	}

	/* A point inside a ring: beside the middle of its first edge (on the inner side) */
	static double[] insidePoint(FloatPolygon p) {
		double x0 = p.xpoints[0], y0 = p.ypoints[0], x1 = p.xpoints[1 % p.npoints], y1 = p.ypoints[1 % p.npoints];
		double mx = (x0 + x1) / 2, my = (y0 + y1) / 2, len = Math.max(1e-9, Math.hypot(x1 - x0, y1 - y0));
		double nx = -(y1 - y0) / len * 0.01, ny = (x1 - x0) / len * 0.01;
		return contains(p, mx + nx, my + ny) ? new double[] { mx + nx, my + ny } : new double[] { mx - nx, my - ny };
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
		if (depth == 64) {
			warnings.add("GeoPackage coverages hold 32-bit floats: the 64-bit image is written with 32-bit precision (a GeoTIFF keeps 64 bit)");
		}
		if (depth == 16 || depth == 32 || depth == 64) {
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
					b.write((float[]) ip.convertToFloat().getPixels());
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

	/* A file and the files of its format next to it (MapInfo: .dat, .map, .id, .ind; CSV: .csvt, .prj) */
	private static void deleteWithSidecars(Path file) throws IOException {
		Files.deleteIfExists(file);
		String base = baseName(file), name = file.getFileName().toString().toLowerCase(Locale.ROOT);
		String[] sidecars = name.endsWith(".tab") ? new String[] { ".dat", ".map", ".id", ".ind" } : name.endsWith(".csv") ? new String[] { ".csvt", ".prj" } : new String[0];
		for (String ext : sidecars) {
			Files.deleteIfExists(file.resolveSibling(base + ext));
		}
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
