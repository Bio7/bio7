/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * Contributors:
 * Marcel Austenfeld - initial API and implementation
 *******************************************************************************/
package com.eco.bio7.simulation;

import java.util.List;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;

import com.eco.bio7.collection.CustomView;

/**
 * The live charts of a simulation in Bio7 (the panel "Charts" below the display
 * of the model in the Custom perspective): the line charts of chart(...), the
 * XY charts of chartXY(...) and the bar charts of chartBars(...).
 */
final class ChartDisplay {

	/** The panel of the charts in the Custom perspective (below the display on the right). */
	static final String PANEL = "subRightBottom";

	private static final RGB[] CATEGORY = { new RGB(0x1f, 0x77, 0xb4), new RGB(0xff, 0x7f, 0x0e), new RGB(0x2c, 0xa0, 0x2c), new RGB(0xd6, 0x27, 0x28), new RGB(0x94, 0x67, 0xbd),
			new RGB(0x8c, 0x56, 0x4b), new RGB(0xe3, 0x77, 0xc2), new RGB(0x7f, 0x7f, 0x7f), new RGB(0xbc, 0xbd, 0x22), new RGB(0x17, 0xbe, 0xcf) };

	private static Canvas canvas;
	private static volatile List<ChartData> charts = List.of();
	private static volatile long last;
	private static volatile boolean pending, later;

	private ChartDisplay() {
	}

	/** Shows the charts of the model (at most about 7 times per second; nothing without charts). */
	static void update(Simulation model) {
		if (!Simulation.hasDisplay()) {
			return;
		}
		/* At most about 7 times per second (the charts are copied only then: not in each step of a fast simulation) */
		long now = System.currentTimeMillis();
		if (pending || now - last < 150 && model.t > 0 && !charts.isEmpty()) {
			/* Later once more: the last values are shown (e.g., after a pause) */
			if (!later) {
				later = true;
				Simulation.ui(() -> org.eclipse.swt.widgets.Display.getCurrent().timerExec(160, () -> {
					later = false;
					update(model);
				}));
			}
			return;
		}
		List<ChartData> c = model.getCharts();
		/* A model with charts: the view is shown at the start (no change of the layout with the first values) */
		boolean wanted = !c.isEmpty() || model.usesCharts();
		if (!wanted && charts.isEmpty() && (canvas == null || canvas.isDisposed())) {
			return;
		}
		charts = c;
		last = now;
		pending = true;
		Simulation.ui(() -> {
			pending = false;
			show(model);
		});
	}

	private static void show(Simulation model) {
		if (charts.isEmpty() && !model.usesCharts()) {
			if (canvas != null && !canvas.isDisposed()) {
				canvas.redraw();
			}
			return;
		}
		if (canvas == null || canvas.isDisposed()) {
			Composite parent = new CustomView().getComposite(model.arrangeViews ? PANEL : "Charts");
			if (parent == null || parent.isDisposed()) {
				return;
			}
			if (model.arrangeViews) {
				com.eco.bio7.collection.Work.renamePanelTab(parent, "Charts");
			}
			parent.setLayout(new FillLayout());
			canvas = new Canvas(parent, SWT.DOUBLE_BUFFERED);
			canvas.addListener(SWT.Paint, com.eco.bio7.util.SafeEvents.guard("ChartDisplay painting", e -> paint(e.gc, canvas.getSize())));
			canvas.addListener(SWT.Resize, e -> canvas.redraw());
			parent.layout(true, true);
			/* Beside the display (below the editor) */
			if (model.arrangeViews) {
				SimulationLayout.chartsBeside();
			}
		}
		canvas.redraw();
	}

