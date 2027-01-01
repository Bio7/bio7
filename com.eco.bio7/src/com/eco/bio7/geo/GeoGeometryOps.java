/*******************************************************************************
 * Copyright (c) 2007-2027 M. Austenfeld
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
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.locationtech.jts.algorithm.MinimumBoundingCircle;
import org.locationtech.jts.algorithm.MinimumAreaRectangle;
import org.locationtech.jts.algorithm.construct.MaximumInscribedCircle;
import org.locationtech.jts.algorithm.hull.ConcaveHull;
import org.locationtech.jts.algorithm.hull.ConcaveHullOfPolygons;
import org.locationtech.jts.algorithm.locate.IndexedPointInAreaLocator;
import org.locationtech.jts.coverage.CoverageSimplifier;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Location;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygonal;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.locationtech.jts.geom.util.GeometryFixer;
import org.locationtech.jts.index.strtree.STRtree;
import org.locationtech.jts.linearref.LengthIndexedLine;
import org.locationtech.jts.operation.buffer.BufferOp;
import org.locationtech.jts.operation.buffer.BufferParameters;
import org.locationtech.jts.operation.distance.DistanceOp;
import org.locationtech.jts.operation.overlayng.OverlayNG;
import org.locationtech.jts.operation.overlayng.OverlayNGRobust;
import org.locationtech.jts.simplify.DouglasPeuckerSimplifier;
import org.locationtech.jts.simplify.TopologyPreservingSimplifier;
import org.locationtech.jts.triangulate.DelaunayTriangulationBuilder;
import org.locationtech.jts.triangulate.VoronoiDiagramBuilder;

/**
 * Geometry operations on layers of features (JTS): one layer (buffer,
 * dissolve, simplify, hulls, points, repair, measures), two layers (overlays),
 * spatial relations (select, join, nearest neighbour) and constructions
 * (Voronoi, Delaunay, grids, sampling points). The coordinates are planar (a
 * projected coordinate system); the caller converts geographic coordinates.
 * Without user interface, so it can be used and tested on its own.
 */
final class GeoGeometryOps {

	/**
	 * A feature: the geometry, the attributes and the index of its source
	 * feature in the first input (-1 if it is new, e.g., a grid cell).
	 */
	record Item(Geometry geometry, Map<String, Object> attributes, int source) {
	}

	/** Progress of the long operations (null: none). */
	interface Progress {
		void worked(int done, int total);

		boolean cancelled();
	}

	/** The spatial relations for selections and joins. */
	enum Relation {
		INTERSECTS("intersects"), WITHIN("is within"), CONTAINS("contains"), TOUCHES("touches"), CROSSES("crosses"), OVERLAPS("overlaps"), DISJOINT("is disjoint from (no contact)"), DISTANCE("is within the distance of");

		final String label;

		Relation(String label) {
			this.label = label;
		}
	}

	static final GeometryFactory FACTORY = new GeometryFactory();

	private GeoGeometryOps() {
	}

	/* ------------------------------ one layer ------------------------------ */

	/** The buffer of each feature (cap: 0 round, 1 flat, 2 square), optionally dissolved to one feature. */
	static List<Item> buffer(List<Item> in, double distance, int segments, int cap, boolean dissolve, Progress p) {
		return buffer(in, distance, segments, cap, dissolve, false, p);
	}

	/**
	 * Like {@link #buffer(List, double, int, int, boolean, Progress)}; ring: only
	 * the band, outside of the feature (positive distance) or inside along its
	 * border (negative distance), with its area (ring_m2, ring_ha).
	 */
	static List<Item> buffer(List<Item> in, double distance, int segments, int cap, boolean dissolve, boolean ring, Progress p) {
		BufferParameters bp = new BufferParameters();
		bp.setQuadrantSegments(Math.max(1, segments));
		bp.setEndCapStyle(cap == 1 ? BufferParameters.CAP_FLAT : cap == 2 ? BufferParameters.CAP_SQUARE : BufferParameters.CAP_ROUND);
		List<Item> out = new ArrayList<>();
		for (int i = 0; i < in.size(); i++) {
			if (stop(p, i, in.size())) {
				return out;
			}
			Item it = in.get(i);
			Geometry b = BufferOp.bufferOp(it.geometry(), distance, bp);
			if (ring && !dissolve) {
				b = band(it.geometry(), b, distance);
			}
			if (!b.isEmpty()) {
				out.add(new Item(b, ring && !dissolve ? ringArea(copy(it.attributes()), b) : copy(it.attributes()), it.source()));
			}
		}
		if (dissolve) {
			Map<String, Object> a = new LinkedHashMap<>();
			a.put("count", (long) out.size());
			Geometry u = union(geometries(out));
			if (ring) {
				u = band(union(geometries(in)), u, distance);
				ringArea(a, u);
			}
			return single(u, a);
		}
		return out;
	}

	/* The band between the feature and its buffer (outside) or its negative buffer (inside) */
	private static Geometry band(Geometry feature, Geometry buffer, double distance) {
		if (feature.getDimension() < 2) {
			/* Points and lines have no area: the buffer is the band */
			return buffer;
		}
		return distance >= 0 ? keep(OverlayNGRobust.overlay(buffer, feature, OverlayNG.DIFFERENCE), 2) : keep(OverlayNGRobust.overlay(feature, buffer, OverlayNG.DIFFERENCE), 2);
	}

	private static Map<String, Object> ringArea(Map<String, Object> a, Geometry ring) {
		a.put("ring_m2", ring.getArea());
		a.put("ring_ha", ring.getArea() / 10000);
		return a;
	}

	/** Features with the same value of the field (null: all) united to one feature, with the number of features. */
	static List<Item> dissolve(List<Item> in, String field, Progress p) {
		Map<String, List<Geometry>> groups = new LinkedHashMap<>();
		Map<String, Object> values = new HashMap<>();
		for (Item it : in) {
			Object v = field == null ? null : it.attributes().get(field);
			String key = v == null ? "" : String.valueOf(v);
			groups.computeIfAbsent(key, k -> new ArrayList<>()).add(it.geometry());
			values.putIfAbsent(key, v);
		}
		List<Item> out = new ArrayList<>();
		int n = 0;
		for (Map.Entry<String, List<Geometry>> e : groups.entrySet()) {
			if (stop(p, n++, groups.size())) {
				break;
			}
			Map<String, Object> a = new LinkedHashMap<>();
			if (field != null) {
				a.put(field, values.get(e.getKey()));
			}
			a.put("count", (long) e.getValue().size());
			Geometry u = union(e.getValue());
			if (!u.isEmpty()) {
				out.add(new Item(u, a, -1));
			}
		}
		return out;
	}

