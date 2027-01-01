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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.locationtech.jts.geom.CoordinateSequence;
import org.locationtech.jts.geom.CoordinateSequenceFilter;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Lineal;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.Polygonal;
import org.locationtech.jts.geom.Puntal;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.io.WKTWriter;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Feature;
import com.eco.bio7.gdal.FieldType;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GeometryType;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.VectorLayer;
import com.eco.bio7.gdal.ui.GdalActivation;
import com.eco.bio7.geo.GeoGeometryOps.Item;
import com.eco.bio7.geo.GeoGeometryOps.Overlay;
import com.eco.bio7.geo.GeoGeometryOps.Relation;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;

/**
 * The geometry operations of the Geometry view with JTS on ROIs of the current
 * georeferenced image or on vector files (buffer, dissolve, simplify, hulls,
 * overlays, select by location, spatial join, nearest neighbour, Voronoi,
 * Delaunay, grids, sampling points): reading the layers, the computation (also
 * for the preview of the view) and the results as a new ROI layer and/or a
 * vector file. Computed in the coordinate system of the image (or of the first
 * file); geographic coordinates are converted to the UTM zone of the data for
 * the computation, so distances and areas are metres.
 */
final class GeoGeometry {

	static final int LAYER = 0, OVERLAY = 1, RELATION = 2, BUILD = 3;

	static final String[] CATEGORIES = { "Layer", "Overlay", "Relations", "Construct" };

	static final String[][] OPS = { //
			{ "Buffer", "Dissolve", "Simplify", "Convex Hull", "Concave Hull", "Point (Centroid, Inside, Pole)", "Bounding Shape", "Repair Invalid Geometries", "Multipart to Single Parts",
					"Area and Length", "Shape Measurements" },
			{ "Intersection", "Union", "Difference (Erase)", "Clip", "Symmetric Difference" }, //
			{ "Select by Location", "Spatial Join", "Nearest Neighbour", "Overlap and Distance" }, //
			{ "Voronoi Polygons", "Delaunay Triangles", "Grid", "Random Points", "Points along Lines" } };

	/* The sources of an input: the selection, a ROI layer, a file, the extent of the image, the same layer; -1 none */
	static final int SELECTION = 0, ROI_LAYER = 1, FILE = 2, IMAGE = 3, SAME = 4, NONE = -1;

	/* The results */
	static final int TO_ROIS = 0, TO_FILE = 1, TO_BOTH = 2;

	/* More ROIs are slow in the ROI Manager */
	private static final int MAX_ROIS = 200_000;

	private GeoGeometry() {
	}

	/* An input layer: ROIs (roiIndex: the ROI Manager index of each feature, -1 for the selection of the image) or a file */
	record Input(List<Item> items, List<Integer> roiIndex, boolean rois, String name) {
	}

	/**
	 * The options of an operation: the sources of the first and second input with
	 * the ROI layer or the file, the numbers, choices, checks and text of the
	 * operation (see the parameters of the Geometry view), the result, the output
	 * file and the name of the new layer (empty: the operation).
	 */
	record Options(int category, int op, int[] src, String[] layer, String[] file, double d1, double d2, double d3, int c1, int c2, int c3, boolean b1, boolean b2, String text, int result,
			String output, String name) {
	}

	/* The result in the coordinate system of the image (or the first file) */
	record Outcome(List<Item> items, List<Integer> selected, Input first, String note, String utm, String targetWkt, int[] remeasure) {
	}

	/** The second layer: overlays and relations; the clip layer of Voronoi and grids. */
	static boolean needsSecond(int category, int op) {
		return category == OVERLAY || category == RELATION || category == BUILD && (op == 0 || op == 2);
	}

	/** A problem of the options, else null. */
	static String check(Options o, boolean geo) {
		boolean roiIn = o.src()[0] == SELECTION || o.src()[0] == ROI_LAYER || o.src()[0] == IMAGE || o.src()[1] == SELECTION || o.src()[1] == ROI_LAYER;
		if (!geo && (roiIn || o.result() != TO_FILE)) {
			return "ROIs need a georeferenced image (open a raster with GDAL or a new georeferenced image); with vector files choose a file as input and result.";
		}
		if (o.src()[0] == NONE || o.src()[0] == SAME) {
			return "Please choose the input.";
		}
		if (needsSecond(o.category(), o.op()) && o.category() != BUILD && o.src()[1] == NONE) {
			return "Please choose the second layer.";
		}
		if (o.src()[1] == SAME && !(o.category() == RELATION && o.op() >= 2)) {
			return "\"The same layer\" is only for the nearest neighbour and overlap and distance; please choose a second layer.";
		}
		if (sameSource(o) && (o.category() == OVERLAY || o.category() == RELATION && o.op() < 2)) {
			return "The input and the second layer are the same; please choose another second layer.";
		}
		if (o.src()[0] == IMAGE && !(o.category() == BUILD && o.op() == 2)) {
			return "The extent of the image is only an input of the grid.";
		}
		for (int k = 0; k < 2; k++) {
			if (o.src()[k] == FILE && (o.file()[k] == null || !Files.isRegularFile(Path.of(o.file()[k])))) {
				return "Please choose the " + (k == 0 ? "" : "second ") + "vector file.";
			}
		}
		return null;
	}

