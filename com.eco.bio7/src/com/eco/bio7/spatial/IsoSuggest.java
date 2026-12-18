package com.eco.bio7.spatial;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import ij.process.AutoThresholder;

/**
 * Suggestions for the iso value of a surface from the histogram of the values:
 * the midpoint between the background and the objects (the iso value of their
 * edges: the half way of a blurred edge stays at the edge, also at a lower
 * level of a pyramid) and the automatic thresholds of ImageJ. For a pyramid
 * the values of level 0 (blocks of level 0: where a coarse level has edges and
 * at random), else the values of the displayed stack.
 */
final class IsoSuggest {

	/** A suggested iso value. */
	static final class Suggestion {
		final String method;
		final double value;
		final String detail;

		Suggestion(String method, double value, String detail) {
			this.method = method;
			this.value = value;
			this.detail = detail;
		}
	}

	/** The suggestions and the source of the histogram. */
	static final class Result {
		final List<Suggestion> suggestions = new ArrayList<>();
		String source;
	}

	private static final int BINS = 256;
	/* The ImageJ methods offered (see AutoThresholder) */
	private static final String[] METHODS = { "Otsu", "Default", "Triangle", "Li", "Huang", "MaxEntropy" };
	/* Pyramid: the sampled blocks of level 0 (half at edges of a coarse level, half at random) */
	private static final int SAMPLE_BLOCK = 64, SAMPLES = 160;
	/* Pyramid: the coarse level for the edges (at most this many voxels) */
	private static final long COARSE_VOXELS = 16L << 20;

	private IsoSuggest() {
	}

	/**
	 * The suggestions for the iso surface (offset: values are stored as value -
	 * offset, see IsoSurface), null if there are no values.
	 */
	static Result suggest(IsoSurface iso) throws IOException {
		PyramidMeasure pm = null;
		try {
			pm = PyramidMeasure.of(iso, 0, 0);
		} catch (LinkageError e) {
			/* A SWTImageJ without ij.gui.VolumeProvider */
		}
		Result r = new Result();
		float[][] parts;
		double offset;
		if (pm != null) {
			parts = sampleLevel0(pm);
			offset = pm.offset;
			r.source = "level 0 of the pyramid (" + parts.length + " blocks of " + SAMPLE_BLOCK + "\u00b3 voxels)";
		} else {
			IsoSurface.MeasureData md = iso.getMeasureData();
			if (md == null || md.values == null) {
				return null;
			}
			parts = new float[][] { md.values };
			offset = md.valuesOffset;
			r.source = "the stack (" + md.nx + " x " + md.ny + " x " + md.nz + " voxels)";
		}
		float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
		/* Only the finite values (a 32-bit stack can have NaN, e.g. outside of a mask, or infinite values) */
		for (float[] p : parts) {
			for (float v : p) {
				if (Float.isFinite(v)) {
					if (v < min) {
						min = v;
					}
					if (v > max) {
						max = v;
					}
				}
			}
		}
		if (!(max > min)) {
			return null;
		}
		/* The histogram and the mean value of each bin (the modes exactly, e.g. of integer values) */
		long[] counts = new long[BINS];
		double[] sums = new double[BINS];
		double width = (max - min) / (double) BINS;
		for (float[] p : parts) {
			for (float v : p) {
				if (!Float.isFinite(v)) {
					continue;
				}
				int b = (int) ((v - min) / width);
				b = Math.max(0, Math.min(BINS - 1, b));
				counts[b]++;
				sums[b] += v;
			}
		}
		int[] hist = new int[BINS];
		long most = 0;
		for (long c : counts) {
			most = Math.max(most, c);
		}
		/* AutoThresholder takes int counts: scaled down for very many values */
		double scale = most > Integer.MAX_VALUE / 2 ? (Integer.MAX_VALUE / 2.0) / most : 1;
		for (int b = 0; b < BINS; b++) {
			hist[b] = (int) Math.round(counts[b] * scale);
		}
		AutoThresholder at = new AutoThresholder();
		/* The midpoint of the background and the objects: the modes below and above the Otsu threshold */
		int split = at.getThreshold("Otsu", hist.clone());
		/* The peaks of the smoothed histogram (a flat peak, e.g. of uniform noise: its center) */
		double[] smooth = smooth(counts, 3);
		int low = mode(smooth, counts, 0, split + 1), high = mode(smooth, counts, split + 1, BINS);
		if (low >= 0 && high >= 0) {
			double lv = sums[low] / counts[low] + offset, hv = sums[high] / counts[high] + offset;
			r.suggestions.add(new Suggestion("Midpoint of background and objects", (lv + hv) / 2,
					String.format(java.util.Locale.ROOT, "background %.4g, objects %.4g", lv, hv)));
		}
		for (String m : METHODS) {
			int t = at.getThreshold(m, hist.clone());
			if (t >= 0 && t < BINS - 1) {
				/* Above the bin t: the boundary of the bins */
				r.suggestions.add(new Suggestion(m, min + (t + 1) * width + offset, null));
			}
		}
		return r;
	}

