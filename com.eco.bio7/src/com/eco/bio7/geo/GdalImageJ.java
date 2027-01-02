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
import java.util.List;
import java.util.Map;
import java.util.Locale;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Feature;
import com.eco.bio7.gdal.FieldType;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.Geometry;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.VectorLayer;

import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.PointRoi;
import ij.gui.PolygonRoi;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.measure.Calibration;
import ij.plugin.frame.RoiManager;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.DoubleProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.LUT;
import ij.process.ShortProcessor;

/**
 * GDAL and ImageJ: rasters of all formats of GDAL as ImageJ images (with the
 * georeferencing as calibration and properties), ImageJ images as GeoTIFF, the
 * vectors of GDAL as ROIs of an image. GDAL must be loaded (see
 * com.eco.bio7.gdal.ui.GdalActivation).
 */
public final class GdalImageJ {

	/** The properties of the image with the georeferencing of GDAL (for the export). */
	public static final String GEOTRANSFORM = "GDAL.GeoTransform", PROJECTION = "GDAL.Projection", NODATA = "GDAL.NoData", SOURCE = "GDAL.Source";

	/* Larger rasters are read as overview (pixels per image) */
	static final long MAX_PIXELS = 120_000_000L;

	private GdalImageJ() {
	}

	/**
	 * Reads a raster as ImageJ image (not shown): 8 bit and 16 bit (unsigned) keep
	 * their type, other types are 32 bit (no data as NaN), RGB(A) bands of 8 bit an
	 * RGB image, a palette band an 8 bit image with the colors. Several bands are a
	 * stack. Very large rasters are read as overview.
	 */
	public static ImagePlus open(Path file) {
		try (GdalDataset ds = Gdal.open(file.toString())) {
			int bands = ds.bandCount();
			if (bands == 0) {
				throw new GdalException("The file has no raster (a vector file?): " + file);
			}
			int w = ds.width(), h = ds.height();
			/* An overview of a very large raster (GDAL uses the overviews of the file) */
			double factor = Math.max(1, Math.sqrt((double) w * h / MAX_PIXELS));
			int bw = (int) Math.max(1, Math.round(w / factor)), bh = (int) Math.max(1, Math.round(h / factor));
			String title = file.getFileName().toString();
			ImagePlus imp;
			if (isRgb(ds)) {
				imp = new ImagePlus(title, rgb(ds, bw, bh));
			} else {
				ImageStack stack = new ImageStack(bw, bh);
				for (int i = 1; i <= bands; i++) {
					GdalBand b = ds.band(i);
					String desc = b.description();
					String label = !desc.isBlank() ? desc : "Band " + i + ("Undefined".equals(b.colorInterpretation()) ? "" : " (" + b.colorInterpretation() + ")");
					stack.addSlice(label, processor(b, w, h, bw, bh));
				}
				imp = new ImagePlus(title, stack);
			}
			georeference(imp, ds, (double) w / bw, (double) h / bh);
			imp.setProperty(SOURCE, file.toString());
			if (factor > 1) {
				imp.setProperty(GeoPyramid.DOWNSAMPLE, (double) w / bw + " " + (double) h / bh);
			}
			imp.setProperty("Info", ds.info() + (factor > 1 ? "\nRead as overview: " + bw + " x " + bh + " of " + w + " x " + h + " pixels\n" : ""));
			return imp;
		}
	}

	/**
	 * A small image of a raster (not shown, e.g. a thumbnail): the RGB bands or the
	 * first band, read at most size pixels wide and high (GDAL uses the overviews of
	 * the file). The property "Info" describes the raster.
	 */
	public static ImagePlus preview(Path file, int size) {
		try (GdalDataset ds = Gdal.open(file.toString())) {
			int bands = ds.bandCount();
			if (bands == 0) {
				throw new GdalException("The file has no raster (a vector file?): " + file);
			}
			int w = ds.width(), h = ds.height();
			double factor = Math.max(1, (double) Math.max(w, h) / Math.max(1, size));
			int bw = (int) Math.max(1, Math.round(w / factor)), bh = (int) Math.max(1, Math.round(h / factor));
			String title = file.getFileName().toString();
			ImagePlus imp;
			if (isRgb(ds)) {
				imp = new ImagePlus(title, rgb(ds, bw, bh));
			} else {
				GdalBand b = ds.band(1);
				int[] table = b.dataType() == GdalDataType.BYTE ? b.colorTable() : null;
				if (table != null) {
					/* A palette: the colors of the reduced band */
					ByteProcessor ip = new ByteProcessor(bw, bh, read(b, w, h, bw, bh));
					ip.setLut(lut(table));
					imp = new ImagePlus(title, ip);
				} else {
					imp = new ImagePlus(title, processor(b, w, h, bw, bh));
				}
			}
			String srs = ds.projection();
			imp.setProperty("Info", "GDAL driver: " + ds.driverName() + "\nSize: " + w + " x " + h + ", " + bands + (bands == 1 ? " band" : " bands")
					+ "\nData type: " + ds.band(1).dataType() + "\nGeoreferenced: " + (ds.geoTransform() != null ? "yes" : "no")
					+ (srs != null && !srs.isBlank() ? "" : " (no coordinate system)") + "\n");
			return imp;
		}
	}

