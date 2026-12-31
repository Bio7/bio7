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

import java.util.List;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Composite;

/**
 * A zoomable preview of a web map (drag: move, mouse wheel or double-click:
 * zoom) in Web Mercator. The map is rendered with GDAL like the background
 * maps (the same tile cache), after the view rests for a moment, with the
 * pixels of the screen; meanwhile the last picture is shown moved and scaled.
 * An extent can be shown as a rectangle; the visible area is available in
 * longitude/latitude.
 */
public final class MapPreview {

	/* Half of the extent of Web Mercator in meters */
	private static final double HALF = 20037508.342789244, R = 6378137;
	/* The finest pixel size of the preview (meters per point) */
	private static final double FINEST = 0.25;
	/* Waits until the view rests before it reads the map (fewer requests of tiles) */
	private static final int REST_MS = 250;

	private final Canvas canvas;
	/* One reading at a time; a newer view makes an older result obsolete */
	private final ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "Map preview");
		t.setDaemon(true);
		return t;
	});
	private final AtomicInteger generation = new AtomicInteger();
	private String source, attribution, label;
	private int zoom = -1;
	/* The center (Web Mercator, meters) and the size of a point of the canvas in meters */
	private double cx, cy, res = 2000;
	/* The last picture and its extent (Web Mercator) */
	private Image picture;
	private double[] pictureExtent;
	private String message;
	private boolean loading;
	/* The extent to show as rectangle (Web Mercator), null without */
	private double[] box;
	private int[] drag;
	private Runnable onMove;
	private final Runnable render = this::render;

	MapPreview(Composite parent, int width, int height) {
		canvas = new Canvas(parent, SWT.DOUBLE_BUFFERED | SWT.BORDER);
		org.eclipse.swt.layout.GridData d = new org.eclipse.swt.layout.GridData(SWT.FILL, SWT.FILL, true, true);
		d.widthHint = width;
		d.heightHint = height;
		canvas.setLayoutData(d);
		canvas.setToolTipText("Drag to move the map, mouse wheel or double-click to zoom in (shift: out)");
		canvas.addPaintListener(e -> paint(e.gc));
		canvas.addListener(SWT.Resize, e -> schedule());
		canvas.addListener(SWT.MouseDown, e -> {
			if (e.button == 1) {
				drag = new int[] { e.x, e.y };
			}
		});
		canvas.addListener(SWT.MouseUp, e -> drag = null);
		canvas.addListener(SWT.MouseMove, e -> {
			if (drag != null) {
				cx -= (e.x - drag[0]) * res;
				cy += (e.y - drag[1]) * res;
				drag[0] = e.x;
				drag[1] = e.y;
				clamp();
				moved();
			}
		});
		/* The amount of the wheel (a trackpad sends many small steps) */
		canvas.addListener(SWT.MouseVerticalWheel, e -> zoomAt(e.x, e.y, Math.pow(1.15, -Math.max(-6, Math.min(6, e.count)))));
		canvas.addListener(SWT.MouseDoubleClick, e -> zoomAt(e.x, e.y, (e.stateMask & SWT.SHIFT) != 0 ? 2 : 0.5));
		canvas.addListener(SWT.Dispose, e -> {
			reader.shutdownNow();
			if (picture != null) {
				picture.dispose();
			}
		});
	}

	/** Zooms at the center (factor < 1: in). */
	void zoom(double factor) {
		Point size = canvas.getSize();
		zoomAt(size.x / 2, size.y / 2, factor);
	}

	/** Buttons below the preview: a search for places, zoom in, zoom out, the whole world. */
	void buttons(Composite parent) {
		search(parent);
		Composite bar = new Composite(parent, SWT.NONE);
		bar.setLayoutData(new org.eclipse.swt.layout.GridData(SWT.FILL, SWT.CENTER, true, false));
		org.eclipse.swt.layout.GridLayout l = new org.eclipse.swt.layout.GridLayout(4, false);
		l.marginWidth = 0;
		l.marginHeight = 0;
		bar.setLayout(l);
		org.eclipse.swt.widgets.Button in = new org.eclipse.swt.widgets.Button(bar, SWT.PUSH);
		in.setText("Zoom In");
		in.addListener(SWT.Selection, e -> zoom(0.5));
		org.eclipse.swt.widgets.Button out = new org.eclipse.swt.widgets.Button(bar, SWT.PUSH);
		out.setText("Zoom Out");
		out.addListener(SWT.Selection, e -> zoom(2));
		org.eclipse.swt.widgets.Button world = new org.eclipse.swt.widgets.Button(bar, SWT.PUSH);
		world.setText("Whole World");
		world.addListener(SWT.Selection, e -> showLonLat(-180, -70, 180, 75));
		org.eclipse.swt.widgets.Label hint = new org.eclipse.swt.widgets.Label(bar, SWT.NONE);
		hint.setText("Drag to move, mouse wheel or double-click to zoom");
		hint.setLayoutData(new org.eclipse.swt.layout.GridData(SWT.END, SWT.CENTER, true, false));
	}

	/* A field to search a place by its name (Enter): the results in a menu, the chosen one is shown in the preview */
	private void search(Composite parent) {
		Composite row = new Composite(parent, SWT.NONE);
		row.setLayoutData(new org.eclipse.swt.layout.GridData(SWT.FILL, SWT.CENTER, true, false));
		org.eclipse.swt.layout.GridLayout l = new org.eclipse.swt.layout.GridLayout(3, false);
		l.marginWidth = 0;
		l.marginHeight = 0;
		row.setLayout(l);
		new org.eclipse.swt.widgets.Label(row, SWT.NONE).setText("Place:");
		org.eclipse.swt.widgets.Text text = new org.eclipse.swt.widgets.Text(row, SWT.BORDER | SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
		text.setLayoutData(new org.eclipse.swt.layout.GridData(SWT.FILL, SWT.CENTER, true, false));
		text.setMessage("Town, address, mountain, lake ... (Enter)");
		text.setToolTipText("Searches the place and shows it in the preview (needs an internet connection). " + PlaceSearch.ATTRIBUTION);
		org.eclipse.swt.widgets.Button go = new org.eclipse.swt.widgets.Button(row, SWT.PUSH);
		go.setText("Search");
		go.setToolTipText(text.getToolTipText());
		Runnable run = () -> {
			String q = text.getText().strip();
			if (q.isEmpty() || !go.getEnabled()) {
				return;
			}
			go.setEnabled(false);
			/* Places near the shown area first (when zoomed in) */
			double[] v = visibleLonLat();
			double[] near = v[2] - v[0] < 30 ? new double[] { (v[0] + v[2]) / 2, (v[1] + v[3]) / 2 } : null;
			Thread t = new Thread(() -> {
				List<PlaceSearch.Place> found;
				String error = null;
				try {
					found = PlaceSearch.search(q, near);
				} catch (Exception ex) {
					found = List.of();
					error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
				}
				List<PlaceSearch.Place> places = found;
				String err = error;
				text.getDisplay().asyncExec(() -> {
					if (text.isDisposed()) {
						return;
					}
					go.setEnabled(true);
					org.eclipse.swt.widgets.Menu menu = new org.eclipse.swt.widgets.Menu(text.getShell(), SWT.POP_UP);
					if (places.isEmpty()) {
						org.eclipse.swt.widgets.MenuItem none = new org.eclipse.swt.widgets.MenuItem(menu, SWT.PUSH);
						none.setText(err != null ? "The search failed (an internet connection is needed): " + err : "No place found for \"" + q + "\"");
						none.setEnabled(false);
					} else if (places.size() == 1) {
						menu.dispose();
						show(places.get(0));
						return;
					}
					for (PlaceSearch.Place p : places) {
						org.eclipse.swt.widgets.MenuItem it = new org.eclipse.swt.widgets.MenuItem(menu, SWT.PUSH);
						it.setText(p.label().replace("&", "&&"));
						it.addListener(SWT.Selection, _ -> show(p));
					}
					new org.eclipse.swt.widgets.MenuItem(menu, SWT.SEPARATOR);
					org.eclipse.swt.widgets.MenuItem credit = new org.eclipse.swt.widgets.MenuItem(menu, SWT.PUSH);
					credit.setText(PlaceSearch.ATTRIBUTION);
					credit.setEnabled(false);
					org.eclipse.swt.graphics.Point p = text.toDisplay(0, text.getSize().y);
					menu.setLocation(p);
					menu.addListener(SWT.Hide, _ -> text.getDisplay().asyncExec(menu::dispose));
					menu.setVisible(true);
				});
			}, "Place search");
			t.setDaemon(true);
			t.start();
		};
		text.addListener(SWT.DefaultSelection, e -> {
			if (e.detail != SWT.ICON_CANCEL) {
				run.run();
			}
		});
		go.addListener(SWT.Selection, _ -> run.run());
	}

	/* Shows a found place (at least about 300 m wide) */
	private void show(PlaceSearch.Place p) {
		double[] a = p.lonLat();
		double cxl = (a[0] + a[2]) / 2, cyl = (a[1] + a[3]) / 2;
		double hw = Math.max((a[2] - a[0]) / 2, 0.0015 / Math.max(0.1, Math.cos(Math.toRadians(cyl)))), hh = Math.max((a[3] - a[1]) / 2, 0.0015);
		showLonLat(Math.max(-180, cxl - hw), Math.max(-85, cyl - hh), Math.min(180, cxl + hw), Math.min(85, cyl + hh));
	}

	Canvas control() {
		return canvas;
	}

	/** Called when the map was moved or zoomed (UI thread). */
	void onMove(Runnable r) {
		onMove = r;
	}

	/** The web map to show (a name of MapBackgrounds, a WMS address, ...); label: shown when the map can't be read. */
	void setMap(String source, String attribution, int zoom, String label) {
		if (java.util.Objects.equals(source, this.source) && java.util.Objects.equals(attribution, this.attribution) && zoom == this.zoom) {
			return;
		}
		this.source = source;
		this.attribution = attribution;
		this.zoom = zoom;
		this.label = label;
		/* The picture of another map would be misleading */
		if (picture != null) {
			picture.dispose();
			picture = null;
		}
		schedule();
	}

	/**
	 * Opens a window with a zoomable preview of a web map (e.g., to test a map of
	 * the preferences before it is saved): XYZ tiles, a WMS or a WMTS as GDAL reads
	 * it. Called by the GDAL preferences (by reflection).
	 */
	public static void test(Shell parent, String name, String address, String attribution, int zoom) {
		Shell shell = new Shell(parent, SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
		shell.setText("Test of the Web Map" + (name == null || name.isBlank() ? "" : ": " + name));
		shell.setLayout(new GridLayout(1, false));
		Label info = new Label(shell, SWT.WRAP);
		info.setText("The map as the georeferenced images and WorldWind get it (WorldWind requests a WMS in longitude/latitude). "
				+ "If it stays empty or shows an error, check the address, the layer and the coordinate systems of the server.");
		GridData ig = new GridData(SWT.FILL, SWT.TOP, true, false);
		ig.widthHint = 560;
		info.setLayoutData(ig);
		MapPreview p = new MapPreview(shell, 600, 420);
		p.buttons(shell);
		Button close = new Button(shell, SWT.PUSH);
		close.setText("Close");
		close.setLayoutData(new GridData(SWT.END, SWT.CENTER, false, false));
		close.addListener(SWT.Selection, _ -> shell.close());
		shell.setDefaultButton(close);
		p.setMap(address, attribution == null || attribution.isBlank() ? null : attribution, zoom, name);
		shell.pack();
		org.eclipse.swt.graphics.Rectangle b = parent.getBounds(), sb = shell.getBounds();
		shell.setLocation(b.x + (b.width - sb.width) / 2, b.y + (b.height - sb.height) / 3);
		shell.open();
		p.showLonLat(-180, -70, 180, 75);
	}

	/** Shows the area (longitude/latitude: west, south, east, north) filling the preview. */
	void showLonLat(double w, double s, double e, double n) {
		double x0 = x(w), x1 = x(e), y0 = y(s), y1 = y(n);
		if (!(x1 > x0) || !(y1 > y0)) {
			return;
		}
		Point size = canvas.getSize();
		int cw = Math.max(50, size.x == 0 ? 520 : size.x), ch = Math.max(50, size.y == 0 ? 360 : size.y);
		cx = (x0 + x1) / 2;
		cy = (y0 + y1) / 2;
		res = Math.max((x1 - x0) / cw, (y1 - y0) / ch);
		clamp();
		moved();
	}

	/** The rectangle of an extent in longitude/latitude (null: none). */
	void setBox(double[] lonLat) {
		box = lonLat == null ? null : new double[] { x(lonLat[0]), y(lonLat[1]), x(lonLat[2]), y(lonLat[3]) };
		canvas.redraw();
	}

	/** The visible area in longitude/latitude: west, south, east, north. */
	double[] visibleLonLat() {
		double[] e = extent();
		/* Within the world */
		return new double[] { lon(Math.max(-HALF, e[0])), lat(Math.max(-HALF, e[1])), lon(Math.min(HALF, e[2])), lat(Math.min(HALF, e[3])) };
	}

	/** The size of the canvas in pixels of the screen (e.g., twice the points on a Retina display). */
	int[] screenPixels() {
		Point size = canvas.getSize();
		double z = canvas.getMonitor().getZoom() / 100.0;
		return new int[] { (int) Math.round(size.x * z), (int) Math.round(size.y * z) };
	}

	/* The visible extent in Web Mercator */
	private double[] extent() {
		Point size = canvas.getSize();
		double hw = size.x * res / 2, hh = size.y * res / 2;
		return new double[] { cx - hw, cy - hh, cx + hw, cy + hh };
	}

	private void zoomAt(int px, int py, double factor) {
		Point size = canvas.getSize();
		/* The point under the mouse stays */
		double mx = cx + (px - size.x / 2.0) * res, my = cy - (py - size.y / 2.0) * res;
		double r = res * factor;
		double coarsest = 2 * HALF / Math.max(100, size.x);
		r = Math.max(FINEST, Math.min(coarsest, r));
		cx = mx - (px - size.x / 2.0) * r;
		cy = my + (py - size.y / 2.0) * r;
		res = r;
		clamp();
		moved();
	}

	/* The view within the world (centered if the world is smaller than the view) */
	private void clamp() {
		Point size = canvas.getSize();
		double hw = size.x * res / 2, hh = size.y * res / 2;
		cx = hw >= HALF ? 0 : Math.max(-HALF + hw, Math.min(HALF - hw, cx));
		cy = hh >= HALF ? 0 : Math.max(-HALF + hh, Math.min(HALF - hh, cy));
	}

	private void moved() {
		canvas.redraw();
		schedule();
		if (onMove != null) {
			onMove.run();
		}
	}

	private void schedule() {
		if (canvas.isDisposed()) {
			return;
		}
		generation.incrementAndGet();
		canvas.getDisplay().timerExec(-1, render);
		canvas.getDisplay().timerExec(REST_MS, render);
	}

	/* Reads the map of the visible area in a thread */
	private void render() {
		if (canvas.isDisposed() || source == null) {
			return;
		}
		int[] px = screenPixels();
		if (px[0] < 10 || px[1] < 10) {
			return;
		}
		double[] e = extent();
		/* Within Web Mercator (the map has no data outside) */
		double[] c = { Math.max(-HALF, e[0]), Math.max(-HALF, e[1]), Math.min(HALF, e[2]), Math.min(HALF, e[3]) };
		if (!(c[2] > c[0]) || !(c[3] > c[1])) {
			return;
		}
		int w = Math.max(1, (int) Math.round(px[0] * (c[2] - c[0]) / (e[2] - e[0]))), h = Math.max(1, (int) Math.round(px[1] * (c[3] - c[1]) / (e[3] - e[1])));
		int gen = generation.get();
		String src = source, attr = attribution;
		int z = zoom;
		loading = true;
		canvas.redraw();
		reader.execute(() -> {
			if (gen != generation.get()) {
				return;
			}
			int[] rgb = null;
			String error = null;
			try (com.eco.bio7.simulation.WebMap m = com.eco.bio7.simulation.WebMap.open(src, attr, z, "EPSG:3857", c[0], c[1], c[2], c[3])) {
				int level = m.plan("EPSG:3857", c[0], c[1], c[2], c[3], w, h)[0];
				rgb = m.rgb("EPSG:3857", c[0], c[1], c[2], c[3], w, h, level);
			} catch (RuntimeException ex) {
				error = ex.getMessage();
			}
			int[] pixels = rgb;
			String err = error;
			if (canvas.isDisposed()) {
				return;
			}
			canvas.getDisplay().asyncExec(() -> {
				if (canvas.isDisposed() || gen != generation.get() && pixels == null) {
					return;
				}
				loading = gen != generation.get();
				if (pixels != null) {
					ImageData data = new ImageData(w, h, 24, new PaletteData(0xff0000, 0xff00, 0xff));
					data.setPixels(0, 0, pixels.length, pixels, 0);
					if (picture != null) {
						picture.dispose();
					}
					picture = new Image(canvas.getDisplay(), data);
					pictureExtent = c;
					message = null;
				} else {
					message = (label == null ? "The map" : label) + " could not be read" + (err == null ? "" : ": " + err);
				}
				canvas.redraw();
			});
		});
	}

	private void paint(GC gc) {
		Point size = canvas.getSize();
		Color bg = new Color(226, 230, 233);
		gc.setBackground(bg);
		gc.fillRectangle(0, 0, size.x, size.y);
		double[] e = extent();
		if (picture != null && pictureExtent != null) {
			org.eclipse.swt.graphics.Rectangle b = picture.getBounds();
			int x0 = sx(pictureExtent[0], e), x1 = sx(pictureExtent[2], e), y0 = sy(pictureExtent[3], e), y1 = sy(pictureExtent[1], e);
			gc.setInterpolation(SWT.HIGH);
			gc.drawImage(picture, 0, 0, b.width, b.height, x0, y0, Math.max(1, x1 - x0), Math.max(1, y1 - y0));
		}
		gc.setAntialias(SWT.ON);
		if (box != null) {
			int x0 = sx(box[0], e), x1 = sx(box[2], e), y0 = sy(box[3], e), y1 = sy(box[1], e);
			gc.setLineWidth(2);
			gc.setForeground(new Color(220, 40, 40));
			gc.drawRectangle(x0, y0, x1 - x0, y1 - y0);
		}
		/* The attribution which the maps ask for (at the bottom), the scale above it */
		String attr = attribution != null ? attribution : com.eco.bio7.simulation.MapBackgrounds.webAttribution(source);
		int bottom = size.y;
		gc.setFont(canvas.getDisplay().getSystemFont());
		if (attr != null && !attr.isBlank()) {
			String a = attr;
			while (a.length() > 20 && gc.textExtent(a).x > size.x - 10) {
				a = a.substring(0, a.length() - 4) + "...";
				a = a.replace("......", "...");
			}
			Point t = gc.textExtent(a);
			int ax = Math.max(0, size.x - t.x - 6), ay = size.y - t.y - 3;
			gc.setBackground(new Color(255, 255, 255));
			gc.setAlpha(215);
			gc.fillRectangle(ax - 4, ay - 2, t.x + 10, t.y + 5);
			gc.setAlpha(255);
			gc.setForeground(new Color(40, 40, 40));
			gc.drawText(a, ax, ay, true);
			bottom = ay - 2;
		}
		/* The scale (at the center latitude) */
		double lat = lat(cy), m = res * Math.cos(Math.toRadians(lat)) * 100;
		double step = GeoCanvas.nice(m);
		int len = (int) Math.round(step / m * 100);
		String scale = step >= 1000 ? GeoCanvas.number(step / 1000, step / 1000) + " km" : GeoCanvas.number(step, step) + " m";
		Point st = gc.textExtent(scale);
		int top0 = bottom - st.y - 16;
		gc.setBackground(new Color(255, 255, 255));
		gc.setAlpha(215);
		gc.fillRectangle(4, top0, Math.max(len, st.x) + 10, st.y + 12);
		gc.setAlpha(255);
		gc.setLineWidth(2);
		gc.setForeground(new Color(30, 30, 30));
		gc.drawLine(9, top0 + st.y + 6, 9 + len, top0 + st.y + 6);
		gc.drawText(scale, 9, top0 + 2, true);
		String top = message != null ? message : loading ? "Loading the map..." : null;
		if (top != null) {
			Point t = gc.textExtent(top);
			gc.setBackground(new Color(255, 255, 255));
			gc.setAlpha(220);
			gc.fillRectangle(4, 4, Math.min(size.x - 8, t.x + 8), t.y + 6);
			gc.setAlpha(255);
			gc.setForeground(message != null ? new Color(170, 30, 30) : new Color(40, 40, 40));
			gc.drawText(top, 8, 7, true);
		}
	}

	private int sx(double x, double[] e) {
		return (int) Math.round((x - e[0]) / res);
	}

	private int sy(double y, double[] e) {
		return (int) Math.round((e[3] - y) / res);
	}

	private static double x(double lon) {
		return R * Math.toRadians(lon);
	}

	private static double y(double lat) {
		double l = Math.max(-85.0511, Math.min(85.0511, lat));
		return R * Math.log(Math.tan(Math.PI / 4 + Math.toRadians(l) / 2));
	}

	private static double lon(double x) {
		return Math.toDegrees(x / R);
	}

	private static double lat(double y) {
		return Math.toDegrees(2 * Math.atan(Math.exp(y / R)) - Math.PI / 2);
	}

	/* A coordinate for the fields of the dialog (6 decimals: about 0.1 m) */
	static String coordinate(double v) {
		return String.format(Locale.ROOT, "%.6f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
	}
}
