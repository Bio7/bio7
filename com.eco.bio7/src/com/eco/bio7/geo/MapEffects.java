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

/**
 * The effects of the map styles: the tone of the raster (sepia, gray,
 * watercolor, blueprint), the paper of the page (a watercolor wash, aged paper,
 * parchment) and the painted edge of a watercolor map. Deterministic (the same
 * map gives the same page).
 */
final class MapEffects {

	/** The tone of the raster. */
	enum Tone {
		NONE, SEPIA_LIGHT, SEPIA, GRAY, WATERCOLOR, BLUEPRINT
	}

	/** The paper of the page. */
	enum Paper {
		PLAIN, WASH, AGED, PARCHMENT
	}

	private MapEffects() {
	}

	/* ---------------------------------------------------------- noise */

	private static double hash(int x, int y, int seed) {
		int h = x * 374761393 + y * 668265263 + seed * 1442695041;
		h = (h ^ (h >>> 13)) * 1274126177;
		h ^= h >>> 16;
		return (h & 0x7fffffff) / (double) 0x7fffffff;
	}

	/* Smooth value noise (0..1) */
	private static double noise(double x, double y, int seed) {
		int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
		double fx = x - x0, fy = y - y0;
		fx = fx * fx * (3 - 2 * fx);
		fy = fy * fy * (3 - 2 * fy);
		double a = hash(x0, y0, seed), b = hash(x0 + 1, y0, seed), c = hash(x0, y0 + 1, seed), d = hash(x0 + 1, y0 + 1, seed);
		return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fy;
	}

	/* Fractal noise (0..1) of some octaves */
	static double fbm(double x, double y, int octaves, int seed) {
		double sum = 0, amp = 0.5, norm = 0;
		for (int o = 0; o < octaves; o++) {
			sum += amp * noise(x, y, seed + o * 31);
			norm += amp;
			x *= 2.03;
			y *= 2.03;
			amp *= 0.5;
		}
		return sum / norm;
	}

	private static int clamp(double v) {
		return v < 0 ? 0 : v > 255 ? 255 : (int) Math.round(v);
	}

	private static double lum(int c) {
		return 0.299 * ((c >> 16) & 255) + 0.587 * ((c >> 8) & 255) + 0.114 * (c & 255);
	}

	/* ---------------------------------------------------------- raster */

	/** Tones the pixels of the raster (ARGB, the alpha is kept). */
	static void tone(int[] px, int w, int h, Tone tone) {
		switch (tone) {
		case SEPIA_LIGHT -> sepia(px, 0.65, 0.88, 0.10);
		case SEPIA -> sepia(px, 0.92, 0.78, 0.30);
		case GRAY -> {
			for (int i = 0; i < px.length; i++) {
				int g = clamp((lum(px[i]) - 128) * 1.08 + 128);
				px[i] = (px[i] & 0xff000000) | g << 16 | g << 8 | g;
			}
		}
		case WATERCOLOR -> watercolor(px, w, h);
		case BLUEPRINT -> blueprint(px, w, h);
		default -> {
		}
		}
	}

	/* Sepia: the amount of sepia, the contrast and the fading toward the paper */
	private static void sepia(int[] px, double amount, double contrast, double fade) {
		for (int i = 0; i < px.length; i++) {
			int c = px[i];
			double r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
			double l = (lum(c) - 128) * contrast + 128;
			double sr = l * 1.07 + 8, sg = l * 0.96 + 2, sb = l * 0.78 - 6;
			r = r + (sr - r) * amount;
			g = g + (sg - g) * amount;
			b = b + (sb - b) * amount;
			/* Faded toward a warm paper color */
			r += (238 - r) * fade;
			g += (224 - g) * fade;
			b += (190 - b) * fade;
			px[i] = (c & 0xff000000) | clamp(r) << 16 | clamp(g) << 8 | clamp(b);
		}
	}