	private static boolean isRgb(GdalDataset ds) {
		int n = ds.bandCount();
		if ((n != 3 && n != 4) || ds.band(1).dataType() != GdalDataType.BYTE) {
			return false;
		}
		return "Red".equals(ds.band(1).colorInterpretation()) && "Green".equals(ds.band(2).colorInterpretation())
				&& "Blue".equals(ds.band(3).colorInterpretation());
	}

	private static ColorProcessor rgb(GdalDataset ds, int bw, int bh) {
		int w = ds.width(), h = ds.height();
		byte[] r = read(ds.band(1), w, h, bw, bh), g = read(ds.band(2), w, h, bw, bh), b = read(ds.band(3), w, h, bw, bh);
		int[] px = new int[bw * bh];
		for (int i = 0; i < px.length; i++) {
			px[i] = 0xff000000 | (r[i] & 0xff) << 16 | (g[i] & 0xff) << 8 | (b[i] & 0xff);
		}
		return new ColorProcessor(bw, bh, px);
	}

	private static byte[] read(GdalBand b, int w, int h, int bw, int bh) {
		if (bw == w && bh == h) {
			return b.readBytes();
		}
		float[] f = b.readFloats(0, 0, w, h, bw, bh);
		byte[] out = new byte[f.length];
		for (int i = 0; i < f.length; i++) {
			out[i] = (byte) Math.max(0, Math.min(255, Math.round(f[i])));
		}
		return out;
	}

	private static ImageProcessor processor(GdalBand b, int w, int h, int bw, int bh) {
		GdalDataType t = b.dataType();
		boolean full = bw == w && bh == h;
		Double noData = b.noData();
		if (full && t == GdalDataType.BYTE) {
			ByteProcessor ip = new ByteProcessor(bw, bh, b.readBytes());
			int[] table = b.colorTable();
			if (table != null) {
				ip.setLut(lut(table));
			}
			return ip;
		}
		if (full && t == GdalDataType.UINT16) {
			return new ShortProcessor(bw, bh, b.readShorts(), null);
		}
		if (wide(b)) {
			/* 64 bit: Float64 and integers beyond the precision of a float */
			double[] px = full ? b.readDoubles() : b.readDoubles(0, 0, w, h, bw, bh);
			if (noData != null) {
				double nd = noData;
				for (int i = 0; i < px.length; i++) {
					if (px[i] == nd) {
						px[i] = Double.NaN;
					}
				}
			}
			DoubleProcessor ip = new DoubleProcessor(bw, bh, px);
			ip.resetMinAndMax();
			return ip;
		}
		float[] px = full ? b.readFloats() : b.readFloats(0, 0, w, h, bw, bh);
		if (noData != null) {
			float nd = noData.floatValue();
			for (int i = 0; i < px.length; i++) {
				if (px[i] == nd) {
					px[i] = Float.NaN;
				}
			}
		}
		FloatProcessor ip = new FloatProcessor(bw, bh, px);
		ip.resetMinAndMax();
		return ip;
	}

	/**
	 * True if the band is read as 64 bit image: Float64, Int64 and UInt64, and
	 * Int32 and UInt32 with values beyond the integers of a float (2^24).
	 */
	static boolean wide(GdalBand b) {
		GdalDataType t = b.dataType();
		if (t == GdalDataType.FLOAT64 || t == GdalDataType.INT64 || t == GdalDataType.UINT64 || t == GdalDataType.CFLOAT64) {
			return true;
		}
		if (t == GdalDataType.INT32 || t == GdalDataType.UINT32) {
			try {
				double[] mm = b.minMax(true);
				return mm != null && Math.max(Math.abs(mm[0]), Math.abs(mm[1])) > (1 << 24);
			} catch (RuntimeException e) {
				return false;
			}
		}
		return false;
	}

