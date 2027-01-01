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

import java.util.Locale;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseMoveListener;
import org.eclipse.swt.events.PaintListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Path;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.graphics.Transform;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.ImageCanvas;

/**
 * The georeferenced image canvas of the Geo panel: the position of the mouse
 * (for the panel) and the map display drawn over the image (a graticule of
 * longitude/latitude or a grid of the map coordinates, a scale bar, a north
 * arrow). The listeners are added to the SWT canvas of SWTImageJ; they work
 * only while the Geo panel is open.
 */
final class GeoCanvas {

	/** The grid of the map display. */
	enum Grid {
		NONE("None"), LONLAT("Longitude/latitude"), MAP("Map coordinates");

		final String label;

		Grid(String label) {
			this.label = label;
		}
	}

	/** The position of the mouse on an image (pixels). */
	interface CursorListener {
		void moved(ImagePlus imp, double x, double y);
	}

	private static final String KEY = "com.eco.bio7.geo.canvas";

	/* The labels of the current paint */
	private static final java.util.List<Rectangle> placed = new java.util.ArrayList<Rectangle>();

	/* The state of the panel (UI thread) */
	static boolean active;
	static Grid grid = Grid.NONE;
	static boolean scaleBar, northArrow;
	static CursorListener cursor;

	private GeoCanvas() {
	}

	/** Adds the listeners to the canvas of the image (once). */
	static void attach(ImagePlus imp) {
		ImageCanvas c = imp == null ? null : imp.getCanvas();
		if (c == null || c.isDisposed() || c.getData(KEY) != null) {
			return;
		}
		c.setData(KEY, Boolean.TRUE);
		MouseMoveListener move = e -> {
			if (active && cursor != null) {
				cursor.moved(imp, c.offScreenXD(e.x), c.offScreenYD(e.y));
			}
		};
		PaintListener paint = e -> {
			/*
			 * The font of the canvas: ImageJ leaves the font of the last text overlay
			 * on the GC (e.g., the map attribution), scaled with the magnification
			 */
			e.gc.setFont(c.getFont());
			try {
				/* The labels of the layers (Layers view) */
				GeoLayersView.paintLabels(imp, viewport(c), e.gc);
			} catch (RuntimeException ex) {
				/* Optional */
			}
			try {
				/* The preview of the Geometry view */
				GeoGeometryView.paintPreview(imp, viewport(c), e.gc);
			} catch (RuntimeException ex) {
				/* Optional */
			}
			if (active && (grid != Grid.NONE || scaleBar || northArrow)) {
				try {
					/* Again: the labels of the layers set their own fonts */
					e.gc.setFont(c.getFont());
					paint(imp, viewport(c), e.gc);
					if (northArrow) {
						syncWindow(imp, c);
					}
				} catch (RuntimeException ex) {
					/* The display is optional: no error while painting the image */
				}
			}
		};
		c.addMouseMoveListener(move);
		c.addPaintListener(paint);
		/* The canvas can be painted already (attached later by the timer of the Geo view) */
		c.redraw();
		/* The part of the compass outside of the canvas: on the window behind the canvas */
		Composite parent = c.getParent();
		if (parent != null && !parent.isDisposed() && parent.getData(KEY) == null) {
			parent.setData(KEY, Boolean.TRUE);
			parent.addPaintListener(e -> {
				if (!active || !northArrow || c.isDisposed()) {
					return;
				}
				try {
					GeoReference g = GeoReference.of(imp);
					if (g != null && g.hasLonLat()) {
						org.eclipse.swt.graphics.Point loc = c.getLocation();
						northArrow(g, viewport(c), e.gc, loc.x, loc.y);
					}
				} catch (RuntimeException ex) {
					/* Optional */
				}
			});
		}
	}

	/* The key of the compass drawn on the window */
	private static final String WINDOW_COMPASS = "com.eco.bio7.geo.windowCompass";

