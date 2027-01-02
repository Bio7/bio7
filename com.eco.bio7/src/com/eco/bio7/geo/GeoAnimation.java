/*******************************************************************************
 * Copyright (c) 2007-2027 M. Austenfeld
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

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.spatial.Plot3D;
import com.eco.bio7.spatial.PlotRecorder;

import ij.ImagePlus;
import ij.ImageStack;
import ij.WindowManager;
import ij.gui.Roi;
import ij.measure.Calibration;
import ij.process.ImageProcessor;
import ij.process.LUT;

/**
 * A time series as an animated 3D plot: a raster over time (e.g., a series of
 * elevation models, water levels, temperatures) as a surface or a stack over
 * time (4D: slices and frames, e.g., a voxel model of a concentration; 5D with
 * the channels as isosurfaces). Each frame is a plot with the same axes and
 * colors; the recording is exported as an HTML page with WebGL (Play, timeline,
 * speed, the view can be rotated while it plays) or for Blender as an animation
 * (see PlotRecorder).
 */
final class GeoAnimation {

	private static final String TITLE = "3D Animation";
	private static final String[] KINDS = { "Surface over time (a raster with frames)", "Stack over time (4D: slices and frames)" };
	private static final String[] OUTPUTS = { "HTML page with WebGL (*.html)", "Blender animation (glTF and Python script)", "Both" };
	private static final String ALL_CHANNELS = "All channels (5D: an isosurface for each)";

	private GeoAnimation() {
	}

