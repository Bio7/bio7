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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.Geometry;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.VectorLayer;

import ij.ImagePlus;
import ij.gui.Roi;
import ij.process.ByteProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.LUT;

/**
 * A vector file as map without raster: a georeferenced image over the extent of
 * the layers (in the coordinate system of the first layer), empty or with the
 * polygons filled by a numeric attribute (a 32-bit image, NaN outside of the
 * polygons). The features are added as ROIs with
 * {@link GdalImageJ#addVectorRois}.
 */
public final class GdalVectorMap {

	/** The property of a map: "empty" or "fill" */
	public static final String MAP = "GDAL.VectorMap";

	/** The maximal size of an extended image (pixels) */
	public static final int MAX_SIZE = 20000;

	/** The default size of the longer side (pixels) */
	public static final int DEFAULT_SIZE = 2000;

	private GdalVectorMap() {
	}

	/**
	 * The numeric attributes of the layers with polygons (layer to fields), for
	 * the fill.
	 */
	public static Map<String, List<String>> numericFields(Path file) {
		Map<String, List<String>> m = new LinkedHashMap<String, List<String>>();
		try (GdalDataset ds = Gdal.open(file.toString())) {
			for (VectorLayer layer : ds.layers()) {
				if (GeoLayerStyle.isStylesTable(layer.name())) {
					continue;
				}
				Set<String> numeric = new LinkedHashSet<String>();
				boolean[] polygons = new boolean[1];
				layer.forEach(f -> {
					if (f.wkt() != null && f.wkt().contains("POLYGON")) {
						polygons[0] = true;
					}
					for (Map.Entry<String, Object> e : f.attributes().entrySet()) {
						if (e.getValue() instanceof Number) {
							numeric.add(e.getKey());
						}
					}
				});
				if (polygons[0] && !numeric.isEmpty()) {
					/* In the order of the fields */
					List<String> fields = new ArrayList<String>();
					for (String n : layer.fieldNames()) {
						if (numeric.contains(n)) {
							fields.add(n);
						}
					}
					m.put(layer.name(), fields);
				}
			}
		}
		return m;
	}

	/**
	 * Creates the map (not shown).
	 *
	 * @param size      the longer side in pixels
	 * @param fillLayer the layer of the fill (null: an empty white map)
	 * @param fillField the numeric attribute of the fill
	 */
	public static ImagePlus create(Path file, int size, String fillLayer, String fillField) {
		size = Math.max(100, Math.min(20000, size));
		try (GdalDataset ds = Gdal.open(file.toString())) {
			List<VectorLayer> layers = ds.layers();
			if (layers.isEmpty()) {
				throw new GdalException(file.getFileName() + " has no vector layers");
			}
			/* The coordinate system: of the first layer with one */
			String wkt = null;
			for (VectorLayer l : layers) {
				try (SpatialReference sr = l.spatialReference()) {
					if (sr != null) {
						wkt = sr.toWkt();
						break;
					}
				}
			}
			/* The extent of all layers in this coordinate system */
			double[] ex = extent(layers, wkt);
			if (ex == null) {
				throw new GdalException(file.getFileName() + " has no features with coordinates");
			}
			double minX = ex[0], minY = ex[1], maxX = ex[2], maxY = ex[3];
			/* A margin of 2% (points and single lines get an area) */
			double w = maxX - minX, h = maxY - minY, ext = Math.max(w, h);
			if (ext == 0) {
				ext = 1;
			}
			double margin = ext * 0.02;
			minX -= margin;
			maxX += margin;
			minY -= margin;
			maxY += margin;
			double ps = Math.max(maxX - minX, maxY - minY) / size;
			int width = Math.max(1, (int) Math.ceil((maxX - minX) / ps)), height = Math.max(1, (int) Math.ceil((maxY - minY) / ps));
			double[] gt = { minX, ps, 0, maxY, 0, -ps };

			String name = file.getFileName().toString().replaceAll("\\.[^.]*$", "");
			ImagePlus imp;
			if (fillLayer != null && fillField != null) {
				FloatProcessor fp = new FloatProcessor(width, height);
				fp.setValue(Float.NaN);
				fp.fill();
				int filled = fill(fp, find(layers, fillLayer), fillField, wkt, gt);
				if (filled == 0) {
					throw new GdalException("No polygons of " + fillLayer + " have a value of " + fillField);
				}
				imp = new ImagePlus(name + " (" + fillField + ")", fp);
				imp.setProperty(MAP, "fill");
				lut(imp);
				GdalImageJ.georeference(imp, gt, wkt, Double.NaN);
			} else {
				ByteProcessor bp = new ByteProcessor(width, height);
				bp.setValue(255);
				bp.fill();
				imp = new ImagePlus(name, bp);
				imp.setProperty(MAP, "empty");
				GdalImageJ.georeference(imp, gt, wkt, null);
			}
			imp.setProperty(GdalImageJ.SOURCE, file.toString());
			return imp;
		}
	}