	/* The values of a processor as doubles */
	private static double[] doubles(ImageProcessor ip) {
		double[] d = new double[ip.getPixelCount()];
		for (int i = 0; i < d.length; i++) {
			d[i] = ip.getf(i);
		}
		return d;
	}

	private static LUT lut(int[] argb) {
		byte[] r = new byte[256], g = new byte[256], b = new byte[256];
		for (int i = 0; i < Math.min(256, argb.length); i++) {
			r[i] = (byte) (argb[i] >> 16);
			g[i] = (byte) (argb[i] >> 8);
			b[i] = (byte) argb[i];
		}
		return new LUT(r, g, b);
	}

	/* The georeferencing as calibration (a north-up raster) and as properties */
	private static void georeference(ImagePlus imp, GdalDataset ds, double sx, double sy) {
		double[] gt = ds.geoTransform();
		String wkt = ds.projection();
		if (gt == null) {
			return;
		}
		/* The geotransform of the (possibly resampled) image */
		double[] g = { gt[0], gt[1] * sx, gt[2] * sy, gt[3], gt[4] * sx, gt[5] * sy };
		georeference(imp, g, wkt, ds.bandCount() > 0 ? ds.band(1).noData() : null);
	}

	/**
	 * Georeferences an image: the GDAL geotransform and the coordinate system (WKT,
	 * may be null) as properties, the calibration in map units for a north-up
	 * raster.
	 *
	 * @param nd the no data value (may be null)
	 */
	public static void georeference(ImagePlus imp, double[] g, String wkt, Double nd) {
		if (g == null || g.length != 6) {
			throw new IllegalArgumentException("A geotransform with 6 values is expected");
		}
		/* Images made from this image with ImageJ get the georeference */
		GeoTransfer.install();
		imp.setProperty(GEOTRANSFORM, join(g));
		if (wkt != null && !wkt.isBlank()) {
			imp.setProperty(PROJECTION, wkt);
		}
		if (nd != null) {
			imp.setProperty(NODATA, String.valueOf(nd));
		}
		if (g[2] == 0 && g[4] == 0 && g[1] != 0 && g[5] != 0) {
			Calibration cal = imp.getCalibration();
			cal.pixelWidth = Math.abs(g[1]);
			cal.pixelHeight = Math.abs(g[5]);
			cal.xOrigin = -g[0] / g[1];
			if (g[5] < 0) {
				/* North up: y grows upwards */
				cal.setInvertY(true);
				cal.yOrigin = g[3] / cal.pixelHeight;
			} else {
				cal.yOrigin = -g[3] / g[5];
			}
			cal.setUnit(unit(wkt));
		}
	}

	/* The measurement units of the map units (metres, feet) and their size in map units */
	private static final String[] METRIC = { "m", "cm", "mm", "km" };
	private static final double[] METRIC_SIZE = { 1, 0.01, 0.001, 1000 };
	private static final String[] IMPERIAL = { "ft", "in", "yd", "mi" };
	private static final double[] IMPERIAL_SIZE = { 1, 1 / 12.0, 3, 5280 };
	/* The unit of the coordinate systems (a cache: parsing a WKT is slow) */
	private static final java.util.Map<String, String> CRS_UNITS = new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * The measurement units of a georeferenced image in a projected coordinate
	 * system: m, cm, mm, km (metres) or ft, in, yd, mi (feet), the first is the
	 * unit of the coordinate system.
	 *
	 * @param imp the image
	 * @return the units or null (not georeferenced, longitude/latitude, no
	 *         coordinate system)
	 */
	public static String[] measurementUnits(ImagePlus imp) {
		String base = crsUnit(imp);
		return "m".equals(base) ? METRIC.clone() : "ft".equals(base) ? IMPERIAL.clone() : null;
	}

