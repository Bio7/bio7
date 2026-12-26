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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;

import ij.gui.PointRoi;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.process.FloatPolygon;

/**
 * The geographic description of a ROI: the extent in map coordinates and in
 * longitude/latitude, the area and the perimeter or length on the WGS84
 * ellipsoid (the area in a Lambert azimuthal equal-area projection at the
 * center of the ROI if GDAL is older than 3.9; the lengths exact with GDAL 3.10+,
 * else with the formula of Vincenty; the edges of the
 * ROI are straight lines in the map), the coordinates as WKT.
 */
final class GeoMeasure {

	/**
	 * The description (text), the geometry as WKT (map coordinates and
	 * longitude/latitude), the extents and the measures: the area (m² on the
	 * ellipsoid if geodesic, else in the map units²) and the perimeter or length
	 * (m if geodesic, else map units); NaN if not applicable.
	 */
	record Result(String text, String wktMap, String wktLonLat, double[] extentMap, double[] extentLonLat, double area, double length, boolean geodesic,
			double projectedArea, double projectedLength, String method) {
	}

	/* WGS84 */
	private static final double A = 6378137.0, F = 1 / 298.257223563, B = A * (1 - F);

	private static final Pattern PAIR = Pattern.compile("(-?\\d+(?:\\.\\d+)?) (-?\\d+(?:\\.\\d+)?)");

	private GeoMeasure() {
	}

