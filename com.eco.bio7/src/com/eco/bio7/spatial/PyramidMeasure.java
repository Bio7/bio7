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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.VolumeProvider;
import ij.process.ColorProcessor;
import ij.process.DoubleProcessor;
import ij.process.ImageProcessor;

/*
 * The measurements of the iso surface at the full resolution of a pyramid image:
 * the image of the 3D view is a lower level (e.g. an OME-Zarr image opened with
 * the pyramid view), the provider of the image (ij.gui.VolumeProvider) reads
 * level 0 in blocks. Nothing of level 0 is held in the memory except the blocks
 * in work and the meshes of the measured objects.
 *
 * The objects are those of the iso surface of level 0 (the same field as
 * IsoSurface: the values or the field of a selection, the Gaussian smoothing,
 * the cut of the clipping, Surface Nets and the Taubin smoothing, measured with
 * Measurement3d.measureParts). The voxels inside of the surface are labeled
 * blockwise (26-connected: the parts of a Surface Nets mesh) and joined across
 * the faces of the blocks (union find). An object inside of a block is measured
 * with the mesh of the block (with a margin), an object which reaches the faces
 * of its block or the border of the stack is measured afterwards in its own box
 * (an object too large for the memory at the finest level whose box fits). The
 * filters and the meshes are local, so the results are those of the whole level
 * 0 in the memory.
 */
final class PyramidMeasure {

	/* The size of the blocks of level 0 (voxels per axis, without the halo of the filters) */
	static int blockSize = 128;
	/*
	 * The margin of a box around an object: the cells of its surface (1) and the
	 * values one voxel inside of its surface (trilinear, see measureParts)
	 */
	private static final int MARGIN = 4;

	final VolumeProvider vp;
	final ImagePlus imp;
	final int channel, frame; // 0-based
	final int W, H, D; // level 0
	final double[] ds; // level-0 voxels per voxel of the image
	final IsoSurface.Settings settings;
	final float iso;
	final float sigma; // voxels of level 0
	final int iterations;
	final ValueSelection selection;
	final boolean all;
	final double offset;
	final IsoSurface.Cut cut; // in voxels of level 0
	final boolean hasCut;
	final IsoSurface iso3d;
	final int minVoxels, maxVoxels;
	/* The state of the settings: a measurement is used again while it is the same */
	final List<Object> key;

	/* The values of the field of the whole level 0 (see measureAll): the slope of the cut and the padding of the mesh */
	private boolean globals;
	private float slope = 1;
	private float outside;

	private PyramidMeasure(IsoSurface iso3d, IsoSurface.Settings s, VolumeProvider vp, int minVoxels, int maxVoxels) {
		this.iso3d = iso3d;
		this.settings = s;
		this.vp = vp;
		this.imp = s.image;
		channel = imp.getChannel() - 1;
		frame = imp.getFrame() - 1;
		W = vp.getWidth(0);
		H = vp.getHeight(0);
		D = vp.getDepth(0);
		ds = vp.getImageDownsample();
		iso = s.fieldIso;
		sigma = s.smoothing;
		iterations = s.iterations;
		selection = s.selection;
		all = selection.isAll();
		offset = s.valueOffset;
		double[] step = step(0);
		cut = iso3d.cutFor(step[0], step[1], step[2]);
		hasCut = cut != null && !cut.isEmpty();
		this.minVoxels = minVoxels;
		this.maxVoxels = maxVoxels;
		key = new ArrayList<>(List.of(imp, channel, frame, iso, sigma, iterations, selection.toString(), offset, minVoxels,
				maxVoxels, blockSize));
		if (cut != null) {
			key.addAll(cut.key);
		}
	}

	/*
	 * The measurement at level 0 of the image of the iso surface if the image is a
	 * lower level of a pyramid (with a VolumeProvider), else null (the image is the
	 * full resolution)
	 */
	static PyramidMeasure of(IsoSurface iso, int minVoxels, int maxVoxels) {
		IsoSurface.Settings s = iso.settings();
		if (s == null) {
			return null;
		}
		VolumeProvider vp = VolumeProvider.of(s.image);
		if (vp == null) {
			return null;
		}
		double[] f = vp.getImageDownsample();
		if (f[0] <= 1 && f[1] <= 1 && f[2] <= 1) {
			return null;
		}
		return new PyramidMeasure(iso, s, vp, minVoxels, maxVoxels);
	}

	/* The size of a voxel of a level in pixels of the image (z: with the voxel depth of the image, see MeasureData) */
	double[] step(int level) {
		double[] f = vp.getDownsample(level);
		return new double[] { f[0] / ds[0], f[1] / ds[1], settings.voxelDepth * f[2] / ds[2] };
	}

	/* The description for the settings of the table */
	String note(int coarser) {
		return "Full resolution of the pyramid: level 0 (" + W + " x " + H + " x " + D + " voxels, smoothing in voxels of level 0"
				+ (coarser > 0 ? ", " + coarser + " objects too large for the memory measured at a coarser level" : "")
				+ (compacted ? ", table only: the meshes of the objects are not kept" : "") + ")";
	}

	/* ------------------------------ Table only ------------------------------ */

	/*
	 * Table only: the meshes of the measured objects are not kept (only their
	 * rows, boxes, seeds and a few vertices for the colors of the display), for
	 * very many objects. Also if the meshes would need more than a sixth of the
	 * free memory (see measureAll). The surface distances mesh the objects again
	 * (see remesh).
	 */
	volatile boolean tableOnly;
	/* The meshes of the last measureAll were not kept */
	volatile boolean compacted;
	/* The vertices kept of an object without its mesh (for the colors of the display) */
	static final int SAMPLES = 128;

	/* The bytes of the mesh of an object */
	static long meshBytes(ObjectResult o) {
		return (long) o.vertices.length * 4 + (long) o.triangles.length * 4;
	}

	/*
	 * Drops the mesh of an object: its bounds (calibrated, the voxel centers like
	 * Measurement3d.measureDistances) and up to SAMPLES of its vertices are kept
	 */
	void compact(ObjectResult o) {
		if (o.compact) {
			return;
		}
		o.bounds = bounds(o.vertices);
		int nv = o.vertices.length / 3;
		int stride = Math.max(1, (nv + SAMPLES - 1) / SAMPLES);
		float[] sample = new float[((nv + stride - 1) / stride) * 3];
		for (int i = 0, k = 0; i < nv; i += stride, k += 3) {
			System.arraycopy(o.vertices, i * 3, sample, k, 3);
		}
		o.vertices = sample;
		o.triangles = new int[0];
		o.compact = true;
	}