	/**
	 * Sets the unit of the ImageJ measurements of a georeferenced image (e.g., mm
	 * for an orthophoto of a few millimetres per pixel): the calibration (pixel
	 * size, unit) of ImageJ in this unit, so Measure, Analyze Particles, the scale
	 * bar and profiles use it; the georeference stays (the map coordinates are
	 * still in the unit of the coordinate system, e.g. m). The default is the unit
	 * of the coordinate system.
	 *
	 * @param imp  the image (projected coordinate system)
	 * @param unit a unit of measurementUnits, e.g. "mm"
	 */
	public static void setMeasurementUnit(ImagePlus imp, String unit) {
		String[] units = measurementUnits(imp);
		if (units == null) {
			throw new IllegalArgumentException("The image is not georeferenced in a projected coordinate system (metres or feet)");
		}
		int k = java.util.Arrays.asList(units).indexOf(unit);
		if (k < 0) {
			throw new IllegalArgumentException("Unknown unit: " + unit + " (" + String.join(", ", units) + ")");
		}
		double[] gt = GdalExport.geoTransform(imp);
		if (gt == null || gt[2] != 0 || gt[4] != 0) {
			throw new IllegalArgumentException("The image has no calibration in map units (e.g. a rotated raster)");
		}
		double size = "m".equals(units[0]) ? METRIC_SIZE[k] : IMPERIAL_SIZE[k];
		Calibration cal = imp.getCalibration();
		/* The pixel size in the new unit; the origin (in pixels) stays */
		cal.pixelWidth = Math.abs(gt[1]) / size;
		cal.pixelHeight = Math.abs(gt[5]) / size;
		cal.setUnit(unit);
		imp.setCalibration(cal);
	}

	/*
	 * The size of a calibration unit in the unit of the coordinate system (e.g.
	 * 0.001 for mm in a metric system), 1 if it is that unit or not convertible
	 */
	static double unitSize(ImagePlus imp, String calUnit) {
		if (calUnit == null) {
			return 1;
		}
		String u = calUnit.trim();
		int km = java.util.Arrays.asList(METRIC).indexOf(u), ki = java.util.Arrays.asList(IMPERIAL).indexOf(u);
		/* The unit of the coordinate system (the default) or not a length unit */
		if (km <= 0 && ki <= 0) {
			return 1;
		}
		String base = crsUnit(imp);
		if (km > 0 && "m".equals(base)) {
			return METRIC_SIZE[km];
		}
		if (ki > 0 && "ft".equals(base)) {
			return IMPERIAL_SIZE[ki];
		}
		return 1;
	}

	/* The unit of the coordinate system of an image (m, ft, degree) or null */
	static String crsUnit(ImagePlus imp) {
		String wkt = GdalExport.projection(imp);
		if (wkt == null) {
			return null;
		}
		String u = CRS_UNITS.get(wkt);
		if (u == null) {
			u = unit(wkt);
			if (CRS_UNITS.size() > 200) {
				CRS_UNITS.clear();
			}
			CRS_UNITS.put(wkt, u);
		}
		return u;
	}

	private static String unit(String wkt) {
		if (wkt == null || wkt.isBlank()) {
			return "pixel";
		}
		try (SpatialReference srs = SpatialReference.fromWkt(wkt)) {
			return srs.isGeographic() ? "degree" : wkt.toLowerCase(Locale.ROOT).contains("foot") ? "ft" : "m";
		} catch (GdalException e) {
			return "pixel";
		}
	}

	/**
	 * Writes an ImageJ image as GeoTIFF (compressed): 8 bit as Byte, 16 bit as
	 * UInt16, 32 bit as Float32 (NaN as no data), RGB as 3 bands; a stack as bands.
	 * The georeferencing of an image read with GDAL (or of a calibration in map
	 * units) is written.
	 */
	public static void exportGeoTiff(ImagePlus imp, Path file) {
		exportGeoTiff(imp, file, null);
	}

	/**
	 * Writes an ImageJ image as GeoTIFF (see exportGeoTiff(imp, file)) with
	 * metadata items, e.g. TIFFTAG_COPYRIGHT for the licence of a map.
	 *
	 * @param metadata the items (may be null)
	 */
	public static void exportGeoTiff(ImagePlus imp, Path file, java.util.Map<String, String> metadata) {
		try (GdalDataset ds = write(imp, 0, GdalExport.geoTransform(imp), GdalExport.projection(imp), null, file.toString(), "GTiff", "COMPRESS=DEFLATE",
				"BIGTIFF=IF_SAFER")) {
			if (metadata != null) {
				for (java.util.Map.Entry<String, String> e : metadata.entrySet()) {
					ds.setMetadataItem(e.getKey(), e.getValue(), null);
				}
			}
			ds.flush();
		}
	}

