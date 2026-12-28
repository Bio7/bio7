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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.prefs.Preferences;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Line;
import ij.gui.Overlay;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;
import ij.process.FloatPolygon;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;

/**
 * Automatic perspective correction ("upright") of buildings, facades, documents
 * and other scenes with straight edges: line segments are detected (region
 * growing of pixels with the same gradient direction, as the Line Segment
 * Detector), the near-vertical and near-horizontal segments vote by RANSAC for
 * their vanishing points, and the image is transformed so that these lines
 * become vertical and horizontal. Not for scenes without straight edges (e.g.
 * fields seen from above: there Lines... of Rectify Camera Photo with drawn
 * lines).
 */
public final class GeoUpright {

	static final String TITLE = "Auto Upright";
	static final String[] MODES = { "Vertical and horizontal lines", "Vertical lines only", "Horizontal lines only" };
	static final String[] LENS = { "No correction", "k1 (moderate)", "k1, k2 (strong, wide angle)", "k1, k2, k3 (fisheye-like)" };
	static final String[] SOURCES = { "Drawn lines (selection and ROI Manager)", "Detected edges", "Drawn lines and detected edges" };
	private static final Preferences PREFS = Preferences.userNodeForPackage(GeoUpright.class).node("upright");

	private GeoUpright() {
	}

