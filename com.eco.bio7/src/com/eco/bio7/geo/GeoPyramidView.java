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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import ij.IJ;
import ij.ImageListener;
import ij.ImagePlus;
import ij.gui.ImageCanvas;
import ij.gui.ViewportProvider;
import ij.process.ImageProcessor;

/**
 * The pyramid view of a large GDAL raster: the image holds a level in memory
 * (used for ROIs, measurements and the map), when the view is zoomed in the
 * canvas gets the pixels of the finer levels from here (up to the full
 * resolution). For each view the coarsest level with at least one pixel per
 * screen pixel is sampled from the cached tiles; missing tiles are loaded in the
 * background (the latest requests first) and drawn from coarser levels
 * meanwhile.
 */
final class GeoPyramidView implements ViewportProvider {

	private final GeoPyramid pyramid;
	private final int overview;
	private final ImagePlus imp;
	private final AtomicLong version = new AtomicLong();
	private final Set<String> pending = ConcurrentHashMap.newKeySet();
	private final ThreadPoolExecutor loader;
	private volatile boolean closed;

	private GeoPyramidView(GeoPyramid pyramid, int overview, ImagePlus imp) {
		this.pyramid = pyramid;
		this.overview = overview;
		this.imp = imp;
		int threads = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors()));
		/* LIFO: the tiles of the current view first while panning and zooming */
		LinkedBlockingDeque<Runnable> queue = new LinkedBlockingDeque<>() {
			private static final long serialVersionUID = 1L;

			@Override
			public boolean offer(Runnable r) {
				return offerFirst(r);
			}
		};
		loader = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, queue, r -> {
			Thread t = new Thread(r, "GDAL pyramid tiles");
			t.setDaemon(true);
			return t;
		});
		loader.allowCoreThreadTimeOut(true);
	}

	/**
	 * Attaches the pyramid view to the image of a level of the pyramid; the
	 * pyramid is closed with the image.
	 */
	static GeoPyramidView attach(GeoPyramid pyramid, int overview, ImagePlus imp) {
		GeoPyramidView view = new GeoPyramidView(pyramid, overview, imp);
		if (overview > 0) {
			imp.setViewportProvider(view);
		}
		ImagePlus.addImageListener(new ImageListener() {
			@Override
			public void imageOpened(ImagePlus i) {
			}

			@Override
			public void imageUpdated(ImagePlus i) {
			}

			@Override
			public void imageClosed(ImagePlus i) {
				if (i == imp) {
					ImagePlus.removeImageListener(this);
					view.close();
				}
			}
		});
		return view;
	}

	@Override
	public double getMaxDetail() {
		return scale(0, true);
	}

	@Override
	public long getVersion() {
		return version.get();
	}

	/* Pixels of level l per pixel of the image (the overview level) */
	private double scale(int l, boolean x) {
		return pyramid.ratio(overview, x) / pyramid.ratio(l, x);
	}

	/* The band of a plane of the image: the slices are the bands */
	private int band(int c, int z) {
		return pyramid.rgb ? 1 : Math.min(pyramid.bands, (imp.getNChannels() > 1 ? c : z) + 1);
	}

	@Override
	public ImageProcessor getViewportPixels(int c, int z, int t, int x, int y, int w, int h, int vw, int vh) {
		if (closed) {
			return null;
		}
		double density = Math.max((double) vw / w, (double) vh / h);
		int level = overview;
		for (int l = overview; l >= 0; l--) {
			level = l;
			if (scale(l, true) >= density - 1e-6) {
				break;
			}
		}
		if (level == overview) {
			return null; // the image itself
		}
		int band = band(c, z);
		Object plane = overviewPlane(c, z);
		if (plane == null) {
			return null;
		}
		ImageProcessor vp = pyramid.processor(vw, vh);
		boolean[] missing = new boolean[vw * vh];
		Arrays.fill(missing, true);
		boolean request = true;
		for (int l = level; l < overview; l++) {
			int left = sample(l, band, x, y, w, h, vw, vh, vp.getPixels(), missing, request);
			request = false;
			if (left == 0) {
				return vp;
			}
		}
		fromImage(plane, x, y, w, h, vw, vh, vp.getPixels(), missing);
		return vp;
	}

	/* Samples level l (nearest neighbour) for the missing pixels from its cached tiles; requests the tiles which are not loaded */
	private int sample(int l, int band, int x, int y, int w, int h, int vw, int vh, Object dst, boolean[] missing, boolean request) {
		double sx = scale(l, true), sy = scale(l, false);
		int lw = pyramid.width(l), lh = pyramid.height(l), T = GeoPyramid.TILE;
		int[] xs = new int[vw];
		for (int i = 0; i < vw; i++) {
			xs[i] = Math.max(0, Math.min(lw - 1, (int) ((x + (i + 0.5) * w / vw) * sx)));
		}
		int[] ys = new int[vh];
		for (int j = 0; j < vh; j++) {
			ys[j] = Math.max(0, Math.min(lh - 1, (int) ((y + (j + 0.5) * h / vh) * sy)));
		}
		int tx0 = xs[0] / T, tx1 = xs[vw - 1] / T, ty0 = ys[0] / T, ty1 = ys[vh - 1] / T;
		int ntx = tx1 - tx0 + 1, nty = ty1 - ty0 + 1;
		GeoPyramid.Tile[] tiles = new GeoPyramid.Tile[ntx * nty];
		List<int[]> wanted = new ArrayList<>();
		for (int ty = ty0; ty <= ty1; ty++) {
			for (int tx = tx0; tx <= tx1; tx++) {
				GeoPyramid.Tile tile = pyramid.cached(l, band, tx, ty);
				tiles[(ty - ty0) * ntx + (tx - tx0)] = tile;
				if (tile == null) {
					wanted.add(new int[] { tx, ty });
				}
			}
		}
		if (request && !wanted.isEmpty()) {
			/* The farthest from the centre first: the LIFO queue loads the centre first */
			double cx = (tx0 + tx1) / 2.0, cy = (ty0 + ty1) / 2.0;
			wanted.sort((a, b) -> Double.compare(Math.hypot(b[0] - cx, b[1] - cy), Math.hypot(a[0] - cx, a[1] - cy)));
			for (int[] tt : wanted) {
				request(l, band, tt[0], tt[1]);
			}
		}
		int left = 0;
		for (int j = 0; j < vh; j++) {
			int ly = ys[j], tyi = ly / T - ty0, row = j * vw;
			for (int i = 0; i < vw; i++) {
				if (!missing[row + i]) {
					continue;
				}
				int lx = xs[i];
				GeoPyramid.Tile tile = tiles[tyi * ntx + (lx / T - tx0)];
				if (tile == null) {
					left++;
					continue;
				}
				copy(tile.pixels(), (ly - tile.y()) * tile.width() + (lx - tile.x()), dst, row + i);
				missing[row + i] = false;
			}
		}
		return left;
	}

	/* The missing pixels from the image (the overview level) */
	private void fromImage(Object plane, int x, int y, int w, int h, int vw, int vh, Object dst, boolean[] missing) {
		int iw = imp.getWidth(), ih = imp.getHeight();
		for (int j = 0; j < vh; j++) {
			int iy = Math.max(0, Math.min(ih - 1, (int) (y + (j + 0.5) * h / vh)));
			for (int i = 0; i < vw; i++) {
				if (missing[j * vw + i]) {
					int ix = Math.max(0, Math.min(iw - 1, (int) (x + (i + 0.5) * w / vw)));
					copy(plane, iy * iw + ix, dst, j * vw + i);
				}
			}
		}
	}

	private static void copy(Object src, int k, Object dst, int i) {
		if (dst instanceof byte[] d) {
			d[i] = ((byte[]) src)[k];
		} else if (dst instanceof short[] d) {
			d[i] = ((short[]) src)[k];
		} else if (dst instanceof int[] d) {
			d[i] = ((int[]) src)[k];
		} else if (dst instanceof double[] d) {
			d[i] = ((double[]) src)[k];
		} else {
			((float[]) dst)[i] = ((float[]) src)[k];
		}
	}

	/* The pixels of the image for the plane if they have the size and type of the overview level (else the image was changed) */
	private Object overviewPlane(int c, int z) {
		if (imp.getWidth() != pyramid.width(overview) || imp.getHeight() != pyramid.height(overview) || imp.getBitDepth() != pyramid.bitDepth) {
			return null;
		}
		int index = imp.getStackSize() == 1 ? 1 : imp.getStackIndex(c + 1, z + 1, 1);
		ImageProcessor ip = imp.getStackSize() == 1 ? imp.getProcessor() : imp.getStack().getProcessor(index);
		return ip == null ? null : ip.getPixels();
	}

	@Override
	public double[] getPixelValue(int c, int z, int t, double x, double y) {
		if (closed) {
			return null;
		}
		int band = band(c, z);
		for (int l = 0; l < overview; l++) {
			int lx = (int) Math.max(0, Math.min(pyramid.width(l) - 1, Math.floor(x * scale(l, true))));
			int ly = (int) Math.max(0, Math.min(pyramid.height(l) - 1, Math.floor(y * scale(l, false))));
			GeoPyramid.Tile tile = pyramid.cached(l, band, lx / GeoPyramid.TILE, ly / GeoPyramid.TILE);
			if (tile == null) {
				continue;
			}
			int k = (ly - tile.y()) * tile.width() + (lx - tile.x());
			Object p = tile.pixels();
			double v = p instanceof byte[] b ? b[k] & 255 : p instanceof short[] s ? s[k] & 65535 : p instanceof int[] rgb ? rgb[k] : p instanceof double[] dd ? dd[k] : ((float[]) p)[k];
			return new double[] { v, Math.floor(x * scale(0, true)), Math.floor(y * scale(0, false)), scale(l, true) };
		}
		return null;
	}

	private void request(int l, int band, int tx, int ty) {
		String key = l + "/" + band + "/" + tx + "/" + ty;
		if (closed || !pending.add(key)) {
			return;
		}
		try {
			loader.execute(() -> {
				try {
					if (!closed) {
						pyramid.read(l, band, tx, ty);
					}
				} catch (RuntimeException e) {
					if (!closed) {
						IJ.log("GDAL pyramid tile " + key + ": " + e.getMessage());
					}
				} finally {
					pending.remove(key);
				}
				if (!closed) {
					version.incrementAndGet();
					ImageCanvas ic = imp.getCanvas();
					if (ic != null) {
						ic.repaint();
					}
				}
			});
		} catch (java.util.concurrent.RejectedExecutionException e) {
			pending.remove(key);
		}
	}

	/** The image was changed (e.g. by a filter): the waiting requests and the tiles are dropped. */
	@Override
	public void setActive(boolean active) {
		if (!active) {
			loader.getQueue().clear();
			pending.clear();
			pyramid.clearCache();
		}
	}

	/** Stops loading and closes the pyramid (after the running reads). */
	void close() {
		closed = true;
		loader.shutdownNow();
		Thread t = new Thread(() -> {
			try {
				loader.awaitTermination(30, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			pyramid.close();
		}, "GDAL pyramid close");
		t.setDaemon(true);
		t.start();
	}
}