	/* The extent {minX, minY, maxX, maxY} of the layers in a coordinate system (null: unknown, or no features) */
	static double[] extent(List<VectorLayer> layers, String wkt) {
		double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
		for (VectorLayer l : layers) {
			double[] e = l.extent();
			if (e == null || !(e[2] >= e[0]) || !(e[3] >= e[1])) {
				continue;
			}
			CoordinateTransform ct = transform(l, wkt);
			try {
				/* A grid of points of the extent (curved edges after the transformation) */
				for (int i = 0; i <= 8; i++) {
					for (int j = 0; j <= 8; j++) {
						double x = e[0] + (e[2] - e[0]) * i / 8.0, y = e[1] + (e[3] - e[1]) * j / 8.0;
						double[] p;
						try {
							p = ct == null ? new double[] { x, y } : ct.transform(x, y);
						} catch (GdalException ex) {
							continue;
						}
						if (p != null && Double.isFinite(p[0]) && Double.isFinite(p[1])) {
							minX = Math.min(minX, p[0]);
							maxX = Math.max(maxX, p[0]);
							minY = Math.min(minY, p[1]);
							maxY = Math.max(maxY, p[1]);
						}
					}
				}
			} finally {
				if (ct != null) {
					ct.close();
				}
			}
		}
		return maxX >= minX && maxY >= minY ? new double[] { minX, minY, maxX, maxY } : null;
	}

	/**
	 * The area of the image (in pixels) which shows the image and all layers of
	 * the files (with a margin of 2% of the layers); null if the layers are inside
	 * of the image (or the image is rotated, or the extent is unknown).
	 */
	public static java.awt.Rectangle extendedArea(ImagePlus imp, List<Path> files) {
		double[] gt = GdalExport.geoTransform(imp);
		if (gt == null || gt[2] != 0 || gt[4] != 0) {
			return null;
		}
		String wkt = GdalExport.projection(imp);
		double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
		for (Path f : files) {
			try (GdalDataset ds = Gdal.open(f.toString())) {
				double[] e = extent(ds.layers(), wkt);
				if (e == null) {
					continue;
				}
				/* In pixels (north up: y of the image downwards) */
				double x0 = (e[0] - gt[0]) / gt[1], x1 = (e[2] - gt[0]) / gt[1];
				double y0 = (e[1] - gt[3]) / gt[5], y1 = (e[3] - gt[3]) / gt[5];
				minX = Math.min(minX, Math.min(x0, x1));
				maxX = Math.max(maxX, Math.max(x0, x1));
				minY = Math.min(minY, Math.min(y0, y1));
				maxY = Math.max(maxY, Math.max(y0, y1));
			}
		}
		int w = imp.getWidth(), h = imp.getHeight();
		if (!(maxX >= minX) || minX >= 0 && minY >= 0 && maxX <= w && maxY <= h) {
			return null;
		}
		double margin = Math.max(maxX - minX, maxY - minY) * 0.02;
		int x = (int) Math.floor(Math.min(0, minX - margin)), y = (int) Math.floor(Math.min(0, minY - margin));
		int x1 = (int) Math.ceil(Math.max(w, maxX + margin)), y1 = (int) Math.ceil(Math.max(h, maxY + margin));
		return new java.awt.Rectangle(x, y, x1 - x, y1 - y);
	}

	/**
	 * Extends the image to an area (in pixels of the image, see
	 * {@link #extendedArea}): the new pixels are white (an empty map), NaN (a
	 * filled map, 32-bit images) or the no data value (else 0); the georeferencing
	 * is moved, the ROIs of the ROI Manager (may be null), the overlay and the
	 * selection are moved with the image. To call in the UI thread.
	 */
	public static void extend(ImagePlus imp, java.awt.Rectangle area, ij.plugin.frame.RoiManager manager) {
		if (area.width > MAX_SIZE || area.height > MAX_SIZE) {
			throw new GdalException("The extended image would have " + area.width + " x " + area.height + " pixels (at most " + MAX_SIZE
					+ "): the layers are too far apart for this pixel size. Please open a map of a larger area first (e.g. the countries with Open Vector as Map) and add the layers to it.");
		}
		double[] gt = GdalExport.geoTransform(imp);
		int dx = -area.x, dy = -area.y;
		double bg = background(imp);
		ij.ImageStack old = imp.getStack(), stack = new ij.ImageStack(area.width, area.height);
		for (int i = 1; i <= old.getSize(); i++) {
			ImageProcessor ip = old.getProcessor(i);
			ImageProcessor n = ip.createProcessor(area.width, area.height);
			if (n instanceof ij.process.ColorProcessor) {
				n.setColor(java.awt.Color.WHITE);
			} else {
				n.setValue(bg);
			}
			n.fill();
			n.insert(ip, dx, dy);
			if (ip.getLut() != null) {
				n.setLut(ip.getLut());
			}
			stack.addSlice(old.getSliceLabel(i), n);
		}
		double min = imp.getDisplayRangeMin(), max = imp.getDisplayRangeMax();
		Roi selection = imp.getRoi();
		imp.deleteRoi();
		imp.setStack(stack);
		imp.setDisplayRange(min, max);
		double[] g = { gt[0] - dx * gt[1], gt[1], 0, gt[3] - dy * gt[5], 0, gt[5] };
		Object nd = imp.getProperty(GdalImageJ.NODATA);
		GdalImageJ.georeference(imp, g, GdalExport.projection(imp), nd == null ? null : Double.valueOf(nd.toString()));
		/* The ROIs */
		if (manager != null) {
			for (Roi r : manager.getRoisAsArray()) {
				move(r, dx, dy);
				/* ROIs of this grid: on the new grid */
				RoiGrid.retag(r, gt, g);
			}
		}
		if (imp.getOverlay() != null) {
			for (Roi r : imp.getOverlay().toArray()) {
				move(r, dx, dy);
			}
		}
		if (selection != null) {
			move(selection, dx, dy);
			imp.setRoi(selection);
		}
		imp.updateAndRepaintWindow();
	}