	/*
	 * Redraws the compass on the window if it is not completely on the canvas and
	 * changed (angle, place)
	 */
	private static void syncWindow(ImagePlus imp, ImageCanvas c) {
		Composite parent = c.getParent();
		GeoReference g = GeoReference.of(imp);
		if (parent == null || parent.isDisposed() || g == null || !g.hasLonLat()) {
			return;
		}
		Viewport v = viewport(c);
		Rectangle r = compassBounds(v.window());
		Rectangle canvas = c.getClientArea();
		if (canvas.contains(r.x, r.y) && canvas.contains(r.x + r.width - 1, r.y + r.height - 1)) {
			parent.setData(WINDOW_COMPASS, null);
			return;
		}
		org.eclipse.swt.graphics.Point loc = c.getLocation();
		String key = northArrow(g, v, null, 0, 0) + " " + r + " " + loc;
		if (!key.equals(parent.getData(WINDOW_COMPASS))) {
			parent.setData(WINDOW_COMPASS, key);
			parent.redraw(r.x + loc.x, r.y + loc.y, r.width, r.height, false);
		}
	}

	/** Adds the listeners to all images. */
	static void attachAll() {
		int[] ids = WindowManager.getIDList();
		if (ids != null) {
			for (int id : ids) {
				attach(WindowManager.getImage(id));
			}
		}
	}

	/** Repaints all images (the map display changed). */
	static void repaintAll() {
		int[] ids = WindowManager.getIDList();
		if (ids == null) {
			return;
		}
		for (int id : ids) {
			ImagePlus imp = WindowManager.getImage(id);
			ImageCanvas c = imp == null ? null : imp.getCanvas();
			if (c != null && !c.isDisposed()) {
				c.redraw();
				Composite parent = c.getParent();
				if (parent != null && !parent.isDisposed()) {
					parent.setData(WINDOW_COMPASS, null);
					parent.redraw();
				}
			}
		}
	}

	/* ---------------------------------------------------------------- painting */

	/** The coordinates of the canvas (the methods of ImageCanvas; an interface for tests). */
	interface Viewport {
		int screenXD(double x);

		int screenYD(double y);

		double offScreenXD(int sx);

		double offScreenYD(int sy);

		/* The screen position with fractions (screenXD truncates): smooth curved lines */
		default double screenX(double x) {
			double x0 = offScreenXD(0);
			return (x - x0) / (offScreenXD(1) - x0);
		}

		default double screenY(double y) {
			double y0 = offScreenYD(0);
			return (y - y0) / (offScreenYD(1) - y0);
		}

		java.awt.Rectangle getSrcRect();

		Rectangle getClientArea();

		/**
		 * The area of the window of the image in the coordinates of the canvas (the
		 * canvas can be smaller than the window)
		 */
		default Rectangle window() {
			return getClientArea();
		}
	}

	static Viewport viewport(ImageCanvas c) {
		return new Viewport() {
			@Override
			public int screenXD(double x) {
				return c.screenXD(x);
			}

			@Override
			public int screenYD(double y) {
				return c.screenYD(y);
			}

			@Override
			public double offScreenXD(int sx) {
				return c.offScreenXD(sx);
			}

			@Override
			public double offScreenYD(int sy) {
				return c.offScreenYD(sy);
			}

			@Override
			public java.awt.Rectangle getSrcRect() {
				return c.getSrcRect();
			}

			@Override
			public Rectangle getClientArea() {
				return c.getClientArea();
			}

			@Override
			public Rectangle window() {
				Composite parent = c.getParent();
				if (parent == null || parent.isDisposed()) {
					return c.getClientArea();
				}
				Rectangle a = parent.getClientArea();
				org.eclipse.swt.graphics.Point loc = c.getLocation();
				return new Rectangle(a.x - loc.x, a.y - loc.y, a.width, a.height);
			}
		};
	}

