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

import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.FieldType;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.GeometryType;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.VectorLayer;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.CompositeImage;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Line;
import ij.gui.Plot;
import ij.gui.PolygonRoi;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.measure.Calibration;
import ij.measure.Measurements;
import ij.measure.ResultsTable;
import ij.plugin.filter.ThresholdToSelection;
import ij.plugin.frame.RoiManager;
import ij.process.ByteProcessor;
import ij.process.FloatPolygon;
import ij.process.ImageProcessor;
import ij.process.ImageStatistics;

/**
 * The analysis tools of the geodata on the ImageJ canvas: the profile along a
 * line, zonal statistics, clip and reproject, terrain (gdaldem, contour lines),
 * raster to vector (polygons as ROIs), measurements of ROIs in map units and
 * vector to raster (gdal_rasterize on the grid of the image).
 */
public final class GeoAnalysis {

	private static final Color[] COLORS = { Color.BLUE, Color.RED, new Color(0, 150, 0), Color.MAGENTA, Color.ORANGE, Color.CYAN, Color.DARK_GRAY };

	private GeoAnalysis() {
	}

	/* ---------------------------------------------------------------- 1 profile */

	/** The values along the line selection (straight, segmented, freehand) over the distance in map units: a plot and a table. */
	public static void profile(Shell shell) {
		ImagePlus imp = image(shell, "Profile");
		if (imp == null) {
			return;
		}
		GeoReference g = GeoReference.of(imp);
		Roi roi = imp.getRoi();
		if (roi == null || !roi.isLine()) {
			info(shell, "Profile", "Please draw a line on the image (straight, segmented or freehand line).");
			return;
		}
		/* An image of a lower resolution (a level of a large raster): sampled along the line at the full resolution of the raster */
		GeoFullRes fr = GeoFullRes.of(imp);
		List<double[]> s, s0 = null;
		if (fr != null) {
			double[][] v = vertices(roi), v0 = new double[v.length][];
			for (int i = 0; i < v.length; i++) {
				v0[i] = fr.toLevel0(v[i][0], v[i][1]);
			}
			s0 = samples(v0, 1.0);
			s = new ArrayList<>();
			for (double[] q : s0) {
				s.add(fr.toImage(q[0], q[1]));
			}
		} else {
			s = samples(vertices(roi), 1.0);
		}
		List<ImageProcessor> ips = channels(imp);
		List<String> names = channelNames(imp);
		int n = s.size();
		double[] dist = new double[n];
		double[][] values = new double[ips.size()][n];
		boolean geodesic = g.geographic && g.hasLonLat();
		String unit = geodesic ? "m" : g.unit.isEmpty() ? "pixel" : g.unit;
		ResultsTable rt = new ResultsTable();
		double[] prev = null;
		for (int i = 0; i < n; i++) {
			double[] p = s.get(i), m = g.map(p[0], p[1]);
			double[] ll = g.hasLonLat() ? g.lonLat(m[0], m[1]) : null;
			if (prev != null) {
				double d;
				if (geodesic && ll != null) {
					double[] pl = g.lonLat(prev[0], prev[1]);
					d = pl == null ? 0 : GeoMeasure.distance(pl[0], pl[1], ll[0], ll[1]);
				} else {
					d = Math.hypot(m[0] - prev[0], m[1] - prev[1]);
				}
				dist[i] = dist[i - 1] + d;
			}
			prev = m;
			rt.incrementCounter();
			rt.addValue("Distance", dist[i]);
			rt.addValue("X", m[0]);
			rt.addValue("Y", m[1]);
			if (ll != null) {
				rt.addValue("Lon", ll[0]);
				rt.addValue("Lat", ll[1]);
			}
			for (int c = 0; c < ips.size(); c++) {
				values[c][i] = fr != null ? fr.value(fr.band(c), s0.get(i)[0], s0.get(i)[1], true) : interpolate(ips.get(c), p[0], p[1]);
				rt.addValue(names.get(c), values[c][i]);
			}
		}
		if (fr != null) {
			fr.close();
		}
		String full = fr != null ? " (full resolution)" : "";
		rt.setPrecision(ll(g) ? 7 : 3);
		Plot plot = new Plot("Profile of " + imp.getTitle() + full, "Distance (" + unit + ")", ips.size() == 1 ? names.get(0) : "Value");
		StringBuilder legend = new StringBuilder();
		for (int c = 0; c < ips.size(); c++) {
			plot.setColor(COLORS[c % COLORS.length]);
			plot.setLineWidth(1.5f);
			plot.addPoints(dist, values[c], Plot.LINE);
			legend.append(c > 0 ? "\t" : "").append(names.get(c));
		}
		if (ips.size() > 1) {
			plot.addLegend(legend.toString());
		}
		plot.setLimitsToFit(false);
		plot.show();
		GeoTable.show(rt, "Profile of " + imp.getTitle() + full);
		/* The ascent and descent of the first channel (e.g., an elevation model) */
		double up = 0, down = 0, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
		for (int i = 0; i < n; i++) {
			double v = values[0][i];
			if (Double.isNaN(v)) {
				continue;
			}
			min = Math.min(min, v);
			max = Math.max(max, v);
			if (i > 0 && !Double.isNaN(values[0][i - 1])) {
				double dv = v - values[0][i - 1];
				up += Math.max(0, dv);
				down += Math.max(0, -dv);
			}
		}
		System.out.println(String.format(Locale.ROOT, "Profile of %s" + full + ": length %.3f %s, %d samples, %s %.4g to %.4g, ascent %.4g, descent %.4g", imp.getTitle(), dist[n - 1], unit,
				n, names.get(0), min, max, up, down));
	}

	/* The vertices of a line selection (pixel coordinates of the ROI) */
	private static double[][] vertices(Roi roi) {
		if (roi instanceof Line l) {
			return new double[][] { { l.x1d, l.y1d }, { l.x2d, l.y2d } };
		}
		FloatPolygon p = roi.getFloatPolygon();
		double[][] v = new double[p.npoints][];
		for (int i = 0; i < p.npoints; i++) {
			v[i] = new double[] { p.xpoints[i], p.ypoints[i] };
		}
		return v;
	}

	/* Positions along the path with the step (pixels), the vertices included */
	private static List<double[]> samples(double[][] v, double step) {
		List<double[]> s = new ArrayList<>();
		s.add(v[0]);
		for (int i = 1; i < v.length; i++) {
			double dx = v[i][0] - v[i - 1][0], dy = v[i][1] - v[i - 1][1], len = Math.hypot(dx, dy);
			int k = Math.max(1, (int) Math.ceil(len / step));
			for (int j = 1; j <= k; j++) {
				s.add(new double[] { v[i - 1][0] + dx * j / k, v[i - 1][1] + dy * j / k });
			}
		}
		return s;
	}