	/* All charts in a grid (two columns for more than one chart) */
	private static void paint(GC gc, Point size) {
		Color bg = canvas.getBackground(), fg = canvas.getForeground();
		gc.setBackground(bg);
		gc.fillRectangle(0, 0, size.x, size.y);
		List<ChartData> list = charts;
		if (list.isEmpty()) {
			gc.setForeground(canvas.getForeground());
			gc.drawText("The charts of the model are shown when the simulation runs.", 12, 10, true);
			return;
		}
		gc.setAntialias(SWT.ON);
		gc.setTextAntialias(SWT.ON);
		int cols = list.size() > 1 && size.x > 520 ? 2 : 1, rows = (list.size() + cols - 1) / cols;
		int cw = size.x / cols, ch = size.y / rows;
		for (int i = 0; i < list.size(); i++) {
			/* Each chart in its cell (a long legend does not reach into the next chart) */
			gc.setClipping((i % cols) * cw, (i / cols) * ch, cw, ch);
			chart(gc, list.get(i), (i % cols) * cw, (i / cols) * ch, cw, ch, fg);
		}
		gc.setClipping((org.eclipse.swt.graphics.Rectangle) null);
	}

	/* The height of a row of a legend: 18 pixels, less (at least 14) if the legend is higher than the chart and its margin */
	private static int row(int top, int bottom, int n) {
		return Math.max(14, Math.min(18, (bottom + 20 - top) / Math.max(1, n)));
	}

	/* An entry of a legend only if it fits completely in the cell of the chart (bottom: 22 pixels above the end of the cell) */
	private static boolean legendFits(int top, int bottom, int k, int n) {
		return top + k * row(top, bottom, n) + 14 <= bottom + 22;
	}