	static void paint(ImagePlus imp, Viewport c, GC gc) {
		GeoReference g = GeoReference.of(imp);
		if (g == null) {
			return;
		}
		Rectangle area = c.getClientArea();
		java.awt.Rectangle src = c.getSrcRect();
		/* The visible part of the image on the canvas */
		int vx0 = Math.max(0, c.screenXD(src.x)), vy0 = Math.max(0, c.screenYD(src.y));
		int vx1 = Math.min(area.width, c.screenXD(src.x + src.width)), vy1 = Math.min(area.height, c.screenYD(src.y + src.height));
		if (vx1 - vx0 < 20 || vy1 - vy0 < 20) {
			return;
		}
		Rectangle view = new Rectangle(vx0, vy0, vx1 - vx0, vy1 - vy0);
		/* The places of the labels, the scale bar and the north arrow (labels must not overlap) */
		placed.clear();
		if (scaleBar) {
			placed.add(new Rectangle(view.x, view.y + view.height - 52, 250, 52));
		}
		if (northArrow && g.hasLonLat()) {
			placed.add(compassBounds(c.window()));
		}
		gc.setAntialias(SWT.ON);
		gc.setTextAntialias(SWT.ON);
		gc.setClipping(view);
		if (grid == Grid.LONLAT && g.hasLonLat()) {
			graticule(g, c, gc, src, view);
		} else if (grid == Grid.MAP || grid == Grid.LONLAT) {
			mapGrid(g, c, gc, src, view);
		}
		if (scaleBar) {
			scaleBar(g, c, gc, view);
		}
		gc.setClipping((Rectangle) null);
		if (northArrow && g.hasLonLat()) {
			/* In the window (on the whole canvas; the rest on the window behind the canvas) */
			northArrow(g, c, gc, 0, 0);
		}
	}

	/* The lines of longitude and latitude */
	private static void graticule(GeoReference g, Viewport c, GC gc, java.awt.Rectangle src, Rectangle view) {
		/* The extent in longitude/latitude: points on the border of the visible part */
		int n = 16;
		double[] x = new double[4 * n + 1], y = new double[4 * n + 1];
		for (int i = 0; i < n; i++) {
			double t = (double) i / n;
			set(g, x, y, i, src.x + t * src.width, src.y);
			set(g, x, y, n + i, src.x + src.width, src.y + t * src.height);
			set(g, x, y, 2 * n + i, src.x + src.width - t * src.width, src.y + src.height);
			set(g, x, y, 3 * n + i, src.x, src.y + src.height - t * src.height);
		}
		set(g, x, y, 4 * n, src.x + src.width / 2.0, src.y + src.height / 2.0);
		if (!g.lonLat(x, y)) {
			return;
		}
		double lon0 = Double.MAX_VALUE, lon1 = -Double.MAX_VALUE, lat0 = Double.MAX_VALUE, lat1 = -Double.MAX_VALUE;
		for (int i = 0; i < x.length; i++) {
			if (Double.isFinite(x[i]) && Double.isFinite(y[i])) {
				lon0 = Math.min(lon0, x[i]);
				lon1 = Math.max(lon1, x[i]);
				lat0 = Math.min(lat0, y[i]);
				lat1 = Math.max(lat1, y[i]);
			}
		}
		if (lon0 > lon1 || lon1 - lon0 > 360) {
			return;
		}
		/* The steps of longitude and latitude (e.g. near a pole 360° of longitude but some degrees of latitude) */
		double lonStep = degreeStep((lon1 - lon0) / 5), latStep = degreeStep((lat1 - lat0) / 5);
		double step = Math.max(lonStep, latStep);
		if (step / Math.min(lonStep, latStep) <= 3) {
			/* Similar: the same step */
			lonStep = step;
			latStep = step;
		}
		int samples = 64;
		/* Meridians (labels at the top) */
		for (long k = (long) Math.ceil(lon0 / lonStep - 1e-9), end = Math.min(k + 60, (long) Math.floor(lon1 / lonStep + 1e-9)); k <= end; k++) {
			double lon = k * lonStep;
			if (lon1 - lon0 >= 359 && k * lonStep <= -180 + 1e-9) {
				continue;
			}
			double[] lx = new double[samples + 1], ly = new double[samples + 1];
			for (int i = 0; i <= samples; i++) {
				lx[i] = lon;
				ly[i] = lat0 + (lat1 - lat0) * i / samples;
			}
			line(g, c, gc, lx, ly, view, degreeLabel(lon, lonStep, "E", "W"), true);
		}
		/* Parallels (labels at the left) */
		for (long k = (long) Math.ceil(lat0 / latStep - 1e-9), end = Math.min(k + 60, (long) Math.floor(lat1 / latStep + 1e-9)); k <= end; k++) {
			double lat = k * latStep;
			if (Math.abs(lat) >= 90 - 1e-9) {
				continue;
			}
			double[] lx = new double[samples + 1], ly = new double[samples + 1];
			for (int i = 0; i <= samples; i++) {
				lx[i] = lon0 + (lon1 - lon0) * i / samples;
				ly[i] = lat;
			}
			line(g, c, gc, lx, ly, view, degreeLabel(lat, latStep, "N", "S"), false);
		}
	}