	/**
	 * Simplified features (method: 0 topology preserving, 1 Douglas-Peucker, 2
	 * shared borders of a polygon coverage simplified once, without gaps).
	 */
	static List<Item> simplify(List<Item> in, double tolerance, int method, Progress p) {
		List<Item> out = new ArrayList<>();
		if (method == 2) {
			Geometry[] cov = new Geometry[in.size()];
			for (int i = 0; i < cov.length; i++) {
				cov[i] = in.get(i).geometry();
			}
			Geometry[] s = CoverageSimplifier.simplify(cov, tolerance);
			for (int i = 0; i < s.length; i++) {
				if (s[i] != null && !s[i].isEmpty()) {
					out.add(new Item(s[i], copy(in.get(i).attributes()), in.get(i).source()));
				}
			}
			return out;
		}
		for (int i = 0; i < in.size(); i++) {
			if (stop(p, i, in.size())) {
				break;
			}
			Item it = in.get(i);
			Geometry s = method == 1 ? DouglasPeuckerSimplifier.simplify(it.geometry(), tolerance) : TopologyPreservingSimplifier.simplify(it.geometry(), tolerance);
			if (!s.isEmpty()) {
				out.add(new Item(s, copy(it.attributes()), it.source()));
			}
		}
		return out;
	}

	/** True if the polygons form a coverage (no overlaps; needed by the shared border simplification). */
	static boolean isCoverage(List<Item> in) {
		for (Item it : in) {
			if (!(it.geometry() instanceof Polygonal)) {
				return false;
			}
		}
		Geometry[] cov = geometries(in).toArray(new Geometry[0]);
		return org.locationtech.jts.coverage.CoverageValidator.isValid(cov);
	}

	/** The convex hull of each feature or of all features together. */
	static List<Item> convexHull(List<Item> in, boolean together) {
		if (together) {
			return single(collect(in).convexHull(), count(in.size()));
		}
		List<Item> out = new ArrayList<>();
		for (Item it : in) {
			out.add(new Item(it.geometry().convexHull(), copy(it.attributes()), it.source()));
		}
		return out;
	}

	/**
	 * The concave hull (ratio 0 tight, 1 the convex hull) of the points of each
	 * feature or of all features together; of polygons it encloses the polygons.
	 */
	static List<Item> concaveHull(List<Item> in, double ratio, boolean holes, boolean together) {
		double r = Math.max(0, Math.min(1, ratio));
		if (together) {
			return single(concave(collect(in), r, holes), count(in.size()));
		}
		List<Item> out = new ArrayList<>();
		for (Item it : in) {
			Geometry h = concave(it.geometry(), r, holes);
			if (!h.isEmpty()) {
				out.add(new Item(h, copy(it.attributes()), it.source()));
			}
		}
		return out;
	}

	private static Geometry concave(Geometry g, double ratio, boolean holes) {
		if (g instanceof Polygonal || g instanceof GeometryCollection gc && allPolygonal(gc)) {
			Geometry polygons = g instanceof Polygonal ? g : union(parts(g));
			if (polygons instanceof Polygonal) {
				return ConcaveHullOfPolygons.concaveHullByLengthRatio(polygons, ratio, false, holes);
			}
		}
		return ConcaveHull.concaveHullByLengthRatio(g, ratio, holes);
	}

	/**
	 * A point of each feature (kind: 0 centroid, 1 point on the surface, 2 pole of
	 * inaccessibility: the centre of the largest inscribed circle, with its radius).
	 */
	static List<Item> points(List<Item> in, int kind, Progress p) {
		List<Item> out = new ArrayList<>();
		for (int i = 0; i < in.size(); i++) {
			if (stop(p, i, in.size())) {
				break;
			}
			Item it = in.get(i);
			Geometry g = it.geometry();
			Map<String, Object> a = copy(it.attributes());
			Geometry pt;
			if (kind == 2 && g instanceof Polygonal && g.getArea() > 0) {
				double tol = Math.max(Math.sqrt(g.getArea()) / 1000, 1e-9);
				MaximumInscribedCircle mic = new MaximumInscribedCircle(g, tol);
				pt = mic.getCenter();
				a.put("radius", mic.getRadiusLine().getLength());
			} else if (kind == 0) {
				pt = g.getCentroid();
			} else {
				pt = g.getInteriorPoint();
			}
			if (pt != null && !pt.isEmpty()) {
				out.add(new Item(pt, a, it.source()));
			}
		}
		return out;
	}

	/**
	 * The bounding shape of each feature or of all together (kind: 0 box, 1
	 * rotated rectangle of minimum area, 2 minimum circle), with width, height or
	 * diameter.
	 */
	static List<Item> bounds(List<Item> in, int kind, boolean together) {
		List<Item> src = together ? single(collect(in), count(in.size())) : in;
		List<Item> out = new ArrayList<>();
		for (Item it : src) {
			Geometry g = it.geometry();
			Map<String, Object> a = copy(it.attributes());
			Geometry b;
			if (kind == 2) {
				MinimumBoundingCircle c = new MinimumBoundingCircle(g);
				b = c.getCircle();
				a.put("diameter", 2 * c.getRadius());
			} else if (kind == 1) {
				b = MinimumAreaRectangle.getMinimumRectangle(g);
				if (b instanceof org.locationtech.jts.geom.Polygon poly) {
					Coordinate[] c = poly.getExteriorRing().getCoordinates();
					double l1 = c[0].distance(c[1]), l2 = c[1].distance(c[2]);
					a.put("length", Math.max(l1, l2));
					a.put("width", Math.min(l1, l2));
					/* The direction of the long side (degrees from north, clockwise, 0-180) */
					Coordinate s = l1 >= l2 ? c[0] : c[1], e = l1 >= l2 ? c[1] : c[2];
					double az = Math.toDegrees(Math.atan2(e.x - s.x, e.y - s.y));
					a.put("azimuth", ((az % 180) + 180) % 180);
				}
			} else {
				Envelope e = g.getEnvelopeInternal();
				b = FACTORY.toGeometry(e);
				a.put("width", e.getWidth());
				a.put("height", e.getHeight());
			}
			out.add(new Item(b, a, it.source()));
		}
		return out;
	}

