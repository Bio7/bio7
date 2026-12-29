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
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * Image registration for mosaics: scale invariant feature points (SIFT after
 * D. Lowe 2004: difference of Gaussians, orientation, 128 gradient
 * histograms), matching with the ratio test, RANSAC models (shift, similarity,
 * homography) and phase correlation for shifts.
 */
final class GeoFeatures {

	private GeoFeatures() {
	}

	/** A feature point: position, scale, orientation (radians), descriptor. */
	record Keypoint(float x, float y, float sigma, float angle, float response, float[] d) {
	}

	/** Corresponding points of two images. */
	record Match(double x1, double y1, double x2, double y2) {
	}

	/**
	 * A model that maps the points of image 1 to image 2: h is a 3x3 matrix (row
	 * by row), inliers the matches that agree.
	 */
	record Model(double[] h, int inliers, int matches, double rms) {
	}

	static final int SHIFT = 0, SIMILARITY = 1, HOMOGRAPHY = 2;

	private static final int SCALES = 3;
	private static final double SIGMA = 1.6, CONTRAST = 0.04, EDGE = 10;

	/* ------------------------------------------------------------------ SIFT */

	/**
	 * The feature points of a grey image (values 0..1, NaN: no data), at most max
	 * points (the strongest).
	 */
	static List<Keypoint> sift(float[] img, int w, int h, int max) {
		float[] base = img.clone();
		/* No data: the mean (no features at the edge of the data, see below) */
		boolean[] valid = new boolean[w * h];
		double sum = 0;
		int n = 0;
		for (int i = 0; i < base.length; i++) {
			if (Float.isFinite(base[i])) {
				valid[i] = true;
				sum += base[i];
				n++;
			}
		}
		float mean = n > 0 ? (float) (sum / n) : 0;
		for (int i = 0; i < base.length; i++) {
			if (!valid[i]) {
				base[i] = mean;
			}
		}
		/* The distance to no data (features near it are unstable) */
		float[] dist = distance(valid, w, h);
		blur(base, w, h, Math.sqrt(SIGMA * SIGMA - 0.25));
		int octaves = Math.max(1, (int) (Math.log(Math.min(w, h)) / Math.log(2)) - 3);
		List<Keypoint> out = new ArrayList<>();
		double k = Math.pow(2, 1.0 / SCALES);
		int ow = w, oh = h;
		float[] first = base;
		for (int o = 0; o < octaves && ow >= 16 && oh >= 16; o++) {
			/* Gaussians and their differences */
			float[][] g = new float[SCALES + 3][];
			g[0] = first;
			for (int s = 1; s < SCALES + 3; s++) {
				double prev = SIGMA * Math.pow(k, s - 1), total = prev * k;
				g[s] = g[s - 1].clone();
				blur(g[s], ow, oh, Math.sqrt(total * total - prev * prev));
			}
			float[][] dog = new float[SCALES + 2][ow * oh];
			for (int s = 0; s < SCALES + 2; s++) {
				for (int i = 0; i < ow * oh; i++) {
					dog[s][i] = g[s + 1][i] - g[s][i];
				}
			}
			int scale = 1 << o;
			float pre = (float) (0.5 * CONTRAST / SCALES);
			for (int s = 1; s <= SCALES; s++) {
				for (int y = 5; y < oh - 5; y++) {
					for (int x = 5; x < ow - 5; x++) {
						float v = dog[s][y * ow + x];
						if (Math.abs(v) <= pre || !extremum(dog, s, x, y, ow, v)) {
							continue;
						}
						refine(dog, g, s, x, y, ow, oh, scale, o, dist, w, out);
					}
				}
			}
			/* The next octave from the Gaussian with twice the start sigma */
			int nw = ow / 2, nh = oh / 2;
			float[] next = new float[nw * nh];
			float[] src = g[SCALES];
			for (int y = 0; y < nh; y++) {
				for (int x = 0; x < nw; x++) {
					next[y * nw + x] = src[2 * y * ow + 2 * x];
				}
			}
			first = next;
			ow = nw;
			oh = nh;
		}
		out.sort(Comparator.comparingDouble((Keypoint p) -> -Math.abs(p.response)));
		return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
	}

