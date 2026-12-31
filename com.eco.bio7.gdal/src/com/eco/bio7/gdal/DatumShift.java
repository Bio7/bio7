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
package com.eco.bio7.gdal;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.eco.bio7.gdal.internal.GdalNative;

/**
 * Checks and corrections of datum transformations to WGS84.
 * <ul>
 * <li>The plate motion of regional frames (ETRS89, NAD83, GDA2020, NZGD2000,
 * ...): they move with a tectonic plate, WGS84 (ITRF2020) not. By default PROJ
 * takes most of them as equal to WGS84 (about 0.5 to 2 m off today);
 * {@link #plateMotion(SpatialReference, double, double)} gives the shift to the
 * exact position at the current date.</li>
 * <li>Approximate transformations: {@link #check(String, String, double[])}
 * asks PROJ which transformation is used, whether it ignores the datums
 * ("ballpark", up to several hundred metres off) and which datum grids of a
 * more exact one are missing.</li>
 * </ul>
 */
public final class DatumShift {

	/** A datum grid of PROJ (file name, download address, package). */
	public record Grid(String name, String url, String packageName) {
	}

	/**
	 * The transformation of PROJ for an area: the one used (with the installed
	 * grids), its accuracy (m, -1 if unknown), whether it ignores the datums, the
	 * most exact one and the grids it needs which are missing.
	 */
	public record Check(String used, double usedAccuracy, boolean ballpark, String best, double bestAccuracy, List<Grid> missing) {
		/** True if the most exact transformation is used. */
		public boolean exact() {
			return !ballpark && missing.isEmpty();
		}
	}

	/* Regional frames for the plate motion in two steps (e.g. DHDN by ETRS89): EPSG code, lon/lat box */
	private record Frame(int code, double west, double south, double east, double north) {
		boolean contains(double lon, double lat) {
			boolean inLon = west <= east ? lon >= west && lon <= east : lon >= west || lon <= east;
			return inLon && lat >= south && lat <= north;
		}
	}

	private static final List<Frame> FRAMES = List.of(new Frame(4258, -16.1, 32.9, 40.2, 84.2), // ETRS89
			new Frame(6318, -172.6, 14.9, -63.0, 74.8), // NAD83(2011)
			new Frame(7844, 93.4, -60.6, 173.4, -8.5), // GDA2020
			new Frame(4167, 160.6, -55.9, -171.2, -25.9)); // NZGD2000

	/* A plate motion larger than this is no plate motion (a wrong transformation) */
	private static final double MAX_SHIFT = 3;

	private DatumShift() {
	}

	/** The current date as decimal year (e.g. 2026.997), the epoch of positions measured today. */
	public static double epochNow() {
		LocalDate now = LocalDate.now();
		return now.getYear() + (now.getDayOfYear() - 0.5) / now.lengthOfYear();
	}

	/** True if the system is based on WGS84 or an ITRF (global frames, no plate motion). */
	public static boolean isGlobal(SpatialReference srs) {
		String d = datum(srs);
		return d.contains("wgs 1984") || d.contains("wgs 84") || d.contains("world geodetic system 1984") || d.contains("international terrestrial reference frame")
				|| d.matches(".*\\bitrf.*");
	}

	private static String datum(SpatialReference srs) {
		try (SpatialReference g = srs.geographic()) {
			String d = g != null ? g.datum() : srs.datum();
			return d.replace('_', ' ').toLowerCase(Locale.ROOT);
		}
	}