	/** Valid geometries (GeometryFixer), with the attribute "repaired" (1 if changed). */
	static List<Item> repair(List<Item> in, Progress p) {
		List<Item> out = new ArrayList<>();
		for (int i = 0; i < in.size(); i++) {
			if (stop(p, i, in.size())) {
				break;
			}
			Item it = in.get(i);
			boolean valid = it.geometry().isValid();
			Geometry g = valid ? it.geometry() : GeometryFixer.fix(it.geometry());
			Map<String, Object> a = copy(it.attributes());
			a.put("repaired", valid ? 0L : 1L);
			if (!g.isEmpty()) {
				out.add(new Item(g, a, it.source()));
			}
		}
		return out;
	}

	/** Each part of multipart features as a feature of its own. */
	static List<Item> explode(List<Item> in) {
		List<Item> out = new ArrayList<>();
		for (Item it : in) {
			List<Geometry> ps = parts(it.geometry());
			for (int k = 0; k < ps.size(); k++) {
				Map<String, Object> a = copy(it.attributes());
				a.put("part", (long) k + 1);
				out.add(new Item(ps.get(k), a, it.source()));
			}
		}
		return out;
	}

	/** The area and perimeter of polygons, the length of lines as attributes (units of the coordinates). */
	static List<Item> measure(List<Item> in) {
		List<Item> out = new ArrayList<>();
		for (Item it : in) {
			Map<String, Object> a = copy(it.attributes());
			Geometry g = it.geometry();
			if (g.getDimension() == 2) {
				a.put("area_m2", g.getArea());
				a.put("area_ha", g.getArea() / 10000);
				a.put("perimeter_m", g.getLength());
				/* Compactness: 1 for a circle */
				a.put("compactness", g.getLength() > 0 ? 4 * Math.PI * g.getArea() / (g.getLength() * g.getLength()) : 0.0);
			} else if (g.getDimension() == 1) {
				a.put("length_m", g.getLength());
			}
			a.put("parts", (long) g.getNumGeometries());
			out.add(new Item(g, a, it.source()));
		}
		return out;
	}

	/** The measurements of the shape (the order of the flags of {@link #shape}). */
	static final String[] SHAPE_MEASURES = { "Solidity (area / convex hull)", "Width, diameter, elongation", "Core area (inside the edge distance)", "Holes (number, area)", "Centroid x, y",
			"Vertices", "Sinuosity (lines)", "Orientation (azimuth)" };

	/**
	 * Measurements of the shape of each feature as attributes (flags: see
	 * {@link #SHAPE_MEASURES}; core: the edge distance of the core area). Solidity:
	 * area / area of the convex hull (1: convex); min_width: the narrowest caliper
	 * width; max_diam: the longest distance between two points; elongation:
	 * max_diam / min_width; core_m2, core_pct: the area farther than the distance
	 * from the edge; holes, hole_m2; x, y: the centroid; vertices; sinuosity:
	 * length / distance of the ends (lines); azimuth: the direction of lines
	 * (start to end) or of the long axis of polygons (degrees from north, 0-180).
	 */
	static List<Item> shape(List<Item> in, boolean[] flags, double core, Progress p) {
		List<Item> out = new ArrayList<>();
		for (int i = 0; i < in.size(); i++) {
			if (stop(p, i, in.size())) {
				break;
			}
			Item it = in.get(i);
			Geometry g = it.geometry();
			Map<String, Object> a = copy(it.attributes());
			int dim = g.getDimension();
			if (flag(flags, 0) && dim == 2) {
				double hull = g.convexHull().getArea();
				a.put("solidity", hull > 0 ? g.getArea() / hull : null);
			}
			if (flag(flags, 1) && dim > 0) {
				double w = new org.locationtech.jts.algorithm.MinimumDiameter(g).getLength();
				double d = maxDiameter(g);
				a.put("min_width", w);
				a.put("max_diam", d);
				a.put("elongation", w > 0 ? d / w : null);
			}
			if (flag(flags, 2) && dim == 2) {
				double c = core > 0 ? g.buffer(-core).getArea() : g.getArea();
				a.put("core_m2", c);
				a.put("core_pct", g.getArea() > 0 ? 100 * c / g.getArea() : null);
			}
			if (flag(flags, 3) && dim == 2) {
				long n = 0;
				double area = 0;
				for (Geometry part : parts(g)) {
					if (part instanceof org.locationtech.jts.geom.Polygon poly) {
						n += poly.getNumInteriorRing();
						for (int k = 0; k < poly.getNumInteriorRing(); k++) {
							area += Math.abs(org.locationtech.jts.algorithm.Area.ofRingSigned(poly.getInteriorRingN(k).getCoordinateSequence()));
						}
					}
				}
				a.put("holes", n);
				a.put("hole_m2", area);
			}
			if (flag(flags, 4)) {
				Point c = dim == 2 ? g.getCentroid() : g.getCentroid();
				if (!c.isEmpty()) {
					a.put("x", c.getX());
					a.put("y", c.getY());
				}
			}
			if (flag(flags, 5)) {
				a.put("vertices", (long) g.getNumPoints());
			}
			if (flag(flags, 6) && dim == 1) {
				double chord = 0;
				for (Geometry part : parts(g)) {
					Coordinate[] c = part.getCoordinates();
					chord += c[0].distance(c[c.length - 1]);
				}
				a.put("sinuosity", chord > 0 ? g.getLength() / chord : null);
			}
			if (flag(flags, 7) && dim > 0) {
				Coordinate s0, e0;
				if (dim == 1) {
					Coordinate[] c = g.getCoordinates();
					s0 = c[0];
					e0 = c[c.length - 1];
				} else {
					Coordinate[] c = MinimumAreaRectangle.getMinimumRectangle(g).getCoordinates();
					boolean first = c.length > 2 && c[0].distance(c[1]) >= c[1].distance(c[2]);
					s0 = c.length > 2 ? (first ? c[0] : c[1]) : c[0];
					e0 = c.length > 2 ? (first ? c[1] : c[2]) : c[c.length - 1];
				}
				double az = Math.toDegrees(Math.atan2(e0.x - s0.x, e0.y - s0.y));
				a.put("azimuth", s0.equals2D(e0) ? null : ((az % 180) + 180) % 180);
			}
			out.add(new Item(g, a, it.source()));
		}
		return out;
	}

