package com.eco.bio7.spatial;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import com.jogamp.common.nio.Buffers;
import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;

import ij.IJ;

/**
 * The surface in the clipping box at a higher resolution of a pyramid (level 0
 * if it fits): the displayed stack is a lower level of a pyramid (e.g.
 * OME-Zarr), the region of the clipping box is computed from the finest level
 * whose box fits into the memory (the same iso value, smoothing in voxels of
 * level 0, mesh smoothing) and drawn instead of the displayed surface. So the
 * iso value can be checked on the real data. Computed in the background when
 * the box or the settings change.
 */
final class PyramidDetail {

	/* The voxels of the box of a detail (at its level) */
	private static final long MAX_VOXELS = 32L << 20;
	/* The memory per voxel of the box (the values, the smoothing, the field, Surface Nets) */
	private static final int BYTES_PER_VOXEL = 32;
	/* The voxels around the box (the surface is cut by the clipping planes, not closed at the box) */
	private static final int MARGIN = 2;
	/* The time without a change before a detail is computed (ms) */
	private static final long QUIET = 300;

	private final IsoSurface iso;
	private final Clipping clipping;
	private volatile boolean enabled;

	/* The computed detail: relative positions (0 - 1, y = 0 the first row), its triangles and its key */
	private float[] relative;
	private int[] triangles;
	private List<Object> key;
	private String info = "";
	/* The positions in the scene (for the bounds and the flip) and their normals */
	private FloatBuffer positions, normals;
	private IntBuffer indices;
	private double[] sceneBounds;
	private boolean sceneFlip;

	/* The state of the computation */
	private volatile boolean computing;
	private List<Object> pending;
	private long pendingSince;
	private long lastCheck;

	PyramidDetail(IsoSurface iso, Clipping clipping) {
		this.iso = iso;
		this.clipping = clipping;
	}

	/** Shows the surface in the clipping box at the finest level of the pyramid which fits. */
	void setEnabled(boolean enabled) {
		this.enabled = enabled;
		if (!enabled) {
			synchronized (this) {
				relative = null;
				triangles = null;
				key = null;
				positions = null;
				info = "";
			}
			iso.setCoveredByDetail(false);
		}
		iso.fireUpdate();
	}

	boolean isEnabled() {
		return enabled;
	}

	/** A short text about the shown detail (its level and size, or that it is computed), else empty. */
	synchronized String getInfo() {
		return enabled && computing ? "computing..." : info;
	}

	/*
	 * The state for a detail: the settings of the measurement of level 0 (see
	 * PyramidMeasure.key), the box and the flip; null if the stack is not a lower
	 * level of a pyramid
	 */
	private List<Object> currentKey(PyramidMeasure pm, boolean flip) {
		if (pm == null) {
			return null;
		}
		List<Object> k = new ArrayList<>(pm.key);
		double[] box = clipping.isBoxEnabled() ? clipping.getBox() : new double[] { 0, 1, 0, 1, 0, 1 };
		for (double b : box) {
			k.add(b);
		}
		k.add(flip);
		return k;
	}

	/**
	 * Draws the detail (inside of the clipping, see SpatialStructure) and starts
	 * its computation if the box or the settings have changed.
	 */
	void render(GL2 gl, double[] bounds, boolean flip) {
		if (!enabled || bounds == null) {
			return;
		}
		long now = System.currentTimeMillis();
		if (now - lastCheck > 100 && !computing) {
			lastCheck = now;
			PyramidMeasure pm = null;
			try {
				pm = iso.isDisplayed() ? PyramidMeasure.of(iso, 0, 0) : null;
			} catch (LinkageError e) {
				/* A SWTImageJ without ij.gui.VolumeProvider */
			}
			List<Object> k = currentKey(pm, flip);
			boolean shown;
			synchronized (this) {
				shown = k != null && k.equals(key);
			}
			if (k == null) {
				setShown(null);
			} else if (!shown) {
				if (!k.equals(pending)) {
					pending = k;
					pendingSince = now;
				} else if (now - pendingSince >= QUIET) {
					compute(pm, k, flip);
				}
			}
		}
		draw(gl, bounds, flip);
	}

	/* The shown detail (null: none, the displayed surface is drawn) */
	private void setShown(float[][] mesh) {
		boolean changed = false;
		synchronized (this) {
			if (mesh == null) {
				relative = null;
				triangles = null;
				key = null;
				positions = null;
				changed = !info.isEmpty();
				info = "";
			}
		}
		iso.setCoveredByDetail(mesh != null || relative != null);
		if (changed) {
			iso.fireUpdate();
		}
	}

