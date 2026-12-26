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
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.IntStream;

/**
 * Landscape metrics of a classified raster (as defined by FRAGSTATS, McGarigal
 * et al.): patches (connected pixels of one class), class metrics and
 * landscape metrics, and metrics in a moving window. Areas in m² (reported in
 * ha), lengths in m; for longitude/latitude the cell sizes of each row are
 * computed on a sphere.
 * <p>
 * Pixels without class (no data, optionally 0 as background) are no part of
 * the landscape: the total area is the area of the classified pixels. Edges are
 * the borders between pixels of different classes; the borders to pixels
 * without class and the border of the image are counted only if wanted.
 */
final class LandscapeMetrics {

	/** No class (no data or background). */
	static final int NONE = -1;

	/**
	 * The grid: the class index of each pixel ({@link #NONE} without class), the
	 * length of the vertical edges (the cell height) and of the horizontal edges
	 * at each row border (h + 1 values: the cell width at the top of row y).
	 */
	record Grid(int width, int height, int[] cls, int[] classValues, double cellHeight, double[] widthAt) {

		double rowArea(int y) {
			return cellHeight * (widthAt[y] + widthAt[y + 1]) / 2;
		}
	}

	/** A patch: its class index, cells, area (m²), perimeter (m), shape index and centre (pixels). */
	record Patch(int id, int cls, long cells, double area, double perimeter, double shape, double cx, double cy) {
	}

	/** The metrics of a class (areas in m², lengths in m). */
	record ClassMetrics(int value, long cells, double area, double pland, int patches, double patchDensity, double largestPatchIndex, double edge,
			double edgeDensity, double meanArea, double sdArea, double meanShape, double aggregation) {
	}

	/** The metrics of the landscape. */
	record LandscapeResult(double totalArea, int patches, double patchDensity, double largestPatchIndex, double edge, double edgeDensity,
			double meanArea, double sdArea, double meanShape, int richness, double shannon, double shannonEvenness, double simpson,
			double simpsonEvenness, double contagion, double aggregation) {
	}

	/** All results; labels: the patch id of each pixel (0 without class). */
	record Result(Grid grid, List<ClassMetrics> classes, LandscapeResult landscape, List<Patch> patches, int[] labels) {
	}

	private LandscapeMetrics() {
	}

	/* ---------------------------------------------------------------- grid */

	/**
	 * The grid of class values (NaN: no data; non integer values are refused).
	 *
	 * @param gt          the geotransform (north-up), null: cells of 1 x 1
	 * @param geographic  longitude/latitude: the cell sizes on a sphere
	 * @param unitToMeter the factor of the map unit to meters (1, 0.3048 for feet)
	 * @param zeroIsNone  0 is background (no class)
	 */
	static Grid grid(float[] values, int w, int h, double[] gt, boolean geographic, double unitToMeter, boolean zeroIsNone) {
		TreeSet<Integer> set = new TreeSet<>();
		for (float v : values) {
			if (Float.isNaN(v) || (zeroIsNone && v == 0)) {
				continue;
			}
			if (v != Math.rint(v) || Math.abs(v) > 1e9) {
				throw new IllegalArgumentException("The image has values which are no classes (" + v
						+ "): please use a classified raster (integer values, e.g. of a land cover map or a classification).");
			}
			set.add((int) v);
		}
		if (set.size() > 10000) {
			throw new IllegalArgumentException(set.size() + " classes: please use a classified raster (at most 10000 classes).");
		}
		int[] classValues = set.stream().mapToInt(Integer::intValue).toArray();
		int[] cls = new int[values.length];
		for (int i = 0; i < values.length; i++) {
			float v = values[i];
			cls[i] = Float.isNaN(v) || (zeroIsNone && v == 0) ? NONE : Arrays.binarySearch(classValues, (int) v);
		}
		double[] widthAt = new double[h + 1];
		double cellHeight;
		if (gt == null) {
			cellHeight = 1;
			Arrays.fill(widthAt, 1);
		} else if (geographic) {
			/* The mean radius of the earth: 1° of latitude 111.195 km */
			double m = Math.PI / 180 * 6371008.8;
			cellHeight = Math.abs(gt[5]) * m;
			for (int y = 0; y <= h; y++) {
				double lat = gt[3] + y * gt[5];
				widthAt[y] = Math.abs(gt[1]) * m * Math.max(0, Math.cos(Math.toRadians(lat)));
			}
		} else {
			cellHeight = Math.abs(gt[5]) * unitToMeter;
			Arrays.fill(widthAt, Math.abs(gt[1]) * unitToMeter);
		}
		return new Grid(w, h, cls, classValues, cellHeight, widthAt);
	}

