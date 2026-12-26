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

import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;

import ij.ImagePlus;
import ij.gui.Line;
import ij.gui.PointRoi;
import ij.gui.PolygonRoi;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.plugin.frame.RoiManager;
import ij.process.FloatPolygon;

/**
 * The grid of the image a ROI belongs to, stored in the properties of the ROI
 * (saved with the ROI Manager): the image, its geotransform and coordinate
 * system. ROIs of another grid are converted to the grid of the image they are
 * used with (pixel -&gt; map coordinates, reprojected, -&gt; pixel). ROIs without
 * the grid are used as they are (pixels of the image).
 */
final class RoiGrid {

	static final String SOURCE = "geo_source", GEOTRANSFORM = "geo_geotransform", CRS = "geo_crs";

	/* The identifier of a coordinate system (authority code, else the WKT) of a WKT */
	private static final Map<String, String> IDS = new HashMap<>();

	private RoiGrid() {
	}

	/** True for the keys of the grid (not attributes of the features). */
	static boolean isGridKey(String key) {
		return SOURCE.equals(key) || GEOTRANSFORM.equals(key) || CRS.equals(key);
	}

	/** Stores the grid of the image in the ROI (nothing if the image is not georeferenced). */
	static void tag(Roi roi, ImagePlus imp) {
		double[] gt = GdalExport.geoTransform(imp);
		if (gt == null) {
			return;
		}
		roi.setProperty(SOURCE, imp.getTitle().replace('\n', ' '));
		roi.setProperty(GEOTRANSFORM, join(gt));
		String id = crsId(GdalExport.projection(imp));
		roi.setProperty(CRS, id);
	}

	/**
	 * The geotransform of the ROI changed from one to another (the image was
	 * enlarged and the ROIs were moved with it).
	 */
	static void retag(Roi roi, double[] from, double[] to) {
		double[] gt = parse(roi.getProperty(GEOTRANSFORM));
		if (gt != null && Arrays.equals(gt, from)) {
			roi.setProperty(GEOTRANSFORM, join(to));
		}
	}

	/**
	 * The ROIs on the grid of the image: ROIs of another grid as converted copies
	 * (the ROIs of the ROI Manager are not changed), the others as they are.
	 */
	static List<Roi> onImage(List<Roi> rois, ImagePlus imp) {
		double[] target = GdalExport.geoTransform(imp);
		GeoReference g = GeoReference.of(imp);
		if (target == null || g == null) {
			return rois;
		}
		String targetWkt = GdalExport.projection(imp);
		String targetCrs = crsId(targetWkt);
		Map<String, CoordinateTransform> transforms = new HashMap<>();
		Map<String, Integer> converted = new LinkedHashMap<>();
		int failed = 0;
		List<Roi> out = new ArrayList<>(rois.size());
		try {
			for (Roi r : rois) {
				double[] gt = parse(r.getProperty(GEOTRANSFORM));
				String crs = blankToNull(r.getProperty(CRS));
				if (gt == null || Arrays.equals(gt, target) && Objects.equals(crs, targetCrs)) {
					out.add(r);
					continue;
				}
				CoordinateTransform ct = null;
				if (crs != null && targetCrs != null && !crs.equals(targetCrs)) {
					ct = transforms.computeIfAbsent(crs, c -> transform(c, targetWkt));
					if (ct == null) {
						failed++;
						out.add(r);
						continue;
					}
				}
				CoordinateTransform t = ct;
				Roi c = convert(r, (x, y) -> {
					for (int i = 0; i < x.length; i++) {
						double[] m = GdalExport.world(gt, x[i], y[i]);
						x[i] = m[0];
						y[i] = m[1];
					}
					if (t != null) {
						try {
							t.transform(x, y);
						} catch (GdalException e) {
							return false;
						}
					}
					for (int i = 0; i < x.length; i++) {
						if (!Double.isFinite(x[i]) || !Double.isFinite(y[i])) {
							return false;
						}
						double[] p = g.pixel(x[i], y[i]);
						x[i] = p[0];
						y[i] = p[1];
					}
					return true;
				});
				if (c == null) {
					failed++;
					out.add(r);
					continue;
				}
				String source = r.getProperty(SOURCE);
				converted.merge(source == null || source.isBlank() ? "another grid" : source, 1, Integer::sum);
				out.add(c);
			}
		} finally {
			for (CoordinateTransform ct : transforms.values()) {
				if (ct != null) {
					ct.close();
				}
			}
		}
		for (Map.Entry<String, Integer> e : converted.entrySet()) {
			System.out.println("Geo: " + e.getValue() + (e.getValue() == 1 ? " ROI" : " ROIs") + " of " + e.getKey() + " converted to the grid of " + imp.getTitle());
		}
		if (failed > 0) {
			System.out.println("Geo: " + failed + (failed == 1 ? " ROI" : " ROIs") + " not converted to the grid of " + imp.getTitle()
					+ " (no transformation between the coordinate systems; used as pixels of the image)");
		}
		return out;
	}