	/* Bilinear between the pixel centers; the nearest pixel at no data or for RGB */
	static double interpolate(ImageProcessor ip, double x, double y) {
		int w = ip.getWidth(), h = ip.getHeight();
		int nx = (int) Math.floor(x), ny = (int) Math.floor(y);
		if (nx < 0 || ny < 0 || nx >= w || ny >= h) {
			return Double.NaN;
		}
		double nearest = GeoFullRes.value(ip, nx, ny);
		if (ip.getNChannels() > 1) {
			return nearest;
		}
		double fx = x - 0.5, fy = y - 0.5;
		int i = (int) Math.floor(fx), j = (int) Math.floor(fy);
		if (i < 0 || j < 0 || i + 1 >= w || j + 1 >= h) {
			return nearest;
		}
		double tx = fx - i, ty = fy - j;
		double a = GeoFullRes.value(ip, i, j), b = GeoFullRes.value(ip, i + 1, j), c = GeoFullRes.value(ip, i, j + 1), d = GeoFullRes.value(ip, i + 1, j + 1);
		if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(c) || Double.isNaN(d)) {
			return nearest;
		}
		return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty;
	}

	/* ---------------------------------------------------------------- 2 zonal statistics */

	/**
	 * Statistics of the image (each channel) in the area ROIs (ROI Manager, else
	 * the selection); optionally the cover and the area of each class (a
	 * classified raster) in each zone.
	 */
	public static void zonalStatistics(Shell shell) {
		ImagePlus imp = image(shell, "Zonal Statistics");
		if (imp == null) {
			return;
		}
		List<Roi> zones = new ArrayList<>();
		for (Roi r : rois(imp)) {
			if (r.isArea()) {
				zones.add(r);
			}
		}
		if (zones.isEmpty()) {
			info(shell, "Zonal Statistics",
					"Please add area ROIs to the ROI Manager (e.g., plots, or polygons of a vector file with \"Vector as ROIs of the Image\") or draw an area selection.");
			return;
		}
		boolean classes = imp.getType() != ImagePlus.COLOR_RGB;
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Zonal Statistics", zones.size() + " zones on " + imp.getTitle() + ".", "Compute");
		int cover = d.check("Class cover and class areas (a classified raster, the first channel)", false,
				"The percent and the area of each class in each zone: the share of the pixels (weighted by their area for longitude/latitude) times the area of the zone");
		int zero = d.check("0 is no class (background or no data)", true, null);
		int longTable = d.check("Table of the classes per zone (a row for each zone and class, e.g. for R)", false, null);
		GeoFullRes full = GeoFullRes.of(imp);
		int fullRes = full == null ? -1
				: d.check("Full resolution of the raster (read from the file: " + full.pyramid.width + " x " + full.pyramid.height + ")", true,
						"The image holds a lower resolution (a level of a large raster): the statistics of the pixels of the full resolution, read from the file in strips");
		d.onChange(x -> {
			boolean c = classes && Boolean.parseBoolean(x.live(cover));
			x.enable(cover, classes);
			x.enable(zero, c);
			x.enable(longTable, c);
		});
		if (d.open() != Window.OK) {
			return;
		}
		boolean withCover = classes && d.bool(cover), zeroNone = d.bool(zero), withLong = withCover && d.bool(longTable);
		GeoFullRes fr = fullRes >= 0 && d.bool(fullRes) ? full : null;
		if (fr == null) {
			zonal(shell, imp, zones, withCover, zeroNone, withLong, null);
		} else {
			GdalHandler.run("Zonal Statistics of " + imp.getTitle() + " (full resolution)", shell, () -> {
				try {
					zonal(shell, imp, zones, withCover, zeroNone, withLong, fr);
				} finally {
					fr.close();
				}
			});
		}
	}

	/* The statistics of the zones (fr: at the full resolution of the raster, else of the image) */
	private static void zonal(Shell shell, ImagePlus imp, List<Roi> zones, boolean withCover, boolean zeroNone, boolean withLong, GeoFullRes fr) {
		GeoReference g = GeoReference.of(imp);
		List<ImageProcessor> ips = channels(imp);
		List<String> names = channelNames(imp);
		ResultsTable rt = new ResultsTable();
		List<Map<Integer, double[]>> covers = new ArrayList<>();
		List<Double> zoneAreas = new ArrayList<>();
		Set<Integer> allClasses = new TreeSet<>();
		String areaUnit = null;
		String notClasses = null;
		for (int k = 0; k < zones.size(); k++) {
			Roi roi = zones.get(k);
			rt.incrementCounter();
			rt.addValue("Zone", roi.getName() != null ? roi.getName() : "zone " + (k + 1));
			rt.addValue("Group", roi.getGroup());
			GeoMeasure.Result m = GeoMeasure.measure(roi, g);
			if (areaUnit == null) {
				areaUnit = m.geodesic() || "m".equals(g.unit) ? "m²" : g.unit.isEmpty() ? "pixel²" : g.unit + "²";
			}
			rt.addValue("Area (" + areaUnit + ")", m.area());
			if ("m²".equals(areaUnit)) {
				rt.addValue("Area (ha)", m.area() / 10000);
			}
			zoneAreas.add(m.area());
			for (int c = 0; c < ips.size(); c++) {
				String p = ips.size() > 1 ? names.get(c) + " " : "";
				if (fr != null) {
					/* The full resolution read from the file */
					GeoFullRes.Stats st = fr.zone(fr.band(c), roi, withCover && c == 0 && notClasses == null, zeroNone, g.geographic);
					rt.addValue(p + "Count", st.count());
					rt.addValue(p + "Mean", st.mean());
					rt.addValue(p + "SD", st.sd());
					rt.addValue(p + "Min", st.min());
					rt.addValue(p + "Max", st.max());
					rt.addValue(p + "Median", st.median());
					rt.addValue(p + "Sum", st.sum());
					if (withCover && c == 0 && notClasses == null) {
						if (st.noClasses() != null) {
							notClasses = st.noClasses();
						} else {
							covers.add(st.classes());
							allClasses.addAll(st.classes().keySet());
						}
					}
					continue;
				}
				ImageProcessor ip = ips.get(c);
				ip.setRoi(roi);
				ImageStatistics st = ImageStatistics.getStatistics(ip, Measurements.MEAN | Measurements.STD_DEV | Measurements.MIN_MAX | Measurements.MEDIAN, null);
				rt.addValue(p + "Count", st.pixelCount);
				rt.addValue(p + "Mean", st.mean);
				rt.addValue(p + "SD", st.stdDev);
				rt.addValue(p + "Min", st.min);
				rt.addValue(p + "Max", st.max);
				rt.addValue(p + "Median", st.median);
				rt.addValue(p + "Sum", st.mean * st.pixelCount);
				ip.resetRoi();
				if (withCover && c == 0 && notClasses == null) {
					try {
						Map<Integer, double[]> counts = classCounts(ip, roi, g, zeroNone);
						covers.add(counts);
						allClasses.addAll(counts.keySet());
					} catch (IllegalArgumentException e) {
						notClasses = e.getMessage();
					}
				}
			}
		}
		ResultsTable lt = null;
		if (withCover && notClasses != null) {
			info(shell, "Zonal Statistics", notClasses + " The class cover is left out.");
		} else if (withCover) {
			boolean m2 = "m²".equals(areaUnit);
			String unit = m2 ? "ha" : areaUnit;
			double factor = m2 ? 1e-4 : 1;
			boolean wide = allClasses.size() <= 100;
			if (!wide && !withLong) {
				info(shell, "Zonal Statistics", allClasses.size() + " classes: the columns of the classes are left out (at most 100; use the table of the classes per zone).");
			}
			if (withLong) {
				lt = new ResultsTable();
			}
			for (int k = 0; k < covers.size(); k++) {
				Map<Integer, double[]> cv = covers.get(k);
				double total = 0;
				for (double[] v : cv.values()) {
					total += v[1];
				}
				double zoneArea = zoneAreas.get(k);
				for (int cl : allClasses) {
					double[] v = cv.getOrDefault(cl, new double[2]);
					double share = total == 0 ? 0 : v[1] / total;
					if (wide) {
						rt.setValue("Class " + cl + " (%)", k, 100 * share);
						rt.setValue("Class " + cl + " (" + unit + ")", k, share * zoneArea * factor);
					}
					if (lt != null && v[0] > 0) {
						lt.incrementCounter();
						lt.addValue("Zone", rt.getStringValue("Zone", k));
						lt.addValue("Group", zones.get(k).getGroup());
						lt.addValue("Class", cl);
						lt.addValue("Pixels", v[0]);
						lt.addValue("Cover (%)", 100 * share);
						lt.addValue("Area (" + unit + ")", share * zoneArea * factor);
					}
				}
			}
		}
		String full = fr != null ? " (full resolution)" : "";
		GeoTable.show(rt, "Zonal Statistics of " + imp.getTitle() + full);
		if (lt != null) {
			GeoTable.show(lt, "Class areas of " + imp.getTitle() + full);
		}
		if (fr != null) {
			System.out.println("Zonal statistics of " + imp.getTitle() + ": " + zones.size() + " zones at the " + fr.describe());
		}
	}

	/*
	 * The pixels of each class in the ROI: {pixels, weight} (the weight: the area
	 * of the pixel relative to the equator for longitude/latitude, else 1)
	 */
	static Map<Integer, double[]> classCounts(ImageProcessor ip, Roi roi, GeoReference g, boolean zeroNone) {
		Map<Integer, double[]> counts = new TreeMap<>();
		java.awt.Rectangle r = roi.getBounds();
		ImageProcessor mask = roi.getMask();
		boolean real = ip instanceof ij.process.FloatProcessor || ip instanceof ij.process.DoubleProcessor;
		for (int y = Math.max(0, r.y); y < Math.min(ip.getHeight(), r.y + r.height); y++) {
			double w = 1;
			if (g.geographic) {
				double[] c = g.map(r.x + 0.5, y + 0.5);
				w = Math.max(0, Math.cos(Math.toRadians(c[1])));
			}
			for (int x = Math.max(0, r.x); x < Math.min(ip.getWidth(), r.x + r.width); x++) {
				if (mask == null || mask.get(x - r.x, y - r.y) != 0) {
					int cl;
					if (real) {
						double v = GeoFullRes.value(ip, x, y);
						if (Double.isNaN(v)) {
							continue;
						}
						if (v != Math.rint(v)) {
							throw new IllegalArgumentException("The image has values which are no classes (" + v + ").");
						}
						cl = (int) v;
					} else {
						cl = ip.get(x, y);
					}
					if (zeroNone && cl == 0) {
						continue;
					}
					double[] v = counts.computeIfAbsent(cl, key -> new double[2]);
					v[0]++;
					v[1] += w;
				}
			}
		}
		return counts;
	}

	/* ---------------------------------------------------------------- 3 clip and reproject */

	/** Clips the image to the selection (or its extent) and/or reprojects it into another coordinate system or pixel size (gdalwarp). */
	public static void clipReproject(Shell shell) {
		ImagePlus imp = image(shell, "Clip and Reproject");
		if (imp == null || !GdalActivation.ensureLoaded(shell)) {
			return;
		}
		Roi roi = imp.getRoi();
		boolean area = roi != null && roi.isArea();
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Clip and Reproject", "A new georeferenced image of " + imp.getTitle()
				+ " (gdalwarp). The coordinate system is an EPSG code (e.g., EPSG:25832), a PROJ string or WKT; empty keeps it.", "Create");
		int clip = d.choice("Clip:", new String[] { "No clipping", "To the selection (outside: no data)", "To the extent of the selection" }, area ? 1 : 0, null);
		int crs = d.text("Coordinate system:", "", "Empty: the coordinate system of the image");
		int size = d.text("Pixel size:", "", "Empty: the pixel size of the image (or of the reprojection)");
		int res = d.choice("Resampling:", new String[] { "near", "bilinear", "cubic", "lanczos", "average", "mode" }, 1, "near or mode for classes");
		d.onChange(x -> {
			x.enable(clip, area);
			x.setStatus(area ? null : "No area selection: only the reprojection or resampling.");
		});
		if (d.open() != Window.OK) {
			return;
		}
		int mode = area ? d.index(clip) : 0;
		String srs = d.get(crs);
		double px = d.number(size, Double.NaN);
		if (mode == 0 && srs.isEmpty() && Double.isNaN(px)) {
			info(shell, "Clip and Reproject", "Nothing to do: choose a clipping, a coordinate system or a pixel size.");
			return;
		}
		String wkt = GdalExport.projection(imp);
		if (!srs.isEmpty()) {
			try (SpatialReference s = SpatialReference.fromUserInput(srs)) {
				srs = s.toWkt();
			} catch (RuntimeException e) {
				info(shell, "Clip and Reproject", "Unknown coordinate system: " + d.get(crs));
				return;
			}
			if (wkt == null) {
				info(shell, "Clip and Reproject", "The image has no coordinate system: it cannot be reprojected.");
				return;
			}
		}
		double[] gt = GdalExport.geoTransform(imp);
		GdalExport.Item item = mode > 0 ? GdalExport.item(roi, gt) : null;
		GeoMeasure.Result extent = mode == 2 ? GeoMeasure.measure(roi, GeoReference.of(imp)) : null;
		String suffix = mode > 0 && !srs.isEmpty() ? "_clip_reprojected" : mode > 0 ? "_clip" : srs.isEmpty() ? "_resampled" : "_reprojected";
		warp(shell, "Clip and Reproject", imp, srs, px, d.get(res), mode, item, extent, wkt, suffix);
	}

	/**
	 * Reprojects the image to a coordinate system (WKT) with a pixel size (NaN:
	 * from the reprojection) and a resampling method (near, bilinear, ...) as a new
	 * image.
	 */
	static void reproject(Shell shell, ImagePlus imp, String targetWkt, double px, String method, String suffix) {
		warp(shell, "Reproject", imp, targetWkt, px, method, 0, null, null, GdalExport.projection(imp), suffix);
	}

	/* gdalwarp of the image (mode 1: clipped to the item, 2: to the extent) as a new image */
	private static void warp(Shell shell, String title, ImagePlus imp, String target, double px, String method, int mode, GdalExport.Item item,
			GeoMeasure.Result extent, String wkt, String suffix) {
		GdalHandler.run(title + " " + imp.getTitle(), shell, () -> {
			Path dir = Files.createTempDirectory("geoclip");
			try {
				Path src = dir.resolve("source.tif"), cut = dir.resolve("cutline.geojson"), out = dir.resolve(base(imp) + suffix + ".tif");
				GdalImageJ.exportGeoTiff(imp, src);
				List<String> o = new ArrayList<>(List.of("-overwrite", "-r", method, "-co", "COMPRESS=DEFLATE", "-co", "BIGTIFF=IF_SAFER", "-dstnodata",
						imp.getBitDepth() >= 32 ? "nan" : "0"));
				if (!target.isEmpty()) {
					o.addAll(List.of("-t_srs", target));
				}
				if (!Double.isNaN(px)) {
					o.addAll(List.of("-tr", Double.toString(px), Double.toString(px)));
				}
				if (mode == 1 && item != null) {
					writeVectors(cut, wkt, List.of(item.wkt()), null);
					o.addAll(List.of("-cutline", cut.toString(), "-crop_to_cutline"));
				} else if (mode == 2 && extent != null) {
					double[] e = extent.extentMap();
					o.addAll(List.of("-te", Double.toString(e[0]), Double.toString(e[1]), Double.toString(e[2]), Double.toString(e[3])));
					if (!target.isEmpty() && wkt != null) {
						o.addAll(List.of("-te_srs", wkt));
					}
				}
				Gdal.warp(src.toString(), out.toString(), o.toArray(String[]::new));
				show(composite(GdalImageJ.open(out), imp));
				if (!target.isEmpty()) {
					warnDatum(shell, title, src, target);
				}
			} finally {
				delete(dir);
			}
		});
	}

	/* ---------------------------------------------------------------- 4 terrain */

	private static final String[] TERRAIN = { "Hillshade", "Hillshade (multidirectional)", "Slope (degrees)", "Slope (percent)", "Aspect (degrees from north)",
			"Terrain ruggedness (TRI)", "Topographic position (TPI)", "Roughness", "Contour lines (as ROIs)" };

	/** Terrain of an elevation model (the current channel): gdaldem products or contour lines as ROIs. */
	public static void terrain(Shell shell) {
		ImagePlus imp = image(shell, "Terrain");
		if (imp == null) {
			return;
		}
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			info(shell, "Terrain", "Please use an elevation model (a single band raster), not an RGB image.");
			return;
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Terrain", "Products of the elevation model " + imp.getTitle()
				+ " (the current channel). The heights are expected in the units of the map (in m for longitude/latitude).", "Create");
		int product = d.choice("Product:", TERRAIN, 0, null);
		int z = d.text("Z factor:", "1", "Vertical exaggeration (hillshade) or the factor of the height units");
		int interval = d.text("Contour interval:", "10", null);
		int base = d.text("Contour base:", "0", "A level of the contour lines (the others are multiples of the interval from it)");
		d.onChange(x -> {
			boolean contours = TERRAIN[TERRAIN.length - 1].equals(x.live(product));
			x.enable(interval, contours);
			x.enable(base, contours);
			x.enable(z, !contours);
		});
		if (d.open() != Window.OK) {
			return;
		}
		ImageProcessor ip = imp.getProcessor();
		if (d.index(product) == TERRAIN.length - 1) {
			contours(shell, imp, ip, d.number(interval, 10), d.number(base, 0));
			return;
		}
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		int p = d.index(product);
		String processing = switch (p) {
		case 0, 1 -> "hillshade";
		case 2, 3 -> "slope";
		case 4 -> "aspect";
		case 5 -> "TRI";
		case 6 -> "TPI";
		default -> "roughness";
		};
		List<String> o = new ArrayList<>(List.of("-compute_edges", "-co", "COMPRESS=DEFLATE"));
		if (p == 1) {
			o.add("-multidirectional");
		}
		if (p == 3) {
			o.add("-p");
		}
		if (p <= 1) {
			o.addAll(List.of("-z", Double.toString(d.number(z, 1))));
		}
		/*
		 * Longitude/latitude: the degrees of longitude are shorter (e.g., 70 km at 51°
		 * instead of 111 km), aspect has no scale and -s 111120 would distort the
		 * slopes. The columns of the temporary elevation model are shrunk to the
		 * length of a degree of latitude and -s is the length of this degree (in m)
		 */
		boolean geographic = GeoReference.of(imp).geographic && p <= 4;
		String name = base(imp) + "_" + TERRAIN[p].replaceAll(" \\(.*", "").toLowerCase(Locale.ROOT).replace(' ', '_');
		double[] lonLat = GdalExport.geoTransform(imp);
		if (geographic && p == 4 && lonLat != null && lonLat[2] == 0 && lonLat[4] == 0) {
			/* gdaldem aspect weights both directions equally (square pixels): computed with the lengths of the pixels */
			ImageProcessor dem = ip.convertToFloat().duplicate();
			Object nd = imp.getProperty(GdalImageJ.NODATA);
			if (nd != null) {
				try {
					float v = Float.parseFloat(nd.toString());
					float[] px = (float[]) dem.getPixels();
					for (int k = 0; k < px.length; k++) {
						if (px[k] == v) {
							px[k] = Float.NaN;
						}
					}
				} catch (NumberFormatException e) {
					/* No number: all values are used */
				}
			}
			ImagePlus result = single(imp, aspect(dem, lonLat));
			result.setTitle(name + ".tif");
			result.setProperty(GdalImageJ.NODATA, null);
			show(result);
			return;
		}
		ImagePlus one = single(imp, ip);
		GdalHandler.run(TERRAIN[p] + " of " + imp.getTitle(), shell, () -> {
			Path dir = Files.createTempDirectory("geoterrain");
			try {
				Path src = dir.resolve("dem.tif"), out = dir.resolve(name + ".tif");
				GdalImageJ.exportGeoTiff(one, src);
				double[] gt = null;
				List<String> options = new ArrayList<>(o);
				if (geographic) {
					try (GdalDataset ds = Gdal.openForUpdate(src.toString())) {
						gt = ds.geoTransform();
						double[] ratio = degreeLengths(gt[3] + gt[4] * one.getWidth() / 2.0 + gt[5] * one.getHeight() / 2.0);
						double k = ratio[0] / ratio[1];
						ds.setGeoTransform(new double[] { gt[0] * k, gt[1] * k, gt[2] * k, gt[3], gt[4], gt[5] });
						options.addAll(List.of("-s", Double.toString(ratio[1])));
					}
				}
				Gdal.dem(src.toString(), out.toString(), processing, options.toArray(String[]::new));
				if (gt != null) {
					try (GdalDataset ds = Gdal.openForUpdate(out.toString())) {
						ds.setGeoTransform(gt);
					}
				}
				show(GdalImageJ.open(out));
			} finally {
				delete(dir);
			}
		});
	}

	/*
	 * Aspect (degrees clockwise from north, the direction downhill; NaN if flat) of
	 * a north-up longitude/latitude elevation model: the method of Horn (as
	 * gdaldem) with the length of the pixels in each row, the edges repeated
	 */
	static ImageProcessor aspect(ImageProcessor dem, double[] gt) {
		int w = dem.getWidth(), h = dem.getHeight();
		float[] z = (float[]) dem.getPixels(), out = new float[w * h];
		double east = Math.signum(gt[1]), north = gt[5] < 0 ? 1 : -1;
		for (int y = 0; y < h; y++) {
			double[] len = degreeLengths(gt[3] + (y + 0.5) * gt[5]);
			double dx = len[0] * Math.abs(gt[1]), dy = len[1] * Math.abs(gt[5]);
			int up = Math.max(0, y - 1), down = Math.min(h - 1, y + 1);
			for (int x = 0; x < w; x++) {
				int l = Math.max(0, x - 1), r = Math.min(w - 1, x + 1);
				double a = z[up * w + l], b = z[up * w + x], c = z[up * w + r], d = z[y * w + l], f = z[y * w + r], g = z[down * w + l], i = z[down * w + x],
						j = z[down * w + r];
				double dzE = east * ((c + 2 * f + j) - (a + 2 * d + g)) / (8 * dx), dzN = north * ((a + 2 * b + c) - (g + 2 * i + j)) / (8 * dy);
				double v = dzE == 0 && dzN == 0 ? Double.NaN : Math.toDegrees(Math.atan2(-dzE, -dzN));
				out[y * w + x] = (float) (v < 0 ? v + 360 : v);
			}
		}
		return new ij.process.FloatProcessor(w, h, out);
	}

	/* The lengths (m) of a degree of longitude and of latitude at a latitude (WGS84 ellipsoid) */
	static double[] degreeLengths(double latitude) {
		double a = 6378137.0, f = 1 / 298.257223563, e2 = f * (2 - f);
		double phi = Math.toRadians(Math.max(-89.9, Math.min(89.9, latitude))), s = Math.sin(phi), w = 1 - e2 * s * s;
		double n = a / Math.sqrt(w), m = a * (1 - e2) / (w * Math.sqrt(w));
		return new double[] { Math.PI / 180 * n * Math.cos(phi), Math.PI / 180 * m };
	}

	private static void contours(Shell shell, ImagePlus imp, ImageProcessor ip, double interval, double base) {
		if (!(interval > 0)) {
			info(shell, "Terrain", "Please enter an interval greater than 0.");
			return;
		}
		float[] z = (float[]) ip.convertToFloat().getPixels();
		double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
		for (float v : z) {
			if (!Float.isNaN(v)) {
				min = Math.min(min, v);
				max = Math.max(max, v);
			}
		}
		double first = base + Math.ceil((min - base) / interval) * interval;
		int levels = (int) Math.floor((max - first) / interval) + 1;
		if (levels <= 0) {
			info(shell, "Terrain", "No contour line in the range of the values (" + min + " to " + max + ").");
			return;
		}
		if (levels > 1000) {
			info(shell, "Terrain", levels + " levels: please choose a larger interval (at most 1000 levels).");
			return;
		}
		int w = ip.getWidth(), h = ip.getHeight();
		GdalHandler.run("Contour lines of " + imp.getTitle(), shell, () -> {
			List<Roi> rois = new ArrayList<>();
			for (int k = 0; k < levels; k++) {
				double level = first + k * interval;
				for (float[][] l : GeoContours.lines(z, w, h, level)) {
					if (l[0].length < 2) {
						continue;
					}
					PolygonRoi r = new PolygonRoi(l[0], l[1], l[0].length, Roi.POLYLINE);
					r.setName(number(level));
					rois.add(r);
				}
			}
			Display.getDefault().syncExec(() -> {
				addRois(imp, rois, "Contours", Color.ORANGE);
				System.out.println("Contour lines of " + imp.getTitle() + ": " + rois.size() + " lines of " + levels + " levels (interval " + number(interval)
						+ "), ROI group \"Contours\" (export: Export ROIs as Vector Layers)");
			});
		});
	}

	/* ---------------------------------------------------------------- 5 raster to vector */

	private static final String[] PIXELS = { "Thresholded pixels (Image > Adjust > Threshold)", "Pixels not 0 (a mask)", "Each value (classes)",
			"Color threshold (RGB, Image > Adjust > Color Threshold)" };

	/**
	 * Polygons of the pixels (thresholded, a mask or each value of a classified
	 * image) as ROIs (with holes), optionally exported as vector layers.
	 *
	 * @return true if the polygons shall be exported
	 */
	public static boolean polygonize(Shell shell) {
		ImagePlus imp = image(shell, "Raster to Vector");
		if (imp == null) {
			return false;
		}
		ImageProcessor ip = imp.getProcessor();
		boolean thresholded = ip.getMinThreshold() != ImageProcessor.NO_THRESHOLD;
		/* The mask of the color threshold (an RGB image; kept as property "Mask" of the image, also after the dialog is closed) */
		ByteProcessor colorMask = imp.getBitDepth() == 24 && imp.getProperty("Mask") instanceof ByteProcessor cm && cm.getWidth() == ip.getWidth() && cm.getHeight() == ip.getHeight()
				? cm
				: null;
		boolean colorOpen = colorMask != null && WindowManager.getWindow("Threshold Color") != null;
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Raster to Vector",
				"Polygons of the pixels of " + imp.getTitle() + " (the current channel) as a vector layer (ROIs of a group, the value of a class as field \"class\").", "Create");
		int pixels = d.choice("Pixels:", PIXELS, colorOpen ? 3 : thresholded ? 0 : 1, "The color threshold: the pixels selected by the dialog Color Threshold (also in the mode Original)");
		if (colorOpen) {
			d.fix(pixels);
		}
		int zero = d.check("Exclude 0 (background or no data)", true, "For each value (classes): no polygons of the value 0");
		int separate = d.check("Separate polygons (each connected area with its holes)", true, null);
		int minSize = d.text("Minimal size (pixels):", "1", "Smaller polygons are left out (separate polygons only)");
		/* A vector layer (a ROI group with a free name, the fields declared), like a digitized layer */
		RoiManager current = RoiManager.getInstance2();
		Set<String> groupNames = new HashSet<>();
		if (current != null) {
			for (Roi r : current.getRoisAsArray()) {
				if (r.getGroup() > 0 && Roi.getGroupName(r.getGroup()) != null) {
					groupNames.add(Roi.getGroupName(r.getGroup()));
				}
			}
		}
		String layerBase = base(imp) + "_polygons";
		String freeName = layerBase;
		for (int k = 2; groupNames.contains(freeName); k++) {
			freeName = layerBase + "_" + k;
		}
		int layerName = d.text("Name of the vector layer:", freeName, "The ROI group and the layer name in a GeoPackage (a free name; continue it with \"Vector Layer\")");
		d.fix(layerName);
		int measureGeom = d.check("Measure the polygons (area and perimeter)", true,
				"Fields area_m2 and perimeter_m (geodesic for longitude/latitude, else area and perimeter in the units of the coordinate system)");
		int table = d.check("Show the attributes in the table", true, "A sheet of the ROIs of the image (edits are written to the ROIs)");
		int export = d.check("Export the polygons as vector layers afterwards", false, null);
		d.onChange(x -> {
			x.enable(minSize, Boolean.parseBoolean(x.live(separate)));
			x.enable(zero, PIXELS[2].equals(x.live(pixels)));
			x.setStatus(PIXELS[0].equals(x.live(pixels)) && !thresholded ? "The image is not thresholded."
					: PIXELS[3].equals(x.live(pixels)) && colorMask == null ? "The image has no color threshold (an RGB image with Image > Adjust > Color Threshold)." : null);
		});
		if (d.open() != Window.OK) {
			return false;
		}
		int mode = d.index(pixels);
		if (mode == 0 && !thresholded) {
			info(shell, "Raster to Vector", "Please threshold the image first (Image > Adjust > Threshold).");
			return false;
		}
		if (mode == 3 && colorMask == null) {
			info(shell, "Raster to Vector", "Please threshold the RGB image with Image > Adjust > Color Threshold first.");
			return false;
		}
		/* The masks: a label and the pixels */
		int w = ip.getWidth(), h = ip.getHeight(), n = w * h;
		Map<String, ByteProcessor> masks = new LinkedHashMap<>();
		if (mode == 2) {
			boolean noZero = d.bool(zero);
			TreeSet<Float> values = new TreeSet<>();
			for (int i = 0; i < n && values.size() <= 256; i++) {
				float v = ip.getf(i);
				if (!Float.isNaN(v) && !(noZero && v == 0)) {
					values.add(v);
				}
			}
			if (values.size() > 256) {
				info(shell, "Raster to Vector", "More than 256 values: please threshold or classify the image first.");
				return false;
			}
			for (float v : values) {
				byte[] m = new byte[n];
				for (int i = 0; i < n; i++) {
					if (ip.getf(i) == v) {
						m[i] = (byte) 255;
					}
				}
				masks.put(number(v), new ByteProcessor(w, h, m));
			}
		} else if (mode == 3) {
			/* A copy: the dialog changes its mask */
			masks.put(null, (ByteProcessor) colorMask.duplicate());
		} else {
			double lo = ip.getMinThreshold(), hi = ip.getMaxThreshold();
			byte[] m = new byte[n];
			for (int i = 0; i < n; i++) {
				float v = ip.getf(i);
				if (mode == 0 ? v >= lo && v <= hi : v != 0 && !Float.isNaN(v)) {
					m[i] = (byte) 255;
				}
			}
			masks.put(null, new ByteProcessor(w, h, m));
		}
		boolean split = d.bool(separate);
		double min = Math.max(0, d.number(minSize, 1));
		List<Roi> rois = new ArrayList<>();
		int[] small = { 0 };
		for (Map.Entry<String, ByteProcessor> e : masks.entrySet()) {
			ByteProcessor m = e.getValue();
			m.setThreshold(255, 255, ImageProcessor.NO_LUT_UPDATE);
			Roi r = new ThresholdToSelection().convert(m);
			if (r == null) {
				continue;
			}
			List<Roi> parts = split ? parts(r, min, small) : List.of(r);
			int k = 0;
			for (Roi p : parts) {
				/* The class value as a field */
				if (e.getKey() != null) {
					p.setProperty("class", e.getKey());
				}
				rois.add(p);
			}
		}
		if (rois.isEmpty()) {
			info(shell, "Raster to Vector", "No pixels: no polygons.");
			return false;
		}
		if (rois.size() > 20000) {
			if (!MessageDialog.openQuestion(shell, "Raster to Vector", rois.size() + " polygons: add them to the ROI Manager anyway (slow)?")) {
				return false;
			}
		}
		String layer = d.get(layerName).trim();
		if (!layer.matches("[A-Za-z0-9_][A-Za-z0-9_ .-]*")) {
			info(shell, "Raster to Vector", "The name of the layer \"" + layer + "\" is not valid: letters, digits, _ . - and spaces");
			return false;
		}
		if (groupNames.contains(layer)) {
			info(shell, "Raster to Vector", "A layer " + layer + " exists in the ROI Manager: choose another name");
			return false;
		}
		Map<String, String> types = new LinkedHashMap<>();
		if (mode == 2) {
			types.put("class", "real");
		}
		boolean measured = d.bool(measureGeom);
		if (measured) {
			GeoAttributes.measureGeometry(rois, imp);
			for (Roi r : rois) {
				for (String k : GeoAttributes.measurements(r)) {
					types.putIfAbsent(k, "real");
				}
			}
		}
		int k = 0;
		for (Roi r : rois) {
			r.setName(layer + " " + (++k));
			GeoVectorLayer.declare(r, layer, types);
			GeoAttributes.id(r);
		}
		addRois(imp, rois, layer, Color.CYAN);
		if (d.bool(table)) {
			GeoAttributes.showAll(imp);
		}
		System.out.println("Raster to vector " + imp.getTitle() + ": " + rois.size() + " polygons" + (small[0] > 0 ? " (" + small[0] + " smaller than " + number(min) + " pixels left out)" : "")
				+ ", vector layer \"" + layer + "\"" + (measured ? " (measured)" : ""));
		return d.bool(export);
	}

	/* The connected areas of a selection with their holes (rings inside an odd number of rings) */
	static List<Roi> parts(Roi r, double minPixels, int[] small) {
		Roi[] rings = r instanceof ShapeRoi s ? s.getRois() : new Roi[] { r };
		int n = rings.length;
		List<Roi> out = new ArrayList<>();
		if (n == 1) {
			if (Math.abs(GdalExport.signedArea(rings[0].getFloatPolygon())) >= minPixels) {
				out.add(rings[0]);
			} else {
				small[0]++;
			}
			return out;
		}
		FloatPolygon[] fp = new FloatPolygon[n];
		Rectangle2D[] b = new Rectangle2D[n];
		double[] a = new double[n];
		double[][] inside = new double[n][];
		for (int i = 0; i < n; i++) {
			fp[i] = rings[i].getFloatPolygon();
			b[i] = fp[i].getFloatBounds();
			a[i] = Math.abs(GdalExport.signedArea(fp[i]));
			inside[i] = GdalExport.insidePoint(fp[i]);
		}
		int[] depth = new int[n], parent = new int[n];
		for (int i = 0; i < n; i++) {
			parent[i] = -1;
			double best = Double.MAX_VALUE;
			for (int j = 0; j < n; j++) {
				if (i != j && a[j] > a[i] && b[j].contains(inside[i][0], inside[i][1]) && GdalExport.contains(fp[j], inside[i][0], inside[i][1])) {
					depth[i]++;
					if (a[j] < best) {
						best = a[j];
						parent[i] = j;
					}
				}
			}
		}
		for (int i = 0; i < n; i++) {
			if (depth[i] % 2 != 0) {
				continue;
			}
			double area = a[i];
			ShapeRoi shape = null;
			for (int j = 0; j < n; j++) {
				if (parent[j] == i && depth[j] % 2 == 1) {
					area -= a[j];
					shape = (shape == null ? new ShapeRoi(rings[i]) : shape).not(new ShapeRoi(rings[j]));
				}
			}
			if (area < minPixels) {
				small[0]++;
				continue;
			}
			out.add(shape != null ? shape : rings[i]);
		}
		return out;
	}

	/* ---------------------------------------------------------------- 6 measure */

	/** Area, perimeter or length and the center of the ROIs (ROI Manager, else the selection) in map units and on the ellipsoid. */
	public static void measure(Shell shell) {
		ImagePlus imp = image(shell, "Measure");
		if (imp == null) {
			return;
		}
		List<Roi> rois = rois(imp);
		if (rois.isEmpty()) {
			info(shell, "Measure", "Please draw a selection or add ROIs to the ROI Manager.");
			return;
		}
		GeoReference g = GeoReference.of(imp);
		ResultsTable rt = new ResultsTable();
		boolean meters = "m".equals(g.unit) || g.hasLonLat();
		String u = meters ? "m" : g.unit.isEmpty() ? "pixel" : g.unit;
		for (int k = 0; k < rois.size(); k++) {
			Roi roi = rois.get(k);
			GeoMeasure.Result m = GeoMeasure.measure(roi, g);
			rt.incrementCounter();
			rt.addValue("Name", roi.getName() != null ? roi.getName() : "ROI " + (k + 1));
			rt.addValue("Group", roi.getGroup());
			rt.addValue("Type", roi.getTypeAsString());
			if (roi.isArea()) {
				rt.addValue("Area (" + u + "²)", m.area());
				if (meters) {
					rt.addValue("Area (ha)", m.area() / 10000);
				}
				if (m.geodesic() && !Double.isNaN(m.projectedArea())) {
					/* The area in the projection of the image (its distortion) */
					rt.addValue("Area in the projection (" + (g.unit.isEmpty() ? "pixel" : g.unit) + "²)", m.projectedArea());
				}
				rt.addValue("Perimeter (" + u + ")", m.length());
			} else if (roi.isLine()) {
				rt.addValue("Length (" + u + ")", m.length());
				if (m.geodesic() && !Double.isNaN(m.projectedLength())) {
					/* The length in the projection of the image (its distortion) */
					rt.addValue("Length in the projection (" + (g.unit.isEmpty() ? "pixel" : g.unit) + ")", m.projectedLength());
				}
			}
			double[] c = centre(roi);
			double[] cm = g.map(c[0], c[1]);
			rt.addValue("Center X", cm[0]);
			rt.addValue("Center Y", cm[1]);
			double[] ll = g.hasLonLat() ? g.lonLat(cm[0], cm[1]) : null;
			if (ll != null) {
				rt.addValue("Center Lon", ll[0]);
				rt.addValue("Center Lat", ll[1]);
			}
			rt.addValue("Method", m.method());
		}
		rt.setPrecision(ll(g) ? 7 : 3);
		/* Longitude and latitude to about 1 cm, also with a projected image */
		for (String col : new String[] { "Center Lon", "Center Lat" }) {
			int ci = rt.getColumnIndex(col);
			if (ci >= 0) {
				rt.setDecimalPlaces(ci, 7);
			}
		}
		GeoTable.show(rt, "Geo Measurements of " + imp.getTitle());
	}

	/* ---------------------------------------------------------------- 7 vector to raster */

	private static final String[] VALUES = { "1 (a mask)", "Number of the ROI", "Group of the ROI", "Attribute of the vector file" };

	/** Burns ROIs or a vector file into a raster on the grid of the image (gdal_rasterize). */
	public static void rasterize(Shell shell) {
		ImagePlus imp = image(shell, "Vector to Raster");
		if (imp == null || !GdalActivation.ensureLoaded(shell)) {
			return;
		}
		List<Roi> rois = rois(imp);
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Vector to Raster", "A raster with the grid of " + imp.getTitle() + " (extent, pixel size, coordinate system).",
				"Create");
		int source = d.choice("Vectors:", new String[] { "ROIs (ROI Manager or selection)", "Vector file" }, rois.isEmpty() ? 1 : 0, null);
		int file = d.file("Vector file:", "A vector file of GDAL (reprojected to the image)");
		int value = d.choice("Value:", VALUES, 0, null);
		int field = d.text("Attribute:", "", "The numeric attribute of the vector file");
		int touched = d.check("All pixels touched by the geometries (else the pixel centers)", false, null);
		d.onChange(x -> {
			boolean f = x.live(source).startsWith("Vector file");
			x.enable(file, f);
			x.enable(field, VALUES[3].equals(x.live(value)));
			String v = x.live(value);
			x.setStatus(f && (VALUES[1].equals(v) || VALUES[2].equals(v)) ? "For a vector file: a mask or an attribute."
					: !f && VALUES[3].equals(v) ? "For ROIs: a mask, the number or the group." : !f && rois.isEmpty() ? "No ROIs." : null);
		});
		if (d.open() != Window.OK) {
			return;
		}
		boolean fromFile = d.index(source) == 1;
		int v = d.index(value);
		if (fromFile && (v == 1 || v == 2) || !fromFile && v == 3 || !fromFile && rois.isEmpty() || fromFile && !Files.isRegularFile(Path.of(d.get(file)))
				|| v == 3 && d.get(field).isEmpty()) {
			info(shell, "Vector to Raster", "Please check the options: " + (fromFile ? "a vector file with a mask or an attribute" : "ROIs with a mask, the number or the group") + ".");
			return;
		}
		double[] gt = GdalExport.geoTransform(imp);
		String wkt = GdalExport.projection(imp);
		List<String> geoms = new ArrayList<>();
		List<Double> burn = new ArrayList<>();
		if (!fromFile) {
			for (int k = 0; k < rois.size(); k++) {
				GdalExport.Item item = GdalExport.item(rois.get(k), gt);
				if (item != null) {
					geoms.add(item.wkt());
					burn.add(v == 0 ? 1.0 : v == 1 ? k + 1 : (double) rois.get(k).getGroup());
				}
			}
		}
		String vectorFile = d.get(file), attribute = d.get(field);
		boolean all = d.bool(touched);
		int w = imp.getWidth(), h = imp.getHeight();
		GdalHandler.run("Vector to Raster " + imp.getTitle(), shell, () -> {
			Path dir = Files.createTempDirectory("georasterize");
			try {
				Path vec = dir.resolve(fromFile ? "vectors.gpkg" : "rois.geojson"), out = dir.resolve(base(imp) + "_rasterized.tif");
				if (fromFile) {
					List<String> o = new ArrayList<>(List.of("-f", "GPKG"));
					if (wkt != null) {
						o.addAll(List.of("-t_srs", wkt));
					}
					Gdal.vectorTranslate(vectorFile, vec.toString(), o.toArray(String[]::new));
				} else {
					writeVectors(vec, wkt, geoms, burn);
				}
				try (GdalDataset t = Gdal.create(out.toString(), "GTiff", w, h, 1, com.eco.bio7.gdal.GdalDataType.FLOAT32, "COMPRESS=DEFLATE")) {
					t.setGeoTransform(gt);
					if (wkt != null) {
						t.setProjection(wkt);
					}
				}
				try (GdalDataset vectors = Gdal.open(vec.toString()); GdalDataset target = Gdal.openForUpdate(out.toString())) {
					List<String> o = new ArrayList<>();
					for (VectorLayer l : vectors.layers()) {
						if (GeoLayerStyle.isStylesTable(l.name())) {
							continue;
						}
						o.addAll(List.of("-l", l.name()));
					}
					if (fromFile && v == 3) {
						o.addAll(List.of("-a", attribute));
					} else if (fromFile) {
						o.addAll(List.of("-burn", "1"));
					} else {
						o.addAll(List.of("-a", "value"));
					}
					if (all) {
						o.add("-at");
					}
					Gdal.rasterize(vectors, target, o.toArray(String[]::new));
				}
				show(GdalImageJ.open(out));
			} finally {
				delete(dir);
			}
		});
	}

	/* ---------------------------------------------------------------- helpers */

	/* The current image, georeferenced (or calibrated in map units) */
	static ImagePlus image(Shell shell, String title) {
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null) {
			info(shell, title, "Please open a georeferenced image (e.g., a raster with GDAL).");
			return null;
		}
		if (GeoReference.of(imp) == null) {
			info(shell, title, imp.getTitle() + " is not georeferenced (open the raster with GDAL or calibrate the image in map units).");
			return null;
		}
		return imp;
	}

	/*
	 * The centre of a ROI in pixel coordinates: of composite areas the centroid of
	 * the area (each ring weighted with its area, holes subtracted; the contour
	 * centroid of ImageJ joins the rings to one polygon), else the contour centroid.
	 */
	static double[] centre(Roi roi) {
		if (roi instanceof ShapeRoi shape && roi.isArea()) {
			List<FloatPolygon> rings = new ArrayList<>();
			for (Roi part : shape.getRois()) {
				FloatPolygon p = part.getFloatPolygon();
				if (p.npoints >= 3) {
					rings.add(p);
				}
			}
			double sa = 0, sx = 0, sy = 0;
			for (int i = 0; i < rings.size(); i++) {
				FloatPolygon p = rings.get(i);
				double a = 0, cx = 0, cy = 0;
				for (int k = 0; k < p.npoints; k++) {
					int l = (k + 1) % p.npoints;
					double cr = (double) p.xpoints[k] * p.ypoints[l] - (double) p.xpoints[l] * p.ypoints[k];
					a += cr;
					cx += (p.xpoints[k] + p.xpoints[l]) * cr;
					cy += (p.ypoints[k] + p.ypoints[l]) * cr;
				}
				if (a == 0) {
					continue;
				}
				cx /= 3 * a;
				cy /= 3 * a;
				double ai = Math.abs(a) / 2;
				/* A ring inside an odd number of larger rings is a hole */
				double[] in = GdalExport.insidePoint(p);
				int depth = 0;
				for (int j = 0; j < rings.size(); j++) {
					if (j != i && Math.abs(GdalExport.signedArea(rings.get(j))) > ai && GdalExport.contains(rings.get(j), in[0], in[1])) {
						depth++;
					}
				}
				double w = depth % 2 == 0 ? ai : -ai;
				sa += w;
				sx += w * cx;
				sy += w * cy;
			}
			if (sa > 0) {
				return new double[] { sx / sa, sy / sa };
			}
		}
		double[] c = roi.getContourCentroid();
		if (!Double.isNaN(c[0]) && !Double.isNaN(c[1]) && roi.isArea()) {
			return c;
		}
		/* Lines: the centre of the segments weighted with their length; points: the mean */
		FloatPolygon p = roi.getFloatPolygon();
		if (p.npoints == 0) {
			return c;
		}
		double len = 0, sx = 0, sy = 0;
		if (roi.isLine()) {
			for (int k = 0; k + 1 < p.npoints; k++) {
				double d = Math.hypot(p.xpoints[k + 1] - p.xpoints[k], p.ypoints[k + 1] - p.ypoints[k]);
				len += d;
				sx += d * (p.xpoints[k] + p.xpoints[k + 1]) / 2;
				sy += d * (p.ypoints[k] + p.ypoints[k + 1]) / 2;
			}
		}
		if (len > 0) {
			return new double[] { sx / len, sy / len };
		}
		sx = 0;
		sy = 0;
		for (int k = 0; k < p.npoints; k++) {
			sx += p.xpoints[k];
			sy += p.ypoints[k];
		}
		return new double[] { sx / p.npoints, sy / p.npoints };
	}

	/* The selected ROIs of the ROI Manager, else all of it, else the selection */
	static List<Roi> rois(ImagePlus imp) {
		List<Roi> l = new ArrayList<>();
		RoiManager rm = RoiManager.getInstance2();
		if (rm != null && rm.getCount() > 0) {
			Roi[] sel = rm.getSelectedRoisAsArray();
			for (Roi r : sel.length > 0 && sel.length < rm.getCount() ? sel : rm.getRoisAsArray()) {
				l.add(r);
			}
		} else if (imp.getRoi() != null) {
			l.add(imp.getRoi());
		}
		/* ROIs of another grid (e.g., of "Vector as ROIs" on another raster) converted to this image */
		return RoiGrid.onImage(l, imp);
	}

	/* The processors of the channels (current slice and frame), else the current processor */
	static List<ImageProcessor> channels(ImagePlus imp) {
		List<ImageProcessor> l = new ArrayList<>();
		int nc = imp.getNChannels();
		if (nc > 1) {
			for (int c = 1; c <= nc; c++) {
				l.add(imp.getStack().getProcessor(imp.getStackIndex(c, imp.getZ(), imp.getT())));
			}
		} else {
			l.add(imp.getProcessor());
		}
		return l;
	}

	static List<String> channelNames(ImagePlus imp) {
		List<String> l = new ArrayList<>();
		int nc = imp.getNChannels();
		Set<String> used = new HashSet<>();
		for (int c = 1; c <= nc; c++) {
			String label = nc > 1 ? imp.getStack().getSliceLabel(imp.getStackIndex(c, imp.getZ(), imp.getT())) : null;
			String name = label != null && !label.isBlank() ? label.split("\n")[0].trim() : nc > 1 ? "C" + c : "Value";
			if (!used.add(name)) {
				name = name + " " + c;
			}
			l.add(name);
		}
		return l;
	}

	/* The current processor as image with the georeferencing */
	static ImagePlus single(ImagePlus imp, ImageProcessor ip) {
		ImagePlus one = new ImagePlus(imp.getTitle(), ip.duplicate());
		Calibration cal = imp.getCalibration().copy();
		one.setCalibration(cal);
		for (String key : new String[] { GdalImageJ.GEOTRANSFORM, GdalImageJ.PROJECTION, GdalImageJ.NODATA }) {
			if (imp.getProperty(key) != null) {
				one.setProperty(key, imp.getProperty(key));
			}
		}
		return one;
	}

	/* A result with the channels of the source as composite image */
	private static ImagePlus composite(ImagePlus result, ImagePlus source) {
		int nc = source.getNChannels();
		if (nc > 1 && result.getStackSize() == nc && source.isComposite()) {
			ImageProcessor ip = result.getProcessor();
			result.setDimensions(nc, 1, 1);
			CompositeImage ci = new CompositeImage(result, ((CompositeImage) source).getMode());
			for (int c = 1; c <= nc; c++) {
				ci.getStack().setSliceLabel(source.getStack().getSliceLabel(source.getStackIndex(c, 1, 1)), c);
			}
			for (String key : new String[] { GdalImageJ.GEOTRANSFORM, GdalImageJ.PROJECTION, GdalImageJ.NODATA }) {
				if (result.getProperty(key) != null) {
					ci.setProperty(key, result.getProperty(key));
				}
			}
			ci.setCalibration(result.getCalibration());
			ci.resetDisplayRanges();
			ip.resetMinAndMax();
			return ci;
		}
		return result;
	}

	static void show(ImagePlus imp) {
		Display.getDefault().syncExec(imp::show);
		GeoView.showFor(imp);
	}

	/* Geometries (WKT in map coordinates) as GeoJSON with the attribute "value" */
	static void writeVectors(Path file, String wkt, List<String> geoms, List<Double> values) {
		SpatialReference srs = wkt != null ? SpatialReference.fromWkt(wkt) : null;
		try (GdalDataset ds = Gdal.createVector(file.toString(), "GeoJSON")) {
			VectorLayer l = ds.createLayer("geometries", srs, GeometryType.UNKNOWN);
			l.createField("value", FieldType.REAL);
			for (int i = 0; i < geoms.size(); i++) {
				l.addFeature(Map.of("value", values == null ? 1.0 : values.get(i)), geoms.get(i));
			}
			l.sync();
		} finally {
			if (srs != null) {
				srs.close();
			}
		}
	}

	/* The ROIs in the ROI Manager (a group with the name), shown on the image */
	static void addRois(ImagePlus imp, List<Roi> rois, String groupName, Color color) {
		RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
		Set<Integer> used = new HashSet<>();
		for (Roi r : rm.getRoisAsArray()) {
			used.add(r.getGroup());
		}
		int group = GdalImageJ.layerGroup(groupName, used);
		for (Roi r : rois) {
			if (group > 0) {
				r.setGroup(group);
			}
			r.setStrokeColor(color);
			RoiGrid.tag(r, imp);
			rm.addRoi(r);
		}
		rm.runCommand(imp, "Show All");
	}

	static String base(ImagePlus imp) {
		return imp.getTitle().replaceAll("\\.[A-Za-z0-9]+$", "").replaceAll("[^A-Za-z0-9_-]+", "_");
	}

	private static boolean ll(GeoReference g) {
		return g.geographic;
	}

	static String number(double v) {
		if (v == Math.rint(v) && Math.abs(v) < 1e12) {
			return String.valueOf((long) v);
		}
		if (Double.isNaN(v) || Double.isInfinite(v)) {
			return String.valueOf(v);
		}
		/* Six significant digits without trailing zeros (0.9, not 0.900000) */
		return new java.math.BigDecimal(String.format(Locale.ROOT, "%.6g", v)).stripTrailingZeros().toPlainString();
	}

	static void delete(Path dir) {
		try (var s = Files.list(dir)) {
			for (Path p : s.toList()) {
				Files.deleteIfExists(p);
			}
			Files.deleteIfExists(dir);
		} catch (java.io.IOException e) {
			/* Temporary files */
		}
	}

	/*
	 * A warning if the datum transformation of a reprojection of a raster to the
	 * target system is not exact (a missing datum grid of PROJ, or no datum
	 * transformation known)
	 */
	static void warnDatum(Shell shell, String title, Path raster, String target) {
		String w;
		try (GdalDataset ds = Gdal.open(raster.toString())) {
			w = com.eco.bio7.gdal.DatumShift.warning(ds.projection(), target, com.eco.bio7.gdal.DatumShift.lonLatBox(ds),
					com.eco.bio7.gdal.GdalLibraryFinder.userProjData().toString());
		} catch (GdalException e) {
			return;
		}
		if (w != null) {
			Display.getDefault().asyncExec(() -> MessageDialog.openWarning(shell != null && !shell.isDisposed() ? shell : Display.getDefault().getActiveShell(), title, w));
		}
	}

	static void info(Shell shell, String title, String text) {
		if (org.eclipse.swt.widgets.Display.getCurrent() == null) {
			/* From a job */
			org.eclipse.swt.widgets.Display.getDefault().syncExec(() -> MessageDialog.openInformation(shell, title, text));
			return;
		}
		MessageDialog.openInformation(shell, title, text);
	}
}
