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

import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.Overlay;
import ij.gui.PolygonRoi;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;
import ij.process.ColorProcessor;
import ij.process.FloatPolygon;
import ij.process.ImageProcessor;

/**
 * The radial lens distortion from lines that are straight in the scene ("plumb
 * line" method): k1 (optionally k2, k3) and optionally the distortion center of
 * the Brown-Conrady model, fitted by Levenberg-Marquardt so that the points of
 * the lines lie on straight lines after the correction.
 * <p>
 * Lines do not determine the focal length: the fit uses half of the image
 * diagonal; for another focal length F the coefficients become k1 (F/f)^2, k2
 * (F/f)^4, k3 (F/f)^6 ({@link Result#lens(double)}). Points are pixel
 * coordinates with the center of the first pixel at 0 (OpenCV).
 */
public final class LensLines {

	/**
	 * @param f          the focal length of the coefficients (half of the image
	 *                   diagonal)
	 * @param cx         the distortion center x (center of the first pixel at 0)
	 * @param cy         the distortion center y
	 * @param k          the radial coefficients {k1, k2, k3}
	 * @param rmsBefore  the RMS distance of the points to their straight lines
	 *                   before the correction (pixels)
	 * @param rmsAfter   the same after the correction
	 */
	public record Result(double f, double cx, double cy, double[] k, double rmsBefore, double rmsAfter) {

		/**
		 * The lens with the focal length focal (NaN: the focal length of the fit),
		 * principal point in the convention of {@link CameraModel.Lens} (pixel edges).
		 */
		public CameraModel.Lens lens(double focal) {
			double F = Double.isNaN(focal) || focal <= 0 ? f : focal, s = (F / f) * (F / f);
			return new CameraModel.Lens(F, F, cx + 0.5, cy + 0.5, k[0] * s, k[1] * s * s, k[2] * s * s * s, 0, 0);
		}
	}

	private final List<double[][]> lines;
	private final int w, h, radial;
	private final boolean center;
	private final double f, cx0, cy0;
	private int iterations;

	private LensLines(List<double[][]> lines, int w, int h, int radial, boolean center) {
		this.lines = lines;
		this.w = w;
		this.h = h;
		this.radial = radial;
		this.center = center;
		f = Math.hypot(w, h) / 2;
		cx0 = (w - 1) / 2.0;
		cy0 = (h - 1) / 2.0;
	}

	/**
	 * The segmented and freehand lines of the selection and of the ROI Manager
	 * (pixel coordinates with the origin at the upper left image corner, as
	 * ImageJ), each with at least 3 points.
	 */
	public static List<double[][]> polylines(ImagePlus imp) {
		List<Roi> rois = new ArrayList<>();
		if (imp.getRoi() != null) {
			rois.add(imp.getRoi());
		}
		RoiManager rm = RoiManager.getInstance();
		if (rm != null) {
			for (Roi r : rm.getRoisAsArray()) {
				rois.add(r);
			}
		}
		List<double[][]> out = new ArrayList<>();
		List<String> seen = new ArrayList<>();
		for (Roi r : rois) {
			if (r.getType() != Roi.POLYLINE && r.getType() != Roi.FREELINE) {
				continue;
			}
			FloatPolygon p = r.getFloatPolygon();
			if (p.npoints < 3) {
				continue;
			}
			double[][] pts = new double[p.npoints][];
			StringBuilder key = new StringBuilder();
			for (int i = 0; i < p.npoints; i++) {
				pts[i] = new double[] { p.xpoints[i], p.ypoints[i] };
				key.append(p.xpoints[i]).append(',').append(p.ypoints[i]).append(';');
			}
			/* the selection is often also in the ROI Manager */
			if (!seen.contains(key.toString())) {
				seen.add(key.toString());
				out.add(pts);
			}
		}
		return out;
	}

	/**
	 * Fits the distortion to lines in ImageJ pixel coordinates (from
	 * {@link #polylines}).
	 *
	 * @param radial the number of radial coefficients (1 to 3)
	 * @param center true to fit the distortion center too (else the image center)
	 * @throws IllegalArgumentException if there are too few points, or the fitted
	 *                                  distortion folds back inside the image
	 */
	public static Result calibrate(List<double[][]> imageJLines, int width, int height, int radial, boolean center) {
		List<double[][]> used = new ArrayList<>();
		int points = 0;
		for (double[][] l : imageJLines) {
			if (l.length >= 3) {
				double[][] q = new double[l.length][];
				for (int i = 0; i < l.length; i++) {
					q[i] = new double[] { l[i][0] - 0.5, l[i][1] - 0.5 };
				}
				used.add(q);
				points += l.length;
			}
		}
		int params = radial + (center ? 2 : 0);
		/* each line uses 2 of its points for its own straight line */
		if (used.isEmpty() || points - 2 * used.size() < 2 * params) {
			throw new IllegalArgumentException("Too few points: " + used.size() + " lines with at least 3 points (" + points + " points) for " + params
					+ " parameters. Draw segmented lines with more points along edges that are straight in the scene.");
		}
		return new LensLines(used, width, height, radial, center).fit();
	}