	static Result measure(Roi roi, GeoReference g) {
		StringBuilder s = new StringBuilder();
		String name = roi.getName();
		s.append(roi.getTypeAsString()).append(name != null ? " \"" + name + "\"" : "").append(roi.getGroup() > 0 ? ", group " + roi.getGroup() : "")
				.append('\n');
		GdalExport.Item item = GdalExport.item(roi, g.gt);
		String wktMap = item == null ? null : item.wkt();
		String wktLonLat = wktMap != null && g.hasLonLat() ? lonLatWkt(wktMap, g) : null;

		/* The paths in pixels (densified: the edges are curves in longitude/latitude) */
		List<FloatPolygon> rings = new ArrayList<FloatPolygon>();
		boolean area = roi.isArea(), points = roi instanceof PointRoi || roi.getType() == Roi.POINT;
		if (roi instanceof ShapeRoi shape) {
			for (Roi part : shape.getRois()) {
				FloatPolygon p = part.getFloatPolygon();
				if (p.npoints >= (area ? 3 : 1)) {
					rings.add(p);
				}
			}
		} else {
			FloatPolygon p = roi.getFloatPolygon();
			if (p.npoints > 0) {
				rings.add(p);
			}
		}
		if (rings.isEmpty()) {
			return new Result(s.append("Empty selection").toString(), null, null, null, null, Double.NaN, Double.NaN, false, Double.NaN, Double.NaN, "-");
		}

		/* The extent */
		double[] em = { Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
		double[] el = g.hasLonLat() ? new double[] { Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE } : null;
		List<double[][]> mapPaths = new ArrayList<double[][]>(), llPaths = new ArrayList<double[][]>();
		for (FloatPolygon p : rings) {
			double[][] px = points ? new double[][] { toDouble(p.xpoints, p.npoints), toDouble(p.ypoints, p.npoints) } : densify(p, area);
			int n = px[0].length;
			double[] mx = new double[n], my = new double[n];
			for (int i = 0; i < n; i++) {
				double[] m = g.map(px[0][i], px[1][i]);
				mx[i] = m[0];
				my[i] = m[1];
				extend(em, mx[i], my[i]);
			}
			mapPaths.add(new double[][] { mx, my });
			if (el != null) {
				double[] lx = mx.clone(), ly = my.clone();
				if (g.lonLat(lx, ly)) {
					for (int i = 0; i < n; i++) {
						extend(el, lx[i], ly[i]);
					}
					llPaths.add(new double[][] { lx, ly });
				} else {
					el = null;
				}
			}
		}
		String u = g.unit.isEmpty() ? "" : " " + g.unit;
		s.append("Extent (map): X ").append(map(em[0], g)).append(" to ").append(map(em[2], g)).append(", Y ").append(map(em[1], g)).append(" to ")
				.append(map(em[3], g)).append(u).append('\n');
		if (el != null) {
			s.append("Extent (lon/lat): W ").append(deg(el[0])).append(" to E ").append(deg(el[2])).append(", S ").append(deg(el[1])).append(" to N ")
					.append(deg(el[3])).append('\n');
			s.append("   ").append(dms(el[0], "E", "W")).append(" to ").append(dms(el[2], "E", "W")).append(", ").append(dms(el[1], "N", "S")).append(" to ")
					.append(dms(el[3], "N", "S")).append('\n');
		}

		double areaValue = Double.NaN, lengthValue = Double.NaN, projectedValue = Double.NaN, projectedLength = Double.NaN;
		boolean geodesicValue = false;
		String method = g.geographic ? "-" : "projection";
		if (points) {
			FloatPolygon p = rings.get(0);
			s.append(p.npoints).append(p.npoints == 1 ? " point" : " points").append('\n');
			double[][] m = mapPaths.get(0), l = el != null ? llPaths.get(0) : null;
			for (int i = 0; i < Math.min(p.npoints, 100); i++) {
				s.append(i + 1).append(": ").append(map(m[0][i], g)).append(", ").append(map(m[1][i], g)).append(u);
				if (l != null) {
					s.append("  |  ").append(deg(l[0][i])).append(", ").append(deg(l[1][i]));
				}
				s.append('\n');
			}
			if (p.npoints > 100) {
				s.append("...\n");
			}
		} else if (area) {
			/* Holes: a ring inside an odd number of rings */
			int n = rings.size();
			double[] a = new double[n];
			for (int i = 0; i < n; i++) {
				a[i] = Math.abs(GdalExport.signedArea(rings.get(i)));
			}
			double planar = 0, geodesic = 0, perimeter = 0;
			boolean geo = el != null;
			CoordinateTransform laea = geo ? laea(el) : null;
			boolean geodesicOk = laea != null;
			try {
				for (int i = 0; i < n; i++) {
					int depth = 0;
					FloatPolygon ri = rings.get(i);
					for (int j = 0; j < n; j++) {
						if (i != j && a[j] > a[i] && GdalExport.contains(rings.get(j), ri.xpoints[0], ri.ypoints[0])) {
							depth++;
						}
					}
					double sign = depth % 2 == 0 ? 1 : -1;
					planar += sign * a[i];
					if (geo) {
						double[][] l = llPaths.get(i);
						perimeter += length(l[0], l[1], true);
						if (laea != null) {
							double[] x = l[0].clone(), y = l[1].clone();
							laea.transform(x, y);
							geodesic += sign * Math.abs(shoelace(x, y));
						}
					}
				}
			} catch (GdalException e) {
				geodesicOk = false;
			} finally {
				if (laea != null) {
					laea.close();
				}
			}
			/* Exact on the ellipsoid (GeographicLib in GDAL 3.9+): the densified rings in longitude/latitude */
			boolean exact = false;
			if (geo && Gdal.hasGeodesicArea()) {
				try (SpatialReference wgs = SpatialReference.fromEpsg(4326)) {
					double sum = 0;
					for (int i = 0; i < n; i++) {
						int depth = 0;
						FloatPolygon ri = rings.get(i);
						for (int j = 0; j < n; j++) {
							if (i != j && a[j] > a[i] && GdalExport.contains(rings.get(j), ri.xpoints[0], ri.ypoints[0])) {
								depth++;
							}
						}
						sum += (depth % 2 == 0 ? 1 : -1) * Gdal.geodesicArea(ringWkt(llPaths.get(i)), wgs);
					}
					geodesic = sum;
					geodesicOk = true;
					exact = true;
				} catch (GdalException e) {
					/* The equal-area projection (above) */
				}
			}
			double det = Math.abs(g.gt[1] * g.gt[5] - g.gt[2] * g.gt[4]);
			if (geo && geodesicOk) {
				s.append("Area: ").append(area(geodesic)).append(exact ? " (WGS84 ellipsoid, exact)\n" : " (WGS84 ellipsoid)\n");
				method = exact ? "WGS84 ellipsoid (exact)" : "WGS84 ellipsoid (equal-area projection)";
			}
			if (!g.geographic) {
				projectedValue = planar * det;
			}
			if (!g.geographic) {
				s.append(geo ? "Area in the projection: " : "Area: ").append(g.unit.equals("m") ? area(planar * det) : number(planar * det) + u + "²")
						.append('\n');
			}
			if (geo) {
				double exactPerimeter = geodesicLength(llPaths, true);
				if (!Double.isNaN(exactPerimeter)) {
					perimeter = exactPerimeter;
				}
				s.append("Perimeter: ").append(length(perimeter)).append('\n');
				lengthValue = perimeter;
			} else {
				double per = 0;
				for (double[][] m : mapPaths) {
					per += planarLength(m[0], m[1], true);
				}
				s.append("Perimeter: ").append(g.unit.equals("m") ? length(per) : number(per) + u).append('\n');
				lengthValue = per;
			}
			geodesicValue = geo && geodesicOk;
			areaValue = geodesicValue ? geodesic : planar * det;
		} else {
			double len = 0, planar = 0;
			for (int i = 0; i < mapPaths.size(); i++) {
				double[][] m = mapPaths.get(i);
				planar += planarLength(m[0], m[1], false);
				if (el != null) {
					double[][] l = llPaths.get(i);
					len += length(l[0], l[1], false);
				}
			}
			boolean exactLength = false;
			if (el != null) {
				double exact = geodesicLength(llPaths, false);
				if (!Double.isNaN(exact)) {
					len = exact;
					exactLength = true;
				}
				s.append("Length: ").append(length(len)).append(exactLength ? " (WGS84 ellipsoid, exact)\n" : " (WGS84 ellipsoid)\n");
			}
			if (!g.geographic) {
				projectedLength = planar;
			}
			if (!g.geographic) {
				s.append(el != null ? "Length in the projection: " : "Length: ").append(g.unit.equals("m") ? length(planar) : number(planar) + u).append('\n');
			}
			geodesicValue = el != null;
			if (geodesicValue) {
				method = exactLength ? "WGS84 ellipsoid (exact)" : "WGS84 ellipsoid (Vincenty)";
			}
			lengthValue = el != null ? len : planar;
			double[][] m = mapPaths.get(0);
			int last = m[0].length - 1;
			s.append("Start: ").append(point(m[0][0], m[1][0], g)).append('\n');
			s.append("End: ").append(point(m[0][last], m[1][last], g)).append('\n');
		}
		return new Result(s.toString(), wktMap, wktLonLat, em, el, areaValue, lengthValue, geodesicValue, projectedValue, projectedLength, method);
	}

	/* "x, y unit | lon, lat" */
	static String point(double mx, double my, GeoReference g) {
		String s = map(mx, g) + ", " + map(my, g) + (g.unit.isEmpty() ? "" : " " + g.unit);
		double[] l = g.lonLat(mx, my);
		return l == null ? s : s + "  |  " + deg(l[0]) + ", " + deg(l[1]);
	}

	/* The coordinates of a WKT of map coordinates as longitude/latitude */
	private static String lonLatWkt(String wkt, GeoReference g) {
		Matcher m = PAIR.matcher(wkt);
		StringBuilder s = new StringBuilder();
		while (m.find()) {
			double[] l = g.lonLat(Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)));
			if (l == null) {
				return null;
			}
			m.appendReplacement(s, String.format(Locale.ROOT, "%.8f %.8f", l[0], l[1]));
		}
		m.appendTail(s);
		return s.toString();
	}

	/*
	 * The length (m) of paths of longitude/latitude on the WGS84 ellipsoid, exact
	 * with GDAL 3.10+ (GeographicLib); NaN if not available
	 */
	private static double geodesicLength(List<double[][]> paths, boolean closed) {
		if (paths.isEmpty() || !Gdal.hasGeodesicLength()) {
			return Double.NaN;
		}
		StringBuilder b = new StringBuilder("MULTILINESTRING (");
		for (int p = 0; p < paths.size(); p++) {
			double[][] l = paths.get(p);
			int n = l[0].length;
			if (n < 2 && !closed) {
				continue;
			}
			if (b.charAt(b.length() - 1) == ')') {
				b.append(',');
			}
			b.append('(');
			int count = closed ? n + 1 : n;
			for (int i = 0; i < count; i++) {
				int k = i % n;
				if (i > 0) {
					b.append(',');
				}
				b.append(String.format(Locale.ROOT, "%.10f %.10f", l[0][k], l[1][k]));
			}
			b.append(')');
		}
		if (b.charAt(b.length() - 1) == '(') {
			return Double.NaN;
		}
		try (SpatialReference wgs = SpatialReference.fromEpsg(4326)) {
			return Gdal.geodesicLength(b.append(')').toString(), wgs);
		} catch (GdalException e) {
			return Double.NaN;
		}
	}

	/* A closed ring of longitude/latitude as WKT polygon */
	private static String ringWkt(double[][] l) {
		StringBuilder b = new StringBuilder("POLYGON ((");
		int n = l[0].length;
		for (int i = 0; i <= n; i++) {
			int k = i % n;
			if (i > 0) {
				b.append(',');
			}
			b.append(String.format(Locale.ROOT, "%.10f %.10f", l[0][k], l[1][k]));
		}
		return b.append("))").toString();
	}

	/* A path in pixels with points on the edges (at most 64 for an edge, 200000 in all) */
	private static double[][] densify(FloatPolygon p, boolean closed) {
		int n = p.npoints, edges = closed ? n : n - 1;
		double total = 0;
		for (int i = 0; i < edges; i++) {
			int j = (i + 1) % n;
			total += Math.hypot(p.xpoints[j] - p.xpoints[i], p.ypoints[j] - p.ypoints[i]);
		}
		double step = Math.max(4, total / 200_000);
		List<double[]> out = new ArrayList<double[]>();
		for (int i = 0; i < edges; i++) {
			int j = (i + 1) % n;
			double x0 = p.xpoints[i], y0 = p.ypoints[i], dx = p.xpoints[j] - x0, dy = p.ypoints[j] - y0;
			int k = (int) Math.min(64, Math.max(1, Math.ceil(Math.hypot(dx, dy) / step)));
			for (int t = 0; t < k; t++) {
				out.add(new double[] { x0 + dx * t / k, y0 + dy * t / k });
			}
		}
		if (!closed || n == 1) {
			out.add(new double[] { p.xpoints[n - 1], p.ypoints[n - 1] });
		}
		double[][] r = new double[2][out.size()];
		for (int i = 0; i < out.size(); i++) {
			r[0][i] = out.get(i)[0];
			r[1][i] = out.get(i)[1];
		}
		return r;
	}

	private static double[] toDouble(float[] f, int n) {
		double[] d = new double[n];
		for (int i = 0; i < n; i++) {
			d[i] = f[i];
		}
		return d;
	}

	private static void extend(double[] e, double x, double y) {
		e[0] = Math.min(e[0], x);
		e[1] = Math.min(e[1], y);
		e[2] = Math.max(e[2], x);
		e[3] = Math.max(e[3], y);
	}

	/* WGS84 -> Lambert azimuthal equal-area at the center of the extent */
	private static CoordinateTransform laea(double[] el) {
		double lon0 = (el[0] + el[2]) / 2, lat0 = (el[1] + el[3]) / 2;
		try (SpatialReference wgs = SpatialReference.fromEpsg(4326);
				SpatialReference laea = SpatialReference
						.fromUserInput(String.format(Locale.ROOT, "+proj=laea +lat_0=%.8f +lon_0=%.8f +datum=WGS84 +units=m +no_defs", lat0, lon0))) {
			return wgs.transformTo(laea);
		} catch (GdalException e) {
			return null;
		}
	}

	private static double shoelace(double[] x, double[] y) {
		double a = 0;
		for (int i = 0, j = x.length - 1; i < x.length; j = i++) {
			a += x[j] * y[i] - x[i] * y[j];
		}
		return a / 2;
	}

	private static double planarLength(double[] x, double[] y, boolean closed) {
		double l = 0;
		for (int i = 1; i < x.length; i++) {
			l += Math.hypot(x[i] - x[i - 1], y[i] - y[i - 1]);
		}
		if (closed && x.length > 1) {
			l += Math.hypot(x[0] - x[x.length - 1], y[0] - y[y.length - 1]);
		}
		return l;
	}

	/* The geodesic length of a path in longitude/latitude (m) */
	static double length(double[] lon, double[] lat, boolean closed) {
		double l = 0;
		for (int i = 1; i < lon.length; i++) {
			l += distance(lon[i - 1], lat[i - 1], lon[i], lat[i]);
		}
		if (closed && lon.length > 1) {
			l += distance(lon[lon.length - 1], lat[lat.length - 1], lon[0], lat[0]);
		}
		return l;
	}

	/** The distance on the WGS84 ellipsoid in m (Vincenty; the sphere if it does not converge). */
	static double distance(double lon1, double lat1, double lon2, double lat2) {
		if (lon1 == lon2 && lat1 == lat2) {
			return 0;
		}
		double L = Math.toRadians(lon2 - lon1);
		double u1 = Math.atan((1 - F) * Math.tan(Math.toRadians(lat1))), u2 = Math.atan((1 - F) * Math.tan(Math.toRadians(lat2)));
		double sinU1 = Math.sin(u1), cosU1 = Math.cos(u1), sinU2 = Math.sin(u2), cosU2 = Math.cos(u2);
		double lambda = L, prev;
		double sinSigma, cosSigma, sigma, cos2Alpha, cos2SigmaM;
		int iter = 0;
		do {
			double sinL = Math.sin(lambda), cosL = Math.cos(lambda);
			sinSigma = Math.sqrt(Math.pow(cosU2 * sinL, 2) + Math.pow(cosU1 * sinU2 - sinU1 * cosU2 * cosL, 2));
			if (sinSigma == 0) {
				return 0;
			}
			cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosL;
			sigma = Math.atan2(sinSigma, cosSigma);
			double sinAlpha = cosU1 * cosU2 * sinL / sinSigma;
			cos2Alpha = 1 - sinAlpha * sinAlpha;
			cos2SigmaM = cos2Alpha != 0 ? cosSigma - 2 * sinU1 * sinU2 / cos2Alpha : 0;
			double c = F / 16 * cos2Alpha * (4 + F * (4 - 3 * cos2Alpha));
			prev = lambda;
			lambda = L + (1 - c) * F * sinAlpha * (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)));
		} while (Math.abs(lambda - prev) > 1e-12 && ++iter < 200);
		if (iter >= 200) {
			/* Nearly antipodal points: the mean sphere */
			double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
			double h = Math.pow(Math.sin((p2 - p1) / 2), 2) + Math.cos(p1) * Math.cos(p2) * Math.pow(Math.sin(L / 2), 2);
			return 2 * 6371008.8 * Math.asin(Math.min(1, Math.sqrt(h)));
		}
		double uSq = cos2Alpha * (A * A - B * B) / (B * B);
		double a = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)));
		double b = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)));
		double dSigma = b * sinSigma * (cos2SigmaM + b / 4 * (cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)
				- b / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)));
		return B * a * (sigma - dSigma);
	}

	/* ---------------------------------------------------------------- formats */

	/** Map coordinates with the decimals of the pixel size. */
	static String map(double v, GeoReference g) {
		int d = (int) Math.max(0, Math.min(8, Math.ceil(-Math.log10(g.pixelSize())) + 2));
		return String.format(Locale.ROOT, "%." + d + "f", v);
	}

	static String deg(double v) {
		return String.format(Locale.ROOT, "%.6f°", v);
	}

	/** Degrees as degrees, minutes, seconds (e.g. 7°30'15.2"E). */
	static String dms(double v, String pos, String neg) {
		double a = Math.abs(v);
		int d = (int) a;
		int m = (int) ((a - d) * 60);
		double s = ((a - d) * 60 - m) * 60;
		if (s >= 59.95) {
			s = 0;
			m++;
		}
		if (m >= 60) {
			m = 0;
			d++;
		}
		return String.format(Locale.ROOT, "%d°%02d'%04.1f\"%s", d, m, s, v < 0 ? neg : pos);
	}

	static String length(double m) {
		return m < 1000 ? String.format(Locale.ROOT, "%.2f m", m) : String.format(Locale.ROOT, "%.3f km", m / 1000);
	}

	static String area(double m2) {
		if (m2 < 10_000) {
			return String.format(Locale.ROOT, "%.1f m²", m2);
		}
		if (m2 < 1_000_000) {
			return String.format(Locale.ROOT, "%.4f ha (%.0f m²)", m2 / 10_000, m2);
		}
		return String.format(Locale.ROOT, "%.4f km² (%.2f ha)", m2 / 1_000_000, m2 / 10_000);
	}

	private static String number(double v) {
		return String.format(Locale.ROOT, "%.6g", v);
	}
}