	private static void set(GeoReference g, double[] x, double[] y, int i, double px, double py) {
		double[] m = g.map(px, py);
		x[i] = m[0];
		y[i] = m[1];
	}

	/* A line of longitude/latitude points: drawn on the canvas, labeled at the top or left border */
	private static void line(GeoReference g, Viewport c, GC gc, double[] lon, double[] lat, Rectangle view, String label, boolean top) {
		if (!g.fromLonLat(lon, lat)) {
			return;
		}
		float[] pts = new float[lon.length * 2];
		int k = 0;
		Point best = null;
		double bestScore = 0;
		for (int i = 0; i < lon.length; i++) {
			if (!Double.isFinite(lon[i]) || !Double.isFinite(lat[i])) {
				continue;
			}
			double[] p = g.pixel(lon[i], lat[i]);
			double fx = c.screenX(p[0]), fy = c.screenY(p[1]);
			int sx = (int) Math.floor(fx), sy = (int) Math.floor(fy);
			pts[k++] = (float) fx;
			pts[k++] = (float) fy;
			if (view.contains(sx, sy)) {
				/* The point next to a border of the view (meridians preferably at the top, parallels at the left) */
				double score = Math.min(Math.min(sx - view.x, view.x + view.width - sx), Math.min(sy - view.y, view.y + view.height - sy))
						+ (top ? (sy - view.y) : (sx - view.x)) * 0.01;
				if (best == null || score < bestScore) {
					best = new Point(sx, sy);
					bestScore = score;
				}
			}
		}
		if (k < 4) {
			return;
		}
		/* A path with the fractions of the positions (integer points give steps of a pixel in a slightly tilted line) */
		Path path = new Path(gc.getDevice());
		try {
			path.moveTo(pts[0], pts[1]);
			for (int i = 2; i < k; i += 2) {
				path.lineTo(pts[i], pts[i + 1]);
			}
			stroke(gc, path);
		} finally {
			path.dispose();
		}
		if (best != null) {
			/* At the border next to the point */
			Point e = gc.textExtent(label);
			int dl = best.x - view.x, dr = view.x + view.width - best.x, dt = best.y - view.y, db = view.y + view.height - best.y;
			int m = Math.min(Math.min(dl, dr), Math.min(dt, db));
			int x = best.x - e.x / 2, y = best.y - e.y / 2;
			if (m == dt) {
				y = view.y + 3;
			} else if (m == db) {
				y = view.y + view.height - e.y - 3;
			} else if (m == dl) {
				x = view.x + 4;
			} else {
				x = view.x + view.width - e.x - 4;
			}
			x = Math.max(view.x + 4, Math.min(view.x + view.width - e.x - 4, x));
			y = Math.max(view.y + 3, Math.min(view.y + view.height - e.y - 3, y));
			label(gc, label, x, y, view);
		}
	}