	/* The calibrated bounds of vertices of level 0 (min x, y, z, max x, y, z) */
	double[] bounds(float[] v) {
		IsoSurface.MeasureData m = data(0);
		double sx = m.stepX * m.pixelSize, sy = m.stepY * m.pixelSize, sz = m.stepZ * m.pixelSize;
		double[] b = { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
		for (int i = 0; i < v.length; i += 3) {
			double x = (v[i] + 0.5) * sx, y = (v[i + 1] + 0.5) * sy, z = (v[i + 2] + 0.5) * sz;
			b[0] = Math.min(b[0], x);
			b[1] = Math.min(b[1], y);
			b[2] = Math.min(b[2], z);
			b[3] = Math.max(b[3], x);
			b[4] = Math.max(b[4], y);
			b[5] = Math.max(b[5], z);
		}
		return b;
	}

	/*
	 * The mesh of a compacted object again (the same mesh: its box, its seed and
	 * its level with the globals of the measurement), null if not available
	 */
	ObjectResult remesh(ObjectResult o) throws IOException {
		if (!o.compact) {
			return o;
		}
		if (o.box == null) {
			return null;
		}
		int sx = (int) (o.seed % W), sy = (int) ((o.seed / W) % H), sz = (int) (o.seed / ((long) W * H));
		if (o.blocks != null) {
			ObjectResult r = measureObjectBlocks(o.blocks, sx, sy, sz);
			return r == NOT_FITTING ? null : r;
		}
		ObjectResult r = o.level == 0 ? measureObject0(o.box, sx, sy, sz) : measureCoarse(o.box, o.level, sx, sy, sz);
		return r;
	}

	/*
	 * The meshes of compacted objects again (see remesh), in parallel: the small
	 * objects of level 0 together, a field read once for the objects whose boxes
	 * start in the same cell of a grid (the values of a field don't depend on its
	 * box, see field), the others one by one
	 */
	ObjectResult[] remeshAll(ObjectResult[] objects) throws IOException {
		ObjectResult[] result = new ObjectResult[objects.length];
		int T = blockSize, small = Math.max(1, T / 4);
		Map<Long, List<Integer>> cells = new HashMap<>();
		List<Integer> single = new ArrayList<>();
		int ncx = (W + T - 1) / T, ncy = (H + T - 1) / T;
		for (int i = 0; i < objects.length; i++) {
			ObjectResult o = objects[i];
			if (!o.compact) {
				result[i] = o;
			} else if (o.box != null && o.level == 0 && o.box[3] - o.box[0] < small && o.box[4] - o.box[1] < small && o.box[5] - o.box[2] < small) {
				cells.computeIfAbsent((long) index(o.box[0] / T, o.box[1] / T, o.box[2] / T, ncx, ncy), k -> new ArrayList<>()).add(i);
			} else {
				single.add(i);
			}
		}
		float s;
		synchronized (this) {
			s = slope;
		}
		IOException[] error = new IOException[1];
		List<List<Integer>> groups = new ArrayList<>(cells.values());
		groups.parallelStream().forEach(g -> {
			if (error[0] != null) {
				return;
			}
			int[] u = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
			for (int i : g) {
				int[] b = objects[i].box;
				for (int k = 0; k < 3; k++) {
					u[k] = Math.min(u[k], b[k]);
					u[k + 3] = Math.max(u[k + 3], b[k + 3]);
				}
			}
			int x0 = Math.max(0, u[0] - MARGIN), y0 = Math.max(0, u[1] - MARGIN), z0 = Math.max(0, u[2] - MARGIN);
			int x1 = Math.min(W, u[3] + 1 + MARGIN), y1 = Math.min(H, u[4] + 1 + MARGIN), z1 = Math.min(D, u[5] + 1 + MARGIN);
			try {
				Box field = field(0, cut, sigma, x0, y0, z0, x1 - x0, y1 - y0, z1 - z0, s);
				for (int i : g) {
					ObjectResult o = objects[i];
					result[i] = measureObject0(o.box, (int) (o.seed % W), (int) ((o.seed / W) % H), (int) (o.seed / ((long) W * H)), field);
				}
			} catch (IOException e) {
				error[0] = e;
			}
		});
		single.parallelStream().forEach(i -> {
			if (error[0] != null) {
				return;
			}
			try {
				result[i] = remesh(objects[i]);
			} catch (IOException e) {
				error[0] = e;
			}
		});
		if (error[0] != null) {
			throw error[0];
		}
		return result;
	}

	/* A box of a field (inside of it) */
	private static Box crop(Box b, int x, int y, int z, int w, int h, int d) {
		Box c = new Box();
		c.x = x;
		c.y = y;
		c.z = z;
		c.w = w;
		c.h = h;
		c.d = d;
		c.g = new float[w * h * d];
		c.raw = b.raw != null ? new float[w * h * d] : null;
		for (int zz = 0; zz < d; zz++) {
			for (int yy = 0; yy < h; yy++) {
				int src = ((z + zz - b.z) * b.h + (y + yy - b.y)) * b.w + (x - b.x), dst = (zz * h + yy) * w;
				System.arraycopy(b.g, src, c.g, dst, w);
				if (c.raw != null) {
					System.arraycopy(b.raw, src, c.raw, dst, w);
				}
			}
		}
		return c;
	}

	/* Adds a measured object (table only: without its mesh; switched on if the meshes need too much memory) */
	private void keep(List<ObjectResult> results, ObjectResult o, java.util.concurrent.atomic.AtomicLong bytes, long budget) {
		synchronized (results) {
			if (!compacted && (tableOnly || bytes.addAndGet(meshBytes(o)) > budget)) {
				compacted = true;
				for (ObjectResult r : results) {
					compact(r);
				}
			}
			if (compacted) {
				compact(o);
			}
			results.add(o);
		}
	}

	/* ------------------------------ The field ------------------------------ */

	/* The values (value - offset, NaN 0, RGB the luminance, like IsoSurface.readChannel) of a box of a level */
	float[] readRaw(int level, int x, int y, int z, int w, int h, int d) throws IOException {
		ImageStack stack = vp.readBlock(level, channel, frame, x, y, z, w, h, d);
		float[] out = new float[w * h * d];
		int n = w * h;
		for (int k = 0; k < d; k++) {
			ImageProcessor ip = stack.getProcessor(k + 1);
			int o = k * n;
			if (ip instanceof ColorProcessor) {
				int[] px = (int[]) ip.getPixels();
				for (int i = 0; i < n; i++) {
					out[o + i] = IsoSurface.luminance(px[i]);
				}
			} else if (ip instanceof DoubleProcessor) {
				double[] px = (double[]) ip.getPixels();
				for (int i = 0; i < n; i++) {
					float v = (float) (px[i] - offset);
					out[o + i] = Float.isNaN(v) ? 0 : v;
				}
			} else {
				for (int i = 0; i < n; i++) {
					float v = ip.getf(i);
					out[o + i] = Float.isNaN(v) ? 0 : v;
				}
			}
		}
		return out;
	}

	/* The field of a box: g (the values or the selection, smoothed and cut) and the values of the box */
	static final class Box {
		int x, y, z, w, h, d;
		float[] g;
		float[] raw;
		/* The minimum and the maximum of the smoothed field, of the cut planes and of the mask (see globals) */
		float fmin = Float.MAX_VALUE, fmax = -Float.MAX_VALUE, mmin = Float.MAX_VALUE;
		float[] pmin;

		boolean inside(int i, float iso) {
			return g[i] >= iso;
		}
	}

	/*
	 * The field of a box (x, y, z, w, h, d) of a level like IsoSurface.computeMesh
	 * and cutField for the whole level: read with the halo of the filters (the
	 * Gaussian smoothing, the mask of the cut), so the values of the box are those
	 * of the whole level. slope: the slope of the cut (see measureAll).
	 */
	Box field(int level, IsoSurface.Cut c, float sigmaL, int x, int y, int z, int w, int h, int d, float slope)
			throws IOException {
		int lw = vp.getWidth(level), lh = vp.getHeight(level), ld = vp.getDepth(level);
		boolean cutting = c != null && !c.isEmpty();
		int rg = sigmaL > 0 ? Math.max(1, (int) Math.ceil(2.5 * sigmaL)) : 0;
		int rm = cutting && c.mask != null ? 2 : 0;
		int halo = Math.max(rg, rm);
		int rx0 = Math.max(0, x - halo), ry0 = Math.max(0, y - halo), rz0 = Math.max(0, z - halo);
		int rx1 = Math.min(lw, x + w + halo), ry1 = Math.min(lh, y + h + halo), rz1 = Math.min(ld, z + d + halo);
		int rw = rx1 - rx0, rh = ry1 - ry0, rd = rz1 - rz0;
		float[] raw = readRaw(level, rx0, ry0, rz0, rw, rh, rd);
		float[] values = all ? raw : selection.field(raw, offset);
		float[] f = sigmaL > 0 ? IsoSurface.gaussian(values, rw, rh, rd, sigmaL) : values;
		float[] mask = null;
		if (cutting && c.mask != null) {
			/* As IsoSurface.cutField: +1 kept, -1 removed (relative positions of the level), smoothed */
			mask = new float[rw * rh * rd];
			int i = 0;
			for (int zz = 0; zz < rd; zz++) {
				for (int yy = 0; yy < rh; yy++) {
					for (int xx = 0; xx < rw; xx++) {
						mask[i++] = c.mask.isRemoved((rx0 + xx + 0.5) / lw, (ry0 + yy + 0.5) / lh, (rz0 + zz + 0.5) / ld) ? -1 : 1;
					}
				}
			}
			mask = IsoSurface.gaussian(mask, rw, rh, rd, 0.7f);
		}
		Box b = new Box();
		b.x = x;
		b.y = y;
		b.z = z;
		b.w = w;
		b.h = h;
		b.d = d;
		b.g = new float[w * h * d];
		b.raw = new float[w * h * d];
		int np = cutting ? c.planes.size() : 0;
		b.pmin = new float[np];
		Arrays.fill(b.pmin, Float.MAX_VALUE);
		int i = 0;
		for (int zz = 0; zz < d; zz++) {
			for (int yy = 0; yy < h; yy++) {
				int src = ((z + zz - rz0) * rh + (y + yy - ry0)) * rw + (x - rx0);
				for (int xx = 0; xx < w; xx++, i++, src++) {
					float fv = f[src];
					b.raw[i] = raw[src];
					if (fv < b.fmin) {
						b.fmin = fv;
					}
					if (fv > b.fmax) {
						b.fmax = fv;
					}
					if (!cutting) {
						b.g[i] = fv;
						continue;
					}
					/* As IsoSurface.cutField (the coordinates of the level) */
					int gx = x + xx, gy = y + yy, gz = z + zz;
					float v = fv - iso;
					for (int k = 0; k < np; k++) {
						float[] p = c.planes.get(k);
						float pv = p[0] * gx + p[1] * gy + p[2] * gz + p[3];
						if (pv < b.pmin[k]) {
							b.pmin[k] = pv;
						}
						v = Math.min(v, pv * slope);
					}
					if (mask != null && mask[src] < 0.9999f) {
						if (mask[src] < b.mmin) {
							b.mmin = mask[src];
						}
						v = Math.min(v, mask[src] * slope);
					}
					b.g[i] = v + iso;
				}
			}
		}
		return b;
	}

	/* ------------------------------ Labels ------------------------------ */

	private static final int[][] PREVIOUS = previousNeighbors();

	/* The 13 neighbors (26-connected) scanned before a voxel (z, y, x order) */
	private static int[][] previousNeighbors() {
		List<int[]> list = new ArrayList<>();
		for (int dz = -1; dz <= 0; dz++) {
			for (int dy = -1; dy <= 1; dy++) {
				for (int dx = -1; dx <= 1; dx++) {
					if (dz < 0 || dy < 0 || (dy == 0 && dx < 0)) {
						list.add(new int[] { dx, dy, dz });
					}
				}
			}
		}
		return list.toArray(new int[0][]);
	}

	/*
	 * The 26-connected parts of the voxels inside (g >= iso) of a sub-box (sx, sy,
	 * sz, sw, sh, sd in voxels of the box b): labels (index of the sub-box, 0
	 * outside, 1 - n in the order of their first voxel), returns n
	 */
	static int label(Box b, float iso, int sx, int sy, int sz, int sw, int sh, int sd, int[] labels) {
		int[] parent = new int[1024];
		int next = 1;
		for (int z = 0; z < sd; z++) {
			for (int y = 0; y < sh; y++) {
				for (int x = 0; x < sw; x++) {
					int i = (z * sh + y) * sw + x;
					if (!b.inside(((sz + z) * b.h + sy + y) * b.w + sx + x, iso)) {
						labels[i] = 0;
						continue;
					}
					int l = 0;
					for (int[] n : PREVIOUS) {
						int nx = x + n[0], ny = y + n[1], nz = z + n[2];
						if (nx < 0 || ny < 0 || nz < 0 || nx >= sw || ny >= sh) {
							continue;
						}
						int o = labels[(nz * sh + ny) * sw + nx];
						if (o == 0) {
							continue;
						}
						if (l == 0) {
							l = o;
						} else if (o != l) {
							int ra = root(parent, l), rb = root(parent, o);
							if (ra != rb) {
								parent[Math.max(ra, rb)] = Math.min(ra, rb);
							}
						}
					}
					if (l == 0) {
						if (next >= parent.length) {
							parent = Arrays.copyOf(parent, parent.length * 2);
						}
						parent[next] = next;
						l = next++;
					}
					labels[i] = l;
				}
			}
		}
		/* Compact labels in the order of the first voxel (the smallest provisional label of a part comes first) */
		int[] compact = new int[next];
		int n = 0;
		for (int l = 1; l < next; l++) {
			int r = root(parent, l);
			if (r == l) {
				compact[l] = ++n;
			}
		}
		for (int i = 0; i < sw * sh * sd; i++) {
			if (labels[i] != 0) {
				labels[i] = compact[root(parent, labels[i])];
			}
		}
		return n;
	}

	private static int root(int[] parent, int i) {
		while (parent[i] != i) {
			parent[i] = parent[parent[i]];
			i = parent[i];
		}
		return i;
	}

	/* ------------------------------ Meshes ------------------------------ */

	/* A measured object: the row (ISO_COLUMNS), its mesh (voxels of level 0) and the level it was measured at */
	static final class ObjectResult {
		double[] row;
		float[] vertices;
		int[] triangles;
		int level;
		/* For the mesh again (table only): the box (voxels of level 0), the first voxel (global index), the voxels */
		int[] box;
		long seed = -1;
		long voxels;
		/* Measured along its blocks (see measureObjectBlocks): the blocks of level 0 it occupies, else null */
		int[] blocks;
		/* Table only: the mesh is dropped (vertices: a sample), its calibrated bounds */
		boolean compact;
		double[] bounds;
	}

	/*
	 * The mesh of a box of a level (Surface Nets with the padding of the whole
	 * level, the Taubin smoothing) and the measured parts (see
	 * Measurement3d.measureParts)
	 */
	private static final class Measured {
		IsoSurface.Mesh mesh;
		int[] cells; // the cell of each vertex
		Measurement3d.Parts parts;
		int[] first; // the first vertex of each part
	}

	private Measured measureBox(int level, Box b, float out) {
		IsoSurface.IntList cells = new IsoSurface.IntList();
		IsoSurface.Mesh mesh = IsoSurface.surfaceNets(b.g, b.w, b.h, b.d, iso, out, b.x, b.y, b.z, cells);
		IsoSurface.taubinSmoothing(mesh, iterations);
		IsoSurface.MeasureData md = data(level);
		md.vertices = mesh.vertices;
		md.triangles = mesh.triangles;
		md.values = b.raw;
		md.nx = b.w;
		md.ny = b.h;
		md.nz = b.d;
		md.ox = b.x;
		md.oy = b.y;
		md.oz = b.z;
		Measured m = new Measured();
		m.mesh = mesh;
		m.cells = cells.toArray();
		m.parts = Measurement3d.measureParts(md, level == 0 ? minVoxels : 0, level == 0 ? maxVoxels : 0);
		m.first = new int[m.parts.count];
		Arrays.fill(m.first, -1);
		int[] comp = m.parts.component;
		for (int v = comp.length - 1; v >= 0; v--) {
			m.first[comp[v]] = v;
		}
		return m;
	}

	/* The measure data of a level (without a mesh): the size of its voxels, the calibration and the settings */
	IsoSurface.MeasureData data(int level) {
		double[] step = step(level);
		IsoSurface.MeasureData md = new IsoSurface.MeasureData();
		md.stepX = step[0];
		md.stepY = step[1];
		md.stepZ = step[2];
		md.resolution = 1;
		md.pixelSize = settings.pixelSize;
		md.unit = settings.unit;
		md.isoValue = settings.isoValue;
		md.selection = selection;
		md.valueOffset = all ? offset : 0;
		md.valuesOffset = offset;
		md.image = imp;
		md.nx = vp.getWidth(level);
		md.ny = vp.getHeight(level);
		md.nz = vp.getDepth(level);
		return md;
	}

	/*
	 * The voxel (index of the box) inside of the surface in the cell of the first
	 * vertex of a part, for which test is true (e.g. a label), else -1
	 */
	private static int voxelOfPart(Measured m, Box b, int part, float iso, java.util.function.IntPredicate test) {
		int cw = b.w + 1, ch = b.h + 1;
		int v = part < m.first.length ? m.first[part] : -1;
		if (v >= 0) {
			int cell = m.cells[v];
			int cx = cell % cw - 1, cy = (cell / cw) % ch - 1, cz = cell / (cw * ch) - 1;
			for (int k = 0; k < 8; k++) {
				int x = cx + (k & 1), y = cy + ((k >> 1) & 1), z = cz + ((k >> 2) & 1);
				if (x < 0 || y < 0 || z < 0 || x >= b.w || y >= b.h || z >= b.d) {
					continue;
				}
				int i = (z * b.h + y) * b.w + x;
				if (b.g[i] >= iso && test.test(i)) {
					return i;
				}
			}
			/* The first vertex decides (the inside voxels of its cell belong to the part) */
		}
		return -1;
	}

	/* The mesh of a part (its vertices and triangles) */
	private static ObjectResult extract(Measured m, double[] row, int level) {
		int part = (int) row[Measurement3d.ISO_COLUMNS.length];
		int[] comp = m.parts.component;
		float[] v = m.mesh.vertices;
		int[] t = m.mesh.triangles;
		int[] map = new int[comp.length];
		int n = 0;
		for (int i = 0; i < comp.length; i++) {
			map[i] = comp[i] == part ? n++ : -1;
		}
		float[] ov = new float[n * 3];
		for (int i = 0; i < comp.length; i++) {
			if (map[i] >= 0) {
				System.arraycopy(v, i * 3, ov, map[i] * 3, 3);
			}
		}
		int nt = 0;
		for (int i = 0; i < t.length; i += 3) {
			if (comp[t[i]] == part) {
				nt++;
			}
		}
		int[] ot = new int[nt * 3];
		int k = 0;
		for (int i = 0; i < t.length; i += 3) {
			if (comp[t[i]] == part) {
				ot[k++] = map[t[i]];
				ot[k++] = map[t[i + 1]];
				ot[k++] = map[t[i + 2]];
			}
		}
		ObjectResult r = new ObjectResult();
		r.row = Arrays.copyOf(row, Measurement3d.ISO_COLUMNS.length);
		r.vertices = ov;
		r.triangles = ot;
		r.level = level;
		return r;
	}

	/* ------------------------------ All objects ------------------------------ */

	/* The objects which reach the faces of their block: joined across the blocks (union find) */
	private static final class Parts3d {
		int[] parent = new int[1024];
		long[] count = new long[1024];
		int[] box = new int[6 * 1024];
		long[] seed = new long[1024];
		/* The block of each part */
		int[] block = new int[1024];
		int size;

		int add(long voxels, int[] b, long s) {
			if (size == parent.length) {
				int n = size * 2;
				parent = Arrays.copyOf(parent, n);
				block = Arrays.copyOf(block, n);
				count = Arrays.copyOf(count, n);
				box = Arrays.copyOf(box, 6 * n);
				seed = Arrays.copyOf(seed, n);
			}
			parent[size] = size;
			count[size] = voxels;
			System.arraycopy(b, 0, box, 6 * size, 6);
			seed[size] = s;
			return size++;
		}

		void union(int a, int b) {
			int ra = root(parent, a), rb = root(parent, b);
			if (ra == rb) {
				return;
			}
			int r = Math.min(ra, rb), o = Math.max(ra, rb);
			parent[o] = r;
			count[r] += count[o];
			for (int k = 0; k < 3; k++) {
				box[6 * r + k] = Math.min(box[6 * r + k], box[6 * o + k]);
				box[6 * r + 3 + k] = Math.max(box[6 * r + 3 + k], box[6 * o + 3 + k]);
			}
			seed[r] = Math.min(seed[r], seed[o]);
		}
	}

	/* The result of a block: the measured objects inside of it and the parts at its faces */
	private static final class BlockResult {
		int bx, by, bz, x0, y0, z0, x1, y1, z1;
		List<ObjectResult> objects = new ArrayList<>();
		/* The parts at the faces: voxels, box (global), seed (global index) */
		List<long[]> faceParts = new ArrayList<>();
		/* The voxels of the high faces (x, y, z: sorted positions on the face and the part) and of the low faces */
		int[][] highPos = new int[3][], highPart = new int[3][];
		int[] lowVoxels; // x, y, z, part
		int base; // the first global part
		/* Globals of the field */
		float fmin = Float.MAX_VALUE, fmax = -Float.MAX_VALUE, mmin = Float.MAX_VALUE;
		float[] pmin;
	}

	/*
	 * Measures all objects of level 0: the rows (ISO_COLUMNS) and the meshes of the
	 * objects in the voxels of level 0. The progress in the status bar of ImageJ.
	 */
	/*
	 * The progress of a measurement (Eclipse Job, see Measurement3d): set by the
	 * caller with 1000 units (beginTask), null without a Job. Canceled: the loops
	 * throw an OperationCanceledException.
	 */
	volatile org.eclipse.core.runtime.IProgressMonitor monitor;
	private final Object progressLock = new Object();
	private int progressReported;
	private long progressShown;

	/* Starts the progress of a measurement (the units reported so far) */
	void resetProgress() {
		synchronized (progressLock) {
			progressReported = 0;
			progressShown = 0;
		}
	}

	/*
	 * The progress of a step (done of total) in the status bar of ImageJ and in the
	 * monitor (the units from - to of the 1000 units); throws an
	 * OperationCanceledException if the Job is canceled
	 */
	private void progress(String text, int done, int total, int from, int to) {
		org.eclipse.core.runtime.IProgressMonitor m = monitor;
		synchronized (progressLock) {
			long now = System.currentTimeMillis();
			boolean show = done >= total || now - progressShown >= 100;
			if (show) {
				progressShown = now;
				IJ.showStatus(text);
				IJ.showProgress(done, total);
			}
			if (m == null) {
				return;
			}
			if (m.isCanceled()) {
				throw new org.eclipse.core.runtime.OperationCanceledException();
			}
			if (show) {
				m.subTask(text);
			}
			int units = from + (int) ((long) (to - from) * done / Math.max(1, total));
			if (units > progressReported) {
				m.worked(units - progressReported);
				progressReported = units;
			}
		}
	}

	List<ObjectResult> measureAll() throws IOException {
		int B = blockSize;
		/* The meshes: within a sixth of the free memory, else table only (see keep) */
		Runtime rt = Runtime.getRuntime();
		long meshBudget = Math.max(32L << 20, (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / 6);
		java.util.concurrent.atomic.AtomicLong meshBytes = new java.util.concurrent.atomic.AtomicLong();
		compacted = false;
		int nbx = (W + B - 1) / B, nby = (H + B - 1) / B, nbz = (D + B - 1) / B;
		List<ObjectResult> results = java.util.Collections.synchronizedList(new ArrayList<>());
		Parts3d parts = new Parts3d();
		Map<Integer, BlockResult> done = new HashMap<>();
		float fmin = Float.MAX_VALUE, fmax = -Float.MAX_VALUE, mmin = Float.MAX_VALUE;
		float[] pmin = new float[hasCut ? cut.planes.size() : 0];
		Arrays.fill(pmin, Float.MAX_VALUE);
		AtomicInteger finished = new AtomicInteger();
		int total = nbx * nby * nbz;
		IOException[] error = new IOException[1];
		for (int bz = 0; bz < nbz; bz++) {
			final int z = bz;
			/* The blocks of a slab in parallel */
			BlockResult[] slab = new BlockResult[nbx * nby];
			IntStream.range(0, nbx * nby).parallel().forEach(i -> {
				if (error[0] != null) {
					return;
				}
				try {
					slab[i] = block(i % nbx, i / nbx, z);
					for (ObjectResult o : slab[i].objects) {
						keep(results, o, meshBytes, meshBudget);
					}
					slab[i].objects = null;
					int f = finished.incrementAndGet();
					progress("Measuring level 0: block " + f + "/" + total, f, total, 0, 700);
				} catch (IOException e) {
					error[0] = e;
				}
			});
			if (error[0] != null) {
				throw error[0];
			}
			/* The parts at the faces: global numbers, joined with the earlier blocks */
			for (BlockResult r : slab) {
				r.base = parts.size;
				for (long[] p : r.faceParts) {
					int k = parts.add(p[0], new int[] { (int) p[1], (int) p[2], (int) p[3], (int) p[4], (int) p[5], (int) p[6] }, p[7]);
					parts.block[k] = index(r.bx, r.by, r.bz, nbx, nby);
				}
				fmin = Math.min(fmin, r.fmin);
				fmax = Math.max(fmax, r.fmax);
				mmin = Math.min(mmin, r.mmin);
				for (int k = 0; k < pmin.length; k++) {
					pmin[k] = Math.min(pmin[k], r.pmin[k]);
				}
				done.put(index(r.bx, r.by, r.bz, nbx, nby), r);
			}
			for (BlockResult r : slab) {
				joinLowFaces(r, done, parts, nbx, nby, B);
			}
			/* The blocks of the slab before are no longer needed */
			if (z > 0) {
				for (int i = 0; i < nbx * nby; i++) {
					done.remove(index(i % nbx, i / nbx, z - 1, nbx, nby));
				}
			}
		}
		IJ.showProgress(1.0);
		setGlobals(fmin, fmax, pmin, mmin);
		/* The objects at the faces of the blocks and at the border: each in its own box */
		List<Integer> roots = new ArrayList<>();
		for (int i = 0; i < parts.size; i++) {
			if (root(parts.parent, i) == i) {
				roots.add(i);
			}
		}
		/* The blocks of each object (for the objects measured along their blocks) */
		Map<Integer, IsoSurface.IntList> blocksOf = new HashMap<>();
		for (int i = 0; i < parts.size; i++) {
			blocksOf.computeIfAbsent(root(parts.parent, i), k -> new IsoSurface.IntList()).add(parts.block[i]);
		}
		AtomicInteger measured = new AtomicInteger();
		int n = roots.size();
		roots.parallelStream().forEach(r -> {
			if (error[0] != null) {
				return;
			}
			try {
				int[] b = Arrays.copyOfRange(parts.box, 6 * r, 6 * r + 6);
				long s = parts.seed[r];
				ObjectResult o = measureObject(b, (int) (s % W), (int) ((s / W) % H), (int) (s / ((long) W * H)), parts.count[r],
						blocksOf.get(r).toArray());
				if (o != null) {
					keep(results, o, meshBytes, meshBudget);
				}
				int m = measured.incrementAndGet();
				progress("Measuring level 0: object " + m + "/" + n + " at the faces of the blocks", m, n, 700, 1000);
			} catch (IOException e) {
				error[0] = e;
			}
		});
		if (error[0] != null) {
			throw error[0];
		}
		IJ.showProgress(1.0);
		IJ.showStatus("");
		/* The order of the positions (the parallel blocks add the objects in any order) */
		List<ObjectResult> list = new ArrayList<>(results);
		list.sort((a, b) -> {
			for (int k : new int[] { 16, 15, 14, 19, 18, 17 }) {
				int c = Double.compare(a.row[k], b.row[k]);
				if (c != 0) {
					return c;
				}
			}
			return Double.compare(a.row[0], b.row[0]);
		});
		return list;
	}

	private static int index(int bx, int by, int bz, int nbx, int nby) {
		return (bz * nby + by) * nbx + bx;
	}

	/* The slope of the cut and the padding of the meshes (the minimum of the field of the whole level, see IsoSurface.surfaceNets) */
	private synchronized void setGlobals(float fmin, float fmax, float[] pmin, float mmin) {
		/* As IsoSurface.cutField */
		slope = Math.max(Math.max(fmax - iso, iso - fmin) / 2, 1e-6f);
		float gmin = fmin;
		if (hasCut) {
			/* The minimum of the cut field: the operations are monotonic, so the minimum of the terms */
			float v = fmin - iso;
			for (float p : pmin) {
				v = Math.min(v, p * slope);
			}
			if (mmin < Float.MAX_VALUE) {
				v = Math.min(v, mmin * slope);
			}
			gmin = v + iso;
		}
		outside = Math.min(gmin, iso) - 1;
		globals = true;
	}

	/*
	 * Labels a block, measures the objects inside of it (not at its faces) with
	 * the mesh of the block and returns the parts at its faces.
	 */
	private BlockResult block(int bx, int by, int bz) throws IOException {
		int B = blockSize;
		BlockResult r = new BlockResult();
		r.bx = bx;
		r.by = by;
		r.bz = bz;
		r.x0 = bx * B;
		r.y0 = by * B;
		r.z0 = bz * B;
		r.x1 = Math.min(W, r.x0 + B);
		r.y1 = Math.min(H, r.y0 + B);
		r.z1 = Math.min(D, r.z0 + B);
		/* The block with the margin for the meshes (not needed with a cut: all objects are measured in their boxes) */
		int m = hasCut ? 0 : MARGIN;
		int mx0 = Math.max(0, r.x0 - m), my0 = Math.max(0, r.y0 - m), mz0 = Math.max(0, r.z0 - m);
		int mx1 = Math.min(W, r.x1 + m), my1 = Math.min(H, r.y1 + m), mz1 = Math.min(D, r.z1 + m);
		/* With a cut only the signs of the field (the slope is not yet known) */
		Box b = field(0, cut, sigma, mx0, my0, mz0, mx1 - mx0, my1 - my0, mz1 - mz0, 1f);
		r.fmin = b.fmin;
		r.fmax = b.fmax;
		r.mmin = b.mmin;
		r.pmin = b.pmin;
		int cw = r.x1 - r.x0, ch = r.y1 - r.y0, cd = r.z1 - r.z0;
		int sx = r.x0 - mx0, sy = r.y0 - my0, sz = r.z0 - mz0;
		int[] labels = new int[cw * ch * cd];
		int n = label(b, iso, sx, sy, sz, cw, ch, cd, labels);
		if (n == 0) {
			r.highPos = new int[][] { new int[0], new int[0], new int[0] };
			r.highPart = r.highPos.clone();
			r.lowVoxels = new int[0];
			return r;
		}
		/* The parts: voxels, box, first voxel, at a face */
		long[] count = new long[n + 1];
		int[] box = new int[6 * (n + 1)];
		long[] seed = new long[n + 1];
		boolean[] face = new boolean[n + 1];
		Arrays.fill(seed, Long.MAX_VALUE);
		for (int l = 1; l <= n; l++) {
			box[6 * l] = box[6 * l + 1] = box[6 * l + 2] = Integer.MAX_VALUE;
			box[6 * l + 3] = box[6 * l + 4] = box[6 * l + 5] = Integer.MIN_VALUE;
		}
		for (int z = 0, i = 0; z < cd; z++) {
			for (int y = 0; y < ch; y++) {
				for (int x = 0; x < cw; x++, i++) {
					int l = labels[i];
					if (l == 0) {
						continue;
					}
					int gx = r.x0 + x, gy = r.y0 + y, gz = r.z0 + z;
					count[l]++;
					box[6 * l] = Math.min(box[6 * l], gx);
					box[6 * l + 1] = Math.min(box[6 * l + 1], gy);
					box[6 * l + 2] = Math.min(box[6 * l + 2], gz);
					box[6 * l + 3] = Math.max(box[6 * l + 3], gx);
					box[6 * l + 4] = Math.max(box[6 * l + 4], gy);
					box[6 * l + 5] = Math.max(box[6 * l + 5], gz);
					if (seed[l] == Long.MAX_VALUE) {
						seed[l] = ((long) gz * H + gy) * W + gx;
					}
					/* At a face of the block (or the border of the stack: the padding of the whole level) */
					if (x == 0 || y == 0 || z == 0 || x == cw - 1 || y == ch - 1 || z == cd - 1) {
						face[l] = true;
					}
				}
			}
		}
		/* With a cut all objects are measured in their boxes (the slope of the cut field is known afterwards) */
		if (hasCut) {
			Arrays.fill(face, true);
		}
		/* The objects inside of the block: measured with the mesh of the block and its margin */
		boolean inner = false;
		for (int l = 1; l <= n; l++) {
			inner |= !face[l];
		}
		if (inner) {
			/* The padding at the margin: only the objects at the faces reach it (not measured here) */
			Measured ms = measureBox(0, b, Math.min(b.fmin, iso) - 1);
			boolean[] taken = new boolean[n + 1];
			for (double[] row : ms.parts.rows) {
				int part = (int) row[Measurement3d.ISO_COLUMNS.length];
				int voxel = voxelOfPart(ms, b, part, iso, i -> {
					int x = i % b.w - sx, y = (i / b.w) % b.h - sy, z = i / (b.w * b.h) - sz;
					return x >= 0 && y >= 0 && z >= 0 && x < cw && y < ch && z < cd && labels[(z * ch + y) * cw + x] != 0;
				});
				if (voxel < 0) {
					continue;
				}
				int x = voxel % b.w - sx, y = (voxel / b.w) % b.h - sy, z = voxel / (b.w * b.h) - sz;
				int l = labels[(z * ch + y) * cw + x];
				if (face[l] || taken[l]) {
					continue;
				}
				taken[l] = true;
				ObjectResult o = extract(ms, row, 0);
				o.box = Arrays.copyOfRange(box, 6 * l, 6 * l + 6);
				o.seed = seed[l];
				o.voxels = count[l];
				r.objects.add(o);
			}
		}
		/* The parts at the faces: their local numbers */
		int[] local = new int[n + 1];
		Arrays.fill(local, -1);
		for (int l = 1; l <= n; l++) {
			if (face[l]) {
				local[l] = r.faceParts.size();
				r.faceParts.add(new long[] { count[l], box[6 * l], box[6 * l + 1], box[6 * l + 2], box[6 * l + 3], box[6 * l + 4],
						box[6 * l + 5], seed[l] });
			}
		}
		/* The voxels of the high faces (positions on the face, sorted) and of the low faces */
		IsoSurface.IntList[] pos = { new IsoSurface.IntList(), new IsoSurface.IntList(), new IsoSurface.IntList() };
		IsoSurface.IntList[] prt = { new IsoSurface.IntList(), new IsoSurface.IntList(), new IsoSurface.IntList() };
		IsoSurface.IntList low = new IsoSurface.IntList();
		for (int z = 0, i = 0; z < cd; z++) {
			for (int y = 0; y < ch; y++) {
				for (int x = 0; x < cw; x++, i++) {
					int l = labels[i];
					if (l == 0 || local[l] < 0) {
						continue;
					}
					if (x == cw - 1) {
						pos[0].add(z * ch + y);
						prt[0].add(local[l]);
					}
					if (y == ch - 1) {
						pos[1].add(z * cw + x);
						prt[1].add(local[l]);
					}
					if (z == cd - 1) {
						pos[2].add(y * cw + x);
						prt[2].add(local[l]);
					}
					if ((x == 0 && r.x0 > 0) || (y == 0 && r.y0 > 0) || (z == 0 && r.z0 > 0)) {
						low.add(r.x0 + x, r.y0 + y, r.z0 + z);
						low.add(local[l]);
					}
				}
			}
		}
		for (int k = 0; k < 3; k++) {
			int[] p = pos[k].toArray(), q = prt[k].toArray();
			/* The x face is scanned in z, y order (its positions z * ch + y are ascending), the others too */
			r.highPos[k] = p;
			r.highPart[k] = q;
		}
		r.lowVoxels = low.toArray();
		return r;
	}

	/*
	 * Joins the parts at the low faces of a block with the parts of the earlier
	 * blocks (z, y, x order): a neighbor in an earlier block is on its high face
	 * of the axis on which the blocks differ first (z, then y, then x)
	 */
	private void joinLowFaces(BlockResult r, Map<Integer, BlockResult> done, Parts3d parts, int nbx, int nby, int B) {
		int[] v = r.lowVoxels;
		for (int i = 0; i < v.length; i += 4) {
			int x = v[i], y = v[i + 1], z = v[i + 2];
			int part = r.base + v[i + 3];
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dx = -1; dx <= 1; dx++) {
						int nx = x + dx, ny = y + dy, nz = z + dz;
						if (nx < 0 || ny < 0 || nz < 0 || nx >= W || ny >= H || nz >= D) {
							continue;
						}
						int nbxi = nx / B, nbyi = ny / B, nbzi = nz / B;
						int axis;
						if (nbzi < r.bz) {
							axis = 2;
						} else if (nbzi == r.bz && nbyi < r.by) {
							axis = 1;
						} else if (nbzi == r.bz && nbyi == r.by && nbxi < r.bx) {
							axis = 0;
						} else {
							continue;
						}
						BlockResult o = done.get(index(nbxi, nbyi, nbzi, nbx, nby));
						if (o == null) {
							continue;
						}
						int ow = o.x1 - o.x0, oh = o.y1 - o.y0;
						int position = axis == 0 ? (nz - o.z0) * oh + (ny - o.y0)
								: axis == 1 ? (nz - o.z0) * ow + (nx - o.x0) : (ny - o.y0) * ow + (nx - o.x0);
						int k = Arrays.binarySearch(o.highPos[axis], position);
						if (k >= 0) {
							parts.union(part, o.base + o.highPart[axis][k]);
						}
					}
				}
			}
		}
	}

	/* ------------------------------ One object ------------------------------ */

	/* The memory for the box of an object (bytes per voxel of the box with the halo: the values, the filters, the field) */
	private static final int BYTES_PER_VOXEL = 32;
	/* The memory for the box of an object (bytes, 0: a third of the free memory), e.g. for tests */
	static long memoryBudget = 0;

	/*
	 * Measures an object (box: the voxels of level 0, seed: a voxel of it) in its
	 * own box: at level 0 or, if the box doesn't fit into the memory, at the
	 * finest level whose box fits. Null if the object is not measured (smaller
	 * or larger than the limits).
	 */
	ObjectResult measureObject(int[] box, int seedX, int seedY, int seedZ, long voxels, int[] blocks) throws IOException {
		long free = Runtime.getRuntime().maxMemory() - (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
		long budget = memoryBudget > 0 ? memoryBudget : Math.max(64L << 20, free / 3);
		int halo = MARGIN + (sigma > 0 ? Math.max(1, (int) Math.ceil(2.5 * sigma)) : 0) + (hasCut && cut.mask != null ? 2 : 0);
		long bytes = (long) (box[3] - box[0] + 1 + 2 * halo) * (box[4] - box[1] + 1 + 2 * halo) * (box[5] - box[2] + 1 + 2 * halo)
				* BYTES_PER_VOXEL;
		ObjectResult o = null;
		boolean alongBlocks = false;
		if (bytes <= budget) {
			o = measureObject0(box, seedX, seedY, seedZ);
		} else if (blocks != null) {
			/* At level 0 along the blocks the object occupies (e.g. a long thin object with a large box) */
			o = measureObjectBlocks(blocks, seedX, seedY, seedZ);
			if (o == null) {
				return null;
			}
			alongBlocks = o != NOT_FITTING;
			if (!alongBlocks) {
				o = null;
			}
		}
		if (o == null && bytes > budget) {
			for (int level = 1; level < vp.getLevelCount() && o == null; level++) {
				double[] f = vp.getDownsample(level);
				long b = (long) ((box[3] - box[0] + 1) / f[0] + 2 * halo) * (long) ((box[4] - box[1] + 1) / f[1] + 2 * halo)
						* (long) ((box[5] - box[2] + 1) / f[2] + 2 * halo) * BYTES_PER_VOXEL;
				if (b <= budget || level == vp.getLevelCount() - 1) {
					o = measureCoarse(box, level, seedX, seedY, seedZ);
					if (o == null) {
						return null;
					}
				}
			}
		}
		if (o != null) {
			o.box = box.clone();
			o.seed = ((long) seedZ * H + seedY) * W + seedX;
			o.voxels = voxels;
			o.blocks = alongBlocks ? blocks.clone() : null;
		}
		return o;
	}

	/* An object at level 0: the part which contains the seed */
	private ObjectResult measureObject0(int[] box, int seedX, int seedY, int seedZ) throws IOException {
		return measureObject0(box, seedX, seedY, seedZ, null);
	}

	/* source: a field of level 0 which contains the box with its margin (see remeshAll), else it is read */
	private ObjectResult measureObject0(int[] box, int seedX, int seedY, int seedZ, Box source) throws IOException {
		float out, s;
		synchronized (this) {
			out = outside;
			s = slope;
		}
		int x0 = Math.max(0, box[0] - MARGIN), y0 = Math.max(0, box[1] - MARGIN), z0 = Math.max(0, box[2] - MARGIN);
		int x1 = Math.min(W, box[3] + 1 + MARGIN), y1 = Math.min(H, box[4] + 1 + MARGIN), z1 = Math.min(D, box[5] + 1 + MARGIN);
		Box b = source != null ? crop(source, x0, y0, z0, x1 - x0, y1 - y0, z1 - z0)
				: field(0, cut, sigma, x0, y0, z0, x1 - x0, y1 - y0, z1 - z0, s);
		BitSet object = fill(b, seedX - x0, seedY - y0, seedZ - z0);
		if (object == null) {
			return null;
		}
		Measured m = measureBox(0, b, out);
		double[] best = null;
		for (double[] row : m.parts.rows) {
			int part = (int) row[Measurement3d.ISO_COLUMNS.length];
			if (voxelOfPart(m, b, part, iso, object::get) >= 0 && (best == null || row[0] > best[0])) {
				best = row;
			}
		}
		return best == null ? null : extract(m, best, 0);
	}

	/* measureObjectBlocks: the mesh of the object doesn't fit into the memory (then measured at a coarser level) */
	static final ObjectResult NOT_FITTING = new ObjectResult();
	/* The memory of a vertex of a joined mesh (the vertices, triangles, sorting, the measurement of the parts) */
	private static final int BYTES_PER_MESH_VERTEX = 400;

	/*
	 * An object at level 0 measured along the blocks it occupies (blocks: their
	 * indices, see index) instead of in its box: for an object whose box doesn't
	 * fit into the memory (e.g. a long thin object across the stack). Each block is
	 * meshed with Surface Nets in a box of one voxel more (the values of a box are
	 * those of the whole level, see field), the triangles of the lattice points of
	 * the block are kept (each lattice point emits its triangles in one block),
	 * and the pieces are joined by the cells of the vertices in the order of one
	 * scan: the same mesh as in the box of the object (see measureObject0), so the
	 * same measurement. Also the lattice points before an occupied block (in an
	 * empty block) whose edges reach into it. seed: the first voxel of the object
	 * (the smallest index). NOT_FITTING if the mesh doesn't fit into the memory,
	 * null if the object is not measured (smaller or larger than the limits).
	 */
	ObjectResult measureObjectBlocks(int[] blocks, int seedX, int seedY, int seedZ) throws IOException {
		float out, s;
		synchronized (this) {
			out = outside;
			s = slope;
		}
		int B = blockSize, nbx = (W + B - 1) / B, nby = (H + B - 1) / B, nbz = (D + B - 1) / B;
		int[] occupied = blocks.clone();
		Arrays.sort(occupied);
		/* The blocks to scan: the occupied ones (all lattice points) and their lower neighbors (the layer at the face) */
		Map<Integer, int[]> scan = new java.util.TreeMap<>();
		for (int b : occupied) {
			scan.put(b, null);
		}
		for (int b : occupied) {
			int bx = b % nbx, by = (b / nbx) % nby, bz = b / (nbx * nby);
			int[][] lower = { { bx - 1, by, bz, 0 }, { bx, by - 1, bz, 1 }, { bx, by, bz - 1, 2 } };
			for (int[] n : lower) {
				if (n[0] < 0 || n[1] < 0 || n[2] < 0) {
					continue;
				}
				int key = index(n[0], n[1], n[2], nbx, nby);
				if (Arrays.binarySearch(occupied, key) >= 0) {
					continue;
				}
				int[] layers = scan.computeIfAbsent(key, k -> new int[3]);
				layers[n[3]] = 1;
			}
		}
		long free = Runtime.getRuntime().maxMemory() - (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
		long maxVertices = Math.max(1 << 16, free / 3 / BYTES_PER_MESH_VERTEX);
		java.util.concurrent.atomic.AtomicLong vertexCount = new java.util.concurrent.atomic.AtomicLong();
		long cw = W + 1L, ch = H + 1L;
		List<Integer> keys = new ArrayList<>(scan.keySet());
		/* Per block: the kept triangles (their keys: lattice point and axis; the cells of the vertices) and the vertices */
		long[][] triKeys = new long[keys.size()][], triCells = new long[keys.size()][], vertexCells = new long[keys.size()][];
		float[][] vertexPos = new float[keys.size()][];
		IOException[] error = new IOException[1];
		IntStream.range(0, keys.size()).parallel().forEach(i -> {
			if (error[0] != null || vertexCount.get() > maxVertices) {
				return;
			}
			int b = keys.get(i);
			int[] layers = scan.get(b);
			int bx = b % nbx, by = (b / nbx) % nby, bz = b / (nbx * nby);
			/* The lattice points of the block (the first block also from -1: the edges from the padding) */
			int[] p0 = { bx == 0 ? -1 : bx * B, by == 0 ? -1 : by * B, bz == 0 ? -1 : bz * B };
			int[] p1 = { Math.min(W, (bx + 1) * B) - 1, Math.min(H, (by + 1) * B) - 1, Math.min(D, (bz + 1) * B) - 1 };
			if (layers != null && layers[0] + layers[1] + layers[2] == 1) {
				/* Only the layer at one face */
				for (int a = 0; a < 3; a++) {
					if (layers[a] == 1) {
						p0[a] = p1[a];
					}
				}
			}
			/* The voxels of the cells p - 1 .. p: p - 1 .. p + 1 */
			int x0 = Math.max(0, p0[0] - 1), y0 = Math.max(0, p0[1] - 1), z0 = Math.max(0, p0[2] - 1);
			int x1 = Math.min(W, p1[0] + 2), y1 = Math.min(H, p1[1] + 2), z1 = Math.min(D, p1[2] + 2);
			try {
				Box box = field(0, cut, sigma, x0, y0, z0, x1 - x0, y1 - y0, z1 - z0, s);
				IsoSurface.IntList cells = new IsoSurface.IntList();
				IsoSurface.Mesh mesh = IsoSurface.surfaceNets(box.g, box.w, box.h, box.d, iso, out, x0, y0, z0, cells);
				int[] cellOf = cells.toArray();
				int bw = box.w + 1, bh = box.h + 1;
				int[] t = mesh.triangles;
				IsoSurface.IntList kept = new IsoSurface.IntList();
				int[] g = new int[9];
				for (int k = 0; k < t.length; k += 3) {
					int[] max = { Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE }, min = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE };
					for (int j = 0; j < 3; j++) {
						int c = cellOf[t[k + j]];
						g[j * 3] = c % bw - 1 + x0;
						g[j * 3 + 1] = (c / bw) % bh - 1 + y0;
						g[j * 3 + 2] = c / (bw * bh) - 1 + z0;
						for (int a = 0; a < 3; a++) {
							max[a] = Math.max(max[a], g[j * 3 + a]);
							min[a] = Math.min(min[a], g[j * 3 + a]);
						}
					}
					/* The lattice point of the edge (the largest cell) */
					boolean in = true;
					for (int a = 0; a < 3; a++) {
						in &= max[a] >= p0[a] && max[a] <= p1[a];
					}
					if (in && layers != null && layers[0] + layers[1] + layers[2] > 1) {
						/* At least one layer at a face of an occupied block */
						boolean layer = false;
						for (int a = 0; a < 3; a++) {
							layer |= layers[a] == 1 && max[a] == p1[a];
						}
						in = layer;
					}
					if (in) {
						kept.add(k);
					}
				}
				int n = kept.size();
				long[] tk = new long[n], tc = new long[n * 3];
				/* The vertices of the kept triangles (in the order of the block: by the cell) */
				int[] used = new int[cellOf.length];
				Arrays.fill(used, -1);
				int nv = 0;
				for (int q = 0; q < n; q++) {
					int k = kept.get(q);
					int axis = 0;
					long[] cellKey = new long[3];
					int[] max = { Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE }, min = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE };
					for (int j = 0; j < 3; j++) {
						int v = t[k + j];
						int c = cellOf[v];
						int gx = c % bw - 1 + x0, gy = (c / bw) % bh - 1 + y0, gz = c / (bw * bh) - 1 + z0;
						max[0] = Math.max(max[0], gx);
						max[1] = Math.max(max[1], gy);
						max[2] = Math.max(max[2], gz);
						min[0] = Math.min(min[0], gx);
						min[1] = Math.min(min[1], gy);
						min[2] = Math.min(min[2], gz);
						tc[q * 3 + j] = ((gz + 1) * ch + (gy + 1)) * cw + (gx + 1);
						if (used[v] < 0) {
							used[v] = nv++;
						}
					}
					for (int a = 0; a < 3; a++) {
						if (min[a] == max[a]) {
							axis = a;
						}
					}
					tk[q] = (((max[2] + 1) * ch + (max[1] + 1)) * cw + (max[0] + 1)) * 3 + axis;
				}
				long[] vc = new long[nv];
				float[] vp = new float[nv * 3];
				for (int v = 0; v < used.length; v++) {
					if (used[v] >= 0) {
						int c = cellOf[v];
						int gx = c % bw - 1 + x0, gy = (c / bw) % bh - 1 + y0, gz = c / (bw * bh) - 1 + z0;
						vc[used[v]] = ((gz + 1) * ch + (gy + 1)) * cw + (gx + 1);
						System.arraycopy(mesh.vertices, v * 3, vp, used[v] * 3, 3);
					}
				}
				triKeys[i] = tk;
				triCells[i] = tc;
				vertexCells[i] = vc;
				vertexPos[i] = vp;
				vertexCount.addAndGet(nv);
			} catch (IOException e) {
				error[0] = e;
			}
		});
		if (error[0] != null) {
			throw error[0];
		}
		if (vertexCount.get() > maxVertices) {
			return NOT_FITTING;
		}
		/* The vertices: all cells, sorted (the order of one scan), each once (the same position in each block) */
		int total = 0;
		for (long[] vc : vertexCells) {
			total += vc.length;
		}
		long[] allCells = new long[total];
		int[] from = new int[total];
		int[] fromIndex = new int[total];
		Integer[] order = new Integer[total];
		for (int i = 0, o = 0; i < vertexCells.length; i++) {
			for (int v = 0; v < vertexCells[i].length; v++, o++) {
				allCells[o] = vertexCells[i][v];
				from[o] = i;
				fromIndex[o] = v;
				order[o] = o;
			}
		}
		Arrays.sort(order, (a, b) -> Long.compare(allCells[a], allCells[b]));
		long[] cellsSorted = new long[total];
		float[] vertices = new float[total * 3];
		int nv = 0;
		for (int q = 0; q < total; q++) {
			int o = order[q];
			if (nv > 0 && cellsSorted[nv - 1] == allCells[o]) {
				continue;
			}
			cellsSorted[nv] = allCells[o];
			System.arraycopy(vertexPos[from[o]], fromIndex[o] * 3, vertices, nv * 3, 3);
			nv++;
		}
		cellsSorted = Arrays.copyOf(cellsSorted, nv);
		vertices = Arrays.copyOf(vertices, nv * 3);
		/* The triangles: by the lattice point and the axis (one block each: in its order) */
		int nt = 0;
		for (long[] tk : triKeys) {
			nt += tk.length;
		}
		long[] tKey = new long[nt];
		int[] tBlock = new int[nt], tIndex = new int[nt];
		Integer[] torder = new Integer[nt];
		for (int i = 0, o = 0; i < triKeys.length; i++) {
			for (int q = 0; q < triKeys[i].length; q++, o++) {
				tKey[o] = triKeys[i][q];
				tBlock[o] = i;
				tIndex[o] = q;
				torder[o] = o;
			}
		}
		Arrays.sort(torder, (a, b) -> tKey[a] != tKey[b] ? Long.compare(tKey[a], tKey[b]) : Integer.compare(tIndex[a], tIndex[b]));
		int[] triangles = new int[nt * 3];
		for (int q = 0; q < nt; q++) {
			int o = torder[q];
			for (int j = 0; j < 3; j++) {
				triangles[q * 3 + j] = Arrays.binarySearch(cellsSorted, triCells[tBlock[o]][tIndex[o] * 3 + j]);
			}
		}
		/*
		 * Only the closed surfaces: the pieces of other objects (cut at the scanned
		 * blocks) are open (they could be taken as the surface around a cavity)
		 */
		int[] keep = closedVertices(triangles, nv);
		int kept = 0;
		int[] map = new int[nv];
		for (int v = 0; v < nv; v++) {
			map[v] = keep[v] == 1 ? kept++ : -1;
		}
		if (kept < nv) {
			float[] kv = new float[kept * 3];
			long[] kc = new long[kept];
			for (int v = 0; v < nv; v++) {
				if (map[v] >= 0) {
					System.arraycopy(vertices, v * 3, kv, map[v] * 3, 3);
					kc[map[v]] = cellsSorted[v];
				}
			}
			IsoSurface.IntList kt = new IsoSurface.IntList();
			for (int q = 0; q < triangles.length; q += 3) {
				if (map[triangles[q]] >= 0) {
					kt.add(map[triangles[q]], map[triangles[q + 1]], map[triangles[q + 2]]);
				}
			}
			vertices = kv;
			cellsSorted = kc;
			triangles = kt.toArray();
			nv = kept;
		}
		IsoSurface.Mesh mesh = new IsoSurface.Mesh();
		mesh.vertices = vertices;
		mesh.triangles = triangles;
		IsoSurface.taubinSmoothing(mesh, iterations);
		/* The values one voxel inside (see Measurement3d.measureParts), read block by block */
		double[] normals = Measurement3d.vertexNormals(mesh.vertices, mesh.triangles);
		double[] values = new double[nv];
		double[][] points = new double[nv][];
		Map<Integer, IsoSurface.IntList> byBlock = new HashMap<>();
		for (int v = 0; v < nv; v++) {
			double px = mesh.vertices[v * 3] - normals[v * 3], py = mesh.vertices[v * 3 + 1] - normals[v * 3 + 1],
					pz = mesh.vertices[v * 3 + 2] - normals[v * 3 + 2];
			points[v] = new double[] { px, py, pz };
			int bx = Math.max(0, Math.min(nbx - 1, (int) Math.floor(px) / B)), by = Math.max(0, Math.min(nby - 1, (int) Math.floor(py) / B)),
					bz = Math.max(0, Math.min(nbz - 1, (int) Math.floor(pz) / B));
			byBlock.computeIfAbsent(index(bx, by, bz, nbx, nby), k -> new IsoSurface.IntList()).add(v);
		}
		List<Map.Entry<Integer, IsoSurface.IntList>> groups = new ArrayList<>(byBlock.entrySet());
		groups.parallelStream().forEach(e -> {
			if (error[0] != null) {
				return;
			}
			int b = e.getKey();
			int bx = b % nbx, by = (b / nbx) % nby, bz = b / (nbx * nby);
			int x0 = Math.max(0, bx * B - 2), y0 = Math.max(0, by * B - 2), z0 = Math.max(0, bz * B - 2);
			int x1 = Math.min(W, (bx + 1) * B + 2), y1 = Math.min(H, (by + 1) * B + 2), z1 = Math.min(D, (bz + 1) * B + 2);
			try {
				float[] raw = readRaw(0, x0, y0, z0, x1 - x0, y1 - y0, z1 - z0);
				IsoSurface.IntList list = e.getValue();
				for (int q = 0; q < list.size(); q++) {
					int v = list.get(q);
					values[v] = IsoSurface.sampleDouble(raw, x1 - x0, y1 - y0, z1 - z0, points[v][0] - x0, points[v][1] - y0, points[v][2] - z0);
				}
			} catch (IOException ex) {
				error[0] = ex;
			}
		});
		if (error[0] != null) {
			throw error[0];
		}
		IsoSurface.MeasureData md = data(0);
		md.vertices = mesh.vertices;
		md.triangles = mesh.triangles;
		md.vertexValues = values;
		Measured m = new Measured();
		m.mesh = mesh;
		m.parts = Measurement3d.measureParts(md, minVoxels, maxVoxels);
		/* The part of the object: of the vertex of the cell before its first voxel (in x) */
		long seedCell = ((seedZ + 1) * ch + (seedY + 1)) * cw + seedX;
		int sv = Arrays.binarySearch(cellsSorted, seedCell);
		if (sv < 0) {
			return null;
		}
		int part = m.parts.component[sv];
		for (double[] row : m.parts.rows) {
			if ((int) row[Measurement3d.ISO_COLUMNS.length] == part) {
				return extract(m, row, 0);
			}
		}
		return null;
	}

	/*
	 * The vertices of the closed surfaces (1, else 0): a surface is open if an
	 * edge of it belongs to an odd number of triangles
	 */
	private static int[] closedVertices(int[] t, int nv) {
		int[] parent = new int[nv];
		for (int v = 0; v < nv; v++) {
			parent[v] = v;
		}
		for (int i = 0; i < t.length; i += 3) {
			union(parent, t[i], t[i + 1]);
			union(parent, t[i], t[i + 2]);
		}
		long[] edges = new long[t.length];
		for (int i = 0; i < t.length; i += 3) {
			for (int j = 0; j < 3; j++) {
				int a = t[i + j], b = t[i + (j + 1) % 3];
				edges[i + j] = (long) Math.min(a, b) * nv + Math.max(a, b);
			}
		}
		Arrays.parallelSort(edges);
		boolean[] open = new boolean[nv];
		for (int i = 0; i < edges.length;) {
			int j = i;
			while (j < edges.length && edges[j] == edges[i]) {
				j++;
			}
			if ((j - i) % 2 == 1) {
				open[find(parent, (int) (edges[i] / nv))] = true;
			}
			i = j;
		}
		int[] keep = new int[nv];
		for (int v = 0; v < nv; v++) {
			keep[v] = open[find(parent, v)] ? 0 : 1;
		}
		return keep;
	}

	/* The voxels of the part (26-connected, inside) which contains the voxel (x, y, z of the box), null if it is outside */
	private BitSet fill(Box b, int x, int y, int z) {
		if (x < 0 || y < 0 || z < 0 || x >= b.w || y >= b.h || z >= b.d) {
			return null;
		}
		int start = (z * b.h + y) * b.w + x;
		if (!b.inside(start, iso)) {
			return null;
		}
		BitSet set = new BitSet(b.g.length);
		int[] stack = new int[1024];
		int top = 0;
		stack[top++] = start;
		set.set(start);
		while (top > 0) {
			int i = stack[--top];
			int cx = i % b.w, cy = (i / b.w) % b.h, cz = i / (b.w * b.h);
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dx = -1; dx <= 1; dx++) {
						int nx = cx + dx, ny = cy + dy, nz = cz + dz;
						if (nx < 0 || ny < 0 || nz < 0 || nx >= b.w || ny >= b.h || nz >= b.d) {
							continue;
						}
						int j = (nz * b.h + ny) * b.w + nx;
						if (!set.get(j) && b.inside(j, iso)) {
							set.set(j);
							if (top == stack.length) {
								stack = Arrays.copyOf(stack, stack.length * 2);
							}
							stack[top++] = j;
						}
					}
				}
			}
		}
		return set;
	}

	/*
	 * An object too large for the memory at level 0, measured at a coarser level:
	 * the part at the seed (the inside voxel of the level nearest to it; the
	 * smoothing in voxels of the level, the padding and the slope of level 0). A
	 * thin object can fall apart at a coarser level: then only the part at the
	 * seed is measured.
	 */
	private ObjectResult measureCoarse(int[] box, int level, int seedX, int seedY, int seedZ) throws IOException {
		float out, s;
		synchronized (this) {
			out = outside;
			s = slope;
		}
		double[] f = vp.getDownsample(level);
		int lw = vp.getWidth(level), lh = vp.getHeight(level), ld = vp.getDepth(level);
		int x0 = Math.max(0, (int) Math.floor(box[0] / f[0]) - MARGIN), y0 = Math.max(0, (int) Math.floor(box[1] / f[1]) - MARGIN);
		int z0 = Math.max(0, (int) Math.floor(box[2] / f[2]) - MARGIN);
		int x1 = Math.min(lw, (int) Math.ceil((box[3] + 1) / f[0]) + MARGIN), y1 = Math.min(lh, (int) Math.ceil((box[4] + 1) / f[1]) + MARGIN);
		int z1 = Math.min(ld, (int) Math.ceil((box[5] + 1) / f[2]) + MARGIN);
		double[] step = step(level);
		IsoSurface.Cut c = iso3d.cutFor(step[0], step[1], step[2]);
		Box b = field(level, c, (float) (sigma / f[0]), x0, y0, z0, x1 - x0, y1 - y0, z1 - z0, s);
		/* The inside voxel of the level nearest to the seed (within 2 voxels of the level) */
		int sx = (int) Math.floor(seedX / f[0]) - x0, sy = (int) Math.floor(seedY / f[1]) - y0, sz = (int) Math.floor(seedZ / f[2]) - z0;
		int start = -1;
		double nearest = Double.MAX_VALUE;
		for (int z = sz - 2; z <= sz + 2; z++) {
			for (int y = sy - 2; y <= sy + 2; y++) {
				for (int x = sx - 2; x <= sx + 2; x++) {
					if (x < 0 || y < 0 || z < 0 || x >= b.w || y >= b.h || z >= b.d) {
						continue;
					}
					double dd = (x - sx) * (x - sx) + (y - sy) * (y - sy) + (z - sz) * (z - sz);
					int i = (z * b.h + y) * b.w + x;
					if (dd < nearest && b.inside(i, iso)) {
						nearest = dd;
						start = i;
					}
				}
			}
		}
		if (start < 0) {
			return null;
		}
		BitSet object = fill(b, start % b.w, (start / b.w) % b.h, start / (b.w * b.h));
		Measured m = measureBox(level, b, out);
		double[] best = null;
		for (double[] row : m.parts.rows) {
			int part = (int) row[Measurement3d.ISO_COLUMNS.length];
			if (voxelOfPart(m, b, part, iso, object::get) >= 0 && (best == null || row[0] > best[0])) {
				best = row;
			}
		}
		if (best == null) {
			return null;
		}
		/* The size limits (voxels of level 0) */
		double voxel = step(0)[0] * step(0)[1] * step(0)[2] * Math.pow(settings.pixelSize, 3);
		if (best[0] < minVoxels * voxel || (maxVoxels > 0 && best[0] > maxVoxels * voxel)) {
			return null;
		}
		ObjectResult r = extract(m, best, level);
		/* The vertices in voxels of level 0 */
		for (int i = 0; i < r.vertices.length; i += 3) {
			r.vertices[i] = (float) ((r.vertices[i] + 0.5) * f[0] - 0.5);
			r.vertices[i + 1] = (float) ((r.vertices[i + 1] + 0.5) * f[1] - 0.5);
			r.vertices[i + 2] = (float) ((r.vertices[i + 2] + 0.5) * f[2] - 0.5);
		}
		return r;
	}

	/* ------------------------------ The object at a point ------------------------------ */

	/*
	 * Measures the object at a point (relative positions 0 - 1 of the stack, a
	 * point inside of the surface, e.g. of a click with the volume tool) without
	 * the other objects: the inside voxel nearest to the point (within radius
	 * voxels of level 0), its part (filled blockwise) and its box. Without a
	 * measurement of all objects the slope of a cut and the padding at the border
	 * of the stack are those of the boxes (objects at the border or at a cut plane
	 * can differ slightly). Null if no object is found or it is larger than
	 * maxVoxels voxels.
	 */
	ObjectResult measureAt(double rx, double ry, double rz, int radius, long maxObjectVoxels) throws IOException {
		int px = (int) Math.floor(rx * W), py = (int) Math.floor(ry * H), pz = (int) Math.floor(rz * D);
		px = Math.max(0, Math.min(W - 1, px));
		py = Math.max(0, Math.min(H - 1, py));
		pz = Math.max(0, Math.min(D - 1, pz));
		int B = blockSize;
		Map<Long, Box> cache = new HashMap<>();
		Map<Long, BitSet> visited = new HashMap<>();
		/* The nearest inside voxel */
		long best = -1;
		double bestDistance = Double.MAX_VALUE;
		for (int z = Math.max(0, pz - radius); z <= Math.min(D - 1, pz + radius); z++) {
			for (int y = Math.max(0, py - radius); y <= Math.min(H - 1, py + radius); y++) {
				for (int x = Math.max(0, px - radius); x <= Math.min(W - 1, px + radius); x++) {
					double dd = (x - px) * (x - px) + (y - py) * (y - py) + (z - pz) * (z - pz);
					if (dd < bestDistance && insideAt(cache, x, y, z, B)) {
						bestDistance = dd;
						best = ((long) z * H + y) * W + x;
					}
				}
			}
		}
		if (best < 0) {
			return null;
		}
		/* The part: filled blockwise (a voxel stack of global indices) */
		int[] box = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
		long count = 0;
		/* The first voxel (the smallest index: like the seed of measureAll) */
		long first = best;
		long[] stack = new long[1024];
		int top = 0;
		stack[top++] = best;
		mark(visited, best, B);
		while (top > 0) {
			long v = stack[--top];
			int x = (int) (v % W), y = (int) ((v / W) % H), z = (int) (v / ((long) W * H));
			count++;
			first = Math.min(first, v);
			if (count > maxObjectVoxels) {
				return null;
			}
			box[0] = Math.min(box[0], x);
			box[1] = Math.min(box[1], y);
			box[2] = Math.min(box[2], z);
			box[3] = Math.max(box[3], x);
			box[4] = Math.max(box[4], y);
			box[5] = Math.max(box[5], z);
			for (int dz = -1; dz <= 1; dz++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dx = -1; dx <= 1; dx++) {
						int nx = x + dx, ny = y + dy, nz = z + dz;
						if (nx < 0 || ny < 0 || nz < 0 || nx >= W || ny >= H || nz >= D) {
							continue;
						}
						long u = ((long) nz * H + ny) * W + nx;
						if (isMarked(visited, u, B) || !insideAt(cache, nx, ny, nz, B)) {
							continue;
						}
						mark(visited, u, B);
						if (top == stack.length) {
							stack = Arrays.copyOf(stack, stack.length * 2);
						}
						stack[top++] = u;
					}
				}
			}
		}
		cache.clear();
		synchronized (this) {
			if (!globals) {
				/* The padding of the box (the minimum of the field of the box) and the slope of the cut of the box */
				Box b = field(0, cut, sigma, Math.max(0, box[0] - MARGIN), Math.max(0, box[1] - MARGIN), Math.max(0, box[2] - MARGIN),
						Math.min(W, box[3] + 1 + MARGIN) - Math.max(0, box[0] - MARGIN),
						Math.min(H, box[4] + 1 + MARGIN) - Math.max(0, box[1] - MARGIN),
						Math.min(D, box[5] + 1 + MARGIN) - Math.max(0, box[2] - MARGIN), 1f);
				slope = Math.max(Math.max(b.fmax - iso, iso - b.fmin) / 2, 1e-6f);
				outside = Math.min(b.fmin, iso) - 1;
			}
		}
		int[] blocks = new int[visited.size()];
		int k = 0;
		for (long key : visited.keySet()) {
			blocks[k++] = (int) key;
		}
		Arrays.sort(blocks);
		return measureObject(box, (int) (first % W), (int) ((first / W) % H), (int) (first / ((long) W * H)), count, blocks);
	}

	private boolean insideAt(Map<Long, Box> cache, int x, int y, int z, int B) throws IOException {
		long key = index(x / B, y / B, z / B, (W + B - 1) / B, (H + B - 1) / B);
		Box b = cache.get(key);
		if (b == null) {
			int x0 = (x / B) * B, y0 = (y / B) * B, z0 = (z / B) * B;
			b = field(0, cut, sigma, x0, y0, z0, Math.min(W, x0 + B) - x0, Math.min(H, y0 + B) - y0, Math.min(D, z0 + B) - z0, 1f);
			b.raw = null;
			cache.put(key, b);
		}
		return b.inside(((z - b.z) * b.h + (y - b.y)) * b.w + (x - b.x), iso);
	}

	private void mark(Map<Long, BitSet> visited, long v, int B) {
		int x = (int) (v % W), y = (int) ((v / W) % H), z = (int) (v / ((long) W * H));
		long key = index(x / B, y / B, z / B, (W + B - 1) / B, (H + B - 1) / B);
		visited.computeIfAbsent(key, k -> new BitSet()).set(((z % B) * B + (y % B)) * B + (x % B));
	}

	private boolean isMarked(Map<Long, BitSet> visited, long v, int B) {
		int x = (int) (v % W), y = (int) ((v / W) % H), z = (int) (v / ((long) W * H));
		BitSet s = visited.get((long) index(x / B, y / B, z / B, (W + B - 1) / B, (H + B - 1) / B));
		return s != null && s.get(((z % B) * B + (y % B)) * B + (x % B));
	}

	/* ------------------------------ Cavities ------------------------------ */

	/* A cavity of an object (the space inside of a wall): its volume, the area of its wall and the objects floating in it */
	static final class CavityResult {
		double volume, area;
		/* The filled volume of the outermost objects which float in the cavity (NaN: not measured) */
		double enclosed = Double.NaN;
		int level;
	}

	/*
	 * The cavity of a measured object (see measureAt) whose wall is nearest to a
	 * point (relative 0 - 1, e.g. a click on the wall of a cavity of the displayed
	 * lower level) like the volume tool in the memory: the negative signed volume
	 * of the closed surface of the wall. Null if the object has no cavity near the
	 * point (e.g. a cavity of the lower level which is open or closed at level
	 * 0). enclosed: also the objects floating in the cavity (meshed in the box of
	 * the cavity, see Measurement3d.enclosedObjects).
	 */
	CavityResult cavityAt(ObjectResult o, double rx, double ry, double rz, boolean enclosed) throws IOException {
		if (o == null || o.vertices == null || o.triangles.length == 0) {
			return null;
		}
		/* The vertices are in voxels of level 0 (also of an object measured at a coarser level) */
		int level = o.level;
		int lw = vp.getWidth(level), lh = vp.getHeight(level), ld = vp.getDepth(level);
		double[] f = vp.getDownsample(level);
		IsoSurface.MeasureData md = data(0);
		md.vertices = o.vertices;
		md.triangles = o.triangles;
		float[] v = o.vertices;
		int[] t = o.triangles;
		int nv = v.length / 3;
		/* The closed surfaces of the object (connected vertices) */
		int[] parent = new int[nv];
		for (int i = 0; i < nv; i++) {
			parent[i] = i;
		}
		for (int i = 0; i < t.length; i += 3) {
			union(parent, t[i], t[i + 1]);
			union(parent, t[i], t[i + 2]);
		}
		double sx = md.stepX * md.pixelSize, sy = md.stepY * md.pixelSize, sz = md.stepZ * md.pixelSize;
		double[] signed = new double[nv], area = new double[nv];
		for (int i = 0; i < t.length; i += 3) {
			int ia = t[i] * 3, ib = t[i + 1] * 3, ic = t[i + 2] * 3;
			double ax = (v[ia] + 0.5) * sx, ay = (v[ia + 1] + 0.5) * sy, az = (v[ia + 2] + 0.5) * sz;
			double bx = (v[ib] + 0.5) * sx, by = (v[ib + 1] + 0.5) * sy, bz = (v[ib + 2] + 0.5) * sz;
			double cx = (v[ic] + 0.5) * sx, cy = (v[ic + 1] + 0.5) * sy, cz = (v[ic + 2] + 0.5) * sz;
			int r = find(parent, t[i]);
			signed[r] += (ax * (by * cz - bz * cy) - ay * (bx * cz - bz * cx) + az * (bx * cy - by * cx)) / 6.0;
			double ux = bx - ax, uy = by - ay, uz = bz - az, wx = cx - ax, wy = cy - ay, wz = cz - az;
			double nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
			area[r] += Math.sqrt(nx * nx + ny * ny + nz * nz) / 2;
		}
		/* The wall of a cavity nearest to the point (voxels of level 0; within the voxels of the displayed and the measured level) */
		double px = rx * W - 0.5, py = ry * H - 0.5, pz = rz * D - 0.5;
		double tolerance = 2 * Math.max(ds[0], Math.max(ds[1], ds[2])) + 2 * Math.max(f[0], Math.max(f[1], f[2]));
		int cavity = -1;
		double nearest = tolerance * tolerance;
		for (int i = 0; i < nv; i++) {
			int r = find(parent, i);
			if (signed[r] >= 0) {
				continue;
			}
			double dx = v[i * 3] - px, dy = v[i * 3 + 1] - py, dz = v[i * 3 + 2] - pz;
			double dd = dx * dx + dy * dy + dz * dz;
			if (dd <= nearest) {
				nearest = dd;
				cavity = r;
			}
		}
		if (cavity < 0) {
			return null;
		}
		CavityResult c = new CavityResult();
		c.volume = -signed[cavity];
		c.area = area[cavity];
		c.level = level;
		if (!enclosed) {
			return c;
		}
		/* The box of the cavity (with the margin of the meshes, see measureAll) */
		float[] lo = { Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE }, hi = { -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE };
		List<Integer> wall = new ArrayList<>();
		for (int i = 0; i < t.length; i += 3) {
			if (find(parent, t[i]) == cavity) {
				wall.add(i / 3);
			}
		}
		for (int i = 0; i < nv; i++) {
			if (find(parent, i) == cavity) {
				for (int k = 0; k < 3; k++) {
					lo[k] = Math.min(lo[k], v[i * 3 + k]);
					hi[k] = Math.max(hi[k], v[i * 3 + k]);
				}
			}
		}
		/* In voxels of the level */
		for (int k = 0; k < 3; k++) {
			lo[k] = (float) ((lo[k] + 0.5) / f[k] - 0.5);
			hi[k] = (float) ((hi[k] + 0.5) / f[k] - 0.5);
		}
		int x0 = Math.max(0, (int) Math.floor(lo[0]) - MARGIN), y0 = Math.max(0, (int) Math.floor(lo[1]) - MARGIN);
		int z0 = Math.max(0, (int) Math.floor(lo[2]) - MARGIN);
		int x1 = Math.min(lw, (int) Math.ceil(hi[0]) + 1 + MARGIN), y1 = Math.min(lh, (int) Math.ceil(hi[1]) + 1 + MARGIN);
		int z1 = Math.min(ld, (int) Math.ceil(hi[2]) + 1 + MARGIN);
		float out, s;
		synchronized (this) {
			out = outside;
			s = slope;
		}
		Box b;
		if (level == 0) {
			b = field(0, cut, sigma, x0, y0, z0, x1 - x0, y1 - y0, z1 - z0, s);
		} else {
			/* Like measureCoarse */
			double[] step = step(level);
			b = field(level, iso3d.cutFor(step[0], step[1], step[2]), (float) (sigma / f[0]), x0, y0, z0, x1 - x0, y1 - y0, z1 - z0, s);
		}
		IsoSurface.Mesh mesh = IsoSurface.surfaceNets(b.g, b.w, b.h, b.d, iso, out, b.x, b.y, b.z, new IsoSurface.IntList());
		IsoSurface.taubinSmoothing(mesh, iterations);
		/*
		 * The surfaces of the box which are inside of it (the objects in the cavity are
		 * inside of its box; the pieces of the wall reach the border of the box)
		 */
		float[] bv = mesh.vertices;
		int[] bt = mesh.triangles;
		int bn = bv.length / 3;
		int[] bp = new int[bn];
		for (int i = 0; i < bn; i++) {
			bp[i] = i;
		}
		for (int i = 0; i < bt.length; i += 3) {
			union(bp, bt[i], bt[i + 1]);
			union(bp, bt[i], bt[i + 2]);
		}
		boolean[] border = new boolean[bn];
		for (int i = 0; i < bn; i++) {
			float x = bv[i * 3], y = bv[i * 3 + 1], z = bv[i * 3 + 2];
			if (x < x0 + 1 || y < y0 + 1 || z < z0 + 1 || x > x1 - 2 || y > y1 - 2 || z > z1 - 2) {
				border[find(bp, i)] = true;
			}
		}
		/* The object and the surfaces inside of the box: one mesh (voxels of level 0, like measureCoarse) */
		if (level > 0) {
			for (int i = 0; i < bv.length; i += 3) {
				bv[i] = (float) ((bv[i] + 0.5) * f[0] - 0.5);
				bv[i + 1] = (float) ((bv[i + 1] + 0.5) * f[1] - 0.5);
				bv[i + 2] = (float) ((bv[i + 2] + 0.5) * f[2] - 0.5);
			}
		}
		int[] map = new int[bn];
		int n = nv;
		for (int i = 0; i < bn; i++) {
			map[i] = border[find(bp, i)] ? -1 : n++;
		}
		float[] cv = Arrays.copyOf(v, n * 3);
		for (int i = 0; i < bn; i++) {
			if (map[i] >= 0) {
				System.arraycopy(bv, i * 3, cv, map[i] * 3, 3);
			}
		}
		int nt = t.length;
		for (int i = 0; i < bt.length; i += 3) {
			if (map[bt[i]] >= 0) {
				nt += 3;
			}
		}
		int[] ct = Arrays.copyOf(t, nt);
		int k = t.length;
		for (int i = 0; i < bt.length; i += 3) {
			if (map[bt[i]] >= 0) {
				ct[k++] = map[bt[i]];
				ct[k++] = map[bt[i + 1]];
				ct[k++] = map[bt[i + 2]];
			}
		}
		IsoSurface.MeasureData all = data(0);
		all.vertices = cv;
		all.triangles = ct;
		c.enclosed = Measurement3d.enclosedObjectsVolume(all, wall.stream().mapToInt(Integer::intValue).toArray());
		return c;
	}

	private static int find(int[] parent, int i) {
		while (parent[i] != i) {
			parent[i] = parent[parent[i]];
			i = parent[i];
		}
		return i;
	}

	private static void union(int[] parent, int a, int b) {
		int ra = find(parent, a), rb = find(parent, b);
		if (ra != rb) {
			parent[ra] = rb;
		}
	}

	/* ------------------------------ The region ------------------------------ */

	/*
	 * The statistics of the voxels of level 0 in the region (see
	 * Measurement3d.measureRegion): n, sum (relative to shift), sum of squares,
	 * min, max, above; the values calibrated with the table (or null). selected:
	 * a selection of the values, else the threshold.
	 */
	double[] region(Clipping.Region region, ValueSelection selected, double threshold, float[] cTable) throws IOException {
		int B = blockSize;
		int nbx = (W + B - 1) / B, nby = (H + B - 1) / B, nbz = (D + B - 1) / B;
		double[][] partial = new double[nbx * nby * nbz][];
		IOException[] error = new IOException[1];
		AtomicInteger finished = new AtomicInteger();
		int total = partial.length;
		IntStream.range(0, total).parallel().forEach(i -> {
			if (error[0] != null) {
				return;
			}
			int bx = i % nbx, by = (i / nbx) % nby, bz = i / (nbx * nby);
			int x0 = bx * B, y0 = by * B, z0 = bz * B;
			int x1 = Math.min(W, x0 + B), y1 = Math.min(H, y0 + B), z1 = Math.min(D, z0 + B);
			try {
				if (region.isAll() || region.mayIntersect((double) x0 / W, (double) y0 / H, (double) z0 / D, (double) x1 / W,
						(double) y1 / H, (double) z1 / D)) {
					partial[i] = regionBlock(region, selected, threshold, cTable, x0, y0, z0, x1 - x0, y1 - y0, z1 - z0);
				}
			} catch (IOException e) {
				error[0] = e;
			}
			int f = finished.incrementAndGet();
			progress("Measuring the region at level 0: block " + f + "/" + total, f, total, 0, 1000);
		});
		IJ.showProgress(1.0);
		IJ.showStatus("");
		if (error[0] != null) {
			throw error[0];
		}
		/* Combined (each block relative to its first value: shifted sums, see FloatStatistics) */
		double n = 0, mean = 0, m2 = 0, min = Double.MAX_VALUE, max = -Double.MAX_VALUE, above = 0, sum = 0;
		for (double[] p : partial) {
			if (p == null || p[0] == 0) {
				continue;
			}
			double nb = p[0], meanB = p[6] + p[1] / nb, m2B = Math.max(0, p[2] - p[1] * p[1] / nb);
			double delta = meanB - mean, total2 = n + nb;
			m2 += m2B + delta * delta * n * nb / total2;
			mean += delta * nb / total2;
			n = total2;
			sum += p[6] * nb + p[1];
			min = Math.min(min, p[3]);
			max = Math.max(max, p[4]);
			above += p[5];
		}
		return new double[] { n, mean, m2, min, max, above, sum };
	}

	private double[] regionBlock(Clipping.Region region, ValueSelection selected, double threshold, float[] cTable, int x0,
			int y0, int z0, int w, int h, int d) throws IOException {
		ImageStack stack = vp.readBlock(0, channel, frame, x0, y0, z0, w, h, d);
		double n = 0, s = 0, s2 = 0, min = Double.MAX_VALUE, max = -Double.MAX_VALUE, above = 0, shift = Double.NaN;
		for (int z = 0; z < d; z++) {
			ImageProcessor ip = stack.getProcessor(z + 1);
			ip.setCalibrationTable(cTable);
			boolean rgb = ip instanceof ColorProcessor;
			DoubleProcessor dp = ip instanceof DoubleProcessor ? (DoubleProcessor) ip : null;
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					if (!region.isAll() && !region.contains((x0 + x + 0.5) / W, (y0 + y + 0.5) / H, (z0 + z + 0.5) / D)) {
						continue;
					}
					double value = rgb ? IsoSurface.luminance(ip.getPixel(x, y)) : dp != null ? dp.getd(x, y) : ip.getPixelValue(x, y);
					if (Double.isNaN(shift)) {
						shift = Double.isFinite(value) ? value : 0;
					}
					n++;
					s += value - shift;
					s2 += (value - shift) * (value - shift);
					min = Math.min(min, value);
					max = Math.max(max, value);
					if (selected != null ? selected.contains(value) : value >= threshold) {
						above++;
					}
				}
			}
		}
		return new double[] { n, s, s2, min, max, above, Double.isNaN(shift) ? 0 : shift };
	}

	/* The voxel volume of level 0 (calibrated) */
	double voxelVolume() {
		ij.measure.Calibration cal = imp.getCalibration();
		return cal.pixelWidth / ds[0] * cal.pixelHeight / ds[1] * cal.pixelDepth / ds[2];
	}
}