	/**
	 * The plate motion of a regional frame at a point: the shift (degrees of
	 * longitude, latitude) to add to the default transformation into WGS84
	 * (EPSG:4326) to get the position in ITRF2020 at the current date (which
	 * WGS84 (G2296) follows within a few cm). The transformation of PROJ to
	 * ITRF2020 is used directly or by a regional frame (e.g. DHDN by ETRS89).
	 * About 1 cm accurate; the shift is constant over a map (it changes by less
	 * than 1 mm per 100 km).
	 *
	 * @param x the coordinates of the point in the system
	 * @return null without shift: global frames (WGS84, ITRF), no transformation
	 *         known to PROJ (e.g. SIRGAS, JGD), or GDAL before 3.4
	 */
	public static double[] plateMotion(SpatialReference srs, double x, double y) {
		if (srs == null || isGlobal(srs)) {
			return null;
		}
		double epoch = epochNow();
		/*
		 * In the geographic system of the frame (the projection inverted, no datum
		 * change): GDAL finds no time-dependent transformation for a point of a
		 * projected system
		 */
		try (SpatialReference wgs = SpatialReference.fromEpsg(4326); SpatialReference itrf = SpatialReference.fromEpsg(9990); SpatialReference s = base(srs)) {
			if (s == null) {
				return null;
			}
			if (srs.isProjected()) {
				try (SpatialReference base = srs.geographic(); CoordinateTransform inv = srs.transformTo(base)) {
					double[] g = inv.transform(x, y);
					x = g[0];
					y = g[1];
				}
			}
			/* The time of the positions as fourth coordinate (as cs2cs): epochs of the systems give other results in GDAL */
			if (Gdal.native_().OCTTransform4D == null) {
				return null;
			}
			double[] def;
			try (CoordinateTransform ct = s.transformTo(wgs)) {
				def = ct.transform(x, y);
			}
			double[] exact = null;
			try (CoordinateTransform ct = s.transformTo(itrf, false, 0)) {
				if (ct != null) {
					exact = ct.transform(x, y, epoch);
				}
			}
			if (exact == null) {
				String own = datum(s);
				for (Frame f : FRAMES) {
					if (!f.contains(def[0], def[1])) {
						continue;
					}
					try (SpatialReference c = SpatialReference.fromEpsg(f.code())) {
						if (datum(c).equals(own)) {
							continue;
						}
						try (CoordinateTransform toFrame = s.transformTo(c, false, 0); CoordinateTransform toItrf = toFrame == null ? null : c.transformTo(itrf, false, 0)) {
							if (toItrf != null) {
								double[] p = toFrame.transform(x, y);
								exact = toItrf.transform(p[0], p[1], epoch);
								break;
							}
						}
					}
				}
			}
			if (exact == null) {
				return null;
			}
			double dLon = exact[0] - def[0], dLat = exact[1] - def[1];
			double metres = Math.hypot(dLat * 111_200, dLon * 111_320 * Math.cos(Math.toRadians(def[1])));
			return metres > MAX_SHIFT || metres < 0.001 || Double.isNaN(metres) ? null : new double[] { dLon, dLat };
		} catch (GdalException e) {
			return null;
		}
	}

	/*
	 * The geographic system of a system, from the EPSG database if it has a code:
	 * a clone of GDAL may lose the realisations of a datum ensemble (ETRS89: PROJ
	 * then transforms another realisation to ITRF2020, about 0.3 m off)
	 */
	private static SpatialReference base(SpatialReference srs) {
		SpatialReference g = srs.geographic();
		if (g == null) {
			return null;
		}
		String a = g.authority();
		if (a != null && a.startsWith("EPSG:")) {
			try {
				SpatialReference e = SpatialReference.fromEpsg(Integer.parseInt(a.substring(5)));
				g.close();
				return e;
			} catch (NumberFormatException | GdalException e) {
				/* The clone */
			}
		}
		return g;
	}