	private static boolean flag(boolean[] f, int i) {
		return f != null && i < f.length && f[i];
	}

	/* The longest distance between two points of the geometry (vertices of the convex hull) */
	static double maxDiameter(Geometry g) {
		Coordinate[] c = g.convexHull().getCoordinates();
		int n = c.length;
		if (n > 4000) {
			/* Many vertices: the diameter of the enclosing circle is an upper bound; the hull is sampled */
			Coordinate[] s = new Coordinate[4000];
			for (int i = 0; i < s.length; i++) {
				s[i] = c[(int) ((long) i * n / s.length)];
			}
			c = s;
			n = s.length;
		}
		double d = 0;
		for (int i = 0; i < n; i++) {
			for (int j = i + 1; j < n; j++) {
				d = Math.max(d, c[i].distance(c[j]));
			}
		}
		return d;
	}

	/**
	 * Overlap and distance of each feature of the first layer to the second:
	 * polygons: overlap_m2 and overlap_pct (share covered by the second layer),
	 * lines: inside_m and inside_pct (length inside polygons of the second), points:
	 * inside (1, 0); n_overlap (features of the second that overlap or touch),
	 * match_pct (share of the matching feature, the one with the largest common
	 * area, covered by the first), dist_m and near_id (the nearest feature of the
	 * second, 0 if touching), n_within (features within the distance); with shape:
	 * hausdorff and frechet (the largest deviation of the outline from the matching
	 * feature, e.g. of a digitized outline from a reference).
	 */
	static List<Item> overlapDistance(List<Item> a, List<Item> second, double within, String nameField, boolean shape, Progress p) {
		/* null: the other features of the same layer */
		boolean same = second == null;
		List<Item> b = same ? a : second;
		STRtree tb = index(b);
		List<Item> out = new ArrayList<>();
		if (b.isEmpty() || same && a.size() < 2) {
			return out;
		}
		org.locationtech.jts.index.strtree.ItemDistance dist = (x, y) -> {
			int kx = (Integer) x.getItem(), ky = (Integer) y.getItem();
			if (same && (kx == -1 - ky || ky == -1 - kx)) {
				return Double.MAX_VALUE;
			}
			return geometry(kx, b, a).distance(geometry(ky, b, a));
		};
		for (int i = 0; i < a.size(); i++) {
			if (stop(p, i, a.size())) {
				break;
			}
			Item ia = a.get(i);
			Geometry g = ia.geometry();
			Map<String, Object> at = copy(ia.attributes());
			List<Integer> touching = new ArrayList<>(matches(g, tb, b, Relation.INTERSECTS, 0));
			if (same) {
				touching.remove(Integer.valueOf(i));
			}
			/* The covered part of the feature by the polygons of the second layer */
			List<Geometry> polys = new ArrayList<>();
			int best = -1;
			double bestArea = -1;
			for (int j : touching) {
				Geometry gb = b.get(j).geometry();
				if (gb.getDimension() == 2) {
					polys.add(gb);
				}
				double s = g.getDimension() == 2 && gb.getDimension() == 2 ? OverlayNGRobust.overlay(g, gb, OverlayNG.INTERSECTION).getArea() : 0;
				if (s > bestArea) {
					bestArea = s;
					best = j;
				}
			}
			Geometry covered = polys.isEmpty() ? null : keep(OverlayNGRobust.overlay(g, union(polys), OverlayNG.INTERSECTION), g.getDimension());
			if (g.getDimension() == 2) {
				double c = covered == null ? 0 : covered.getArea();
				at.put("overlap_m2", c);
				at.put("overlap_pct", g.getArea() > 0 ? 100 * c / g.getArea() : null);
			} else if (g.getDimension() == 1) {
				double c = covered == null ? 0 : covered.getLength();
				at.put("inside_m", c);
				at.put("inside_pct", g.getLength() > 0 ? 100 * c / g.getLength() : null);
			} else {
				at.put("inside", covered != null && !covered.isEmpty() ? 1L : 0L);
			}
			at.put("n_overlap", (long) touching.size());
			if (best >= 0 && bestArea > 0) {
				double ab = b.get(best).geometry().getArea();
				at.put("match_pct", ab > 0 ? 100 * bestArea / ab : null);
			} else {
				at.put("match_pct", null);
			}
			/* The nearest feature */
			int near;
			double d;
			if (!touching.isEmpty()) {
				near = best >= 0 ? best : touching.get(0);
				d = 0;
			} else {
				near = (Integer) tb.nearestNeighbour(g.getEnvelopeInternal(), -1 - i, dist);
				d = g.distance(b.get(near).geometry());
			}
			at.put("dist_m", d);
			Object id = nameField != null ? b.get(near).attributes().get(nameField) : null;
			at.put("near_id", id != null ? String.valueOf(id) : String.valueOf(near + 1));
			int nw = within > 0 ? matches(g, tb, b, Relation.DISTANCE, within).size() - (same ? 1 : 0) : touching.size();
			at.put("n_within", (long) nw);
			if (shape) {
				Geometry m = b.get(near).geometry();
				at.put("hausdorff", org.locationtech.jts.algorithm.distance.DiscreteHausdorffDistance.distance(outline(g), outline(m), 0.1));
				Geometry lg = outline(g), lm = outline(m);
				at.put("frechet", lg.getNumPoints() <= 5000 && lm.getNumPoints() <= 5000 && lg.getNumGeometries() == 1 && lm.getNumGeometries() == 1
						? org.locationtech.jts.algorithm.distance.DiscreteFrechetDistance.distance(lg, lm)
						: null);
			}
			out.add(new Item(g, at, ia.source()));
		}
		return out;
	}

	/* The outline of polygons (their boundary), else the geometry */
	private static Geometry outline(Geometry g) {
		return g.getDimension() == 2 ? g.getBoundary() : g;
	}

	/* ------------------------------ two layers ----------------------------- */

	/** The operations of overlays. */
	enum Overlay {
		INTERSECTION, UNION, DIFFERENCE, CLIP, SYMDIFFERENCE
	}

