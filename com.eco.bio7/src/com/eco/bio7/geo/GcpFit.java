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

/**
 * Ground control points (GCPs) and the transformations of the georeferencing:
 * the least squares fit of a method (as GDAL transforms) for the residuals of
 * the points, the options of gdalwarp.
 */
public final class GcpFit {

	/**
	 * A control point: the position in the image (pixel, line: the upper left
	 * corner of the image is 0, 0, the center of the first pixel 0.5, 0.5) and on
	 * the map.
	 */
	public record Gcp(double pixel, double line, double x, double y, boolean enabled) {

		public Gcp withEnabled(boolean e) {
			return new Gcp(pixel, line, x, y, e);
		}
	}

	/** The transformations of GDAL with the minimal number of points. */
	public enum Method {
		POLYNOMIAL1("Polynomial 1 (affine: shift, rotation, scale)", 3),
		POLYNOMIAL2("Polynomial 2 (curved distortions)", 6),
		POLYNOMIAL3("Polynomial 3 (strong distortions)", 10),
		TPS("Thin plate spline (rubber sheet, exact at the points)", 3),
		PROJECTIVE("Projective (oblique photo of a flat area)", 4);

		public final String label;
		public final int minPoints;

		Method(String label, int minPoints) {
			this.label = label;
			this.minPoints = minPoints;
		}

		/** The options of gdalwarp for the control points of the source (one method only). */
		public List<String> warpOptions() {
			return switch (this) {
			case POLYNOMIAL1 -> List.of("-order", "1");
			case POLYNOMIAL2 -> List.of("-order", "2");
			case POLYNOMIAL3 -> List.of("-order", "3");
			case TPS -> List.of("-tps");
			case PROJECTIVE -> List.of("-to", "SRC_METHOD=GCP_HOMOGRAPHY");
			};
		}
	}

	private GcpFit() {
	}

	/**
	 * The residuals of the points (dx, dy in map units: the fitted position minus
	 * the map position) of a fit of the enabled points. Null if there are too few
	 * points or they are degenerate (e.g., on a line). The thin plate spline is
	 * exact (residuals 0).
	 */
	public static double[][] residuals(List<Gcp> points, Method method) {
		List<Gcp> used = new ArrayList<>();
		for (Gcp g : points) {
			if (g.enabled()) {
				used.add(g);
			}
		}
		if (used.size() < method.minPoints) {
			return null;
		}
		double[][] r = new double[points.size()][2];
		if (method == Method.TPS) {
			return r;
		}
		Norm n = new Norm(used);
		Transform t = method == Method.PROJECTIVE ? projective(used, n) : polynomial(used, n, method.ordinal() + 1);
		if (t == null) {
			return null;
		}
		for (int i = 0; i < points.size(); i++) {
			Gcp g = points.get(i);
			double[] p = t.apply(n.u(g.pixel()), n.v(g.line()));
			r[i][0] = n.mapX(p[0]) - g.x();
			r[i][1] = n.mapY(p[1]) - g.y();
		}
		return r;
	}

	/** The root mean square of the residuals of the enabled points. */
	public static double rms(List<Gcp> points, double[][] residuals) {
		double s = 0;
		int k = 0;
		for (int i = 0; i < points.size(); i++) {
			if (points.get(i).enabled()) {
				s += residuals[i][0] * residuals[i][0] + residuals[i][1] * residuals[i][1];
				k++;
			}
		}
		return k == 0 ? Double.NaN : Math.sqrt(s / k);
	}

	@FunctionalInterface
	private interface Transform {
		double[] apply(double u, double v);
	}

	/* The coordinates centered and scaled (a stable fit with large map coordinates) */
	private static final class Norm {
		final double pu, pv, ps, mx, my, ms;

		Norm(List<Gcp> g) {
			double su = 0, sv = 0, sx = 0, sy = 0;
			for (Gcp p : g) {
				su += p.pixel();
				sv += p.line();
				sx += p.x();
				sy += p.y();
			}
			int n = g.size();
			pu = su / n;
			pv = sv / n;
			mx = sx / n;
			my = sy / n;
			double dp = 0, dm = 0;
			for (Gcp p : g) {
				dp = Math.max(dp, Math.max(Math.abs(p.pixel() - pu), Math.abs(p.line() - pv)));
				dm = Math.max(dm, Math.max(Math.abs(p.x() - mx), Math.abs(p.y() - my)));
			}
			ps = dp > 0 ? dp : 1;
			ms = dm > 0 ? dm : 1;
		}

