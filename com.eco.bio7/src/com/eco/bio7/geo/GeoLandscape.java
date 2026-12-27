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

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import ij.ImagePlus;
import ij.measure.ResultsTable;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;

/**
 * The landscape metrics of a classified raster on the ImageJ canvas (tables of
 * the classes, the landscape and the patches, an image of the patches) and the
 * metrics in a moving window (an image).
 */
final class GeoLandscape {

	private GeoLandscape() {
	}

	/** The options of the classes shared by both tools. */
	private record Classes(LandscapeMetrics.Grid grid, String areaNote) {
	}

	/** The landscape metrics (FRAGSTATS) of the classes and the landscape, optionally of the patches. */
	static void metrics(Shell shell) {
		ImagePlus imp = GeoAnalysis.image(shell, "Landscape Metrics");
		if (imp == null || !classified(shell, imp, "Landscape Metrics")) {
			return;
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Landscape Metrics", "The metrics of the classes and the landscape of " + imp.getTitle()
				+ " (the current channel, a classified raster), as defined by FRAGSTATS. Areas in ha, edges in m.", "Compute");
		int eight = d.choice("Patches:", new String[] { "8 neighbours (diagonal pixels connect)", "4 neighbours (only the sides)" }, 0, null);
		int zero = d.check("0 is background (no class)", true, "Background and no data (NaN) are no part of the landscape");
		int border = d.check("Edges to the image border and the background", false, "Count the border of the landscape as edge (else only between classes)");
		int patches = d.check("Table of the patches and an image of the patch numbers", false, null);
		if (d.open() != Window.OK) {
			return;
		}
		boolean connect8 = d.index(eight) == 0, zeroNone = d.bool(zero), borderEdge = d.bool(border), withPatches = d.bool(patches);
		GeoReference g = GeoReference.of(imp);
		ImageProcessor ip = imp.getProcessor();
		run("Landscape metrics of " + imp.getTitle(), shell, () -> {
			Classes c = classes(imp, ip, g, zeroNone);
			LandscapeMetrics.Result r = LandscapeMetrics.compute(c.grid(), connect8, borderEdge);
			ResultsTable ct = new ResultsTable(), lt = new ResultsTable();
			for (LandscapeMetrics.ClassMetrics m : r.classes()) {
				ct.incrementCounter();
				ct.addValue("Class", m.value());
				ct.addValue("CA (ha)", m.area() / 1e4);
				ct.addValue("PLAND (%)", m.pland());
				ct.addValue("NP", m.patches());
				ct.addValue("PD (per 100 ha)", m.patchDensity());
				ct.addValue("LPI (%)", m.largestPatchIndex());
				ct.addValue("TE (m)", m.edge());
				ct.addValue("ED (m/ha)", m.edgeDensity());
				ct.addValue("AREA_MN (ha)", m.meanArea() / 1e4);
				ct.addValue("AREA_SD (ha)", m.sdArea() / 1e4);
				ct.addValue("SHAPE_MN", m.meanShape());
				ct.addValue("AI (%)", m.aggregation());
				ct.addValue("Pixels", m.cells());
			}
			LandscapeMetrics.LandscapeResult l = r.landscape();
			String[][] rows = { { "TA", "Total area (ha)" }, { "NP", "Number of patches" }, { "PD", "Patch density (per 100 ha)" },
					{ "LPI", "Largest patch index (%)" }, { "TE", "Total edge (m)" }, { "ED", "Edge density (m/ha)" }, { "AREA_MN", "Mean patch area (ha)" },
					{ "AREA_SD", "SD of the patch area (ha)" }, { "SHAPE_MN", "Mean shape index" }, { "PR", "Patch richness (classes)" },
					{ "SHDI", "Shannon diversity" }, { "SHEI", "Shannon evenness" }, { "SIDI", "Simpson diversity" }, { "SIEI", "Simpson evenness" },
					{ "CONTAG", "Contagion (%)" }, { "AI", "Aggregation index (%)" } };
			double[] vals = { l.totalArea() / 1e4, l.patches(), l.patchDensity(), l.largestPatchIndex(), l.edge(), l.edgeDensity(), l.meanArea() / 1e4,
					l.sdArea() / 1e4, l.meanShape(), l.richness(), l.shannon(), l.shannonEvenness(), l.simpson(), l.simpsonEvenness(), l.contagion(),
					l.aggregation() };
			for (int i = 0; i < rows.length; i++) {
				lt.incrementCounter();
				lt.addValue("Metric", rows[i][0]);
				lt.addValue("Value", vals[i]);
				lt.addValue("Description", rows[i][1]);
			}
			ResultsTable pt = null;
			ImagePlus labels = null;
			if (withPatches) {
				pt = new ResultsTable();
				for (LandscapeMetrics.Patch p : r.patches()) {
					pt.incrementCounter();
					pt.addValue("Patch", p.id());
					pt.addValue("Class", c.grid().classValues()[p.cls()]);
					pt.addValue("Area (ha)", p.area() / 1e4);
					pt.addValue("Perimeter (m)", p.perimeter());
					pt.addValue("Shape index", p.shape());
					pt.addValue("Pixels", p.cells());
					double[] m = g.map(p.cx(), p.cy());
					pt.addValue("X" + (g.unit.isEmpty() ? "" : " (" + g.unit + ")"), m[0]);
					pt.addValue("Y" + (g.unit.isEmpty() ? "" : " (" + g.unit + ")"), m[1]);
				}
				int[] lab = r.labels();
				float[] f = new float[lab.length];
				for (int i = 0; i < lab.length; i++) {
					f[i] = lab[i] == 0 ? Float.NaN : lab[i];
				}
				FloatProcessor fp = new FloatProcessor(imp.getWidth(), imp.getHeight(), f);
				fp.resetMinAndMax();
				labels = GeoAnalysis.single(imp, fp);
				labels.setTitle(GeoAnalysis.base(imp) + "_patches");
			}
			ResultsTable patchTable = pt;
			ImagePlus labelImage = labels;
			String title = imp.getTitle();
			Display.getDefault().syncExec(() -> {
				GeoTable.show(ct, "Class metrics of " + title);
				GeoTable.show(lt, "Landscape metrics of " + title);
				if (patchTable != null) {
					GeoTable.show(patchTable, "Patch metrics of " + title);
				}
			});
			if (labelImage != null) {
				GeoAnalysis.show(labelImage);
			}
			System.out.println("Landscape metrics of " + title + ": " + l.richness() + " classes, " + l.patches() + " patches (" + (connect8 ? 8 : 4)
					+ " neighbours), " + GeoAnalysis.number(Math.round(l.totalArea() / 1e2) / 1e2) + " ha" + c.areaNote());
		});
	}

