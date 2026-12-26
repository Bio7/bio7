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

import java.io.File;

/**
 * The points of a LAS file (see LasReader): the coordinates relative to the
 * center (in the units of the file), the intensity, the classification, the
 * return number and the colors. The points are in the order of the octree
 * (see PointCloudOctree).
 */
public class LasData {

	/** The names of the classes of the LAS specification (ASPRS). */
	public static final String[] CLASS_NAMES = { "Created, never classified", "Unclassified", "Ground",
			"Low Vegetation", "Medium Vegetation", "High Vegetation", "Building", "Low Point (Noise)",
			"Model Key-Point", "Water", "Rail", "Road Surface", "Overlap", "Wire - Guard", "Wire - Conductor",
			"Transmission Tower", "Wire - Connector", "Bridge Deck", "High Noise" };

	/** The file (the original file if the points were converted, e.g., from LAZ). */
	public File file;
	/** The header of the file. */
	public LasReader.Header header;
	/** Every step-th point of the file was read (1: all points). */
	public long step;
	/** The program which converted the file (e.g., "R (rlas)") or null (read directly). */
	public String convertedBy;
	/** The number of points. */
	public int count;
	/** x, y, z of the points relative to the center. */
	public float[] xyz;
	/** The intensity (unsigned 16 bit). */
	public short[] intensity;
	/** The classification (unsigned 8 bit). */
	public byte[] classification;
	/** The return number (1 is the first return). */
	public byte[] returnNumber;
	/** The colors (unsigned 16 bit, r, g, b) or null. */
	public short[] rgb;
	/** True if the colors are 8 bit values (0-255). */
	public boolean rgb8;
	/** The center of the bounding box of the header (the coordinates of the file). */
	public double centerX, centerY, centerZ;
	/** The bounds of the points relative to the center (x0, x1, y0, y1, z0, z1). */
	public float[] bounds;
	/**
	 * The bounds without the noise classes (7 and 18, outliers far above or below
	 * the surface), for the display and the colors of the elevation.
	 */
	public float[] displayBounds;
	/** The 2 % and 98 % quantiles of the intensity. */
	public int intensityLow, intensityHigh;
	/** The octree for the level of detail (the points are in the order of the octree). */
	public PointCloudOctree octree;
	private final int[] classCount = new int[256];

	LasData(File file, LasReader.Header header, int capacity, long step, boolean hasRgb) {
		this.file = file;
		this.header = header;
		this.step = step;
		xyz = new float[capacity * 3];
		intensity = new short[capacity];
		classification = new byte[capacity];
		returnNumber = new byte[capacity];
		rgb = hasRgb ? new short[capacity * 3] : null;
	}

	/** Returns the name of a class (the number for the user defined classes). */
	public static String className(int code) {
		return code < CLASS_NAMES.length ? CLASS_NAMES[code] : "Class " + code;
	}

	/** Returns the number of points of a class. */
	public int getClassCount(int code) {
		return classCount[code & 0xFF];
	}

	/* Counts the points of the classes */
	void countClasses() {
		java.util.Arrays.fill(classCount, 0);
		for (int i = 0; i < count; i++) {
			classCount[classification[i] & 0xFF]++;
		}
		trim();
	}

