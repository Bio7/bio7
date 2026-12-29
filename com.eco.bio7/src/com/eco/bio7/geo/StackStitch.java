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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import ij.CompositeImage;
import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.WindowManager;
import ij.measure.ResultsTable;
import ij.process.ColorProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;

/**
 * Stitches tiles that are images, stacks or hyperstacks (e.g., microscopy):
 * placed in a grid or by SIFT feature points, aligned on a reference (a channel,
 * the maximum projection of the slices, once or for each frame) with phase
 * correlation or SIFT and a least squares adjustment of the shifts; the shifts
 * apply to all channels, slices and frames, the overlaps are blended.
 */
public final class StackStitch {

	static final String TITLE = "Stitch Tiles";

	static final int OPEN = 0, FOLDER = 1;
	static final String[] SOURCES = { "Open images (in the order of their titles)", "Files of a folder (in the order of their names)" };
	static final int GRID = 0, FREE = 1;
	static final String[] ARRANGEMENTS = { "Grid (columns, overlap)", "Unknown positions (SIFT finds the overlaps)" };
	static final int PHASE = 0, SIFT = 1, NONE = 2;
	static final String[] ALIGNMENTS = { "Phase correlation (shift)", "SIFT features (shift)", "None (the grid as it is)" };
	static final int MIP = 0, MIDDLE = 1;
	static final String[] REFERENCES = { "Maximum projection of the slices", "Middle slice" };
	static final String[] FRAMES = { "Align once (first frame)", "Align each frame (drift)" };

	/** The settings of a stitching. */
	record Options(int arrangement, int columns, int order, double overlap, int alignment, int channel, int reference, boolean perFrame, double maxShift,
			int blending, boolean gain, boolean subpixel, int workSize, int features, int threads, boolean alignZ, int maxZ) {
	}

	/** A tile: its image and positions (for each frame: x, y of the top left and z of the first slice in the result). */
	static final class Tile {
		final ImagePlus imp;
		final String name;
		final int w, h;
		double[][] pos;
		boolean placed = true;
		int links;
		double[] gain;
		String message = "", zMessage = "";

		Tile(ImagePlus imp, String name) {
			this.imp = imp;
			this.name = name;
			this.w = imp.getWidth();
			this.h = imp.getHeight();
		}
	}

	/** The result: the stitched image and the tiles. */
	record Result(ImagePlus imp, List<Tile> tiles, String info) {
	}

	private StackStitch() {
	}

	/* ---------------------------------------------------------------- dialog */