	/* ---------------------------------------------------------------- model */

	private double[] k(double[] p) {
		return new double[] { p[0], radial > 1 ? p[1] : 0, radial > 2 ? p[2] : 0 };
	}

	private double cx(double[] p) {
		return cx0 + (center ? p[radial] : 0);
	}

	private double cy(double[] p) {
		return cy0 + (center ? p[radial + 1] : 0);
	}

	/* the explicit undistortion of the first stage (defined for all parameters) */
	private double[] explicitUndistort(double[] p, double x, double y) {
		double cx = cx(p), cy = cy(p), dx = x - cx, dy = y - cy, s = (dx * dx + dy * dy) / (f * f), fac = 1, sp = 1;
		for (int i = 0; i < radial; i++) {
			sp *= s;
			fac += p[i] * sp;
		}
		return new double[] { cx + dx * fac, cy + dy * fac };
	}

	/* the Brown-Conrady coefficients closest to the explicit undistortion over the radii of the image */
	private double[] toBrown(double[] a) {
		double cx = cx(a), cy = cy(a), rmax = 0;
		for (double[] q : new double[][] { { -0.5, -0.5 }, { w - 0.5, -0.5 }, { -0.5, h - 0.5 }, { w - 0.5, h - 0.5 } }) {
			rmax = Math.max(rmax, Math.hypot(q[0] - cx, q[1] - cy) / f);
		}
		double[][] m = new double[radial][radial];
		double[] b = new double[radial];
		for (int i = 1; i <= 400; i++) {
			double rd = rmax * i / 400, s = rd * rd, fac = 1, sp = 1;
			for (int j = 0; j < radial; j++) {
				sp *= s;
				fac += a[j] * sp;
			}
			double ru = rd * fac, t = ru;
			/* rd - ru = k1 ru^3 + k2 ru^5 + k3 ru^7 */
			double[] row = new double[radial];
			for (int j = 0; j < radial; j++) {
				t *= ru * ru;
				row[j] = t;
			}
			for (int j = 0; j < radial; j++) {
				for (int l = 0; l < radial; l++) {
					m[j][l] += row[j] * row[l];
				}
				b[j] += row[j] * (rd - ru);
			}
		}
		double[] k = solve(m, b), out = a.clone();
		if (k != null) {
			System.arraycopy(k, 0, out, 0, radial);
		}
		return out;
	}

	private static double radial(double[] k, double r) {
		double s = r * r;
		return r * (1 + s * (k[0] + s * (k[1] + s * k[2])));
	}

	private static double slope(double[] k, double r) {
		double s = r * r;
		return 1 + s * (3 * k[0] + s * (5 * k[1] + s * 7 * k[2]));
	}

	/* the normalized radius where the radial distortion stops growing (infinity: up to 10) */
	static double foldRadius(double[] k) {
		double step = 0.005, lo = 0;
		for (double r = step; r <= 10 + 1e-9; r += step) {
			if (slope(k, r) <= 0) {
				double hi = r;
				for (int i = 0; i < 60; i++) {
					double m = (lo + hi) / 2;
					if (slope(k, m) > 0) {
						lo = m;
					} else {
						hi = m;
					}
				}
				return lo;
			}
			lo = r;
		}
		return Double.POSITIVE_INFINITY;
	}

	/* the undistorted radius on the increasing branch (NaN beyond the fold) */
	private static double undistortRadius(double[] k, double rd, double fold) {
		double lo = 0, hi;
		if (Double.isInfinite(fold)) {
			hi = Math.max(rd, 1e-3);
			while (radial(k, hi) < rd) {
				hi *= 2;
				if (hi > 1e6) {
					return Double.NaN;
				}
			}
		} else {
			hi = fold;
			if (radial(k, hi) <= rd) {
				return Double.NaN;
			}
		}
		double r = Math.min(rd, hi);
		for (int i = 0; i < 100; i++) {
			double g = radial(k, r) - rd;
			if (g > 0) {
				hi = r;
			} else {
				lo = r;
			}
			double d = slope(k, r), n = d > 0 ? r - g / d : Double.NaN;
			double next = n > lo && n < hi ? n : (lo + hi) / 2;
			if (Math.abs(next - r) < 1e-15 * (1 + r)) {
				return next;
			}
			r = next;
		}
		return r;
	}

	private double[] undistortPixel(double[] p, double x, double y, double fold) {
		double cx = cx(p), cy = cy(p), xd = (x - cx) / f, yd = (y - cy) / f, rd = Math.hypot(xd, yd);
		if (rd == 0) {
			return new double[] { cx, cy };
		}
		double r = undistortRadius(k(p), rd, fold);
		return Double.isNaN(r) ? null : new double[] { xd * r / rd * f + cx, yd * r / rd * f + cy };
	}