	public static void run(Shell shell) {
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null) {
			GeoAnalysis.info(shell, TITLE, "Please open an image (e.g., a photo of a building, a facade or a document).");
			return;
		}
		/* lines drawn along straight edges (in the UI thread: selection and ROI Manager) */
		List<double[][]> drawn = drawnLines(imp);
		List<double[][]> curved = drawn.stream().filter(l -> l.length >= 3).toList();
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE,
				"Corrects the perspective of " + imp.getTitle() + ": the near-vertical and near-horizontal straight edges are made vertical and horizontal (buildings, facades, "
						+ "documents, boards, fields). The edges are detected automatically or drawn (straight, segmented or freehand lines in the selection and the ROI Manager"
						+ (drawn.isEmpty() ? "; none found" : ": " + drawn.size() + " found") + ").",
				"Correct");
		int source = drawn.isEmpty() ? -1
				: d.choice("Lines from:", SOURCES, PREFS.getInt("source", 0), "Drawn lines: at least 2 per direction, all of them are used (no automatic selection)");
		int lens = curved.isEmpty() ? -1
				: d.choice("Lens distortion (from the drawn lines):", LENS, PREFS.getInt("lens", 2),
						"Straightens the drawn segmented or freehand lines (" + curved.size() + " with at least 3 points) first: for wide angle and fisheye photos");
		int mode = d.choice("Correct:", MODES, PREFS.getInt("mode", 1), "Vertical lines only: converging walls become parallel, the horizon is kept");
		int tilt = d.text("Lines within (degrees of vertical or horizontal):", PREFS.get("tilt", "30"), "Segments more inclined are not used");
		int agree = d.text("Agreement of the lines (degrees):", PREFS.get("agree", "1.5"), "The largest angle between a segment and the direction to the common vanishing point");
		int size = d.text("Image size for the line detection (pixels):", PREFS.get("size", "1200"), "The longer side of the reduced copy for the detection");
		int extent = d.choice("Extent:", LensLines.EXTENTS, PREFS.getInt("extent", 1), "Whole image: all of the photo (empty corners); rectilinear: without empty areas");
		int show = d.check("Show the lines used on the result", PREFS.getBoolean("show", true), "Vertical lines yellow, horizontal lines cyan");
		if (source >= 0) {
			d.onChange(o -> {
				/* agreement and detection size only for detected edges */
				boolean detected = !SOURCES[0].equals(o.live(source));
				o.enable(agree, detected);
				o.enable(size, detected);
				if (lens >= 0) {
					o.enable(lens, !SOURCES[1].equals(o.live(source)));
				}
			});
		}
		if (d.open() != Window.OK) {
			return;
		}
		double maxTilt, tol;
		int detect;
		try {
			maxTilt = Double.parseDouble(d.get(tilt).trim().replace(',', '.'));
			tol = Double.parseDouble(d.get(agree).trim().replace(',', '.'));
			detect = Integer.parseInt(d.get(size).trim());
		} catch (NumberFormatException e) {
			GeoAnalysis.info(shell, TITLE, "Please enter numbers: " + e.getMessage());
			return;
		}
		if (!(maxTilt > 0 && maxTilt < 45 && tol > 0 && detect >= 200)) {
			GeoAnalysis.info(shell, TITLE, "The angle must be between 0 and 45 degrees, the agreement positive, the size at least 200 pixels.");
			return;
		}
		int m = d.index(mode), ext = d.index(extent), src = source < 0 ? 1 : d.index(source);
		if (source >= 0) {
			PREFS.putInt("source", src);
		}
		int radial = lens < 0 || src == 1 ? 0 : d.index(lens);
		if (lens >= 0) {
			PREFS.putInt("lens", d.index(lens));
		}
		boolean lines = Boolean.parseBoolean(d.get(show));
		PREFS.putInt("mode", m);
		PREFS.put("tilt", d.get(tilt).trim());
		PREFS.put("agree", d.get(agree).trim());
		PREFS.put("size", d.get(size).trim());
		PREFS.putInt("extent", ext);
		PREFS.putBoolean("show", lines);
		GdalHandler.run(TITLE + " " + imp.getTitle(), shell, () -> {
			int w = imp.getWidth(), h = imp.getHeight();
			/* the lens distortion from the drawn lines, else none */
			LensLines.Result r = new LensLines.Result(Math.hypot(w, h) / 2, (w - 1) / 2.0, (h - 1) / 2.0, new double[3], 0, 0);
			if (radial > 0) {
				try {
					r = LensLines.calibrate(curved, w, h, radial, false);
				} catch (IllegalArgumentException e) {
					Display.getDefault().asyncExec(() -> GeoAnalysis.info(shell, TITLE, "The lens distortion could not be fitted: " + e.getMessage()));
					return;
				}
			}
			LensLines.Result lensFit = r;
			List<double[]> segs = new ArrayList<>();
			if (src != 0) {
				for (double[] s : segments(imp.getProcessor(), detect)) {
					/* the end points without the distortion */
					double[] c = radial > 0 ? fitSegment(LensLines.corrected(r, new double[][] { { s[0], s[1] }, { s[2], s[3] } })) : s;
					if (c != null) {
						segs.add(c);
					}
				}
			}
			if (src != 1) {
				for (double[][] l : drawn) {
					double[] c = fitSegment(radial > 0 ? LensLines.corrected(r, l) : l);
					if (c != null) {
						segs.add(c);
					}
				}
			}
			List<double[]> hor = new ArrayList<>(), ver = new ArrayList<>(), horIn = new ArrayList<>(), verIn = new ArrayList<>();
			for (double[] s : segs) {
				double a = Math.toDegrees(Math.atan2(Math.abs(s[3] - s[1]), Math.abs(s[2] - s[0])));
				if (a <= maxTilt) {
					hor.add(s);
				} else if (a >= 90 - maxTilt) {
					ver.add(s);
				}
			}
			/* lines within maxTilt: a vanishing point closer than this (half image sizes) would tilt the lines at the border more */
			double minDist = 1 / Math.tan(Math.toRadians(maxTilt));
			double[] vy, vx;
			if (src == 0) {
				/* drawn lines: all of them */
				vy = m != 2 ? fitAll(ver, w, h, minDist, verIn) : null;
				vx = m != 1 ? fitAll(hor, w, h, minDist, horIn) : null;
			} else {
				vy = m != 2 ? vanishingPointRansac(ver, w, h, tol, 3, minDist, verIn) : null;
				vx = m != 1 ? vanishingPointRansac(hor, w, h, tol, 3, minDist, horIn) : null;
			}
			String found = String.format(Locale.ROOT, "%d %s: %d near vertical (%d used), %d near horizontal (%d used)", segs.size(),
					src == 0 ? "drawn lines" : src == 1 ? "line segments" : "line segments and drawn lines", ver.size(), verIn.size(), hor.size(), horIn.size());
			if (vx == null && vy == null) {
				Display.getDefault().asyncExec(() -> GeoAnalysis.info(shell, TITLE, "No common vanishing point found (" + found + "). "
						+ (src == 0 ? "Draw at least 2 lines along parallel edges of one direction (within " + d.get(tilt).trim() + " degrees of vertical or horizontal)."
								: "Draw lines along the edges (straight, segmented or freehand lines, added to the ROI Manager with t) and use the drawn lines.")));
				return;
			}
			LensLines.Homography hom;
			try {
				hom = LensLines.upright(vx, vy, w, h);
			} catch (IllegalArgumentException e) {
				Display.getDefault().asyncExec(() -> GeoAnalysis.info(shell, TITLE, e.getMessage()));
				return;
			}
			int[] b = LensLines.bounds(lensFit, ext, w, h, hom);
			ImagePlus out = LensLines.render(imp, lensFit, b, hom, null);
			out.setTitle(imp.getTitle().replaceAll("\\.[A-Za-z0-9]+$", "") + "_upright");
			if (lines) {
				Overlay o = new Overlay();
				addLines(o, verIn, hom, b, Color.yellow);
				addLines(o, horIn, hom, b, Color.cyan);
				out.setOverlay(o);
			}
			Display.getDefault().syncExec(out::show);
			String lensInfo = radial == 0 ? ""
					: String.format(Locale.ROOT, "; lens %s from %d lines: distance to straight lines %.2f px before, %.2f px after", LENS[radial], curved.size(),
							lensFit.rmsBefore(), lensFit.rmsAfter());
			System.out.println(TITLE + " of " + imp.getTitle() + ": " + found + lensInfo + (vy == null && m != 2 ? "; vertical not corrected" : "")
					+ (vx == null && m != 1 ? "; horizontal not corrected" : "") + String.format(Locale.ROOT, "; result %d x %d", b[2], b[3]));
		});
	}

	private static void addLines(Overlay o, List<double[]> segs, LensLines.Homography hom, int[] b, Color c) {
		for (double[] s : segs) {
			double[] p = hom.apply(s[0], s[1]), q = hom.apply(s[2], s[3]);
			Line l = new Line(p[0] - b[0], p[1] - b[1], q[0] - b[0], q[1] - b[1]);
			l.setStrokeColor(c);
			l.setStrokeWidth(2);
			o.add(l);
		}
	}

	/* ---------------------------------------------------------------- drawn lines */

	/**
	 * The straight, segmented and freehand lines of the selection and the ROI
	 * Manager (drawn on this image or loaded) as their points {x, y}.
	 */
	static List<double[][]> drawnLines(ImagePlus imp) {
		List<Roi> rois = new ArrayList<>();
		if (imp.getRoi() != null) {
			rois.add(imp.getRoi());
		}
		RoiManager rm = RoiManager.getInstance();
		if (rm != null) {
			for (Roi r : rm.getRoisAsArray()) {
				/* not the lines drawn on another image (e.g., the photo before the lens correction) */
				if (r.getImageID() == 0 || r.getImageID() == imp.getID()) {
					rois.add(r);
				}
			}
		}
		List<double[][]> out = new ArrayList<>();
		List<String> seen = new ArrayList<>();
		for (Roi r : rois) {
			if (!r.isLine() || r.getType() == Roi.ANGLE) {
				continue;
			}
			FloatPolygon p = r.getType() == Roi.LINE ? ((Line) r).getFloatPoints() : r.getFloatPolygon();
			StringBuilder key = new StringBuilder();
			List<double[]> pts = new ArrayList<>();
			for (int i = 0; i < p.npoints; i++) {
				key.append(p.xpoints[i]).append(',').append(p.ypoints[i]).append(';');
				/* without repeated points (a double click) */
				if (pts.isEmpty() || pts.get(pts.size() - 1)[0] != p.xpoints[i] || pts.get(pts.size() - 1)[1] != p.ypoints[i]) {
					pts.add(new double[] { p.xpoints[i], p.ypoints[i] });
				}
			}
			/* the selection is often also in the ROI Manager */
			if (pts.size() >= 2 && !seen.contains(key.toString()) && fitSegment(pts.toArray(new double[0][])) != null) {
				seen.add(key.toString());
				out.add(pts.toArray(new double[0][]));
			}
		}
		return out;
	}

	/** The drawn lines as segments {x1, y1, x2, y2} (see {@link #fitSegment}). */
	static List<double[]> drawnSegments(ImagePlus imp) {
		List<double[]> out = new ArrayList<>();
		for (double[][] l : drawnLines(imp)) {
			out.add(fitSegment(l));
		}
		return out;
	}

	/*
	 * the line fitted through the points (principal axis) from the first to the
	 * last point, null if shorter than a pixel
	 */
	static double[] fitSegment(double[][] p) {
		if (p.length < 2) {
			return null;
		}
		double mx = 0, my = 0;
		for (double[] q : p) {
			mx += q[0];
			my += q[1];
		}
		mx /= p.length;
		my /= p.length;
		double sxx = 0, sxy = 0, syy = 0;
		for (double[] q : p) {
			double x = q[0] - mx, y = q[1] - my;
			sxx += x * x;
			sxy += x * y;
			syy += y * y;
		}
		double a = 0.5 * Math.atan2(2 * sxy, sxx - syy), dx = Math.cos(a), dy = Math.sin(a);
		double[] f = p[0], e = p[p.length - 1];
		double l1 = (f[0] - mx) * dx + (f[1] - my) * dy, l2 = (e[0] - mx) * dx + (e[1] - my) * dy;
		return Math.abs(l2 - l1) > 1 ? new double[] { mx + l1 * dx, my + l1 * dy, mx + l2 * dx, my + l2 * dy } : null;
	}

	/* the vanishing point of all (drawn) lines of a direction, null for fewer than 2 or too close */
	static double[] fitAll(List<double[]> segs, int w, int h, double minDist, List<double[]> used) {
		if (segs.size() < 2) {
			return null;
		}
		double[] v = LensLines.vanishingPoint(segs, w / 2.0, h / 2.0, Math.max(w, h) / 2.0);
		if (tooClose(v, minDist)) {
			return null;
		}
		used.addAll(segs);
		return v;
	}

	/* ---------------------------------------------------------------- line segments */

	/**
	 * The line segments {x1, y1, x2, y2} of an image (ImageJ pixel coordinates of
	 * the full image): on a copy reduced to the longer side size, pixels with a
	 * gradient grow to regions of the same gradient direction (22.5 degrees), and
	 * long, narrow and dense regions become segments.
	 */
	static List<double[]> segments(ImageProcessor src, int size) {
		double f = Math.min(1, (double) size / Math.max(src.getWidth(), src.getHeight()));
		/* indexed colors (a palette): the brightness of the colors, not the indices */
		ImageProcessor gray = (src instanceof ij.process.ByteProcessor && src.isColorLut() && !src.isPseudoColorLut() ? src.convertToRGB() : src).convertToByte(true);
		gray.setInterpolationMethod(ImageProcessor.BILINEAR);
		int w = Math.max(2, (int) Math.round(src.getWidth() * f)), h = Math.max(2, (int) Math.round(src.getHeight() * f));
		FloatProcessor fp = (FloatProcessor) (f < 1 ? gray.resize(w, h, true) : gray).convertToFloat();
		fp.blurGaussian(0.6);
		float[] v = (float[]) fp.getPixels();
		f = (double) w / src.getWidth();
		/* the gradient of 2 x 2 pixels (at the corner between them) */
		int gw = w - 1, gh = h - 1;
		float[] mag = new float[gw * gh], ang = new float[gw * gh];
		double tau = Math.toRadians(22.5), rho = 2 / Math.sin(tau);
		float maxMag = 0;
		for (int y = 0; y < gh; y++) {
			for (int x = 0; x < gw; x++) {
				double a = v[y * w + x], b = v[y * w + x + 1], c = v[(y + 1) * w + x], d = v[(y + 1) * w + x + 1];
				double gx = (b + d - a - c) / 2, gy = (c + d - a - b) / 2;
				int i = y * gw + x;
				mag[i] = (float) Math.hypot(gx, gy);
				/* the level-line angle (along the edge) */
				ang[i] = (float) Math.atan2(gx, -gy);
				maxMag = Math.max(maxMag, mag[i]);
			}
		}
		/* the pixels by decreasing gradient (1024 bins) */
		int bins = 1024;
		int[] count = new int[bins + 1];
		for (float m : mag) {
			if (m > rho) {
				count[Math.min(bins - 1, (int) (m / maxMag * bins))]++;
			}
		}
		int[] start = new int[bins + 1];
		for (int k = bins - 1; k >= 0; k--) {
			start[k] = start[k + 1] + count[k + 1];
		}
		int total = start[0] + count[0];
		int[] order = new int[total], fill = start.clone();
		for (int i = 0; i < mag.length; i++) {
			if (mag[i] > rho) {
				order[fill[Math.min(bins - 1, (int) (mag[i] / maxMag * bins))]++] = i;
			}
		}
		boolean[] used = new boolean[mag.length];
		double minLength = 0.03 * Math.max(w, h);
		List<double[]> out = new ArrayList<>();
		int[] region = new int[mag.length];
		for (int seed : order) {
			if (used[seed]) {
				continue;
			}
			/* region growing: 8 neighbors within tau of the region angle */
			int n = 0;
			region[n++] = seed;
			used[seed] = true;
			double sc = Math.cos(ang[seed]), ss = Math.sin(ang[seed]), theta = ang[seed];
			for (int r = 0; r < n; r++) {
				int px = region[r] % gw, py = region[r] / gw;
				for (int dy = -1; dy <= 1; dy++) {
					for (int dx = -1; dx <= 1; dx++) {
						int qx = px + dx, qy = py + dy;
						if (qx < 0 || qy < 0 || qx >= gw || qy >= gh) {
							continue;
						}
						int q = qy * gw + qx;
						if (used[q] || mag[q] <= rho) {
							continue;
						}
						double diff = Math.abs(Math.IEEEremainder(ang[q] - theta, 2 * Math.PI));
						if (diff <= tau) {
							used[q] = true;
							region[n++] = q;
							sc += Math.cos(ang[q]);
							ss += Math.sin(ang[q]);
							theta = Math.atan2(ss, sc);
						}
					}
				}
			}
			if (n < minLength) {
				continue;
			}
			double[] seg = rectangle(region, n, gw, mag, theta);
			if (seg != null && Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) >= minLength) {
				/* the gradient lies at the corner between 4 pixels: +1 in ImageJ coordinates of the reduced copy */
				out.add(new double[] { (seg[0] + 1) / f, (seg[1] + 1) / f, (seg[2] + 1) / f, (seg[3] + 1) / f });
			}
		}
		return out;
	}

	/* the segment of a region (its long axis), null if the region is not narrow and dense */
	private static double[] rectangle(int[] region, int n, int gw, float[] mag, double theta) {
		double sw = 0, cx = 0, cy = 0;
		for (int i = 0; i < n; i++) {
			double m = mag[region[i]];
			cx += m * (region[i] % gw);
			cy += m * (region[i] / gw);
			sw += m;
		}
		cx /= sw;
		cy /= sw;
		/* the direction: the principal axis of the weighted pixels (more exact than the mean gradient direction) */
		double sxx = 0, sxy = 0, syy = 0;
		for (int i = 0; i < n; i++) {
			double m = mag[region[i]], x = region[i] % gw - cx, y = region[i] / gw - cy;
			sxx += m * x * x;
			sxy += m * x * y;
			syy += m * y * y;
		}
		double axis = 0.5 * Math.atan2(2 * sxy, sxx - syy);
		if (Math.abs(Math.IEEEremainder(axis - theta, Math.PI)) > Math.toRadians(22.5)) {
			/* a short, wide region: the gradient direction */
			axis = theta;
		}
		double dx = Math.cos(axis), dy = Math.sin(axis), lmin = Double.MAX_VALUE, lmax = -Double.MAX_VALUE, wmin = Double.MAX_VALUE, wmax = -Double.MAX_VALUE;
		for (int i = 0; i < n; i++) {
			double x = region[i] % gw - cx, y = region[i] / gw - cy;
			double l = x * dx + y * dy, ww = -x * dy + y * dx;
			lmin = Math.min(lmin, l);
			lmax = Math.max(lmax, l);
			wmin = Math.min(wmin, ww);
			wmax = Math.max(wmax, ww);
		}
		double len = lmax - lmin + 1, width = wmax - wmin + 1;
		/* narrow (a line, not a blob) and dense (not a curve; the stair of a slightly inclined edge fills about 60 %) */
		if (len < 4 * width || n < 0.5 * len * width) {
			return null;
		}
		return new double[] { cx + lmin * dx, cy + lmin * dy, cx + lmax * dx, cy + lmax * dy };
	}

	/* ---------------------------------------------------------------- vanishing points */

	/*
	 * the vanishing point (homogeneous, normalized coordinates) that most (by
	 * length) of the segments point to within the tolerance, refined with them;
	 * null if fewer than minSegments agree. Vanishing points closer to the image
	 * center than minDist (in half image sizes) are not accepted: a few short
	 * segments may agree by chance on a point near the image (a strong, wrong
	 * correction).
	 */
	static double[] vanishingPointRansac(List<double[]> segs, int w, int h, double toleranceDegrees, int minSegments, double minDist, List<double[]> inliers) {
		if (segs.size() < Math.max(2, minSegments)) {
			return null;
		}
		double cx = w / 2.0, cy = h / 2.0, s = Math.max(w, h) / 2.0, tol = Math.toRadians(toleranceDegrees), total = 0;
		for (double[] seg : segs) {
			total += length(seg);
		}
		Random random = new Random(42);
		double best = 0;
		double[] bestV = null;
		for (int it = 0; it < 2000; it++) {
			double[] a = pick(segs, total, random), b = pick(segs, total, random);
			if (a == b) {
				continue;
			}
			double[] v = cross(line(a, cx, cy, s), line(b, cx, cy, s));
			if (Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) < 1e-12 || tooClose(v, minDist)) {
				continue;
			}
			double score = 0;
			for (double[] seg : segs) {
				if (agrees(seg, v, cx, cy, s, tol)) {
					score += length(seg);
				}
			}
			if (score > best) {
				best = score;
				bestV = v;
			}
		}
		if (bestV == null) {
			return null;
		}
		List<double[]> in = new ArrayList<>();
		for (double[] seg : segs) {
			if (agrees(seg, bestV, cx, cy, s, tol)) {
				in.add(seg);
			}
		}
		if (in.size() < minSegments) {
			return null;
		}
		double[] v = LensLines.vanishingPoint(in, cx, cy, s);
		in.clear();
		for (double[] seg : segs) {
			if (agrees(seg, v, cx, cy, s, tol)) {
				in.add(seg);
			}
		}
		if (in.size() < minSegments) {
			return null;
		}
		v = LensLines.vanishingPoint(in, cx, cy, s);
		if (tooClose(v, minDist)) {
			return null;
		}
		inliers.addAll(in);
		return v;
	}

	private static boolean tooClose(double[] v, double minDist) {
		double n = Math.hypot(v[0], v[1]);
		return n < 1e-12 || Math.abs(v[2]) / n > 1 / minDist;
	}

	private static double length(double[] seg) {
		return Math.hypot(seg[2] - seg[0], seg[3] - seg[1]);
	}

	private static double[] pick(List<double[]> segs, double total, Random random) {
		double r = random.nextDouble() * total;
		for (double[] seg : segs) {
			r -= length(seg);
			if (r <= 0) {
				return seg;
			}
		}
		return segs.get(segs.size() - 1);
	}

	/* the homogeneous line through the normalized end points (a^2 + b^2 = 1) */
	private static double[] line(double[] seg, double cx, double cy, double s) {
		double x1 = (seg[0] - cx) / s, y1 = (seg[1] - cy) / s, x2 = (seg[2] - cx) / s, y2 = (seg[3] - cy) / s;
		double a = y1 - y2, b = x2 - x1, c = x1 * y2 - x2 * y1, n = Math.hypot(a, b);
		return new double[] { a / n, b / n, c / n };
	}

	/* the segment points to the vanishing point within the tolerance */
	private static boolean agrees(double[] seg, double[] v, double cx, double cy, double s, double tol) {
		double mx = ((seg[0] + seg[2]) / 2 - cx) / s, my = ((seg[1] + seg[3]) / 2 - cy) / s;
		double dx = seg[2] - seg[0], dy = seg[3] - seg[1], tx, ty;
		if (Math.abs(v[2]) < 1e-9) {
			tx = v[0];
			ty = v[1];
		} else {
			tx = v[0] / v[2] - mx;
			ty = v[1] / v[2] - my;
		}
		double cos = Math.abs(dx * tx + dy * ty) / (Math.hypot(dx, dy) * Math.hypot(tx, ty));
		return Math.acos(Math.min(1, cos)) <= tol;
	}

	private static double[] cross(double[] a, double[] b) {
		return new double[] { a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0] };
	}
}
