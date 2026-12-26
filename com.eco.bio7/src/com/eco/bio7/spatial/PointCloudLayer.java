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
package com.eco.bio7.spatial;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

import com.eco.bio7.loader3d.LasData;
import com.eco.bio7.loader3d.PointCloudOctree;
import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GLContext;

/**
 * A point cloud (LiDAR, see LasData) in the 3D view: the points are drawn with
 * the colors of the elevation, the intensity, the classification, the colors
 * of the file or the return number. The cloud fits into the space of the view
 * (the longest horizontal side), the z axis can be exaggerated.
 * <p>
 * The level of detail (see PointCloudOctree): each frame draws the nodes of the
 * octree in the view, the nearest (largest on the screen) first, up to the
 * point budget; a node is refined (its children are drawn too) while its points
 * are farther apart on the screen than the size of a point. The nodes are in
 * buffers of the graphics card, loaded when they are needed (a part per frame)
 * and removed when they were not used for the longest time (beyond twice the
 * budget). The classes can be hidden (each class is one range of a node).
 */
public class PointCloudLayer {

	/** The color modes (see setColorMode). */
	public static final String[] COLOR_MODES = { "Elevation", "Intensity", "Classification", "RGB (File)",
			"Return Number" };
	public static final int COLOR_ELEVATION = 0, COLOR_INTENSITY = 1, COLOR_CLASS = 2, COLOR_RGB = 3,
			COLOR_RETURN = 4;
	/** The default number of points which are drawn at most. */
	public static final int DEFAULT_BUDGET = 5_000_000;

	/* The colors of the classes of the LAS specification (others: gray) */
	private static final int[] CLASS_COLORS = { 0x9E9E9E, 0xBDBDBD, 0xA0522D, 0x9ACD32, 0x32A852, 0x1B6B2F, 0xE53935,
			0xFF00FF, 0xFFD54F, 0x1E88E5, 0x6D4C41, 0x757575, 0xB0BEC5, 0xFFB300, 0xFFEB3B, 0x8E24AA, 0xFFA726,
			0x00ACC1, 0xD81B60 };
	/* The colors of the return numbers 1, 2, 3, 4, 5 and more */
	private static final int[] RETURN_COLORS = { 0x1E88E5, 0x43A047, 0xFDD835, 0xFB8C00, 0xE53935, 0x8E24AA };
	/* A perceptual color ramp (dark blue - green - yellow) for the elevation */
	private static final int[] RAMP = { 0x440154, 0x3B528B, 0x21918C, 0x5EC962, 0xFDE725 };
	/* The points which are loaded to the graphics card per frame (colors count a quarter) */
	private static final int UPLOAD_PER_FRAME = 1_500_000;

	private volatile LasData data;
	private volatile boolean show = true;
	private volatile int colorMode = COLOR_ELEVATION;
	/* Incremented when the colors change (the colors of the nodes are loaded again) */
	private volatile int colorVersion;
	private volatile float pointSize = 2;
	private volatile boolean round = true;
	private volatile float exaggeration = 1;
	private volatile int pointBudget = DEFAULT_BUDGET;
	private final boolean[] hiddenClasses = new boolean[256];

	/* A node in the graphics card */
	private static final class NodeBuffers {
		final int positions, colors, points;
		int colorVersion = -1;
		long frame;

		NodeBuffers(int positions, int colors, int points) {
			this.positions = positions;
			this.colors = colors;
			this.points = points;
		}
	}

	/* The nodes in the graphics card (only used in the OpenGL thread) */
	private final Map<Integer, NodeBuffers> cache = new HashMap<>();
	private long cachedPoints;
	private LasData cacheData;
	private GLContext cacheContext;
	private long frame;
	private ByteBuffer scratch;
	/* The last frame (for the information) */
	private volatile int drawnPoints, drawnNodes;
	private Runnable listener;

	/** Sets the points (null removes the cloud). Can be called in any thread. */
	public void setData(LasData data) {
		this.data = data;
		synchronized (hiddenClasses) {
			Arrays.fill(hiddenClasses, false);
			/* Noise is hidden by default */
			hiddenClasses[7] = true;
			hiddenClasses[18] = true;
		}
		if (data != null && data.rgb != null && colorMode == COLOR_ELEVATION) {
			colorMode = COLOR_RGB;
		} else if (data != null && data.rgb == null && colorMode == COLOR_RGB) {
			colorMode = COLOR_ELEVATION;
		}
		colorVersion++;
		changed();
	}