	/** The dialog, then the stitching as a job. */
	public static void open(Shell shell) {
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE,
				"Stitches tiles (images, stacks or hyperstacks with the same channels, slices and frames) to one image: in a grid or by SIFT feature points;"
						+ " aligned on a reference and the shifts applied to all channels, slices and frames; the overlaps blended. The positions are a sheet of the Table view.",
				"Start");
		int src = d.choice("Tiles:", SOURCES, 0, null);
		int input = d.text("Input folder:", "", "Files: the folder with the tiles");
		d.button(input, "Browse...", "Chooses the input folder", t -> folder(shell, t));
		int files = d.text("Files:", "*.tif;*.tiff", "Files: patterns of the file names, separated by ; (the order of the names is the order of the grid)");
		int arr = d.choice("Arrangement:", ARRANGEMENTS, 0, null);
		int cols = d.text("Columns:", "", "Grid: the number of columns; empty: a square grid");
		int order = d.choice("Order:", GeoMosaic.ORDERS, 0, "Grid: the order of the tiles in the grid");
		int ov = d.text("Overlap (%):", "10", "Grid: the overlap of neighbouring tiles in percent of the tile size");
		int align = d.choice("Alignment:", ALIGNMENTS, 0, "Grid: corrects the positions with the overlaps (unknown positions always use SIFT)");
		int shift = d.text("Max. correction (%):", "20", "The largest correction of a grid position in percent of the tile size");
		int ch = d.text("Reference channel:", "1", "The channel used for the alignment (RGB: the mean of the colours)");
		int ref = d.choice("Reference slices:", REFERENCES, 0, "Stacks: the slices used for the alignment");
		int frames = d.choice("Frames:", FRAMES, 0, "Time series: one alignment for all frames or one for each frame (drift)");
		int z = d.check("Align in z (3D shift of the stacks)", false,
				"Stacks: also finds the depth offset of the tiles (focus drift, uneven samples) from the slices in the overlaps; the result has the slices of all tiles");
		int maxz = d.text("Max. z shift (slices):", "10", "Align in z: the largest depth offset of neighbouring tiles in slices");
		int blend = d.choice("Overlaps:", GeoMosaic.BLENDING, 0, null);
		int gain = d.check("Balance the brightness (gain of each tile and channel)", false, "Changes the intensities: off for quantitative measurements");
		int sub = d.check("Sub-pixel positions (interpolated)", false, "Off: the tiles are shifted by whole pixels (the values are not interpolated)");
		int work = d.text("Feature image size:", "1500", "SIFT: the longest side (pixels) of the images in which the features are found");
		int feat = d.text("Features per image:", "3000", "SIFT: the maximum number of feature points per image");
		int threads = d.text("Parallel threads:", Integer.toString(Math.max(1, Runtime.getRuntime().availableProcessors() - 1)), "The number of cores used");
		d.onChange(x -> {
			int s = Math.max(0, Arrays.asList(SOURCES).indexOf(x.live(src)));
			int a = Math.max(0, Arrays.asList(ARRANGEMENTS).indexOf(x.live(arr)));
			int al = Math.max(0, Arrays.asList(ALIGNMENTS).indexOf(x.live(align)));
			x.enable(input, s == FOLDER);
			x.enable(files, s == FOLDER);
			x.enable(cols, a == GRID);
			x.enable(order, a == GRID);
			x.enable(ov, a == GRID);
			x.enable(align, a == GRID);
			x.enable(shift, a == GRID && al != NONE);
			x.enable(work, a == FREE || al == SIFT);
			x.enable(feat, a == FREE || al == SIFT);
			boolean zOn = Boolean.parseBoolean(x.live(z));
			x.enable(maxz, zOn);
			int n;
			String what = "";
			if (s == OPEN) {
				List<ImagePlus> open = openImages();
				n = open.size();
				what = n > 0 ? describe(open.get(0)) : "";
				if (n > 0 && !consistent(open)) {
					x.setStatus("The open images differ in channels, slices, frames or type.");
					return;
				}
			} else {
				String in = x.live(input).trim();
				if (in.isEmpty() || !Files.isDirectory(Path.of(in))) {
					x.setStatus(in.isEmpty() ? "Please choose the input folder." : "The input folder does not exist.");
					return;
				}
				n = GeoBatch.list(Path.of(in), false, x.live(files), null, "").size();
			}
			String st = n + " tile(s)" + (what.isEmpty() ? "" : " of " + what);
			if (a == GRID && n > 0) {
				int c = GeoMosaic.columns(x.live(cols), n);
				st += ": " + c + " columns, " + (n + c - 1) / c + " rows";
			}
			x.setStatus(n < 2 ? "At least two tiles are needed (" + st + ")." : st);
		});
		if (d.open() != Window.OK) {
			return;
		}
		int s = d.index(src);
		Options o = new Options(d.index(arr), Math.max(0, (int) d.number(cols, 0)), d.index(order), Math.max(0, Math.min(90, d.number(ov, 10))), d.index(align),
				Math.max(1, (int) d.number(ch, 1)), d.index(ref), d.index(frames) == 1, Math.max(1, Math.min(50, d.number(shift, 20))), d.index(blend),
				d.bool(gain), d.bool(sub), Math.max(200, (int) d.number(work, 1500)), Math.max(100, (int) d.number(feat, 3000)),
				Math.max(1, Math.min(64, (int) d.number(threads, 4))), d.bool(z), Math.max(1, (int) d.number(maxz, 10)));
		List<ImagePlus> open = s == OPEN ? openImages() : List.of();
		List<Path> paths = s == FOLDER && !d.get(input).isBlank() && Files.isDirectory(Path.of(d.get(input).trim()))
				? GeoBatch.list(Path.of(d.get(input).trim()), false, d.get(files), null, "")
				: List.of();
		if (open.size() + paths.size() < 2) {
			GeoAnalysis.info(shell, TITLE, "At least two tiles are needed.");
			return;
		}
		if (s == OPEN && !consistent(open)) {
			GeoAnalysis.info(shell, TITLE, "The open images differ in channels, slices, frames or type.");
			return;
		}
		if (o.alignZ && s == OPEN && open.get(0).getNSlices() < 2) {
			GeoAnalysis.info(shell, TITLE, "Align in z needs stacks with slices.");
			return;
		}
		start(o, open, paths);
	}

	private static String folder(Shell shell, String current) {
		DirectoryDialog dd = new DirectoryDialog(shell, SWT.OPEN);
		dd.setText("Input folder");
		if (!current.isBlank() && Files.isDirectory(Path.of(current.trim()))) {
			dd.setFilterPath(current.trim());
		}
		return dd.open();
	}

	/* The open images in the natural order of their titles */
	static List<ImagePlus> openImages() {
		int[] ids = WindowManager.getIDList();
		List<ImagePlus> res = new ArrayList<>();
		if (ids != null) {
			for (int id : ids) {
				ImagePlus imp = WindowManager.getImage(id);
				if (imp != null) {
					res.add(imp);
				}
			}
		}
		res.sort((a, b) -> natural(a.getTitle(), b.getTitle()));
		return res;
	}

	/* Numbers in names compared by value (tile_2 before tile_10) */
	static int natural(String a, String b) {
		int i = 0, j = 0;
		while (i < a.length() && j < b.length()) {
			char ca = a.charAt(i), cb = b.charAt(j);
			if (Character.isDigit(ca) && Character.isDigit(cb)) {
				int si = i, sj = j;
				while (i < a.length() && Character.isDigit(a.charAt(i))) {
					i++;
				}
				while (j < b.length() && Character.isDigit(b.charAt(j))) {
					j++;
				}
				int c = new java.math.BigInteger(a.substring(si, i)).compareTo(new java.math.BigInteger(b.substring(sj, j)));
				if (c != 0) {
					return c;
				}
			} else {
				int c = Character.compare(Character.toLowerCase(ca), Character.toLowerCase(cb));
				if (c != 0) {
					return c;
				}
				i++;
				j++;
			}
		}
		return Integer.compare(a.length() - i, b.length() - j);
	}

	static String describe(ImagePlus imp) {
		StringBuilder s = new StringBuilder(imp.getWidth() + " x " + imp.getHeight());
		if (imp.getNChannels() > 1) {
			s.append(", ").append(imp.getNChannels()).append(" channels");
		}
		if (imp.getNSlices() > 1) {
			s.append(", ").append(imp.getNSlices()).append(" slices");
		}
		if (imp.getNFrames() > 1) {
			s.append(", ").append(imp.getNFrames()).append(" frames");
		}
		return s.append(", ").append(imp.getBitDepth() == 24 ? "RGB" : imp.getBitDepth() + "-bit").toString();
	}

	static boolean consistent(List<ImagePlus> imps) {
		ImagePlus f = imps.get(0);
		for (ImagePlus i : imps) {
			if (i.getNChannels() != f.getNChannels() || i.getNSlices() != f.getNSlices() || i.getNFrames() != f.getNFrames() || i.getBitDepth() != f.getBitDepth()) {
				return false;
			}
		}
		return true;
	}

	/* ------------------------------------------------------------------- job */

	private static void start(Options o, List<ImagePlus> open, List<Path> paths) {
		int n = open.size() + paths.size();
		Job job = new Job(TITLE + " (" + n + " tiles)") {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				SubMonitor sm = SubMonitor.convert(monitor, TITLE, 1000);
				GeoMosaic.Progress p = new GeoMosaic.Progress() {
					SubMonitor phase;

					@Override
					public void phase(String name, int steps) {
						phase = sm.split(name.startsWith("Stitching") ? 400 : 150).setWorkRemaining(Math.max(1, steps));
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
				long t0 = System.nanoTime();
				try {
					List<Tile> tiles = new ArrayList<>();
					if (!paths.isEmpty()) {
						p.phase("Reading the tiles", paths.size());
						for (Path f : paths) {
							StackStitch.cancel(p);
							ImagePlus imp = IJ.openImage(f.toString());
							if (imp == null) {
								throw new IllegalArgumentException("The tile could not be opened: " + f.getFileName());
							}
							tiles.add(new Tile(imp, f.getFileName().toString()));
							p.step();
						}
						if (!consistent(tiles.stream().map(t -> t.imp).toList())) {
							throw new IllegalArgumentException("The tiles differ in channels, slices, frames or type.");
						}
					} else {
						for (ImagePlus imp : open) {
							tiles.add(new Tile(imp, imp.getTitle()));
						}
					}
					Result r = stitch(o, tiles, p);
					double s = (System.nanoTime() - t0) / 1e9;
					Display.getDefault().syncExec(() -> {
						r.imp.show();
						/* Showing may reset the display ranges */
						ranges(r.imp, r.tiles.get(0).imp);
						report(r, s);
					});
					return Status.OK_STATUS;
				} catch (GeoMosaic.CancelledException e) {
					return Status.CANCEL_STATUS;
				} catch (RuntimeException | OutOfMemoryError e) {
					String m = e instanceof OutOfMemoryError ? "Not enough memory for the result." : e.getMessage() == null ? e.toString() : e.getMessage();
					Display.getDefault().asyncExec(() -> GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE, "The stitching failed: " + m));
					return Status.OK_STATUS;
				} finally {
					monitor.done();
				}
			}
		};
		job.setUser(true);
		job.schedule();
	}

	private static void cancel(GeoMosaic.Progress p) {
		if (p.cancelled()) {
			throw new GeoMosaic.CancelledException();
		}
	}

	/* -------------------------------------------------------------- stitching */

	/** Aligns and stitches the tiles (all with the same dimensions and type). */
	static Result stitch(Options o, List<Tile> tiles, GeoMosaic.Progress p) {
		ImagePlus first = tiles.get(0).imp;
		int nc = first.getNChannels(), nz = first.getNSlices(), nt = first.getNFrames();
		int channel = Math.min(o.channel, nc);
		int alignFrames = o.perFrame ? nt : 1;
		boolean zs = o.alignZ && nz > 1;
		/* The positions for the frames that are aligned */
		double[][][] pos = new double[alignFrames][][];
		p.phase("Aligning", alignFrames);
		for (int f = 0; f < alignFrames; f++) {
			cancel(p);
			float[][] refs = new float[tiles.size()][];
			final int frame = f + 1;
			parallel(o.threads, range(tiles.size()), i -> refs[i] = reference(tiles.get(i).imp, channel, frame, o.reference));
			pos[f] = o.arrangement == GRID ? grid(o, tiles, refs) : free(o, tiles, refs);
			if (zs) {
				pos[f] = alignZ(o, tiles, pos[f], channel, frame);
				/* The projections of tiles at different depths differ: x, y again in the slices both tiles have */
				pos[f] = refineXY(o, tiles, pos[f], channel, frame);
			}
			p.step();
		}
		for (Tile t : tiles) {
			t.message += t.zMessage;
		}
		for (int i = 0; i < tiles.size(); i++) {
			Tile t = tiles.get(i);
			t.pos = new double[nt][];
			for (int f = 0; f < nt; f++) {
				double[] q = pos[o.perFrame ? f : 0][i];
				t.placed &= q != null;
				/* A copy for each frame (the positions are moved to the canvas below) */
				t.pos[f] = q == null ? null : q.clone();
			}
		}
		List<Tile> placed = tiles.stream().filter(t -> t.placed).toList();
		if (placed.isEmpty()) {
			throw new IllegalArgumentException("No tile could be placed.");
		}
		if (!o.subpixel) {
			/* Whole pixels: the first tile of each frame on the pixel grid (the others follow without rounding at .5) */
			for (int f = 0; f < nt; f++) {
				double[] a = placed.get(0).pos[f];
				double fx = a[0] - Math.round(a[0]), fy = a[1] - Math.round(a[1]), fz = zs ? a[2] - Math.round(a[2]) : 0;
				for (Tile t : placed) {
					t.pos[f][0] -= fx;
					t.pos[f][1] -= fy;
					if (zs) {
						t.pos[f][2] -= fz;
					}
				}
			}
		}
		/* The canvas of all frames, starting at 0, 0 */
		double x0 = Double.MAX_VALUE, y0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y1 = -Double.MAX_VALUE;
		for (Tile t : placed) {
			for (double[] q : t.pos) {
				if (!o.subpixel) {
					q[0] = Math.round(q[0]);
					q[1] = Math.round(q[1]);
					if (zs) {
						q[2] = Math.round(q[2]);
					}
				}
				x0 = Math.min(x0, q[0]);
				y0 = Math.min(y0, q[1]);
				x1 = Math.max(x1, q[0] + t.w);
				y1 = Math.max(y1, q[1] + t.h);
			}
		}
		double fx0 = Math.floor(x0), fy0 = Math.floor(y0);
		for (Tile t : placed) {
			for (double[] q : t.pos) {
				q[0] -= fx0;
				q[1] -= fy0;
			}
		}
		int W = (int) Math.ceil(x1 - fx0), H = (int) Math.ceil(y1 - fy0);
		/* The slices of all tiles (z: the result slice of the first slice of a tile) */
		int NZ = nz;
		double zOff = 0;
		if (zs) {
			double z0 = Double.MAX_VALUE, z1 = -Double.MAX_VALUE;
			for (Tile t : placed) {
				for (double[] q : t.pos) {
					z0 = Math.min(z0, q[2]);
					z1 = Math.max(z1, q[2] + nz);
				}
			}
			double fz0 = Math.floor(z0 + 1e-9);
			for (Tile t : placed) {
				for (double[] q : t.pos) {
					q[2] -= fz0;
				}
			}
			NZ = (int) Math.ceil(z1 - fz0 - 1e-9);
			zOff = placed.get(0).pos[0][2];
		}
		final int nzOut = NZ;
		int planes = nc * NZ * nt;
		long bytes = (long) W * H * planes * Math.max(1, first.getBitDepth() / 8);
		long free = IJ.maxMemory() - IJ.currentMemory();
		if (bytes > 0.8 * free) {
			throw new IllegalArgumentException(String.format(Locale.ROOT, "The result (%d x %d, %d planes) needs %.0f MB, but only %.0f MB of memory are free.", W, H,
					planes, bytes / 1e6, free / 1e6));
		}
		/* Gains for each channel from the overlaps of the first frame */
		for (Tile t : tiles) {
			t.gain = new double[nc];
			Arrays.fill(t.gain, 1);
		}
		if (o.gain && placed.size() > 1) {
			p.phase("Balancing the brightness", nc);
			for (int c = 1; c <= nc; c++) {
				final int fc = c;
				float[][] refs = new float[placed.size()][];
				parallel(o.threads, range(placed.size()), i -> refs[i] = reference(placed.get(i).imp, fc, 1, MIP));
				double[] g = gains(placed, refs);
				for (int i = 0; i < placed.size(); i++) {
					placed.get(i).gain[c - 1] = g[i];
				}
				p.step();
			}
		}
		/* All planes */
		p.phase("Stitching " + planes + " planes (" + W + " x " + H + ")", planes);
		ImageStack in = first.getStack();
		ImageStack out = new ImageStack(W, H, planes);
		final double zFirst = zOff;
		parallel(o.threads, range(planes), idx0 -> {
			cancel(p);
			/* c, z, t of the result plane (the order of a hyperstack: c fastest) */
			int c = idx0 % nc + 1, zo = idx0 / nc % nzOut + 1, t = idx0 / (nc * nzOut) + 1;
			out.setProcessor(plane(o, placed, c, zo, t, zs, W, H, first), idx0 + 1);
			int zl = zs ? (int) Math.round(zo - 1 - zFirst) + 1 : zo;
			if (zl >= 1 && zl <= nz) {
				out.setSliceLabel(in.getSliceLabel(first.getStackIndex(c, zl, t)), idx0 + 1);
			}
			synchronized (p) {
				p.step();
			}
		});
		ImagePlus res = new ImagePlus("Stitched", out);
		res.setDimensions(nc, nzOut, nt);
		ij.measure.Calibration cal = first.getCalibration().copy();
		/* The z coordinates of the first tile stay the same */
		cal.zOrigin += zOff;
		res.setCalibration(cal);
		if (first.isComposite() && nc > 1) {
			CompositeImage ci = new CompositeImage(res, ((CompositeImage) first).getMode());
			ci.setLuts(((CompositeImage) first).getLuts());
			res = ci;
			ranges(res, first);
		} else {
			res.setLut(first.getProcessor().getLut());
			res.setDisplayRange(first.getDisplayRangeMin(), first.getDisplayRangeMax());
		}
		if (nz > 1 || nt > 1 || nc > 1) {
			res.setOpenAsHyperStack(true);
		}
		String info = W + " x " + H + " pixels" + (zs ? ", " + nzOut + " slices (tiles " + nz + ")" : "") + ", " + planes + " plane(s), " + placed.size() + " of "
				+ tiles.size() + " tiles";
		return new Result(res, tiles, info);
	}

	/* The LUTs and display ranges of the channels of the first tile */
	static void ranges(ImagePlus res, ImagePlus first) {
		if (res instanceof CompositeImage ci && first instanceof CompositeImage fc) {
			ij.process.LUT[] luts = fc.getLuts();
			int c0 = ci.getChannel();
			for (int c = 1; c <= Math.min(luts.length, ci.getNChannels()); c++) {
				ci.setPositionWithoutUpdate(c, ci.getSlice(), ci.getFrame());
				ci.setChannelLut(luts[c - 1]);
				ci.setDisplayRange(luts[c - 1].min, luts[c - 1].max);
			}
			ci.setPositionWithoutUpdate(c0, ci.getSlice(), ci.getFrame());
			ci.updateAllChannelsAndDraw();
		} else {
			res.setDisplayRange(first.getDisplayRangeMin(), first.getDisplayRangeMax());
			res.updateAndDraw();
		}
	}

	/* One plane of the result (all processor channels, e.g., RGB) */
	private static ImageProcessor plane(Options o, List<Tile> tiles, int c, int zo, int t, boolean zs, int W, int H, ImagePlus first) {
		ImageProcessor op = first.getBitDepth() == 24 ? new ColorProcessor(W, H) : first.getProcessor().createProcessor(W, H);
		int pc = op.getNChannels();
		float[][] acc = new float[pc][W * H];
		float[] wsum = new float[W * H];
		int nz = first.getNSlices();
		for (Tile tile : tiles) {
			double[] q = tile.pos[t - 1];
			/* The slice of the tile at this depth (between two slices: interpolated) */
			double sz = zs ? zo - 1 - q[2] : zo - 1;
			if (sz < -0.5 || sz > nz - 0.5) {
				continue;
			}
			sz = Math.max(0, Math.min(nz - 1, sz));
			int z0 = (int) Math.floor(sz), z1 = Math.min(nz - 1, z0 + 1);
			double fz = sz - z0;
			if (!o.subpixel || fz < 1e-6) {
				z0 = (int) Math.round(sz);
				fz = 0;
			}
			float g = (float) tile.gain[c - 1];
			float[][] src = new float[pc][];
			ImageProcessor ip = tile.imp.getStack().getProcessor(tile.imp.getStackIndex(c, z0 + 1, t));
			ImageProcessor ip1 = fz > 0 ? tile.imp.getStack().getProcessor(tile.imp.getStackIndex(c, z1 + 1, t)) : null;
			for (int k = 0; k < pc; k++) {
				src[k] = (float[]) ip.toFloat(k, null).getPixels();
				if (ip1 != null) {
					float[] b = (float[]) ip1.toFloat(k, null).getPixels(), a = src[k].clone();
					for (int i = 0; i < a.length; i++) {
						a[i] = (float) (a[i] * (1 - fz) + b[i] * fz);
					}
					src[k] = a;
				}
			}
			int w = tile.w, h = tile.h;
			int ox0 = (int) Math.max(0, Math.floor(q[0])), oy0 = (int) Math.max(0, Math.floor(q[1]));
			int ox1 = (int) Math.min(W, Math.ceil(q[0] + w)), oy1 = (int) Math.min(H, Math.ceil(q[1] + h));
			double half = 0.5 * Math.min(w, h);
			for (int y = oy0; y < oy1; y++) {
				double sy = y - q[1];
				for (int x = ox0; x < ox1; x++) {
					double sx = x - q[0];
					if (sx < -0.5 || sy < -0.5 || sx > w - 0.5 || sy > h - 0.5) {
						continue;
					}
					double wgt = Math.max(1e-4, Math.min(Math.min(sx + 0.5, w - 0.5 - sx), Math.min(sy + 0.5, h - 0.5 - sy)) / half);
					int i = y * W + x;
					boolean take = switch (o.blending) {
					case GeoMosaic.CENTRE -> wgt > wsum[i];
					case GeoMosaic.FIRST -> wsum[i] == 0;
					case GeoMosaic.LAST -> true;
					default -> true;
					};
					if (!take) {
						continue;
					}
					for (int k = 0; k < pc; k++) {
						float v = sample(src[k], w, h, sx, sy, o.subpixel) * g;
						if (o.blending == GeoMosaic.FEATHER) {
							acc[k][i] += (float) (v * wgt);
						} else {
							acc[k][i] = v;
						}
					}
					wsum[i] = o.blending == GeoMosaic.FEATHER ? wsum[i] + (float) wgt : o.blending == GeoMosaic.CENTRE ? (float) wgt : 1;
				}
			}
		}
		if (o.blending == GeoMosaic.FEATHER) {
			for (int i = 0; i < wsum.length; i++) {
				if (wsum[i] > 0) {
					for (int k = 0; k < pc; k++) {
						acc[k][i] /= wsum[i];
					}
				}
			}
		}
		for (int k = 0; k < pc; k++) {
			op.setPixels(k, new FloatProcessor(W, H, acc[k]));
		}
		return op;
	}

	private static float sample(float[] s, int w, int h, double x, double y, boolean bilinear) {
		if (!bilinear) {
			int ix = (int) Math.max(0, Math.min(w - 1, Math.round(x))), iy = (int) Math.max(0, Math.min(h - 1, Math.round(y)));
			return s[iy * w + ix];
		}
		x = Math.max(0, Math.min(w - 1, x));
		y = Math.max(0, Math.min(h - 1, y));
		int x0 = (int) Math.min(w - 2, Math.floor(x)), y0 = (int) Math.min(h - 2, Math.floor(y));
		x0 = Math.max(0, x0);
		y0 = Math.max(0, y0);
		double fx = x - x0, fy = y - y0;
		int x1 = Math.min(w - 1, x0 + 1), y1 = Math.min(h - 1, y0 + 1);
		return (float) ((s[y0 * w + x0] * (1 - fx) + s[y0 * w + x1] * fx) * (1 - fy) + (s[y1 * w + x0] * (1 - fx) + s[y1 * w + x1] * fx) * fy);
	}

	/* The reference of a tile: one channel (RGB: mean), maximum projection or middle slice */
	static float[] reference(ImagePlus imp, int c, int t, int mode) {
		int nz = imp.getNSlices();
		ImageStack st = imp.getStack();
		float[] r = null;
		int z0 = mode == MIDDLE ? (nz + 1) / 2 : 1, z1 = mode == MIDDLE ? z0 : nz;
		for (int z = z0; z <= z1; z++) {
			ImageProcessor ip = st.getProcessor(imp.getStackIndex(c, z, t));
			int pc = ip.getNChannels();
			float[] v = new float[ip.getWidth() * ip.getHeight()];
			for (int k = 0; k < pc; k++) {
				float[] f = (float[]) ip.toFloat(k, null).getPixels();
				for (int i = 0; i < v.length; i++) {
					v[i] += f[i] / pc;
				}
			}
			if (r == null) {
				r = v;
			} else {
				for (int i = 0; i < r.length; i++) {
					r[i] = Math.max(r[i], v[i]);
				}
			}
		}
		return r;
	}

	/* -------------------------------------------------------------- z shift */

	/*
	 * The depth offsets: for each overlapping pair the z shift whose slices agree best in the
	 * overlap (normalized cross-correlation of all slices together, the peak interpolated), then
	 * least squares of all pairs without those that disagree. Returns x, y, z for each tile.
	 */
	static double[][] alignZ(Options o, List<Tile> tiles, double[][] pos, int c, int frame) {
		int n = tiles.size();
		int nz = tiles.get(0).imp.getNSlices();
		int maxZ = Math.min(o.maxZ, nz - 1);
		List<int[]> cand = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			for (int j = i + 1; j < n; j++) {
				if (pos[i] == null || pos[j] == null) {
					continue;
				}
				double[] r = intersection(pos[i], tiles.get(i), pos[j], tiles.get(j));
				if (r != null && r[2] - r[0] >= 8 && r[3] - r[1] >= 8) {
					cand.add(new int[] { i, j });
				}
			}
		}
		List<double[]> rows = Collections.synchronizedList(new ArrayList<>());
		parallel(o.threads, cand, pr -> {
			double[] d = zShift(tiles.get(pr[0]), tiles.get(pr[1]), pos[pr[0]], pos[pr[1]], c, frame, maxZ);
			if (d != null) {
				rows.add(new double[] { pr[0], pr[1], d[0], 0, d[1] });
			}
		});
		List<double[]> use = new ArrayList<>(rows);
		double[][] s = new double[n][2];
		int[] links = new int[n];
		if (!use.isEmpty()) {
			for (int pass = 0; pass < 3; pass++) {
				s = GeoMosaic.solveShifts(n, use);
				final double[][] fs = s;
				List<double[]> keep = use.stream().filter(q -> Math.abs(fs[(int) q[1]][0] - fs[(int) q[0]][0] - q[2]) < 1.5).toList();
				if (keep.size() == use.size() || keep.isEmpty()) {
					break;
				}
				use = keep;
			}
			for (double[] q : use) {
				links[(int) q[0]]++;
				links[(int) q[1]]++;
			}
		}
		double[][] res = new double[n][];
		for (int i = 0; i < n; i++) {
			if (pos[i] == null) {
				continue;
			}
			res[i] = new double[] { pos[i][0], pos[i][1], links[i] > 0 ? s[i][0] : 0 };
			Tile t = tiles.get(i);
			if (frame == 1) {
				t.zMessage = links[i] > 0 ? String.format(Locale.ROOT, "; z %.2f slices (%d overlaps)", s[i][0], links[i]) : "; z not aligned (no matching overlap)";
			}
		}
		return res;
	}

	/*
	 * x, y corrections from the overlaps with projections of only the slices both tiles have
	 * (after the z shifts), least squares without the pairs that disagree
	 */
	private static double[][] refineXY(Options o, List<Tile> tiles, double[][] pos, int c, int frame) {
		int n = tiles.size(), nz = tiles.get(0).imp.getNSlices();
		Options po = new Options(o.arrangement, o.columns, o.order, o.overlap, o.arrangement == FREE || o.alignment == SIFT ? SIFT : PHASE, o.channel, o.reference,
				o.perFrame, o.maxShift, o.blending, o.gain, o.subpixel, o.workSize, o.features, o.threads, o.alignZ, o.maxZ);
		List<int[]> cand = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			for (int j = i + 1; j < n; j++) {
				if (pos[i] != null && pos[j] != null) {
					double[] r = intersection(pos[i], tiles.get(i), pos[j], tiles.get(j));
					if (r != null && r[2] - r[0] >= 8 && r[3] - r[1] >= 8) {
						cand.add(new int[] { i, j });
					}
				}
			}
		}
		List<double[]> rows = Collections.synchronizedList(new ArrayList<>());
		parallel(o.threads, cand, pr -> {
			int i = pr[0], j = pr[1];
			int dz = (int) Math.round(pos[j][2] - pos[i][2]);
			/* Slice s of i is at the depth of slice s - dz of j */
			int s0 = Math.max(0, dz), s1 = Math.min(nz, nz + dz);
			if (s1 - s0 < 1) {
				return;
			}
			float[][] refs = new float[n][];
			refs[i] = projection(tiles.get(i).imp, c, s0, s1, frame);
			refs[j] = projection(tiles.get(j).imp, c, s0 - dz, s1 - dz, frame);
			double[] d = pairShift(po, tiles, refs, pos, i, j);
			if (d != null) {
				rows.add(new double[] { i, j, -d[0], -d[1], d[2] });
			}
		});
		if (rows.isEmpty()) {
			return pos;
		}
		List<double[]> use = new ArrayList<>(rows);
		double[][] s = null;
		for (int pass = 0; pass < 3; pass++) {
			s = GeoMosaic.solveShifts(n, use);
			final double[][] fs = s;
			List<double[]> keep = use.stream().filter(q -> Math.hypot(fs[(int) q[1]][0] - fs[(int) q[0]][0] - q[2], fs[(int) q[1]][1] - fs[(int) q[0]][1] - q[3]) < 3)
					.toList();
			if (keep.size() == use.size() || keep.isEmpty()) {
				break;
			}
			use = keep;
		}
		double[][] res = new double[n][];
		for (int i = 0; i < n; i++) {
			res[i] = pos[i] == null ? null : new double[] { pos[i][0] + s[i][0], pos[i][1] + s[i][1], pos[i][2] };
		}
		return res;
	}

	/* The maximum projection of the slices s0 to s1 - 1 (0-based) of a channel */
	private static float[] projection(ImagePlus imp, int c, int s0, int s1, int t) {
		float[] r = null;
		for (int z = s0; z < s1; z++) {
			float[] v = slice(imp, c, z + 1, t);
			if (r == null) {
				r = v;
			} else {
				for (int i = 0; i < r.length; i++) {
					r[i] = Math.max(r[i], v[i]);
				}
			}
		}
		return r;
	}

	/* The z shift {d, weight} of tile b relative to tile a (slice s of a is slice s - d of b), null if unclear */
	private static double[] zShift(Tile a, Tile b, double[] pa, double[] pb, int c, int frame, int maxZ) {
		double[] r = intersection(pa, a, pb, b);
		int nz = a.imp.getNSlices();
		double f = Math.min(1, 256 / Math.max(r[2] - r[0], r[3] - r[1]));
		int bw = Math.max(8, (int) Math.round((r[2] - r[0]) * f)), bh = Math.max(8, (int) Math.round((r[3] - r[1]) * f));
		float[][] va = new float[nz][], vb = new float[nz][];
		for (int z = 0; z < nz; z++) {
			va[z] = crop(slice(a.imp, c, z + 1, frame), a, pa, r, bw, bh);
			vb[z] = crop(slice(b.imp, c, z + 1, frame), b, pb, r, bw, bh);
		}
		int minOverlap = Math.max(2, nz / 4);
		double[] score = new double[2 * maxZ + 1];
		Arrays.fill(score, Double.NaN);
		for (int d = -maxZ; d <= maxZ; d++) {
			if (nz - Math.abs(d) < minOverlap) {
				continue;
			}
			double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
			long cnt = 0;
			for (int z = Math.max(0, d); z < Math.min(nz, nz + d); z++) {
				float[] x = va[z], y = vb[z - d];
				for (int k = 0; k < x.length; k++) {
					float u = x[k], v = y[k];
					if (Float.isNaN(u) || Float.isNaN(v)) {
						continue;
					}
					sa += u;
					sb += v;
					saa += u * u;
					sbb += v * v;
					sab += u * v;
					cnt++;
				}
			}
			if (cnt < 64) {
				continue;
			}
			double cov = sab - sa * sb / cnt, vaa = saa - sa * sa / cnt, vbb = sbb - sb * sb / cnt;
			score[d + maxZ] = vaa > 0 && vbb > 0 ? cov / Math.sqrt(vaa * vbb) : Double.NaN;
		}
		int best = -1;
		for (int k = 0; k < score.length; k++) {
			if (!Double.isNaN(score[k]) && (best < 0 || score[k] > score[best])) {
				best = k;
			}
		}
		if (best < 0 || score[best] < 0.2) {
			return null;
		}
		double d = best - maxZ;
		/* The peak between the slices (parabola through the neighbours) */
		if (best > 0 && best < score.length - 1 && !Double.isNaN(score[best - 1]) && !Double.isNaN(score[best + 1])) {
			double l = score[best - 1], m = score[best], h = score[best + 1], den = l - 2 * m + h;
			if (den < 0) {
				d += Math.max(-0.5, Math.min(0.5, 0.5 * (l - h) / den));
			}
		} else if (best == 0 || best == score.length - 1) {
			/* At the limit of the search: probably larger than the max. shift */
			return null;
		}
		/* The same depth: z_a + s_a = z_b + s_b with s_b = s_a - d, so z_b - z_a = d */
		return new double[] { d, score[best] * bw * bh };
	}

	/* One slice of a channel as floats (RGB: the mean of the colours) */
	static float[] slice(ImagePlus imp, int c, int z, int t) {
		ImageProcessor ip = imp.getStack().getProcessor(imp.getStackIndex(c, z, t));
		int pc = ip.getNChannels();
		float[] v = new float[ip.getWidth() * ip.getHeight()];
		for (int k = 0; k < pc; k++) {
			float[] f = (float[]) ip.toFloat(k, null).getPixels();
			for (int i = 0; i < v.length; i++) {
				v[i] += f[i] / pc;
			}
		}
		return v;
	}

	/* ------------------------------------------------------------------ grid */

	private static double[][] grid(Options o, List<Tile> tiles, float[][] refs) {
		int n = tiles.size();
		int cols = o.columns > 0 ? Math.min(o.columns, n) : GeoMosaic.columns("", n);
		int rows = (n + cols - 1) / cols;
		Tile f = tiles.get(0);
		double sx = f.w * (1 - o.overlap / 100), sy = f.h * (1 - o.overlap / 100);
		double[][] pos = new double[n][];
		for (int i = 0; i < n; i++) {
			int[] rc = GeoMosaic.cell(o.order, i, cols, rows);
			pos[i] = new double[] { rc[1] * sx, rc[0] * sy };
		}
		if (o.alignment == NONE) {
			for (Tile t : tiles) {
				t.message = "grid position";
			}
			return pos;
		}
		/* The pairs that overlap in the grid */
		List<int[]> cand = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			for (int j = i + 1; j < n; j++) {
				double[] r = intersection(pos[i], tiles.get(i), pos[j], tiles.get(j));
				if (r != null && r[2] - r[0] >= 8 && r[3] - r[1] >= 8) {
					cand.add(new int[] { i, j });
				}
			}
		}
		List<double[]> rows2 = Collections.synchronizedList(new ArrayList<>());
		parallel(o.threads, cand, c -> {
			double[] d = pairShift(o, tiles, refs, pos, c[0], c[1]);
			if (d != null) {
				/* A point at q in i is at q + d in j: j moves by -d */
				rows2.add(new double[] { c[0], c[1], -d[0], -d[1], d[2] });
			}
		});
		return adjust(tiles, pos, new ArrayList<>(rows2));
	}

	/* The shift {dx, dy, weight} of tile j relative to its grid position from the overlap with tile i */
	private static double[] pairShift(Options o, List<Tile> tiles, float[][] refs, double[][] pos, int i, int j) {
		Tile a = tiles.get(i), b = tiles.get(j);
		double[] r = intersection(pos[i], a, pos[j], b);
		double mx = o.maxShift / 100 * Math.max(a.w, a.h);
		/* The overlap with a margin for the correction */
		double[] e = { r[0] - mx, r[1] - mx, r[2] + mx, r[3] + mx };
		double[] u = { Math.max(pos[i][0], pos[j][0]) - mx, Math.max(pos[i][1], pos[j][1]) - mx, Math.min(pos[i][0] + a.w, pos[j][0] + b.w) + mx,
				Math.min(pos[i][1] + a.h, pos[j][1] + b.h) + mx };
		e = new double[] { Math.max(e[0], u[0]), Math.max(e[1], u[1]), Math.min(e[2], u[2]), Math.min(e[3], u[3]) };
		double ew = e[2] - e[0], eh = e[3] - e[1];
		if (o.alignment == PHASE) {
			int nw = pow2(ew), nh = pow2(eh);
			float[] ga = crop(refs[i], a, pos[i], e, nw, nh), gb = crop(refs[j], b, pos[j], e, nw, nh);
			double[] pc = GeoFeatures.phaseCorrelation(ga, gb, nw, nh);
			if (pc == null || pc[2] < 0.3) {
				return null;
			}
			double dx = pc[0] * ew / nw, dy = pc[1] * eh / nh;
			return Math.abs(dx) <= mx && Math.abs(dy) <= mx ? new double[] { dx, dy, pc[2] * 100 } : null;
		}
		double f = Math.min(1, o.workSize / Math.max(ew, eh));
		int ww = Math.max(32, (int) Math.round(ew * f)), wh = Math.max(32, (int) Math.round(eh * f));
		float[] ga = crop(refs[i], a, pos[i], e, ww, wh), gb = crop(refs[j], b, pos[j], e, ww, wh);
		GeoMosaic.normalize(ga);
		GeoMosaic.normalize(gb);
		GeoFeatures.Model m = GeoFeatures.ransac(GeoFeatures.match(GeoFeatures.sift(ga, ww, wh, o.features), GeoFeatures.sift(gb, ww, wh, o.features), 0.8),
				GeoFeatures.SHIFT, 2.5, 8, 31L * i + j);
		if (m == null) {
			return null;
		}
		double dx = m.h()[2] * ew / ww, dy = m.h()[5] * eh / wh;
		return Math.abs(dx) <= mx && Math.abs(dy) <= mx ? new double[] { dx, dy, m.inliers() } : null;
	}

	/* The largest power of 2 up to the size (at most 1024, at least 16) */
	private static int pow2(double size) {
		return Math.max(16, Integer.highestOneBit((int) Math.max(16, Math.min(1024, size))));
	}

	private static double[] intersection(double[] pa, Tile a, double[] pb, Tile b) {
		double x0 = Math.max(pa[0], pb[0]), y0 = Math.max(pa[1], pb[1]);
		double x1 = Math.min(pa[0] + a.w, pb[0] + b.w), y1 = Math.min(pa[1] + a.h, pb[1] + b.h);
		return x1 > x0 && y1 > y0 ? new double[] { x0, y0, x1, y1 } : null;
	}

	/* The rectangle r of the result from a tile at p, as bw x bh (mean of the covered pixels, NaN outside) */
	static float[] crop(float[] ref, Tile t, double[] p, double[] r, int bw, int bh) {
		float[] out = new float[bw * bh];
		double fx = (r[2] - r[0]) / bw, fy = (r[3] - r[1]) / bh;
		int kx = Math.max(1, (int) Math.ceil(fx)), ky = Math.max(1, (int) Math.ceil(fy));
		for (int y = 0; y < bh; y++) {
			for (int x = 0; x < bw; x++) {
				double s = 0;
				int c = 0;
				for (int j = 0; j < ky; j++) {
					int sy = (int) Math.floor(r[1] + (y + (j + 0.5) / ky) * fy - p[1]);
					if (sy < 0 || sy >= t.h) {
						continue;
					}
					for (int i = 0; i < kx; i++) {
						int sx = (int) Math.floor(r[0] + (x + (i + 0.5) / kx) * fx - p[0]);
						if (sx >= 0 && sx < t.w) {
							s += ref[sy * t.w + sx];
							c++;
						}
					}
				}
				out[y * bw + x] = c > 0 ? (float) (s / c) : Float.NaN;
			}
		}
		return out;
	}

	/*
	 * Corrections of the positions from the pairs {i, j, dx, dy, weight} (s_j -
	 * s_i = d), least squares without the pairs that disagree
	 */
	private static double[][] adjust(List<Tile> tiles, double[][] pos, List<double[]> pairs) {
		int n = tiles.size();
		for (Tile t : tiles) {
			t.links = 0;
		}
		if (pairs.isEmpty()) {
			for (Tile t : tiles) {
				t.message = "not aligned (no matching overlap)";
			}
			return pos;
		}
		List<double[]> use = pairs;
		double[][] s = null;
		for (int pass = 0; pass < 3; pass++) {
			s = GeoMosaic.solveShifts(n, use);
			final double[][] fs = s;
			List<double[]> keep = use.stream().filter(q -> Math.hypot(fs[(int) q[1]][0] - fs[(int) q[0]][0] - q[2], fs[(int) q[1]][1] - fs[(int) q[0]][1] - q[3]) < 3)
					.toList();
			if (keep.size() == use.size() || keep.isEmpty()) {
				break;
			}
			use = keep;
		}
		for (double[] q : use) {
			tiles.get((int) q[0]).links++;
			tiles.get((int) q[1]).links++;
		}
		double[][] res = new double[n][];
		for (int i = 0; i < n; i++) {
			res[i] = new double[] { pos[i][0] + s[i][0], pos[i][1] + s[i][1] };
			Tile t = tiles.get(i);
			t.message = t.links == 0 ? "not aligned (no matching overlap)"
					: String.format(Locale.ROOT, "corrected by %.1f, %.1f pixels (%d overlaps)", s[i][0], s[i][1], t.links);
		}
		return res;
	}

	/* ---------------------------------------------------- unknown positions */

	private static double[][] free(Options o, List<Tile> tiles, float[][] refs) {
		int n = tiles.size();
		double[] scale = new double[n];
		List<List<GeoFeatures.Keypoint>> kp = new ArrayList<>(Collections.nCopies(n, null));
		parallel(o.threads, range(n), i -> {
			Tile t = tiles.get(i);
			double f = Math.min(1, (double) o.workSize / Math.max(t.w, t.h));
			int ww = Math.max(16, (int) Math.round(t.w * f)), wh = Math.max(16, (int) Math.round(t.h * f));
			float[] g = crop(refs[i], t, new double[] { 0, 0 }, new double[] { 0, 0, t.w, t.h }, ww, wh);
			GeoMosaic.normalize(g);
			scale[i] = (double) ww / t.w;
			kp.set(i, GeoFeatures.sift(g, ww, wh, o.features));
		});
		List<int[]> cand = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			for (int j = i + 1; j < n; j++) {
				cand.add(new int[] { i, j });
			}
		}
		/* Edges {i, j, dx, dy, inliers}: p_j - p_i = d */
		List<double[]> edges = Collections.synchronizedList(new ArrayList<>());
		parallel(o.threads, cand, c -> {
			int i = c[0], j = c[1];
			List<GeoFeatures.Match> m = new ArrayList<>();
			for (GeoFeatures.Match q : GeoFeatures.match(kp.get(i), kp.get(j), 0.8)) {
				m.add(new GeoFeatures.Match(q.x1() / scale[i], q.y1() / scale[i], q.x2() / scale[j], q.y2() / scale[j]));
			}
			GeoFeatures.Model mod = GeoFeatures.ransac(m, GeoFeatures.SHIFT, 3 / Math.min(scale[i], scale[j]), 12, 17L * i + j);
			if (mod != null && mod.inliers() >= Math.max(12, 0.1 * m.size())) {
				edges.add(new double[] { i, j, -mod.h()[2], -mod.h()[5], mod.inliers() });
			}
		});
		/* Maximum spanning tree, positions from the most central tile */
		List<double[]> sorted = new ArrayList<>(edges);
		sorted.sort(Comparator.comparingDouble(e -> -e[4]));
		int[] parent = new int[n];
		for (int i = 0; i < n; i++) {
			parent[i] = i;
		}
		List<List<double[]>> adj = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			adj.add(new ArrayList<>());
		}
		for (double[] e : sorted) {
			int a = find(parent, (int) e[0]), b = find(parent, (int) e[1]);
			if (a != b) {
				parent[a] = b;
				adj.get((int) e[0]).add(e);
				adj.get((int) e[1]).add(e);
			}
		}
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
		double[][] pos = new double[n][];
		pos[root] = new double[] { 0, 0 };
		ArrayDeque<Integer> queue = new ArrayDeque<>(List.of(root));
		while (!queue.isEmpty()) {
			int a = queue.poll();
			for (double[] e : adj.get(a)) {
				int i = (int) e[0], j = (int) e[1];
				int b = i == a ? j : i;
				if (pos[b] == null) {
					pos[b] = i == a ? new double[] { pos[a][0] + e[2], pos[a][1] + e[3] } : new double[] { pos[a][0] - e[2], pos[a][1] - e[3] };
					queue.add(b);
				}
			}
		}
		/* All edges of the group together: corrections of the tree positions */
		List<Tile> group = new ArrayList<>();
		List<Integer> index = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			if (pos[i] != null) {
				index.add(i);
				group.add(tiles.get(i));
			} else {
				tiles.get(i).message = "no overlap with the other tiles found (too few matching features)";
			}
		}
		List<double[]> rel = new ArrayList<>();
		for (double[] e : edges) {
			int a = index.indexOf((int) e[0]), b = index.indexOf((int) e[1]);
			if (a >= 0 && b >= 0) {
				double[] pa = pos[(int) e[0]], pb = pos[(int) e[1]];
				rel.add(new double[] { a, b, e[2] - (pb[0] - pa[0]), e[3] - (pb[1] - pa[1]), e[4] });
			}
		}
		double[][] gp = new double[group.size()][];
		for (int k = 0; k < gp.length; k++) {
			gp[k] = pos[index.get(k)];
		}
		double[][] adjusted = adjust(group, gp, rel);
		double[][] res = new double[n][];
		for (int k = 0; k < gp.length; k++) {
			res[index.get(k)] = adjusted[k];
			Tile t = group.get(k);
			t.message = String.format(Locale.ROOT, "found by %d overlap(s)", t.links);
		}
		return res;
	}

	private static int find(int[] p, int i) {
		while (p[i] != i) {
			p[i] = p[p[i]];
			i = p[i];
		}
		return i;
	}

	/* ------------------------------------------------------------------ gains */

	private static double[] gains(List<Tile> tiles, float[][] refs) {
		int n = tiles.size();
		double total = 0;
		long cnt = 0;
		for (float[] r : refs) {
			for (int i = 0; i < r.length; i += 7) {
				total += r[i];
				cnt++;
			}
		}
		double scale = total > 0 ? cnt / total : 1;
		List<double[]> stats = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			for (int j = i + 1; j < n; j++) {
				Tile a = tiles.get(i), b = tiles.get(j);
				double[] r = intersection(a.pos[0], a, b.pos[0], b);
				if (r == null) {
					continue;
				}
				double step = Math.max(1, Math.max(r[2] - r[0], r[3] - r[1]) / 100);
				double si = 0, sj = 0;
				int c = 0;
				for (double y = r[1] + step / 2; y < r[3]; y += step) {
					for (double x = r[0] + step / 2; x < r[2]; x += step) {
						int ax = (int) (x - a.pos[0][0]), ay = (int) (y - a.pos[0][1]), bx = (int) (x - b.pos[0][0]), by = (int) (y - b.pos[0][1]);
						if (ax >= 0 && ay >= 0 && ax < a.w && ay < a.h && bx >= 0 && by >= 0 && bx < b.w && by < b.h) {
							si += refs[i][ay * a.w + ax];
							sj += refs[j][by * b.w + bx];
							c++;
						}
					}
				}
				if (c >= 20) {
					stats.add(new double[] { i, j, c, si / c * scale, sj / c * scale });
				}
			}
		}
		return GeoMosaic.solveGains(n, stats);
	}

	/* ----------------------------------------------------------------- report */

	private static void report(Result r, double seconds) {
		ResultsTable rt = new ResultsTable();
		for (Tile t : r.tiles) {
			rt.incrementCounter();
			rt.addValue("Tile", t.name);
			rt.addValue("Status", t.placed ? "placed" : "not placed");
			rt.addValue("X", t.placed ? String.format(Locale.ROOT, "%.1f", t.pos[0][0]) : "");
			rt.addValue("Y", t.placed ? String.format(Locale.ROOT, "%.1f", t.pos[0][1]) : "");
			if (t.placed && t.pos[0].length > 2) {
				rt.addValue("Z", String.format(Locale.ROOT, "%.2f", t.pos[0][2]));
			}
			StringBuilder g = new StringBuilder();
			for (double v : t.gain == null ? new double[0] : t.gain) {
				g.append(g.length() > 0 ? " " : "").append(String.format(Locale.ROOT, "%.3f", v));
			}
			rt.addValue("Gain", g.toString());
			rt.addValue("Message", t.message);
		}
		GeoTable.show(rt, TITLE);
		System.out.println(TITLE + ": " + r.info + ", " + String.format(Locale.ROOT, "%.1f", seconds) + " s");
	}

	/* ------------------------------------------------------------------ utils */

	private static List<Integer> range(int n) {
		List<Integer> r = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			r.add(i);
		}
		return r;
	}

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
					throw new GeoMosaic.CancelledException();
				} catch (ExecutionException e) {
					if (e.getCause() instanceof RuntimeException re) {
						throw re;
					}
					if (e.getCause() instanceof Error er) {
						throw er;
					}
					throw new IllegalStateException(e.getCause());
				}
			}
		} finally {
			ex.shutdownNow();
		}
	}
}