	/**
	 * Writes the pixels of an image into a new raster dataset (close it): 8 bit as
	 * Byte, 16 bit as UInt16, 32 bit as Float32 and 64 bit as Float64 (NaN as no
	 * data), RGB as 3 bands;
	 * the slices of a stack as bands.
	 *
	 * @param slice  the slice (1-based), 0: all slices
	 * @param gt     the geotransform (may be null)
	 * @param wkt    the coordinate system (may be null)
	 * @param noData the no data value of 8 and 16 bit bands (may be null)
	 * @param driver a driver which can create datasets (e.g., "GTiff", "MEM")
	 */
	static GdalDataset write(ImagePlus imp, int slice, double[] gt, String wkt, Double noData, String path, String driver, String... options) {
		int w = imp.getWidth(), h = imp.getHeight();
		ImageStack stack = imp.getStack();
		int from = slice > 0 ? slice : 1, to = slice > 0 ? slice : stack.getSize();
		boolean rgb = imp.getType() == ImagePlus.COLOR_RGB;
		int bands = (rgb ? 3 : 1) * (to - from + 1);
		GdalDataType type = switch (imp.getBitDepth()) {
		case 8, 24 -> GdalDataType.BYTE;
		case 16 -> GdalDataType.UINT16;
		case 64 -> GdalDataType.FLOAT64;
		default -> GdalDataType.FLOAT32;
		};
		GdalDataset ds = Gdal.create(path, driver, w, h, bands, type, options);
		try {
			/* The current georeferencing (the calibration follows a crop or a scaling) */
			if (gt != null) {
				ds.setGeoTransform(gt);
			}
			if (wkt != null && !wkt.isBlank()) {
				ds.setProjection(wkt);
			}
			int band = 1;
			for (int i = from; i <= to; i++) {
				ImageProcessor ip = stack.getProcessor(i);
				/* The name of the band (e.g. of Stack Bands), not ImageJ's default labels */
				String label = stack.getSliceLabel(i);
				if (!rgb && label != null && !label.isBlank() && !label.contains("\n") && label.length() <= 80 && !label.matches("Band \\d+( \\(.*\\))?")) {
					ds.band(band).setDescription(label);
				}
				if (rgb) {
					int[] px = (int[]) ip.getPixels();
					byte[][] c = new byte[3][px.length];
					for (int k = 0; k < px.length; k++) {
						c[0][k] = (byte) (px[k] >> 16);
						c[1][k] = (byte) (px[k] >> 8);
						c[2][k] = (byte) px[k];
					}
					for (byte[] ch : c) {
						ds.band(band++).write(ch);
					}
				} else if (type == GdalDataType.BYTE || type == GdalDataType.UINT16) {
					GdalBand b = ds.band(band++);
					if (type == GdalDataType.BYTE) {
						b.write((byte[]) ip.getPixels());
					} else {
						b.write((short[]) ip.getPixels());
					}
					if (noData != null && !noData.isNaN()) {
						b.setNoData(noData);
					}
				} else if (type == GdalDataType.FLOAT64) {
					GdalBand b = ds.band(band++);
					b.write(ip instanceof DoubleProcessor ? (double[]) ip.getPixels() : doubles(ip));
					b.setNoData(Double.NaN);
				} else {
					GdalBand b = ds.band(band++);
					b.write((float[]) ip.convertToFloat().getPixels());
					b.setNoData(Double.NaN);
				}
			}
			return ds;
		} catch (RuntimeException e) {
			ds.close();
			throw e;
		}
	}

	/**
	 * The features of a vector file as ROIs of the image (in the ROI Manager): the
	 * coordinates are transformed into the coordinate system of the image and into
	 * pixels. Points as point ROIs, lines as polylines, polygons (with holes) as
	 * polygon or composite ROIs. Each layer is a ROI group (named after the layer;
	 * a group with this name is reused). Features written by
	 * {@link GdalExport} keep their group, name, colors and position (the
	 * attributes group, group_name, name, stroke, fill, c, z, t).
	 *
	 * @return the number of ROIs
	 */
	public static int addVectorRois(Path file, ImagePlus imp, RoiManager manager) {
		return addVectorRois(file, imp, manager, null);
	}