	/**
	 * Reorders the points (in place): the new point k is the old point order[k].
	 */
	void permute(int[] order) {
		int n = count;
		/* With enough memory: a copy of each array (fast, the reading is almost sequential) */
		Runtime rt = Runtime.getRuntime();
		long free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
		if (free > (long) n * 12 * 3 / 2) {
			float[] x2 = new float[n * 3];
			for (int k = 0; k < n; k++) {
				int p = order[k] * 3;
				x2[k * 3] = xyz[p];
				x2[k * 3 + 1] = xyz[p + 1];
				x2[k * 3 + 2] = xyz[p + 2];
			}
			xyz = x2;
			x2 = null;
			short[] i2 = new short[n];
			for (int k = 0; k < n; k++) {
				i2[k] = intensity[order[k]];
			}
			intensity = i2;
			byte[] c2 = new byte[n], r2 = new byte[n];
			for (int k = 0; k < n; k++) {
				c2[k] = classification[order[k]];
				r2[k] = returnNumber[order[k]];
			}
			classification = c2;
			returnNumber = r2;
			if (rgb != null) {
				short[] g2 = new short[n * 3];
				for (int k = 0; k < n; k++) {
					System.arraycopy(rgb, order[k] * 3, g2, k * 3, 3);
				}
				rgb = g2;
			}
			return;
		}
		/* Else in place (the cycles of the permutation) */
		java.util.BitSet done = new java.util.BitSet(n);
		for (int i = 0; i < n; i++) {
			if (done.get(i) || order[i] == i) {
				done.set(i);
				continue;
			}
			/* A cycle: the point i is saved, the others are moved */
			float x = xyz[i * 3], y = xyz[i * 3 + 1], z = xyz[i * 3 + 2];
			short in = intensity[i];
			byte cl = classification[i], rn = returnNumber[i];
			short r = 0, g = 0, b = 0;
			if (rgb != null) {
				r = rgb[i * 3];
				g = rgb[i * 3 + 1];
				b = rgb[i * 3 + 2];
			}
			int j = i;
			while (true) {
				done.set(j);
				int src = order[j];
				if (src == i) {
					xyz[j * 3] = x;
					xyz[j * 3 + 1] = y;
					xyz[j * 3 + 2] = z;
					intensity[j] = in;
					classification[j] = cl;
					returnNumber[j] = rn;
					if (rgb != null) {
						rgb[j * 3] = r;
						rgb[j * 3 + 1] = g;
						rgb[j * 3 + 2] = b;
					}
					break;
				}
				System.arraycopy(xyz, src * 3, xyz, j * 3, 3);
				intensity[j] = intensity[src];
				classification[j] = classification[src];
				returnNumber[j] = returnNumber[src];
				if (rgb != null) {
					System.arraycopy(rgb, src * 3, rgb, j * 3, 3);
				}
				j = src;
			}
		}
	}

	/* The arrays with the number of points (fewer points than expected) */
	private void trim() {
		int n = count;
		if (intensity.length == n) {
			return;
		}
		xyz = java.util.Arrays.copyOf(xyz, n * 3);
		intensity = java.util.Arrays.copyOf(intensity, n);
		classification = java.util.Arrays.copyOf(classification, n);
		returnNumber = java.util.Arrays.copyOf(returnNumber, n);
		if (rgb != null) {
			rgb = java.util.Arrays.copyOf(rgb, n * 3);
		}
	}

	/* The bounds of the points which are not noise (all points if all are noise) */
	void computeDisplayBounds() {
		float[] b = { Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE };
		boolean any = false;
		for (int i = 0; i < count; i++) {
			int c = classification[i] & 0xFF;
			if (c == 7 || c == 18) {
				continue;
			}
			any = true;
			for (int a = 0; a < 3; a++) {
				float v = xyz[i * 3 + a];
				if (v < b[a * 2])
					b[a * 2] = v;
				if (v > b[a * 2 + 1])
					b[a * 2 + 1] = v;
			}
		}
		displayBounds = any ? b : bounds.clone();
		/* The 2 % and 98 % quantiles of the intensity (for the colors) */
		int[] histogram = new int[65536];
		for (int i = 0; i < count; i++) {
			histogram[intensity[i] & 0xFFFF]++;
		}
		intensityLow = quantile(histogram, count, 0.02);
		intensityHigh = quantile(histogram, count, 0.98);
	}

	private static int quantile(int[] histogram, int n, double q) {
		long target = (long) (q * n), sum = 0;
		for (int v = 0; v < histogram.length; v++) {
			sum += histogram[v];
			if (sum > target) {
				return v;
			}
		}
		return histogram.length - 1;
	}

	/** Returns the classes of the points (the codes with points). */
	public int[] getClasses() {
		int k = 0;
		for (int c = 0; c < 256; c++) {
			if (classCount[c] > 0) {
				k++;
			}
		}
		int[] codes = new int[k];
		k = 0;
		for (int c = 0; c < 256; c++) {
			if (classCount[c] > 0) {
				codes[k++] = c;
			}
		}
		return codes;
	}
}