	/**
	 * The overlay of two layers. Intersection: the common areas with the
	 * attributes of both; union: all pieces of both with the attributes of both
	 * (empty where a layer has none); difference: the first layer without the
	 * second; clip: the first inside the second (its attributes only); symmetric
	 * difference: the pieces of each layer outside the other.
	 */
	static List<Item> overlay(List<Item> a, List<Item> b, Overlay op, Progress p) {
		STRtree tb = index(b);
		List<Item> out = new ArrayList<>();
		for (int i = 0; i < a.size(); i++) {
			if (stop(p, i, a.size() + (op == Overlay.UNION || op == Overlay.SYMDIFFERENCE ? b.size() : 0))) {
				return out;
			}
			Item ia = a.get(i);
			Geometry ga = ia.geometry();
			List<Integer> near = candidates(tb, ga.getEnvelopeInternal());
			switch (op) {
			case INTERSECTION, UNION -> {
				for (int j : near) {
					Item ib = b.get(j);
					if (!ga.intersects(ib.geometry())) {
						continue;
					}
					Geometry x = keep(OverlayNGRobust.overlay(ga, ib.geometry(), OverlayNG.INTERSECTION), Math.min(ga.getDimension(), ib.geometry().getDimension()));
					if (!x.isEmpty()) {
						out.add(new Item(x, merge(ia.attributes(), ib.attributes()), ia.source()));
					}
				}
				if (op == Overlay.UNION) {
					Geometry rest = minus(ga, near, b);
					if (!rest.isEmpty()) {
						out.add(new Item(rest, merge(ia.attributes(), null), ia.source()));
					}
				}
			}
			case DIFFERENCE, SYMDIFFERENCE -> {
				Geometry rest = minus(ga, near, b);
				if (!rest.isEmpty()) {
					out.add(new Item(rest, op == Overlay.SYMDIFFERENCE ? merge(ia.attributes(), null) : copy(ia.attributes()), ia.source()));
				}
			}
			case CLIP -> {
				List<Geometry> gs = new ArrayList<>();
				for (int j : near) {
					if (ga.intersects(b.get(j).geometry())) {
						gs.add(b.get(j).geometry());
					}
				}
				if (!gs.isEmpty()) {
					Geometry x = keep(OverlayNGRobust.overlay(ga, union(gs), OverlayNG.INTERSECTION), ga.getDimension());
					if (!x.isEmpty()) {
						out.add(new Item(x, copy(ia.attributes()), ia.source()));
					}
				}
			}
			}
		}
		if (op == Overlay.UNION || op == Overlay.SYMDIFFERENCE) {
			STRtree ta = index(a);
			Map<String, Object> empty = new LinkedHashMap<>();
			for (String k : keys(a)) {
				empty.put(k, null);
			}
			for (int j = 0; j < b.size(); j++) {
				if (stop(p, a.size() + j, a.size() + b.size())) {
					break;
				}
				Item ib = b.get(j);
				Geometry rest = minus(ib.geometry(), candidates(ta, ib.geometry().getEnvelopeInternal()), a);
				if (!rest.isEmpty()) {
					out.add(new Item(rest, merge(empty, ib.attributes()), -1));
				}
			}
		}
		return out;
	}

	/* The geometry without the listed features of the layer (same dimension) */
	private static Geometry minus(Geometry g, List<Integer> near, List<Item> layer) {
		List<Geometry> gs = new ArrayList<>();
		for (int j : near) {
			if (g.intersects(layer.get(j).geometry())) {
				gs.add(layer.get(j).geometry());
			}
		}
		if (gs.isEmpty()) {
			return g;
		}
		return keep(OverlayNGRobust.overlay(g, union(gs), OverlayNG.DIFFERENCE), g.getDimension());
	}

	/* ------------------------------ relations ------------------------------ */

	/** The indices of the features of the first layer with the relation to any feature of the second. */
	static List<Integer> select(List<Item> a, List<Item> b, Relation rel, double distance, Progress p) {
		STRtree tb = index(b);
		List<Integer> out = new ArrayList<>();
		for (int i = 0; i < a.size(); i++) {
			if (stop(p, i, a.size())) {
				break;
			}
			boolean match = !matches(a.get(i).geometry(), tb, b, rel, distance).isEmpty();
			if (rel == Relation.DISJOINT ? !anyContact(a.get(i).geometry(), tb, b) : match) {
				out.add(i);
			}
		}
		return out;
	}

	/**
	 * The features of the first layer with the attributes of a matching feature of
	 * the second (polygons: the one with the largest common area, else the
	 * nearest), the number of matches (join_count) and statistics of a numeric
	 * field of the matches (null: none); without a match only if keepAll.
	 */
	static List<Item> join(List<Item> a, List<Item> b, Relation rel, double distance, String statField, boolean keepAll, Progress p) {
		STRtree tb = index(b);
		List<String> bKeys = keys(b);
		List<Item> out = new ArrayList<>();
		for (int i = 0; i < a.size(); i++) {
			if (stop(p, i, a.size())) {
				break;
			}
			Item ia = a.get(i);
			Geometry ga = ia.geometry();
			List<Integer> m = rel == Relation.DISJOINT ? List.of() : matches(ga, tb, b, rel, distance);
			if (m.isEmpty() && !keepAll) {
				continue;
			}
			/* The best match */
			int best = -1;
			double score = -1;
			for (int j : m) {
				Geometry gb = b.get(j).geometry();
				double s = ga.getDimension() == 2 && gb.getDimension() == 2 ? OverlayNGRobust.overlay(ga, gb, OverlayNG.INTERSECTION).getArea() : -ga.distance(gb);
				if (best < 0 || s > score) {
					best = j;
					score = s;
				}
			}
			Map<String, Object> at;
			if (best >= 0) {
				at = merge(ia.attributes(), b.get(best).attributes());
			} else {
				Map<String, Object> empty = new LinkedHashMap<>();
				for (String k : bKeys) {
					empty.put(k, null);
				}
				at = merge(ia.attributes(), empty);
			}
			at.put("join_count", (long) m.size());
			if (statField != null) {
				double sum = 0, min = Double.NaN, max = Double.NaN;
				int n = 0;
				for (int j : m) {
					Double v = number(b.get(j).attributes().get(statField));
					if (v != null) {
						sum += v;
						min = n == 0 ? v : Math.min(min, v);
						max = n == 0 ? v : Math.max(max, v);
						n++;
					}
				}
				String f = statField.length() > 20 ? statField.substring(0, 20) : statField;
				at.put(f + "_sum", n > 0 ? sum : null);
				at.put(f + "_mean", n > 0 ? sum / n : null);
				at.put(f + "_min", n > 0 ? min : null);
				at.put(f + "_max", n > 0 ? max : null);
			}
			out.add(new Item(ga, at, ia.source()));
		}
		return out;
	}

