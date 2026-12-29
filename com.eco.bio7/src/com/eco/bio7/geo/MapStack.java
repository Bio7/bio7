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
import java.awt.Rectangle;
import java.awt.image.ColorModel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;

import ij.CompositeImage;
import ij.ImagePlus;
import ij.measure.Calibration;
import ij.process.ColorProcessor;
import ij.process.ImageProcessor;
import ij.process.ImageStatistics;
import ij.process.LUT;

/**
 * The planes of a stack or hyperstack for the map layout: small multiples (a
 * grid of maps), a map series (one page per plane), horizontal layers (tilted
 * layers in up to three columns) or a volume block (the top plane and the
 * front faces through the planes). Renders a plane of the area as RGB with its
 * lookup table and display range (shared, per plane or as displayed).
 */
final class MapStack {

	static final String[] LAYOUTS = { "Small multiples on one page", "Map series (one map per plane)", "Horizontal layers (up to 3 layers, up to 3 columns)",
			"Volume block (top plane and front faces)", "Current plane only" };
	static final int MULTIPLES = 0, SERIES = 1, LAYERS = 2, VOLUME = 3, CURRENT = 4;
	private static final String[] DIMS = { "Frames", "Channels", "Slices" };
	private static final String[] OTHERS = { "Current position (c, z, t)", "Composite (the active channels)" };
	private static final String[] RANGES = { "Shared over all planes", "Per plane", "As displayed" };
	private static final String[] LABELS = { "Auto (slice label or time)", "Slice label", "Plane number", "None" };
	private static final String[] LAYER_DIMS = { "Layers: channels, columns: frames", "Layers: slices, columns: frames", "Layers: frames, columns: channels",
			"Layers: channels, columns: slices" };
	private static final String[] TOPS = { "First plane on top", "Last plane on top" };
	private static final String[] COORDS = { "Outer edges", "Every map", "None" };

	/**
	 * The options: the layout, the dimension of the planes (T, C or Z), the
	 * planes (e.g., "all", "1-6", "1,3,5"), the other dimensions (0: current, 1:
	 * composite), the columns (0: auto), the display range (0: shared, 1: per
	 * plane, 2: as displayed), the labels (0: auto, 1: slice label, 2: number, 3:
	 * none), the layers and columns, the volume (last plane on top, the cut row
	 * and column in image pixels or -1, the depth exaggeration, the transparency
	 * in percent) and the map coordinates (0: outer edges, 1: every map, 2: none).
	 */
	record Options(int layout, char dim, String planes, int other, int columns, int range, int labels, int layers, boolean lastOnTop, int cutRow,
			int cutCol, double depth, int transparency, int coords) {
	}

	/** A plane: its position (c is 0 for the composite of the active channels) and its label. */
	record Plane(int c, int z, int t, String label) {
	}

	final ImagePlus imp;
	final Options o;
	final Rectangle src;
	/* The planes of the layout (small multiples, series, volume) */
	final List<Plane> planes = new ArrayList<>();
	/* The layers (rows) of the columns (horizontal layers), the names of the layers and columns */
	final List<List<Plane>> columns = new ArrayList<>();
	final List<String> layerNames = new ArrayList<>(), columnNames = new ArrayList<>();
	private final Map<String, double[]> ranges = new HashMap<>();

	MapStack(ImagePlus imp, Options o, Rectangle src) {
		this.imp = imp;
		this.o = o;
		this.src = src;
		if (o.layout == LAYERS) {
			layers();
		} else {
			int n = size(o.dim);
			List<Integer> sel = select(o.planes, n);
			for (int i : sel) {
				planes.add(plane(o.dim, i, n, o.other == 1));
			}
		}
	}

	/** True if the image has more than one plane. */
	static boolean isStack(ImagePlus imp) {
		return imp != null && imp.getStackSize() > 1;
	}