	/*
	 * layers: gets the layer (file and layer name) of each added ROI, in the
	 * order of the ROI Manager (null: not needed)
	 */
	static int addVectorRois(Path file, ImagePlus imp, RoiManager manager, List<String> layers) {
		double[] gt = GdalExport.geoTransform(imp);
		if (gt == null) {
			throw new GdalException("The image is not georeferenced (open the raster with GDAL first)");
		}
		String wkt = GdalExport.projection(imp);
		java.util.Set<Integer> used = new java.util.HashSet<Integer>();
		for (Roi r : manager.getRoisAsArray()) {
			used.add(r.getGroup());
		}
		int count = 0;
		try (GdalDataset ds = Gdal.open(file.toString())) {
			for (VectorLayer layer : ds.layers()) {
				if (GeoGpx.skipLayer(file, layer.name()) || GeoLayerStyle.isStylesTable(layer.name())) {
					continue;
				}
				/* The style of the layer (QGIS style in the GeoPackage or next to the file) */
				GeoLayerStyle.Style style = GeoLayerStyle.read(ds, file, layer.name(), Math.abs(gt[1]));
				CoordinateTransform ct = null;
				SpatialReference from = layer.spatialReference();
				SpatialReference to = wkt != null ? SpatialReference.fromWkt(wkt) : null;
				try {
					if (from != null && to != null) {
						ct = from.transformTo(to);
					}
					int layerGroup = -1;
					/* The types of the fields (from the values) and the ROIs of the layer: the declared fields for editing (GeoVectorLayer) */
					Map<String, String> fieldTypes = new java.util.LinkedHashMap<String, String>();
					/* Dates, date-times and booleans keep their type; the others from the values */
					List<String> binary = new java.util.ArrayList<String>();
					for (Map.Entry<String, FieldType> ft : layer.fieldTypes().entrySet()) {
						if (ft.getValue() == FieldType.BINARY) {
							/* Not as ROI properties (text): e.g., photos of a GeoPackage */
							binary.add(ft.getKey());
						} else if (!GeoVectorLayer.isFixed(ft.getKey())) {
							FieldType t = ft.getValue();
							fieldTypes.put(ft.getKey().replace(' ', '_'), t == FieldType.DATE || t == FieldType.DATETIME || t == FieldType.BOOLEAN ? GeoVectorLayer.typeName(t) : null);
						}
					}
					List<Integer> added = new java.util.ArrayList<Integer>();
					for (Feature f : layer.features()) {
						Geometry g = f.geometry();
						if (g == null) {
							continue;
						}
						Roi roi = roi(g, ct, gt);
						if (roi == null) {
							continue;
						}
						Map<String, Object> at = f.attributes();
						/* The group: of the export (attribute), else of the layer */
						int group;
						/* Only with group_name: a column group of other data is no ROI group */
						Number exported = at.containsKey("group_name") && at.get("group") instanceof Number n ? n : null;
						if (exported != null && exported.intValue() >= 0 && exported.intValue() <= Roi.MAX_ROI_GROUP) {
							group = exported.intValue();
							if (group > 0 && at.get("group_name") instanceof String gn && !gn.isBlank() && groupName(group) == null) {
								Roi.setGroupName(group, gn);
							}
						} else {
							if (layerGroup < 0) {
								layerGroup = layerGroup(layer.name(), used);
							}
							group = layerGroup;
						}
						used.add(group);
						if (group > 0) {
							roi.setGroup(group);
						}
						String name = at.get("name") instanceof String n && !n.isBlank() ? n : layer.name() + " " + f.fid() + label(f);
						roi.setName(name);
						/* The attributes as properties of the ROI (e.g., the values of points for an interpolation) */
						for (Map.Entry<String, Object> e : at.entrySet()) {
							if (e.getValue() != null && !(e.getValue() instanceof byte[]) && !e.getKey().isBlank()) {
								roi.setProperty(e.getKey().replace(' ', '_'), attributeText(e.getValue()));
							}
						}
						/* The grid of the image (to convert the ROI when it is used with another raster) */
						RoiGrid.tag(roi, imp);
						java.awt.Color stroke = color(at.get("stroke")), fill = color(at.get("fill"));
						if (stroke != null) {
							roi.setStrokeColor(stroke);
						}
						if (fill != null) {
							roi.setFillColor(fill);
						}
						if (style != null) {
							style.apply(roi);
						}
						int c = number(at.get("c")), z = number(at.get("z")), t = number(at.get("t"));
						if (c > 0 || z > 0 || t > 0) {
							roi.setPosition(c, z, t);
						}
						for (Map.Entry<String, Object> e : at.entrySet()) {
							String k = e.getKey().replace(' ', '_');
							if (fieldTypes.containsKey(k) && fieldTypes.get(k) == null && e.getValue() != null) {
								fieldTypes.put(k, e.getValue() instanceof Integer || e.getValue() instanceof Long ? "integer" : e.getValue() instanceof Number ? "real" : "text");
							}
						}
						manager.addRoi(roi);
						added.add(manager.getCount() - 1);
						if (layers != null) {
							layers.add(file + "\n" + layer.name());
						}
						count++;
					}
					/* The declared fields (a field without values: text) */
					fieldTypes.replaceAll((k, v) -> v == null ? "text" : v);
					for (int index : added) {
						GeoVectorLayer.declare(manager.getRoi(index), layer.name(), fieldTypes);
						/* The folder of relative attachment paths (GeoAttachments) */
						manager.getRoi(index).setProperty(GeoAttachments.ORIGIN, file.toAbsolutePath().toString());
						/* Not saved again to a GeoPackage with binary fields (they would be lost) */
						if (binary.isEmpty() && file.toString().toLowerCase(Locale.ROOT).endsWith(".gpkg")) {
							/* Saved again to the same GeoPackage */
							manager.getRoi(index).setProperty("geo_file", file.toAbsolutePath().toString());
						}
					}
					if (!binary.isEmpty()) {
						System.out.println("GDAL: binary field" + (binary.size() == 1 ? " " : "s ") + String.join(", ", binary) + " of " + layer.name()
								+ " not imported (e.g. photos; they stay in the file, save the layer to a new file)");
					}
				} finally {
					if (ct != null) {
						ct.close();
					}
					if (from != null) {
						from.close();
					}
					if (to != null) {
						to.close();
					}
				}
			}
		}
		return count;
	}