	/* The bin with the largest smoothed count (from - to) which has values, -1 if none */
	private static int mode(double[] smooth, long[] counts, int from, int to) {
		int best = -1;
		for (int b = from; b < to; b++) {
			if (counts[b] > 0 && (best < 0 || smooth[b] > smooth[best])) {
				best = b;
			}
		}
		return best;
	}

	private static float range(float lo, float hi) {
		return hi >= lo ? hi - lo : 0;
	}

	/* The counts smoothed with a Gaussian (sigma in bins) */
	private static double[] smooth(long[] counts, double sigma) {
		int r = (int) Math.ceil(3 * sigma);
		double[] k = new double[2 * r + 1];
		for (int i = -r; i <= r; i++) {
			k[i + r] = Math.exp(-i * i / (2 * sigma * sigma));
		}
		double[] out = new double[counts.length];
		for (int b = 0; b < counts.length; b++) {
			double sum = 0, weight = 0;
			for (int i = -r; i <= r; i++) {
				int j = b + i;
				if (j >= 0 && j < counts.length) {
					sum += k[i + r] * counts[j];
					weight += k[i + r];
				}
			}
			out[b] = sum / weight;
		}
		return out;
	}

	/*
	 * Blocks of level 0 (value - offset): half where a coarse level has the largest
	 * range of values (edges, objects), half at random (the background), each once
	 */
	private static float[][] sampleLevel0(PyramidMeasure pm) throws IOException {
		int W = pm.W, H = pm.H, D = pm.D, S = SAMPLE_BLOCK;
		int nbx = (W + S - 1) / S, nby = (H + S - 1) / S, nbz = (D + S - 1) / S;
		int blocks = nbx * nby * nbz;
		List<Integer> chosen = new ArrayList<>();
		if (blocks <= SAMPLES) {
			for (int b = 0; b < blocks; b++) {
				chosen.add(b);
			}
		} else {
			/* The coarse level: the finest with at most COARSE_VOXELS voxels */
			int level = pm.vp.getLevelCount() - 1;
			for (int l = 0; l < pm.vp.getLevelCount(); l++) {
				if ((long) pm.vp.getWidth(l) * pm.vp.getHeight(l) * pm.vp.getDepth(l) <= COARSE_VOXELS) {
					level = l;
					break;
				}
			}
			int cw = pm.vp.getWidth(level), chh = pm.vp.getHeight(level), cd = pm.vp.getDepth(level);
			float[] coarse = pm.readRaw(level, 0, 0, 0, cw, chh, cd);
			/* The range of the coarse values in each block of level 0 */
			float[] lo = new float[blocks], hi = new float[blocks];
			Arrays.fill(lo, Float.MAX_VALUE);
			Arrays.fill(hi, -Float.MAX_VALUE);
			double fx = (double) W / cw, fy = (double) H / chh, fz = (double) D / cd;
			for (int z = 0; z < cd; z++) {
				int bz = Math.min(nbz - 1, (int) ((z + 0.5) * fz) / S);
				for (int y = 0; y < chh; y++) {
					int by = Math.min(nby - 1, (int) ((y + 0.5) * fy) / S);
					for (int x = 0; x < cw; x++) {
						int bx = Math.min(nbx - 1, (int) ((x + 0.5) * fx) / S);
						int b = (bz * nby + by) * nbx + bx;
						float v = coarse[(z * chh + y) * cw + x];
						if (Float.isFinite(v)) {
							lo[b] = Math.min(lo[b], v);
							hi[b] = Math.max(hi[b], v);
						}
					}
				}
			}
			Integer[] order = new Integer[blocks];
			for (int b = 0; b < blocks; b++) {
				order[b] = b;
			}
			/* Blocks without finite values: range 0 */
			Arrays.sort(order, (a, b) -> Float.compare(range(lo[b], hi[b]), range(lo[a], hi[a])));
			boolean[] taken = new boolean[blocks];
			for (int k = 0; k < SAMPLES / 2; k++) {
				chosen.add(order[k]);
				taken[order[k]] = true;
			}
			Random random = new Random(1);
			for (int k = 0, tries = 0; k < SAMPLES - SAMPLES / 2 && tries < 100 * SAMPLES; tries++) {
				int b = random.nextInt(blocks);
				if (!taken[b]) {
					taken[b] = true;
					chosen.add(b);
					k++;
				}
			}
		}
		float[][] parts = new float[chosen.size()][];
		IOException[] error = new IOException[1];
		java.util.stream.IntStream.range(0, chosen.size()).parallel().forEach(i -> {
			int b = chosen.get(i);
			int bx = b % nbx, by = (b / nbx) % nby, bz = b / (nbx * nby);
			int x = bx * S, y = by * S, z = bz * S;
			try {
				parts[i] = pm.readRaw(0, x, y, z, Math.min(S, W - x), Math.min(S, H - y), Math.min(S, D - z));
			} catch (IOException e) {
				error[0] = e;
			}
		});
		if (error[0] != null) {
			throw error[0];
		}
		return parts;
	}
}