	/** The dialog of the stack options (null if canceled). */
	static Options dialog(Shell shell, ImagePlus imp, String title) {
		int c = imp.getNChannels(), z = imp.getNSlices(), t = imp.getNFrames();
		List<String> dims = new ArrayList<>();
		for (int i = 0; i < DIMS.length; i++) {
			if (size(imp, "TCZ".charAt(i)) > 1) {
				dims.add(DIMS[i]);
			}
		}
		String[] dimItems = dims.toArray(new String[0]);
		GeoOptionsDialog d = new GeoOptionsDialog(shell, title + ": stack",
				imp.getTitle() + ": " + imp.getWidth() + " x " + imp.getHeight() + " pixels, " + c + " channel(s), " + z + " slice(s), " + t + " frame(s), "
						+ imp.getBitDepth() + "-bit. The style, page, title, north arrow, scale bar, legend, calibration bar and credits are the options of the "
						+ "Map Layout. Small multiples get one calibration bar, one scale bar and one north arrow for all maps. A map series follows the format: "
						+ "a multipage PDF, numbered SVG or PNG files, or a stack of pages in ImageJ.",
				"OK");
		int layout = d.choice("Layout of the planes:", LAYOUTS, 0, null);
		int dim = d.choice("Dimension:", dimItems, 0, "The planes of the small multiples, the map series or the depth of the volume block");
		int planes = d.text("Planes:", "all", "E.g., all, 1-6 or 1,3,5 (of the dimension)");
		int other = d.choice("Other dimensions:", OTHERS, 0, "The channel, slice and frame of the other dimensions: the current ones or the composite");
		int columns = d.text("Columns:", "auto", "The columns of the small multiples (auto or a number)");
		int range = d.choice("Display range:", RANGES, 0, "Shared: equal colors mean equal values in all maps");
		int labels = d.choice("Map labels:", LABELS, 0, null);
		int layers = d.choice("Layers and columns:", LAYER_DIMS, 0,
				"Horizontal layers: up to 3 layers (each with its own lookup table and color bar) in up to 3 columns (of the planes)");
		int top = d.choice("Volume:", TOPS, 0, "The plane on top of the volume block (the depth is the dimension)");
		int cutRow = d.text("Cut at row (south face):", "", "The image row of the front face (empty: the last row of the area)");
		d.fix(cutRow);
		int cutCol = d.text("Cut at column (east face):", "", "The image column of the right face (empty: the last column of the area)");
		d.fix(cutCol);
		int depth = d.text("Depth exaggeration:", "1", "The height of the volume block (1: about a third of the width)");
		int transparency = d.text("Transparency (%):", "45", "0: a solid block; else all planes inside the block are drawn transparent, the hidden edges dashed");
		int coords = d.choice("Map coordinates:", COORDS, 0, "Easting and northing (or longitude and latitude) at the edges of the maps");
		d.onChange(x -> {
			int l = java.util.Arrays.asList(LAYOUTS).indexOf(x.live(layout));
			boolean multi = l == MULTIPLES, series = l == SERIES, lay = l == LAYERS, vol = l == VOLUME, planar = multi || series || vol;
			x.enable(dim, planar);
			x.enable(planes, planar || lay);
			x.enable(other, (planar || lay) && c > 1);
			x.enable(columns, multi);
			x.enable(range, l != CURRENT);
			x.enable(labels, l != CURRENT);
			x.enable(layers, lay);
			x.enable(top, vol);
			x.enable(cutRow, vol);
			x.enable(cutCol, vol);
			x.enable(depth, vol);
			x.enable(transparency, vol);
			x.enable(coords, l != CURRENT);
			x.setStatus(lay ? "The planes are those of the columns (at most 3, evenly chosen)." : null);
		});
		if (d.open() != Window.OK) {
			return null;
		}
		char dc = dimItems.length == 0 ? 'Z' : "TCZ".charAt(java.util.Arrays.asList(DIMS).indexOf(dimItems[d.index(dim)]));
		int cols = (int) d.number(columns, 0);
		return new Options(d.index(layout), dc, d.get(planes), c > 1 ? d.index(other) : 0, Math.max(0, cols), d.index(range), d.index(labels),
				d.index(layers), d.index(top) == 1, (int) d.number(cutRow, 0) - 1, (int) d.number(cutCol, 0) - 1, Math.max(0.05, d.number(depth, 1)),
				(int) Math.max(0, Math.min(95, d.number(transparency, 45))), d.index(coords));
	}

	/* --------------------------------------------------------------- planes */

	private int size(char dim) {
		return size(imp, dim);
	}

	private static int size(ImagePlus imp, char dim) {
		return switch (dim) {
		case 'T' -> imp.getNFrames();
		case 'C' -> imp.getNChannels();
		default -> imp.getNSlices();
		};
	}

	private static String name(char dim) {
		return dim == 'T' ? "Frame" : dim == 'C' ? "Channel" : "Slice";
	}