	/** Returns the points or null. */
	public LasData getData() {
		return data;
	}

	/** Returns true if a point cloud is displayed. */
	public boolean isDisplayed() {
		return show && data != null;
	}

	public void setShow(boolean show) {
		this.show = show;
	}

	public boolean isShow() {
		return show;
	}

	/** Sets the color mode (see COLOR_MODES). */
	public void setColorMode(int mode) {
		if (mode != colorMode) {
			colorMode = mode;
			colorVersion++;
		}
	}

	public int getColorMode() {
		return colorMode;
	}

	/** Sets the size of the points in pixels (of the display). */
	public void setPointSize(float size) {
		pointSize = Math.max(1, size);
	}

	public float getPointSize() {
		return pointSize;
	}

	/** Draws round points (else squares). */
	public void setRound(boolean round) {
		this.round = round;
	}

	public boolean isRound() {
		return round;
	}

	/** Sets the exaggeration of the z axis (1: the same scale as x and y). */
	public void setExaggeration(float exaggeration) {
		this.exaggeration = Math.max(0.01f, exaggeration);
	}

	public float getExaggeration() {
		return exaggeration;
	}

	/** Sets the number of points which are drawn at most (the level of detail). */
	public void setPointBudget(int points) {
		pointBudget = Math.max(100_000, points);
	}

	public int getPointBudget() {
		return pointBudget;
	}

	/** Returns the points and the nodes of the last frame. */
	public int[] getDrawn() {
		return new int[] { drawnPoints, drawnNodes };
	}

	/** Hides or shows the points of a class. */
	public void setClassHidden(int code, boolean hidden) {
		synchronized (hiddenClasses) {
			hiddenClasses[code & 0xFF] = hidden;
		}
	}

	public boolean isClassHidden(int code) {
		synchronized (hiddenClasses) {
			return hiddenClasses[code & 0xFF];
		}
	}

	/** A listener which is called when the points are set (in the calling thread). */
	public void setListener(Runnable listener) {
		this.listener = listener;
	}

	private void changed() {
		Runnable l = listener;
		if (l != null) {
			l.run();
		}
	}

	/**
	 * Returns the extent of the cloud in the view (x0, x1, y0, y1, z0, z1) or null:
	 * the longest horizontal side fits into the space of the view.
	 *
	 * @param grid      the 3D view
	 * @param cartesian true if the axes are from -size to +size
	 */
	public double[] getSceneBounds(SpatialStructure grid, boolean cartesian) {
		LasData d = data;
		if (d == null || grid == null) {
			return null;
		}
		double[] t = transform(d, grid, cartesian);
		float[] b = d.displayBounds;
		return new double[] { t[0] + b[0] * t[3], t[0] + b[1] * t[3], t[1] + b[2] * t[3], t[1] + b[3] * t[3],
				t[2] + b[4] * t[4], t[2] + b[5] * t[4] };
	}

	/* The translation (x, y, z) and the scale (horizontal, vertical) of the points in the view */
	private double[] transform(LasData d, SpatialStructure grid, boolean cartesian) {
		float[] b = d.displayBounds;
		double ax = grid.getAxisSizeX(), ay = grid.getAxisSizeY();
		double width = Math.max(1e-9, b[1] - b[0]), depth = Math.max(1e-9, b[3] - b[2]);
		/* The space: -size to +size (Cartesian) or 0 to size */
		double spaceX = cartesian ? 2 * ax : ax, spaceY = cartesian ? 2 * ay : ay;
		double scale = Math.min(spaceX / width, spaceY / depth);
		double zScale = scale * exaggeration;
		/* The center of the cloud in the center of the space, the lowest point on the ground */
		double mx = (b[0] + b[1]) / 2, my = (b[2] + b[3]) / 2;
		double tx = (cartesian ? 0 : ax / 2) - mx * scale;
		double ty = (cartesian ? 0 : ay / 2) - my * scale;
		double tz = cartesian ? -(b[4] + b[5]) / 2 * zScale : -b[4] * zScale;
		return new double[] { tx, ty, tz, scale, zScale };
	}