	/*
	 * Watercolor: soft and lighter (pastel) colors, pigment pooling at the edges
	 * (darker where the colors change) and the granulation of the paper
	 */
	private static void watercolor(int[] px, int w, int h) {
		/* Flat, painted areas with sharp borders (Kuwahara), the radius of the detail */
		int r = Math.max(2, Math.round(Math.max(w, h) / 420f));
		int[] flat = kuwahara(px, w, h, r);
		double[] e = edges(flat, w, h, 0.95, 0.25);
		double scale = 6.0 / Math.max(w, h);
		for (int i = 0; i < px.length; i++) {
			int x = i % w, y = i / w;
			int c = flat[i];
			/* Granulation and uneven washes */
			double grain = fbm(x * scale * 22, y * scale * 22, 3, 7) - 0.5;
			double wash = fbm(x * scale, y * scale, 4, 3) - 0.5;
			/* Pigment pooling: a thin darker line where the colors change */
			double darken = 1 - 0.30 * e[i] + grain * 0.10 + wash * 0.14;
			double[] ch = { (c >> 16) & 255, (c >> 8) & 255, c & 255 };
			double l = lum(c);
			for (int k = 0; k < 3; k++) {
				/* More saturated, then lighter (the white of the paper shines through) */
				double v = l + (ch[k] - l) * 1.25;
				v = 255 - (255 - v) * 0.70;
				ch[k] = v * darken;
			}
			px[i] = (px[i] & 0xff000000) | clamp(ch[0]) << 16 | clamp(ch[1]) << 8 | clamp(ch[2]);
		}
		softEdge(px, w, h);
	}