	/** A metric (diversity, richness, the proportion of a class, the majority) in a moving window as image. */
	static void movingWindow(Shell shell) {
		ImagePlus imp = GeoAnalysis.image(shell, "Moving Window");
		if (imp == null || !classified(shell, imp, "Moving Window")) {
			return;
		}
		GeoReference g = GeoReference.of(imp);
		LandscapeMetrics.WindowMetric[] all = LandscapeMetrics.WindowMetric.values();
		String[] labels = new String[all.length];
		for (int i = 0; i < all.length; i++) {
			labels[i] = all[i].label;
		}
		String[] units = { "Pixels", "Map units" + (g.unit.isEmpty() ? "" : " (" + g.unit + ")") };
		GeoOptionsDialog d = new GeoOptionsDialog(shell, "Moving Window", "A metric of the classes in a square window around each pixel of " + imp.getTitle()
				+ " (the current channel, a classified raster). The result is a 32 bit image.", "Compute");
		int metric = d.choice("Metric:", labels, 1, null);
		int cls = d.text("Class:", "1", "The class of the proportion");
		int size = d.text("Window size:", "11", "The side of the square window (pixels: an odd number)");
		int unit = d.choice("Unit of the size:", units, 0, null);
		int zero = d.check("0 is background (no class)", true, null);
		d.onChange(x -> x.enable(cls, labels[LandscapeMetrics.WindowMetric.PROPORTION.ordinal()].equals(x.live(metric))));
		if (d.open() != Window.OK) {
			return;
		}
		LandscapeMetrics.WindowMetric m = all[d.index(metric)];
		double s = d.number(size, 11);
		double px = d.index(unit) == 0 ? s : s / Math.abs(g.gt[1]);
		int r = (int) Math.max(1, Math.round((px - 1) / 2));
		if (r > 1000) {
			GeoAnalysis.info(shell, "Moving Window", "The window is too large (" + (2 * r + 1) + " pixels): at most 2001 pixels.");
			return;
		}
		int classValue = (int) d.number(cls, 1);
		boolean zeroNone = d.bool(zero);
		ImageProcessor ip = imp.getProcessor();
		run("Moving window on " + imp.getTitle(), shell, () -> {
			Classes c = classes(imp, ip, g, zeroNone);
			int index = java.util.Arrays.binarySearch(c.grid().classValues(), classValue);
			if (m == LandscapeMetrics.WindowMetric.PROPORTION && index < 0) {
				throw new IllegalArgumentException("The class " + classValue + " is not in the image.");
			}
			float[] f = LandscapeMetrics.window(c.grid(), r, m, index);
			FloatProcessor fp = new FloatProcessor(imp.getWidth(), imp.getHeight(), f);
			fp.resetMinAndMax();
			ImagePlus res = GeoAnalysis.single(imp, fp);
			String name = switch (m) {
			case RICHNESS -> "richness";
			case SHANNON -> "shdi";
			case SIMPSON -> "sidi";
			case EVENNESS -> "shei";
			case PROPORTION -> "pland" + classValue;
			default -> "majority";
			};
			res.setTitle(GeoAnalysis.base(imp) + "_" + name + "_w" + (2 * r + 1));
			GeoAnalysis.show(res);
			System.out.println("Moving window on " + imp.getTitle() + ": " + m.label + ", window " + (2 * r + 1) + " x " + (2 * r + 1) + " pixels");
		});
	}