	private boolean invertibleInImage(double[] p) {
		double[] k = k(p);
		double fold = foldRadius(k);
		if (Double.isInfinite(fold)) {
			return true;
		}
		double foldD = radial(k, fold);
		for (double[] q : new double[][] { { -0.5, -0.5 }, { w - 0.5, -0.5 }, { -0.5, h - 0.5 }, { w - 0.5, h - 0.5 } }) {
			if (Math.hypot(q[0] - cx(p), q[1] - cy(p)) / f >= foldD) {
				return false;
			}
		}
		return true;
	}

	/*
	 * the distances of the corrected points to the straight line of each line,
	 * scaled by the length of the line before and after the correction (a
	 * shrinking correction is not preferred); null if a point has no position
	 */
	private double[] residuals(double[] p, boolean explicit) {
		int n = 0;
		for (double[][] l : lines) {
			n += l.length;
		}
		double[] r = new double[n];
		int idx = 0;
		double fold = explicit ? 0 : foldRadius(k(p));
		for (double[][] l : lines) {
			double[][] u = new double[l.length][];
			for (int i = 0; i < l.length; i++) {
				u[i] = explicit ? explicitUndistort(p, l[i][0], l[i][1]) : undistortPixel(p, l[i][0], l[i][1], fold);
				if (u[i] == null) {
					return null;
				}
			}
			double[] d = distances(u);
			double s = scale(l, u);
			for (double v : d) {
				r[idx++] = v * s;
			}
		}
		return r;
	}

	private static double scale(double[][] l, double[][] u) {
		double lu = Math.hypot(u[u.length - 1][0] - u[0][0], u[u.length - 1][1] - u[0][1]);
		double ld = Math.hypot(l[l.length - 1][0] - l[0][0], l[l.length - 1][1] - l[0][1]);
		return lu > 0 ? ld / lu : 1;
	}

	/* the signed distances of the points to their straight line (total least squares) */
	static double[] distances(double[][] pts) {
		double mx = 0, my = 0;
		for (double[] q : pts) {
			mx += q[0];
			my += q[1];
		}
		mx /= pts.length;
		my /= pts.length;
		double sxx = 0, sxy = 0, syy = 0;
		for (double[] q : pts) {
			double dx = q[0] - mx, dy = q[1] - my;
			sxx += dx * dx;
			sxy += dx * dy;
			syy += dy * dy;
		}
		double angle = 0.5 * Math.atan2(2 * sxy, sxx - syy), nx = -Math.sin(angle), ny = Math.cos(angle);
		double[] d = new double[pts.length];
		for (int i = 0; i < pts.length; i++) {
			d[i] = (pts[i][0] - mx) * nx + (pts[i][1] - my) * ny;
		}
		return d;
	}

	/* the RMS distance of all points (lines weighted by their points), p null: before the correction */
	private double rms(double[] p) {
		double s = 0;
		int n = 0;
		double fold = p == null ? 0 : foldRadius(k(p));
		for (double[][] l : lines) {
			double[][] u = new double[l.length][];
			for (int i = 0; i < l.length; i++) {
				u[i] = p == null ? l[i] : undistortPixel(p, l[i][0], l[i][1], fold);
				if (u[i] == null) {
					return Double.NaN;
				}
			}
			double sc = scale(l, u);
			for (double v : distances(u)) {
				s += v * v * sc * sc;
				n++;
			}
		}
		return Math.sqrt(s / n);
	}

	/* ---------------------------------------------------------------- the corrected image */

	/** The extent of the corrected image. */
	public static final String[] EXTENTS = { "Rectilinear (largest rectangle without empty areas)", "Whole image (larger)", "Same size as the photo" };

	/* the undistorted position (OpenCV coordinates) of a distorted one, null beyond the fold */
	private static double[] undistort(Result r, double x, double y, double fold) {
		double xd = (x - r.cx) / r.f, yd = (y - r.cy) / r.f, rd = Math.hypot(xd, yd);
		if (rd == 0) {
			return new double[] { r.cx, r.cy };
		}
		double ru = undistortRadius(r.k, rd, fold);
		return Double.isNaN(ru) ? null : new double[] { xd * ru / rd * r.f + r.cx, yd * ru / rd * r.f + r.cy };
	}

	/* the corrected points of a line in ImageJ coordinates (the first pixel center at 0.5) */
	static double[][] corrected(Result r, double[][] l) {
		double fold = foldRadius(r.k);
		List<double[]> out = new ArrayList<>();
		for (double[] q : l) {
			double[] u = undistort(r, q[0] - 0.5, q[1] - 0.5, fold);
			if (u != null) {
				out.add(new double[] { u[0] + 0.5, u[1] + 0.5 });
			}
		}
		return out.toArray(new double[0][]);
	}

