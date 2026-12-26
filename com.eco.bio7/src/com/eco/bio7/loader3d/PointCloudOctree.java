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
package com.eco.bio7.loader3d;

import java.util.Arrays;

/**
 * An octree for the level of detail of a point cloud (a nested octree): each
 * node keeps an evenly spaced subset of the points of its cube (at most one
 * point per cell of a grid of GRID^3 cells), the other points go to the eight
 * children (with half of the spacing). The root shows the whole cloud coarsely,
 * the nodes together contain all points once. The points of the LasData are
 * reordered: the points of a node are one range, in the node sorted by the
 * class (each class is one range of the node).
 */
public final class PointCloudOctree {

	/** The cells of a node per axis (the spacing of a node is size / GRID). */
	public static final int GRID = 128;
	/* Nodes with fewer points are not divided */
	private static final int MAX_LEAF = 20_000;
	private static final int MAX_DEPTH = 24;

	/** The number of nodes. */
	public int nodes;
	/** The cube of a node: x, y, z of the minimum and the size (4 values per node). */
	public float[] cube;
	/** The first point and the number of points of a node. */
	public int[] start, count;
	/** The depth of a node (0: root). */
	public byte[] depth;
	/** The children (8 per node, -1: no child). */
	public int[] children;
	/** The class ranges of a node: rangeFirst[node] to rangeFirst[node + 1] (exclusive). */
	public int[] rangeFirst;
	/** The class, the first point and the number of points of a class range. */
	public byte[] rangeClass;
	public int[] rangeStart, rangeCount;
	/** The tight bounds of the points of a node and its children (x0, y0, z0, x1, y1, z1 per node). */
	public float[] bounds;

	private PointCloudOctree() {
	}

	/** Returns the spacing of the points of a node (the size of a cell). */
	public float spacing(int node) {
		return cube[node * 4 + 3] / GRID;
	}

	/* A growing int list */
	private static final class IntList {
		int[] a = new int[1024];
		int n;

		void add(int v) {
			if (n == a.length) {
				a = Arrays.copyOf(a, n * 2);
			}
			a[n++] = v;
		}
	}

	/* The nodes while building */
	private static final class Builder {
		final IntList start = new IntList(), count = new IntList(), children = new IntList(), depth = new IntList();
		float[] cube = new float[4096];
		int nodes;

		int add(float x, float y, float z, float size, int d) {
			int i = nodes++;
			if (cube.length < nodes * 4) {
				cube = Arrays.copyOf(cube, cube.length * 2);
			}
			cube[i * 4] = x;
			cube[i * 4 + 1] = y;
			cube[i * 4 + 2] = z;
			cube[i * 4 + 3] = size;
			start.add(0);
			count.add(0);
			depth.add(d);
			for (int k = 0; k < 8; k++) {
				children.add(-1);
			}
			return i;
		}
	}