	private void compute(PyramidMeasure pm, List<Object> k, boolean flip) {
		computing = true;
		iso.fireUpdate();
		double[] box = clipping.isBoxEnabled() ? clipping.getBox() : new double[] { 0, 1, 0, 1, 0, 1 };
		Thread thread = new Thread(() -> {
			try {
				Result r = detail(pm, box, flip);
				synchronized (this) {
					if (enabled) {
						key = k;
						relative = r == null ? null : r.relative;
						triangles = r == null ? null : r.triangles;
						positions = null;
						info = r == null ? "" : r.info;
					}
				}
				iso.setCoveredByDetail(enabled && r != null);
				IJ.showStatus(r == null ? "" : "Detail in the clipping box: " + r.info);
			} catch (Exception | OutOfMemoryError e) {
				synchronized (this) {
					key = k;
					relative = null;
					triangles = null;
					positions = null;
					info = "not computed (" + e.getMessage() + ")";
				}
				iso.setCoveredByDetail(false);
				IJ.showStatus("Detail in the clipping box: " + e.getMessage());
			} finally {
				computing = false;
				iso.fireUpdate();
			}
		}, "Bio7 Pyramid Detail");
		thread.setDaemon(true);
		thread.start();
	}

	private static final class Result {
		float[] relative;
		int[] triangles;
		String info;
	}

	/*
	 * The mesh of the box (relative positions of the display: y up unless
	 * flipped) at the finest level which fits and is finer than the displayed
	 * level; null if there is none
	 */
	private Result detail(PyramidMeasure pm, double[] box, boolean flip) throws java.io.IOException {
		long t0 = System.nanoTime();
		/* The box in relative positions of the data (y = 0 the first row) */
		double ry0 = flip ? box[2] : 1 - box[3], ry1 = flip ? box[3] : 1 - box[2];
		double[] r = { box[0], box[1], ry0, ry1, box[4], box[5] };
		double[] shown = pm.vp.getImageDownsample();
		Runtime rt = Runtime.getRuntime();
		long free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
		long maxVoxels = Math.min(MAX_VOXELS, free / 3 / BYTES_PER_VOXEL);
		for (int level = 0; level < pm.vp.getLevelCount(); level++) {
			double[] f = pm.vp.getDownsample(level);
			if (f[0] >= shown[0] && f[1] >= shown[1] && f[2] >= shown[2]) {
				/* Not finer than the displayed stack */
				return null;
			}
			int lw = pm.vp.getWidth(level), lh = pm.vp.getHeight(level), ld = pm.vp.getDepth(level);
			int x0 = Math.max(0, (int) Math.floor(r[0] * lw) - MARGIN), x1 = Math.min(lw, (int) Math.ceil(r[1] * lw) + MARGIN);
			int y0 = Math.max(0, (int) Math.floor(r[2] * lh) - MARGIN), y1 = Math.min(lh, (int) Math.ceil(r[3] * lh) + MARGIN);
			int z0 = Math.max(0, (int) Math.floor(r[4] * ld) - MARGIN), z1 = Math.min(ld, (int) Math.ceil(r[5] * ld) + MARGIN);
			long voxels = (long) (x1 - x0) * (y1 - y0) * (z1 - z0);
			if (voxels > maxVoxels || x1 <= x0 || y1 <= y0 || z1 <= z0) {
				continue;
			}
			/* The smoothing in voxels of the level (the smoothing is in voxels of level 0) */
			float sigmaL = (float) (pm.sigma / f[0]);
			PyramidMeasure.Box b = pm.field(level, null, sigmaL, x0, y0, z0, x1 - x0, y1 - y0, z1 - z0, 1f);
			float outside = Math.min(b.fmin, pm.iso) - 1;
			IsoSurface.Mesh mesh = IsoSurface.surfaceNets(b.g, b.w, b.h, b.d, pm.iso, outside, x0, y0, z0, null);
			IsoSurface.taubinSmoothing(mesh, pm.iterations);
			/* Relative positions of the display (the centers of the voxels of the level) */
			float[] v = mesh.vertices;
			float[] rel = new float[v.length];
			for (int i = 0; i < v.length; i += 3) {
				rel[i] = (float) ((v[i] + 0.5) / lw);
				double ry = (v[i + 1] + 0.5) / lh;
				rel[i + 1] = (float) (flip ? ry : 1 - ry);
				rel[i + 2] = (float) ((v[i + 2] + 0.5) / ld);
			}
			Result res = new Result();
			res.relative = rel;
			res.triangles = mesh.triangles;
			res.info = String.format(java.util.Locale.ROOT, "level %d (%d x %d x %d voxels, %d triangles, %.1f s)", level, x1 - x0, y1 - y0,
					z1 - z0, mesh.triangles.length / 3, (System.nanoTime() - t0) / 1e9);
			return res;
		}
		return null;
	}