	/* A grid of the map coordinates (straight lines) */
	private static void mapGrid(GeoReference g, Viewport c, GC gc, java.awt.Rectangle src, Rectangle view) {
		double mx0 = Double.MAX_VALUE, mx1 = -Double.MAX_VALUE, my0 = Double.MAX_VALUE, my1 = -Double.MAX_VALUE;
		double[][] corners = { { src.x, src.y }, { src.x + src.width, src.y }, { src.x, src.y + src.height }, { src.x + src.width, src.y + src.height } };
		for (double[] p : corners) {
			double[] m = g.map(p[0], p[1]);
			mx0 = Math.min(mx0, m[0]);
			mx1 = Math.max(mx1, m[0]);
			my0 = Math.min(my0, m[1]);
			my1 = Math.max(my1, m[1]);
		}
		double step = nice(Math.max(mx1 - mx0, my1 - my0) / 5);
		if (!(step > 0)) {
			return;
		}
		for (long k = (long) Math.ceil(mx0 / step), end = Math.min(k + 60, (long) Math.floor(mx1 / step)); k <= end; k++) {
			double mx = k * step;
			gridLine(g, c, gc, mx, my0, mx, my1, view, number(mx, step), true);
		}
		for (long k = (long) Math.ceil(my0 / step), end = Math.min(k + 60, (long) Math.floor(my1 / step)); k <= end; k++) {
			double my = k * step;
			gridLine(g, c, gc, mx0, my, mx1, my, view, number(my, step), false);
		}
	}

	private static void gridLine(GeoReference g, Viewport c, GC gc, double x0, double y0, double x1, double y1, Rectangle view, String label,
			boolean top) {
		double[] a = g.pixel(x0, y0), b = g.pixel(x1, y1);
		int ax = c.screenXD(a[0]), ay = c.screenYD(a[1]), bx = c.screenXD(b[0]), by = c.screenYD(b[1]);
		stroke(gc, new int[] { ax, ay, bx, by });
		/* The label where the line meets the top or left border */
		Point e = gc.textExtent(label);
		if (top) {
			double t = ay == by ? 0 : (double) (view.y - ay) / (by - ay);
			int x = (int) Math.round(ax + t * (bx - ax));
			label(gc, label, x - e.x / 2, view.y + 3, view);
		} else {
			double t = ax == bx ? 0 : (double) (view.x - ax) / (bx - ax);
			int y = (int) Math.round(ay + t * (by - ay));
			label(gc, label, view.x + 3, y - e.y / 2, view);
		}
	}

	/* A scale bar at the bottom left (the scale in the center of the view) */
	/**
	 * The ground distance of a screen pixel at a place of the view (horizontal):
	 * { distance, 1 if in meters (geodesic or a metric map), else 0 (map units) }
	 */
	static double[] groundPerPixel(GeoReference g, Viewport c, int cx, int cy) {
		int probe = 100;
		double[] m0 = g.map(c.offScreenXD(cx), c.offScreenYD(cy)), m1 = g.map(c.offScreenXD(cx + probe), c.offScreenYD(cy));
		double[] l0 = g.lonLat(m0[0], m0[1]), l1 = g.lonLat(m1[0], m1[1]);
		if (l0 != null && l1 != null) {
			return new double[] { GeoMeasure.distance(l0[0], l0[1], l1[0], l1[1]) / probe, 1 };
		}
		return new double[] { Math.hypot(m1[0] - m0[0], m1[1] - m0[1]) / probe, "m".equals(g.unit) ? 1 : 0 };
	}