	/* ---------------------------------------------------------------- patches */

	/** The patch id of each pixel (1, 2, ...; 0 without class), connected by 8 or 4 neighbours. */
	static int[] label(Grid g, boolean eight) {
		int w = g.width(), h = g.height();
		int[] cls = g.cls(), lab = new int[w * h];
		int[] parent = new int[16];
		int next = 1;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int i = y * w + x, c = cls[i];
				if (c == NONE) {
					continue;
				}
				int l = 0;
				/* The neighbours already visited: left, top (and the diagonals above) */
				int[] n = eight ? new int[] { x > 0 ? i - 1 : -1, y > 0 ? i - w : -1, x > 0 && y > 0 ? i - w - 1 : -1, x < w - 1 && y > 0 ? i - w + 1 : -1 }
						: new int[] { x > 0 ? i - 1 : -1, y > 0 ? i - w : -1 };
				for (int k : n) {
					if (k >= 0 && cls[k] == c) {
						int r = find(parent, lab[k]);
						if (l == 0) {
							l = r;
						} else if (r != l) {
							/* Union: the smaller root */
							int a = Math.min(l, r), b = Math.max(l, r);
							parent[b] = a;
							l = a;
						}
					}
				}
				if (l == 0) {
					if (next == parent.length) {
						parent = Arrays.copyOf(parent, parent.length * 2);
					}
					parent[next] = next;
					l = next++;
				}
				lab[i] = l;
			}
		}
		/* Consecutive ids in the order of the first pixel */
		int[] id = new int[next];
		int count = 0;
		for (int l = 1; l < next; l++) {
			int r = find(parent, l);
			id[l] = r == l ? ++count : 0;
		}
		for (int l = 1; l < next; l++) {
			id[l] = id[find(parent, l)];
		}
		for (int i = 0; i < lab.length; i++) {
			lab[i] = id[lab[i]];
		}
		return lab;
	}

	private static int find(int[] parent, int l) {
		while (parent[l] != l) {
			parent[l] = parent[parent[l]];
			l = parent[l];
		}
		return l;
	}

	/* ---------------------------------------------------------------- metrics */

	/**
	 * The metrics of the classes and the landscape (and the patches).
	 *
	 * @param eight      patches connected by 8 neighbours (else 4)
	 * @param borderEdge the borders to pixels without class and the image border are edges
	 */
	static Result compute(Grid g, boolean eight, boolean borderEdge) {
		int w = g.width(), h = g.height(), k = g.classValues().length;
		int[] cls = g.cls();
		int[] lab = label(g, eight);
		int np = 0;
		for (int l : lab) {
			np = Math.max(np, l);
		}
		/* The patches: cells, area, perimeter (cell sides and length), centre */
		long[] pCells = new long[np + 1], pSides = new long[np + 1];
		double[] pArea = new double[np + 1], pPerim = new double[np + 1], pX = new double[np + 1], pY = new double[np + 1];
		int[] pCls = new int[np + 1];
		/* The classes: cells, area, edge length, like adjacencies (single count) */
		long[] cCells = new long[k], like = new long[k];
		double[] cArea = new double[k], cEdge = new double[k];
		/* The adjacencies of the classes (double count) for the contagion */
		long[][] adj = new long[k][k];
		double totalEdge = 0;
		double ch = g.cellHeight();
		for (int y = 0; y < h; y++) {
			double area = g.rowArea(y);
			for (int x = 0; x < w; x++) {
				int i = y * w + x, c = cls[i];
				if (c == NONE) {
					continue;
				}
				int p = lab[i];
				pCls[p] = c;
				pCells[p]++;
				pArea[p] += area;
				pX[p] += x + 0.5;
				pY[p] += y + 0.5;
				cCells[c]++;
				cArea[c] += area;
				/* The four sides: left, right (vertical edges), top, bottom (horizontal edges) */
				for (int s = 0; s < 4; s++) {
					int nx = x + (s == 0 ? -1 : s == 1 ? 1 : 0), ny = y + (s == 2 ? -1 : s == 3 ? 1 : 0);
					double len = s < 2 ? ch : g.widthAt()[s == 2 ? y : y + 1];
					boolean inside = nx >= 0 && ny >= 0 && nx < w && ny < h;
					int ni = inside ? ny * w + nx : -1;
					int nc = inside ? cls[ni] : NONE;
					if (!inside || lab[ni] != p) {
						pSides[p]++;
						pPerim[p] += len;
					}
					if (nc == NONE) {
						if (borderEdge) {
							cEdge[c] += len;
							totalEdge += len;
						}
					} else if (nc != c) {
						cEdge[c] += len;
						/* Each side between two classes once in the total */
						if (s == 1 || s == 3) {
							totalEdge += len;
						}
					}
					if (nc != NONE) {
						adj[c][nc]++;
						if (nc == c && (s == 1 || s == 3)) {
							like[c]++;
						}
					}
				}
			}
		}
		double ta = 0;
		long tc = 0;
		for (int c = 0; c < k; c++) {
			ta += cArea[c];
			tc += cCells[c];
		}
		List<Patch> patches = new ArrayList<>(np);
		double[] shape = new double[np + 1];
		for (int p = 1; p <= np; p++) {
			shape[p] = pSides[p] / (double) minPerimeter(pCells[p]);
			patches.add(new Patch(p, pCls[p], pCells[p], pArea[p], pPerim[p], shape[p], pX[p] / pCells[p], pY[p] / pCells[p]));
		}
		/* Class metrics */
		List<ClassMetrics> classes = new ArrayList<>(k);
		int[] cPatches = new int[k];
		double[] cMax = new double[k], cSum = new double[k], cSum2 = new double[k], cShape = new double[k];
		for (int p = 1; p <= np; p++) {
			int c = pCls[p];
			cPatches[c]++;
			cMax[c] = Math.max(cMax[c], pArea[p]);
			cSum[c] += pArea[p];
			cSum2[c] += pArea[p] * pArea[p];
			cShape[c] += shape[p];
		}
		double aggregation = 0;
		for (int c = 0; c < k; c++) {
			int n = cPatches[c];
			double mean = n > 0 ? cSum[c] / n : Double.NaN;
			double sd = n > 0 ? Math.sqrt(Math.max(0, cSum2[c] / n - mean * mean)) : Double.NaN;
			long max = maxLike(cCells[c]);
			double ai = max > 0 ? 100.0 * like[c] / max : Double.NaN;
			double pland = ta > 0 ? 100 * cArea[c] / ta : Double.NaN;
			if (!Double.isNaN(ai)) {
				aggregation += ai * cArea[c] / ta;
			}
			classes.add(new ClassMetrics(g.classValues()[c], cCells[c], cArea[c], pland, n, ta > 0 ? n * 1e6 / ta : Double.NaN,
					ta > 0 ? 100 * cMax[c] / ta : Double.NaN, cEdge[c], ta > 0 ? cEdge[c] * 1e4 / ta : Double.NaN, mean, sd, n > 0 ? cShape[c] / n : Double.NaN, ai));
		}
		/* Landscape metrics */
		double max = 0, sum = 0, sum2 = 0, shapeSum = 0;
		for (int p = 1; p <= np; p++) {
			max = Math.max(max, pArea[p]);
			sum += pArea[p];
			sum2 += pArea[p] * pArea[p];
			shapeSum += shape[p];
		}
		double mean = np > 0 ? sum / np : Double.NaN;
		double shannon = 0, simpsonSum = 0;
		for (int c = 0; c < k; c++) {
			double pi = cArea[c] / ta;
			if (pi > 0) {
				shannon -= pi * Math.log(pi);
				simpsonSum += pi * pi;
			}
		}
		double contagion = Double.NaN;
		if (k >= 2) {
			double s = 0;
			for (int i = 0; i < k; i++) {
				long rowSum = 0;
				for (int j = 0; j < k; j++) {
					rowSum += adj[i][j];
				}
				if (rowSum == 0) {
					continue;
				}
				/* The proportion of the class by cells (FRAGSTATS) */
				double pi = cCells[i] / (double) tc;
				for (int j = 0; j < k; j++) {
					if (adj[i][j] > 0) {
						double q = pi * adj[i][j] / rowSum;
						s += q * Math.log(q);
					}
				}
			}
			contagion = (1 + s / (2 * Math.log(k))) * 100;
		}
		double simpson = 1 - simpsonSum;
		LandscapeResult land = new LandscapeResult(ta, np, ta > 0 ? np * 1e6 / ta : Double.NaN, ta > 0 ? 100 * max / ta : Double.NaN, totalEdge,
				ta > 0 ? totalEdge * 1e4 / ta : Double.NaN, mean, np > 0 ? Math.sqrt(Math.max(0, sum2 / np - mean * mean)) : Double.NaN,
				np > 0 ? shapeSum / np : Double.NaN, k, shannon, k > 1 ? shannon / Math.log(k) : Double.NaN, simpson,
				k > 1 ? simpson / (1 - 1.0 / k) : Double.NaN, contagion, aggregation);
		return new Result(g, classes, land, patches, lab);
	}

	/* The perimeter (cell sides) of the most compact patch of n cells */
	static long minPerimeter(long n) {
		long s = (long) Math.floor(Math.sqrt(n));
		long m = n - s * s;
		return m == 0 ? 4 * s : m <= s ? 4 * s + 2 : 4 * s + 4;
	}

	/* The most like adjacencies (single count) of n cells (for the aggregation index) */
	static long maxLike(long a) {
		long n = (long) Math.floor(Math.sqrt(a));
		long m = a - n * n;
		return m == 0 ? 2 * n * (n - 1) : m <= n ? 2 * n * (n - 1) + 2 * m - 1 : 2 * n * (n - 1) + 2 * m - 2;
	}

	/* ---------------------------------------------------------------- moving window */

	/** The metrics of a moving window. */
	enum WindowMetric {
		RICHNESS("Number of classes (richness)"), SHANNON("Shannon diversity (SHDI)"), SIMPSON("Simpson diversity (SIDI)"),
		EVENNESS("Shannon evenness (SHEI)"), PROPORTION("Proportion of a class (%)"), MAJORITY("Majority (most frequent class)");

		final String label;

		WindowMetric(String label) {
			this.label = label;
		}
	}

	/**
	 * The metric in a square window of (2 r + 1) pixels around each pixel (the
	 * proportions of the classes by cells, the pixels without class not counted;
	 * NaN where the window has no class or the pixel has no data).
	 *
	 * @param classIndex the class of the proportion (an index of the grid)
	 */
	static float[] window(Grid g, int r, WindowMetric metric, int classIndex) {
		int w = g.width(), h = g.height(), k = g.classValues().length;
		int[] cls = g.cls();
		float[] out = new float[w * h];
		IntStream.range(0, h).parallel().forEach(y -> {
			int[] count = new int[Math.max(1, k)];
			int y0 = Math.max(0, y - r), y1 = Math.min(h - 1, y + r);
			int total = 0;
			for (int x = 0; x < w; x++) {
				if (x == 0) {
					for (int yy = y0; yy <= y1; yy++) {
						for (int xx = 0; xx <= Math.min(w - 1, r); xx++) {
							int c = cls[yy * w + xx];
							if (c != NONE) {
								count[c]++;
								total++;
							}
						}
					}
				} else {
					int out0 = x - r - 1, in = x + r;
					for (int yy = y0; yy <= y1; yy++) {
						if (out0 >= 0) {
							int c = cls[yy * w + out0];
							if (c != NONE) {
								count[c]--;
								total--;
							}
						}
						if (in < w) {
							int c = cls[yy * w + in];
							if (c != NONE) {
								count[c]++;
								total++;
							}
						}
					}
				}
				int i = y * w + x;
				out[i] = cls[i] == NONE || total == 0 ? Float.NaN : (float) value(count, total, metric, classIndex, g.classValues());
			}
		});
		return out;
	}

	private static double value(int[] count, int total, WindowMetric metric, int classIndex, int[] classValues) {
		switch (metric) {
		case PROPORTION:
			return classIndex >= 0 && classIndex < count.length ? 100.0 * count[classIndex] / total : Double.NaN;
		case MAJORITY: {
			int best = 0;
			for (int c = 1; c < count.length; c++) {
				if (count[c] > count[best]) {
					best = c;
				}
			}
			return classValues.length > 0 ? classValues[best] : Double.NaN;
		}
		default:
			int n = 0;
			double sh = 0, si = 0;
			for (int c : count) {
				if (c > 0) {
					n++;
					double p = c / (double) total;
					sh -= p * Math.log(p);
					si += p * p;
				}
			}
			return switch (metric) {
			case RICHNESS -> n;
			case SHANNON -> sh;
			case SIMPSON -> 1 - si;
			default -> n > 1 ? sh / Math.log(n) : 0;
			};
		}
	}
}