		double u(double pixel) {
			return (pixel - pu) / ps;
		}

		double v(double line) {
			return (line - pv) / ps;
		}

		double x(double mapX) {
			return (mapX - mx) / ms;
		}

		double y(double mapY) {
			return (mapY - my) / ms;
		}

		double mapX(double x) {
			return mx + x * ms;
		}

		double mapY(double y) {
			return my + y * ms;
		}
	}

	private static double[] terms(double u, double v, int order) {
		double[] t = new double[(order + 1) * (order + 2) / 2];
		int k = 0;
		for (int d = 0; d <= order; d++) {
			for (int j = 0; j <= d; j++) {
				t[k++] = Math.pow(u, d - j) * Math.pow(v, j);
			}
		}
		return t;
	}

	private static Transform polynomial(List<Gcp> g, Norm n, int order) {
		int m = (order + 1) * (order + 2) / 2;
		double[][] a = new double[g.size()][];
		double[] bx = new double[g.size()], by = new double[g.size()];
		for (int i = 0; i < g.size(); i++) {
			Gcp p = g.get(i);
			a[i] = terms(n.u(p.pixel()), n.v(p.line()), order);
			bx[i] = n.x(p.x());
			by[i] = n.y(p.y());
		}
		double[] cx = leastSquares(a, bx, m), cy = leastSquares(a, by, m);
		if (cx == null || cy == null) {
			return null;
		}
		return (u, v) -> {
			double[] t = terms(u, v, order);
			double x = 0, y = 0;
			for (int k = 0; k < m; k++) {
				x += cx[k] * t[k];
				y += cy[k] * t[k];
			}
			return new double[] { x, y };
		};
	}

	/* x = (a u + b v + c) / (g u + h v + 1), y = (d u + e v + f) / (g u + h v + 1), linearized */
	private static Transform projective(List<Gcp> g, Norm n) {
		double[][] a = new double[2 * g.size()][];
		double[] b = new double[2 * g.size()];
		for (int i = 0; i < g.size(); i++) {
			Gcp p = g.get(i);
			double u = n.u(p.pixel()), v = n.v(p.line()), x = n.x(p.x()), y = n.y(p.y());
			a[2 * i] = new double[] { u, v, 1, 0, 0, 0, -u * x, -v * x };
			b[2 * i] = x;
			a[2 * i + 1] = new double[] { 0, 0, 0, u, v, 1, -u * y, -v * y };
			b[2 * i + 1] = y;
		}
		double[] h = leastSquares(a, b, 8);
		if (h == null) {
			return null;
		}
		return (u, v) -> {
			double w = h[6] * u + h[7] * v + 1;
			return new double[] { (h[0] * u + h[1] * v + h[2]) / w, (h[3] * u + h[4] * v + h[5]) / w };
		};
	}

	/* The normal equations, solved by Gaussian elimination with pivoting, null if singular */
	private static double[] leastSquares(double[][] a, double[] b, int m) {
		double[][] n = new double[m][m + 1];
		for (int r = 0; r < a.length; r++) {
			for (int i = 0; i < m; i++) {
				for (int j = 0; j < m; j++) {
					n[i][j] += a[r][i] * a[r][j];
				}
				n[i][m] += a[r][i] * b[r];
			}
		}
		double scale = 0;
		for (int i = 0; i < m; i++) {
			scale = Math.max(scale, Math.abs(n[i][i]));
		}
		for (int c = 0; c < m; c++) {
			int p = c;
			for (int r = c + 1; r < m; r++) {
				if (Math.abs(n[r][c]) > Math.abs(n[p][c])) {
					p = r;
				}
			}
			if (Math.abs(n[p][c]) <= 1e-10 * Math.max(scale, 1e-300)) {
				return null;
			}
			double[] t = n[c];
			n[c] = n[p];
			n[p] = t;
			for (int r = 0; r < m; r++) {
				if (r != c) {
					double f = n[r][c] / n[c][c];
					for (int k = c; k <= m; k++) {
						n[r][k] -= f * n[c][k];
					}
				}
			}
		}
		double[] x = new double[m];
		for (int i = 0; i < m; i++) {
			x[i] = n[i][m] / n[i][i];
		}
		return x;
	}
}