	/* ---------------------------------------------------------------- helpers */

	private static boolean classified(Shell shell, ImagePlus imp, String title) {
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			GeoAnalysis.info(shell, title, "Please use a classified raster (a single band with classes, e.g. a land cover map), not an RGB image.");
			return false;
		}
		GeoReference g = GeoReference.of(imp);
		if (g.gt[2] != 0 || g.gt[4] != 0) {
			GeoAnalysis.info(shell, title, "The image is rotated: please use a north-up raster (Clip and Reproject).");
			return false;
		}
		return true;
	}

	private static Classes classes(ImagePlus imp, ImageProcessor ip, GeoReference g, boolean zeroNone) {
		float[] v = (float[]) ip.convertToFloat().getPixels();
		String u = g.unit.toLowerCase(java.util.Locale.ROOT);
		boolean feet = u.equals("ft") || u.startsWith("foot") || u.startsWith("feet");
		LandscapeMetrics.Grid grid = LandscapeMetrics.grid(v, ip.getWidth(), ip.getHeight(), g.gt, g.geographic, feet ? 0.3048 : 1, zeroNone);
		if (grid.classValues().length == 0) {
			throw new IllegalArgumentException("The image has no classes" + (zeroNone ? " (other than 0)" : "") + ".");
		}
		String note = g.geographic ? " (longitude/latitude: the cell sizes on a sphere)" : !feet && !u.isEmpty() && !u.equals("m") ? " (map units taken as meters)" : "";
		return new Classes(grid, note);
	}

	@FunctionalInterface
	private interface Work {
		void run() throws Exception;
	}

	/* In a job: an error is shown in a dialog */
	private static void run(String name, Shell shell, Work work) {
		Job job = new Job(name) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask(name, IProgressMonitor.UNKNOWN);
				try {
					work.run();
				} catch (Exception | LinkageError | OutOfMemoryError e) {
					String msg = e.getMessage() == null ? e.toString() : e.getMessage();
					Display.getDefault().asyncExec(() -> MessageDialog.openError(shell, "Landscape", msg));
				} finally {
					monitor.done();
				}
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}
}