	static void open(Shell shell) {
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null || imp.getStackSize() < 2) {
			GeoAnalysis.info(shell, TITLE, "Please open a time series: an image with frames (e.g., elevation models of several years, water levels, "
					+ "temperatures) or a hyperstack with slices and frames (4D, e.g., a voxel model over time) or also channels (5D).");
			return;
		}
		if (imp.getType() == ImagePlus.COLOR_RGB) {
			GeoAnalysis.info(shell, TITLE, "Please use a time series of values (not RGB).");
			return;
		}
		int[] dims = imp.getDimensions();
		int nc = dims[2], nz = dims[3], nt = dims[4];
		/* The time: the frames, else the slices of an image without frames (a surface over time) */
		boolean framesAreTime = nt > 1;
		int times = framesAreTime ? nt : nz > 1 ? nz : nc;
		boolean stackPossible = nz > 1 && nt > 1;
		Calibration cal = imp.getCalibration();
		String zUnit = cal.getZUnit() == null || cal.getZUnit().isBlank() || cal.getZUnit().equals("pixel") ? "" : cal.getZUnit();
		List<String> channelItems = new ArrayList<>();
		for (int c = 1; c <= nc; c++) {
			String label = imp.getStack().getShortSliceLabel(imp.getStackIndex(c, 1, 1));
			channelItems.add("Channel " + c + (label != null && !label.isBlank() && nc > 1 ? ": " + label : ""));
		}
		if (nc > 1 && stackPossible) {
			channelItems.add(ALL_CHANNELS);
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, "The " + times + " time steps of " + imp.getTitle()
				+ " as an animated 3D plot (the same axes and colors in each frame): a surface over time (e.g., elevation models of several years, "
				+ "water levels) or a stack over time (4D, e.g., isosurfaces of a concentration in a voxel model; 5D: an isosurface for each channel). "
				+ "Exported as an HTML page (play it, rotate the view while it plays) or as a Blender animation (render a film).", "Record");
		int kind = d.choice("Animation:", stackPossible ? KINDS : new String[] { KINDS[0] }, 0,
				"A stack over time needs a hyperstack with slices and frames");
		int channel = d.choice("Channel:", channelItems.toArray(new String[0]), Math.max(0, imp.getC() - 1), null);
		int style = d.choice("Surface plot:", GeoPlot3D.TERRAIN_STYLES, 0, null);
		int stackPlot = d.choice("Stack plot:", GeoPlot3D.STACK_PLOTS, 0, null);
		int levels = d.text("Iso values:", "auto",
				"One or more values (e.g., 100, 250); all channels: one for all or one for each channel; auto: the median (or the quartiles) of the middle time step");
		int every = d.text("Every n-th slice:", "auto", "Planes and surfaces: every n-th slice (auto: at most 12)");
		int spacing = d.text("Slice distance" + (zUnit.isEmpty() ? "" : " (" + zUnit + ")") + ":", GeoPlot3D.format(cal.pixelDepth),
				"The distance of the slices (the voxel depth of the calibration)");
		int top = d.text("Height of the first slice:", "0", "z of the first slice (e.g., the surface height)");
		int down = d.check("Slices downwards (depth)", true, "The first slice on top, the next ones below (e.g., soil or earth profiles)");
		int ve = d.text("Vertical exaggeration:", "auto", "Only the drawing: the heights are drawn this many times steeper than they are, the numbers of the height axis stay the real heights. 1: true proportions (a large area looks flat). auto: the height range drawn about a tenth as long as the longer side (e.g., 10 for a 1\u00b0 tile of an elevation model)");
		int res = d.text("Resolution (cells):", "150", "The cells on the longer side (block means; more cells: more detail, larger files)");
		int map = d.choice("Color map:", GeoPlot3D.colorMaps(), 0, null);
		int opacity = d.text("Opacity (0-1):", "0.75", "Stacks: transparent layers show the ones behind them");
		int range = d.text("Time steps:", "1-" + times, "The first and the last time step (e.g., 1-" + times + ")");
		int step = d.text("Every n-th time step:", "1", null);
		int fps = d.text("Speed (frames per second):", "5", null);
		int loop = d.check("Loop", true, "The HTML page plays the recording again from the start");
		int live = d.check("Show the frames in the 3D view while recording", true, "A visual feedback (a bit slower)");
		int output = d.choice("Export:", OUTPUTS, 0, null);
		d.onChange(x -> {
			boolean stack = stackPossible && KINDS[1].equals(x.live(kind));
			int p = Arrays.asList(GeoPlot3D.STACK_PLOTS).indexOf(x.live(stackPlot));
			boolean all = ALL_CHANNELS.equals(x.live(channel));
			x.enable(channel, nc > 1);
			x.enable(style, !stack);
			x.enable(stackPlot, stack && !all);
			x.enable(levels, stack && (all || p <= 1));
			x.enable(every, stack && !all && p >= 2);
			x.enable(spacing, stack && (all || p <= 2));
			x.enable(top, stack && (all || p <= 2));
			x.enable(down, stack && (all || p <= 2));
			x.enable(opacity, stack);
		});
		if (d.open() != Window.OK) {
			return;
		}
		boolean stack = stackPossible && d.index(kind) == 1;
		boolean all = stack && ALL_CHANNELS.equals(d.get(channel));
		int c = all ? 0 : Math.min(nc, d.index(channel) + 1);
		int styleIndex = d.index(style), pk = d.index(stackPlot);
		String levelText = d.get(levels).trim(), everyText = d.get(every).trim();
		double dz = d.number(spacing, cal.pixelDepth), z0 = d.number(top, 0);
		boolean downwards = d.bool(down);
		String veText = d.get(ve);
		int cells = (int) Math.max(5, Math.min(1000, d.number(res, 150)));
		int[] ramp = GeoPlot3D.ramp(d.get(map), imp);
		double alpha = Math.max(0.05, Math.min(1, d.number(opacity, 0.75)));
		int[] fromTo = fromTo(d.get(range), times);
		int stepT = (int) Math.max(1, d.number(step, 1));
		double speed = Math.max(0.5, Math.min(60, d.number(fps, 5)));
		boolean loopIt = d.bool(loop), showLive = d.bool(live);
		int out = d.index(output);
		List<Integer> ts = new ArrayList<>();
		for (int t = fromTo[0]; t <= fromTo[1]; t += stepT) {
			ts.add(t);
		}
		if (ts.size() < 2) {
			GeoAnalysis.info(shell, TITLE, "Please choose at least two time steps.");
			return;
		}
		/* The file */
		FileDialog fd = new FileDialog(shell, SWT.SAVE);
		fd.setText(TITLE + ": Export");
		boolean html = out != 1;
		fd.setFilterExtensions(new String[] { html ? "*.html" : "*.glb" });
		fd.setFilterNames(new String[] { html ? "HTML page with WebGL (*.html)" : "Blender: glTF and Python script (*.glb, *.py)" });
		fd.setOverwrite(true);
		String base = imp.getTitle().replaceAll("\\.[A-Za-z0-9]{2,4}$", "").replaceAll("[^A-Za-z0-9_\\- ]", "").trim().replace(' ', '_');
		fd.setFileName((base.isEmpty() ? "Animation" : base) + "_animation" + (html ? ".html" : ".glb"));
		String chosen = fd.open();
		if (chosen == null) {
			return;
		}
		String file = chosen.toLowerCase().endsWith(html ? ".html" : ".glb") ? chosen : chosen + (html ? ".html" : ".glb");
		Roi sel = imp.getRoi();
		Rectangle r = sel != null && sel.isArea() ? sel.getBounds().intersection(new Rectangle(0, 0, imp.getWidth(), imp.getHeight()))
				: new Rectangle(0, 0, imp.getWidth(), imp.getHeight());
		String levelsIn = levelText;
		GeoPlot3D.job(shell, TITLE + ": " + imp.getTitle(), monitor -> {
			monitor.beginTask("Recording " + ts.size() + " frames", ts.size() + 2);
			String lvText = levelsIn;
			double nd = GeoPlot3D.noData(imp);
			ImageStack st = imp.getStack();
			/* The range of all frames (the same axes and colors) */
			monitor.subTask("The value range of all time steps");
			double[] fixed = null;
			double[][] channelLevels = null;
			if (!stack) {
				List<ImageProcessor> l = new ArrayList<>();
				for (int t : ts) {
					l.add(st.getProcessor(index(imp, framesAreTime, c, t)));
				}
				fixed = range(l, r, nd);
			} else if (!all) {
				List<ImageProcessor> l = new ArrayList<>();
				for (int t : ts) {
					l.addAll(planes(imp, c, t));
				}
				fixed = range(l, r, nd);
				if (pk <= 1) {
					/* The iso values of the middle time step (the same in each frame) */
					double[] lv = GeoPlot3D.isoLevels(lvText, values(planes(imp, c, ts.get(ts.size() / 2)), r, nd), pk == 1 ? 3 : 1);
					if (lv.length == 0) {
						return "No iso value (the stack has no values).";
					}
					lvText = join(lv);
				}
			} else {
				channelLevels = new double[nc][];
				double[] given = GeoPlot3D.isoLevels(lvText, new float[0], 1);
				for (int k = 1; k <= nc; k++) {
					double[] lv = given.length == nc ? new double[] { given[k - 1] }
							: given.length > 0 ? new double[] { given[0] }
									: GeoPlot3D.isoLevels("", values(planes(imp, k, ts.get(ts.size() / 2)), r, nd), 1);
					channelLevels[k - 1] = lv;
				}
			}
			if (fixed == null && !all) {
				return "The time series has no values.";
			}
			monitor.worked(1);
			PlotRecorder recorder = new PlotRecorder().speed(speed).loop(loopIt).blender(out != 0);
			String levelsFixed = lvText;
			int n = 0;
			for (int t : ts) {
				if (monitor.isCanceled()) {
					return null;
				}
				String label = timeLabel(imp, framesAreTime, c == 0 ? 1 : c, t);
				monitor.subTask("Frame " + (++n) + " of " + ts.size() + ": " + label);
				Plot3D plot;
				if (!stack) {
					ImageProcessor ip = st.getProcessor(index(imp, framesAreTime, c, t));
					plot = GeoReference.of(imp) != null
							? GeoPlot3D.terrainPlot(imp, ip, r, null, cells, veText, styleIndex, null, ramp, 0, List.of(), false, "", fixed, GeoPlot3D.FLOOR_DISTANCE)
							: GeoPlot3D.stackPlot(imp, List.of(ip), List.of(label), r, cal, 3, "", "1", 1, 0, false, veText, cells, ramp, 1,
									zUnit, fixed);
				} else if (!all) {
					List<ImageProcessor> ips = planes(imp, c, t);
					List<String> labels = new ArrayList<>();
					for (int z = 1; z <= nz; z++) {
						String l = st.getShortSliceLabel(imp.getStackIndex(c, z, t));
						labels.add(l == null || l.isBlank() ? "Slice " + z : l);
					}
					plot = GeoPlot3D.stackPlot(imp, ips, labels, r, cal, pk, levelsFixed, everyText, dz, z0, downwards, veText, cells, ramp, alpha, zUnit,
							fixed);
				} else {
					plot = channelsPlot(imp, t, r, cal, channelLevels, dz, z0, downwards, veText, cells, alpha, zUnit);
				}
				plot.title(GeoPlot3D.plain(imp.getTitle()) + "   " + GeoPlot3D.plain(label));
				recorder.frame(plot);
				if (showLive) {
					plot.exportAction(true).show();
				}
				monitor.worked(1);
			}
			monitor.subTask("Writing " + file);
			String script = null;
			String glb = file;
			if (out != 1) {
				recorder.export(file);
			}
			if (out != 0) {
				if (out == 2) {
					glb = file.replaceAll("(?i)\\.html?$", "") + ".glb";
				}
				script = recorder.exportBlender(glb);
			}
			monitor.done();
			String scriptPath = script, glbPath = glb;
			Display.getDefault().asyncExec(() -> finished(shell, out, file, glbPath, scriptPath, ts.size()));
			return null;
		});
	}

	/* The message at the end (and the page in the web browser if confirmed) */
	private static void finished(Shell shell, int out, String file, String glb, String script, int frames) {
		String blender = "Blender: " + glb + "\n" + script + "\nIn Blender run the script (Scripting - Open - Run Script): the frames are the timeline of Blender.";
		if (out == 1) {
			org.eclipse.jface.dialogs.MessageDialog.openInformation(shell, TITLE, frames + " frames exported.\n\n" + blender);
			return;
		}
		if (org.eclipse.jface.dialogs.MessageDialog.openQuestion(shell, TITLE,
				frames + " frames exported:\n" + file + (out == 2 ? "\n\n" + blender : "") + "\n\nOpen the page in the web browser?")) {
			org.eclipse.swt.program.Program.launch(file);
		}
	}

	/* The stack index of a time step (c: the channel, 0 as 1) */
	private static int index(ImagePlus imp, boolean framesAreTime, int c, int t) {
		int ch = Math.max(1, c);
		if (framesAreTime) {
			return imp.getStackIndex(ch, imp.getNSlices() > 1 ? imp.getZ() : 1, t);
		}
		return imp.getNSlices() > 1 ? imp.getStackIndex(ch, t, 1) : imp.getStackIndex(t, 1, 1);
	}

	/* The slices of a channel at a time step */
	private static List<ImageProcessor> planes(ImagePlus imp, int c, int t) {
		List<ImageProcessor> l = new ArrayList<>();
		for (int z = 1; z <= imp.getNSlices(); z++) {
			l.add(imp.getStack().getProcessor(imp.getStackIndex(c, z, t)));
		}
		return l;
	}

	/* The label of a time step: the slice label, the time of the calibration or the number */
	static String timeLabel(ImagePlus imp, boolean framesAreTime, int c, int t) {
		String l = imp.getStack().getShortSliceLabel(index(imp, framesAreTime, c, t));
		if (l != null && !l.isBlank() && !(framesAreTime && imp.getNSlices() > 1)) {
			return l;
		}
		Calibration cal = imp.getCalibration();
		if (framesAreTime && cal.frameInterval > 0) {
			String unit = cal.getTimeUnit() == null || cal.getTimeUnit().equals("sec") && cal.frameInterval >= 60 ? "" : cal.getTimeUnit();
			return "t = " + GeoPlot3D.format((t - 1) * cal.frameInterval) + (unit.isEmpty() ? "" : " " + unit);
		}
		return (framesAreTime ? "Frame " : "Time step ") + t;
	}

	/* The first and the last time step of a text (e.g., 1-10) */
	static int[] fromTo(String text, int times) {
		int a = 1, b = times;
		String[] p = text.trim().split("\\s*[-:;,]\\s*");
		try {
			if (p.length >= 1 && !p[0].isBlank()) {
				a = Integer.parseInt(p[0].trim());
			}
			if (p.length >= 2 && !p[1].isBlank()) {
				b = Integer.parseInt(p[1].trim());
			}
		} catch (NumberFormatException e) {
			/* All */
		}
		a = Math.max(1, Math.min(times, a));
		b = Math.max(a, Math.min(times, b));
		return new int[] { a, b };
	}

	/* The range of the values (without nodata) in the rectangle of all processors, null without values */
	static double[] range(List<ImageProcessor> ips, Rectangle r, double nd) {
		double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
		for (ImageProcessor ip : ips) {
			int s = Math.max(1, (int) Math.sqrt((double) r.width * r.height / 1e6));
			for (int y = r.y; y < r.y + r.height; y += s) {
				for (int x = r.x; x < r.x + r.width; x += s) {
					double v = ip.getPixelValue(x, y);
					if (Double.isFinite(v) && (Double.isNaN(nd) || v != nd)) {
						min = Math.min(min, v);
						max = Math.max(max, v);
					}
				}
			}
		}
		if (min > max) {
			return null;
		}
		return max > min ? new double[] { min, max } : new double[] { min - 0.5, max + 0.5 };
	}

	/* The values (a sample of at most about 2 million, nodata as NaN) of the processors in the rectangle */
	private static float[] values(List<ImageProcessor> ips, Rectangle r, double nd) {
		long all = (long) r.width * r.height * ips.size();
		int s = Math.max(1, (int) Math.ceil(Math.sqrt(all / 2e6)));
		List<float[]> parts = new ArrayList<>();
		int n = 0;
		for (ImageProcessor ip : ips) {
			float[] f = new float[((r.width + s - 1) / s) * ((r.height + s - 1) / s)];
			int k = 0;
			for (int y = r.y; y < r.y + r.height; y += s) {
				for (int x = r.x; x < r.x + r.width; x += s) {
					float v = ip.getPixelValue(x, y);
					f[k++] = !Double.isNaN(nd) && v == nd ? Float.NaN : v;
				}
			}
			parts.add(Arrays.copyOf(f, k));
			n += k;
		}
		float[] out = new float[n];
		int o = 0;
		for (float[] p : parts) {
			System.arraycopy(p, 0, out, o, p.length);
			o += p.length;
		}
		return out;
	}

	private static String join(double[] v) {
		StringBuilder b = new StringBuilder();
		for (double d : v) {
			b.append(b.length() > 0 ? ", " : "").append(d);
		}
		return b.toString();
	}

	/* The color of a channel: its lookup table (if it has a color), else a color of the categories */
	private static int channelColor(ImagePlus imp, int c) {
		LUT[] luts = imp.getLuts();
		if (luts != null && c - 1 < luts.length) {
			int rgb = luts[c - 1].getRGB(255) & 0xffffff;
			int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
			if (!(r == g && g == b)) {
				return rgb;
			}
		}
		return Plot3D.CATEGORY_COLORS[(c - 1) % Plot3D.CATEGORY_COLORS.length];
	}

	/* A time step of a 5D hyperstack: an isosurface for each channel (the same axes in each frame) */
	static Plot3D channelsPlot(ImagePlus imp, int t, Rectangle r, Calibration cal, double[][] levels, double dz, double z0, boolean downwards,
			String veText, int cells, double alpha, String zUnit) {
		int nc = imp.getNChannels(), nz = imp.getNSlices();
		GeoReference g = GeoReference.of(imp);
		double[] calXY = { cal.pixelWidth, cal.pixelHeight };
		int step = GeoPlot3D.step(r, cells);
		double nd = GeoPlot3D.noData(imp);
		double[] zs = new double[nz];
		for (int k = 0; k < nz; k++) {
			zs[k] = downwards ? z0 - k * dz : z0 + k * dz;
		}
		Plot3D plot = new Plot3D();
		double[] x = null, y = null;
		for (int c = 1; c <= nc; c++) {
			List<GeoPlot3D.Grid> grids = new ArrayList<>();
			for (ImageProcessor ip : planes(imp, c, t)) {
				grids.add(GeoPlot3D.grid(ip, nd, r, null, step, g != null ? g.gt : null, calXY));
			}
			if (x == null) {
				x = grids.get(0).x();
				y = grids.get(0).y();
				if (x.length < 2 || y.length < 2) {
					throw new IllegalStateException("The area is too small.");
				}
				double[] m = g != null ? GeoPlot3D.metres(g, x, y) : new double[] { 1, 1 };
				double groundX = Math.abs(x[x.length - 1] - x[0]) * m[0], groundY = Math.abs(y[y.length - 1] - y[0]) * m[1];
				double factor = GeoPlot3D.exaggeration(veText, Math.max(groundX, groundY), Math.abs(zs[nz - 1] - zs[0]));
				String[] at = GeoPlot3D.axisTitles(g, "Height" + (zUnit.isEmpty() ? "" : " [" + zUnit + "]"));
				plot.axisTitles(at[0], at[1], at[2]);
				boolean extended = GeoPlot3D.aspect(plot, groundX, groundY, Math.min(zs[0], zs[nz - 1]), Math.max(zs[0], zs[nz - 1]), factor, !downwards);
				/* The same z axis in each frame (an isosurface may not reach the top or the bottom) */
				if (!extended) plot.zRange(Math.min(zs[0], zs[nz - 1]), Math.max(zs[0], zs[nz - 1]) + (zs[0] == zs[nz - 1] ? 1 : 0));
			}
			double[] zAsc = new double[nz];
			float[] vol = GeoPlot3D.volume(grids, zs, zAsc);
			String name = imp.getStack().getShortSliceLabel(imp.getStackIndex(c, 1, t));
			name = name == null || name.isBlank() ? "Channel " + c : GeoPlot3D.plain(name);
			for (double level : levels[c - 1]) {
				plot.add(Plot3D.isosurface(x, y, zAsc, vol, level).color(channelColor(imp, c)).alpha(alpha).label(name + " \u2265 " + GeoPlot3D.format(level)));
			}
		}
		return plot;
	}
}