	private static boolean extremum(float[][] dog, int s, int x, int y, int w, float v) {
		boolean max = v > 0;
		for (int ds = -1; ds <= 1; ds++) {
			float[] d = dog[s + ds];
			for (int dy = -1; dy <= 1; dy++) {
				int row = (y + dy) * w;
				for (int dx = -1; dx <= 1; dx++) {
					if (ds == 0 && dy == 0 && dx == 0) {
						continue;
					}
					float u = d[row + x + dx];
					if (max ? u >= v : u <= v) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/* Sub-pixel position, contrast and edge test, then orientations and descriptors */
	private static void refine(float[][] dog, float[][] g, int s, int x, int y, int w, int h, int scale, int octave, float[] dist, int fullW, List<Keypoint> out) {
		double ox = 0, oy = 0, os = 0;
		double value = 0;
		for (int it = 0; it < 5; it++) {
			float[] a = dog[s - 1], b = dog[s], c = dog[s + 1];
			int i = y * w + x;
			double dx = (b[i + 1] - b[i - 1]) / 2.0, dy = (b[i + w] - b[i - w]) / 2.0, ds = (c[i] - a[i]) / 2.0;
			double dxx = b[i + 1] + b[i - 1] - 2 * b[i], dyy = b[i + w] + b[i - w] - 2 * b[i], dss = c[i] + a[i] - 2 * b[i];
			double dxy = (b[i + w + 1] - b[i + w - 1] - b[i - w + 1] + b[i - w - 1]) / 4.0;
			double dxs = (c[i + 1] - c[i - 1] - a[i + 1] + a[i - 1]) / 4.0;
			double dys = (c[i + w] - c[i - w] - a[i + w] + a[i - w]) / 4.0;
			double[] off = solve(new double[][] { { dxx, dxy, dxs }, { dxy, dyy, dys }, { dxs, dys, dss } }, new double[] { -dx, -dy, -ds });
			if (off == null) {
				return;
			}
			ox = off[0];
			oy = off[1];
			os = off[2];
			value = b[i] + 0.5 * (dx * ox + dy * oy + ds * os);
			if (Math.abs(ox) < 0.5 && Math.abs(oy) < 0.5 && Math.abs(os) < 0.5) {
				/* Edges: the ratio of the principal curvatures */
				double tr = dxx + dyy, det = dxx * dyy - dxy * dxy;
				if (det <= 0 || tr * tr / det >= (EDGE + 1) * (EDGE + 1) / EDGE) {
					return;
				}
				break;
			}
			x += (int) Math.round(ox);
			y += (int) Math.round(oy);
			s += (int) Math.round(os);
			if (s < 1 || s > SCALES || x < 5 || y < 5 || x >= w - 5 || y >= h - 5 || it == 4) {
				return;
			}
		}
		if (Math.abs(value) < CONTRAST / SCALES) {
			return;
		}
		double sigma = SIGMA * Math.pow(2, (s + os) / SCALES);
		double fx = (x + ox) * scale, fy = (y + oy) * scale;
		/* Not at the edge of the data */
		int di = (int) Math.round(fy) * fullW + (int) Math.round(fx);
		if (di < 0 || di >= dist.length || dist[di] < 3 * sigma * scale) {
			return;
		}
		float[] img = g[s];
		for (double angle : orientations(img, w, h, x, y, 1.5 * sigma)) {
			float[] d = descriptor(img, w, h, x + ox, y + oy, sigma, angle);
			out.add(new Keypoint((float) fx, (float) fy, (float) (sigma * scale), (float) angle, (float) value, d));
		}
	}

	private static List<Double> orientations(float[] img, int w, int h, int x, int y, double sigma) {
		double[] hist = new double[36];
		int r = (int) Math.round(3 * sigma);
		double f = -1 / (2 * sigma * sigma);
		for (int dy = -r; dy <= r; dy++) {
			int yy = y + dy;
			if (yy < 1 || yy >= h - 1) {
				continue;
			}
			for (int dx = -r; dx <= r; dx++) {
				int xx = x + dx;
				if (xx < 1 || xx >= w - 1 || dx * dx + dy * dy > r * r) {
					continue;
				}
				int i = yy * w + xx;
				double gx = img[i + 1] - img[i - 1], gy = img[i + w] - img[i - w];
				double a = Math.atan2(gy, gx);
				int bin = ((int) Math.round(36 * (a + Math.PI) / (2 * Math.PI))) % 36;
				hist[bin] += Math.exp((dx * dx + dy * dy) * f) * Math.hypot(gx, gy);
			}
		}
		for (int pass = 0; pass < 2; pass++) {
			double[] t = hist.clone();
			for (int i = 0; i < 36; i++) {
				hist[i] = 0.25 * t[(i + 35) % 36] + 0.5 * t[i] + 0.25 * t[(i + 1) % 36];
			}
		}
		double max = 0;
		for (double v : hist) {
			max = Math.max(max, v);
		}
		List<Double> res = new ArrayList<>();
		for (int i = 0; i < 36; i++) {
			double l = hist[(i + 35) % 36], c = hist[i], rr = hist[(i + 1) % 36];
			if (c > l && c > rr && c >= 0.8 * max) {
				double p = i + 0.5 * (l - rr) / (l - 2 * c + rr);
				res.add(2 * Math.PI * p / 36 - Math.PI);
			}
		}
		return res;
	}

	private static float[] descriptor(float[] img, int w, int h, double x, double y, double sigma, double angle) {
		final int d = 4, nb = 8;
		double[] hist = new double[d * d * nb];
		double cos = Math.cos(angle), sin = Math.sin(angle);
		double width = 3 * sigma;
		int r = (int) Math.round(width * Math.sqrt(2) * (d + 1) * 0.5);
		int cx = (int) Math.round(x), cy = (int) Math.round(y);
		double f = -1 / (0.5 * d * d);
		for (int dy = -r; dy <= r; dy++) {
			int yy = cy + dy;
			if (yy < 1 || yy >= h - 1) {
				continue;
			}
			for (int dx = -r; dx <= r; dx++) {
				int xx = cx + dx;
				if (xx < 1 || xx >= w - 1) {
					continue;
				}
				/* In the rotated system of the point, in units of histogram cells */
				double px = xx - x, py = yy - y;
				double rc = (cos * px + sin * py) / width, rr = (-sin * px + cos * py) / width;
				double cb = rc + d / 2.0 - 0.5, rb = rr + d / 2.0 - 0.5;
				if (rb <= -1 || rb >= d || cb <= -1 || cb >= d) {
					continue;
				}
				int i = yy * w + xx;
				double gx = img[i + 1] - img[i - 1], gy = img[i + w] - img[i - w];
				double ob = (Math.atan2(gy, gx) - angle) * nb / (2 * Math.PI);
				ob = ((ob % nb) + nb) % nb;
				double mag = Math.hypot(gx, gy) * Math.exp((rc * rc + rr * rr) * f);
				/* Trilinear: rows, columns, orientations */
				int r0 = (int) Math.floor(rb), c0 = (int) Math.floor(cb), o0 = (int) Math.floor(ob);
				double fr = rb - r0, fc = cb - c0, fo = ob - o0;
				for (int a = 0; a <= 1; a++) {
					int ri = r0 + a;
					if (ri < 0 || ri >= d) {
						continue;
					}
					double wr = a == 0 ? 1 - fr : fr;
					for (int b = 0; b <= 1; b++) {
						int ci = c0 + b;
						if (ci < 0 || ci >= d) {
							continue;
						}
						double wc = b == 0 ? 1 - fc : fc;
						for (int e = 0; e <= 1; e++) {
							int oi = (o0 + e) % nb;
							double wo = e == 0 ? 1 - fo : fo;
							hist[(ri * d + ci) * nb + oi] += mag * wr * wc * wo;
						}
					}
				}
			}
		}
		normalize(hist);
		for (int i = 0; i < hist.length; i++) {
			hist[i] = Math.min(hist[i], 0.2);
		}
		normalize(hist);
		float[] res = new float[hist.length];
		for (int i = 0; i < res.length; i++) {
			res[i] = (float) hist[i];
		}
		return res;
	}

	private static void normalize(double[] v) {
		double s = 0;
		for (double x : v) {
			s += x * x;
		}
		s = Math.sqrt(s);
		if (s > 0) {
			for (int i = 0; i < v.length; i++) {
				v[i] /= s;
			}
		}
	}

	/** Separable Gaussian blur in place. */
	static void blur(float[] img, int w, int h, double sigma) {
		if (sigma < 0.1) {
			return;
		}
		int r = Math.max(1, (int) Math.ceil(3 * sigma));
		float[] k = new float[2 * r + 1];
		double s = 0;
		for (int i = -r; i <= r; i++) {
			k[i + r] = (float) Math.exp(-i * i / (2 * sigma * sigma));
			s += k[i + r];
		}
		for (int i = 0; i < k.length; i++) {
			k[i] = (float) (k[i] / s);
		}
		float[] line = new float[Math.max(w, h) + 2 * r];
		for (int y = 0; y < h; y++) {
			int o = y * w;
			for (int x = -r; x < w + r; x++) {
				line[x + r] = img[o + Math.min(w - 1, Math.max(0, x))];
			}
			for (int x = 0; x < w; x++) {
				float v = 0;
				for (int j = 0; j < k.length; j++) {
					v += k[j] * line[x + j];
				}
				img[o + x] = v;
			}
		}
		for (int x = 0; x < w; x++) {
			for (int y = -r; y < h + r; y++) {
				line[y + r] = img[Math.min(h - 1, Math.max(0, y)) * w + x];
			}
			for (int y = 0; y < h; y++) {
				float v = 0;
				for (int j = 0; j < k.length; j++) {
					v += k[j] * line[y + j];
				}
				img[y * w + x] = v;
			}
		}
	}

	/**
	 * The distance (chamfer 3-4, in pixels) of each pixel to the nearest invalid
	 * pixel or the border.
	 */
	static float[] distance(boolean[] valid, int w, int h) {
		float[] d = new float[w * h];
		final float inf = 1e9f;
		for (int i = 0; i < d.length; i++) {
			d[i] = valid[i] ? inf : 0;
		}
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int i = y * w + x;
				if (d[i] == 0) {
					continue;
				}
				float v = Math.min(d[i], Math.min(Math.min(x, y), Math.min(w - 1 - x, h - 1 - y)) * 3 + 3);
				if (x > 0) {
					v = Math.min(v, d[i - 1] + 3);
				}
				if (y > 0) {
					v = Math.min(v, d[i - w] + 3);
					if (x > 0) {
						v = Math.min(v, d[i - w - 1] + 4);
					}
					if (x < w - 1) {
						v = Math.min(v, d[i - w + 1] + 4);
					}
				}
				d[i] = v;
			}
		}
		for (int y = h - 1; y >= 0; y--) {
			for (int x = w - 1; x >= 0; x--) {
				int i = y * w + x;
				float v = d[i];
				if (v == 0) {
					continue;
				}
				if (x < w - 1) {
					v = Math.min(v, d[i + 1] + 3);
				}
				if (y < h - 1) {
					v = Math.min(v, d[i + w] + 3);
					if (x < w - 1) {
						v = Math.min(v, d[i + w + 1] + 4);
					}
					if (x > 0) {
						v = Math.min(v, d[i + w - 1] + 4);
					}
				}
				d[i] = v;
			}
		}
		for (int i = 0; i < d.length; i++) {
			d[i] /= 3;
		}
		return d;
	}

	/* -------------------------------------------------------------- matching */

	/** Matches with the ratio test (nearest / second nearest < ratio) and both ways. */
	static List<Match> match(List<Keypoint> a, List<Keypoint> b, double ratio) {
		int[] ab = nearest(a, b, ratio);
		int[] ba = nearest(b, a, ratio);
		List<Match> res = new ArrayList<>();
		for (int i = 0; i < ab.length; i++) {
			int j = ab[i];
			if (j >= 0 && ba[j] == i) {
				Keypoint p = a.get(i), q = b.get(j);
				res.add(new Match(p.x, p.y, q.x, q.y));
			}
		}
		return res;
	}

	private static int[] nearest(List<Keypoint> a, List<Keypoint> b, double ratio) {
		int[] res = new int[a.size()];
		double r2 = ratio * ratio;
		for (int i = 0; i < a.size(); i++) {
			float[] p = a.get(i).d;
			double best = Double.MAX_VALUE, second = Double.MAX_VALUE;
			int bi = -1;
			for (int j = 0; j < b.size(); j++) {
				float[] q = b.get(j).d;
				double s = 0;
				for (int k = 0; k < p.length && s < second; k++) {
					double t = p[k] - q[k];
					s += t * t;
				}
				if (s < best) {
					second = best;
					best = s;
					bi = j;
				} else if (s < second) {
					second = s;
				}
			}
			res[i] = bi >= 0 && best < r2 * second ? bi : -1;
		}
		return res;
	}

	/* ---------------------------------------------------------------- RANSAC */

	/**
	 * The model of the matches (points of image 1 to image 2) with the most
	 * inliers (distance below threshold), refined with least squares; null if
	 * there are fewer than minInliers.
	 */
	static Model ransac(List<Match> m, int type, double threshold, int minInliers, long seed) {
		int need = type == SHIFT ? 1 : type == SIMILARITY ? 2 : 4;
		if (m.size() < Math.max(need, minInliers)) {
			return null;
		}
		Random rnd = new Random(seed);
		int[] sample = new int[need];
		boolean[] best = null;
		int bestCount = 0;
		int iterations = 2000;
		double t2 = threshold * threshold;
		for (int it = 0; it < iterations; it++) {
			for (int k = 0; k < need; k++) {
				int s;
				boolean dup;
				do {
					s = rnd.nextInt(m.size());
					dup = false;
					for (int j = 0; j < k; j++) {
						dup |= sample[j] == s;
					}
				} while (dup);
				sample[k] = s;
			}
			double[] h = fit(m, sample, type);
			if (h == null) {
				continue;
			}
			boolean[] in = new boolean[m.size()];
			int c = 0;
			for (int i = 0; i < m.size(); i++) {
				if (error2(h, m.get(i)) < t2) {
					in[i] = true;
					c++;
				}
			}
			if (c > bestCount) {
				bestCount = c;
				best = in;
				/* Adaptive number of iterations (99 %) */
				double ratio = (double) c / m.size();
				double p = Math.pow(ratio, need);
				if (p > 0) {
					iterations = (int) Math.min(iterations, Math.ceil(Math.log(0.01) / Math.log(Math.max(1e-12, 1 - p))) + 10);
				}
			}
		}
		if (best == null || bestCount < minInliers) {
			return null;
		}
		/* Least squares with the inliers, twice (the inliers may change) */
		double[] h = null;
		for (int pass = 0; pass < 2; pass++) {
			int[] idx = indices(best);
			double[] f = fit(m, idx, type);
			if (f == null) {
				break;
			}
			h = f;
			boolean[] in = new boolean[m.size()];
			for (int i = 0; i < m.size(); i++) {
				in[i] = error2(h, m.get(i)) < t2;
			}
			best = in;
		}
		if (h == null) {
			return null;
		}
		int[] idx = indices(best);
		if (idx.length < minInliers) {
			return null;
		}
		double e = 0;
		for (int i : idx) {
			e += error2(h, m.get(i));
		}
		return new Model(h, idx.length, m.size(), Math.sqrt(e / idx.length));
	}

	private static int[] indices(boolean[] b) {
		int n = 0;
		for (boolean v : b) {
			n += v ? 1 : 0;
		}
		int[] r = new int[n];
		for (int i = 0, k = 0; i < b.length; i++) {
			if (b[i]) {
				r[k++] = i;
			}
		}
		return r;
	}

	static double error2(double[] h, Match m) {
		double[] p = apply(h, m.x1, m.y1);
		double dx = p[0] - m.x2, dy = p[1] - m.y2;
		return dx * dx + dy * dy;
	}

	/** The model of the matches idx (least squares if more than the minimum). */
	static double[] fit(List<Match> m, int[] idx, int type) {
		if (idx.length == 0) {
			return null;
		}
		if (type == SHIFT) {
			double tx = 0, ty = 0;
			for (int i : idx) {
				tx += m.get(i).x2 - m.get(i).x1;
				ty += m.get(i).y2 - m.get(i).y1;
			}
			return new double[] { 1, 0, tx / idx.length, 0, 1, ty / idx.length, 0, 0, 1 };
		}
		/* Normalized coordinates (Hartley) */
		double[] n1 = norm(m, idx, true), n2 = norm(m, idx, false);
		if (type == SIMILARITY) {
			/* x' = a x - b y + tx, y' = b x + a y + ty */
			double[][] ata = new double[4][4];
			double[] atb = new double[4];
			for (int i : idx) {
				Match q = m.get(i);
				double x = (q.x1 - n1[0]) * n1[2], y = (q.y1 - n1[1]) * n1[2];
				double u = (q.x2 - n2[0]) * n2[2], v = (q.y2 - n2[1]) * n2[2];
				accumulate(ata, atb, new double[] { x, -y, 1, 0 }, u);
				accumulate(ata, atb, new double[] { y, x, 0, 1 }, v);
			}
			double[] p = solve(ata, atb);
			if (p == null) {
				return null;
			}
			double[] hn = { p[0], -p[1], p[2], p[1], p[0], p[3], 0, 0, 1 };
			return denormalize(hn, n1, n2);
		}
		/* Homography with h33 = 1 */
		double[][] ata = new double[8][8];
		double[] atb = new double[8];
		for (int i : idx) {
			Match q = m.get(i);
			double x = (q.x1 - n1[0]) * n1[2], y = (q.y1 - n1[1]) * n1[2];
			double u = (q.x2 - n2[0]) * n2[2], v = (q.y2 - n2[1]) * n2[2];
			accumulate(ata, atb, new double[] { x, y, 1, 0, 0, 0, -u * x, -u * y }, u);
			accumulate(ata, atb, new double[] { 0, 0, 0, x, y, 1, -v * x, -v * y }, v);
		}
		double[] p = solve(ata, atb);
		if (p == null) {
			return null;
		}
		double[] hn = { p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], 1 };
		double[] h = denormalize(hn, n1, n2);
		/* Degenerate or mirrored */
		double det = h[0] * h[4] - h[1] * h[3];
		return det > 0 ? h : null;
	}

	private static void accumulate(double[][] ata, double[] atb, double[] row, double b) {
		for (int r = 0; r < row.length; r++) {
			if (row[r] == 0) {
				continue;
			}
			for (int c = 0; c < row.length; c++) {
				ata[r][c] += row[r] * row[c];
			}
			atb[r] += row[r] * b;
		}
	}

	/* {mean x, mean y, scale} so that the mean distance is sqrt(2) */
	private static double[] norm(List<Match> m, int[] idx, boolean first) {
		double mx = 0, my = 0;
		for (int i : idx) {
			mx += first ? m.get(i).x1 : m.get(i).x2;
			my += first ? m.get(i).y1 : m.get(i).y2;
		}
		mx /= idx.length;
		my /= idx.length;
		double d = 0;
		for (int i : idx) {
			d += Math.hypot((first ? m.get(i).x1 : m.get(i).x2) - mx, (first ? m.get(i).y1 : m.get(i).y2) - my);
		}
		d /= idx.length;
		return new double[] { mx, my, d > 1e-9 ? Math.sqrt(2) / d : 1 };
	}

	/* H = T2^-1 Hn T1 */
	private static double[] denormalize(double[] hn, double[] n1, double[] n2) {
		double[] t1 = { n1[2], 0, -n1[2] * n1[0], 0, n1[2], -n1[2] * n1[1], 0, 0, 1 };
		double[] t2i = { 1 / n2[2], 0, n2[0], 0, 1 / n2[2], n2[1], 0, 0, 1 };
		double[] h = multiply(t2i, multiply(hn, t1));
		return scaled(h);
	}

	static double[] scaled(double[] h) {
		double s = h[8];
		if (Math.abs(s) < 1e-15) {
			return h;
		}
		double[] r = new double[9];
		for (int i = 0; i < 9; i++) {
			r[i] = h[i] / s;
		}
		return r;
	}

	/* ----------------------------------------------------------- 3x3 algebra */

	static double[] apply(double[] h, double x, double y) {
		double w = h[6] * x + h[7] * y + h[8];
		return new double[] { (h[0] * x + h[1] * y + h[2]) / w, (h[3] * x + h[4] * y + h[5]) / w };
	}

	static double[] multiply(double[] a, double[] b) {
		double[] r = new double[9];
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				r[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j];
			}
		}
		return r;
	}

	static double[] invert(double[] m) {
		double a = m[0], b = m[1], c = m[2], d = m[3], e = m[4], f = m[5], g = m[6], h = m[7], i = m[8];
		double A = e * i - f * h, B = -(d * i - f * g), C = d * h - e * g;
		double det = a * A + b * B + c * C;
		if (Math.abs(det) < 1e-18) {
			return null;
		}
		return new double[] { A / det, -(b * i - c * h) / det, (b * f - c * e) / det, B / det, (a * i - c * g) / det, -(a * f - c * d) / det, C / det,
				-(a * h - b * g) / det, (a * e - b * d) / det };
	}

	static double[] identity() {
		return new double[] { 1, 0, 0, 0, 1, 0, 0, 0, 1 };
	}

	static double[] translation(double tx, double ty) {
		return new double[] { 1, 0, tx, 0, 1, ty, 0, 0, 1 };
	}

	static double[] scaling(double s) {
		return new double[] { s, 0, 0, 0, s, 0, 0, 0, 1 };
	}

	/** Gaussian elimination with partial pivoting (null if singular). */
	static double[] solve(double[][] a0, double[] b0) {
		int n = b0.length;
		double[][] a = new double[n][];
		for (int i = 0; i < n; i++) {
			a[i] = a0[i].clone();
		}
		double[] b = b0.clone();
		for (int c = 0; c < n; c++) {
			int p = c;
			for (int r = c + 1; r < n; r++) {
				if (Math.abs(a[r][c]) > Math.abs(a[p][c])) {
					p = r;
				}
			}
			if (Math.abs(a[p][c]) < 1e-12) {
				return null;
			}
			double[] t = a[c];
			a[c] = a[p];
			a[p] = t;
			double tb = b[c];
			b[c] = b[p];
			b[p] = tb;
			for (int r = c + 1; r < n; r++) {
				double f = a[r][c] / a[c][c];
				if (f == 0) {
					continue;
				}
				for (int k = c; k < n; k++) {
					a[r][k] -= f * a[c][k];
				}
				b[r] -= f * b[c];
			}
		}
		double[] x = new double[n];
		for (int r = n - 1; r >= 0; r--) {
			double s = b[r];
			for (int k = r + 1; k < n; k++) {
				s -= a[r][k] * x[k];
			}
			x[r] = s / a[r][r];
		}
		return x;
	}

	/* ------------------------------------------------------ phase correlation */

	/** Phase correlation of two n x n images, see {@link #phaseCorrelation(float[], float[], int, int)}. */
	static double[] phaseCorrelation(float[] a, float[] b, int n) {
		return phaseCorrelation(a, b, n, n);
	}

	/**
	 * The shift {dx, dy, peak} of image b relative to image a (both nw x nh,
	 * powers of 2, NaN: no data): a point (x, y) of a is at (x + dx, y + dy) in
	 * b. The peak is the normalized correlation of the overlap at this shift.
	 */
	static double[] phaseCorrelation(float[] a, float[] b, int nw, int nh) {
		int n = nw * nh;
		double[] ar = window(a, nw, nh), br = window(b, nw, nh);
		double[] ai = new double[n], bi = new double[n];
		fft2(ar, ai, nw, nh, false);
		fft2(br, bi, nw, nh, false);
		/* Cross power spectrum B conj(A) / |..| */
		double[] cr = new double[n], ci = new double[n];
		for (int i = 0; i < n; i++) {
			double re = br[i] * ar[i] + bi[i] * ai[i];
			double im = bi[i] * ar[i] - br[i] * ai[i];
			double m = Math.hypot(re, im);
			if (m > 1e-12) {
				cr[i] = re / m;
				ci[i] = im / m;
			}
		}
		fft2(cr, ci, nw, nh, true);
		/* The best of the highest peaks, checked by correlation (wrap-around) */
		double[] best = null;
		boolean[] used = new boolean[n];
		for (int candidate = 0; candidate < 5; candidate++) {
			int pi = -1;
			for (int i = 0; i < n; i++) {
				if (!used[i] && (pi < 0 || cr[i] > cr[pi])) {
					pi = i;
				}
			}
			if (pi < 0) {
				break;
			}
			int px = pi % nw, py = pi / nw;
			for (int dy = -2; dy <= 2; dy++) {
				for (int dx = -2; dx <= 2; dx++) {
					used[((py + dy + nh) % nh) * nw + (px + dx + nw) % nw] = true;
				}
			}
			/* Sub-pixel: parabola */
			double l = cr[py * nw + (px + nw - 1) % nw], r = cr[py * nw + (px + 1) % nw], c = cr[pi];
			double u = cr[((py + nh - 1) % nh) * nw + px], d = cr[((py + 1) % nh) * nw + px];
			double fx = Math.abs(l - 2 * c + r) > 1e-12 ? 0.5 * (l - r) / (l - 2 * c + r) : 0;
			double fy = Math.abs(u - 2 * c + d) > 1e-12 ? 0.5 * (u - d) / (u - 2 * c + d) : 0;
			/* A peak at p means a shift of p or p - n: both are checked */
			for (int wx = 0; wx <= 1; wx++) {
				for (int wy = 0; wy <= 1; wy++) {
					double sx = px + fx - wx * nw, sy = py + fy - wy * nh;
					if (Math.abs(sx) >= nw || Math.abs(sy) >= nh) {
						continue;
					}
					double ncc = correlation(a, b, nw, nh, (int) Math.round(sx), (int) Math.round(sy));
					if (best == null || ncc > best[2]) {
						best = new double[] { sx, sy, ncc };
					}
				}
			}
		}
		return best;
	}

	/* The normalized correlation of a(x, y) and b(x + dx, y + dy) */
	static double correlation(float[] a, float[] b, int nw, int nh, int dx, int dy) {
		double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
		int c = 0;
		for (int y = Math.max(0, -dy); y < Math.min(nh, nh - dy); y++) {
			for (int x = Math.max(0, -dx); x < Math.min(nw, nw - dx); x++) {
				float p = a[y * nw + x], q = b[(y + dy) * nw + x + dx];
				if (Float.isFinite(p) && Float.isFinite(q)) {
					sa += p;
					sb += q;
					saa += p * p;
					sbb += q * q;
					sab += p * q;
					c++;
				}
			}
		}
		/* At least 10 % of the image overlap */
		if (c < nw * nh / 10) {
			return 0;
		}
		double va = saa - sa * sa / c, vb = sbb - sb * sb / c;
		return va > 0 && vb > 0 ? (sab - sa * sb / c) / Math.sqrt(va * vb) : 0;
	}

	/* Mean removed, Hann window, no data as 0 */
	private static double[] window(float[] a, int nw, int nh) {
		double s = 0;
		int c = 0;
		for (float v : a) {
			if (Float.isFinite(v)) {
				s += v;
				c++;
			}
		}
		double mean = c > 0 ? s / c : 0;
		double[] r = new double[nw * nh];
		for (int y = 0; y < nh; y++) {
			double wy = 0.5 - 0.5 * Math.cos(2 * Math.PI * y / (nh - 1));
			for (int x = 0; x < nw; x++) {
				float v = a[y * nw + x];
				double wx = 0.5 - 0.5 * Math.cos(2 * Math.PI * x / (nw - 1));
				r[y * nw + x] = Float.isFinite(v) ? (v - mean) * wx * wy : 0;
			}
		}
		return r;
	}

	private static void fft2(double[] re, double[] im, int nw, int nh, boolean inverse) {
		double[] lr = new double[nw], li = new double[nw];
		for (int y = 0; y < nh; y++) {
			System.arraycopy(re, y * nw, lr, 0, nw);
			System.arraycopy(im, y * nw, li, 0, nw);
			fft(lr, li, inverse);
			System.arraycopy(lr, 0, re, y * nw, nw);
			System.arraycopy(li, 0, im, y * nw, nw);
		}
		double[] cr = new double[nh], ci = new double[nh];
		for (int x = 0; x < nw; x++) {
			for (int y = 0; y < nh; y++) {
				cr[y] = re[y * nw + x];
				ci[y] = im[y * nw + x];
			}
			fft(cr, ci, inverse);
			for (int y = 0; y < nh; y++) {
				re[y * nw + x] = cr[y];
				im[y * nw + x] = ci[y];
			}
		}
	}

	/* Radix 2, in place */
	private static void fft(double[] re, double[] im, boolean inverse) {
		int n = re.length;
		for (int i = 1, j = 0; i < n; i++) {
			int bit = n >> 1;
			for (; (j & bit) != 0; bit >>= 1) {
				j ^= bit;
			}
			j ^= bit;
			if (i < j) {
				double t = re[i];
				re[i] = re[j];
				re[j] = t;
				t = im[i];
				im[i] = im[j];
				im[j] = t;
			}
		}
		for (int len = 2; len <= n; len <<= 1) {
			double ang = 2 * Math.PI / len * (inverse ? 1 : -1);
			double wr = Math.cos(ang), wi = Math.sin(ang);
			for (int i = 0; i < n; i += len) {
				double cr = 1, ci = 0;
				for (int k = 0; k < len / 2; k++) {
					int a = i + k, b = i + k + len / 2;
					double ur = re[a], ui = im[a];
					double vr = re[b] * cr - im[b] * ci, vi = re[b] * ci + im[b] * cr;
					re[a] = ur + vr;
					im[a] = ui + vi;
					re[b] = ur - vr;
					im[b] = ui - vi;
					double t = cr * wr - ci * wi;
					ci = cr * wi + ci * wr;
					cr = t;
				}
			}
		}
		if (inverse) {
			for (int i = 0; i < n; i++) {
				re[i] /= n;
				im[i] /= n;
			}
		}
	}
}