	/*
	 * The group of a layer: the group with the name of the layer, else a free
	 * group (not used by ROIs and without name) named after the layer
	 */
	static int layerGroup(String layer, java.util.Set<Integer> used) {
		String name = layer == null || layer.isBlank() ? "layer" : layer;
		for (int g = 1; g <= 1024; g++) {
			if (name.equals(groupName(g))) {
				return g;
			}
		}
		for (int g = 1; g <= Roi.MAX_ROI_GROUP; g++) {
			if (!used.contains(g) && groupName(g) == null) {
				Roi.setGroupName(g, name);
				return g;
			}
		}
		return 0;
	}

	private static String groupName(int group) {
		String n = Roi.getGroupName(group);
		return n == null || n.isBlank() ? null : n;
	}

	/* "#rrggbb" (of the export) as color, null otherwise */
	private static java.awt.Color color(Object v) {
		if (v instanceof String s && s.matches("#[0-9a-fA-F]{6}")) {
			return new java.awt.Color(Integer.parseInt(s.substring(1), 16));
		}
		return null;
	}

	private static int number(Object v) {
		return v instanceof Number n ? n.intValue() : 0;
	}

	private static String label(Feature f) {
		for (Object v : f.attributes().values()) {
			if (v instanceof String s && !s.isBlank()) {
				return " " + s;
			}
		}
		return "";
	}