	private static void chart(GC gc, ChartData c, int x0, int y0, int w, int h, Color fg) {
		Color muted = new Color(blend(fg.getRGB(), canvas.getBackground().getRGB(), 0.55)), grid = new Color(blend(fg.getRGB(), canvas.getBackground().getRGB(), 0.85));
		int left = x0 + 54, right = x0 + w - 130, top = y0 + 22, bottom = y0 + h - 22;
		/* Bars whose labels do not fit below them: numbers below the bars and a legend on the right (as wide as its texts) */
		boolean legend = false;
		if (ChartData.BARS.equals(c.kind)) {
			int n = Math.min(c.labels.length, c.values.length), widest = 0;
			for (int i = 0; i < n; i++) {
				widest = Math.max(widest, gc.textExtent(c.labels[i]).x);
			}
			if (n > 0 && widest * 1.15 > (x0 + w - 24 - left) / (double) n) {
				legend = true;
				right = x0 + w - Math.min(w / 2, widest + gc.textExtent("99: : 100.0").x + 24);
			} else {
				right = x0 + w - 24;
			}
		} else if (ChartData.HISTOGRAM.equals(c.kind)) {
			right = x0 + w - 24;
		}
		if (right - left < 40 || bottom - top < 30) {
			return;
		}
		gc.setForeground(fg);
		String title = c.title.isEmpty() ? String.join(", ", c.series.keySet()) : c.title;
		gc.drawText(title, x0 + 10, y0 + 4, true);
		if (ChartData.PIE.equals(c.kind)) {
			pie(gc, c, x0 + 10, top, right, bottom, fg);
			muted.dispose();
			grid.dispose();
			return;
		}
		gc.setForeground(grid);
		gc.drawRectangle(left, top, right - left, bottom - top);
		if (ChartData.BARS.equals(c.kind)) {
			bars(gc, c, left, top, right, bottom, fg, muted, grid, legend);
			return;
		}
		if (ChartData.HISTOGRAM.equals(c.kind)) {
			histogram(gc, c, left, top, right, bottom, muted, grid);
			muted.dispose();
			grid.dispose();
			return;
		}
		if (ChartData.STACKED.equals(c.kind)) {
			stacked(gc, c, left, top, right, bottom, fg, muted, grid);
			muted.dispose();
			grid.dispose();
			return;
		}
		double xmin = Double.MAX_VALUE, xmax = -Double.MAX_VALUE, ymin = Double.MAX_VALUE, ymax = -Double.MAX_VALUE;
		for (List<double[]> s : c.series.values()) {
			for (double[] q : s) {
				xmin = Math.min(xmin, q[0]);
				xmax = Math.max(xmax, q[0]);
				ymin = Math.min(ymin, q[1]);
				ymax = Math.max(ymax, q[1]);
			}
		}
		if (xmin == Double.MAX_VALUE) {
			return;
		}
		if (xmax == xmin) {
			xmax = xmin + 1;
		}
		if (ymax == ymin) {
			ymax += 1;
			ymin -= 1;
		}
		double pad = (ymax - ymin) * 0.05;
		ymin -= pad;
		ymax += pad;
		axes(gc, left, top, right, bottom, xmin, xmax, ymin, ymax, muted, grid);
		boolean points = ChartData.POINTS.equals(c.kind);
		int k = 0;
		for (Map.Entry<String, List<double[]>> e : c.series.entrySet()) {
			Color col = new Color(color(c, k));
			gc.setForeground(col);
			gc.setLineWidth(2);
			List<double[]> s = e.getValue();
			if (points) {
				/* A scatter plot: dots with a ring of the background (overlapping points stay visible) */
				gc.setBackground(col);
				gc.setForeground(canvas.getBackground());
				gc.setLineWidth(1);
				for (double[] q : s) {
					int px = (int) (left + (q[0] - xmin) / (xmax - xmin) * (right - left)), py = (int) (bottom - (q[1] - ymin) / (ymax - ymin) * (bottom - top));
					gc.fillOval(px - 4, py - 4, 9, 9);
					gc.drawOval(px - 4, py - 4, 9, 9);
				}
				if (legendFits(top, bottom, k, c.series.size())) {
					gc.fillRectangle(right + 10, top + k * row(top, bottom, c.series.size()) + 2, 11, 9);
					gc.setForeground(fg);
					gc.drawText(e.getKey() + " (" + s.size() + ")", right + 25, top + k * row(top, bottom, c.series.size()) - 2, true);
				}
				col.dispose();
				k++;
				continue;
			}
			int step = Math.max(1, s.size() / 1500);
			int[] pts = new int[(s.size() + step - 1) / step * 2];
			int n = 0;
			for (int i = 0; i < s.size(); i += step) {
				pts[n++] = (int) (left + (s.get(i)[0] - xmin) / (xmax - xmin) * (right - left));
				pts[n++] = (int) (bottom - (s.get(i)[1] - ymin) / (ymax - ymin) * (bottom - top));
			}
			if (n >= 4) {
				gc.drawPolyline(java.util.Arrays.copyOf(pts, n));
			}
			if (ChartData.XY.equals(c.kind) && n >= 2) {
				gc.setBackground(col);
				gc.fillOval(pts[n - 2] - 3, pts[n - 1] - 3, 7, 7);
			}
			gc.setLineWidth(1);
			gc.setBackground(col);
			if (legendFits(top, bottom, k, c.series.size())) {
				gc.fillRectangle(right + 10, top + k * row(top, bottom, c.series.size()) + 2, 11, 9);
				gc.setForeground(fg);
				double lastValue = s.isEmpty() ? 0 : s.get(s.size() - 1)[1];
				gc.drawText(e.getKey() + ": " + SimulationSettings.format(lastValue, Math.abs(lastValue) >= 100 ? 1 : 0.001, false), right + 25, top + k * row(top, bottom, c.series.size()) - 2, true);
			}
			col.dispose();
			k++;
		}
		muted.dispose();
		grid.dispose();
	}