	/**
	 * The distance of each feature of the first layer to the nearest feature of
	 * the second (null: the nearest other feature of the same layer), with the
	 * name or number of that feature (nn_dist, nn_id); lines: the connecting lines
	 * instead of the features; skipTouching: touching and overlapping features
	 * (distance 0) are no neighbours, the nearest separate feature is found.
	 */
	static List<Item> nearest(List<Item> a, List<Item> b, String nameField, boolean lines, boolean skipTouching, Progress p) {
		boolean same = b == null;
		List<Item> target = same ? a : b;
		if (target.isEmpty() || same && a.size() < 2) {
			return new ArrayList<>();
		}
		STRtree t = index(target);
		/*
		 * The distance of the query (item -1 - i: a feature of the first layer) to a
		 * feature of the tree; the feature itself and skipped ones are infinitely far
		 * (the envelope distances of the search stay lower bounds)
		 */
		org.locationtech.jts.index.strtree.ItemDistance dist = (x, y) -> {
			int kx = (Integer) x.getItem(), ky = (Integer) y.getItem();
			if (same && (kx == -1 - ky || ky == -1 - kx)) {
				return Double.MAX_VALUE;
			}
			double v = geometry(kx, target, a).distance(geometry(ky, target, a));
			return skipTouching && v == 0 ? Double.MAX_VALUE : v;
		};
		List<Item> out = new ArrayList<>();
		for (int i = 0; i < a.size(); i++) {
			if (stop(p, i, a.size())) {
				break;
			}
			Geometry g = a.get(i).geometry();
			Object nn = t.nearestNeighbour(g.getEnvelopeInternal(), -1 - i, dist);
			if (nn == null) {
				continue;
			}
			int best = (Integer) nn;
			double d = g.distance(target.get(best).geometry());
			if (same && best == i || skipTouching && d == 0) {
				/* No other (separate) feature */
				continue;
			}
			Map<String, Object> at = copy(a.get(i).attributes());
			at.put("nn_dist", d);
			Object id = nameField != null ? target.get(best).attributes().get(nameField) : null;
			at.put("nn_id", id != null ? String.valueOf(id) : String.valueOf(best + 1));
			Geometry geom = g;
			if (lines) {
				Coordinate[] c = DistanceOp.nearestPoints(g, target.get(best).geometry());
				geom = FACTORY.createLineString(c);
			}
			out.add(new Item(geom, at, a.get(i).source()));
		}
		return out;
	}

	private static Geometry geometry(Object item, List<Item> target, List<Item> a) {
		int k = (Integer) item;
		return k >= 0 ? target.get(k).geometry() : a.get(-1 - k).geometry();
	}

	/* The indices of the features of the layer with the relation to the geometry */
	private static List<Integer> matches(Geometry g, STRtree t, List<Item> layer, Relation rel, double distance) {
		Envelope e = new Envelope(g.getEnvelopeInternal());
		if (rel == Relation.DISTANCE) {
			e.expandBy(distance);
		}
		List<Integer> near = candidates(t, e);
		List<Integer> out = new ArrayList<>();
		if (near.isEmpty()) {
			return out;
		}
		PreparedGeometry pg = PreparedGeometryFactory.prepare(g);
		for (int j : near) {
			Geometry o = layer.get(j).geometry();
			boolean m = switch (rel) {
			case INTERSECTS -> pg.intersects(o);
			case WITHIN -> pg.within(o);
			case CONTAINS -> pg.contains(o);
			case TOUCHES -> pg.touches(o);
			case CROSSES -> pg.crosses(o);
			case OVERLAPS -> pg.overlaps(o);
			case DISTANCE -> g.isWithinDistance(o, distance);
			case DISJOINT -> false;
			};
			if (m) {
				out.add(j);
			}
		}
		return out;
	}

	private static boolean anyContact(Geometry g, STRtree t, List<Item> layer) {
		return !matches(g, t, layer, Relation.INTERSECTS, 0).isEmpty();
	}

	/* ---------------------------- constructions ---------------------------- */

	/**
	 * Voronoi (Thiessen) polygons of the points of the features (the attributes
	 * of the nearest feature), clipped to the clip geometry (null: the extent of
	 * the points with a margin of 10 %).
	 */
	static List<Item> voronoi(List<Item> in, Geometry clip) {
		Map<Coordinate, Integer> site = new HashMap<>();
		List<Coordinate> coords = new ArrayList<>();
		for (int i = 0; i < in.size(); i++) {
			for (Coordinate c : sitePoints(in.get(i).geometry())) {
				if (site.putIfAbsent(new Coordinate(c.x, c.y), i) == null) {
					coords.add(new Coordinate(c.x, c.y));
				}
			}
		}
		List<Item> out = new ArrayList<>();
		if (coords.size() < 2) {
			return out;
		}
		VoronoiDiagramBuilder vb = new VoronoiDiagramBuilder();
		vb.setSites(coords);
		Envelope env = new Envelope();
		for (Coordinate c : coords) {
			env.expandToInclude(c);
		}
		if (clip != null) {
			env.expandToInclude(clip.getEnvelopeInternal());
		}
		double m = Math.max(env.getWidth(), env.getHeight()) * 0.1;
		env.expandBy(m > 0 ? m : 1);
		vb.setClipEnvelope(env);
		Geometry cells = vb.getDiagram(FACTORY);
		Geometry clipTo = clip != null ? clip : FACTORY.toGeometry(env);
		PreparedGeometry pc = PreparedGeometryFactory.prepare(clipTo);
		for (int k = 0; k < cells.getNumGeometries(); k++) {
			Geometry cell = cells.getGeometryN(k);
			Integer i = cell.getUserData() instanceof Coordinate c ? site.get(new Coordinate(c.x, c.y)) : null;
			Geometry x = pc.containsProperly(cell) ? cell : keep(OverlayNGRobust.overlay(cell, clipTo, OverlayNG.INTERSECTION), 2);
			if (x.isEmpty()) {
				continue;
			}
			x.setUserData(null);
			out.add(new Item(x, i == null ? new LinkedHashMap<>() : copy(in.get(i).attributes()), i == null ? -1 : i));
		}
		return out;
	}