	/** True if the second input is the first one (the same selection, layer or file): compared within the layer. */
	static boolean sameSource(Options o) {
		return o.src()[1] == SAME || o.src()[0] == o.src()[1] && (o.src()[0] == SELECTION || o.src()[0] == ROI_LAYER || o.src()[0] == FILE)
				&& java.util.Objects.equals(o.layer()[0], o.layer()[1]) && java.util.Objects.equals(o.file()[0], o.file()[1]);
	}

	/** A problem of the output, else null. */
	static String checkOutput(Options o) {
		if (o.result() != TO_ROIS && o.output().isBlank()) {
			return "Please choose the output file.";
		}
		if (o.result() != TO_ROIS && driver(Path.of(o.output())) == null) {
			return "The output file needs the extension .gpkg, .geojson, .shp or .fgb.";
		}
		return null;
	}

	/** The ROI inputs (read on the display thread); null for the file inputs. */
	static Input[] roiInputs(ImagePlus imp, Options o) {
		Input[] rois = new Input[2];
		for (int k = 0; k < 2; k++) {
			if (o.src()[k] == SELECTION || o.src()[k] == ROI_LAYER) {
				rois[k] = rois(imp, o.src()[k] == ROI_LAYER ? o.layer()[k] : null);
			}
		}
		return rois;
	}

	/**
	 * Reads the file inputs, computes the operation (geographic coordinates in
	 * their UTM zone) and returns the result in the coordinate system of the image
	 * (or of the first file). For the preview and the job of Apply.
	 */
	static Outcome execute(Options o, Input[] rois, ImagePlus imp, GeoGeometryOps.Progress p) {
		boolean geo = imp != null && GeoReference.of(imp) != null;
		double[] gt = geo ? GdalExport.geoTransform(imp) : null;
		String targetWkt = geo ? GdalExport.projection(imp) : null;
		List<AutoCloseable> closing = new ArrayList<>();
		try {
			if (targetWkt == null) {
				for (int k = 0; k < 2 && targetWkt == null; k++) {
					if (o.src()[k] == FILE) {
						targetWkt = fileWkt(o.file()[k]);
					}
				}
			}
			SpatialReference target = targetWkt == null ? null : SpatialReference.fromWkt(targetWkt);
			if (target != null) {
				closing.add(target);
			}
			Input[] in = new Input[2];
			for (int k = 0; k < 2; k++) {
				in[k] = rois[k] != null ? rois[k] : o.src()[k] == FILE ? file(o.file()[k], target) : null;
			}
			if (o.src()[0] == IMAGE) {
				/* The extent of the image as a polygon */
				double w = imp.getWidth(), h = imp.getHeight();
				Envelope e = new Envelope(gt[0], gt[0] + w * gt[1] + h * gt[2], gt[3], gt[3] + w * gt[4] + h * gt[5]);
				List<Item> l = new ArrayList<>();
				l.add(new Item(GeoGeometryOps.FACTORY.toGeometry(e), new LinkedHashMap<>(), -1));
				in[0] = new Input(l, List.of(-1), false, imp.getShortTitle());
			}
			if (in[0] == null || in[0].items().isEmpty()) {
				throw new IllegalArgumentException("The input has no features with a geometry.");
			}
			if (needsSecond(o.category(), o.op()) && o.category() != BUILD && o.src()[1] != SAME && (in[1] == null || in[1].items().isEmpty())) {
				throw new IllegalArgumentException("The second layer has no features with a geometry.");
			}
			Input first = in[0];
			/* Geographic coordinates: computed in the UTM zone of the data */
			CoordinateTransform back = null;
			String utm = null;
			if (target != null && target.isGeographic()) {
				Envelope e = new Envelope();
				for (Item it : in[0].items()) {
					e.expandToInclude(it.geometry().getEnvelopeInternal());
				}
				double lon = e.centre().x, lat = e.centre().y;
				int zone = (int) Math.floor((lon + 180) / 6) % 60 + 1;
				utm = "UTM zone " + zone + (lat >= 0 ? "N" : "S");
				SpatialReference work = SpatialReference.fromEpsg((lat >= 0 ? 32600 : 32700) + zone);
				closing.add(work);
				CoordinateTransform to = target.transformTo(work);
				back = work.transformTo(target);
				closing.add(to);
				closing.add(back);
				for (int k = 0; k < 2; k++) {
					if (in[k] != null) {
						in[k] = new Input(transform(in[k].items(), to), in[k].roiIndex(), in[k].rois(), in[k].name());
					}
				}
			}
			Result r = compute(o, in, p);
			List<Item> out = r.items();
			int[] remeasure = stale(out, in[0]);
			if (back != null && out != null && o.category() == LAYER && o.op() == 10) {
				/* The centroid in the coordinates of the result (not of the UTM zone) */
				for (Item it : out) {
					if (it.attributes().get("x") instanceof Double x && it.attributes().get("y") instanceof Double y) {
						double[] c = back.transform(x, y);
						it.attributes().put("x", c[0]);
						it.attributes().put("y", c[1]);
					}
				}
			}
			if (back != null && out != null) {
				out = transform(out, back);
			}
			return new Outcome(out, r.selected(), first, r.note(), utm, targetWkt, remeasure);
		} finally {
			for (AutoCloseable c : closing) {
				try {
					c.close();
				} catch (Exception e) {
					/* Closed */
				}
			}
		}
	}