	private static void move(Roi r, int dx, int dy) {
		r.setLocation(r.getXBase() + dx, r.getYBase() + dy);
	}

	/* The value of the new pixels */
	private static double background(ImagePlus imp) {
		Object map = imp.getProperty(MAP);
		if ("empty".equals(map)) {
			return 255;
		}
		Object nd = imp.getProperty(GdalImageJ.NODATA);
		if (nd != null) {
			try {
				return Double.parseDouble(nd.toString());
			} catch (NumberFormatException e) {
				/* The default */
			}
		}
		return imp.getBitDepth() >= 32 ? Double.NaN : 0;
	}

	/* The polygons with a value (in the order of the layer: later polygons cover earlier ones) */
	private static int fill(ImageProcessor ip, VectorLayer layer, String field, String wkt, double[] gt) {
		CoordinateTransform ct = transform(layer, wkt);
		int[] n = new int[1];
		try {
			layer.forEach(f -> {
				if (!(f.attributes().get(field) instanceof Number v) || !Double.isFinite(v.doubleValue())) {
					return;
				}
				Geometry g = f.geometry();
				Roi roi = g == null ? null : GdalImageJ.roi(g, ct, gt);
				if (roi != null && roi.isArea()) {
					ip.setValue(v.doubleValue());
					ip.fill(roi);
					n[0]++;
				}
			});
		} finally {
			if (ct != null) {
				ct.close();
			}
		}
		return n[0];
	}

	private static VectorLayer find(List<VectorLayer> layers, String name) {
		for (VectorLayer l : layers) {
			if (l.name().equals(name)) {
				return l;
			}
		}
		throw new GdalException("No layer " + name);
	}

	/* The transformation of a layer into the coordinate system (null: the same or unknown) */
	private static CoordinateTransform transform(VectorLayer l, String wkt) {
		if (wkt == null) {
			return null;
		}
		try (SpatialReference from = l.spatialReference()) {
			if (from == null || wkt.equals(from.toWkt())) {
				return null;
			}
			try (SpatialReference to = SpatialReference.fromWkt(wkt)) {
				return from.transformTo(to);
			}
		}
	}

	/*
	 * A viridis color ramp; the first entry white for the area outside of the
	 * polygons (NaN is shown with the first entry): the display range starts a
	 * step below the minimum
	 */
	private static void lut(ImagePlus imp) {
		int[][] stops = { { 68, 1, 84 }, { 59, 82, 139 }, { 33, 145, 140 }, { 94, 201, 98 }, { 253, 231, 37 } };
		byte[] r = new byte[256], g = new byte[256], b = new byte[256];
		r[0] = g[0] = b[0] = (byte) 255;
		for (int i = 1; i < 256; i++) {
			double t = (i - 1) / 254.0 * (stops.length - 1);
			int k = Math.min(stops.length - 2, (int) t);
			double f = t - k;
			r[i] = (byte) Math.round(stops[k][0] + (stops[k + 1][0] - stops[k][0]) * f);
			g[i] = (byte) Math.round(stops[k][1] + (stops[k + 1][1] - stops[k][1]) * f);
			b[i] = (byte) Math.round(stops[k][2] + (stops[k + 1][2] - stops[k][2]) * f);
		}
		ImageProcessor ip = imp.getProcessor();
		ip.resetMinAndMax();
		double min = ip.getMin(), max = ip.getMax();
		double step = (max > min ? max - min : 1) / 254.0;
		ip.setLut(new LUT(r, g, b));
		ip.setMinAndMax(min - step, max);
	}
}
