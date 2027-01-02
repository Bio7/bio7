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

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;

import ij.ImagePlus;

/**
 * The georeferencing of an ImageJ image: pixels &lt;-&gt; map coordinates (the
 * geotransform, see {@link GdalExport#geoTransform}) &lt;-&gt; longitude/latitude
 * (WGS84, with GDAL if the image has a coordinate system). Use it in the UI
 * thread.
 */
final class GeoReference {

	/* The references of the images (rebuilt if the georeferencing changes) */
	private static final Map<ImagePlus, GeoReference> CACHE = new WeakHashMap<ImagePlus, GeoReference>();

	final double[] gt;
	private final double[] inv;
	final String wkt;
	/* The WKT of the image and if GDAL was loaded (to see a change) */
	private final String sourceWkt;
	private final boolean loaded;
	/** The name of the coordinate system, null without. */
	final String crsName;
	/** True if the map coordinates are longitude/latitude. */
	final boolean geographic;
	/** The unit of the map coordinates. */
	final String unit;
	private CoordinateTransform toLonLat, fromLonLat;

	private GeoReference(ImagePlus imp, double[] gt, String wkt) {
		this.gt = gt;
		double det = gt[1] * gt[5] - gt[2] * gt[4];
		inv = new double[] { gt[5] / det, -gt[2] / det, -gt[4] / det, gt[1] / det };
		String name = null;
		boolean geo = false;
		if (wkt != null && Gdal.isLoaded()) {
			SpatialReference srs = null, wgs = null;
			try {
				srs = SpatialReference.fromWkt(wkt);
				wgs = SpatialReference.fromEpsg(4326);
				name = srs.name();
				String auth = srs.authority();
				if (auth != null && !auth.isBlank() && (name == null || !name.contains(auth))) {
					name = (name == null ? "" : name + " ") + "(" + auth + ")";
				}
				geo = srs.isGeographic();
				toLonLat = srs.transformTo(wgs);
				fromLonLat = wgs.transformTo(srs);
			} catch (GdalException | LinkageError e) {
				toLonLat = null;
				fromLonLat = null;
			} finally {
				if (srs != null) {
					srs.close();
				}
				if (wgs != null) {
					wgs.close();
				}
			}
		}
		this.wkt = toLonLat != null ? wkt : null;
		sourceWkt = wkt;
		loaded = Gdal.isLoaded();
		crsName = name;
		geographic = geo;
		String u = imp.getCalibration().getUnit();
		/* The map unit (not a measurement unit of the calibration, e.g. mm) */
		if (GdalImageJ.unitSize(imp, u) != 1) {
			u = GdalImageJ.crsUnit(imp);
		}
		unit = geo ? "°" : u != null && !u.equalsIgnoreCase("pixel") && !u.equalsIgnoreCase("pixels") ? u : "";
	}

	/** The georeferencing of the image, null if it is not georeferenced. */
	static GeoReference of(ImagePlus imp) {
		/* A plot is calibrated in the units of its axes, not in map units */
		if (imp == null || imp.getProperty(ij.gui.Plot.PROPERTY_KEY) != null) {
			return null;
		}
		double[] gt = GdalExport.geoTransform(imp);
		String wkt = GdalExport.projection(imp);
		synchronized (CACHE) {
			GeoReference g = CACHE.get(imp);
			if (g != null && Arrays.equals(g.gt, gt) && Objects.equals(g.sourceWkt, wkt) && g.loaded == Gdal.isLoaded()) {
				return g;
			}
			if (g != null) {
				g.close();
				CACHE.remove(imp);
			}
			if (gt == null || gt[1] * gt[5] - gt[2] * gt[4] == 0) {
				return null;
			}
			g = new GeoReference(imp, gt, wkt);
			CACHE.put(imp, g);
			return g;
		}
	}

	/** Removes the reference of a closed image. */
	static void forget(ImagePlus imp) {
		synchronized (CACHE) {
			GeoReference g = CACHE.remove(imp);
			if (g != null) {
				g.close();
			}
		}
	}

	/** True if longitude/latitude is known (a coordinate system). */
	boolean hasLonLat() {
		return toLonLat != null;
	}

	/** Pixel -&gt; map coordinates. */
	double[] map(double x, double y) {
		return GdalExport.world(gt, x, y);
	}

	/** Map coordinates -&gt; pixel. */
	double[] pixel(double mx, double my) {
		double dx = mx - gt[0], dy = my - gt[3];
		return new double[] { inv[0] * dx + inv[1] * dy, inv[2] * dx + inv[3] * dy };
	}

	/** Map coordinates -&gt; longitude/latitude, null without coordinate system or outside of it. */
	double[] lonLat(double mx, double my) {
		if (toLonLat == null) {
			return null;
		}
		try {
			double[] r = toLonLat.transform(mx, my);
			return Double.isFinite(r[0]) && Double.isFinite(r[1]) ? r : null;
		} catch (GdalException e) {
			return null;
		}
	}

	/** Map coordinates -&gt; longitude/latitude in place; false if not possible. */
	boolean lonLat(double[] x, double[] y) {
		if (toLonLat == null) {
			return false;
		}
		try {
			toLonLat.transform(x, y);
			return true;
		} catch (GdalException e) {
			return false;
		}
	}

	/** Longitude/latitude -&gt; map coordinates, null if not possible. */
	double[] fromLonLat(double lon, double lat) {
		if (fromLonLat == null) {
			return null;
		}
		try {
			double[] r = fromLonLat.transform(lon, lat);
			return Double.isFinite(r[0]) && Double.isFinite(r[1]) ? r : null;
		} catch (GdalException e) {
			return null;
		}
	}

	/** Longitude/latitude -&gt; map coordinates in place; false if not possible. */
	boolean fromLonLat(double[] x, double[] y) {
		if (fromLonLat == null) {
			return false;
		}
		try {
			fromLonLat.transform(x, y);
			return true;
		} catch (GdalException e) {
			return false;
		}
	}

	/** The size of a pixel in map units (the larger side). */
	double pixelSize() {
		return Math.max(Math.hypot(gt[1], gt[4]), Math.hypot(gt[2], gt[5]));
	}

	private void close() {
		if (toLonLat != null) {
			toLonLat.close();
			toLonLat = null;
		}
		if (fromLonLat != null) {
			fromLonLat.close();
			fromLonLat = null;
		}
	}
}