	/** Delaunay triangles of the points of the features, with the side lengths (longest, shortest). */
	static List<Item> delaunay(List<Item> in) {
		List<Coordinate> coords = new ArrayList<>();
		for (Item it : in) {
			coords.addAll(sitePoints(it.geometry()));
		}
		List<Item> out = new ArrayList<>();
		if (coords.size() < 3) {
			return out;
		}
		DelaunayTriangulationBuilder db = new DelaunayTriangulationBuilder();
		db.setSites(coords);
		Geometry tris = db.getTriangles(FACTORY);
		for (int k = 0; k < tris.getNumGeometries(); k++) {
			Geometry t = tris.getGeometryN(k);
			Coordinate[] c = t.getCoordinates();
			double s1 = c[0].distance(c[1]), s2 = c[1].distance(c[2]), s3 = c[2].distance(c[0]);
			Map<String, Object> a = new LinkedHashMap<>();
			a.put("longest", Math.max(s1, Math.max(s2, s3)));
			a.put("shortest", Math.min(s1, Math.min(s2, s3)));
			a.put("area_m2", t.getArea());
			out.add(new Item(t, a, -1));
		}
		return out;
	}

	/**
	 * A grid of squares or hexagons (size: the side of the squares, the distance
	 * between the centres of the hexagons) over the extent of the features; mode 0
	 * all cells of the extent, 1 the cells touching the features, 2 the cells
	 * clipped to the features.
	 */
	static List<Item> grid(List<Item> in, Envelope extent, double size, boolean hexagons, int mode, Progress p) {
		List<Item> out = new ArrayList<>();
		if (size <= 0 || extent == null || extent.isNull()) {
			return out;
		}
		Geometry area = mode > 0 && !in.isEmpty() ? union(geometries(in)) : null;
		PreparedGeometry pa = area == null ? null : PreparedGeometryFactory.prepare(area);
		List<Geometry> cells = new ArrayList<>();
		List<long[]> rc = new ArrayList<>();
		if (hexagons) {
			double s = size / Math.sqrt(3), dy = 1.5 * s;
			long rows = (long) Math.ceil((extent.getHeight() + 2 * s) / dy) + 1;
			long cols = (long) Math.ceil(extent.getWidth() / size) + 2;
			check(rows * cols);
			for (long r = 0; r < rows; r++) {
				double cy = extent.getMinY() + r * dy;
				double off = (r % 2 == 1) ? size / 2 : 0;
				for (long c = 0; c < cols; c++) {
					double cx = extent.getMinX() + c * size + off - size / 2;
					Coordinate[] pts = new Coordinate[7];
					for (int k = 0; k < 6; k++) {
						double ang = Math.toRadians(60 * k + 30);
						pts[k] = new Coordinate(cx + s * Math.cos(ang), cy + s * Math.sin(ang));
					}
					pts[6] = pts[0];
					cells.add(FACTORY.createPolygon(pts));
					rc.add(new long[] { r + 1, c + 1 });
				}
			}
		} else {
			long cols = Math.max(1, (long) Math.ceil(extent.getWidth() / size)), rows = Math.max(1, (long) Math.ceil(extent.getHeight() / size));
			check(rows * cols);
			for (long r = 0; r < rows; r++) {
				for (long c = 0; c < cols; c++) {
					double x = extent.getMinX() + c * size, y = extent.getMaxY() - (r + 1) * size;
					cells.add(FACTORY.toGeometry(new Envelope(x, x + size, y, y + size)));
					rc.add(new long[] { r + 1, c + 1 });
				}
			}
		}
		for (int k = 0; k < cells.size(); k++) {
			if (stop(p, k, cells.size())) {
				break;
			}
			Geometry cell = cells.get(k);
			if (pa != null && !pa.intersects(cell)) {
				continue;
			}
			if (pa == null && !cell.getEnvelopeInternal().intersects(extent)) {
				continue;
			}
			Geometry g = mode == 2 && !pa.containsProperly(cell) ? keep(OverlayNGRobust.overlay(cell, area, OverlayNG.INTERSECTION), 2) : cell;
			if (g.isEmpty()) {
				continue;
			}
			Map<String, Object> a = new LinkedHashMap<>();
			a.put("cell", (long) out.size() + 1);
			a.put("row", rc.get(k)[0]);
			a.put("col", rc.get(k)[1]);
			out.add(new Item(g, a, -1));
		}
		return out;
	}

	private static void check(long cells) {
		if (cells > 5_000_000) {
			throw new IllegalArgumentException("The grid would have " + cells + " cells; please use a larger cell size.");
		}
	}

	/**
	 * Random points in the polygons: the number per feature, or per hectare
	 * (density true; coordinates in metres), at least minDistance apart.
	 */
	static List<Item> randomPoints(List<Item> in, double value, boolean density, double minDistance, long seed, Progress p) {
		Random rnd = new Random(seed);
		List<Item> out = new ArrayList<>();
		for (int i = 0; i < in.size(); i++) {
			if (stop(p, i, in.size())) {
				break;
			}
			Item it = in.get(i);
			Geometry g = it.geometry();
			if (g.getDimension() != 2 || g.getArea() <= 0) {
				continue;
			}
			int n = (int) Math.round(density ? value * g.getArea() / 10000 : value);
			IndexedPointInAreaLocator loc = new IndexedPointInAreaLocator(g);
			Envelope e = g.getEnvelopeInternal();
			List<Coordinate> pts = new ArrayList<>();
			/* Give up after many failed tries (the minimum distance leaves no room) */
			long tries = 0, max = 1000L * Math.max(n, 1);
			while (pts.size() < n && tries++ < max) {
				Coordinate c = new Coordinate(e.getMinX() + rnd.nextDouble() * e.getWidth(), e.getMinY() + rnd.nextDouble() * e.getHeight());
				if (loc.locate(c) != Location.INTERIOR) {
					continue;
				}
				boolean ok = true;
				if (minDistance > 0) {
					for (Coordinate q : pts) {
						if (q.distance(c) < minDistance) {
							ok = false;
							break;
						}
					}
				}
				if (ok) {
					pts.add(c);
				}
			}
			for (int k = 0; k < pts.size(); k++) {
				Map<String, Object> a = copy(it.attributes());
				a.put("point", (long) k + 1);
				out.add(new Item(FACTORY.createPoint(pts.get(k)), a, it.source()));
			}
		}
		return out;
	}