	/**
	 * Draws the points (in the OpenGL thread, with the clip planes of the
	 * clipping).
	 *
	 * @param pixelScale the pixels of the display per point of the window (e.g., 2
	 *                   on a Retina display)
	 */
	public void render(GL2 gl, SpatialStructure grid, boolean cartesian, float pixelScale) {
		LasData d = data;
		GLContext context = GLContext.getCurrent();
		if (!cache.isEmpty() && (d != cacheData || cacheContext != context)) {
			/* Removed, new points or a new context (the buffers of the old context are gone) */
			if (cacheContext == context) {
				for (NodeBuffers nb : cache.values()) {
					gl.glDeleteBuffers(2, new int[] { nb.positions, nb.colors }, 0);
				}
			}
			cache.clear();
			cachedPoints = 0;
		}
		cacheData = d;
		cacheContext = context;
		if (d == null || !show || d.octree == null) {
			drawnPoints = 0;
			drawnNodes = 0;
			return;
		}
		frame++;
		boolean[] hidden;
		synchronized (hiddenClasses) {
			hidden = hiddenClasses.clone();
		}
		double[] t = transform(d, grid, cartesian);
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_POINT_BIT | GL2.GL_CURRENT_BIT);
		gl.glPushClientAttrib(GL2.GL_CLIENT_VERTEX_ARRAY_BIT);
		gl.glPushMatrix();
		gl.glTranslated(t[0], t[1], t[2]);
		gl.glScaled(t[3], t[3], t[4]);
		float pointPixels = pointSize * Math.max(1, pixelScale);
		Selection selection = select(gl, d.octree, hidden, pointPixels);
		List<Integer> nodes = selection.nodes;
		upload(gl, d, nodes);
		gl.glDisable(GL2.GL_LIGHTING);
		gl.glDisable(GL.GL_TEXTURE_2D);
		gl.glEnable(GL.GL_DEPTH_TEST);
		gl.glPointSize(pointPixels);
		if (round) {
			gl.glEnable(GL2.GL_POINT_SMOOTH);
			gl.glHint(GL2.GL_POINT_SMOOTH_HINT, GL.GL_NICEST);
		} else {
			gl.glDisable(GL2.GL_POINT_SMOOTH);
		}
		gl.glEnableClientState(GL2.GL_VERTEX_ARRAY);
		gl.glEnableClientState(GL2.GL_COLOR_ARRAY);
		PointCloudOctree o = d.octree;
		int points = 0, drawn = 0;
		float size = pointPixels;
		for (int i = 0; i < nodes.size(); i++) {
			int node = nodes.get(i);
			NodeBuffers nb = cache.get(node);
			if (nb == null || nb.colorVersion < 0) {
				/* Not loaded yet (the next frames) */
				continue;
			}
			/* Larger points for a node without its finer children (no gaps) */
			if (selection.sizes[i] != size) {
				size = selection.sizes[i];
				gl.glPointSize(size);
			}
			gl.glBindBuffer(GL.GL_ARRAY_BUFFER, nb.positions);
			gl.glVertexPointer(3, GL.GL_FLOAT, 0, 0);
			gl.glBindBuffer(GL.GL_ARRAY_BUFFER, nb.colors);
			gl.glColorPointer(3, GL.GL_UNSIGNED_BYTE, 0, 0);
			/* Each visible class is one range of the node */
			int first = o.start[node];
			for (int r = o.rangeFirst[node]; r < o.rangeFirst[node + 1]; r++) {
				if (!hidden[o.rangeClass[r] & 0xFF]) {
					gl.glDrawArrays(GL.GL_POINTS, o.rangeStart[r] - first, o.rangeCount[r]);
					points += o.rangeCount[r];
				}
			}
			drawn++;
		}
		drawnPoints = points;
		drawnNodes = drawn;
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
		gl.glPopMatrix();
		gl.glPopClientAttrib();
		gl.glPopAttrib();
		evict(gl);
	}

	/*
	 * The nodes of the frame (the matrices of the points are set): the nodes in the
	 * view, the largest on the screen first, up to the point budget; the children
	 * of a node if its points are farther apart than a point on the screen.
	 */
	/* The nodes of a frame and the size of their points */
	static final class Selection {
		final List<Integer> nodes;
		final float[] sizes;

		Selection(List<Integer> nodes, float[] sizes) {
			this.nodes = nodes;
			this.sizes = sizes;
		}
	}

	private Selection select(GL2 gl, PointCloudOctree o, boolean[] hidden, float pointPixels) {
		float[] mv = new float[16], pr = new float[16];
		int[] vp = new int[4];
		gl.glGetFloatv(GL2.GL_MODELVIEW_MATRIX, mv, 0);
		gl.glGetFloatv(GL2.GL_PROJECTION_MATRIX, pr, 0);
		gl.glGetIntegerv(GL.GL_VIEWPORT, vp, 0);
		return select(o, hidden, pointPixels, mv, pr, vp, pointBudget);
	}

	/* The selection with the matrices (model view, projection) and the viewport */
	static Selection select(PointCloudOctree o, boolean[] hidden, float pointPixels, float[] mv, float[] pr, int[] vp,
			long budget) {
		float[] mvp = multiply(pr, mv);
		/* The scale of the model view (the largest axis: conservative) */
		double scale = 0;
		for (int c = 0; c < 3; c++) {
			scale = Math.max(scale, Math.sqrt(mv[c * 4] * mv[c * 4] + mv[c * 4 + 1] * mv[c * 4 + 1] + mv[c * 4 + 2] * mv[c * 4 + 2]));
		}
		boolean perspective = pr[15] == 0;
		double focal = pr[5] * vp[3] / 2.0;
		List<Integer> result = new ArrayList<>();
		/* The queue: the size on the screen (largest first) */
		PriorityQueue<double[]> queue = new PriorityQueue<>((a, b) -> Double.compare(b[0], a[0]));
		if (!inView(mvp, o.bounds, 0)) {
			return new Selection(result, new float[0]);
		}
		/* Of the accepted nodes: the children in the view, the accepted children; the spacing on the screen */
		Map<Integer, int[]> children = new HashMap<>();
		Map<Integer, Double> spacings = new HashMap<>();
		double[] rootSize = screenSize(mv, o.bounds, 0, scale, perspective, focal);
		queue.add(new double[] { rootSize[0], 0, rootSize[1], -1 });
		long used = 0;
		while (!queue.isEmpty()) {
			double[] q = queue.poll();
			int node = (int) q[1];
			double pixelsPerUnit = q[2];
			int parent = (int) q[3];
			int points = 0;
			for (int r = o.rangeFirst[node]; r < o.rangeFirst[node + 1]; r++) {
				if (!hidden[o.rangeClass[r] & 0xFF]) {
					points += o.rangeCount[r];
				}
			}
			if (used + points > budget && used > 0) {
				break;
			}
			used += points;
			if (points > 0) {
				result.add(node);
			}
			if (parent >= 0) {
				children.get(parent)[1]++;
			}
			int[] counts = new int[2];
			children.put(node, counts);
			/*
			 * The refinement: the spacing of the points of the node on the screen (a point
			 * is somewhere in its cell: the gaps can be twice the spacing)
			 */
			double spacing = o.spacing(node) * scale * pixelsPerUnit;
			spacings.put(node, spacing);
			if (spacing <= pointPixels / 2) {
				continue;
			}
			for (int c = 0; c < 8; c++) {
				int child = o.children[node * 8 + c];
				if (child < 0 || !inView(mvp, o.bounds, child)) {
					continue;
				}
				double[] size = screenSize(mv, o.bounds, child, scale, perspective, focal);
				queue.add(new double[] { size[0], child, size[1], node });
				counts[0]++;
			}
		}
		/*
		 * The size of the points: larger for a node whose children are not all drawn
		 * (the budget), up to its spacing on the screen (at most four times)
		 */
		float[] sizes = new float[result.size()];
		for (int i = 0; i < sizes.length; i++) {
			int node = result.get(i);
			int[] counts = children.get(node);
			sizes[i] = pointPixels;
			if (counts[1] < counts[0]) {
				sizes[i] = (float) Math.max(pointPixels, Math.min(spacings.get(node), 4 * pointPixels));
			}
		}
		return new Selection(result, sizes);
	}

	/* The size of a node on the screen (radius in pixels) and the pixels per unit of the points */
	private static double[] screenSize(float[] mv, float[] b, int node, double scale, boolean perspective, double focal) {
		int i = node * 6;
		double cx = (b[i] + b[i + 3]) / 2, cy = (b[i + 1] + b[i + 4]) / 2, cz = (b[i + 2] + b[i + 5]) / 2;
		double dx = b[i + 3] - b[i], dy = b[i + 4] - b[i + 1], dz = b[i + 5] - b[i + 2];
		double radius = Math.sqrt(dx * dx + dy * dy + dz * dz) / 2 * scale;
		if (!perspective) {
			return new double[] { radius * focal, focal };
		}
		double ex = mv[0] * cx + mv[4] * cy + mv[8] * cz + mv[12];
		double ey = mv[1] * cx + mv[5] * cy + mv[9] * cz + mv[13];
		double ez = mv[2] * cx + mv[6] * cy + mv[10] * cz + mv[14];
		double distance = Math.sqrt(ex * ex + ey * ey + ez * ez) - radius;
		if (distance <= radius * 1e-3) {
			/* The camera in the node */
			return new double[] { Double.MAX_VALUE / 2, 1e9 };
		}
		double pixelsPerUnit = focal / distance;
		return new double[] { radius * pixelsPerUnit, pixelsPerUnit };
	}

	/* False if the bounds of a node are outside of a plane of the view (all eight corners) */
	private static boolean inView(float[] m, float[] b, int node) {
		int i = node * 6;
		int outside = 0x3F;
		for (int k = 0; k < 8; k++) {
			float x = (k & 1) == 0 ? b[i] : b[i + 3], y = (k & 2) == 0 ? b[i + 1] : b[i + 4], z = (k & 4) == 0 ? b[i + 2] : b[i + 5];
			float cx = m[0] * x + m[4] * y + m[8] * z + m[12];
			float cy = m[1] * x + m[5] * y + m[9] * z + m[13];
			float cz = m[2] * x + m[6] * y + m[10] * z + m[14];
			float cw = m[3] * x + m[7] * y + m[11] * z + m[15];
			int code = (cx < -cw ? 1 : 0) | (cx > cw ? 2 : 0) | (cy < -cw ? 4 : 0) | (cy > cw ? 8 : 0) | (cz < -cw ? 16 : 0)
					| (cz > cw ? 32 : 0);
			outside &= code;
			if (outside == 0) {
				return true;
			}
		}
		return outside == 0;
	}

	/* a * b (column major 4 x 4) */
	private static float[] multiply(float[] a, float[] b) {
		float[] r = new float[16];
		for (int c = 0; c < 4; c++) {
			for (int row = 0; row < 4; row++) {
				float s = 0;
				for (int k = 0; k < 4; k++) {
					s += a[k * 4 + row] * b[c * 4 + k];
				}
				r[c * 4 + row] = s;
			}
		}
		return r;
	}

	/* Loads the missing nodes (and the changed colors) of the frame, the first nodes first */
	private void upload(GL2 gl, LasData d, List<Integer> nodes) {
		PointCloudOctree o = d.octree;
		int version = colorVersion, mode = colorMode;
		long work = 0;
		for (int node : nodes) {
			NodeBuffers nb = cache.get(node);
			int n = o.count[node];
			if (nb == null) {
				if (work >= UPLOAD_PER_FRAME) {
					continue;
				}
				int[] ids = new int[2];
				gl.glGenBuffers(2, ids, 0);
				nb = new NodeBuffers(ids[0], ids[1], n);
				ByteBuffer pos = scratch(n * 12);
				pos.asFloatBuffer().put(d.xyz, o.start[node] * 3, n * 3);
				gl.glBindBuffer(GL.GL_ARRAY_BUFFER, nb.positions);
				gl.glBufferData(GL.GL_ARRAY_BUFFER, (long) n * 12, pos, GL.GL_STATIC_DRAW);
				cache.put(node, nb);
				cachedPoints += n;
				work += n;
			}
			nb.frame = frame;
			if (nb.colorVersion != version && work < UPLOAD_PER_FRAME) {
				ByteBuffer col = scratch(n * 3);
				colors(d, mode, o.start[node], n, col);
				col.rewind();
				gl.glBindBuffer(GL.GL_ARRAY_BUFFER, nb.colors);
				gl.glBufferData(GL.GL_ARRAY_BUFFER, (long) n * 3, col, GL.GL_STATIC_DRAW);
				nb.colorVersion = version;
				work += n / 4;
			}
		}
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
	}

	/* Removes the nodes which were not used for the longest time (beyond twice the budget) */
	private void evict(GL2 gl) {
		long limit = Math.max(2L * pointBudget, 2_000_000L);
		if (cachedPoints <= limit) {
			return;
		}
		List<Map.Entry<Integer, NodeBuffers>> old = new ArrayList<>();
		for (Map.Entry<Integer, NodeBuffers> e : cache.entrySet()) {
			if (e.getValue().frame != frame) {
				old.add(e);
			}
		}
		old.sort((a, b) -> Long.compare(a.getValue().frame, b.getValue().frame));
		Iterator<Map.Entry<Integer, NodeBuffers>> it = old.iterator();
		while (cachedPoints > limit && it.hasNext()) {
			Map.Entry<Integer, NodeBuffers> e = it.next();
			NodeBuffers nb = e.getValue();
			gl.glDeleteBuffers(2, new int[] { nb.positions, nb.colors }, 0);
			cache.remove(e.getKey());
			cachedPoints -= nb.points;
		}
	}

	/* A direct buffer for the upload (reused) */
	private ByteBuffer scratch(int bytes) {
		if (scratch == null || scratch.capacity() < bytes) {
			scratch = ByteBuffer.allocateDirect(Math.max(bytes, 1 << 20)).order(ByteOrder.nativeOrder());
		}
		scratch.clear();
		scratch.limit(bytes);
		return scratch;
	}

	/* The colors of all points (r, g, b bytes) */
	static ByteBuffer colors(LasData d, int mode) {
		ByteBuffer col = ByteBuffer.allocateDirect(d.count * 3);
		colors(d, mode, 0, d.count, col);
		col.rewind();
		return col;
	}

	/* The colors of the points from start to start + n (r, g, b bytes) */
	static void colors(LasData d, int mode, int start, int n, ByteBuffer col) {
		int end = start + n;
		switch (mode) {
		case COLOR_INTENSITY: {
			/* Stretched between the 2 % and 98 % quantiles (a few bright points) */
			int lo = d.intensityLow;
			float range = Math.max(1, d.intensityHigh - lo);
			for (int i = start; i < end; i++) {
				float v = ((d.intensity[i] & 0xFFFF) - lo) / range;
				byte g = (byte) Math.round(255 * Math.max(0, Math.min(1, v)));
				col.put(g).put(g).put(g);
			}
			break;
		}
		case COLOR_CLASS:
			for (int i = start; i < end; i++) {
				int c = d.classification[i] & 0xFF;
				put(col, c < CLASS_COLORS.length ? CLASS_COLORS[c] : 0x9E9E9E);
			}
			break;
		case COLOR_RGB:
			if (d.rgb != null) {
				int shift = d.rgb8 ? 0 : 8;
				for (int i = start * 3; i < end * 3; i++) {
					col.put((byte) ((d.rgb[i] & 0xFFFF) >> shift));
				}
				break;
			}
			/* No colors: the elevation */
			colors(d, COLOR_ELEVATION, start, n, col);
			break;
		case COLOR_RETURN:
			for (int i = start; i < end; i++) {
				int r = Math.max(1, d.returnNumber[i]);
				put(col, RETURN_COLORS[Math.min(r, RETURN_COLORS.length) - 1]);
			}
			break;
		default: {
			float z0 = d.displayBounds[4], range = Math.max(1e-6f, d.displayBounds[5] - d.displayBounds[4]);
			for (int i = start; i < end; i++) {
				put(col, ramp((d.xyz[i * 3 + 2] - z0) / range));
			}
		}
		}
	}

	/* The color of the ramp at t (0-1) */
	static int ramp(float t) {
		float x = Math.max(0, Math.min(1, t)) * (RAMP.length - 1);
		int i = Math.min(RAMP.length - 2, (int) x);
		float f = x - i;
		int a = RAMP[i], b = RAMP[i + 1];
		int r = Math.round(((a >> 16) & 0xFF) * (1 - f) + ((b >> 16) & 0xFF) * f);
		int g = Math.round(((a >> 8) & 0xFF) * (1 - f) + ((b >> 8) & 0xFF) * f);
		int bl = Math.round((a & 0xFF) * (1 - f) + (b & 0xFF) * f);
		return (r << 16) | (g << 8) | bl;
	}

	private static void put(ByteBuffer col, int rgb) {
		col.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb);
	}

	/** Returns a description of the cloud. */
	public String getInfo() {
		LasData d = data;
		if (d == null) {
			return "No point cloud loaded (LAS 1.0 - 1.4)";
		}
		float[] b = d.displayBounds;
		String shown = d.step > 1 ? String.format(" (every %d. point: %,d)", d.step, d.count) : "";
		String lod = d.octree != null ? String.format(", level of detail: %,d nodes, %d levels", d.octree.nodes, d.octree.maxDepth() + 1) : "";
		return String.format("%s: %s %s, format %d, %,d points%s, extent %.4g x %.4g x %.4g%s%s%s%s", d.file.getName(),
				d.header.compressed ? "LAZ" : "LAS", d.header.getVersion(), d.header.pointFormat, d.header.pointCount,
				shown, b[1] - b[0], b[3] - b[2], b[5] - b[4], d.rgb != null ? ", RGB" : "",
				d.convertedBy != null ? ", read with " + d.convertedBy : "", lod, show ? "" : " (hidden)");
	}
}