	/** The box (west, south, east, north in degrees) of a dataset with a geotransform, null if unknown. */
	public static double[] lonLatBox(GdalDataset ds) {
		double[] b = ds.bounds();
		String wkt = ds.projection();
		if (b == null || wkt == null || wkt.isBlank()) {
			return null;
		}
		try (SpatialReference s = SpatialReference.fromWkt(wkt); SpatialReference wgs = SpatialReference.fromEpsg(4326); CoordinateTransform ct = s.transformTo(wgs)) {
			double[] xs = { b[0], b[2], b[0], b[2], (b[0] + b[2]) / 2 }, ys = { b[1], b[1], b[3], b[3], (b[1] + b[3]) / 2 };
			ct.transform(xs, ys);
			double w = Double.MAX_VALUE, so = Double.MAX_VALUE, e = -Double.MAX_VALUE, n = -Double.MAX_VALUE;
			for (int i = 0; i < xs.length; i++) {
				w = Math.min(w, xs[i]);
				e = Math.max(e, xs[i]);
				so = Math.min(so, ys[i]);
				n = Math.max(n, ys[i]);
			}
			return new double[] { w, so, e, n };
		} catch (GdalException e) {
			return null;
		}
	}

	/**
	 * Asks PROJ about the transformation between two systems (WKT, "EPSG:25832",
	 * ...) in an area (west, south, east, north in degrees; null: the whole area
	 * of the systems).
	 *
	 * @return null if PROJ can't be asked (its functions not found)
	 */
	public static Check check(String source, String target, double[] box) {
		Proj p = Proj.get();
		if (p == null || source == null || target == null || source.isBlank() || target.isBlank()) {
			return null;
		}
		try (Arena a = Arena.ofConfined()) {
			MemorySegment ctx = (MemorySegment) p.contextCreate.invokeExact();
			if (GdalNative.isNull(ctx)) {
				return null;
			}
			try {
				if (p.logLevel != null) {
					int unused = (int) p.logLevel.invokeExact(ctx, 0);
				}
				List<String> paths = Gdal.projPaths;
				if (paths != null && p.searchPaths != null) {
					MemorySegment arr = a.allocate(ADDRESS, paths.size());
					for (int i = 0; i < paths.size(); i++) {
						arr.setAtIndex(ADDRESS, i, GdalNative.cstring(a, paths.get(i)));
					}
					p.searchPaths.invokeExact(ctx, paths.size(), arr);
				}
				if (p.enableNetwork != null) {
					int unused = (int) p.enableNetwork.invokeExact(ctx, Gdal.projNetwork ? 1 : 0);
				}
				MemorySegment src = (MemorySegment) p.create.invokeExact(ctx, GdalNative.cstring(a, source));
				MemorySegment dst = (MemorySegment) p.create.invokeExact(ctx, GdalNative.cstring(a, target));
				try {
					if (GdalNative.isNull(src) || GdalNative.isNull(dst)) {
						return null;
					}
					Op used = first(p, a, ctx, src, dst, box, 1);
					Op best = first(p, a, ctx, src, dst, box, 2);
					if (used == null) {
						return null;
					}
					if (best == null) {
						best = used;
					}
					List<Grid> missing = new ArrayList<>();
					if (!best.name().equals(used.name())) {
						for (GridUse g : best.grids()) {
							if (!g.available()) {
								missing.add(g.grid());
							}
						}
					}
					return new Check(used.name(), used.accuracy(), used.ballpark(), best.name(), best.accuracy(), missing);
				} finally {
					p.destroy(src);
					p.destroy(dst);
				}
			} finally {
				p.contextDestroy.invokeExact(ctx);
			}
		} catch (Throwable t) {
			return null;
		}
	}