	/** Points along the lines (polygons: their boundary) at the spacing, with the distance from the start. */
	static List<Item> pointsAlong(List<Item> in, double spacing, boolean ends) {
		List<Item> out = new ArrayList<>();
		if (spacing <= 0) {
			return out;
		}
		for (Item it : in) {
			Geometry g = it.geometry().getDimension() == 2 ? it.geometry().getBoundary() : it.geometry();
			if (g.getDimension() != 1) {
				continue;
			}
			for (Geometry part : parts(g)) {
				LengthIndexedLine line = new LengthIndexedLine(part);
				double len = part.getLength();
				List<Double> at = new ArrayList<>();
				for (double d = 0; d <= len + 1e-9; d += spacing) {
					at.add(Math.min(d, len));
				}
				if (ends && (at.isEmpty() || len - at.get(at.size() - 1) > 1e-9)) {
					at.add(len);
				}
				for (double d : at) {
					Map<String, Object> a = copy(it.attributes());
					a.put("distance", d);
					out.add(new Item(FACTORY.createPoint(line.extractPoint(d)), a, it.source()));
				}
				if (out.size() > 5_000_000) {
					throw new IllegalArgumentException("More than 5 million points; please use a larger spacing.");
				}
			}
		}
		return out;
	}

	/* -------------------------------- helpers ------------------------------ */

	/** The union of geometries (robust, of the same dimension as the highest). */
	static Geometry union(Collection<Geometry> gs) {
		if (gs.isEmpty()) {
			return FACTORY.createGeometryCollection();
		}
		int dim = 0;
		for (Geometry g : gs) {
			dim = Math.max(dim, g.getDimension());
		}
		return keep(OverlayNGRobust.union(gs), dim);
	}

	/** The components of the given dimension (e.g., the polygons of an intersection of polygons, without touching lines). */
	static Geometry keep(Geometry g, int dim) {
		if (g.getDimension() == dim && !(g instanceof GeometryCollection && g.getClass() == GeometryCollection.class)) {
			return g;
		}
		List<Geometry> l = new ArrayList<>();
		for (Geometry part : parts(g)) {
			if (part.getDimension() == dim && !part.isEmpty()) {
				l.add(part);
			}
		}
		return l.isEmpty() ? FACTORY.createGeometryCollection() : FACTORY.buildGeometry(l);
	}

	/** The single parts of a geometry (recursively). */
	static List<Geometry> parts(Geometry g) {
		List<Geometry> l = new ArrayList<>();
		if (g instanceof GeometryCollection) {
			for (int i = 0; i < g.getNumGeometries(); i++) {
				l.addAll(parts(g.getGeometryN(i)));
			}
		} else if (!g.isEmpty()) {
			l.add(g);
		}
		return l;
	}

	private static boolean allPolygonal(GeometryCollection gc) {
		for (Geometry p : parts(gc)) {
			if (!(p instanceof Polygonal)) {
				return false;
			}
		}
		return gc.getNumGeometries() > 0;
	}

	/* The points of the features for Voronoi and Delaunay (vertices of lines and polygons) */
	private static List<Coordinate> sitePoints(Geometry g) {
		List<Coordinate> l = new ArrayList<>();
		if (g instanceof Point pt) {
			l.add(pt.getCoordinate());
		} else if (g.getDimension() == 0) {
			for (Coordinate c : g.getCoordinates()) {
				l.add(c);
			}
		} else {
			/* Lines and polygons: their centroid (one site per feature) */
			Point c = g.getDimension() == 2 ? g.getInteriorPoint() : g.getCentroid();
			if (!c.isEmpty()) {
				l.add(c.getCoordinate());
			}
		}
		return l;
	}

	static List<Geometry> geometries(List<Item> in) {
		List<Geometry> l = new ArrayList<>(in.size());
		for (Item it : in) {
			l.add(it.geometry());
		}
		return l;
	}

	private static Geometry collect(List<Item> in) {
		return FACTORY.buildGeometry(geometries(in));
	}

	private static List<Item> single(Geometry g, Map<String, Object> a) {
		List<Item> l = new ArrayList<>();
		if (g != null && !g.isEmpty()) {
			l.add(new Item(g, a, -1));
		}
		return l;
	}

	private static Map<String, Object> count(int n) {
		Map<String, Object> a = new LinkedHashMap<>();
		a.put("count", (long) n);
		return a;
	}

	private static STRtree index(List<Item> layer) {
		STRtree t = new STRtree();
		for (int i = 0; i < layer.size(); i++) {
			t.insert(layer.get(i).geometry().getEnvelopeInternal(), i);
		}
		t.build();
		return t;
	}

	@SuppressWarnings("unchecked")
	private static List<Integer> candidates(STRtree t, Envelope e) {
		List<Integer> l = new ArrayList<>((List<Integer>) t.query(e));
		java.util.Collections.sort(l);
		return l;
	}

	/* All attribute names of a layer in their order */
	private static List<String> keys(List<Item> layer) {
		java.util.LinkedHashSet<String> s = new java.util.LinkedHashSet<>();
		for (Item it : layer) {
			s.addAll(it.attributes().keySet());
		}
		return new ArrayList<>(s);
	}

	/* The attributes of both features; a name of the second which is used by the first gets "_2" */
	private static Map<String, Object> merge(Map<String, Object> a, Map<String, Object> b) {
		Map<String, Object> m = copy(a);
		if (b != null) {
			for (Map.Entry<String, Object> e : b.entrySet()) {
				String k = e.getKey();
				while (m.containsKey(k)) {
					k = k + "_2";
				}
				m.put(k, e.getValue());
			}
		}
		return m;
	}

	private static Map<String, Object> copy(Map<String, Object> a) {
		return a == null ? new LinkedHashMap<>() : new LinkedHashMap<>(a);
	}

	static Double number(Object v) {
		if (v instanceof Number n) {
			return n.doubleValue();
		}
		if (v instanceof String s && !s.isBlank()) {
			try {
				return Double.parseDouble(s.trim());
			} catch (NumberFormatException e) {
				return null;
			}
		}
		return null;
	}

	private static boolean stop(Progress p, int done, int total) {
		if (p == null) {
			return false;
		}
		if ((done & 63) == 0) {
			p.worked(done, total);
		}
		return p.cancelled();
	}
}