	/* The color k of the chart: its own colors (repeated) or the palette */
	private static RGB color(ChartData c, int k) {
		if (c.colors.length > 0) {
			int rgb = Simulation.rgb(c.colors[k % c.colors.length]);
			return new RGB((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255);
		}
		return CATEGORY[k % CATEGORY.length];
	}

	private static void bars(GC gc, ChartData c, int left, int top, int right, int bottom, Color fg, Color muted, Color grid, boolean legend) {
		int n = Math.min(c.labels.length, c.values.length);
		if (n == 0) {
			return;
		}
		double ymax = 0, ymin = 0;
		for (int i = 0; i < n; i++) {
			ymax = Math.max(ymax, c.values[i]);
			ymin = Math.min(ymin, c.values[i]);
		}
		if (ymax == ymin) {
			ymax = ymin + 1;
		}
		axes(gc, left, top, right, bottom, Double.NaN, Double.NaN, ymin, ymax * 1.05, muted, grid);
		double bw = (right - left) / (double) n;
		Color col = new Color(color(c, 0));
		gc.setBackground(col);
		int zero = (int) (bottom - (0 - ymin) / (ymax * 1.05 - ymin) * (bottom - top));
		/* Every k-th label if they do not fit */
		int widest = 0;
		for (int i = 0; i < n; i++) {
			widest = Math.max(widest, gc.textExtent(c.labels[i]).x);
		}
		int every = (int) Math.max(1, Math.ceil(widest * 1.15 / bw));
		for (int i = 0; i < n; i++) {
			int y = (int) (bottom - (c.values[i] - ymin) / (ymax * 1.05 - ymin) * (bottom - top));
			int x = (int) (left + i * bw + bw * 0.15);
			if (c.colors.length > 1) {
				/* A color for each bar */
				col.dispose();
				col = new Color(color(c, i));
				gc.setBackground(col);
			}
			gc.fillRectangle(x, Math.min(y, zero), (int) Math.max(1, bw * 0.7), Math.abs(zero - y));
			gc.setForeground(muted);
			if (legend) {
				/* The number of the bar below it, the label in the legend: a color, the number, the label and the value */
				String number = String.valueOf(i + 1);
				Point e = gc.textExtent(number);
				if (bw >= e.x * 1.2 || i % 2 == 0) {
					gc.drawText(number, (int) (left + i * bw + bw / 2 - e.x / 2), bottom + 3, true);
				}
				int row = Math.max(12, Math.min(18, (bottom - top + 18) / n)), ly = top + i * row;
				if (ly + 14 <= bottom + 22) {
					gc.fillRectangle(right + 10, ly + 2, 11, 9);
					gc.setForeground(fg);
					gc.drawText(number + " " + c.labels[i] + ": " + SimulationSettings.format(c.values[i], Math.abs(c.values[i]) >= 100 ? 1 : 0.1, false), right + 25, ly - 2, true);
				}
				continue;
			}
			Point e = gc.textExtent(c.labels[i]);
			if (i % every == 0) {
				gc.drawText(c.labels[i], (int) (left + i * bw + bw / 2 - e.x / 2), bottom + 3, true);
			}
		}
		col.dispose();
	}

	/* The slices of a pie chart: more than six the five largest and "Other" */
	static String[] pieLabels(ChartData c, double[][] values) {
		int n = Math.min(c.labels.length, c.values.length);
		Integer[] order = new Integer[n];
		for (int i = 0; i < n; i++) {
			order[i] = i;
		}
		if (n <= 6) {
			double[] v = new double[n];
			for (int i = 0; i < n; i++) {
				v[i] = Math.max(0, c.values[i]);
			}
			values[0] = v;
			return java.util.Arrays.copyOf(c.labels, n);
		}
		java.util.Arrays.sort(order, (a, b) -> Double.compare(c.values[b], c.values[a]));
		String[] labels = new String[6];
		double[] v = new double[6];
		for (int i = 0; i < n; i++) {
			if (i < 5) {
				labels[i] = c.labels[order[i]];
				v[i] = Math.max(0, c.values[order[i]]);
			} else {
				v[5] += Math.max(0, c.values[order[i]]);
			}
		}
		labels[5] = "Other";
		values[0] = v;
		return labels;
	}

	/* A donut: the slices clockwise from the top, a gap of the background between them, the legend with the shares on the right */
	private static void pie(GC gc, ChartData c, int left, int top, int right, int bottom, Color fg) {
		double[][] holder = new double[1][];
		String[] labels = pieLabels(c, holder);
		double[] v = holder[0];
		double total = 0;
		for (double d : v) {
			total += d;
		}
		int n = labels.length;
		if (n == 0 || total <= 0) {
			return;
		}
		int legendWidth = 0;
		for (int i = 0; i < n; i++) {
			legendWidth = Math.max(legendWidth, gc.textExtent(labels[i] + ": 100.0 %").x);
		}
		int lx = Math.max(left + 60, right + 130 - legendWidth - 30);
		int d = Math.min(lx - left - 20, bottom - top), cx = left + 10 + d / 2, cy = top + (bottom - top) / 2;
		if (d < 30) {
			return;
		}
		Color bg = canvas.getBackground();
		double start = 90;
		boolean other = labels[n - 1].equals("Other") && c.labels.length > 6;
		for (int i = 0; i < n; i++) {
			double arc = v[i] / total * 360;
			Color col = other && i == n - 1 ? new Color(127, 127, 127) : new Color(color(c, i));
			gc.setBackground(col);
			gc.fillArc(cx - d / 2, cy - d / 2, d, d, (int) Math.round(start), -(int) Math.round(arc));
			int ly = top + i * row(top, bottom, n);
			if (legendFits(top, bottom, i, n)) {
				gc.fillRectangle(lx, ly + 2, 11, 9);
				gc.setForeground(fg);
				gc.drawText(labels[i] + ": " + SimulationSettings.format(100 * v[i] / total, 0.1, false) + " %", lx + 15, ly - 2, true);
			}
			col.dispose();
			start -= arc;
		}
		/* The gaps between the slices and the hole */
		gc.setForeground(bg);
		gc.setLineWidth(2);
		start = 90;
		for (int i = 0; i < n && n > 1; i++) {
			double a = Math.toRadians(start);
			gc.drawLine(cx, cy, cx + (int) Math.round(Math.cos(a) * d / 2), cy - (int) Math.round(Math.sin(a) * d / 2));
			start -= v[i] / total * 360;
		}
		gc.setLineWidth(1);
		gc.setBackground(bg);
		int hole = (int) (d * 0.55);
		gc.fillOval(cx - hole / 2, cy - hole / 2, hole, hole);
	}

	/* The bins of a histogram: touching bars (a gap of a pixel), the values on the x axis */
	private static void histogram(GC gc, ChartData c, int left, int top, int right, int bottom, Color muted, Color grid) {
		int n = c.values.length;
		if (n == 0) {
			return;
		}
		double ymax = 0;
		for (double v : c.values) {
			ymax = Math.max(ymax, v);
		}
		if (ymax == 0) {
			ymax = 1;
		}
		axes(gc, left, top, right, bottom, c.lo, c.hi, 0, ymax * 1.05, muted, grid);
		Color col = new Color(color(c, 0));
		gc.setBackground(col);
		double bw = (right - left) / (double) n;
		for (int i = 0; i < n; i++) {
			int y = (int) (bottom - c.values[i] / (ymax * 1.05) * (bottom - top));
			int x = (int) Math.round(left + i * bw);
			gc.fillRectangle(x + 1, y, Math.max(1, (int) Math.round(left + (i + 1) * bw) - x - 1), bottom - y);
		}
		col.dispose();
	}

	/* Stacked areas: the series added in their order (the top line is the total), the legend with the last values */
	private static void stacked(GC gc, ChartData c, int left, int top, int right, int bottom, Color fg, Color muted, Color grid) {
		List<List<double[]>> list = new java.util.ArrayList<>(c.series.values());
		List<String> names = new java.util.ArrayList<>(c.series.keySet());
		int steps = 0;
		for (List<double[]> s : list) {
			steps = Math.max(steps, s.size());
		}
		if (steps == 0) {
			return;
		}
		/* The steps of the longest series: x and the cumulated values (a series without a value in a step: 0) */
		double[] xs = new double[steps];
		double[][] cum = new double[list.size()][steps];
		for (int k = 0; k < list.size(); k++) {
			List<double[]> s = list.get(k);
			int offset = steps - s.size();
			for (int i = 0; i < steps; i++) {
				double v = i >= offset ? s.get(i - offset)[1] : 0;
				if (i >= offset) {
					xs[i] = s.get(i - offset)[0];
				}
				cum[k][i] = (k > 0 ? cum[k - 1][i] : 0) + (Double.isNaN(v) ? 0 : Math.max(0, v));
			}
		}
		double ymax = 0, xmin = xs[0], xmax = xs[steps - 1];
		for (int i = 0; i < steps; i++) {
			ymax = Math.max(ymax, cum[list.size() - 1][i]);
		}
		if (ymax == 0) {
			ymax = 1;
		}
		if (xmax == xmin) {
			xmax = xmin + 1;
		}
		axes(gc, left, top, right, bottom, xmin, xmax, 0, ymax * 1.05, muted, grid);
		int every = Math.max(1, steps / 1500);
		for (int k = 0; k < list.size(); k++) {
			List<Integer> idx = new java.util.ArrayList<>();
			for (int i = 0; i < steps; i += every) {
				idx.add(i);
			}
			if (idx.get(idx.size() - 1) != steps - 1) {
				idx.add(steps - 1);
			}
			int[] poly = new int[idx.size() * 4];
			int m = 0;
			for (int i : idx) {
				poly[m++] = (int) (left + (xs[i] - xmin) / (xmax - xmin) * (right - left));
				poly[m++] = (int) (bottom - cum[k][i] / (ymax * 1.05) * (bottom - top));
			}
			for (int j = idx.size() - 1; j >= 0; j--) {
				int i = idx.get(j);
				poly[m++] = (int) (left + (xs[i] - xmin) / (xmax - xmin) * (right - left));
				poly[m++] = (int) (bottom - (k > 0 ? cum[k - 1][i] : 0) / (ymax * 1.05) * (bottom - top));
			}
			Color col = new Color(color(c, k));
			gc.setBackground(col);
			gc.fillPolygon(poly);
			/* A line of the background on the top of each area (the areas stay apart) */
			gc.setForeground(canvas.getBackground());
			gc.setLineWidth(2);
			gc.drawPolyline(java.util.Arrays.copyOf(poly, idx.size() * 2));
			gc.setLineWidth(1);
			if (legendFits(top, bottom, k, names.size())) {
				gc.fillRectangle(right + 10, top + k * row(top, bottom, names.size()) + 2, 11, 9);
				gc.setForeground(fg);
				List<double[]> s = list.get(k);
				double lastValue = s.isEmpty() ? 0 : s.get(s.size() - 1)[1];
				gc.drawText(names.get(k) + ": " + SimulationSettings.format(lastValue, Math.abs(lastValue) >= 100 ? 1 : 0.001, false), right + 25, top + k * row(top, bottom, names.size()) - 2, true);
			}
			col.dispose();
		}
	}

	private static void axes(GC gc, int left, int top, int right, int bottom, double xmin, double xmax, double ymin, double ymax, Color muted, Color grid) {
		double ys = nice(ymax - ymin);
		for (double v = Math.ceil(ymin / ys) * ys; v <= ymax; v += ys) {
			int y = (int) (bottom - (v - ymin) / (ymax - ymin) * (bottom - top));
			gc.setForeground(grid);
			gc.drawLine(left, y, right, y);
			gc.setForeground(muted);
			String t = label(v);
			gc.drawText(t, left - 6 - gc.textExtent(t).x, y - 8, true);
		}
		if (!Double.isNaN(xmin)) {
			double xs = nice(xmax - xmin);
			for (double v = Math.ceil(xmin / xs) * xs; v <= xmax; v += xs) {
				int x = (int) (left + (v - xmin) / (xmax - xmin) * (right - left));
				String t = label(v);
				gc.setForeground(muted);
				gc.drawText(t, x - gc.textExtent(t).x / 2, bottom + 3, true);
			}
		}
	}

	private static double nice(double span) {
		double p = Math.pow(10, Math.floor(Math.log10(span / 5))), f = span / 5 / p;
		return (f < 1.5 ? 1 : f < 3.5 ? 2 : f < 7.5 ? 5 : 10) * p;
	}

	private static String label(double v) {
		if (v != 0 && (Math.abs(v) >= 1e5 || Math.abs(v) < 1e-3)) {
			return String.format(java.util.Locale.ROOT, "%.1e", v);
		}
		String s = String.format(java.util.Locale.ROOT, "%.6f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
		return s.equals("-0") ? "0" : s;
	}

	private static RGB blend(RGB a, RGB b, double t) {
		return new RGB((int) (a.red * (1 - t) + b.red * t), (int) (a.green * (1 - t) + b.green * t), (int) (a.blue * (1 - t) + b.blue * t));
	}
}