	/**
	 * A warning for the user if the transformation between the systems in the
	 * area is not the most exact one, null if it is (or if PROJ can't be asked).
	 *
	 * @param gridFolder the folder of the user for datum grids (named in the
	 *                   text), may be null
	 */
	public static String warning(String source, String target, double[] box, String gridFolder) {
		Check c = check(source, target, box);
		if (c == null || c.exact()) {
			return null;
		}
		String from = label(source), to = label(target);
		if (c.ballpark() && c.missing().isEmpty()) {
			return "PROJ knows no datum transformation from " + from + " to " + to
					+ " (a 'ballpark' transformation takes the datums as equal): positions can be off by up to several hundred metres.";
		}
		StringBuilder sb = new StringBuilder("The exact datum transformation from " + from + " to " + to + " needs ");
		List<String> names = c.missing().stream().map(Grid::name).toList();
		sb.append(names.size() == 1 ? "the datum grid " : "the datum grids ").append(String.join(", ", names)).append(" of PROJ, which ")
				.append(names.size() == 1 ? "is" : "are").append(" not installed.\n\nUsed now: ").append(c.used()).append(" (").append(accuracy(c.usedAccuracy(), c.ballpark()))
				.append(")\nExact: ").append(c.best()).append(" (").append(accuracy(c.bestAccuracy(), false)).append(")\n\n")
				.append("Activate the download of missing datum grids in the GDAL preferences");
		Grid g = c.missing().get(0);
		if (g.url() != null && !g.url().isBlank()) {
			sb.append(", or save ").append(g.url());
			if (gridFolder != null) {
				sb.append(" into ").append(gridFolder);
			}
		}
		return sb.append('.').toString();
	}

	private static String accuracy(double a, boolean ballpark) {
		if (ballpark) {
			return "datums taken as equal, up to several hundred metres";
		}
		return a < 0 ? "accuracy unknown" : String.format(Locale.ROOT, "about %s m", a >= 1 ? String.format(Locale.ROOT, "%.0f", a) : String.format(Locale.ROOT, "%.2f", a));
	}

	private static String label(String definition) {
		String d = definition.strip();
		if (d.length() < 40) {
			return d;
		}
		try (SpatialReference s = SpatialReference.fromUserInput(d)) {
			String a = s.authority(), n = s.name();
			return n.isEmpty() ? a != null ? a : "the system" : a != null ? n + " (" + a + ")" : n;
		} catch (GdalException e) {
			return "the system";
		}
	}

	/* An operation of PROJ: name, accuracy, ballpark, its grids */
	private record Op(String name, double accuracy, boolean ballpark, List<GridUse> grids) {
	}

	private record GridUse(Grid grid, boolean available) {
	}

	/* The first (best ranked) operation; availability 1: the installed grids (as used), 2: all grids */
	private static Op first(Proj p, Arena a, MemorySegment ctx, MemorySegment src, MemorySegment dst, double[] box, int availability) throws Throwable {
		MemorySegment f = (MemorySegment) p.factoryCreate.invokeExact(ctx, MemorySegment.NULL);
		if (GdalNative.isNull(f)) {
			return null;
		}
		try {
			p.gridUse.invokeExact(ctx, f, availability);
			/* Partial intersection: the operations of a part of the area too */
			p.spatial.invokeExact(ctx, f, 1);
			if (box != null && p.area != null) {
				p.area.invokeExact(ctx, f, box[0], box[1], box[2], box[3]);
			}
			MemorySegment list = (MemorySegment) p.operations.invokeExact(ctx, src, dst, f);
			if (GdalNative.isNull(list)) {
				return null;
			}
			try {
				int n = (int) p.listCount.invokeExact(list);
				if (n == 0) {
					return null;
				}
				MemorySegment op = (MemorySegment) p.listGet.invokeExact(ctx, list, 0);
				try {
					String name = GdalNative.string((MemorySegment) p.name.invokeExact(op));
					double acc = (double) p.accuracy.invokeExact(ctx, op);
					boolean ballpark = (int) p.ballpark.invokeExact(ctx, op) != 0;
					List<GridUse> grids = new ArrayList<>();
					int count = (int) p.gridCount.invokeExact(ctx, op);
					for (int i = 0; i < count; i++) {
						MemorySegment shortName = a.allocate(ADDRESS), full = a.allocate(ADDRESS), pkg = a.allocate(ADDRESS), url = a.allocate(ADDRESS);
						MemorySegment direct = a.allocate(JAVA_INT), open = a.allocate(JAVA_INT), avail = a.allocate(JAVA_INT);
						int ok = (int) p.grid.invokeExact(ctx, op, i, shortName, full, pkg, url, direct, open, avail);
						if (ok != 0) {
							grids.add(new GridUse(new Grid(str(shortName), str(url), str(pkg)), avail.get(JAVA_INT, 0) != 0));
						}
					}
					return new Op(name == null ? "?" : name, acc, ballpark, grids);
				} finally {
					p.destroy(op);
				}
			} finally {
				p.listDestroy.invokeExact(list);
			}
		} finally {
			p.factoryDestroy.invokeExact(f);
		}
	}