	/**
	 * The homography that makes the corrected lines horizontal and vertical (by the
	 * vanishing points of the lines closer to the horizontal and to the vertical; a
	 * direction needs two lines), shifted so that the transformed image starts at 0,
	 * or null if no direction has two lines.
	 *
	 * @throws IllegalArgumentException if the lines meet inside the image
	 */
	public static Homography perspective(Result r, List<double[][]> imageJLines, int w, int h) {
		List<double[]> hor = new ArrayList<>(), ver = new ArrayList<>();
		for (double[][] l : imageJLines) {
			double[][] u = corrected(r, l);
			if (u.length >= 2) {
				double[] seg = segment(u);
				if (Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) >= 1) {
					(Math.abs(seg[2] - seg[0]) >= Math.abs(seg[3] - seg[1]) ? hor : ver).add(seg);
				}
			}
		}
		if (hor.size() < 2 && ver.size() < 2) {
			return null;
		}
		double cx = w / 2.0, cy = h / 2.0, s = Math.max(w, h) / 2.0;
		return upright(hor.size() >= 2 ? vanishingPoint(hor, cx, cy, s) : null, ver.size() >= 2 ? vanishingPoint(ver, cx, cy, s) : null, w, h);
	}

	/**
	 * The homography that makes lines through the vanishing point vx horizontal and
	 * lines through vy vertical (homogeneous, coordinates normalized to the image:
	 * center 0, half of the longer side 1; null keeps that direction), keeping the
	 * scale at the image center, shifted so that the transformed image starts at 0.
	 *
	 * @throws IllegalArgumentException if the lines meet inside the image
	 */
	public static Homography upright(double[] vx, double[] vy, int w, int h) {
		double cx = w / 2.0, cy = h / 2.0, s = Math.max(w, h) / 2.0;
		if (vx == null) {
			vx = new double[] { 1, 0, 0 };
		}
		if (vy == null) {
			vy = new double[] { 0, 1, 0 };
		}
		/* the inverse maps (1,0,0) to vx, (0,1,0) to vy and (0,0,1) to the center, keeping the scale and orientation at the center */
		double lx = Math.hypot(vx[0], vx[1]), ly = Math.hypot(vy[0], vy[1]);
		if (lx < 1e-12 || ly < 1e-12) {
			throw new IllegalArgumentException("A vanishing point of the lines lies at the image center.");
		}
		double alpha = Math.copySign(1 / lx, vx[0]), beta = Math.copySign(1 / ly, vy[1]);
		Homography hn = new Homography(alpha * vx[0], beta * vy[0], 0, alpha * vx[1], beta * vy[1], 0, alpha * vx[2], beta * vy[2], 1).inverse();
		Homography hom = Homography.scaling(s, s).times(hn).times(new Homography(1 / s, 0, -cx / s, 0, 1 / s, -cy / s, 0, 0, 1));
		/* the transformed image from 0 (the lines must not meet inside the image) */
		double side = Math.signum(hom.w(cx, cy)), minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
		for (int i = 0; i <= 32; i++) {
			double t = i / 32.0;
			for (double[] q : new double[][] { { t * w, 0 }, { t * w, h }, { 0, t * h }, { w, t * h } }) {
				if (hom.w(q[0], q[1]) * side <= 0) {
					throw new IllegalArgumentException("The lines meet inside the image: the perspective cannot be corrected for the whole image.");
				}
				double[] e = hom.apply(q[0], q[1]);
				minX = Math.min(minX, e[0]);
				minY = Math.min(minY, e[1]);
			}
		}
		return Homography.translation(-Math.floor(minX), -Math.floor(minY)).times(hom);
	}

	/* the segment of the straight line through the points (total least squares) between the projections of the end points */
	static double[] segment(double[][] pts) {
		double mx = 0, my = 0;
		for (double[] q : pts) {
			mx += q[0];
			my += q[1];
		}
		mx /= pts.length;
		my /= pts.length;
		double sxx = 0, sxy = 0, syy = 0;
		for (double[] q : pts) {
			double dx = q[0] - mx, dy = q[1] - my;
			sxx += dx * dx;
			sxy += dx * dy;
			syy += dy * dy;
		}
		double angle = 0.5 * Math.atan2(2 * sxy, sxx - syy), ux = Math.cos(angle), uy = Math.sin(angle);
		double[] a = pts[0], b = pts[pts.length - 1];
		double ta = (a[0] - mx) * ux + (a[1] - my) * uy, tb = (b[0] - mx) * ux + (b[1] - my) * uy;
		return new double[] { mx + ta * ux, my + ta * uy, mx + tb * ux, my + tb * uy };
	}

	/*
	 * the vanishing point (homogeneous, normalized coordinates) of segments: the
	 * point with the least squared distance to their lines weighted by the lengths
	 * (the eigenvector of the smallest eigenvalue)
	 */
	static double[] vanishingPoint(List<double[]> segs, double cx, double cy, double s) {
		double[][] m = new double[3][3];
		for (double[] seg : segs) {
			double x1 = (seg[0] - cx) / s, y1 = (seg[1] - cy) / s, x2 = (seg[2] - cx) / s, y2 = (seg[3] - cy) / s;
			double a = y1 - y2, b = x2 - x1, c = x1 * y2 - x2 * y1, n = Math.hypot(a, b), wt = Math.hypot(seg[2] - seg[0], seg[3] - seg[1]) / s;
			double[] l = { a / n, b / n, c / n };
			for (int i = 0; i < 3; i++) {
				for (int j = 0; j < 3; j++) {
					m[i][j] += wt * l[i] * l[j];
				}
			}
		}
		return smallestEigenvector(m);
	}

	/* the unit eigenvector of the smallest eigenvalue of a symmetric 3 x 3 matrix (Jacobi rotations) */
	static double[] smallestEigenvector(double[][] a0) {
		double[][] a = { a0[0].clone(), a0[1].clone(), a0[2].clone() }, v = { { 1, 0, 0 }, { 0, 1, 0 }, { 0, 0, 1 } };
		for (int sweep = 0; sweep < 50; sweep++) {
			double off = a[0][1] * a[0][1] + a[0][2] * a[0][2] + a[1][2] * a[1][2];
			if (off < 1e-30) {
				break;
			}
			for (int p = 0; p < 2; p++) {
				for (int q = p + 1; q < 3; q++) {
					if (Math.abs(a[p][q]) < 1e-300) {
						continue;
					}
					double theta = (a[q][q] - a[p][p]) / (2 * a[p][q]);
					double t = Math.signum(theta) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
					if (theta == 0) {
						t = 1;
					}
					double c = 1 / Math.sqrt(t * t + 1), sn = t * c;
					for (int k = 0; k < 3; k++) {
						double akp = a[k][p], akq = a[k][q];
						a[k][p] = c * akp - sn * akq;
						a[k][q] = sn * akp + c * akq;
					}
					for (int k = 0; k < 3; k++) {
						double apk = a[p][k], aqk = a[q][k];
						a[p][k] = c * apk - sn * aqk;
						a[q][k] = sn * apk + c * aqk;
					}
					for (int k = 0; k < 3; k++) {
						double vkp = v[k][p], vkq = v[k][q];
						v[k][p] = c * vkp - sn * vkq;
						v[k][q] = sn * vkp + c * vkq;
					}
				}
			}
		}
		int k = 0;
		for (int i = 1; i < 3; i++) {
			if (a[i][i] < a[k][k]) {
				k = i;
			}
		}
		double[] e = { v[0][k], v[1][k], v[2][k] };
		double n = Math.sqrt(e[0] * e[0] + e[1] * e[1] + e[2] * e[2]);
		return new double[] { e[0] / n, e[1] / n, e[2] / n };
	}

	/* the corrected border of the photo (n points per side, ImageJ coordinates), transformed by the homography; null if a point has none */
	private static double[][] border(Result r, int w, int h, int n, Homography after) {
		double fold = foldRadius(r.k);
		double[][] border = new double[4 * (n + 1)][];
		int k = 0;
		double side = after == null ? 1 : Math.signum(after.w(r.cx + 0.5, r.cy + 0.5));
		for (int i = 0; i <= n; i++) {
			double tx = -0.5 + i * (double) w / n, ty = -0.5 + i * (double) h / n;
			for (double[] q : new double[][] { { tx, -0.5 }, { tx, h - 0.5 }, { -0.5, ty }, { w - 0.5, ty } }) {
				double[] u = undistort(r, q[0], q[1], fold);
				if (u == null) {
					return null;
				}
				double[] e = { u[0] + 0.5, u[1] + 0.5 };
				if (after != null) {
					if (after.w(e[0], e[1]) * side <= 0) {
						return null;
					}
					e = after.apply(e[0], e[1]);
				}
				border[k++] = e;
			}
		}
		return border;
	}

	/**
	 * The bounds {left, top, width, height} of the corrected image for one of the
	 * {@link #EXTENTS} (in the coordinates of the corrected image transformed by the
	 * homography, null: none).
	 */
	public static int[] bounds(Result r, int extent, int w, int h, Homography after) {
		if (extent == 2) {
			double[] m = after == null ? new double[] { w / 2.0, h / 2.0 } : after.apply(r.cx + 0.5, r.cy + 0.5);
			return new int[] { (int) Math.round(m[0] - w / 2.0), (int) Math.round(m[1] - h / 2.0), w, h };
		}
		double[][] border = border(r, w, h, 256, after);
		if (border == null) {
			return new int[] { 0, 0, w, h };
		}
		if (extent == 1) {
			double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
			for (double[] q : border) {
				minX = Math.min(minX, q[0]);
				maxX = Math.max(maxX, q[0]);
				minY = Math.min(minY, q[1]);
				maxY = Math.max(maxY, q[1]);
			}
			/* at most 4 times the pixels of the photo (the corners of a strong barrel distortion stretch far out) */
			double bw = maxX - minX, bh = maxY - minY, f = Math.sqrt(4.0 * w * h / (bw * bh));
			if (f < 1) {
				double mx = (minX + maxX) / 2, my = (minY + maxY) / 2;
				bw *= f;
				bh *= f;
				minX = mx - bw / 2;
				minY = my - bh / 2;
			}
			int left = (int) Math.floor(minX), top = (int) Math.floor(minY);
			return new int[] { left, top, (int) Math.ceil(minX + bw) - left, (int) Math.ceil(minY + bh) - top };
		}
		/* the largest rectangle without empty areas: about the principal point, then about centers around it */
		double[] center = { r.cx + 0.5, r.cy + 0.5 };
		if (after != null) {
			center = after.apply(center[0], center[1]);
		}
		double[] best = rectangle(border, center[0], center[1], 400);
		double step = 0.4 * Math.max(w, h) / 14;
		for (int pass = 0; pass < 3; pass++) {
			double bx = best[0], by = best[1];
			for (int i = -7; i <= 7; i++) {
				for (int j = -7; j <= 7; j++) {
					double[] c = rectangle(border, bx + i * step, by + j * step, 100);
					if (c[2] * c[3] > best[2] * best[3]) {
						best = c;
					}
				}
			}
			step /= 7;
		}
		best = rectangle(border, best[0], best[1], 800);
		int left = (int) Math.ceil(best[0] - best[2]), top = (int) Math.ceil(best[1] - best[3]);
		int right = (int) Math.floor(best[0] + best[2]), bottom = (int) Math.floor(best[1] + best[3]);
		return new int[] { left, top, Math.max(1, right - left), Math.max(1, bottom - top) };
	}

	/* the largest rectangle {cx, cy, half width, half height} about a center without a border point inside (0 if the center is outside) */
	private static double[] rectangle(double[][] border, double cx, double cy, int ratios) {
		if (!inside(border, cx, cy)) {
			return new double[] { cx, cy, 0, 0 };
		}
		double best = -1, bestA = 0, bestB = 0;
		for (int i = 0; i <= ratios; i++) {
			double ratio = Math.exp(Math.log(0.125) + i * Math.log(64) / ratios), sr = Math.sqrt(ratio), s = Double.MAX_VALUE;
			for (double[] q : border) {
				s = Math.min(s, Math.max(Math.abs(q[0] - cx) / sr, Math.abs(q[1] - cy) * sr));
			}
			if (s * s > best) {
				best = s * s;
				bestA = s * sr;
				bestB = s / sr;
			}
		}
		return new double[] { cx, cy, bestA, bestB };
	}

	/* the border points (in the order of border()) as a closed polygon: the point inside */
	private static boolean inside(double[][] border, double x, double y) {
		int n = border.length / 4;
		double[][] poly = new double[4 * n][];
		for (int i = 0; i < n; i++) {
			poly[i] = border[4 * i];
			poly[n + i] = border[4 * i + 3];
			poly[2 * n + i] = border[4 * (n - 1 - i) + 1];
			poly[3 * n + i] = border[4 * (n - 1 - i) + 2];
		}
		boolean in = false;
		for (int i = 0, j = poly.length - 1; i < poly.length; j = i++) {
			if ((poly[i][1] > y) != (poly[j][1] > y) && x < (poly[j][0] - poly[i][0]) * (y - poly[i][1]) / (poly[j][1] - poly[i][1]) + poly[i][0]) {
				in = !in;
			}
		}
		return in;
	}

	/**
	 * The corrected image (all slices, bilinear): without the distortion, transformed
	 * by the homography (null: none), the part of the bounds; with the corrected
	 * lines as an overlay (lines null: none).
	 */
	public static ImagePlus render(ImagePlus imp, Result r, int[] b, Homography after, List<double[][]> lines) {
		int w = b[2], h = b[3];
		Homography back = after == null ? null : after.inverse();
		double side = back == null ? 1 : Math.signum(back.w(b[0] + w / 2.0, b[1] + h / 2.0));
		double fold = foldRadius(r.k), fold2 = fold * fold;
		/* the source position (OpenCV coordinates) of each pixel center, NaN: none */
		float[] sx = new float[w * h], sy = new float[w * h];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				double ux = x + 0.5 + b[0], uy = y + 0.5 + b[1];
				int i = y * w + x;
				sx[i] = Float.NaN;
				if (back != null) {
					if (back.w(ux, uy) * side <= 0) {
						continue;
					}
					double[] q = back.apply(ux, uy);
					ux = q[0];
					uy = q[1];
				}
				double nx = (ux - 0.5 - r.cx) / r.f, ny = (uy - 0.5 - r.cy) / r.f, r2 = nx * nx + ny * ny;
				if (r2 >= fold2) {
					continue;
				}
				double fac = 1 + r2 * (r.k[0] + r2 * (r.k[1] + r2 * r.k[2]));
				sx[i] = (float) (nx * fac * r.f + r.cx);
				sy[i] = (float) (ny * fac * r.f + r.cy);
			}
		}
		int sw = imp.getWidth(), sh = imp.getHeight();
		ImageStack in = imp.getStack(), out = new ImageStack(w, h);
		for (int sl = 1; sl <= in.getSize(); sl++) {
			ImageProcessor ip = in.getProcessor(sl);
			/* indexed colors: interpolating the indices would mix unrelated colors */
			if (ip instanceof ij.process.ByteProcessor && ip.isColorLut() && !ip.isPseudoColorLut()) {
				ip = ip.convertToRGB();
			}
			ImageProcessor op = ip.createProcessor(w, h);
			ip.setInterpolationMethod(ImageProcessor.BILINEAR);
			boolean rgb = ip instanceof ColorProcessor;
			for (int i = 0; i < w * h; i++) {
				double x = sx[i], y = sy[i];
				if (Double.isNaN(x) || x < -0.5 || y < -0.5 || x > sw - 0.5 || y > sh - 0.5) {
					continue;
				}
				if (rgb) {
					op.set(i, ((ColorProcessor) ip).getInterpolatedRGBPixel(x, y));
				} else {
					op.setf(i, (float) ip.getInterpolatedPixel(x, y));
				}
			}
			out.addSlice(in.getSliceLabel(sl), op);
		}
		ImagePlus res = new ImagePlus(imp.getTitle().replaceAll("\\.[A-Za-z0-9]+$", "") + (after != null ? "_rectified" : "_undistorted"), out);
		res.setDimensions(imp.getNChannels(), imp.getNSlices(), imp.getNFrames());
		if (lines != null) {
			Overlay o = new Overlay();
			for (double[][] l : lines) {
				double[][] u = corrected(r, l);
				float[] x = new float[u.length], y = new float[u.length];
				for (int i = 0; i < u.length; i++) {
					double[] e = after == null ? u[i] : after.apply(u[i][0], u[i][1]);
					x[i] = (float) (e[0] - b[0]);
					y[i] = (float) (e[1] - b[1]);
				}
				if (u.length >= 2) {
					PolygonRoi p = new PolygonRoi(x, y, u.length, Roi.POLYLINE);
					p.setStrokeColor(java.awt.Color.cyan);
					p.setStrokeWidth(2);
					o.add(p);
				}
			}
			res.setOverlay(o);
		}
		return res;
	}

	/** A plane projective transform of pixel coordinates (row-major 3 x 3). */
	public record Homography(double a, double b, double c, double d, double e, double f, double g, double h, double k) {

		static Homography translation(double dx, double dy) {
			return new Homography(1, 0, dx, 0, 1, dy, 0, 0, 1);
		}

		static Homography scaling(double sx, double sy) {
			return new Homography(sx, 0, 0, 0, sy, 0, 0, 0, 1);
		}

		/** The homogeneous w of a point (its sign tells the side of the vanishing line). */
		public double w(double x, double y) {
			return g * x + h * y + k;
		}

		public double[] apply(double x, double y) {
			double ww = w(x, y);
			return new double[] { (a * x + b * y + c) / ww, (d * x + e * y + f) / ww };
		}

		/** This transform after the other one. */
		public Homography times(Homography o) {
			double[] m = { a, b, c, d, e, f, g, h, k }, n = { o.a, o.b, o.c, o.d, o.e, o.f, o.g, o.h, o.k }, r = new double[9];
			for (int i = 0; i < 3; i++) {
				for (int j = 0; j < 3; j++) {
					r[i * 3 + j] = m[i * 3] * n[j] + m[i * 3 + 1] * n[3 + j] + m[i * 3 + 2] * n[6 + j];
				}
			}
			return of(r);
		}

		public Homography inverse() {
			double det = a * (e * k - f * h) - b * (d * k - f * g) + c * (d * h - e * g);
			if (det == 0 || !Double.isFinite(det)) {
				throw new IllegalArgumentException("The two directions of the lines are the same.");
			}
			return of(new double[] { (e * k - f * h) / det, (c * h - b * k) / det, (b * f - c * e) / det, (f * g - d * k) / det, (a * k - c * g) / det, (c * d - a * f) / det,
					(d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det });
		}

		private static Homography of(double[] r) {
			double s = Math.abs(r[8]) > 1e-12 ? r[8] : 1;
			return new Homography(r[0] / s, r[1] / s, r[2] / s, r[3] / s, r[4] / s, r[5] / s, r[6] / s, r[7] / s, r[8] / s);
		}
	}

	/* ---------------------------------------------------------------- Levenberg-Marquardt */

	private Result fit() {
		int n = radial + (center ? 2 : 0);
		/*
		 * 1. the explicit undistortion from no distortion (the inverse of the
		 * Brown-Conrady model is not defined beyond its fold); 2. the Brown-Conrady
		 * model from the closest coefficients
		 */
		double[] p = lm(new double[n], true);
		double[] brown = toBrown(p);
		if (residuals(brown, false) == null) {
			throw new IllegalArgumentException("The distortion of the lines cannot be expressed by the model (" + radial + " radial coefficient" + (radial > 1 ? "s" : "")
					+ ") over the whole image. Draw lines nearer to the image corners, or fit more radial coefficients.");
		}
		p = lm(brown, false);
		if (!invertibleInImage(p)) {
			double[] k = k(p);
			throw new IllegalArgumentException("The fitted distortion (k1 " + (float) k[0] + ", k2 " + (float) k[1] + ", k3 " + (float) k[2]
					+ ") folds back inside the image. Draw lines nearer to the image corners, or "
					+ (radial == 1 ? "fit k1 and k2." : "fit fewer radial coefficients" + (center ? " or the image center." : ".")));
		}
		return new Result(f, cx(p), cy(p), k(p), rms(null), rms(p));
	}

	private double[] lm(double[] p, boolean explicit) {
		int n = p.length;
		double[] r = residuals(p, explicit);
		double cost = dot(r, r), lambda = 1e-3;
		boolean converged = false;
		for (iterations = 0; !converged && iterations < 300; iterations++) {
			double[][] jac = jacobian(p, r, explicit);
			double[][] a = new double[n][n];
			double[] g = new double[n];
			for (int i = 0; i < n; i++) {
				for (int j = 0; j < n; j++) {
					a[i][j] = dot(jac[i], jac[j]);
				}
				g[i] = dot(jac[i], r);
			}
			boolean improved = false;
			while (lambda < 1e12) {
				double[][] m = new double[n][n];
				for (int i = 0; i < n; i++) {
					m[i] = a[i].clone();
					m[i][i] += lambda * (a[i][i] + 1e-12);
				}
				double[] step = solve(m, g);
				if (step == null) {
					lambda *= 10;
					continue;
				}
				double[] q = new double[n];
				for (int i = 0; i < n; i++) {
					q[i] = p[i] - step[i];
				}
				double[] rq = residuals(q, explicit);
				double cq = rq == null ? Double.POSITIVE_INFINITY : dot(rq, rq);
				if (cq < cost) {
					double gain = cost - cq;
					p = q;
					r = rq;
					cost = cq;
					lambda = Math.max(lambda / 3, 1e-12);
					improved = true;
					converged = gain < 1e-14 * (1 + cost);
					break;
				}
				lambda *= 4;
			}
			converged |= !improved;
		}
		return p;
	}

	/* the numerical Jacobian (central differences), one row per parameter */
	private double[][] jacobian(double[] p, double[] r, boolean explicit) {
		int n = p.length;
		double[][] jac = new double[n][];
		for (int i = 0; i < n; i++) {
			/* coefficients: relative to the normalized radius (at most about 1); center: pixels */
			double e = i < radial ? 1e-6 : 1e-3;
			double[] a = p.clone(), b = p.clone();
			a[i] += e;
			b[i] -= e;
			double[] ra = residuals(a, explicit), rb = residuals(b, explicit), row = new double[r.length];
			for (int k = 0; k < r.length; k++) {
				row[k] = ra != null && rb != null ? (ra[k] - rb[k]) / (2 * e) : ra != null ? (ra[k] - r[k]) / e : rb != null ? (r[k] - rb[k]) / e : 0;
			}
			jac[i] = row;
		}
		return jac;
	}

	private static double dot(double[] a, double[] b) {
		double s = 0;
		for (int i = 0; i < a.length; i++) {
			s += a[i] * b[i];
		}
		return s;
	}

	/* Gaussian elimination with partial pivoting (null: singular) */
	static double[] solve(double[][] m, double[] b) {
		int n = b.length;
		double[][] a = new double[n][];
		for (int i = 0; i < n; i++) {
			a[i] = new double[n + 1];
			System.arraycopy(m[i], 0, a[i], 0, n);
			a[i][n] = b[i];
		}
		for (int c = 0; c < n; c++) {
			int piv = c;
			for (int i = c + 1; i < n; i++) {
				if (Math.abs(a[i][c]) > Math.abs(a[piv][c])) {
					piv = i;
				}
			}
			if (Math.abs(a[piv][c]) < 1e-300) {
				return null;
			}
			double[] t = a[c];
			a[c] = a[piv];
			a[piv] = t;
			for (int i = c + 1; i < n; i++) {
				double k = a[i][c] / a[c][c];
				for (int j = c; j <= n; j++) {
					a[i][j] -= k * a[c][j];
				}
			}
		}
		double[] x = new double[n];
		for (int i = n - 1; i >= 0; i--) {
			double s = a[i][n];
			for (int j = i + 1; j < n; j++) {
				s -= a[i][j] * x[j];
			}
			x[i] = s / a[i][i];
		}
		return x;
	}
}