	/**
	 * Builds the octree and reorders the points of the data.
	 *
	 * @param d        the points
	 * @param progress the progress (can be null)
	 * @return the octree or null if canceled
	 */
	public static PointCloudOctree build(LasData d, LasReader.Progress progress) {
		int n = d.count;
		float[] b = d.bounds;
		float size = Math.max(Math.max(b[1] - b[0], b[3] - b[2]), Math.max(b[5] - b[4], 1e-6f));
		/* A little larger (the maximum is inside of the cube) */
		size *= 1.0001f;
		/*
		 * The points in the order of the file (a node takes the first point of a cell;
		 * the grid keeps the points evenly spaced, the order of the file is coherent in
		 * the memory)
		 */
		int[] order = new int[n];
		for (int i = 0; i < n; i++) {
			order[i] = i;
		}
		int[] temp = new int[n];
		byte[] octant = new byte[n];
		Builder builder = new Builder();
		builder.add(b[0], b[2], b[4], size, 0);
		long[] occupied = new long[GRID * GRID * GRID / 64];
		IntList used = new IntList();
		long[] done = { 0 };
		/* Depth first with an own stack: node, first, end */
		IntList stack = new IntList();
		stack.add(0);
		stack.add(0);
		stack.add(n);
		while (stack.n > 0) {
			int end = stack.a[--stack.n], from = stack.a[--stack.n], node = stack.a[--stack.n];
			int total = end - from;
			builder.start.a[node] = from;
			float cx = builder.cube[node * 4], cy = builder.cube[node * 4 + 1], cz = builder.cube[node * 4 + 2];
			float cs = builder.cube[node * 4 + 3];
			int nodeDepth = builder.depth.a[node];
			if (total <= MAX_LEAF || nodeDepth >= MAX_DEPTH) {
				builder.count.a[node] = total;
				done[0] += total;
			} else {
				/* The first point of each cell stays in the node (to the front, the order is kept) */
				float cell = cs / GRID;
				int kept = 0, rest = 0;
				for (int k = from; k < end; k++) {
					int p = order[k];
					int ix = clamp((int) ((d.xyz[p * 3] - cx) / cell));
					int iy = clamp((int) ((d.xyz[p * 3 + 1] - cy) / cell));
					int iz = clamp((int) ((d.xyz[p * 3 + 2] - cz) / cell));
					int key = (iz * GRID + iy) * GRID + ix;
					long bit = 1L << (key & 63);
					if ((occupied[key >> 6] & bit) == 0) {
						occupied[key >> 6] |= bit;
						used.add(key >> 6);
						order[from + kept++] = p;
					} else {
						temp[rest++] = p;
					}
				}
				for (int k = 0; k < used.n; k++) {
					occupied[used.a[k]] = 0;
				}
				used.n = 0;
				builder.count.a[node] = kept;
				done[0] += kept;
				/* The other points to the children: sorted by the octant (stable) */
				float half = cs / 2;
				int[] octantCount = new int[8];
				for (int k = 0; k < rest; k++) {
					int p = temp[k];
					int o = (d.xyz[p * 3] >= cx + half ? 1 : 0) | (d.xyz[p * 3 + 1] >= cy + half ? 2 : 0)
							| (d.xyz[p * 3 + 2] >= cz + half ? 4 : 0);
					octant[k] = (byte) o;
					octantCount[o]++;
				}
				int[] next = new int[8];
				int sum = from + kept;
				for (int o = 0; o < 8; o++) {
					next[o] = sum;
					sum += octantCount[o];
				}
				int[] childStart = next.clone();
				for (int k = 0; k < rest; k++) {
					order[next[octant[k]]++] = temp[k];
				}
				/* The children in reverse order on the stack (octant 0 first) */
				for (int o = 7; o >= 0; o--) {
					if (octantCount[o] == 0) {
						continue;
					}
					int child = builder.add(cx + ((o & 1) != 0 ? half : 0), cy + ((o & 2) != 0 ? half : 0),
							cz + ((o & 4) != 0 ? half : 0), half, nodeDepth + 1);
					builder.children.a[node * 8 + o] = child;
					stack.add(child);
					stack.add(childStart[o]);
					stack.add(childStart[o] + octantCount[o]);
				}
			}
			if (progress != null && !progress.update(done[0], n)) {
				return null;
			}
		}
		temp = null;
		octant = null;
		PointCloudOctree t = new PointCloudOctree();
		t.nodes = builder.nodes;
		t.cube = Arrays.copyOf(builder.cube, t.nodes * 4);
		t.start = Arrays.copyOf(builder.start.a, t.nodes);
		t.count = Arrays.copyOf(builder.count.a, t.nodes);
		t.children = Arrays.copyOf(builder.children.a, t.nodes * 8);
		t.depth = new byte[t.nodes];
		for (int i = 0; i < t.nodes; i++) {
			t.depth[i] = (byte) builder.depth.a[i];
		}
		/* In a node: sorted by the class (stable), the class ranges */
		IntList rFirst = new IntList(), rStart = new IntList(), rCount = new IntList(), rClass = new IntList();
		int[] classCount = new int[256];
		for (int i = 0; i < t.nodes; i++) {
			rFirst.add(rStart.n);
			int s = t.start[i], c = t.count[i];
			Arrays.fill(classCount, 0);
			for (int k = s; k < s + c; k++) {
				classCount[d.classification[order[k]] & 0xFF]++;
			}
			int[] next = new int[256];
			int sum = s;
			for (int cl = 0; cl < 256; cl++) {
				next[cl] = sum;
				if (classCount[cl] > 0) {
					rStart.add(sum);
					rCount.add(classCount[cl]);
					rClass.add(cl);
				}
				sum += classCount[cl];
			}
			if (rStart.n - rFirst.a[i] > 1) {
				int[] copy = Arrays.copyOfRange(order, s, s + c);
				for (int p : copy) {
					order[next[d.classification[p] & 0xFF]++] = p;
				}
			}
		}
		rFirst.add(rStart.n);
		t.rangeFirst = Arrays.copyOf(rFirst.a, rFirst.n);
		t.rangeStart = Arrays.copyOf(rStart.a, rStart.n);
		t.rangeCount = Arrays.copyOf(rCount.a, rCount.n);
		t.rangeClass = new byte[rClass.n];
		for (int i = 0; i < rClass.n; i++) {
			t.rangeClass[i] = (byte) rClass.a[i];
		}
		/* The points in the order of the octree */
		d.permute(order);
		t.computeBounds(d);
		return t;
	}

	private static int clamp(int v) {
		return v < 0 ? 0 : v >= GRID ? GRID - 1 : v;
	}

	/* The tight bounds of the nodes (with the children, from the leaves up) */
	private void computeBounds(LasData d) {
		bounds = new float[nodes * 6];
		/* The children have larger indices than the parents (built depth first) */
		for (int i = nodes - 1; i >= 0; i--) {
			float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE;
			float x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
			for (int k = start[i], e = start[i] + count[i]; k < e; k++) {
				float x = d.xyz[k * 3], y = d.xyz[k * 3 + 1], z = d.xyz[k * 3 + 2];
				if (x < x0)
					x0 = x;
				if (x > x1)
					x1 = x;
				if (y < y0)
					y0 = y;
				if (y > y1)
					y1 = y;
				if (z < z0)
					z0 = z;
				if (z > z1)
					z1 = z;
			}
			for (int o = 0; o < 8; o++) {
				int c = children[i * 8 + o];
				if (c >= 0) {
					x0 = Math.min(x0, bounds[c * 6]);
					y0 = Math.min(y0, bounds[c * 6 + 1]);
					z0 = Math.min(z0, bounds[c * 6 + 2]);
					x1 = Math.max(x1, bounds[c * 6 + 3]);
					y1 = Math.max(y1, bounds[c * 6 + 4]);
					z1 = Math.max(z1, bounds[c * 6 + 5]);
				}
			}
			System.arraycopy(new float[] { x0, y0, z0, x1, y1, z1 }, 0, bounds, i * 6, 6);
		}
	}

	/** Returns the deepest level of the nodes. */
	public int maxDepth() {
		int m = 0;
		for (byte b : depth) {
			m = Math.max(m, b);
		}
		return m;
	}
}