	private static String str(MemorySegment out) {
		MemorySegment s = out.get(GdalNative.C_POINTER, 0);
		return GdalNative.string(s);
	}

	/* The functions of PROJ used here (PROJ 6 and later) */
	private static final class Proj {
		private static Proj instance;
		private static boolean tried;

		MethodHandle contextCreate, contextDestroy, searchPaths, enableNetwork, logLevel, create, destroy, factoryCreate, factoryDestroy, gridUse, spatial, area,
				operations, listCount, listGet, listDestroy, name, accuracy, ballpark, gridCount, grid;

		static synchronized Proj get() {
			if (!tried) {
				tried = true;
				try {
					instance = load(Gdal.native_());
				} catch (RuntimeException e) {
					instance = null;
				}
			}
			return instance;
		}

		private static Proj load(GdalNative g) {
			Proj p = new Proj();
			p.contextCreate = g.proj("proj_context_create", FunctionDescriptor.of(ADDRESS));
			p.contextDestroy = g.proj("proj_context_destroy", FunctionDescriptor.ofVoid(ADDRESS));
			p.searchPaths = g.proj("proj_context_set_search_paths", FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, ADDRESS));
			p.enableNetwork = g.proj("proj_context_set_enable_network", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
			p.logLevel = g.proj("proj_log_level", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
			p.create = g.proj("proj_create", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
			p.destroy = g.proj("proj_destroy", FunctionDescriptor.of(ADDRESS, ADDRESS));
			p.factoryCreate = g.proj("proj_create_operation_factory_context", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
			p.factoryDestroy = g.proj("proj_operation_factory_context_destroy", FunctionDescriptor.ofVoid(ADDRESS));
			p.gridUse = g.proj("proj_operation_factory_context_set_grid_availability_use", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_INT));
			p.spatial = g.proj("proj_operation_factory_context_set_spatial_criterion", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_INT));
			p.area = g.proj("proj_operation_factory_context_set_area_of_interest",
					FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE));
			p.operations = g.proj("proj_create_operations", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
			p.listCount = g.proj("proj_list_get_count", FunctionDescriptor.of(JAVA_INT, ADDRESS));
			p.listGet = g.proj("proj_list_get", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_INT));
			p.listDestroy = g.proj("proj_list_destroy", FunctionDescriptor.ofVoid(ADDRESS));
			p.name = g.proj("proj_get_name", FunctionDescriptor.of(GdalNative.C_POINTER, ADDRESS));
			p.accuracy = g.proj("proj_coordoperation_get_accuracy", FunctionDescriptor.of(JAVA_DOUBLE, ADDRESS, ADDRESS));
			p.ballpark = g.proj("proj_coordoperation_has_ballpark_transformation", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
			p.gridCount = g.proj("proj_coordoperation_get_grid_used_count", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
			p.grid = g.proj("proj_coordoperation_get_grid_used",
					FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
			MethodHandle[] all = { p.contextCreate, p.contextDestroy, p.create, p.destroy, p.factoryCreate, p.factoryDestroy, p.gridUse, p.spatial, p.operations,
					p.listCount, p.listGet, p.listDestroy, p.name, p.accuracy, p.ballpark, p.gridCount, p.grid };
			for (MethodHandle h : all) {
				if (h == null) {
					return null;
				}
			}
			return p;
		}

		void destroy(MemorySegment pj) throws Throwable {
			if (!GdalNative.isNull(pj)) {
				MemorySegment unused = (MemorySegment) destroy.invokeExact(pj);
			}
		}
	}
}