	/**
	 * Moves ROIs of the ROI Manager (the selected, else all) to the grid of the
	 * image: ROIs of another grid are replaced by converted ROIs (tagged with this
	 * image), the others are not changed.
	 *
	 * @return the numbers of the converted ROIs, of the ROIs without a grid (not
	 *         converted, the source is unknown) and of the ROIs already on the grid
	 */
	static int[] moveToImage(RoiManager rm, ImagePlus imp) {
		int[] indexes = rm.getSelectedIndexes();
		if (indexes == null || indexes.length == 0) {
			indexes = new int[rm.getCount()];
			for (int i = 0; i < indexes.length; i++) {
				indexes[i] = i;
			}
		}
		List<Roi> rois = new ArrayList<>(indexes.length);
		for (int i : indexes) {
			rois.add(rm.getRoi(i));
		}
		List<Roi> out = onImage(rois, imp);
		int moved = 0, untagged = 0;
		for (int k = 0; k < indexes.length; k++) {
			Roi r = rois.get(k), c = out.get(k);
			if (r == null) {
				continue;
			}
			if (r.getProperty(GEOTRANSFORM) == null) {
				untagged++;
			} else if (c != r) {
				/* On the grid of this image now */
				tag(c, imp);
				rm.setRoi(c, indexes[k]);
				moved++;
			}
		}
		return new int[] { moved, untagged, indexes.length - moved - untagged };
	}

	/**
	 * Tags the ROIs of the ROI Manager which are new (not in the seen ROIs) and
	 * have no grid with the grid of the image (ROIs drawn by hand and added to the
	 * ROI Manager). The seen ROIs become the ROIs of the ROI Manager.
	 *
	 * @param imp the georeferenced image the new ROIs belong to (null: not tagged)
	 * @return the number of tagged ROIs
	 */
	static int tagNew(RoiManager rm, ImagePlus imp, Set<Roi> seen) {
		int n = rm.getCount(), tagged = 0;
		Set<Roi> now = Collections.newSetFromMap(new IdentityHashMap<>());
		for (int i = 0; i < n; i++) {
			Roi r = rm.getRoi(i);
			if (r == null) {
				continue;
			}
			now.add(r);
			if (imp != null && !seen.contains(r) && r.getProperty(GEOTRANSFORM) == null) {
				tag(r, imp);
				tagged++;
			}
		}
		seen.clear();
		seen.addAll(now);
		return tagged;
	}

	/* Transforms map coordinates in place (false if not possible) */
	private interface Mapper {
		boolean map(double[] x, double[] y);
	}

