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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;
import com.eco.bio7.gdal.ui.GdalActivation;

import ij.ImagePlus;
import ij.measure.ResultsTable;

/**
 * A mosaic of the images of a folder: placed by their georeference (e.g.,
 * rectified drone photos, tiles), by SIFT feature points (photos without
 * georeference, panoramas) or as a grid of tiles; optionally aligned with SIFT
 * features or phase correlation, the brightness balanced and the overlaps
 * blended (feather, seams nearest to the image centres, first or last on top).
 */
public final class GeoMosaic {

	static final String TITLE = "Mosaic";

	static final int GEO = 0, FEATURES = 1, GRID = 2;
	static final String[] ARRANGEMENTS = { "By the georeference (rectified drone photos, tiles)", "By SIFT features (photos without georeference, panorama)",
			"Grid of tiles (columns, rows, overlap)" };
	static final int ALIGN_NONE = 0, ALIGN_SIFT = 1, ALIGN_PHASE = 2;
	static final String[] ALIGNMENTS = { "None (the georeference or grid as it is)", "SIFT features (shift)", "Phase correlation (shift)" };
	static final String[] MODELS = { "Shift", "Rotation and scale (similarity)", "Perspective (homography)" };
	static final int FEATHER = 0, CENTRE = 1, FIRST = 2, LAST = 3;
	static final String[] BLENDING = { "Feather (smooth transitions)", "Nearest to the image centre (sharp seams)", "First on top", "Last on top" };
	static final String[] ORDERS = { "Row by row (left to right)", "Snake (rows, alternating)", "Column by column (top to bottom)", "Snake (columns, alternating)" };
	static final String PATTERNS = "*.tif;*.tiff;*.jpg;*.jpeg;*.png";

	/** The settings of a mosaic. */
	record Options(Path input, boolean subfolders, String patterns, Path output, boolean open, int arrangement, int alignment, int model, int blending,
			boolean gain, String crs, double pixelSize, String resampling, int columns, int order, double overlap, double scale, int workSize, int features,
			int threads) {
	}

	/** The progress of the steps (and cancel). */
	interface Progress {
		void phase(String name, int steps);

		void step();

		boolean cancelled();
	}

	/** An image of the mosaic. */
	static final class Tile {
		final Path file;
		final int index;
		/* The raster that is read (the file, a converted or warped copy) */
		Path raster;
		int w, h;
		int[] color;
		int alpha = -1;
		Double noData;
		boolean byteData = true;
		/* Source pixel to mosaic pixel and back (3x3) */
		double[] toOut, toSrc;
		double[] box;
		/* Thumbnail: grey, weight (0..1, 0: no data) at thumb = source * ts */
		int tw, th;
		double ts;
		float[] grey, weight;
		double gain = 1;
		List<GeoFeatures.Keypoint> keypoints;
		double workScale = 1;
		boolean placed = true;
		int links, inliers;
		String message = "";

		Tile(Path file, int index) {
			this.file = file;
			this.index = index;
			this.raster = file;
		}

		void place(double[] m) {
			toOut = m;
			toSrc = GeoFeatures.invert(m);
			double[] xs = new double[4], ys = new double[4];
			int k = 0;
			for (double[] c : new double[][] { { 0, 0 }, { w, 0 }, { 0, h }, { w, h } }) {
				double[] p = GeoFeatures.apply(m, c[0], c[1]);
				xs[k] = p[0];
				ys[k++] = p[1];
			}
			box = new double[] { min(xs), min(ys), max(xs), max(ys) };
		}
	}

	/** The result of a mosaic. */
	record Result(Path file, int width, int height, int bands, List<Tile> tiles, String info) {
	}

	private GeoMosaic() {
	}

	/* ---------------------------------------------------------------- dialog */