	/**
	 * Applies the operation in a job: Select by Location with ROIs as input and
	 * ROIs as result selects the matching ROIs, else the result is a new ROI layer
	 * and/or a vector file. done runs on the display thread afterwards.
	 */
	static void apply(Shell shell, ImagePlus imp, Options o, Input[] rois, Runnable done) {
		String name = "Geometry: " + OPS[o.category()][o.op()];
		double[] gt = imp != null && GeoReference.of(imp) != null ? GdalExport.geoTransform(imp) : null;
		Job job = new Job(name) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask(name, 1000);
				try {
					GeoGeometryOps.Progress p = new GeoGeometryOps.Progress() {
						int last;

						@Override
						public void worked(int d, int total) {
							int w = total > 0 ? (int) (900L * d / total) : 0;
							if (w > last) {
								monitor.worked(w - last);
								last = w;
							}
							monitor.subTask(d + " of " + total);
						}

						@Override
						public boolean cancelled() {
							return monitor.isCanceled();
						}
					};
					Outcome r = execute(o, rois, imp, p);
					if (monitor.isCanceled()) {
						return Status.CANCEL_STATUS;
					}
					List<Item> out = r.items();
					String layer = o.name().isBlank() ? layerName(o) : o.name();
					StringBuilder msg = new StringBuilder();
					if (r.selected() != null && r.first().rois() && o.result() == TO_ROIS) {
						List<Integer> sel = r.selected();
						int[] idx = new int[sel.size()];
						for (int i = 0; i < idx.length; i++) {
							idx[i] = r.first().roiIndex().get(sel.get(i));
						}
						Display.getDefault().syncExec(() -> {
							RoiManager rm = RoiManager.getInstance2();
							if (rm != null) {
								rm.deselect();
								if (idx.length > 0 && idx[0] >= 0) {
									rm.setSelectedIndexes(idx);
								}
							}
						});
						msg.append(idx.length).append(" of ").append(r.first().items().size()).append(" features selected in the ROI Manager.");
					} else {
						if (out == null) {
							out = new ArrayList<>();
							for (int i : r.selected()) {
								out.add(r.first().items().get(i));
							}
						}
						msg.append(out.size()).append(out.size() == 1 ? " feature" : " features");
						if (out.isEmpty()) {
							msg.append(" (nothing to write).");
						} else {
							if (o.result() != TO_ROIS) {
								monitor.subTask("Writing " + o.output());
								write(Path.of(o.output()), layer, out, r.targetWkt());
								msg.append(" written to ").append(o.output()).append(" (layer ").append(layer).append(")");
							}
							if (o.result() != TO_FILE) {
								if (out.size() > MAX_ROIS) {
									msg.append(o.result() == TO_BOTH ? "; " : " ").append("too many for the ROI Manager (more than ").append(MAX_ROIS).append("): please write a vector file");
								} else {
									List<Item> fin = out;
									int[] again = r.remeasure();
									Display.getDefault().syncExec(() -> addRois(imp, gt, fin, layer, again));
									msg.append(o.result() == TO_BOTH ? " and" : "").append(" added to the ROI Manager (layer ").append(layer).append(")");
								}
							}
							msg.append('.');
						}
					}
					if (r.note() != null) {
						msg.append(' ').append(r.note());
					}
					if (r.utm() != null) {
						msg.append(" Computed in ").append(r.utm()).append('.');
					}
					System.out.println(name + ": " + msg);
				} catch (Exception | LinkageError | OutOfMemoryError e) {
					String m = e.getMessage() == null ? e.toString() : e.getMessage();
					Display.getDefault().asyncExec(() -> MessageDialog.openError(shell, name, m));
				} finally {
					monitor.done();
					if (done != null) {
						Display.getDefault().asyncExec(done);
					}
				}
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/* The features of the result, or the selected indices of the first layer (Select by Location), and a note */
	private record Result(List<Item> items, List<Integer> selected, String note) {
	}

	private static Result compute(Options o, Input[] in, GeoGeometryOps.Progress p) {
		List<Item> a = in[0].items(), b = in[1] == null ? null : in[1].items();
		String note = null;
		/* Invalid geometries are repaired for the overlays (else they can fail) */
		if (o.category() == OVERLAY || o.category() == LAYER && (o.op() == 1 || o.op() == 0 && (o.c3() == 1 || o.b1()))) {
			int[] n = new int[1];
			a = valid(a, n);
			if (b != null) {
				b = valid(b, n);
			}
			if (n[0] > 0) {
				note = n[0] + (n[0] == 1 ? " invalid geometry was" : " invalid geometries were") + " repaired before the operation.";
			}
		}
		switch (o.category()) {
		case LAYER -> {
			boolean together = o.c3() == 1;
			return switch (o.op()) {
			case 0 -> new Result(GeoGeometryOps.buffer(a, o.d1(), (int) Math.max(1, o.d2()), o.c1(), together, o.b1(), p), null, note);
			case 1 -> new Result(GeoGeometryOps.dissolve(a, o.text().isBlank() ? null : o.text(), p), null, note);
			case 2 -> {
				int m = Math.max(0, Math.min(o.c2(), 2));
				if (m == 2 && !GeoGeometryOps.isCoverage(a)) {
					throw new IllegalArgumentException("The polygons overlap or have invalid borders (no coverage); please use another simplification or repair the layer.");
				}
				yield new Result(GeoGeometryOps.simplify(a, o.d1(), m, p), null, note);
			}
			case 3 -> new Result(GeoGeometryOps.convexHull(a, together), null, note);
			case 4 -> new Result(GeoGeometryOps.concaveHull(a, o.d3(), o.b1(), together), null, note);
			case 5 -> new Result(GeoGeometryOps.points(a, o.c2(), p), null, note);
			case 6 -> new Result(GeoGeometryOps.bounds(a, o.c2(), together), null, note);
			case 7 -> new Result(GeoGeometryOps.repair(a, p), null, note);
			case 8 -> new Result(GeoGeometryOps.explode(a), null, note);
			case 10 -> new Result(GeoGeometryOps.shape(a, flags(o.text(), GeoGeometryOps.SHAPE_MEASURES.length), o.d1(), p), null, note);
			default -> new Result(GeoGeometryOps.measure(a), null, note);
			};
		}
		case OVERLAY -> {
			return new Result(GeoGeometryOps.overlay(a, b, Overlay.values()[o.op()], p), null, note);
		}
		case RELATION -> {
			Relation rel = Relation.values()[o.c1()];
			switch (o.op()) {
			case 0 -> {
				List<Integer> sel = GeoGeometryOps.select(a, b, rel, o.d1(), p);
				if (o.b1()) {
					Set<Integer> s = new HashSet<>(sel);
					List<Integer> inv = new ArrayList<>();
					for (int i = 0; i < a.size(); i++) {
						if (!s.contains(i)) {
							inv.add(i);
						}
					}
					sel = inv;
				}
				return new Result(null, sel, note);
			}
			case 1 -> {
				String f = o.text().isBlank() ? null : o.text();
				if (f != null && !hasAttribute(b, f)) {
					throw new IllegalArgumentException("The second layer has no attribute " + f + ".");
				}
				return new Result(GeoGeometryOps.join(a, b, rel, o.d1(), f, o.b2(), p), null, note);
			}
			case 3 -> {
				List<Item> second = sameSource(o) ? null : b;
				return new Result(GeoGeometryOps.overlapDistance(a, second, o.d1(), hasAttribute(second == null ? a : b, "name") ? "name" : null, o.b1(), p), null, note);
			}
			default -> {
				List<Item> target = sameSource(o) ? null : b;
				String nameField = hasAttribute(target == null ? a : target, "name") ? "name" : null;
				return new Result(GeoGeometryOps.nearest(a, target, nameField, o.b2(), o.b1(), p), null, note);
			}
			}
		}
		default -> {
			Geometry clip = b == null || b.isEmpty() ? null : GeoGeometryOps.union(GeoGeometryOps.geometries(valid(b, new int[1])));
			return switch (o.op()) {
			case 0 -> new Result(GeoGeometryOps.voronoi(a, clip), null, note);
			case 1 -> new Result(GeoGeometryOps.delaunay(a), null, note);
			case 2 -> {
				Envelope e = new Envelope();
				for (Item it : a) {
					e.expandToInclude(it.geometry().getEnvelopeInternal());
				}
				if (clip != null) {
					e = e.intersection(clip.getEnvelopeInternal());
				}
				List<Item> cells = GeoGeometryOps.grid(a, e, o.d1(), o.c1() == 1, o.c2(), p);
				if (clip != null) {
					cells = GeoGeometryOps.overlay(cells, List.of(new Item(clip, new LinkedHashMap<>(), -1)), Overlay.CLIP, p);
				}
				yield new Result(cells, null, note);
			}
			case 3 -> {
				long seed;
				try {
					seed = Long.parseLong(o.text().trim());
				} catch (NumberFormatException e) {
					seed = 1;
				}
				yield new Result(GeoGeometryOps.randomPoints(valid(a, new int[1]), o.d2(), o.c3() == 1, o.d3(), seed, p), null, note);
			}
			default -> new Result(GeoGeometryOps.pointsAlong(a, o.d1(), o.b1()), null, note);
			};
		}
		}
	}

	/* Checked items as a text of 1 and 0 (missing: checked) */
	static boolean[] flags(String s, int n) {
		boolean[] f = new boolean[n];
		for (int i = 0; i < n; i++) {
			f[i] = s == null || i >= s.length() || s.charAt(i) != '0';
		}
		return f;
	}

	private static List<Item> valid(List<Item> l, int[] repaired) {
		List<Item> out = new ArrayList<>(l.size());
		for (Item it : l) {
			if (it.geometry().isValid()) {
				out.add(it);
			} else {
				repaired[0]++;
				out.add(new Item(org.locationtech.jts.geom.util.GeometryFixer.fix(it.geometry()), it.attributes(), it.source()));
			}
		}
		return out;
	}

	private static boolean hasAttribute(List<Item> l, String f) {
		for (Item it : l) {
			if (it.attributes().containsKey(f)) {
				return true;
			}
		}
		return false;
	}

	static String layerName(Options o) {
		String op = OPS[o.category()][o.op()];
		int i = op.indexOf(" (");
		String n = (i > 0 ? op.substring(0, i) : op).toLowerCase(Locale.ROOT);
		if (o.category() == LAYER && o.op() == 0) {
			n = (o.b1() ? "ring " : "buffer ") + new java.math.BigDecimal(o.d1()).stripTrailingZeros().toPlainString() + " m";
		}
		return n;
	}

	/* ------------------------------ input ------------------------------ */

	/* The ROIs of the current image: the selection of the ROI Manager (else all, else the selection of the image) or of a layer */
	static Input rois(ImagePlus imp, String layer) {
		List<Roi> l = new ArrayList<>();
		List<Integer> idx = new ArrayList<>();
		RoiManager rm = RoiManager.getInstance2();
		if (rm != null && rm.getCount() > 0) {
			Roi[] all = rm.getRoisAsArray();
			int[] sel = rm.getSelectedIndexes();
			if (layer != null) {
				for (int i = 0; i < all.length; i++) {
					if (layer.equals(GeoLayersView.layerOf(all[i]))) {
						l.add(all[i]);
						idx.add(i);
					}
				}
			} else if (sel.length > 0 && sel.length < all.length) {
				for (int i : sel) {
					l.add(all[i]);
					idx.add(i);
				}
			} else {
				for (int i = 0; i < all.length; i++) {
					l.add(all[i]);
					idx.add(i);
				}
			}
		} else if (layer == null && imp.getRoi() != null) {
			l.add(imp.getRoi());
			idx.add(-1);
		}
		/* ROIs of another grid converted to this image (same order) */
		l = RoiGrid.onImage(l, imp);
		double[] gt = GdalExport.geoTransform(imp);
		WKTReader reader = new WKTReader();
		List<Item> items = new ArrayList<>();
		List<Integer> index = new ArrayList<>();
		for (int i = 0; i < l.size(); i++) {
			Roi r = l.get(i);
			GdalExport.Item gi = GdalExport.item(r, gt);
			if (gi == null) {
				continue;
			}
			Geometry g;
			try {
				g = reader.read(gi.wkt());
			} catch (org.locationtech.jts.io.ParseException e) {
				continue;
			}
			/* A single point as a point, a single line as a line, a single polygon as a polygon */
			if (g.getNumGeometries() == 1) {
				g = g.getGeometryN(0);
			}
			Map<String, Object> a = new LinkedHashMap<>();
			if (r.getName() != null && !r.getName().isBlank()) {
				a.put("name", r.getName());
			}
			for (Map.Entry<String, String> e : GdalExport.attributes(r).entrySet()) {
				if (!e.getKey().equals(GeoAttachments.ORIGIN)) {
					a.put(e.getKey(), e.getValue());
				}
			}
			items.add(new Item(g, a, items.size()));
			index.add(idx.get(i));
		}
		return new Input(items, index, true, imp.getShortTitle());
	}

	/* The features of all layers of a vector file, reprojected to the target system */
	private static Input file(String path, SpatialReference target) {
		WKTReader reader = new WKTReader();
		List<Item> items = new ArrayList<>();
		Path f = Path.of(path);
		try (GdalDataset ds = Gdal.openVector(path)) {
			for (VectorLayer layer : ds.layers()) {
				if (GeoGpx.skipLayer(f, layer.name()) || GeoLayerStyle.isStylesTable(layer.name())) {
					continue;
				}
				SpatialReference from = layer.spatialReference();
				CoordinateTransform ct = from != null && target != null ? from.transformTo(target) : null;
				try {
					for (Feature ft : layer.features()) {
						if (ft.wkt() == null || ft.wkt().isBlank()) {
							continue;
						}
						Geometry g;
						try {
							g = reader.read(ft.wkt());
						} catch (org.locationtech.jts.io.ParseException e) {
							continue;
						}
						if (g.isEmpty()) {
							continue;
						}
						if (ct != null) {
							g = transform(g, ct);
						}
						Map<String, Object> a = new LinkedHashMap<>();
						for (Map.Entry<String, Object> e : ft.attributes().entrySet()) {
							if (!(e.getValue() instanceof byte[])) {
								a.put(e.getKey(), e.getValue());
							}
						}
						items.add(new Item(g, a, items.size()));
					}
				} finally {
					if (ct != null) {
						ct.close();
					}
				}
			}
		}
		return new Input(items, List.of(), false, f.getFileName().toString());
	}

	/* The coordinate system of the first layer of a vector file */
	private static String fileWkt(String path) {
		try (GdalDataset ds = Gdal.openVector(path)) {
			for (VectorLayer layer : ds.layers()) {
				SpatialReference s = layer.spatialReference();
				if (s != null) {
					return s.toWkt();
				}
			}
		}
		return null;
	}

	private static List<Item> transform(List<Item> l, CoordinateTransform ct) {
		List<Item> out = new ArrayList<>(l.size());
		for (Item it : l) {
			out.add(new Item(transform(it.geometry(), ct), it.attributes(), it.source()));
		}
		return out;
	}

	/* A copy of the geometry with transformed coordinates (each coordinate sequence at once) */
	static Geometry transform(Geometry g, CoordinateTransform ct) {
		Geometry c = g.copy();
		c.apply(new CoordinateSequenceFilter() {
			@Override
			public void filter(CoordinateSequence seq, int i) {
				if (i != 0) {
					return;
				}
				int n = seq.size();
				double[] x = new double[n], y = new double[n];
				for (int k = 0; k < n; k++) {
					x[k] = seq.getX(k);
					y[k] = seq.getY(k);
				}
				ct.transform(x, y);
				for (int k = 0; k < n; k++) {
					seq.setOrdinate(k, 0, x[k]);
					seq.setOrdinate(k, 1, y[k]);
				}
			}

			@Override
			public boolean isDone() {
				return false;
			}

			@Override
			public boolean isGeometryChanged() {
				return true;
			}
		});
		c.geometryChanged();
		return c;
	}

	/* ------------------------------ output ------------------------------ */

	/*
	 * The measurements of the input (ROI properties: area, perimeter, length, mean,
	 * ...) are removed from the results with another geometry (e.g., the lines to
	 * the nearest neighbour, buffers); true for those that had some (measured
	 * again as ROIs): 1 the geometry (area, perimeter, length), 2 also the values
	 * of the image (mean, min, max), 0 none
	 */
	private static int[] stale(List<Item> out, Input first) {
		if (out == null) {
			return null;
		}
		int[] again = new int[out.size()];
		for (int i = 0; i < out.size(); i++) {
			Item it = out.get(i);
			int s = it.source();
			/* The operations which keep the geometry pass the same object (join, nearest, measurements) */
			if (s >= 0 && s < first.items().size() && first.items().get(s).geometry() == it.geometry()) {
				continue;
			}
			Map<String, Object> src = s >= 0 && s < first.items().size() ? first.items().get(s).attributes() : Map.of();
			for (String k : GeoAttributes.MEASURES) {
				/* Only the copied values (not the new ones of Area and Length or Shape Measurements) */
				if (it.attributes().containsKey(k) && java.util.Objects.equals(it.attributes().get(k), src.get(k))) {
					it.attributes().remove(k);
					again[i] = Math.max(again[i], k.equals("mean") || k.equals("min") || k.equals("max") ? 2 : 1);
				}
			}
		}
		return again;
	}

	/* The results as a new layer (group) of the ROI Manager, with the attributes as properties (remeasure: measured again, null: none) */
	private static void addRois(ImagePlus imp, double[] gt, List<Item> items, String layer, int[] remeasure) {
		RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
		Set<Integer> used = new HashSet<>();
		for (Roi r : rm.getRoisAsArray()) {
			used.add(r.getGroup());
		}
		int group = GdalImageJ.layerGroup(layer, used);
		Map<String, String> types = new LinkedHashMap<>();
		Map<String, List<String>> values = columns(items);
		for (Map.Entry<String, List<String>> e : values.entrySet()) {
			if (!GeoVectorLayer.isFixed(e.getKey())) {
				FieldType t = fieldType(items, e.getKey(), e.getValue());
				types.put(e.getKey().replace(' ', '_'), GeoVectorLayer.typeName(t));
			}
		}
		WKTWriter writer = new WKTWriter();
		int n = 0;
		List<Roi> measure = new ArrayList<>(), withValues = new ArrayList<>();
		for (Item it : items) {
			n++;
			com.eco.bio7.gdal.Geometry g = com.eco.bio7.gdal.Geometry.parse(writer.write(it.geometry()));
			Roi roi = g == null ? null : GdalImageJ.roi(g, null, gt);
			if (roi == null) {
				continue;
			}
			Object nm = it.attributes().get("name");
			roi.setName(nm instanceof String s && !s.isBlank() ? s : layer + " " + n);
			for (Map.Entry<String, Object> e : it.attributes().entrySet()) {
				if (e.getValue() != null && !e.getKey().isBlank()) {
					roi.setProperty(e.getKey().replace(' ', '_'), GdalImageJ.attributeText(e.getValue()));
				}
			}
			if (group > 0) {
				roi.setGroup(group);
			}
			RoiGrid.tag(roi, imp);
			GeoVectorLayer.declare(roi, layer, types);
			rm.addRoi(roi);
			if (remeasure != null && remeasure[n - 1] == 1) {
				measure.add(roi);
			} else if (remeasure != null && remeasure[n - 1] == 2) {
				withValues.add(roi);
			}
		}
		/* Area, perimeter or length of the new geometries (as the ROI attributes measure them), with mean, min and max if the source had them */
		if (!measure.isEmpty()) {
			GeoAttributes.measureGeometry(measure, imp);
		}
		if (!withValues.isEmpty()) {
			GeoAttributes.measureWithValues(withValues, imp);
		}
		rm.runCommand(imp, "Show All");
		GeoAttributes.refresh(imp);
	}

	/* The values of each attribute as text (for the field types) */
	private static Map<String, List<String>> columns(List<Item> items) {
		Map<String, List<String>> m = new LinkedHashMap<>();
		for (Item it : items) {
			for (String k : it.attributes().keySet()) {
				m.computeIfAbsent(k, x -> new ArrayList<>());
			}
		}
		for (Item it : items) {
			for (Map.Entry<String, List<String>> e : m.entrySet()) {
				Object v = it.attributes().get(e.getKey());
				e.getValue().add(v == null ? null : v instanceof Boolean b ? (b ? "1" : "0") : GdalImageJ.attributeText(v));
			}
		}
		return m;
	}

	/*
	 * The type of a field: numbers of Java keep their type (20.0 stays real),
	 * texts (e.g., ROI properties) by their values
	 */
	private static FieldType fieldType(List<Item> items, String key, List<String> text) {
		boolean integer = true, real = true, any = false;
		for (Item it : items) {
			Object v = it.attributes().get(key);
			if (v == null) {
				continue;
			}
			any = true;
			if (v instanceof String) {
				return GdalExport.fieldType(text);
			}
			integer &= v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte || v instanceof Boolean;
			real &= v instanceof Number;
		}
		return !any ? FieldType.STRING : integer ? FieldType.INTEGER64 : real ? FieldType.REAL : GdalExport.fieldType(text);
	}

	private static String driver(Path file) {
		String n = file.getFileName().toString().toLowerCase(Locale.ROOT);
		return n.endsWith(".gpkg") ? "GPKG" : n.endsWith(".geojson") || n.endsWith(".json") ? "GeoJSON" : n.endsWith(".shp") ? "ESRI Shapefile" : n.endsWith(".fgb") ? "FlatGeobuf" : null;
	}

	/* Writes the features as a layer (GeoPackage: a new or replaced layer of the file; other formats: a new file) */
	static void write(Path file, String layerName, List<Item> items, String wkt) throws java.io.IOException {
		String driver = driver(file);
		boolean shp = "ESRI Shapefile".equals(driver);
		/* The geometry type of the layer: multi types for polygons and lines (a layer has one type) */
		boolean polys = true, lines = true, points = true, single = true;
		for (Item it : items) {
			Geometry g = it.geometry();
			polys &= g instanceof Polygonal;
			lines &= g instanceof Lineal;
			points &= g instanceof Puntal;
			single &= g instanceof Point;
		}
		GeometryType type = polys ? GeometryType.MULTIPOLYGON : lines ? GeometryType.MULTILINESTRING : points ? (single ? GeometryType.POINT : GeometryType.MULTIPOINT) : GeometryType.UNKNOWN;
		if (shp && type == GeometryType.UNKNOWN) {
			throw new IllegalArgumentException("The result has mixed geometry types (e.g., polygons and lines); a Shapefile has one type: please write a GeoPackage.");
		}
		/* The fields with their types from the values */
		Map<String, List<String>> cols = columns(items);
		Map<String, FieldType> types = new LinkedHashMap<>();
		Map<String, String> names = new LinkedHashMap<>();
		Set<String> taken = new HashSet<>();
		for (Map.Entry<String, List<String>> e : cols.entrySet()) {
			String n = e.getKey().isBlank() ? "field" : e.getKey();
			if (shp) {
				/* Shapefiles: at most 10 characters, unique */
				String b = n.length() > 10 ? n.substring(0, 10) : n;
				String u = b;
				for (int k = 1; !taken.add(u.toLowerCase(Locale.ROOT)); k++) {
					String s = String.valueOf(k);
					u = (b.length() + s.length() > 10 ? b.substring(0, 10 - s.length()) : b) + s;
				}
				n = u;
			} else if (!taken.add(n.toLowerCase(Locale.ROOT))) {
				continue;
			}
			names.put(e.getKey(), n);
			types.put(e.getKey(), fieldType(items, e.getKey(), e.getValue()));
		}
		boolean gpkg = "GPKG".equals(driver);
		if (!gpkg) {
			Files.deleteIfExists(file);
			if (shp) {
				String base = file.toString().substring(0, file.toString().length() - 4);
				for (String ext : new String[] { ".shx", ".dbf", ".prj", ".cpg", ".qix" }) {
					Files.deleteIfExists(Path.of(base + ext));
				}
			}
		}
		if (file.getParent() != null) {
			Files.createDirectories(file.getParent());
		}
		SpatialReference srs = wkt == null ? null : SpatialReference.fromWkt(wkt);
		try (GdalDataset ds = gpkg && Files.exists(file) ? Gdal.openVectorForUpdate(file.toString()) : Gdal.createVector(file.toString(), driver)) {
			VectorLayer layer = gpkg ? ds.createLayer(layerName, srs, type, "OVERWRITE=YES") : ds.createLayer(layerName, srs, type);
			for (Map.Entry<String, FieldType> e : types.entrySet()) {
				layer.createField(names.get(e.getKey()), e.getValue());
			}
			WKTWriter writer = new WKTWriter();
			int row = 0;
			for (Item it : items) {
				Map<String, Object> a = new LinkedHashMap<>();
				for (Map.Entry<String, FieldType> e : types.entrySet()) {
					String v = cols.get(e.getKey()).get(row);
					a.put(names.get(e.getKey()), value(v, e.getValue()));
				}
				row++;
				layer.addFeature(a, writer.write(multi(it.geometry(), type)));
			}
			layer.sync();
		} finally {
			if (srs != null) {
				srs.close();
			}
		}
	}

	private static Object value(String v, FieldType t) {
		if (v == null || v.isBlank() && t != FieldType.STRING) {
			return null;
		}
		try {
			return switch (t) {
			case INTEGER, INTEGER64 -> Long.parseLong(v.trim());
			case REAL -> Double.parseDouble(v.trim());
			default -> v;
			};
		} catch (NumberFormatException e) {
			return v;
		}
	}

	/* Single polygons, lines and points as multi geometries of the layer type */
	private static Geometry multi(Geometry g, GeometryType type) {
		if (type == GeometryType.MULTIPOLYGON && g instanceof Polygon p) {
			return GeoGeometryOps.FACTORY.createMultiPolygon(new Polygon[] { p });
		}
		if (type == GeometryType.MULTILINESTRING && g instanceof LineString l) {
			return GeoGeometryOps.FACTORY.createMultiLineString(new LineString[] { l });
		}
		if (type == GeometryType.MULTIPOINT && g instanceof Point p) {
			return GeoGeometryOps.FACTORY.createMultiPoint(new Point[] { p });
		}
		if (type == GeometryType.POINT && g instanceof MultiPoint mp && mp.getNumGeometries() == 1) {
			return mp.getGeometryN(0);
		}
		return g;
	}

	/* ------------------------------ helpers ------------------------------ */

	/** The ROI layers of the ROI Manager (as in the Layers view), in their order. */
	static List<String> layers() {
		LinkedHashSet<String> l = new LinkedHashSet<>();
		RoiManager rm = RoiManager.getInstance2();
		if (rm != null) {
			for (Roi r : rm.getRoisAsArray()) {
				l.add(GeoLayersView.layerOf(r));
			}
		}
		return new ArrayList<>(l);
	}

	/** The attribute names of an input (for the choices of the view). */
	static List<String> attributes(Input in) {
		LinkedHashSet<String> l = new LinkedHashSet<>();
		if (in != null) {
			for (Item it : in.items()) {
				l.addAll(it.attributes().keySet());
			}
		}
		return new ArrayList<>(l);
	}
}