	/* A copy of the ROI with the vertices mapped, null if not possible */
	private static Roi convert(Roi r, Mapper m) {
		Roi c;
		if (r instanceof ShapeRoi shape) {
			Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
			for (Roi part : shape.getRois()) {
				FloatPolygon p = part.getFloatPolygon();
				if (p.npoints < 3) {
					continue;
				}
				double[][] xy = mapped(p, m);
				if (xy == null) {
					return null;
				}
				path.moveTo(xy[0][0], xy[1][0]);
				for (int i = 1; i < p.npoints; i++) {
					path.lineTo(xy[0][i], xy[1][i]);
				}
				path.closePath();
			}
			c = new ShapeRoi(path);
		} else if (r.getType() == Roi.LINE && r instanceof Line l) {
			double[] x = { l.x1d, l.x2d }, y = { l.y1d, l.y2d };
			if (!m.map(x, y)) {
				return null;
			}
			c = new Line(x[0], y[0], x[1], y[1]);
		} else {
			FloatPolygon p = r.getFloatPolygon();
			if (p.npoints == 0) {
				return null;
			}
			double[][] xy = mapped(p, m);
			if (xy == null) {
				return null;
			}
			FloatPolygon q = new FloatPolygon(toFloat(xy[0]), toFloat(xy[1]), p.npoints);
			if (r.getType() == Roi.POINT) {
				c = new PointRoi(q);
			} else if (r.isLine()) {
				c = new PolygonRoi(q, r.getType() == Roi.FREELINE ? Roi.FREELINE : Roi.POLYLINE);
			} else {
				/* Rectangles and ovals as polygons (a reprojected rectangle is no rectangle) */
				c = new PolygonRoi(q, r.getType() == Roi.FREEROI || r.getType() == Roi.TRACED_ROI ? Roi.FREEROI : Roi.POLYGON);
			}
		}
		c.setName(r.getName());
		if (r.getGroup() > 0) {
			c.setGroup(r.getGroup());
		}
		if (r.getStrokeColor() != null) {
			c.setStrokeColor(r.getStrokeColor());
		}
		if (r.getFillColor() != null) {
			c.setFillColor(r.getFillColor());
		}
		c.setStrokeWidth(r.getStrokeWidth());
		c.setPosition(r.getCPosition(), r.getZPosition(), r.getTPosition());
		if (r.getProperties() != null) {
			c.setProperties(r.getProperties());
		}
		return c;
	}

	private static double[][] mapped(FloatPolygon p, Mapper m) {
		double[] x = new double[p.npoints], y = new double[p.npoints];
		for (int i = 0; i < p.npoints; i++) {
			x[i] = p.xpoints[i];
			y[i] = p.ypoints[i];
		}
		return m.map(x, y) ? new double[][] { x, y } : null;
	}

	private static float[] toFloat(double[] d) {
		float[] f = new float[d.length];
		for (int i = 0; i < d.length; i++) {
			f[i] = (float) d[i];
		}
		return f;
	}

	/* The transformation between two coordinate systems, null if not possible */
	private static CoordinateTransform transform(String fromId, String toWkt) {
		SpatialReference from = null, to = null;
		try {
			from = SpatialReference.fromUserInput(fromId);
			to = SpatialReference.fromWkt(toWkt);
			return from.transformTo(to);
		} catch (GdalException | LinkageError e) {
			return null;
		} finally {
			if (from != null) {
				from.close();
			}
			if (to != null) {
				to.close();
			}
		}
	}

	/* The authority code of the coordinate system (e.g., EPSG:32632), else its WKT on one line; null without */
	static String crsId(String wkt) {
		if (wkt == null || wkt.isBlank()) {
			return null;
		}
		synchronized (IDS) {
			String id = IDS.get(wkt);
			if (id != null) {
				return id;
			}
			id = wkt.replaceAll("\\s*\\n\\s*", " ");
			if (Gdal.isLoaded()) {
				try (SpatialReference srs = SpatialReference.fromWkt(wkt)) {
					String auth = srs.authority();
					if (auth != null && !auth.isBlank()) {
						id = auth;
					}
				} catch (GdalException | LinkageError e) {
					/* The WKT */
				}
			}
			IDS.put(wkt, id);
			return id;
		}
	}

	private static String join(double[] gt) {
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < gt.length; i++) {
			b.append(i > 0 ? "," : "").append(Double.toString(gt[i]));
		}
		return b.toString();
	}

	private static double[] parse(String s) {
		if (s == null || s.isBlank()) {
			return null;
		}
		String[] p = s.split(",");
		if (p.length != 6) {
			return null;
		}
		double[] gt = new double[6];
		try {
			for (int i = 0; i < 6; i++) {
				gt[i] = Double.parseDouble(p[i].trim().toLowerCase(Locale.ROOT));
			}
		} catch (NumberFormatException e) {
			return null;
		}
		return gt[1] * gt[5] - gt[2] * gt[4] == 0 ? null : gt;
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s;
	}
}