	/** The dialog, then the mosaic as a job. */
	public static void open(Shell shell) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE,
				"Combines the images of a folder (and its subfolders) to one image: placed by their georeference, by SIFT feature points or as a grid;"
						+ " aligned, brightness balanced and blended in the overlaps. A job with progress and cancel; the log is a sheet of the Table view.",
				"Start");
		int arr = d.choice("Arrangement:", ARRANGEMENTS, 0, "Georeference: rectified photos or tiles with coordinates. SIFT: overlapping photos without coordinates. Grid: tiles in rows and columns (e.g., microscopy)");
		int input = d.text("Input folder:", "", "The folder with the images");
		d.button(input, "Browse...", "Chooses the input folder", t -> folder(shell, t));
		int sub = d.check("Include subfolders", false, "Also the images in the subfolders");
		int files = d.text("Files:", PATTERNS, "Patterns of the file names, separated by ; (the order of the names is the order of the grid and of the overlaps)");
		int output = d.text("Output file:", "", "GeoTIFF (.tif), PNG or JPEG (with world file if georeferenced); empty: a temporary file opened in ImageJ");
		d.button(output, "Browse...", "Chooses the output file", t -> saveFile(shell, t));
		int open = d.check("Open the result in ImageJ", true, "Large mosaics (more than 100 megapixels) are not opened: use Open a Large Raster");
		int align = d.choice("Alignment:", ALIGNMENTS, 0, "Corrects the positions with the overlaps: SIFT feature points or phase correlation (both shift the images)");
		int model = d.choice("Transformation:", MODELS, 2, "SIFT arrangement: how the photos may differ (perspective for photos taken from different positions)");
		int blend = d.choice("Overlaps:", BLENDING, 0, null);
		int gain = d.check("Balance the brightness (gain of each image)", true, "Each image gets a factor so that the overlaps have the same brightness");
		int crs = d.text("Coordinate system:", "", "Georeference: empty for the system of the first image, " + GeoBatch.UTM + ", or an EPSG code, WKT or PROJ");
		int px = d.text("Pixel size:", "", "Georeference: in the units of the coordinate system; empty: the finest of the images");
		int res = d.choice("Resampling:", GeoBatch.RESAMPLING, 0, "Georeference: near or mode for classes");
		int cols = d.text("Columns:", "", "Grid: the number of columns (the rows follow from the number of images); empty: a square grid");
		int order = d.choice("Order:", ORDERS, 0, "Grid: the order of the file names in the grid");
		int ov = d.text("Overlap (%):", "10", "Grid: the overlap of neighbouring tiles in percent of the tile size");
		int scale = d.text("Output scale (%):", "100", "SIFT and grid: the size of the mosaic in percent of the images");
		int work = d.text("Feature image size:", "1500", "SIFT: the longest side (pixels) of the images in which the features are found (larger: more precise, slower)");
		int feat = d.text("Features per image:", "3000", "SIFT: the maximum number of feature points per image");
		int threads = d.text("Parallel threads:", Integer.toString(Math.max(1, Runtime.getRuntime().availableProcessors() - 1)), "The number of cores used");
		d.onChange(x -> {
			int a = Math.max(0, Arrays.asList(ARRANGEMENTS).indexOf(x.live(arr)));
			int al = Math.max(0, Arrays.asList(ALIGNMENTS).indexOf(x.live(align)));
			x.enable(align, a != FEATURES);
			x.enable(model, a == FEATURES);
			x.enable(crs, a == GEO);
			x.enable(px, a == GEO);
			x.enable(res, a == GEO);
			x.enable(cols, a == GRID);
			x.enable(order, a == GRID);
			x.enable(ov, a == GRID);
			x.enable(scale, a != GEO);
			x.enable(work, a == FEATURES || al == ALIGN_SIFT);
			x.enable(feat, a == FEATURES || al == ALIGN_SIFT);
			String in = x.live(input).trim();
			if (in.isEmpty()) {
				x.setStatus("Please choose the input folder.");
			} else if (!Files.isDirectory(Path.of(in))) {
				x.setStatus("The input folder does not exist.");
			} else {
				int n = GeoBatch.list(Path.of(in), Boolean.parseBoolean(x.live(sub)), x.live(files), null, "").size();
				String s = n + " image(s) found";
				if (a == GRID && n > 0) {
					int c = columns(x.live(cols), n);
					s += ": " + c + " columns, " + (n + c - 1) / c + " rows";
				} else if (a == FEATURES) {
					s += "; the photos are aligned with SIFT features";
				}
				x.setStatus(s);
			}
		});
		if (d.open() != Window.OK) {
			return;
		}
		String in = d.get(input).trim(), out = d.get(output).trim();
		if (in.isEmpty() || !Files.isDirectory(Path.of(in))) {
			GeoAnalysis.info(shell, TITLE, "Please choose an existing input folder.");
			return;
		}
		Options o;
		try {
			o = new Options(Path.of(in), d.bool(sub), d.get(files), out.isEmpty() ? null : Path.of(out), d.bool(open), d.index(arr), d.index(align), d.index(model),
					d.index(blend), d.bool(gain), d.get(crs).trim(), d.number(px, Double.NaN), d.get(res), Math.max(0, (int) d.number(cols, 0)), d.index(order),
					Math.max(0, Math.min(90, d.number(ov, 10))), Math.max(1, Math.min(400, d.number(scale, 100))), Math.max(200, (int) d.number(work, 1500)),
					Math.max(100, (int) d.number(feat, 3000)), Math.max(1, Math.min(64, (int) d.number(threads, 4))));
			check(o);
		} catch (IllegalArgumentException e) {
			GeoAnalysis.info(shell, TITLE, e.getMessage());
			return;
		}
		start(o);
	}

	private static String folder(Shell shell, String current) {
		org.eclipse.swt.widgets.DirectoryDialog dd = new org.eclipse.swt.widgets.DirectoryDialog(shell, SWT.OPEN);
		dd.setText("Input folder");
		if (!current.isBlank() && Files.isDirectory(Path.of(current.trim()))) {
			dd.setFilterPath(current.trim());
		}
		return dd.open();
	}

	private static String saveFile(Shell shell, String current) {
		FileDialog fd = new FileDialog(shell, SWT.SAVE);
		fd.setText("Mosaic");
		fd.setFilterExtensions(new String[] { "*.tif", "*.png", "*.jpg" });
		fd.setFilterNames(new String[] { "GeoTIFF (*.tif)", "PNG (*.png)", "JPEG (*.jpg)" });
		fd.setOverwrite(true);
		if (!current.isBlank()) {
			Path p = Path.of(current.trim());
			if (p.getParent() != null && Files.isDirectory(p.getParent())) {
				fd.setFilterPath(p.getParent().toString());
				fd.setFileName(p.getFileName().toString());
			}
		} else {
			fd.setFileName("mosaic.tif");
		}
		return fd.open();
	}

	static int columns(String text, int n) {
		try {
			int c = Integer.parseInt(text.trim());
			if (c > 0) {
				return Math.min(c, n);
			}
		} catch (NumberFormatException e) {
			/* Square */
		}
		return Math.max(1, (int) Math.ceil(Math.sqrt(n)));
	}

	static void check(Options o) {
		if (o.output != null) {
			Path parent = o.output.toAbsolutePath().getParent();
			if (parent == null || !Files.isDirectory(parent)) {
				throw new IllegalArgumentException("The folder of the output file does not exist.");
			}
			String n = o.output.getFileName().toString().toLowerCase(Locale.ROOT);
			if (!(n.endsWith(".tif") || n.endsWith(".tiff") || n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg"))) {
				throw new IllegalArgumentException("The output file must end with .tif, .png or .jpg.");
			}
		}
		if (o.arrangement == GEO && !o.crs.isEmpty() && !GeoBatch.UTM.equals(o.crs)) {
			try (SpatialReference s = SpatialReference.fromUserInput(GeoConvert.definitionOf(o.crs))) {
				/* Valid */
			} catch (GdalException e) {
				throw new IllegalArgumentException("Unknown coordinate system: " + o.crs);
			}
		}
	}

	/* ------------------------------------------------------------------- job */

	private static void start(Options o) {
		List<Path> files = GeoBatch.list(o.input, o.subfolders, o.patterns, null, "");
		if (o.output != null) {
			Path out = o.output.toAbsolutePath().normalize();
			files.removeIf(f -> f.toAbsolutePath().normalize().equals(out));
		}
		if (files.size() < 1) {
			GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE, "No images matching " + o.patterns + " in " + o.input + ".");
			return;
		}
		Job job = new Job(TITLE + " (" + files.size() + " images)") {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				SubMonitor sm = SubMonitor.convert(monitor, TITLE, 1000);
				long t0 = System.nanoTime();
				Progress p = new Progress() {
					SubMonitor phase;

					@Override
					public void phase(String name, int steps) {
						phase = sm.split(name.startsWith("Writing") ? 400 : 150).setWorkRemaining(Math.max(1, steps));
						sm.subTask(name);
						sm.setTaskName(TITLE + ": " + name);
					}

					@Override
					public void step() {
						if (phase != null) {
							phase.worked(1);
						}
					}

					@Override
					public boolean cancelled() {
						return monitor.isCanceled();
					}
				};
				try {
					Result r = GeoMosaic.run(o, files, p);
					double s = (System.nanoTime() - t0) / 1e9;
					Display.getDefault().asyncExec(() -> report(o, r, s));
					if (o.open && r.file != null && (double) r.width * r.height <= 1e8) {
						ImagePlus imp = GdalImageJ.open(r.file);
						imp.setTitle(o.output == null ? TITLE : r.file.getFileName().toString());
						GeoAnalysis.show(imp);
					}
					return Status.OK_STATUS;
				} catch (CancelledException e) {
					return Status.CANCEL_STATUS;
				} catch (Exception | LinkageError e) {
					String m = e.getMessage() == null ? e.toString() : e.getMessage();
					Display.getDefault().asyncExec(() -> GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE, "The mosaic failed: " + m));
					return Status.OK_STATUS;
				} finally {
					monitor.done();
				}
			}
		};
		job.setUser(true);
		job.schedule();
	}

	static final class CancelledException extends RuntimeException {
		private static final long serialVersionUID = 1L;
	}

	private static void cancel(Progress p) {
		if (p.cancelled()) {
			throw new CancelledException();
		}
	}

	/** The mosaic of the files (in this order) with the options. */
	static Result run(Options o, List<Path> files, Progress p) throws IOException {
		Path tmp = Files.createTempDirectory("mosaic");
		try {
			List<Tile> tiles = new ArrayList<>();
			for (int i = 0; i < files.size(); i++) {
				tiles.add(new Tile(files.get(i), i));
			}
			double[] gt = null;
			String wkt = null;
			int[] size;
			switch (o.arrangement) {
			case GEO -> {
				Object[] g = georeferenced(o, tiles, tmp, p);
				gt = (double[]) g[0];
				wkt = (String) g[1];
				size = (int[]) g[2];
			}
			case GRID -> size = grid(o, tiles, tmp, p);
			default -> size = features(o, tiles, tmp, p);
			}
			List<Tile> placed = tiles.stream().filter(t -> t.placed).toList();
			if (placed.isEmpty()) {
				throw new GdalException("No image could be placed" + (tiles.isEmpty() ? "" : ": " + tiles.get(0).message));
			}
			if (o.arrangement != FEATURES && o.alignment != ALIGN_NONE && placed.size() > 1) {
				align(o, placed, p);
				/* The canvas after the shifts */
				size = canvas(placed, gt);
			}
			thumbnails(o, placed, p);
			if (o.gain && placed.size() > 1) {
				gains(placed);
			}
			long pixels = (long) size[0] * size[1];
			if (pixels > 2_000_000_000L) {
				throw new GdalException("The mosaic would be " + size[0] + " x " + size[1] + " pixels: please choose a larger pixel size or a smaller output scale.");
			}
			Path target = o.output != null ? o.output : Files.createTempFile("mosaic", ".tif");
			if (o.output == null) {
				target.toFile().deleteOnExit();
			}
			String name = target.getFileName().toString().toLowerCase(Locale.ROOT);
			boolean tiff = name.endsWith(".tif") || name.endsWith(".tiff");
			Path render = tiff ? target : tmp.resolve("mosaic.tif");
			int bands = write(o, placed, size, gt, wkt, render, p);
			if (!tiff) {
				convert(render, target, gt != null, bands);
			}
			String info = size[0] + " x " + size[1] + " pixels, " + placed.size() + " of " + tiles.size() + " images" + (wkt != null ? ", " + shortCrs(wkt) : "");
			return new Result(target, size[0], size[1], bands, tiles, info);
		} finally {
			delete(tmp);
		}
	}

	/* ------------------------------------------------------- georeferenced */

	/* {geotransform, wkt, size} */
	private static Object[] georeferenced(Options o, List<Tile> tiles, Path tmp, Progress p) {
		/* The coordinate system */
		String target;
		try (GdalDataset first = Gdal.open(tiles.get(0).file.toString())) {
			if (first.projection().isBlank()) {
				throw new GdalException(tiles.get(0).file.getFileName() + " has no coordinate system (for photos without georeference choose the SIFT arrangement)");
			}
			if (o.crs.isEmpty()) {
				target = first.projection();
			} else if (GeoBatch.UTM.equals(o.crs)) {
				double[] b = first.bounds();
				try (SpatialReference s = first.spatialReference()) {
					target = GeoConvert.utmAt(s, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2);
				}
			} else {
				target = GeoConvert.definitionOf(o.crs);
			}
		}
		String wkt;
		try (SpatialReference s = SpatialReference.fromUserInput(target)) {
			wkt = s.toWkt();
		}
		/* The extent and resolution of each image in the system (virtual warp) */
		p.phase("Extent of the images", tiles.size());
		double[][] ext = new double[tiles.size()][];
		double finest = Double.MAX_VALUE;
		for (Tile t : tiles) {
			cancel(p);
			Path vrt = tmp.resolve("e" + t.index + ".vrt");
			try {
				try (GdalDataset src = Gdal.open(t.file.toString())) {
					if (src.projection().isBlank()) {
						throw new GdalException("no coordinate system");
					}
				}
				Gdal.warp(t.file.toString(), vrt.toString(), "-of", "VRT", "-t_srs", wkt);
				try (GdalDataset v = Gdal.open(vrt.toString())) {
					ext[t.index] = v.bounds();
					double[] g = v.geoTransform();
					finest = Math.min(finest, Math.min(Math.abs(g[1]), Math.abs(g[5])));
				}
			} catch (GdalException e) {
				t.placed = false;
				t.message = shortMessage(e, t);
			}
			p.step();
		}
		double px = Double.isFinite(o.pixelSize) && o.pixelSize > 0 ? o.pixelSize : finest;
		if (px == Double.MAX_VALUE) {
			throw new GdalException("No image with a georeference: " + tiles.get(0).message);
		}
		double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
		for (Tile t : tiles) {
			if (t.placed) {
				double[] e = ext[t.index];
				minX = Math.min(minX, e[0]);
				minY = Math.min(minY, e[1]);
				maxX = Math.max(maxX, e[2]);
				maxY = Math.max(maxY, e[3]);
			}
		}
		double ox = Math.floor(minX / px) * px, oy = Math.ceil(maxY / px) * px;
		/* Each image warped to the grid of the mosaic (with alpha) */
		p.phase("Warping the images", tiles.size());
		final double fpx = px;
		parallel(o.threads, tiles, t -> {
			if (!t.placed) {
				return;
			}
			cancel(p);
			double[] e = ext[t.index];
			int x0 = (int) Math.floor((e[0] - ox) / fpx + 1e-6), x1 = (int) Math.ceil((e[2] - ox) / fpx - 1e-6);
			int y0 = (int) Math.floor((oy - e[3]) / fpx + 1e-6), y1 = (int) Math.ceil((oy - e[1]) / fpx - 1e-6);
			Path w = tmp.resolve("w" + t.index + ".tif");
			try {
				Gdal.warp(t.file.toString(), w.toString(), "-of", "GTiff", "-t_srs", wkt, "-te", num(ox + x0 * fpx), num(oy - y1 * fpx), num(ox + x1 * fpx),
						num(oy - y0 * fpx), "-tr", num(fpx), num(fpx), "-r", o.resampling, "-dstalpha", "-co", "TILED=YES", "-co", "BIGTIFF=IF_SAFER", "-wo",
						"NUM_THREADS=1", "-multi");
				t.raster = w;
				describe(t);
				t.place(GeoFeatures.translation(x0, y0));
			} catch (GdalException ex) {
				t.placed = false;
				t.message = shortMessage(ex, t);
			}
			p.step();
		});
		double[] gt = { ox, px, 0, oy, 0, -px };
		return new Object[] { gt, wkt, canvas(tiles.stream().filter(t -> t.placed).toList(), gt) };
	}

	/*
	 * The canvas of the placed tiles (moves the tiles to start at 0, 0; the
	 * geotransform moves with them)
	 */
	private static int[] canvas(List<Tile> tiles, double[] gt) {
		double x0 = Double.MAX_VALUE, y0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y1 = -Double.MAX_VALUE;
		for (Tile t : tiles) {
			x0 = Math.min(x0, t.box[0]);
			y0 = Math.min(y0, t.box[1]);
			x1 = Math.max(x1, t.box[2]);
			y1 = Math.max(y1, t.box[3]);
		}
		int dx = (int) Math.floor(x0 + 1e-6), dy = (int) Math.floor(y0 + 1e-6);
		for (Tile t : tiles) {
			t.place(GeoFeatures.multiply(GeoFeatures.translation(-dx, -dy), t.toOut));
		}
		if (gt != null) {
			gt[0] += dx * gt[1];
			gt[3] += dy * gt[5];
		}
		return new int[] { (int) Math.ceil(x1 - dx - 1e-6), (int) Math.ceil(y1 - dy - 1e-6) };
	}

	/* The bands of a tile: colour bands, alpha, no data, data type */
	private static void describe(Tile t) {
		try (GdalDataset ds = Gdal.open(t.raster.toString())) {
			t.w = ds.width();
			t.h = ds.height();
			List<Integer> c = new ArrayList<>();
			for (int b = 1; b <= ds.bandCount(); b++) {
				GdalBand band = ds.band(b);
				if ("Alpha".equalsIgnoreCase(band.colorInterpretation())) {
					t.alpha = b;
				} else {
					c.add(b);
					t.byteData &= band.dataType() == GdalDataType.BYTE;
					if (t.noData == null) {
						t.noData = band.noData();
					}
				}
			}
			if (c.isEmpty()) {
				c.add(1);
			}
			t.color = c.stream().mapToInt(Integer::intValue).toArray();
		}
	}

	/* --------------------------------------------------------------- grid */

	private static int[] grid(Options o, List<Tile> tiles, Path tmp, Progress p) {
		prepare(o, tiles, tmp, p);
		int n = tiles.size();
		int cols = o.columns > 0 ? Math.min(o.columns, n) : columns("", n);
		int rows = (n + cols - 1) / cols;
		/* The step of the grid from the first tile */
		Tile first = tiles.stream().filter(t -> t.placed).findFirst().orElseThrow(() -> new GdalException("No image could be read: " + tiles.get(0).message));
		double sx = first.w * (1 - o.overlap / 100), sy = first.h * (1 - o.overlap / 100);
		double s = o.scale / 100;
		for (Tile t : tiles) {
			if (!t.placed) {
				continue;
			}
			int[] rc = cell(o.order, t.index, cols, rows);
			int r = rc[0], c = rc[1];
			t.place(GeoFeatures.multiply(GeoFeatures.scaling(s), GeoFeatures.translation(c * sx, r * sy)));
		}
		return canvas(tiles.stream().filter(t -> t.placed).toList(), null);
	}

	/** {row, column} of the i-th tile in the order (see ORDERS). */
	static int[] cell(int order, int i, int cols, int rows) {
		return switch (order) {
		case 1 -> {
			int r = i / cols;
			yield new int[] { r, r % 2 == 0 ? i % cols : cols - 1 - i % cols };
		}
		case 2 -> new int[] { i % rows, i / rows };
		case 3 -> {
			int c = i / rows;
			yield new int[] { c % 2 == 0 ? i % rows : rows - 1 - i % rows, c };
		}
		default -> new int[] { i / cols, i % cols };
		};
	}

	/*
	 * Describes the files; files without tiles (JPEG, PNG) are converted to a
	 * tiled GeoTIFF (the mosaic reads them in strips)
	 */
	private static void prepare(Options o, List<Tile> tiles, Path tmp, Progress p) {
		p.phase("Reading the images", tiles.size());
		parallel(o.threads, tiles, t -> {
			cancel(p);
			try {
				boolean tiled;
				try (GdalDataset ds = Gdal.open(t.file.toString())) {
					int[] bs = ds.band(1).blockSize();
					/* GeoTIFF (tiles or strips) or blocks of 64 rows and more; JPEG and PNG are decoded from the top */
					tiled = "GTiff".equals(ds.driverName()) || bs[1] >= 64;
				}
				if (!tiled) {
					Path c = tmp.resolve("c" + t.index + ".tif");
					Gdal.translate(t.file.toString(), c.toString(), "-of", "GTiff", "-co", "TILED=YES", "-co", "BIGTIFF=IF_SAFER");
					t.raster = c;
				}
				describe(t);
			} catch (GdalException e) {
				t.placed = false;
				t.message = shortMessage(e, t);
			}
			p.step();
		});
	}

	/* ------------------------------------------------------------ features */

	private static int[] features(Options o, List<Tile> tiles, Path tmp, Progress p) {
		prepare(o, tiles, tmp, p);
		List<Tile> ok = tiles.stream().filter(t -> t.placed).toList();
		/* The feature points of each image */
		p.phase("SIFT features", ok.size());
		parallel(o.threads, ok, t -> {
			cancel(p);
			double f = Math.min(1, (double) o.workSize / Math.max(t.w, t.h));
			int ww = Math.max(16, (int) Math.round(t.w * f)), wh = Math.max(16, (int) Math.round(t.h * f));
			float[] g = grey(t, 0, 0, t.w, t.h, ww, wh);
			normalize(g);
			t.workScale = (double) ww / t.w;
			t.keypoints = GeoFeatures.sift(g, ww, wh, o.features);
			p.step();
		});
		/* The pairs: all for few images, else the neighbours by GPS or by name */
		List<int[]> pairs = candidatePairs(ok);
		p.phase("Matching " + pairs.size() + " pairs", pairs.size());
		List<Edge> edges = java.util.Collections.synchronizedList(new ArrayList<>());
		parallel(o.threads, pairs, pr -> {
			cancel(p);
			Tile a = ok.get(pr[0]), b = ok.get(pr[1]);
			List<GeoFeatures.Match> m = GeoFeatures.match(a.keypoints, b.keypoints, 0.8);
			GeoFeatures.Model mod = GeoFeatures.ransac(m, o.model, 3, 15, 7L * pr[0] + pr[1]);
			if (mod != null && mod.inliers() >= Math.max(15, 0.1 * m.size())) {
				/* In the pixels of the images: Hs = Sb^-1 H Sa */
				double[] hs = GeoFeatures.multiply(GeoFeatures.scaling(1 / b.workScale), GeoFeatures.multiply(mod.h(), GeoFeatures.scaling(a.workScale)));
				edges.add(new Edge(pr[0], pr[1], GeoFeatures.scaled(hs), mod.inliers()));
			}
			p.step();
		});
		/* Maximum spanning tree (the strongest connections) */
		List<Edge> sorted = new ArrayList<>(edges);
		sorted.sort(Comparator.comparingInt((Edge e) -> -e.inliers));
		int n = ok.size();
		int[] parent = new int[n];
		for (int i = 0; i < n; i++) {
			parent[i] = i;
		}
		List<List<Edge>> adj = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			adj.add(new ArrayList<>());
		}
		for (Edge e : sorted) {
			int ra = find(parent, e.a), rb = find(parent, e.b);
			if (ra != rb) {
				parent[ra] = rb;
				adj.get(e.a).add(e);
				adj.get(e.b).add(e);
				ok.get(e.a).links++;
				ok.get(e.b).links++;
				ok.get(e.a).inliers += e.inliers;
				ok.get(e.b).inliers += e.inliers;
			}
		}
		/* The largest connected group; its reference is the most central image */
		int[] count = new int[n];
		for (int i = 0; i < n; i++) {
			count[find(parent, i)]++;
		}
		int root = 0;
		for (int i = 0; i < n; i++) {
			if (count[find(parent, i)] > count[find(parent, root)]) {
				root = i;
			}
		}
		int group = find(parent, root);
		int ref = centre(adj, root, n);
		double[][] t = new double[n][];
		t[ref] = GeoFeatures.identity();
		ArrayDeque<Integer> queue = new ArrayDeque<>(List.of(ref));
		while (!queue.isEmpty()) {
			int a = queue.poll();
			for (Edge e : adj.get(a)) {
				int b = e.a == a ? e.b : e.a;
				if (t[b] != null) {
					continue;
				}
				/* e.h maps e.a to e.b; T_b maps b to the reference */
				double[] hb = e.a == a ? GeoFeatures.invert(e.h) : e.h;
				if (hb == null) {
					continue;
				}
				t[b] = GeoFeatures.scaled(GeoFeatures.multiply(t[a], hb));
				queue.add(b);
			}
		}
		double s = o.scale / 100;
		double refArea = (double) ok.get(ref).w * ok.get(ref).h;
		for (int i = 0; i < n; i++) {
			Tile tile = ok.get(i);
			if (find(parent, i) != group || t[i] == null) {
				tile.placed = false;
				tile.message = n == 1 ? "" : "no overlap with the other photos found (too few matching features)";
				continue;
			}
			double[] m = GeoFeatures.multiply(GeoFeatures.scaling(s), t[i]);
			if (!plausible(m, tile.w, tile.h, refArea * s * s)) {
				tile.placed = false;
				tile.message = "the transformation is implausible (too strong perspective)";
				continue;
			}
			tile.place(m);
			tile.message = "aligned to " + tile.links + " photo(s), " + tile.inliers + " matching features";
		}
		ok.get(ref).message = n == 1 ? "" : "reference, " + ok.get(ref).message;
		return canvas(ok.stream().filter(x -> x.placed).toList(), null);
	}

	/* A connection of two photos: h maps the pixels of a to b */
	record Edge(int a, int b, double[] h, int inliers) {
		int other(int i) {
			return i == a ? b : a;
		}
	}

	private static int find(int[] p, int i) {
		while (p[i] != i) {
			p[i] = p[p[i]];
			i = p[i];
		}
		return i;
	}

	/* The node of the tree with the smallest maximum distance to the others */
	private static int centre(List<List<Edge>> adj, int start, int n) {
		int best = start, bestDepth = Integer.MAX_VALUE;
		List<Integer> nodes = new ArrayList<>();
		int[] depth = bfs(adj, start, n);
		for (int i = 0; i < n; i++) {
			if (depth[i] >= 0) {
				nodes.add(i);
			}
		}
		if (nodes.size() > 200) {
			return start;
		}
		for (int c : nodes) {
			int[] d = bfs(adj, c, n);
			int m = Arrays.stream(d).max().orElse(0);
			if (m < bestDepth) {
				bestDepth = m;
				best = c;
			}
		}
		return best;
	}

	private static int[] bfs(List<List<Edge>> adj, int start, int n) {
		int[] d = new int[n];
		Arrays.fill(d, -1);
		d[start] = 0;
		ArrayDeque<Integer> q = new ArrayDeque<>(List.of(start));
		while (!q.isEmpty()) {
			int a = q.poll();
			for (Edge e : adj.get(a)) {
				int b = e.other(a);
				if (d[b] < 0) {
					d[b] = d[a] + 1;
					q.add(b);
				}
			}
		}
		return d;
	}

	/* Convex, positive and a sensible size */
	private static boolean plausible(double[] m, int w, int h, double refArea) {
		double[][] c = { { 0, 0 }, { w, 0 }, { w, h }, { 0, h } };
		double[][] q = new double[4][];
		for (int i = 0; i < 4; i++) {
			double den = m[6] * c[i][0] + m[7] * c[i][1] + m[8];
			if (den <= 0) {
				return false;
			}
			q[i] = GeoFeatures.apply(m, c[i][0], c[i][1]);
		}
		double area = 0;
		int sign = 0;
		for (int i = 0; i < 4; i++) {
			double[] a = q[i], b = q[(i + 1) % 4], d = q[(i + 2) % 4];
			double cross = (b[0] - a[0]) * (d[1] - b[1]) - (b[1] - a[1]) * (d[0] - b[0]);
			int sg = cross > 0 ? 1 : -1;
			if (sign != 0 && sg != sign) {
				return false;
			}
			sign = sg;
			area += a[0] * b[1] - b[0] * a[1];
		}
		area = Math.abs(area) / 2;
		return area > refArea / 20 && area < refArea * 20;
	}

	private static List<int[]> candidatePairs(List<Tile> ok) {
		int n = ok.size();
		List<int[]> pairs = new ArrayList<>();
		if (n <= 30) {
			for (int i = 0; i < n; i++) {
				for (int j = i + 1; j < n; j++) {
					pairs.add(new int[] { i, j });
				}
			}
			return pairs;
		}
		/* GPS of the photos (drone): the 8 nearest */
		double[][] pos = new double[n][];
		boolean gps = true;
		for (int i = 0; i < n && gps; i++) {
			try {
				Map<String, String> m = CameraModel.readMetadata(ok.get(i).file);
				double lon = Double.parseDouble(m.getOrDefault("lon", "NaN")), lat = Double.parseDouble(m.getOrDefault("lat", "NaN"));
				gps = Double.isFinite(lon) && Double.isFinite(lat);
				pos[i] = new double[] { lon * Math.cos(Math.toRadians(lat)), lat };
			} catch (IOException | RuntimeException e) {
				gps = false;
			}
		}
		java.util.Set<Long> seen = new java.util.HashSet<>();
		for (int i = 0; i < n; i++) {
			List<Integer> near = new ArrayList<>();
			if (gps) {
				final int fi = i;
				Integer[] idx = new Integer[n];
				for (int j = 0; j < n; j++) {
					idx[j] = j;
				}
				Arrays.sort(idx, Comparator.comparingDouble(j -> Math.hypot(pos[j][0] - pos[fi][0], pos[j][1] - pos[fi][1])));
				for (int k = 1; k <= Math.min(8, n - 1); k++) {
					near.add(idx[k]);
				}
			} else {
				/* The order of the names (a flight or a panorama) */
				for (int j = Math.max(0, i - 4); j <= Math.min(n - 1, i + 4); j++) {
					if (j != i) {
						near.add(j);
					}
				}
			}
			for (int j : near) {
				int a = Math.min(i, j), b = Math.max(i, j);
				if (seen.add((long) a * n + b)) {
					pairs.add(new int[] { a, b });
				}
			}
		}
		return pairs;
	}

	/* ----------------------------------------------------- alignment (shift) */

	/*
	 * Shifts of georeferenced or grid tiles from their overlaps (SIFT or phase
	 * correlation), adjusted together by least squares
	 */
	private static void align(Options o, List<Tile> tiles, Progress p) {
		record Pair(int i, int j, double dx, double dy, double weight) {
		}
		List<int[]> cand = new ArrayList<>();
		for (int i = 0; i < tiles.size(); i++) {
			for (int j = i + 1; j < tiles.size(); j++) {
				double[] r = intersection(tiles.get(i).box, tiles.get(j).box);
				if (r != null && r[2] - r[0] >= 32 && r[3] - r[1] >= 32) {
					cand.add(new int[] { i, j });
				}
			}
		}
		p.phase("Aligning " + cand.size() + " overlaps", cand.size());
		List<Pair> pairs = java.util.Collections.synchronizedList(new ArrayList<>());
		parallel(o.threads, cand, c -> {
			cancel(p);
			Tile a = tiles.get(c[0]), b = tiles.get(c[1]);
			double[] r = intersection(a.box, b.box);
			double rw = r[2] - r[0], rh = r[3] - r[1];
			double[] d = null;
			double weight = 0;
			if (o.alignment == ALIGN_PHASE) {
				/* A centred square, a power of 2 */
				double side = Math.min(rw, rh);
				int n = Integer.highestOneBit((int) Math.min(512, side));
				if (n >= 32) {
					double cx = (r[0] + r[2]) / 2, cy = (r[1] + r[3]) / 2;
					double[] sq = { cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2 };
					float[] ga = region(a, sq, n, n), gb = region(b, sq, n, n);
					double[] pc = GeoFeatures.phaseCorrelation(ga, gb, n);
					if (pc != null && pc[2] >= 0.3) {
						double f = n / side;
						d = new double[] { pc[0] / f, pc[1] / f };
						weight = pc[2] * 100;
					}
				}
			} else {
				double f = Math.min(1, o.workSize / Math.max(rw, rh));
				int ww = Math.max(32, (int) Math.round(rw * f)), wh = Math.max(32, (int) Math.round(rh * f));
				float[] ga = region(a, r, ww, wh), gb = region(b, r, ww, wh);
				normalize(ga);
				normalize(gb);
				List<GeoFeatures.Keypoint> ka = GeoFeatures.sift(ga, ww, wh, o.features), kb = GeoFeatures.sift(gb, ww, wh, o.features);
				GeoFeatures.Model m = GeoFeatures.ransac(GeoFeatures.match(ka, kb, 0.8), GeoFeatures.SHIFT, 2.5, 8, 31L * c[0] + c[1]);
				if (m != null) {
					double fx = ww / rw, fy = wh / rh;
					d = new double[] { m.h()[2] / fx, m.h()[5] / fy };
					weight = m.inliers();
				}
			}
			/* Not more than half of the overlap */
			if (d != null && Math.abs(d[0]) < rw / 2 && Math.abs(d[1]) < rh / 2) {
				/* A point at q in a is at q + d in b: b moves by -d */
				pairs.add(new Pair(c[0], c[1], -d[0], -d[1], weight));
			}
			p.step();
		});
		if (pairs.isEmpty()) {
			for (Tile t : tiles) {
				t.message = "no overlap could be aligned";
			}
			return;
		}
		/* Least squares of s_j - s_i = d (twice: without the pairs that disagree) */
		List<Pair> use = new ArrayList<>(pairs);
		double[][] s = null;
		for (int pass = 0; pass < 2; pass++) {
			s = solveShifts(tiles.size(), use.stream().map(q -> new double[] { q.i, q.j, q.dx, q.dy, q.weight }).toList());
			if (pass == 0) {
				final double[][] fs = s;
				List<Pair> keep = use.stream().filter(q -> Math.hypot(fs[q.j][0] - fs[q.i][0] - q.dx, fs[q.j][1] - fs[q.i][1] - q.dy) < 3).toList();
				if (keep.size() == use.size() || keep.isEmpty()) {
					break;
				}
				use = new ArrayList<>(keep);
			}
		}
		for (Pair q : use) {
			tiles.get(q.i).links++;
			tiles.get(q.j).links++;
			tiles.get(q.i).inliers += (int) q.weight;
			tiles.get(q.j).inliers += (int) q.weight;
		}
		for (int i = 0; i < tiles.size(); i++) {
			Tile t = tiles.get(i);
			t.place(GeoFeatures.multiply(GeoFeatures.translation(s[i][0], s[i][1]), t.toOut));
			t.message = t.links == 0 ? "not aligned (no matching overlap)"
					: String.format(Locale.ROOT, "shifted by %.1f, %.1f pixels (%d overlaps)", s[i][0], s[i][1], t.links);
		}
	}

	/* Rows {i, j, dx, dy, weight}: the shifts (mean 0, weak pull to 0) */
	static double[][] solveShifts(int n, List<double[]> rows) {
		double[][] a = new double[n][n];
		double[] bx = new double[n], by = new double[n];
		double mean = rows.stream().mapToDouble(r -> r[4]).average().orElse(1);
		for (int i = 0; i < n; i++) {
			a[i][i] += 1e-3 * mean;
		}
		for (double[] r : rows) {
			int i = (int) r[0], j = (int) r[1];
			double w = r[4];
			a[i][i] += w;
			a[j][j] += w;
			a[i][j] -= w;
			a[j][i] -= w;
			bx[j] += w * r[2];
			bx[i] -= w * r[2];
			by[j] += w * r[3];
			by[i] -= w * r[3];
		}
		double[] sx = GeoFeatures.solve(a, bx), sy = GeoFeatures.solve(a, by);
		double[][] s = new double[n][2];
		if (sx == null || sy == null) {
			return s;
		}
		double mx = Arrays.stream(sx).average().orElse(0), my = Arrays.stream(sy).average().orElse(0);
		for (int i = 0; i < n; i++) {
			s[i][0] = sx[i] - mx;
			s[i][1] = sy[i] - my;
		}
		return s;
	}

	private static double[] intersection(double[] a, double[] b) {
		double x0 = Math.max(a[0], b[0]), y0 = Math.max(a[1], b[1]), x1 = Math.min(a[2], b[2]), y1 = Math.min(a[3], b[3]);
		return x1 > x0 && y1 > y0 ? new double[] { x0, y0, x1, y1 } : null;
	}

	/* The grey values of a tile in a rectangle of the mosaic (shift and scale only) */
	private static float[] region(Tile t, double[] r, int bw, int bh) {
		double[] a = GeoFeatures.apply(t.toSrc, r[0], r[1]), b = GeoFeatures.apply(t.toSrc, r[2], r[3]);
		int x0 = (int) Math.max(0, Math.floor(Math.min(a[0], b[0]))), y0 = (int) Math.max(0, Math.floor(Math.min(a[1], b[1])));
		int x1 = (int) Math.min(t.w, Math.ceil(Math.max(a[0], b[0]))), y1 = (int) Math.min(t.h, Math.ceil(Math.max(a[1], b[1])));
		if (x1 <= x0 || y1 <= y0) {
			float[] f = new float[bw * bh];
			Arrays.fill(f, Float.NaN);
			return f;
		}
		return grey(t, x0, y0, x1 - x0, y1 - y0, bw, bh);
	}

	/* The mean of the colour bands (NaN: no data), read at bw x bh */
	private static float[] grey(Tile t, int x, int y, int w, int h, int bw, int bh) {
		try (GdalDataset ds = Gdal.open(t.raster.toString())) {
			float[] g = new float[bw * bh];
			int nb = Math.min(3, t.color.length);
			for (int k = 0; k < nb; k++) {
				float[] v = ds.band(t.color[k]).readFloats(x, y, w, h, bw, bh);
				for (int i = 0; i < g.length; i++) {
					g[i] += v[i] / nb;
				}
			}
			mask(t, ds, x, y, w, h, bw, bh, g);
			return g;
		}
	}

	private static void mask(Tile t, GdalDataset ds, int x, int y, int w, int h, int bw, int bh, float[] g) {
		float[] al = t.alpha > 0 ? ds.band(t.alpha).readFloats(x, y, w, h, bw, bh) : null;
		float nd = t.noData != null ? t.noData.floatValue() : Float.NaN;
		for (int i = 0; i < g.length; i++) {
			if (al != null && al[i] <= 0 || t.noData != null && g[i] == nd) {
				g[i] = Float.NaN;
			}
		}
	}

	/* To 0..1 (0.5 and 99.5 percentiles of the valid values) */
	static void normalize(float[] g) {
		float[] v = new float[Math.min(g.length, 200000)];
		int n = 0, step = Math.max(1, g.length / v.length);
		for (int i = 0; i < g.length && n < v.length; i += step) {
			if (Float.isFinite(g[i])) {
				v[n++] = g[i];
			}
		}
		if (n == 0) {
			return;
		}
		Arrays.sort(v, 0, n);
		float lo = v[(int) (0.005 * (n - 1))], hi = v[(int) (0.995 * (n - 1))];
		float s = hi > lo ? 1 / (hi - lo) : 1;
		for (int i = 0; i < g.length; i++) {
			if (Float.isFinite(g[i])) {
				g[i] = Math.max(0, Math.min(1, (g[i] - lo) * s));
			}
		}
	}

	/* ------------------------------------------------- weights and gains */

	private static void thumbnails(Options o, List<Tile> tiles, Progress p) {
		p.phase("Weights of the overlaps", tiles.size());
		parallel(o.threads, tiles, t -> {
			cancel(p);
			t.ts = Math.min(1, 400.0 / Math.max(t.w, t.h));
			t.tw = Math.max(2, (int) Math.round(t.w * t.ts));
			t.th = Math.max(2, (int) Math.round(t.h * t.ts));
			t.ts = (double) t.tw / t.w;
			t.grey = grey(t, 0, 0, t.w, t.h, t.tw, t.th);
			boolean[] valid = new boolean[t.grey.length];
			for (int i = 0; i < valid.length; i++) {
				valid[i] = Float.isFinite(t.grey[i]);
			}
			float[] d = GeoFeatures.distance(valid, t.tw, t.th);
			float max = 0;
			for (float v : d) {
				max = Math.max(max, v);
			}
			for (int i = 0; i < d.length; i++) {
				d[i] = max > 0 ? d[i] / max : 0;
			}
			t.weight = d;
			p.step();
		});
	}

	/*
	 * A factor for each image so that the overlaps have the same mean brightness
	 * (least squares with a pull to 1)
	 */
	private static void gains(List<Tile> tiles) {
		int n = tiles.size();
		double total = 0;
		int cnt = 0;
		for (Tile t : tiles) {
			for (float v : t.grey) {
				if (Float.isFinite(v)) {
					total += v;
					cnt++;
				}
			}
		}
		double scale = cnt > 0 && total != 0 ? cnt / total : 1;
		List<double[]> stats = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			for (int j = i + 1; j < n; j++) {
				Tile ti = tiles.get(i), tj = tiles.get(j);
				double[] r = intersection(ti.box, tj.box);
				if (r == null) {
					continue;
				}
				double step = Math.max(1, Math.max(r[2] - r[0], r[3] - r[1]) / 100);
				double si = 0, sj = 0;
				int c = 0;
				for (double y = r[1] + step / 2; y < r[3]; y += step) {
					for (double x = r[0] + step / 2; x < r[2]; x += step) {
						float vi = thumb(ti, ti.grey, x, y), vj = thumb(tj, tj.grey, x, y);
						if (Float.isFinite(vi) && Float.isFinite(vj)) {
							si += vi;
							sj += vj;
							c++;
						}
					}
				}
				if (c >= 20) {
					stats.add(new double[] { i, j, c, si / c * scale, sj / c * scale });
				}
			}
		}
		double[] g = solveGains(n, stats);
		for (int i = 0; i < n; i++) {
			tiles.get(i).gain = g[i];
		}
	}

	/**
	 * Gains from the overlaps {i, j, count, mean of i, mean of j} (means near 1):
	 * least squares of g_i mean_i = g_j mean_j with a weak pull to 1.
	 */
	static double[] solveGains(int n, List<double[]> stats) {
		double sn = 0.08, sg = 0.5;
		double[][] a = new double[n][n];
		double[] b = new double[n];
		double[] g = new double[n];
		Arrays.fill(g, 1);
		if (stats.isEmpty()) {
			return g;
		}
		for (double[] st : stats) {
			int i = (int) st[0], j = (int) st[1];
			double c = st[2], iij = st[3], iji = st[4];
			a[i][i] += c * (iij * iij / (sn * sn) + 1 / (sg * sg));
			a[j][j] += c * (iji * iji / (sn * sn) + 1 / (sg * sg));
			a[i][j] -= c * iij * iji / (sn * sn);
			a[j][i] -= c * iij * iji / (sn * sn);
			b[i] += c / (sg * sg);
			b[j] += c / (sg * sg);
		}
		for (int i = 0; i < n; i++) {
			if (a[i][i] == 0) {
				a[i][i] = 1;
				b[i] = 1;
			}
		}
		double[] s = GeoFeatures.solve(a, b);
		if (s != null) {
			for (int i = 0; i < n; i++) {
				g[i] = Double.isFinite(s[i]) && s[i] > 0.2 && s[i] < 5 ? s[i] : 1;
			}
		}
		return g;
	}

	/* The nearest thumbnail value at a mosaic position (NaN outside) */
	private static float thumb(Tile t, float[] v, double x, double y) {
		double[] s = GeoFeatures.apply(t.toSrc, x, y);
		int tx = (int) Math.floor(s[0] * t.ts), ty = (int) Math.floor(s[1] * t.ts);
		if (tx < 0 || ty < 0 || tx >= t.tw || ty >= t.th) {
			return Float.NaN;
		}
		return v[ty * t.tw + tx];
	}

	/* Bilinear weight (0 outside) */
	private static float weightAt(Tile t, double sx, double sy) {
		double x = sx * t.ts - 0.5, y = sy * t.ts - 0.5;
		int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
		double fx = x - x0, fy = y - y0;
		double s = 0;
		for (int dy = 0; dy <= 1; dy++) {
			int yy = Math.max(0, Math.min(t.th - 1, y0 + dy));
			for (int dx = 0; dx <= 1; dx++) {
				int xx = Math.max(0, Math.min(t.tw - 1, x0 + dx));
				s += t.weight[yy * t.tw + xx] * (dx == 0 ? 1 - fx : fx) * (dy == 0 ? 1 - fy : fy);
			}
		}
		return (float) s;
	}

	/* ---------------------------------------------------------------- write */

	private static final int STRIP = 256;

	/* Renders the mosaic in strips (in parallel), returns the number of bands */
	private static int write(Options o, List<Tile> tiles, int[] size, double[] gt, String wkt, Path out, Progress p) throws IOException {
		int W = size[0], H = size[1];
		int bands = tiles.get(0).color.length;
		boolean bytes = tiles.stream().allMatch(t -> t.byteData);
		boolean alpha = bytes;
		Files.deleteIfExists(out);
		List<String> co = new ArrayList<>(List.of("COMPRESS=DEFLATE", "TILED=YES", "BIGTIFF=IF_SAFER"));
		if (bytes && bands == 3) {
			co.add("PHOTOMETRIC=RGB");
		}
		if (alpha) {
			co.add("ALPHA=YES");
		}
		int strips = (H + STRIP - 1) / STRIP;
		p.phase("Writing the mosaic (" + W + " x " + H + ")", strips);
		try (GdalDataset ds = Gdal.create(out.toString(), "GTiff", W, H, bands + (alpha ? 1 : 0), bytes ? GdalDataType.BYTE : GdalDataType.FLOAT32,
				co.toArray(String[]::new))) {
			if (gt != null) {
				ds.setGeoTransform(gt);
				ds.setProjection(wkt);
			}
			if (!bytes) {
				for (int b = 1; b <= bands; b++) {
					ds.band(b).setNoData(Double.NaN);
				}
			}
			ExecutorService ex = Executors.newFixedThreadPool(o.threads);
			Semaphore window = new Semaphore(o.threads * 2);
			try {
				List<Future<float[][]>> futures = new ArrayList<>();
				for (int s = 0; s < strips; s++) {
					final int y0 = s * STRIP, sh = Math.min(STRIP, H - y0);
					futures.add(ex.submit(() -> {
						window.acquire();
						if (p.cancelled()) {
							return null;
						}
						return strip(o, tiles, W, y0, sh, bands);
					}));
				}
				for (int s = 0; s < strips; s++) {
					float[][] r;
					try {
						r = futures.get(s).get();
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new CancelledException();
					} catch (ExecutionException e) {
						throw e.getCause() instanceof RuntimeException re ? re : new GdalException(String.valueOf(e.getCause()));
					} finally {
						window.release();
					}
					cancel(p);
					int y0 = s * STRIP, sh = Math.min(STRIP, H - y0);
					for (int b = 0; b < bands; b++) {
						if (bytes) {
							byte[] v = new byte[W * sh];
							for (int i = 0; i < v.length; i++) {
								float f = r[b][i];
								v[i] = (byte) (Float.isFinite(f) ? Math.max(0, Math.min(255, Math.round(f))) : 0);
							}
							ds.band(b + 1).write(0, y0, W, sh, v);
						} else {
							ds.band(b + 1).write(0, y0, W, sh, r[b]);
						}
					}
					if (alpha) {
						byte[] v = new byte[W * sh];
						for (int i = 0; i < v.length; i++) {
							v[i] = (byte) (Float.isFinite(r[0][i]) ? 255 : 0);
						}
						ds.band(bands + 1).write(0, y0, W, sh, v);
					}
					p.step();
				}
			} finally {
				ex.shutdownNow();
			}
			if ((long) W * H > 4_000_000L) {
				ds.buildOverviews("AVERAGE", GeoOverviews.factors(W, H), null);
			}
		}
		return bands + (alpha ? 1 : 0);
	}

	/* One strip of the mosaic: the bands (NaN: no image) */
	private static float[][] strip(Options o, List<Tile> tiles, int W, int y0, int sh, int bands) {
		int n = W * sh;
		float[][] acc = new float[bands][n];
		float[] wsum = new float[n];
		for (Tile t : tiles) {
			if (t.box[3] <= y0 || t.box[1] >= y0 + sh) {
				continue;
			}
			int ox0 = (int) Math.max(0, Math.floor(t.box[0])), ox1 = (int) Math.min(W, Math.ceil(t.box[2]));
			if (ox1 <= ox0) {
				continue;
			}
			/* The source window of this part of the strip */
			double sx0 = Double.MAX_VALUE, sy0 = Double.MAX_VALUE, sx1 = -Double.MAX_VALUE, sy1 = -Double.MAX_VALUE;
			int oy0 = (int) Math.max(y0, Math.floor(t.box[1])), oy1 = (int) Math.min(y0 + sh, Math.ceil(t.box[3]));
			for (double[] c : new double[][] { { ox0, oy0 }, { ox1, oy0 }, { ox0, oy1 }, { ox1, oy1 } }) {
				double[] s = GeoFeatures.apply(t.toSrc, c[0], c[1]);
				sx0 = Math.min(sx0, s[0]);
				sy0 = Math.min(sy0, s[1]);
				sx1 = Math.max(sx1, s[0]);
				sy1 = Math.max(sy1, s[1]);
			}
			int rx0 = (int) Math.max(0, Math.floor(sx0) - 2), ry0 = (int) Math.max(0, Math.floor(sy0) - 2);
			int rx1 = (int) Math.min(t.w, Math.ceil(sx1) + 2), ry1 = (int) Math.min(t.h, Math.ceil(sy1) + 2);
			if (rx1 <= rx0 || ry1 <= ry0) {
				continue;
			}
			int rw = rx1 - rx0, rh = ry1 - ry0;
			float[][] src = new float[bands][];
			boolean[] valid = new boolean[rw * rh];
			try (GdalDataset ds = Gdal.open(t.raster.toString())) {
				for (int b = 0; b < bands; b++) {
					int band = t.color[Math.min(b, t.color.length - 1)];
					if (b > 0 && band == t.color[Math.min(b - 1, t.color.length - 1)]) {
						src[b] = src[b - 1];
					} else {
						src[b] = ds.band(band).readFloats(rx0, ry0, rw, rh);
					}
				}
				float[] al = t.alpha > 0 ? ds.band(t.alpha).readFloats(rx0, ry0, rw, rh) : null;
				float nd = t.noData != null ? t.noData.floatValue() : Float.NaN;
				for (int i = 0; i < valid.length; i++) {
					float v = src[0][i];
					valid[i] = Float.isFinite(v) && (al == null || al[i] > 0) && (t.noData == null || v != nd);
				}
			}
			float gain = (float) t.gain;
			for (int y = oy0; y < oy1; y++) {
				for (int x = ox0; x < ox1; x++) {
					double[] s = GeoFeatures.apply(t.toSrc, x + 0.5, y + 0.5);
					double fx = s[0] - 0.5 - rx0, fy = s[1] - 0.5 - ry0;
					if (fx < -0.5 || fy < -0.5 || fx > rw - 0.5 || fy > rh - 0.5) {
						continue;
					}
					int x0 = (int) Math.floor(fx), yy0 = (int) Math.floor(fy);
					double ax = fx - x0, ay = fy - yy0;
					/* Bilinear of the valid neighbours */
					double ws = 0;
					double[] v = new double[bands];
					for (int dy = 0; dy <= 1; dy++) {
						int yy = yy0 + dy;
						if (yy < 0 || yy >= rh) {
							continue;
						}
						for (int dx = 0; dx <= 1; dx++) {
							int xx = x0 + dx;
							if (xx < 0 || xx >= rw || !valid[yy * rw + xx]) {
								continue;
							}
							double wgt = (dx == 0 ? 1 - ax : ax) * (dy == 0 ? 1 - ay : ay);
							if (wgt <= 0) {
								continue;
							}
							ws += wgt;
							for (int b = 0; b < bands; b++) {
								v[b] += wgt * src[b][yy * rw + xx];
							}
						}
					}
					if (ws < 0.25) {
						continue;
					}
					int i = (y - y0) * W + x;
					float w = Math.max(1e-4f, weightAt(t, s[0], s[1]));
					switch (o.blending) {
					case CENTRE -> {
						if (w > wsum[i]) {
							wsum[i] = w;
							for (int b = 0; b < bands; b++) {
								acc[b][i] = (float) (v[b] / ws) * gain;
							}
						}
					}
					case FIRST -> {
						if (wsum[i] == 0) {
							wsum[i] = 1;
							for (int b = 0; b < bands; b++) {
								acc[b][i] = (float) (v[b] / ws) * gain;
							}
						}
					}
					case LAST -> {
						wsum[i] = 1;
						for (int b = 0; b < bands; b++) {
							acc[b][i] = (float) (v[b] / ws) * gain;
						}
					}
					default -> {
						wsum[i] += w;
						for (int b = 0; b < bands; b++) {
							acc[b][i] += (float) (v[b] / ws) * gain * w;
						}
					}
					}
				}
			}
		}
		for (int i = 0; i < n; i++) {
			if (wsum[i] == 0) {
				for (int b = 0; b < bands; b++) {
					acc[b][i] = Float.NaN;
				}
			} else if (o.blending == FEATHER) {
				for (int b = 0; b < bands; b++) {
					acc[b][i] /= wsum[i];
				}
			}
		}
		return acc;
	}

	/* PNG or JPEG (world file if georeferenced) */
	private static void convert(Path tif, Path target, boolean geo, int bands) throws IOException {
		Files.deleteIfExists(target);
		String n = target.getFileName().toString().toLowerCase(Locale.ROOT);
		boolean png = n.endsWith(".png");
		List<String> opts = new ArrayList<>(List.of("-of", png ? "PNG" : "JPEG"));
		try (GdalDataset ds = Gdal.open(tif.toString())) {
			boolean bytes = ds.band(1).dataType() == GdalDataType.BYTE;
			if (!bytes) {
				opts.addAll(List.of("-ot", "Byte", "-scale"));
			}
			int colour = ds.bandCount() - (bytes ? 1 : 0);
			if (!png || colour > 3) {
				/* JPEG: no alpha; at most 3 bands */
				for (int b = 1; b <= Math.min(3, colour); b++) {
					opts.addAll(List.of("-b", Integer.toString(b)));
				}
				if (png && bytes) {
					opts.addAll(List.of("-b", Integer.toString(ds.bandCount())));
				}
			}
		}
		if (!png) {
			opts.addAll(List.of("-co", "QUALITY=92"));
		}
		if (geo) {
			opts.addAll(List.of("-co", "WORLDFILE=YES"));
		}
		Gdal.translate(tif.toString(), target.toString(), opts.toArray(String[]::new));
	}

	/* --------------------------------------------------------------- report */

	private static void report(Options o, Result r, double seconds) {
		ResultsTable rt = new ResultsTable();
		for (Tile t : r.tiles) {
			rt.incrementCounter();
			Path rel = o.input.relativize(t.file);
			rt.addValue("File", rel.toString());
			rt.addValue("Status", t.placed ? "placed" : "not placed");
			if (t.placed) {
				rt.addValue("X", String.format(Locale.ROOT, "%.1f", t.box[0]));
				rt.addValue("Y", String.format(Locale.ROOT, "%.1f", t.box[1]));
				rt.addValue("Width", String.format(Locale.ROOT, "%.0f", t.box[2] - t.box[0]));
				rt.addValue("Height", String.format(Locale.ROOT, "%.0f", t.box[3] - t.box[1]));
				rt.addValue("Gain", String.format(Locale.ROOT, "%.3f", t.gain));
			} else {
				for (String c : new String[] { "X", "Y", "Width", "Height", "Gain" }) {
					rt.addValue(c, "");
				}
			}
			rt.addValue("Message", t.message);
		}
		String name = ARRANGEMENTS[o.arrangement].replaceFirst(" \\(.*", "");
		GeoTable.show(rt, "Mosaic: " + name.replace("By the ", "").replace("By ", ""));
		System.out.println(TITLE + ": " + r.info + ", " + String.format(Locale.ROOT, "%.1f", seconds) + " s -> " + r.file
				+ (o.open && (double) r.width * r.height > 1e8 ? " (large: open it with Open a Large Raster)" : ""));
	}

	/* ---------------------------------------------------------------- utils */

	private static <T> void parallel(int threads, List<T> items, java.util.function.Consumer<T> work) {
		if (items.isEmpty()) {
			return;
		}
		ExecutorService ex = Executors.newFixedThreadPool(Math.min(threads, items.size()));
		try {
			List<Future<?>> fs = new ArrayList<>();
			for (T it : items) {
				fs.add(ex.submit(() -> work.accept(it)));
			}
			for (Future<?> f : fs) {
				try {
					f.get();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new CancelledException();
				} catch (ExecutionException e) {
					if (e.getCause() instanceof RuntimeException re) {
						throw re;
					}
					throw new GdalException(String.valueOf(e.getCause()));
				}
			}
		} finally {
			ex.shutdownNow();
		}
	}

	private static String shortMessage(Exception e, Tile t) {
		String m = e.getMessage() == null ? e.toString() : e.getMessage();
		return m.replace(t.file.toString(), t.file.getFileName().toString());
	}

	private static String shortCrs(String wkt) {
		try (SpatialReference s = SpatialReference.fromWkt(wkt)) {
			String a = s.authority();
			return a != null && !a.isBlank() ? a : s.name();
		} catch (GdalException e) {
			return "";
		}
	}

	private static String num(double v) {
		return Double.toString(v);
	}

	private static double min(double[] v) {
		return Arrays.stream(v).min().orElse(0);
	}

	private static double max(double[] v) {
		return Arrays.stream(v).max().orElse(0);
	}

	private static void delete(Path dir) {
		try (var s = Files.walk(dir)) {
			s.sorted(Comparator.reverseOrder()).forEach(f -> {
				try {
					Files.deleteIfExists(f);
				} catch (IOException e) {
					f.toFile().deleteOnExit();
				}
			});
		} catch (IOException e) {
			/* Temporary */
		}
	}
}