	/* Draws the detail with the material of the surface */
	private void draw(GL2 gl, double[] bounds, boolean flip) {
		FloatBuffer pos, nor;
		IntBuffer idx;
		synchronized (this) {
			if (relative == null || triangles == null || triangles.length == 0) {
				return;
			}
			if (positions == null || !java.util.Arrays.equals(bounds, sceneBounds) || flip != sceneFlip) {
				bake(bounds, flip);
			}
			pos = positions;
			nor = normals;
			idx = indices;
		}
		float[] material = iso.detailMaterial();
		if (material == null) {
			return;
		}
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_LIGHTING_BIT | GL2.GL_CURRENT_BIT | GL2.GL_COLOR_BUFFER_BIT | GL2.GL_DEPTH_BUFFER_BIT
				| GL2.GL_POLYGON_BIT);
		gl.glDisable(GL.GL_TEXTURE_2D);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		gl.glDisable(GL2.GL_COLOR_MATERIAL);
		gl.glEnable(GL2.GL_LIGHTING);
		gl.glEnable(GL2.GL_NORMALIZE);
		gl.glShadeModel(GL2.GL_SMOOTH);
		gl.glLightModeli(GL2.GL_LIGHT_MODEL_TWO_SIDE, GL.GL_TRUE);
		gl.glLightModelfv(GL2.GL_LIGHT_MODEL_AMBIENT, new float[] { 0.25f, 0.25f, 0.25f, 1 }, 0);
		/* A directional light from the viewer (like the head light of the surface) */
		for (int i = 0; i < 4; i++) {
			gl.glDisable(GL2.GL_LIGHT0 + i);
		}
		int light = GL2.GL_LIGHT0 + 7;
		gl.glMatrixMode(GL2.GL_MODELVIEW);
		gl.glPushMatrix();
		gl.glLoadIdentity();
		gl.glLightfv(light, GL2.GL_POSITION, new float[] { 0.3f, 0.4f, 1, 0 }, 0);
		gl.glPopMatrix();
		gl.glLightfv(light, GL2.GL_AMBIENT, new float[] { 0, 0, 0, 1 }, 0);
		gl.glLightfv(light, GL2.GL_DIFFUSE, new float[] { 0.85f, 0.85f, 0.85f, 1 }, 0);
		gl.glLightfv(light, GL2.GL_SPECULAR, new float[] { 0.6f, 0.6f, 0.6f, 1 }, 0);
		gl.glEnable(light);
		gl.glMaterialfv(GL.GL_FRONT_AND_BACK, GL2.GL_AMBIENT, material, 0);
		gl.glMaterialfv(GL.GL_FRONT_AND_BACK, GL2.GL_DIFFUSE, material, 0);
		gl.glMaterialfv(GL.GL_FRONT_AND_BACK, GL2.GL_SPECULAR, new float[] { 0.35f, 0.35f, 0.35f, 1 }, 0);
		gl.glMaterialf(GL.GL_FRONT_AND_BACK, GL2.GL_SHININESS, 48);
		if (material[3] < 1) {
			gl.glEnable(GL.GL_BLEND);
			gl.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA);
			gl.glDepthMask(false);
		}
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
		gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, 0);
		gl.glEnableClientState(GL2.GL_VERTEX_ARRAY);
		gl.glEnableClientState(GL2.GL_NORMAL_ARRAY);
		pos.rewind();
		nor.rewind();
		idx.rewind();
		gl.glVertexPointer(3, GL.GL_FLOAT, 0, pos);
		gl.glNormalPointer(GL.GL_FLOAT, 0, nor);
		gl.glDrawElements(GL.GL_TRIANGLES, idx.remaining(), GL.GL_UNSIGNED_INT, idx);
		gl.glDisableClientState(GL2.GL_VERTEX_ARRAY);
		gl.glDisableClientState(GL2.GL_NORMAL_ARRAY);
		gl.glPopAttrib();
	}

	/* The positions in the scene (like the points of the measurements) and the normals */
	private void bake(double[] b, boolean flip) {
		float[] rel = relative;
		float[] p = new float[rel.length];
		for (int i = 0; i < rel.length; i += 3) {
			p[i] = (float) (b[0] + rel[i] * (b[1] - b[0]));
			/* rel[i + 1] is a relative position of the display (y up unless flipped) */
			p[i + 1] = (float) (b[2] + rel[i + 1] * (b[3] - b[2]));
			p[i + 2] = (float) (b[4] + rel[i + 2] * (b[5] - b[4]));
		}
		float[] n = IsoSurface.computeNormals(p, triangles);
		positions = Buffers.newDirectFloatBuffer(p);
		normals = Buffers.newDirectFloatBuffer(n);
		indices = Buffers.newDirectIntBuffer(triangles);
		sceneBounds = b.clone();
		sceneFlip = flip;
	}
}