	static Roi roi(Geometry g, CoordinateTransform ct, double[] gt) {
		if ("COLLECTION".equals(g.type())) {
			ShapeRoi all = null;
			for (Geometry m : g.members()) {
				Roi r = roi(m, ct, gt);
				if (r != null) {
					ShapeRoi s = new ShapeRoi(r);
					all = all == null ? s : all.or(s);
				}
			}
			return all;
		}
		switch (g.type()) {
		case "POINT": {
			PointRoi points = null;
			for (List<double[][]> part : g.parts()) {
				double[] p = pixel(part.get(0)[0], ct, gt);
				if (points == null) {
					points = new PointRoi(p[0], p[1]);
				} else {
					points.addPoint(p[0], p[1]);
				}
			}
			return points;
		}
		case "LINESTRING": {
			if (g.parts().size() == 1) {
				return polygon(g.parts().get(0).get(0), ct, gt, Roi.POLYLINE);
			}
			/* The lines as subpaths of a shape (fast also for many parts) */
			java.awt.geom.Path2D.Double path = new java.awt.geom.Path2D.Double();
			for (List<double[][]> part : g.parts()) {
				append(path, part.get(0), ct, gt, false);
			}
			return new ShapeRoi(path);
		}
		case "POLYGON": {
			if (g.parts().size() == 1 && g.parts().get(0).size() == 1) {
				return polygon(g.parts().get(0).get(0), ct, gt, Roi.POLYGON);
			}
			/*
			 * All rings in one shape with the even-odd rule: the holes are holes, the parts
			 * do not overlap (valid polygons); no union of areas (slow for countries with
			 * thousands of islands)
			 */
			java.awt.geom.Path2D.Double path = new java.awt.geom.Path2D.Double(java.awt.geom.Path2D.WIND_EVEN_ODD);
			for (List<double[][]> part : g.parts()) {
				for (double[][] ring : part) {
					append(path, ring, ct, gt, true);
				}
			}
			return new ShapeRoi(path);
		}
		default:
			return null;
		}
	}

	private static void append(java.awt.geom.Path2D path, double[][] ring, CoordinateTransform ct, double[] gt, boolean close) {
		float[][] p = pixels(ring, ct, gt);
		if (p[0].length == 0) {
			return;
		}
		path.moveTo(p[0][0], p[1][0]);
		for (int i = 1; i < p[0].length; i++) {
			path.lineTo(p[0][i], p[1][i]);
		}
		if (close) {
			path.closePath();
		}
	}

	private static PolygonRoi polygon(double[][] path, CoordinateTransform ct, double[] gt, int type) {
		float[][] p = pixels(path, ct, gt);
		return new PolygonRoi(p[0], p[1], path.length, type);
	}

	/* The pixels of a path (transformed at once: one native call for all points) */
	private static float[][] pixels(double[][] path, CoordinateTransform ct, double[] gt) {
		int n = path.length;
		double[] x = new double[n], y = new double[n];
		for (int i = 0; i < n; i++) {
			x[i] = path[i][0];
			y[i] = path[i][1];
		}
		if (ct != null) {
			try {
				ct.transform(x, y);
			} catch (GdalException e) {
				/* Single points (a point may not be transformable) */
				for (int i = 0; i < n; i++) {
					double[] w = ct.transform(path[i][0], path[i][1]);
					x[i] = w[0];
					y[i] = w[1];
				}
			}
		}
		float[] px = new float[n], py = new float[n];
		for (int i = 0; i < n; i++) {
			double[] p = pixel(new double[] { x[i], y[i] }, null, gt);
			px[i] = (float) p[0];
			py[i] = (float) p[1];
		}
		return new float[][] { px, py };
	}

	/* World coordinates (of the vector) -> pixels of the image */
	private static double[] pixel(double[] c, CoordinateTransform ct, double[] gt) {
		double[] w = ct != null ? ct.transform(c[0], c[1]) : c;
		double det = gt[1] * gt[5] - gt[2] * gt[4];
		double dx = w[0] - gt[0], dy = w[1] - gt[3];
		return new double[] { snap((gt[5] * dx - gt[2] * dy) / det), snap((-gt[4] * dx + gt[1] * dy) / det) };
	}

	/* Whole pixels stay whole (the error of the transformations, the export rounds to 1/10000 pixel) */
	private static double snap(double v) {
		double r = Math.rint(v);
		return Math.abs(v - r) < 1e-4 ? r : v;
	}

	private static String join(double[] v) {
		StringBuilder s = new StringBuilder();
		for (double d : v) {
			s.append(s.length() > 0 ? " " : "").append(d);
		}
		return s.toString();
	}

	private static double[] split(String s) {
		String[] p = s.trim().split("\\s+");
		double[] v = new double[p.length];
		for (int i = 0; i < p.length; i++) {
			v[i] = Double.parseDouble(p[i]);
		}
		return v;
	}

	/* The text of an attribute: numbers without exponent and without ".0" (e.g., 12127 instead of 12127.0, 9247400 instead of 9.2474E6) */
	static String attributeText(Object v) {
		if ((v instanceof Double || v instanceof Float) && Double.isFinite(((Number) v).doubleValue())) {
			return new java.math.BigDecimal(v.toString()).stripTrailingZeros().toPlainString();
		}
		return String.valueOf(v);
	}

}
