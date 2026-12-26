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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Contour lines of a raster (marching squares between the pixel centers, linear
 * interpolation, saddles decided by the mean of the cell): polylines in pixel
 * coordinates of ImageJ (the center of the first pixel is 0.5, 0.5). Cells with
 * no data (NaN) are left out.
 */
public final class GeoContours {

	private GeoContours() {
	}

	/** The lines of a level: each line as {x[], y[]} (closed lines end at their start). */
	public static List<float[][]> lines(float[] z, int w, int h, double level) {
		/* The crossings of the edges: a horizontal edge (i, j)-(i+1, j) has the id 2 * (j * w + i), a vertical edge (i, j)-(i, j+1) the id + 1 */
		Map<Long, float[]> points = new HashMap<>();
		List<long[]> segments = new ArrayList<>();
		for (int j = 0; j < h - 1; j++) {
			for (int i = 0; i < w - 1; i++) {
				float v0 = z[j * w + i], v1 = z[j * w + i + 1], v2 = z[(j + 1) * w + i + 1], v3 = z[(j + 1) * w + i];
				if (Float.isNaN(v0) || Float.isNaN(v1) || Float.isNaN(v2) || Float.isNaN(v3)) {
					continue;
				}
				int c = (v0 >= level ? 1 : 0) | (v1 >= level ? 2 : 0) | (v2 >= level ? 4 : 0) | (v3 >= level ? 8 : 0);
				if (c == 0 || c == 15) {
					continue;
				}
				long top = 2L * (j * (long) w + i), bottom = 2L * ((j + 1) * (long) w + i), left = top + 1, right = 2L * (j * (long) w + i + 1) + 1;
				if (c == 5 || c == 10) {
					boolean centerHigh = (v0 + v1 + v2 + v3) / 4.0 >= level;
					if (c == 5 == centerHigh) {
						/* The low corners (v1, v3) are separated */
						add(segments, top, right);
						add(segments, bottom, left);
					} else {
						/* The high corners (v0, v2) are separated */
						add(segments, left, top);
						add(segments, right, bottom);
					}
				} else {
					long[] crossed = new long[2];
					int k = 0;
					if ((c & 1) != (c >> 1 & 1)) {
						crossed[k++] = top;
					}
					if ((c >> 1 & 1) != (c >> 2 & 1)) {
						crossed[k++] = right;
					}
					if ((c >> 2 & 1) != (c >> 3 & 1)) {
						crossed[k++] = bottom;
					}
					if ((c >> 3 & 1) != (c & 1)) {
						crossed[k++] = left;
					}
					add(segments, crossed[0], crossed[1]);
				}
				point(points, top, i, j, v0, v1, level, true);
				point(points, bottom, i, j + 1, v3, v2, level, true);
				point(points, left, i, j, v0, v3, level, false);
				point(points, right, i + 1, j, v1, v2, level, false);
			}
		}
		return chain(segments, points);
	}

	private static void add(List<long[]> segments, long a, long b) {
		segments.add(new long[] { a, b });
	}

	private static void point(Map<Long, float[]> points, long id, int i, int j, float a, float b, double level, boolean horizontal) {
		if (a >= level == b >= level || points.containsKey(id)) {
			return;
		}
		float t = (float) ((level - a) / (b - a));
		points.put(id, horizontal ? new float[] { i + 0.5f + t, j + 0.5f } : new float[] { i + 0.5f, j + 0.5f + t });
	}

	/* The segments joined at their common edges */
	private static List<float[][]> chain(List<long[]> segments, Map<Long, float[]> points) {
		Map<Long, int[]> at = new HashMap<>();
		for (int s = 0; s < segments.size(); s++) {
			for (long e : segments.get(s)) {
				int[] l = at.get(e);
				if (l == null) {
					at.put(e, new int[] { s, -1 });
				} else {
					l[1] = s;
				}
			}
		}
		boolean[] used = new boolean[segments.size()];
		List<float[][]> lines = new ArrayList<>();
		for (int s = 0; s < segments.size(); s++) {
			if (used[s]) {
				continue;
			}
			used[s] = true;
			Deque<Long> line = new ArrayDeque<>();
			line.add(segments.get(s)[0]);
			line.add(segments.get(s)[1]);
			extend(line, false, segments, at, used);
			extend(line, true, segments, at, used);
			float[][] xy = new float[2][line.size()];
			int k = 0;
			for (long e : line) {
				float[] p = points.get(e);
				xy[0][k] = p[0];
				xy[1][k++] = p[1];
			}
			lines.add(xy);
		}
		return lines;
	}

	private static void extend(Deque<Long> line, boolean front, List<long[]> segments, Map<Long, int[]> at, boolean[] used) {
		while (true) {
			long end = front ? line.peekFirst() : line.peekLast();
			int[] l = at.get(end);
			int next = -1;
			for (int s : l) {
				if (s >= 0 && !used[s]) {
					next = s;
					break;
				}
			}
			if (next < 0) {
				return;
			}
			used[next] = true;
			long[] seg = segments.get(next);
			long other = seg[0] == end ? seg[1] : seg[0];
			if (front) {
				line.addFirst(other);
			} else {
				line.addLast(other);
			}
		}
	}
}