	/** The plane i (1-based) of the dimension at the current position of the others. */
	private Plane plane(char dim, int i, int n, boolean composite) {
		int c = imp.getC(), z = imp.getZ(), t = imp.getT();
		switch (dim) {
		case 'T' -> t = i;
		case 'C' -> c = i;
		default -> z = i;
		}
		if (dim != 'C' && composite && isComposite()) {
			c = 0;
		}
		return new Plane(c, z, t, label(dim, i, n, c, z, t));
	}

	/* A composite of the active channels (else the current channel is drawn) */
	private boolean isComposite() {
		return imp instanceof CompositeImage ci && ci.getMode() == CompositeImage.COMPOSITE && imp.getNChannels() > 1;
	}

	/* The label of a plane */
	private String label(char dim, int i, int n, int c, int z, int t) {
		return label(dim, i, n, c, z, t, true);
	}

	/* The label of a plane (without its slice label: e.g., a column of the layers of several channels) */
	private String label(char dim, int i, int n, int c, int z, int t, boolean slice) {
		if (o.labels == 3) {
			return "";
		}
		String number = name(dim) + " " + i + " of " + n;
		if (o.labels == 2) {
			return number;
		}
		String sl = imp.getStack().getSliceLabel(imp.getStackIndex(Math.max(1, c), z, t));
		if (sl != null) {
			sl = sl.lines().findFirst().orElse("").trim();
			if (sl.length() > 60) {
				sl = sl.substring(0, 60);
			}
		}
		/* Not the names of the positions (e.g., c1_t1 of a transfer) */
		boolean hasLabel = slice && sl != null && !sl.isBlank() && !sl.matches("c\\d+(_[zt]\\d+)*");
		if (o.labels == 1) {
			return hasLabel ? sl : number;
		}
		if (hasLabel && !(dim != 'C' && c == 0)) {
			return sl;
		}
		Calibration cal = imp.getCalibration();
		if (dim == 'T' && cal.frameInterval > 0) {
			String unit = cal.getTimeUnit();
			return "t = " + plain((i - 1) * cal.frameInterval) + (unit == null || unit.isBlank() ? "" : " " + unit);
		}
		return number;
	}

	/** The indices (1-based) of a selection like "all", "1-6" or "1,3,5-7" (all if empty or invalid). */
	static List<Integer> select(String spec, int n) {
		TreeSet<Integer> out = new TreeSet<>();
		if (spec != null && !spec.isBlank() && !spec.trim().equalsIgnoreCase("all")) {
			for (String part : spec.split("[,;\\s]+")) {
				try {
					String[] ab = part.split("-", 2);
					int a = Integer.parseInt(ab[0].trim()), b = ab.length > 1 ? Integer.parseInt(ab[1].trim()) : a;
					for (int i = Math.max(1, Math.min(a, b)); i <= Math.min(n, Math.max(a, b)); i++) {
						out.add(i);
					}
				} catch (NumberFormatException e) {
					/* Ignored */
				}
			}
		}
		if (out.isEmpty()) {
			for (int i = 1; i <= n; i++) {
				out.add(i);
			}
		}
		return new ArrayList<>(out);
	}

	/* Up to max items, evenly chosen (with the first and the last) */
	private static List<Integer> evenly(List<Integer> all, int max) {
		if (all.size() <= max) {
			return all;
		}
		List<Integer> out = new ArrayList<>();
		for (int i = 0; i < max; i++) {
			out.add(all.get((int) Math.round(i * (all.size() - 1) / (double) (max - 1))));
		}
		return out;
	}

	/* The layers and columns of the horizontal layers */
	private void layers() {
		char layer = switch (o.layers) {
		case 1 -> 'Z';
		case 2 -> 'T';
		default -> 'C';
		};
		char column = switch (o.layers) {
		case 2 -> 'C';
		case 3 -> 'Z';
		default -> 'T';
		};
		if (size(layer) < 2) {
			/* E.g., a stack without channels: the layers of the other dimension with more planes */
			layer = size('Z') > 1 && column != 'Z' ? 'Z' : size('T') > 1 && column != 'T' ? 'T' : size('C') > 1 && column != 'C' ? 'C' : layer;
		}
		int nl = size(layer), nc = size(column);
		List<Integer> ls = evenly(select("all", nl), 3);
		List<Integer> cs = evenly(select(o.planes, nc), 3);
		boolean composite = o.other == 1 && layer != 'C' && column != 'C';
		for (int ci : cs) {
			List<Plane> col = new ArrayList<>();
			for (int li : ls) {
				int c = imp.getC(), z = imp.getZ(), t = imp.getT();
				int[] pos = { c, z, t };
				pos["CZT".indexOf(layer)] = li;
				pos["CZT".indexOf(column)] = ci;
				if (composite && isComposite()) {
					pos[0] = 0;
				}
				/* The layers of a column differ (e.g., channels): its title is the time or number, not a slice label */
				col.add(new Plane(pos[0], pos[1], pos[2], label(column, ci, nc, pos[0], pos[1], pos[2], ls.size() < 2)));
			}
			columns.add(col);
			columnNames.add(col.get(0).label());
		}
		for (int li : ls) {
			int c = layer == 'C' ? li : imp.getC();
			String sl = layer == 'C' ? channelName(c) : name(layer) + " " + li;
			layerNames.add(sl);
		}
	}