	private static void scaleBar(GeoReference g, Viewport c, GC gc, Rectangle view) {
		double[] gp = groundPerPixel(g, c, view.x + view.width / 2, view.y + view.height / 2);
		double perPixel = gp[0];
		boolean meters = gp[1] == 1;
		if (!(perPixel > 0)) {
			return;
		}
		double target = Math.max(60, Math.min(220, view.width / 5.0)) * perPixel;
		double value = nice(target);
		int len = (int) Math.round(value / perPixel);
		int x = view.x + 12, y = view.y + view.height - 18, h = 6;
		String text = meters ? (value >= 1000 ? number(value / 1000, value / 1000) + " km" : number(value, value) + " m")
				: number(value, value) + (g.unit.isEmpty() ? "" : " " + g.unit);
		Point e = gc.textExtent(text);
		/* A background for the bar and the text */
		Color black = gc.getDevice().getSystemColor(SWT.COLOR_BLACK), white = gc.getDevice().getSystemColor(SWT.COLOR_WHITE);
		gc.setAlpha(120);
		gc.setBackground(black);
		gc.fillRoundRectangle(x - 6, y - e.y - 8, Math.max(len, e.x) + 12, e.y + h + 14, 6, 6);
		gc.setAlpha(255);
		int parts = 4;
		for (int i = 0; i < parts; i++) {
			int x0 = x + len * i / parts, x1 = x + len * (i + 1) / parts;
			gc.setBackground(i % 2 == 0 ? white : black);
			gc.fillRectangle(x0, y, x1 - x0, h);
		}
		gc.setForeground(white);
		gc.setLineWidth(1);
		gc.drawRectangle(x, y, len, h);
		gc.drawText(text, x, y - e.y - 3, true);
	}

	/* The place of the compass: the top right corner of the window */
	static Rectangle compassBounds(Rectangle window) {
		int size = compassSize(window);
		return new Rectangle(window.x + window.width - size - 6, window.y + 6, size, size);
	}

	/* The size of the compass (about a fifth of the window) */
	private static int compassSize(Rectangle view) {
		return Math.max(64, Math.min(140, Math.min(view.width, view.height) / 5));
	}

	/*
	 * The compass of WorldWind (the colors of the theme) at the top right, turned
	 * to north at its place; a simple arrow without WorldWind
	 */
	private static float northArrow(GeoReference g, Viewport c, GC gc, int dx, int dy) {
		Rectangle b = compassBounds(c.window());
		int size = b.width;
		int ax = b.x + size / 2, ay = b.y + size / 2;
		int cx = ax, cy = ay;
		double[] m = g.map(c.offScreenXD(cx), c.offScreenYD(cy));
		double[] l = g.lonLat(m[0], m[1]);
		double[] mUp = g.map(c.offScreenXD(cx), c.offScreenYD(cy - 20));
		double[] lUp = g.lonLat(mUp[0], mUp[1]);
		if (l == null || lUp == null) {
			return Float.NaN;
		}
		double dLat = Math.min(1, Math.max(1e-7, Math.abs(lUp[1] - l[1]) + Math.abs(lUp[0] - l[0]) * Math.cos(Math.toRadians(l[1]))));
		double[] n = g.fromLonLat(l[0], Math.min(90, l[1] + dLat));
		if (n == null) {
			return Float.NaN;
		}
		double[] p = g.pixel(n[0], n[1]);
		/* In image coordinates (not rounded to screen pixels: no trembling); the screen has the same direction */
		double vx = p[0] - c.offScreenXD(cx), vy = p[1] - c.offScreenYD(cy);
		double norm = Math.hypot(vx, vy);
		if (norm == 0) {
			return Float.NaN;
		}
		vx /= norm;
		vy /= norm;
		/* Drawn with the offset (the window behind the canvas) */
		ax += dx;
		ay += dy;
		/* Turned clockwise by the angle between up and north on the screen; upright for north up (no blur) */
		float angle = (float) Math.toDegrees(Math.atan2(vx, -vy));
		if (Math.abs(angle) < 0.5f) {
			angle = 0;
		}
		if (gc == null) {
			return angle;
		}
		Image compass = compass(gc.getDevice());
		if (compass != null) {
			Rectangle ib = compass.getBounds();
			Transform t = new Transform(gc.getDevice());
			try {
				t.translate(ax, ay);
				t.rotate(angle);
				gc.setTransform(t);
				gc.setInterpolation(SWT.HIGH);
				gc.drawImage(compass, 0, 0, ib.width, ib.height, -size / 2, -size / 2, size, size);
			} finally {
				gc.setTransform(null);
				t.dispose();
			}
			return angle;
		}
		int r = 16;
		Color black = gc.getDevice().getSystemColor(SWT.COLOR_BLACK), white = gc.getDevice().getSystemColor(SWT.COLOR_WHITE);
		gc.setAlpha(120);
		gc.setBackground(black);
		gc.fillOval(ax - r - 8, ay - r - 8, 2 * r + 16, 2 * r + 16);
		gc.setAlpha(255);
		/* The arrow: tip to north, the north half white, the south half outlined */
		double px = -vy, py = vx;
		int tipX = (int) Math.round(ax + vx * r), tipY = (int) Math.round(ay + vy * r);
		int tailX = (int) Math.round(ax - vx * r), tailY = (int) Math.round(ay - vy * r);
		int lx = (int) Math.round(ax + px * r * 0.45), ly = (int) Math.round(ay + py * r * 0.45);
		int rx = (int) Math.round(ax - px * r * 0.45), ry = (int) Math.round(ay - py * r * 0.45);
		gc.setBackground(white);
		gc.fillPolygon(new int[] { tipX, tipY, lx, ly, rx, ry });
		gc.setForeground(white);
		gc.setLineWidth(1);
		gc.drawPolygon(new int[] { tailX, tailY, lx, ly, rx, ry });
		String text = "N";
		Point e = gc.textExtent(text);
		int nx = (int) Math.round(ax + vx * (r + 1) - e.x / 2.0), ny = (int) Math.round(ay + vy * (r + 1) - e.y / 2.0);
		/* The letter beyond the tip (inside the circle if north is down) */
		gc.drawText(text, nx + (int) Math.round(vx * e.x * 0.2), ny + (int) Math.round(vy * e.y * 0.2), true);
		return angle;
	}