	/*
	 * The Kuwahara filter: each pixel gets the mean color of the quadrant (of
	 * radius r) with the smallest variance; smooths areas and keeps the borders
	 */
	private static int[] kuwahara(int[] px, int w, int h, int r) {
		int W = w + 1;
		double[] sr = new double[W * (h + 1)], sg = new double[sr.length], sb = new double[sr.length], sl = new double[sr.length], sq = new double[sr.length];
		for (int y = 0; y < h; y++) {
			double ar = 0, ag = 0, ab = 0, al = 0, aq = 0;
			for (int x = 0; x < w; x++) {
				int c = px[y * w + x];
				double l = lum(c);
				ar += (c >> 16) & 255;
				ag += (c >> 8) & 255;
				ab += c & 255;
				al += l;
				aq += l * l;
				int i = (y + 1) * W + x + 1, u = y * W + x + 1;
				sr[i] = sr[u] + ar;
				sg[i] = sg[u] + ag;
				sb[i] = sb[u] + ab;
				sl[i] = sl[u] + al;
				sq[i] = sq[u] + aq;
			}
		}
		int[] out = new int[px.length];
		int[][] q = { { -r, -r }, { 0, -r }, { -r, 0 }, { 0, 0 } };
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				double best = Double.MAX_VALUE;
				int bx0 = 0, by0 = 0, bx1 = 0, by1 = 0;
				for (int[] o : q) {
					int x0 = Math.max(0, x + o[0]), y0 = Math.max(0, y + o[1]);
					int x1 = Math.min(w, x + o[0] + r + 1), y1 = Math.min(h, y + o[1] + r + 1);
					double n = (x1 - x0) * (y1 - y0);
					double m = box(sl, W, x0, y0, x1, y1) / n;
					double v = box(sq, W, x0, y0, x1, y1) / n - m * m;
					if (v < best) {
						best = v;
						bx0 = x0;
						by0 = y0;
						bx1 = x1;
						by1 = y1;
					}
				}
				double n = (bx1 - bx0) * (by1 - by0);
				out[y * w + x] = (px[y * w + x] & 0xff000000) | clamp(box(sr, W, bx0, by0, bx1, by1) / n) << 16
						| clamp(box(sg, W, bx0, by0, bx1, by1) / n) << 8 | clamp(box(sb, W, bx0, by0, bx1, by1) / n);
			}
		}
		return out;
	}

	private static double box(double[] s, int W, int x0, int y0, int x1, int y1) {
		return s[y1 * W + x1] - s[y0 * W + x1] - s[y1 * W + x0] + s[y0 * W + x0];
	}

	/* The edges (0-1) of the colors, relative to the strong edges of the image (a percentile, from a fraction of it) */
	private static double[] edges(int[] px, int w, int h, double percentile, double from) {
		double[] e = new double[px.length];
		int[] hist = new int[512];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int xm = Math.max(0, x - 1), xp = Math.min(w - 1, x + 1), ym = Math.max(0, y - 1), yp = Math.min(h - 1, y + 1);
				int a = px[y * w + xp], b = px[y * w + xm], c = px[yp * w + x], d = px[ym * w + x];
				double g = 0;
				for (int sh = 0; sh <= 16; sh += 8) {
					double gx = ((a >> sh) & 255) - ((b >> sh) & 255), gy = ((c >> sh) & 255) - ((d >> sh) & 255);
					g += gx * gx + gy * gy;
				}
				g = Math.sqrt(g / 3);
				e[y * w + x] = g;
				hist[Math.min(511, (int) g)]++;
			}
		}
		int sum = 0, p95 = 511;
		for (int i = 0; i < 512; i++) {
			sum += hist[i];
			if (sum >= px.length * percentile) {
				p95 = i;
				break;
			}
		}
		double lo = p95 * from, hi = Math.max(lo + 4, p95);
		for (int i = 0; i < e.length; i++) {
			e[i] = Math.max(0, Math.min(1, (e[i] - lo) / (hi - lo)));
		}
		return e;
	}

	/* An irregular, painted edge of the map (the alpha fades out with noise) */
	static void softEdge(int[] px, int w, int h) {
		double band = Math.max(w, h) * 0.045;
		double scale = 8.0 / Math.max(w, h);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				double d = Math.min(Math.min(x, w - 1 - x), Math.min(y, h - 1 - y));
				double n = fbm(x * scale, y * scale, 4, 11);
				double t = (d - band * (0.15 + 0.85 * n)) / (band * 0.35);
				if (t < 1) {
					int i = y * w + x;
					double a = Math.max(0, t);
					a = a * a * (3 - 2 * a);
					int old = px[i] >>> 24;
					px[i] = (px[i] & 0xffffff) | (int) Math.round(old * a) << 24;
				}
			}
		}
	}

	/* Blueprint: the edges of the image as white lines on the blue paper */
	private static void blueprint(int[] px, int w, int h) {
		int[] flat = kuwahara(px, w, h, Math.max(2, Math.round(Math.max(w, h) / 380f)));
		double[] e = edges(flat, w, h, 0.965, 0.5);
		for (int i = 0; i < px.length; i++) {
			double base = lum(flat[i]) / 255.0;
			/* The blue of the paper, lighter for bright areas, white lines */
			double r = 18 + base * 60, g = 52 + base * 80, b = 105 + base * 90;
			r += (240 - r) * e[i];
			g += (246 - g) * e[i];
			b += (255 - b) * e[i];
			px[i] = (px[i] & 0xff000000) | clamp(r) << 16 | clamp(g) << 8 | clamp(b);
		}
	}

	/* ---------------------------------------------------------- paper */

	/** The pixels (RGB, opaque) of a paper of w x h pixels on a base color; null for a plain paper. */
	static int[] paper(Paper paper, int w, int h, Color base) {
		if (paper == Paper.PLAIN) {
			return null;
		}
		int[] px = new int[w * h];
		double scale = 1.0 / Math.max(w, h);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				double u = x * scale, v = y * scale;
				double r = base.getRed(), g = base.getGreen(), b = base.getBlue();
				double mottle = fbm(u * 6, v * 6, 5, 21) - 0.5, fine = fbm(u * 60, v * 60, 2, 5) - 0.5;
				/* The distance to the border (0 at the border, 1 in the middle) */
				double ex = Math.min(x, w - 1 - x) / (w * 0.5), ey = Math.min(y, h - 1 - y) / (h * 0.5);
				double edge = Math.min(ex, ey);
				switch (paper) {
				case WASH -> {
					/* Pale blue and ochre washes and a little granulation */
					double blue = Math.max(0, fbm(u * 2.2, v * 2.2, 4, 41) - 0.55) * 2.2;
					double ochre = Math.max(0, fbm(u * 2.0 + 9, v * 2.0, 4, 43) - 0.58) * 2.2;
					r += -blue * 38 + ochre * 6 + fine * 6;
					g += -blue * 18 - ochre * 10 + fine * 6;
					b += blue * 4 - ochre * 40 + fine * 6;
				}
				case AGED -> {
					double d = 1 + mottle * 0.07 + fine * 0.03 - Math.pow(1 - edge, 6) * 0.10;
					r *= d;
					g *= d;
					b *= d * 0.99;
				}
				case PARCHMENT -> {
					double stain = Math.max(0, fbm(u * 3.5 + 4, v * 3.5, 5, 61) - 0.6) * 0.45;
					double d = 1 + mottle * 0.12 + fine * 0.05 - stain - Math.pow(1 - edge, 3.2) * 0.32;
					r *= d;
					g *= d * 0.98;
					b *= d * 0.93;
				}
				default -> {
				}
				}
				px[y * w + x] = 0xff000000 | clamp(r) << 16 | clamp(g) << 8 | clamp(b);
			}
		}
		return px;
	}

	/** A gray of the same lightness (monochrome styles). */
	static Color gray(Color c) {
		int g = clamp(lum(c.getRGB()) * 0.85);
		return new Color(g, g, g);
	}
}