	/**
	 * The name of a channel: the common part of its slice labels in all slices and
	 * frames (e.g., nir of nir_1 ... nir_6), else Channel n.
	 */
	String channelName(int c) {
		String common = null;
		for (int t = 1; t <= imp.getNFrames(); t++) {
			for (int z = 1; z <= imp.getNSlices(); z++) {
				String sl = sliceLabel(c, z, t);
				common = common == null ? sl : prefix(common, sl);
			}
		}
		if (common != null && imp.getNFrames() * imp.getNSlices() > 1) {
			common = common.replaceAll("[\\s_.:-]+$", "");
		}
		if (common == null || common.isBlank() || common.matches("c\\d+(_[zt]\\d+)*")) {
			return "Channel " + c;
		}
		return common.length() > 30 ? common.substring(0, 30) : common;
	}

	/* The first line of a slice label ("" without) */
	private String sliceLabel(int c, int z, int t) {
		String sl = imp.getStack().getSliceLabel(imp.getStackIndex(Math.max(1, c), z, t));
		return sl == null ? "" : sl.lines().findFirst().orElse("").trim();
	}

	private static String prefix(String a, String b) {
		int n = 0;
		while (n < Math.min(a.length(), b.length()) && a.charAt(n) == b.charAt(n)) {
			n++;
		}
		return a.substring(0, n);
	}

	/* -------------------------------------------------------------- render */

	/** The pixels of the area of a plane (channel c). */
	ImageProcessor values(int c, int z, int t) {
		ImageProcessor whole = imp.getStack().getProcessor(imp.getStackIndex(Math.max(1, c), z, t));
		whole.setRoi(src);
		ImageProcessor ip = whole.crop();
		whole.resetRoi();
		return ip;
	}

	/** The lookup table of a channel. */
	ColorModel lut(int c) {
		if (imp instanceof CompositeImage ci && c >= 1 && c <= ci.getNChannels()) {
			return ci.getChannelLut(c);
		}
		return imp.getProcessor().getColorModel();
	}

	/** True if a plane has a single lookup table (a calibration bar), not RGB or a composite. */
	boolean single(Plane p) {
		return imp.getBitDepth() != 24 && p.c != 0;
	}

	/** The display range of a channel of a plane. */
	double[] range(Plane p, int c) {
		if (o.range == 2) {
			if (imp instanceof CompositeImage ci && c >= 1 && c <= ci.getNChannels()) {
				LUT l = ci.getChannelLut(c);
				return new double[] { l.min, l.max };
			}
			return new double[] { imp.getDisplayRangeMin(), imp.getDisplayRangeMax() };
		}
		if (o.range == 1) {
			return ranges.computeIfAbsent(c + "/" + p.z + "/" + p.t, k -> stats(List.of(new int[] { c, p.z, p.t })));
		}
		return ranges.computeIfAbsent(String.valueOf(c), k -> {
			List<int[]> all = new ArrayList<>();
			for (Plane q : allPlanes()) {
				if (q.c == c || q.c == 0) {
					all.add(new int[] { c, q.z, q.t });
				}
			}
			return stats(all);
		});
	}

	/* All planes of the layout */
	List<Plane> allPlanes() {
		if (columns.isEmpty()) {
			return planes;
		}
		List<Plane> all = new ArrayList<>();
		columns.forEach(all::addAll);
		return all;
	}