	/* The compass of WorldWind as SWT image (new when the colors of the theme change) */
	private static Image compassImage;
	private static String compassKey;
	private static boolean noCompass;

	private static Image compass(org.eclipse.swt.graphics.Device device) {
		if (noCompass) {
			return null;
		}
		try {
			String key = com.eco.bio7.worldwind.ThemedCompassLayer.currentKey();
			if (compassImage != null && !compassImage.isDisposed() && key.equals(compassKey) && compassImage.getDevice() == device) {
				return compassImage;
			}
			java.awt.image.BufferedImage bi = com.eco.bio7.worldwind.ThemedCompassLayer.currentImage();
			int w = bi.getWidth(), h = bi.getHeight();
			ImageData data = new ImageData(w, h, 24, new PaletteData(0xff0000, 0xff00, 0xff));
			byte[] alpha = new byte[w * h];
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					int argb = bi.getRGB(x, y);
					data.setPixel(x, y, argb & 0xffffff);
					alpha[y * w + x] = (byte) (argb >>> 24);
				}
			}
			data.alphaData = alpha;
			if (compassImage != null && !compassImage.isDisposed()) {
				compassImage.dispose();
			}
			compassImage = new Image(device, data);
			compassKey = key;
			return compassImage;
		} catch (RuntimeException | LinkageError e) {
			/* Without WorldWind: the simple arrow */
			noCompass = true;
			return null;
		}
	}

	/* A line with a dark outline (visible on bright and dark images) */
	private static void stroke(GC gc, Path path) {
		Color black = gc.getDevice().getSystemColor(SWT.COLOR_BLACK), white = gc.getDevice().getSystemColor(SWT.COLOR_WHITE);
		gc.setAlpha(90);
		gc.setForeground(black);
		gc.setLineWidth(3);
		gc.drawPath(path);
		gc.setAlpha(200);
		gc.setForeground(white);
		gc.setLineWidth(1);
		gc.drawPath(path);
		gc.setAlpha(255);
	}

	private static void stroke(GC gc, int[] poly) {
		Color black = gc.getDevice().getSystemColor(SWT.COLOR_BLACK), white = gc.getDevice().getSystemColor(SWT.COLOR_WHITE);
		gc.setAlpha(90);
		gc.setForeground(black);
		gc.setLineWidth(3);
		gc.drawPolyline(poly);
		gc.setAlpha(200);
		gc.setForeground(white);
		gc.setLineWidth(1);
		gc.drawPolyline(poly);
		gc.setAlpha(255);
	}

	/* A label if it is inside of the view and does not overlap another */
	private static void label(GC gc, String text, int x, int y, Rectangle view) {
		Point e = gc.textExtent(text);
		Rectangle r = new Rectangle(x - 2, y - 1, e.x + 4, e.y + 2);
		if (r.x < view.x || r.y < view.y || r.x + r.width > view.x + view.width || r.y + r.height > view.y + view.height) {
			return;
		}
		Rectangle gap = new Rectangle(r.x - 4, r.y - 2, r.width + 8, r.height + 4);
		for (Rectangle p : placed) {
			if (p.intersects(gap)) {
				return;
			}
		}
		placed.add(r);
		gc.setAlpha(140);
		gc.setBackground(gc.getDevice().getSystemColor(SWT.COLOR_BLACK));
		gc.fillRoundRectangle(x - 2, y - 1, e.x + 4, e.y + 2, 4, 4);
		gc.setAlpha(255);
		gc.setForeground(gc.getDevice().getSystemColor(SWT.COLOR_WHITE));
		gc.drawText(text, x, y, true);
	}

	/* ---------------------------------------------------------------- steps and labels */

	/* A step of 1, 2 or 5 * 10^n */
	static double nice(double v) {
		if (!(v > 0) || !Double.isFinite(v)) {
			return 0;
		}
		double p = Math.pow(10, Math.floor(Math.log10(v)));
		double f = v / p;
		return (f < 1.5 ? 1 : f < 3.5 ? 2 : f < 7.5 ? 5 : 10) * p;
	}

	/* A step of degrees, minutes or seconds */
	static double degreeStep(double v) {
		double[] steps = { 90, 45, 30, 20, 15, 10, 5, 2, 1, 30 / 60.0, 20 / 60.0, 15 / 60.0, 10 / 60.0, 5 / 60.0, 2 / 60.0, 1 / 60.0, 30 / 3600.0,
				20 / 3600.0, 15 / 3600.0, 10 / 3600.0, 5 / 3600.0, 2 / 3600.0, 1 / 3600.0 };
		for (double s : steps) {
			if (s <= v) {
				return s;
			}
		}
		return nice(v);
	}

	/* 7°E, 7°30'E or 7°30'15"E (as the step needs) */
	static String degreeLabel(double v, double step, String pos, String neg) {
		String h = Math.abs(v) < 1e-9 ? "" : v < 0 ? neg : pos;
		double a = Math.abs(v);
		if (step >= 1) {
			return Math.round(a) + "°" + h;
		}
		if (step >= 1 / 60.0 - 1e-12) {
			long min = Math.round(a * 60);
			return String.format(Locale.ROOT, "%d°%02d'%s", min / 60, min % 60, h);
		}
		if (step >= 1 / 3600.0 - 1e-12) {
			long sec = Math.round(a * 3600);
			return String.format(Locale.ROOT, "%d°%02d'%02d\"%s", sec / 3600, sec / 60 % 60, sec % 60, h);
		}
		return String.format(Locale.ROOT, "%.6f°%s", a, h);
	}

	/* A number with the decimals of the step */
	static String number(double v, double step) {
		int d = (int) Math.max(0, Math.min(8, Math.ceil(-Math.log10(Math.abs(step)) - 1e-9)));
		return String.format(Locale.ROOT, "%." + d + "f", v);
	}
}