	/* The minimum and maximum of the area of the planes (no data left out) */
	private double[] stats(List<int[]> positions) {
		double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
		double nd = noData();
		for (int[] q : positions) {
			ImageProcessor ip = values(q[0], q[1], q[2]);
			if (!Double.isNaN(nd)) {
				int n = ip.getPixelCount();
				for (int i = 0; i < n; i++) {
					double v = ip.getf(i);
					if (v != nd && !Double.isNaN(v)) {
						lo = Math.min(lo, v);
						hi = Math.max(hi, v);
					}
				}
			} else {
				ImageStatistics s = ip.getStats();
				if (!Double.isNaN(s.min)) {
					lo = Math.min(lo, s.min);
					hi = Math.max(hi, s.max);
				}
			}
		}
		if (!(lo <= hi)) {
			return new double[] { 0, 1 };
		}
		return hi > lo ? new double[] { lo, hi } : new double[] { lo, lo + 1 };
	}

	/** The no data value of the image (NaN without). */
	double noData() {
		Object v = imp.getProperty(GdalImageJ.NODATA);
		if (v != null) {
			try {
				return Double.parseDouble(String.valueOf(v));
			} catch (NumberFormatException e) {
				return Double.NaN;
			}
		}
		return Double.NaN;
	}

	/** A plane of the area as RGB (its lookup table and display range; the composite adds the active channels). */
	ColorProcessor rgb(Plane p) {
		if (imp.getBitDepth() == 24) {
			return (ColorProcessor) values(1, p.z, p.t);
		}
		if (p.c != 0) {
			return rgb(p, p.c);
		}
		CompositeImage ci = (CompositeImage) imp;
		boolean[] active = ci.getActiveChannels();
		int w = src.width, h = src.height;
		int[] sum = new int[w * h * 3];
		for (int c = 1; c <= imp.getNChannels(); c++) {
			if (active != null && c - 1 < active.length && !active[c - 1]) {
				continue;
			}
			int[] px = (int[]) rgb(p, c).getPixels();
			for (int i = 0; i < px.length; i++) {
				sum[3 * i] += (px[i] >> 16) & 255;
				sum[3 * i + 1] += (px[i] >> 8) & 255;
				sum[3 * i + 2] += px[i] & 255;
			}
		}
		int[] out = new int[w * h];
		for (int i = 0; i < out.length; i++) {
			out[i] = 0xff000000 | Math.min(255, sum[3 * i]) << 16 | Math.min(255, sum[3 * i + 1]) << 8 | Math.min(255, sum[3 * i + 2]);
		}
		return new ColorProcessor(w, h, out);
	}

	private ColorProcessor rgb(Plane p, int c) {
		ImageProcessor ip = values(c, p.z, p.t);
		ip.setColorModel(lut(c));
		double[] r = range(p, c);
		ip.setMinAndMax(r[0], r[1]);
		return ip.convertToColorProcessor();
	}

	/** The opacity of the pixels of a plane: 0 for no data (NaN or the no data value), null if all are opaque. */
	byte[] alpha(Plane p) {
		if (imp.getBitDepth() == 24) {
			return null;
		}
		ImageProcessor ip = values(p.c == 0 ? firstActive() : p.c, p.z, p.t);
		double nd = noData();
		int n = ip.getPixelCount();
		byte[] a = null;
		for (int i = 0; i < n; i++) {
			float v = ip.getf(i);
			if (Float.isNaN(v) || (!Double.isNaN(nd) && v == nd)) {
				if (a == null) {
					a = new byte[n];
					java.util.Arrays.fill(a, (byte) 255);
				}
				a[i] = 0;
			}
		}
		return a;
	}

	private int firstActive() {
		if (imp instanceof CompositeImage ci && ci.getActiveChannels() != null) {
			boolean[] a = ci.getActiveChannels();
			for (int i = 0; i < Math.min(a.length, imp.getNChannels()); i++) {
				if (a[i]) {
					return i + 1;
				}
			}
		}
		return 1;
	}

	/** The colors of the lookup table of a channel from the minimum to the maximum. */
	Color[] ramp(int c, int n) {
		ImageProcessor r = values(Math.max(1, c), imp.getZ(), imp.getT()).createProcessor(n, 1);
		for (int i = 0; i < n; i++) {
			r.putPixelValue(i, 0, i);
		}
		r.setColorModel(lut(c));
		r.setMinAndMax(0, n - 1);
		ColorProcessor cp = r.convertToColorProcessor();
		Color[] out = new Color[n];
		for (int i = 0; i < n; i++) {
			out[i] = new Color(cp.get(i, 0) & 0xffffff);
		}
		return out;
	}

	/** A number without needless decimals. */
	static String plain(double v) {
		String t = String.format(Locale.ROOT, "%.3f", v).replaceAll("0+$", "");
		return t.endsWith(".") ? t.substring(0, t.length() - 1) : t;
	}
}
