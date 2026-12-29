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

import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.ColorDialog;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.part.ViewPart;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.ImageCanvas;
import ij.gui.ImageRoi;
import ij.gui.Line;
import ij.gui.Overlay;
import ij.gui.PointRoi;
import ij.gui.Roi;
import ij.gui.TextRoi;
import ij.plugin.frame.RoiManager;

/**
 * The layers of the current image: the vector layers (the ROI groups of the ROI
 * Manager), the overlay and the raster. A layer can be hidden (on the image and
 * in the map layout), moved up or down (the drawing order), styled (color,
 * fill, width) and opened in the table, zoomed to, exported or shown in
 * WorldWind.
 */
public class GeoLayersView extends ViewPart {

	/** The id of the view. */
	public static final String ID = "com.eco.bio7.geo.GeoLayersView";

	/* The name of the ROIs without a layer (as in the map layout) */
	private static final String NO_LAYER = "ROIs";
	private static final String OVERLAY = "\u0000overlay", RASTER = "\u0000raster", IMAGE = "\u0000image:";

	/*
	 * The settings of a layer are properties of its ROIs (saved with the ROIs of
	 * the ROI Manager and the overlay; geo_* properties are no attributes)
	 */
	static final String HIDDEN = "geo_hidden", LABEL = "geo_label";
	private static final String NO_LABEL = "None", NAME = "name";
	/** The places of a label (auto: right of a point, else in the center). */
	static final String[] PLACES = { "auto", "right", "left", "above", "below", "center" };

	/**
	 * The label of the features of a layer: the field (or "name"), the size in
	 * points, the place (see {@link #PLACES}) and the largest map scale with
	 * labels (the denominator; 0: always).
	 */
	record LayerLabel(String field, double size, String place, double maxScale) {

		/* As property: field=ph;size=11;place=auto;scale=0 (the field last: it may contain any character) */
		String encode() {
			return "size=" + num(size) + ";place=" + place + ";scale=" + num(maxScale) + ";field=" + field;
		}

		static LayerLabel decode(String s) {
			if (s == null || s.isBlank()) {
				return null;
			}
			String field = null, place = "auto";
			double size = 11, scale = 0;
			int f = s.indexOf("field=");
			if (f >= 0) {
				field = s.substring(f + 6);
				s = s.substring(0, f);
			}
			for (String part : s.split(";")) {
				int i = part.indexOf('=');
				if (i <= 0) {
					continue;
				}
				String k = part.substring(0, i), v = part.substring(i + 1);
				try {
					switch (k) {
						case "size" -> size = Double.parseDouble(v);
						case "place" -> place = v;
						case "scale" -> scale = Double.parseDouble(v);
						default -> {
						}
					}
				} catch (NumberFormatException e) {
					/* The default */
				}
			}
			return field == null || field.isEmpty() ? null : new LayerLabel(field, size, place, scale);
		}

		/* Shown at the map scale (denominator; NaN: unknown, shown) */
		boolean visibleAt(double denominator) {
			return !(maxScale > 0) || !(denominator > maxScale);
		}

		private static String num(double d) {
			return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
		}
	}

	private Composite content;
	private Label title;
	private Table table;
	private Button up, down, remove, color, fill, tableButton, zoom, export, worldWind;
	private Spinner opacity, width, labelSize;
	private org.eclipse.swt.widgets.Combo labelField, labelPlace, blend;
	private org.eclipse.swt.widgets.Text labelScale;
	private Label hint;
	private Font bold;
	private final List<Image> swatches = new ArrayList<>();
	private ImagePlus current;
	private String signature = "";
	private Runnable tick;
	private boolean updating;
	/* The layer whose style the style controls show (read again only for another layer) */
	private String shownStyle;

	/* ------------------------------------------------------------- the model */

	/** The layer of a ROI: its layer property, else the name of its group, else "ROIs". */
	static String layerOf(Roi r) {
		String layer = r.getProperty(GeoVectorLayer.LAYER);
		if ((layer == null || layer.isBlank()) && r.getGroup() > 0) {
			layer = Roi.getGroupName(r.getGroup());
		}
		return layer == null || layer.isBlank() ? NO_LAYER : layer;
	}

	/** True if the layer of the ROI is hidden on the image (not drawn in the map layout). */
	static boolean hidden(ImagePlus imp, Roi r) {
		return r != null && r.getProperty(HIDDEN) != null;
	}

	/**
	 * Removes the ROIs of the hidden layers from the ROIs the ROI Manager shows on
	 * the image ("Show All", made again by the ROI Manager after each change).
	 * UI thread.
	 */
	static void enforce(ImagePlus imp) {
		ImageCanvas ic = imp == null ? null : imp.getCanvas();
		if (ic == null) {
			return;
		}
		Overlay all = ic.getShowAllList();
		if (all == null) {
			return;
		}
		boolean removed = false;
		for (int i = all.size() - 1; i >= 0; i--) {
			Roi r = all.get(i);
			if (hidden(imp, r)) {
				all.remove(i);
				removed = true;
			}
		}
		if (removed) {
			imp.draw();
		}
	}

	/** The label of the layer of a ROI on the image (null: none or the layer is hidden). */
	static LayerLabel label(ImagePlus imp, Roi r) {
		if (r == null || hidden(imp, r)) {
			return null;
		}
		return LayerLabel.decode(r.getProperty(LABEL));
	}

	/** The text of the label of a ROI (null if it has no value). */
	static String labelText(Roi r, String field) {
		String t = NAME.equals(field) ? r.getName() : GdalExport.attributes(r).get(field);
		return t == null || t.isBlank() ? null : t.trim();
	}

	/**
	 * The place of the label of a ROI (image pixels): beside a point, in the middle
	 * of a line, in the center of an area; the third value is 1 for a point.
	 */
	static double[] anchor(Roi r) {
		if (r instanceof PointRoi) {
			ij.process.FloatPolygon p = r.getFloatPolygon();
			return p.npoints == 0 ? null : new double[] { p.xpoints[0] + 0.5, p.ypoints[0] + 0.5, 1 };
		}
		if (r.isLine()) {
			ij.process.FloatPolygon p = r instanceof Line l ? new ij.process.FloatPolygon(new float[] { (float) l.x1d, (float) l.x2d }, new float[] { (float) l.y1d, (float) l.y2d })
					: r.getFloatPolygon();
			if (p.npoints == 0) {
				return null;
			}
			double total = 0;
			for (int i = 1; i < p.npoints; i++) {
				total += Math.hypot(p.xpoints[i] - p.xpoints[i - 1], p.ypoints[i] - p.ypoints[i - 1]);
			}
			double half = total / 2, run = 0;
			for (int i = 1; i < p.npoints; i++) {
				double d = Math.hypot(p.xpoints[i] - p.xpoints[i - 1], p.ypoints[i] - p.ypoints[i - 1]);
				if (run + d >= half && d > 0) {
					double f = (half - run) / d;
					return new double[] { p.xpoints[i - 1] + f * (p.xpoints[i] - p.xpoints[i - 1]), p.ypoints[i - 1] + f * (p.ypoints[i] - p.ypoints[i - 1]), 0 };
				}
				run += d;
			}
			return new double[] { p.xpoints[0], p.ypoints[0], 0 };
		}
		double[] c = r.getContourCentroid();
		return c == null ? null : new double[] { c[0], c[1], 0 };
	}

	/**
	 * The left edge and the vertical center of a label of the size w, h at the
	 * place (see {@link #PLACES}) of an anchor x, y with a gap.
	 */
	static double[] place(String place, boolean point, double x, double y, double w, double h, double gap) {
		String p = place == null || place.equals("auto") ? (point ? "right" : "center") : place;
		return switch (p) {
			case "right" -> new double[] { x + gap, y };
			case "left" -> new double[] { x - gap - w, y };
			case "above" -> new double[] { x - w / 2, y - gap - h / 2 };
			case "below" -> new double[] { x - w / 2, y + gap + h / 2 };
			default -> new double[] { x - w / 2, y };
		};
	}

	/** The ROIs of the ROI Manager on the image (converted to its grid) with a label. */
	static List<Roi> labelled(ImagePlus imp) {
		RoiManager rm = RoiManager.getInstance2();
		List<Roi> l = new ArrayList<>();
		if (imp == null || rm == null || rm.getCount() == 0) {
			return l;
		}
		List<Roi> all = new ArrayList<>();
		for (Roi r : rm.getRoisAsArray()) {
			if (label(imp, r) != null) {
				all.add(r);
			}
		}
		return all.isEmpty() ? l : RoiGrid.onImage(all, imp);
	}

	/**
	 * Draws the labels of the layers on the canvas (white halo, labels that
	 * would overlap others are left out). UI thread.
	 */
	static void paintLabels(ImagePlus imp, GeoCanvas.Viewport c, GC gc) {
		List<Roi> rois = labelled(imp);
		if (rois.isEmpty()) {
			return;
		}
		Display d = Display.getCurrent();
		org.eclipse.swt.graphics.Rectangle area = c.getClientArea();
		List<org.eclipse.swt.graphics.Rectangle> placed = new ArrayList<>();
		Map<Double, Font> fonts = new java.util.HashMap<>();
		FontData base = d.getSystemFont().getFontData()[0];
		org.eclipse.swt.graphics.Color white = d.getSystemColor(SWT.COLOR_WHITE);
		org.eclipse.swt.graphics.Color ink = new org.eclipse.swt.graphics.Color(d, 0x1f, 0x23, 0x28);
		gc.setAntialias(SWT.ON);
		gc.setTextAntialias(SWT.ON);
		double denominator = GeoZoom.scale(imp);
		try {
			for (Roi r : rois) {
				LayerLabel lb = label(imp, r);
				String text = lb == null || !lb.visibleAt(denominator) ? null : labelText(r, lb.field());
				double[] a = text == null ? null : anchor(r);
				if (a == null) {
					continue;
				}
				Font f = fonts.computeIfAbsent(lb.size(), sz -> new Font(d, base.getName(), (int) Math.round(sz), SWT.NORMAL));
				gc.setFont(f);
				org.eclipse.swt.graphics.Point e = gc.textExtent(text);
				int sx = (int) Math.round(c.screenX(a[0])), sy = (int) Math.round(c.screenY(a[1]));
				double[] at = place(lb.place(), a[2] == 1, sx, sy, e.x, e.y, 6);
				int x = (int) Math.round(at[0]), y = (int) Math.round(at[1] - e.y / 2.0);
				org.eclipse.swt.graphics.Rectangle box = new org.eclipse.swt.graphics.Rectangle(x - 2, y - 1, e.x + 4, e.y + 2);
				if (!box.intersects(area) || placed.stream().anyMatch(box::intersects)) {
					continue;
				}
				placed.add(box);
				gc.setForeground(white);
				for (int dx = -1; dx <= 1; dx++) {
					for (int dy = -1; dy <= 1; dy++) {
						if (dx != 0 || dy != 0) {
							gc.drawText(text, x + dx, y + dy, true);
						}
					}
				}
				gc.setForeground(ink);
				gc.drawText(text, x, y, true);
			}
		} finally {
			for (Font f : fonts.values()) {
				f.dispose();
			}
		}
	}

	/* The fields of the features of a layer for the labels: the name and the attributes */
	private static List<String> fields(List<Roi> rois) {
		Set<String> keys = new java.util.LinkedHashSet<>();
		keys.add(NAME);
		for (Roi r : rois) {
			keys.addAll(GeoVectorLayer.types(r).keySet());
			keys.addAll(GdalExport.attributes(r).keySet());
		}
		return new ArrayList<>(keys);
	}

	/* The layers of the ROI Manager from the bottom (drawn first) to the top with their ROI indexes */
	private static LinkedHashMap<String, List<Integer>> layers(RoiManager rm) {
		LinkedHashMap<String, List<Integer>> m = new LinkedHashMap<>();
		if (rm == null) {
			return m;
		}
		Roi[] rois = rm.getRoisAsArray();
		/* The order of a layer: its last ROI (drawn last) */
		Map<String, Integer> last = new LinkedHashMap<>();
		for (int i = 0; i < rois.length; i++) {
			last.put(layerOf(rois[i]), i);
		}
		List<Map.Entry<String, Integer>> order = new ArrayList<>(last.entrySet());
		order.sort(Map.Entry.comparingByValue());
		for (Map.Entry<String, Integer> e : order) {
			m.put(e.getKey(), new ArrayList<>());
		}
		for (int i = 0; i < rois.length; i++) {
			m.get(layerOf(rois[i])).add(i);
		}
		return m;
	}

	/* ------------------------------------------------------------------ view */

	@Override
	public void createPartControl(Composite parent) {
		content = new Composite(parent, SWT.NONE);
		GridLayout gl = new GridLayout(4, true);
		gl.marginWidth = 6;
		content.setLayout(gl);
		title = new Label(content, SWT.WRAP);
		FontData fd = title.getFont().getFontData()[0];
		fd.setStyle(SWT.BOLD);
		bold = new Font(content.getDisplay(), fd);
		title.setFont(bold);
		title.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1));

		Button add = button(content, "Add \u25BE", "A new vector layer (digitize features on the image) or an image layer (another raster drawn over the image)",
				() -> {
				});
		org.eclipse.swt.widgets.Menu addMenu = new org.eclipse.swt.widgets.Menu(add);
		org.eclipse.swt.widgets.MenuItem newVector = new org.eclipse.swt.widgets.MenuItem(addMenu, SWT.PUSH);
		newVector.setText("New Vector Layer...");
		newVector.addListener(SWT.Selection, e -> GeoVectorLayer.edit(getSite().getShell()));
		org.eclipse.swt.widgets.MenuItem newImage = new org.eclipse.swt.widgets.MenuItem(addMenu, SWT.PUSH);
		newImage.setText("Add Image Layer...");
		newImage.addListener(SWT.Selection, e -> {
			GeoImageLayers.add(getSite().getShell(), current);
			refresh(true);
		});
		add.addListener(SWT.Selection, e -> {
			org.eclipse.swt.graphics.Rectangle b = add.getBounds();
			addMenu.setLocation(add.getParent().toDisplay(b.x, b.y + b.height));
			addMenu.setVisible(true);
		});
		up = button(content, "Up", "Draws the layer later (above the layers below it)", () -> move(-1));
		down = button(content, "Down", "Draws the layer earlier (below the layers above it)", () -> move(1));
		remove = button(content, "Remove", "Removes the ROIs of the layer from the ROI Manager (save the layer first to keep it)", this::removeLayer);
		add.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

		table = new Table(content, SWT.CHECK | SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL);
		table.setHeaderVisible(true);
		GridData td = new GridData(SWT.FILL, SWT.FILL, true, true, 4, 1);
		td.heightHint = table.getItemHeight() * 8;
		table.setLayoutData(td);
		column("Layer", 150);
		column("Features", 110);
		table.addListener(SWT.Selection, e -> {
			if (e.detail == SWT.CHECK) {
				toggle((TableItem) e.item);
			}
			updateControls();
		});
		/* Double-click: rename the layer */
		table.addListener(SWT.DefaultSelection, e -> rename());
		dragAndDrop();
		table.addListener(SWT.Resize, e -> {
			int w = table.getClientArea().width;
			if (w > 0) {
				table.getColumn(0).setWidth(Math.max(60, w * 55 / 100));
				table.getColumn(1).setWidth(Math.max(40, w - table.getColumn(0).getWidth()));
			}
		});

		/* The style and the labels: two groups with the same columns (caption, control, caption, control) */
		Group style = group(content, "Style");
		caption(style, "Color:");
		color = new Button(style, SWT.PUSH);
		color.setText("Choose...");
		color.setToolTipText("The color of the outlines (and of the fill) of all features of the layer");
		color.addListener(SWT.Selection, e -> chooseColor());
		color.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		caption(style, "Width:");
		width = spinner(style, "The width of the lines and outlines (image pixels; 0: thinnest)");
		width.setValues(10, 0, 200, 1, 5, 10);
		width.addListener(SWT.Selection, e -> applyStyle(null));
		caption(style, "Fill:");
		fill = new Button(style, SWT.CHECK);
		fill.setText("Areas");
		fill.setToolTipText("Fills the areas with the color (at the opacity); without fill only the outlines are drawn");
		fill.addListener(SWT.Selection, e -> applyStyle(null));
		caption(style, "Opacity %:");
		opacity = spinner(style, "The opacity of the fill (of the outlines without fill)");
		opacity.setValues(100, 0, 100, 0, 10, 10);
		opacity.addListener(SWT.Selection, e -> applyStyle(null));
		caption(style, "Blend:");
		blend = new org.eclipse.swt.widgets.Combo(style, SWT.READ_ONLY);
		blend.setItems(GeoImageLayers.BLENDS);
		blend.select(0);
		blend.setToolTipText("Image layers: Normal draws the colors with the opacity, Multiply darkens the colors below (e.g., a hillshade through a land cover)");
		blend.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		blend.addListener(SWT.Selection, e -> {
			String image = selectedImage();
			if (!updating && image != null && current != null) {
				GeoImageLayers.setBlend(current, image, blend.getSelectionIndex() == 1);
				refresh(true);
			}
		});
		caption(style, "");
		new Label(style, SWT.NONE);

		Group labels = group(content, "Labels");
		caption(labels, "Field:");
		labelField = new org.eclipse.swt.widgets.Combo(labels, SWT.READ_ONLY);
		labelField.setToolTipText("A field of the features shown as label on the image and in the map layout (the name or an attribute)");
		labelField.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		labelField.addListener(SWT.Selection, e -> applyLabel());
		caption(labels, "Size:");
		labelSize = spinner(labels, "The size of the labels (points)");
		labelSize.setValues(11, 5, 72, 0, 1, 4);
		labelSize.addListener(SWT.Selection, e -> applyLabel());
		caption(labels, "Place:");
		labelPlace = new org.eclipse.swt.widgets.Combo(labels, SWT.READ_ONLY);
		labelPlace.setItems("Auto", "Right", "Left", "Above", "Below", "Center");
		labelPlace.select(0);
		labelPlace.setToolTipText("The place of the labels (Auto: right of points, else in the center of the feature)");
		labelPlace.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		labelPlace.addListener(SWT.Selection, e -> applyLabel());
		caption(labels, "Up to 1 :");
		labelScale = new org.eclipse.swt.widgets.Text(labels, SWT.BORDER);
		labelScale.setMessage("always");
		labelScale.setToolTipText("The labels only up to this map scale (e.g., 50000: not when zoomed out further; empty: always)");
		GridData sd = new GridData(SWT.FILL, SWT.CENTER, false, false);
		sd.widthHint = 56;
		labelScale.setLayoutData(sd);
		labelScale.addListener(SWT.DefaultSelection, e -> applyLabel());
		labelScale.addListener(SWT.FocusOut, e -> applyLabel());
		/* The captions of a column of both groups as wide as the widest (first and third column alternate) */
		int[] cw = new int[2];
		for (int i = 0; i < captions.size(); i++) {
			cw[i % 2] = Math.max(cw[i % 2], captions.get(i).computeSize(SWT.DEFAULT, SWT.DEFAULT).x);
		}
		for (int i = 0; i < captions.size(); i++) {
			((GridData) captions.get(i).getLayoutData()).widthHint = cw[i % 2];
		}

		Composite actions = new Composite(content, SWT.NONE);
		GridLayout al = new GridLayout(2, true);
		al.marginWidth = 0;
		al.marginHeight = 0;
		actions.setLayout(al);
		actions.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 4, 1));
		tableButton = button(actions, "Table", "The attributes of the features in the Table view", this::showTable);
		zoom = button(actions, "Zoom to", "Shows the features of the layer on the image", this::zoomTo);
		export = button(actions, "Export...", "Exports the layer as vector file (GeoPackage, Shapefile, GeoJSON, KML, ...)", () -> run(GdalHandler.EXPORT_ROI_LAYERS));
		worldWind = button(actions, "WorldWind...", "Shows the layer on the globe", () -> run(GdalHandler.TO_WORLDWIND));
		Button attachment = button(actions, "Show Attachment", "Opens the file of the selected feature (a field with a path like photos/site_A.jpg, "
				+ "relative to the folder of the layer file, or a web address): images in ImageJ, other files with their program",
				() -> GeoAttachments.show(getSite().getShell(), current));
		((GridData) attachment.getLayoutData()).horizontalSpan = 2;

		hint = new Label(content, SWT.WRAP);
		hint.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 4, 1));
		hint.setText("Uncheck a layer to hide it on the image and in the map layout. The topmost layer is drawn last: drag a layer to change the order, double-click to rename it. Image layers (Add) are drawn below the vector layers. Drop files here to add them.");
		/* The other controls of the view: files only (the list has its own drop target) */
		for (Control c : content.getChildren()) {
			if (c != table) {
				GeoFiles.dropTarget(c);
			}
		}

		Display d = parent.getDisplay();
		tick = () -> {
			if (content.isDisposed()) {
				return;
			}
			ImagePlus imp = WindowManager.getCurrentImage();
			if (imp != current) {
				current = imp;
				signature = "";
			}
			if (imp != null) {
				/* The labels are drawn by the canvas of the Geo display */
				GeoCanvas.attach(imp);
			}
			enforce(imp);
			/* Multiply layers follow the display of the image (LUT, contrast, slice) */
			GeoImageLayers.sync(imp);
			refresh(false);
			d.timerExec(400, tick);
		};
		current = WindowManager.getCurrentImage();
		refresh(true);
		d.timerExec(400, tick);
	}

	private Button button(Composite c, String text, String tip, Runnable r) {
		Button b = new Button(c, SWT.PUSH);
		b.setText(text);
		b.setToolTipText(tip);
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		b.addListener(SWT.Selection, e -> {
			try {
				r.run();
			} catch (RuntimeException ex) {
				MessageDialog.openError(getSite().getShell(), "Layers", "The action failed: " + (ex.getMessage() != null ? ex.getMessage() : ex.toString()));
			}
			refresh(true);
		});
		return b;
	}

	private void column(String text, int w) {
		TableColumn c = new TableColumn(table, SWT.NONE);
		c.setText(text);
		c.setWidth(w);
	}

	/* The state shown: rebuilt when it changed (or always) */
	private void refresh(boolean always) {
		RoiManager rm = RoiManager.getInstance2();
		ImagePlus imp = current;
		StringBuilder sb = new StringBuilder();
		sb.append(imp == null ? 0 : imp.getID()).append('|');
		if (imp != null) {
			sb.append(imp.getTitle()).append(imp.getOverlay() == null ? -1 : imp.getOverlay().size()).append(imp.getHideOverlay()).append(GeoImageLayers.signature(imp));
		}
		LinkedHashMap<String, List<Integer>> layers = layers(rm);
		for (Map.Entry<String, List<Integer>> e : layers.entrySet()) {
			Roi first = rm.getRoi(e.getValue().get(0));
			sb.append(e.getKey()).append(':').append(e.getValue().size()).append(':').append(styleKey(first)).append(';');
		}
		String sig = sb.toString();
		if (!always && sig.equals(signature)) {
			return;
		}
		signature = sig;
		rebuild(imp, rm, layers);
	}

	private static String styleKey(Roi r) {
		return r == null ? "" : r.getStrokeColor() + "/" + r.getFillColor() + "/" + r.getStrokeWidth() + "/" + r.getProperty(HIDDEN) + "/" + r.getProperty(LABEL);
	}

	private void rebuild(ImagePlus imp, RoiManager rm, LinkedHashMap<String, List<Integer>> layers) {
		updating = true;
		Object selected = table.getSelectionCount() == 1 ? table.getSelection()[0].getData() : null;
		table.removeAll();
		for (Image i : swatches) {
			i.dispose();
		}
		swatches.clear();
		if (imp == null) {
			title.setText("Layers: no image");
		} else {
			title.setText("Layers: " + imp.getTitle());
		}
		/* The topmost layer first */
		List<String> keys = new ArrayList<>(layers.keySet());
		java.util.Collections.reverse(keys);
		for (String k : keys) {
			List<Integer> idx = layers.get(k);
			Roi first = rm.getRoi(idx.get(0));
			TableItem it = new TableItem(table, SWT.NONE);
			it.setText(0, k);
			String kind = kind(rm, idx);
			it.setText(1, idx.size() + " " + (idx.size() == 1 ? kind.substring(0, kind.length() - 1) : kind));
			it.setImage(0, swatch(first));
			it.setChecked(!hidden(imp, first));
			it.setData(k);
		}
		/* The image layers (topmost first), then the other elements of the overlay */
		List<ImageRoi> images = GeoImageLayers.layers(imp);
		for (int i = images.size() - 1; i >= 0; i--) {
			ImageRoi r = images.get(i);
			TableItem it = new TableItem(table, SWT.NONE);
			it.setText(0, r.getProperty(GeoImageLayers.LAYER));
			it.setText(1, GeoImageLayers.describe(r));
			it.setChecked(!GeoImageLayers.hidden(r));
			it.setData(IMAGE + r.getProperty(GeoImageLayers.LAYER));
		}
		int others = imp == null || imp.getOverlay() == null ? 0 : imp.getOverlay().size() - images.size();
		if (others > 0) {
			TableItem it = new TableItem(table, SWT.NONE);
			it.setText(0, "Overlay");
			it.setText(1, others + (others == 1 ? " element" : " elements"));
			it.setChecked(!imp.getHideOverlay());
			it.setData(OVERLAY);
		}
		if (imp != null) {
			TableItem it = new TableItem(table, SWT.NONE);
			it.setText(0, imp.getTitle());
			String type = imp.getBitDepth() == 24 ? "RGB" : imp.getBitDepth() + "-bit" + (imp.isInvertedLut() || imp.getProcessor().isColorLut() ? ", LUT" : "");
			Object attribution = imp.getProperty(GeoNewImage.ATTRIBUTION);
			it.setText(1, type + (imp.getStackSize() > 1 ? ", " + imp.getStackSize() + " bands" : "") + (attribution != null ? ", map" : ""));
			it.setChecked(true);
			it.setGrayed(true);
			it.setData(RASTER);
			if (attribution != null) {
				hint.setText("Uncheck a layer to hide it on the image and in the map layout. The topmost layer is drawn last: drag a layer to change the order, double-click to rename it. Image layers (Add) are drawn below the vector layers. Drop files here to add them. Map: " + attribution);
			}
		}
		if (selected != null) {
			for (TableItem it : table.getItems()) {
				if (selected.equals(it.getData())) {
					table.setSelection(it);
				}
			}
		}
		updating = false;
		updateControls();
		content.layout(true, true);
	}

	/* Polygons, lines, points or texts (the most of them) */
	private static String kind(RoiManager rm, List<Integer> idx) {
		int areas = 0, lines = 0, points = 0, texts = 0;
		for (int i : idx) {
			Roi r = rm.getRoi(i);
			if (r instanceof TextRoi) {
				texts++;
			} else if (r instanceof PointRoi) {
				points++;
			} else if (r.isLine() || r instanceof Line) {
				lines++;
			} else {
				areas++;
			}
		}
		int max = Math.max(Math.max(areas, lines), Math.max(points, texts));
		return max == areas ? "polygons" : max == lines ? "lines" : max == points ? "points" : "texts";
	}

	private final List<Control> captions = new ArrayList<>();
	private Image colorImage;

	private static Group group(Composite parent, String text) {
		Group g = new Group(parent, SWT.NONE);
		g.setText(text);
		g.setLayout(new GridLayout(4, false));
		g.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 4, 1));
		return g;
	}

	private void caption(Composite parent, String text) {
		Label l = new Label(parent, SWT.NONE);
		l.setText(text);
		l.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
		captions.add(l);
	}

	private static Spinner spinner(Composite parent, String tip) {
		Spinner sp = new Spinner(parent, SWT.BORDER);
		sp.setToolTipText(tip);
		GridData gd = new GridData(SWT.FILL, SWT.CENTER, false, false);
		gd.widthHint = 56;
		sp.setLayoutData(gd);
		return sp;
	}

	/* The color of the layer on the color button */
	private void showColor(Roi r) {
		Image old = colorImage;
		colorImage = null;
		if (r != null) {
			Display d = color.getDisplay();
			int sz = 14;
			colorImage = new Image(d, sz, sz);
			GC gc = new GC(colorImage);
			Color stroke = r.getStrokeColor() != null ? r.getStrokeColor() : Roi.getColor();
			Color f = r.getFillColor();
			Color c = f != null ? f : stroke;
			org.eclipse.swt.graphics.Color sc = new org.eclipse.swt.graphics.Color(d, c.getRed(), c.getGreen(), c.getBlue());
			gc.setBackground(sc);
			gc.fillRectangle(0, 0, sz, sz);
			gc.setForeground(d.getSystemColor(SWT.COLOR_WIDGET_NORMAL_SHADOW));
			gc.drawRectangle(0, 0, sz - 1, sz - 1);
			gc.dispose();
		}
		color.setImage(colorImage);
		color.getParent().layout();
		if (old != null) {
			old.dispose();
		}
	}

	/* A square of the color of the layer */
	private Image swatch(Roi r) {
		Display d = table.getDisplay();
		int s = Math.max(10, table.getItemHeight() - 6);
		Image img = new Image(d, s, s);
		GC gc = new GC(img);
		Color stroke = r.getStrokeColor() != null ? r.getStrokeColor() : Roi.getColor();
		Color f = r.getFillColor();
		org.eclipse.swt.graphics.Color bg = new org.eclipse.swt.graphics.Color(d, 255, 255, 255);
		gc.setBackground(bg);
		gc.fillRectangle(0, 0, s, s);
		org.eclipse.swt.graphics.Color c = new org.eclipse.swt.graphics.Color(d, (f != null ? f : stroke).getRed(), (f != null ? f : stroke).getGreen(),
				(f != null ? f : stroke).getBlue());
		gc.setBackground(c);
		if (f != null) {
			gc.setAlpha(Math.max(60, f.getAlpha()));
			gc.fillRectangle(1, 1, s - 2, s - 2);
			gc.setAlpha(255);
		}
		gc.setForeground(c);
		gc.setLineWidth(2);
		gc.drawRectangle(1, 1, s - 3, s - 3);
		gc.dispose();
		swatches.add(img);
		return img;
	}

	/* The selected vector layer (null for the overlay, the raster or none) */
	private String selectedLayer() {
		if (table.getSelectionCount() != 1) {
			return null;
		}
		Object k = table.getSelection()[0].getData();
		return k instanceof String s && !s.startsWith("\u0000") ? s : null;
	}

	/* The selected image layer (null if none) */
	private String selectedImage() {
		if (table.getSelectionCount() != 1) {
			return null;
		}
		Object k = table.getSelection()[0].getData();
		return k instanceof String s && s.startsWith(IMAGE) ? s.substring(IMAGE.length()) : null;
	}

	private void updateControls() {
		String image = selectedImage();
		blend.setEnabled(image != null);
		if (image != null) {
			imageControls(image);
			return;
		}
		String layer = selectedLayer();
		boolean on = layer != null;
		int index = table.getSelectionIndex();
		int count = 0;
		for (TableItem it : table.getItems()) {
			if (it.getData() instanceof String s && !s.startsWith("\u0000")) {
				count++;
			}
		}
		up.setEnabled(on && index > 0);
		down.setEnabled(on && index < count - 1);
		remove.setEnabled(on);
		for (Button b : new Button[] { color, fill, tableButton, zoom, export, worldWind }) {
			b.setEnabled(on);
		}
		opacity.setEnabled(on);
		width.setEnabled(on);
		labelField.setEnabled(on);
		labelSize.setEnabled(on);
		labelPlace.setEnabled(on);
		labelScale.setEnabled(on);
		if (!on && shownStyle != null) {
			shownStyle = null;
			showColor(null);
		}
		if (on && !layer.equals(shownStyle)) {
			/* The style of the first feature (once for a layer: not while it is edited) */
			shownStyle = layer;
			Roi r = first(layer);
			if (r != null) {
				updating = true;
				Color f = r.getFillColor();
				Color s = r.getStrokeColor();
				fill.setSelection(f != null);
				Color a = f != null ? f : s;
				opacity.setSelection(a == null ? 100 : (int) Math.round(a.getAlpha() * 100 / 255.0));
				width.setSelection((int) Math.round(r.getStrokeWidth() * 10));
				showColor(r);
				/* The label of the layer */
				List<String> names = fields(rois(layer));
				LayerLabel lb = LayerLabel.decode(r.getProperty(LABEL));
				labelField.removeAll();
				labelField.add(NO_LABEL);
				for (String n : names) {
					labelField.add(n);
				}
				labelField.select(lb == null ? 0 : Math.max(0, names.indexOf(lb.field()) + 1));
				labelSize.setSelection(lb == null ? 11 : (int) Math.round(lb.size()));
				labelPlace.select(lb == null ? 0 : Math.max(0, java.util.Arrays.asList(PLACES).indexOf(lb.place())));
				labelScale.setText(lb == null || !(lb.maxScale() > 0) ? "" : String.valueOf(Math.round(lb.maxScale())));
				updating = false;
			}
		}
	}

	/* The controls for an image layer: order, remove, opacity and blend */
	private void imageControls(String image) {
		List<String> rows = new ArrayList<>();
		for (TableItem it : table.getItems()) {
			if (it.getData() instanceof String s && s.startsWith(IMAGE)) {
				rows.add(s.substring(IMAGE.length()));
			}
		}
		int i = rows.indexOf(image);
		up.setEnabled(i > 0);
		down.setEnabled(i >= 0 && i < rows.size() - 1);
		remove.setEnabled(true);
		for (Button b : new Button[] { color, fill, tableButton, zoom, export, worldWind }) {
			b.setEnabled(false);
		}
		width.setEnabled(false);
		labelField.setEnabled(false);
		labelSize.setEnabled(false);
		labelPlace.setEnabled(false);
		labelScale.setEnabled(false);
		opacity.setEnabled(true);
		String key = IMAGE + image;
		ImageRoi r = current == null ? null : GeoImageLayers.find(current, image);
		if (r != null && !key.equals(shownStyle)) {
			shownStyle = key;
			updating = true;
			opacity.setSelection((int) Math.round(GeoImageLayers.opacity(r) * 100));
			blend.select(GeoImageLayers.multiply(r) ? 1 : 0);
			showColor(null);
			updating = false;
		}
	}

	private Roi first(String layer) {
		RoiManager rm = RoiManager.getInstance2();
		List<Integer> idx = layers(rm).get(layer);
		return idx == null || idx.isEmpty() ? null : rm.getRoi(idx.get(0));
	}

	/* -------------------------------------------------------------- actions */

	private void toggle(TableItem it) {
		if (updating) {
			return;
		}
		ImagePlus imp = current;
		Object k = it.getData();
		if (imp == null) {
			return;
		}
		if (RASTER.equals(k)) {
			/* The raster is always shown */
			it.setChecked(true);
			return;
		}
		if (OVERLAY.equals(k)) {
			imp.setHideOverlay(!it.getChecked());
			return;
		}
		if (k instanceof String s && s.startsWith(IMAGE)) {
			GeoImageLayers.setHidden(imp, s.substring(IMAGE.length()), !it.getChecked());
			return;
		}
		String layer = (String) k;
		setOnLayer(layer, HIDDEN, it.getChecked() ? null : "true");
		if (it.getChecked()) {
			/* Shown again: the ROI Manager shows its ROIs (without the still hidden layers) */
			RoiManager rm = RoiManager.getInstance2();
			if (rm != null && rm.getCount() > 0) {
				rm.runCommand(imp, "Show All");
			}
		}
		enforce(imp);
		imp.draw();
	}

	/* Moves the selected layer up (-1) or down (+1) in the list: the order of the ROIs in the ROI Manager */
	private void move(int dir) {
		String image = selectedImage();
		if (image != null && current != null) {
			GeoImageLayers.move(current, image, dir);
			refresh(true);
			return;
		}
		String layer = selectedLayer();
		RoiManager rm = RoiManager.getInstance2();
		if (layer == null || rm == null) {
			return;
		}
		List<String> order = new ArrayList<>(layers(rm).keySet());
		int i = order.indexOf(layer);
		/* The list shows the topmost layer first: up in the list is later in the ROI Manager */
		int j = i - dir;
		if (i < 0 || j < 0 || j >= order.size()) {
			return;
		}
		order.set(i, order.get(j));
		order.set(j, layer);
		reorder(order, layer);
	}

	/*
	 * Moves a layer in the list before (or after) another layer (null: to the
	 * bottom of the list)
	 */
	private void moveTo(String layer, String target, boolean after) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null || layer.equals(target)) {
			return;
		}
		/* The order of the list: the topmost first */
		List<String> list = new ArrayList<>(layers(rm).keySet());
		java.util.Collections.reverse(list);
		if (!list.remove(layer)) {
			return;
		}
		int t = target == null ? list.size() : list.indexOf(target);
		if (t < 0) {
			t = list.size();
		} else if (after && target != null) {
			t++;
		}
		list.add(Math.min(t, list.size()), layer);
		java.util.Collections.reverse(list);
		reorder(list, layer);
	}

	/* The ROIs of the ROI Manager in the order of the layers (the bottom first); the layer is selected again */
	private void reorder(List<String> order, String layer) {
		RoiManager rm = RoiManager.getInstance2();
		LinkedHashMap<String, List<Integer>> layers = layers(rm);
		if (order.equals(new ArrayList<>(layers.keySet()))) {
			return;
		}
		Roi[] rois = rm.getRoisAsArray();
		List<Roi> sorted = new ArrayList<>();
		for (String k : order) {
			for (int index : layers.get(k)) {
				sorted.add(rois[index]);
			}
		}
		ImagePlus imp = current;
		rm.reset();
		for (Roi r : sorted) {
			rm.addRoi(r);
		}
		if (imp != null) {
			rm.runCommand(imp, "Show All");
			enforce(imp);
		}
		refresh(true);
		for (TableItem it : table.getItems()) {
			if (layer.equals(it.getData())) {
				table.setSelection(it);
			}
		}
		updateControls();
	}

	private void removeLayer() {
		String image = selectedImage();
		if (image != null && current != null) {
			if (MessageDialog.openQuestion(getSite().getShell(), "Layers", "Remove the image layer " + image + " from " + current.getTitle() + "?")) {
				GeoImageLayers.remove(current, image);
			}
			return;
		}
		String layer = selectedLayer();
		RoiManager rm = RoiManager.getInstance2();
		if (layer == null || rm == null) {
			return;
		}
		List<Integer> idx = layers(rm).get(layer);
		if (idx == null || !MessageDialog.openQuestion(getSite().getShell(), "Layers",
				"Remove the layer " + layer + " (" + idx.size() + (idx.size() == 1 ? " feature" : " features") + ") from the ROI Manager? A saved file of the layer is not changed.")) {
			return;
		}
		for (int k = idx.size() - 1; k >= 0; k--) {
			rm.delete(idx.get(k));
		}
		if (current != null) {
			current.draw();
		}
	}

	private void chooseColor() {
		String layer = selectedLayer();
		Roi r = layer == null ? null : first(layer);
		if (r == null) {
			return;
		}
		ColorDialog cd = new ColorDialog(getSite().getShell());
		Color c = r.getFillColor() != null ? r.getFillColor() : r.getStrokeColor() != null ? r.getStrokeColor() : Roi.getColor();
		cd.setRGB(new RGB(c.getRed(), c.getGreen(), c.getBlue()));
		RGB rgb = cd.open();
		if (rgb != null) {
			applyStyle(new Color(rgb.red, rgb.green, rgb.blue));
		}
	}

	/* The color (null: as before), fill, opacity and width for all features of the selected layer */
	private void applyStyle(Color newColor) {
		if (updating) {
			return;
		}
		String image = selectedImage();
		if (image != null) {
			if (current != null) {
				GeoImageLayers.setOpacity(current, image, opacity.getSelection() / 100.0);
				refresh(true);
			}
			return;
		}
		String layer = selectedLayer();
		RoiManager rm = RoiManager.getInstance2();
		if (layer == null || rm == null) {
			return;
		}
		Roi f0 = first(layer);
		Color base = newColor;
		if (base == null) {
			base = f0.getFillColor() != null ? f0.getFillColor() : f0.getStrokeColor() != null ? f0.getStrokeColor() : Roi.getColor();
		}
		int alpha = (int) Math.round(opacity.getSelection() * 255 / 100.0);
		Color opaque = new Color(base.getRed(), base.getGreen(), base.getBlue());
		Color transparent = new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha);
		double w = width.getSelection() / 10.0;
		for (int i : layers(rm).get(layer)) {
			Roi r = rm.getRoi(i);
			if (r instanceof ImageRoi || r instanceof TextRoi) {
				continue;
			}
			boolean area = r.isArea() && !(r instanceof PointRoi);
			if (fill.getSelection() && area) {
				r.setFillColor(transparent);
				r.setStrokeColor(opaque);
			} else {
				r.setFillColor(null);
				r.setStrokeColor(fill.getSelection() ? opaque : transparent);
			}
			r.setStrokeWidth(w);
		}
		if (current != null) {
			current.draw();
		}
		showColor(first(layer));
		refresh(true);
	}

	/* The label field and size of the selected layer */
	private void applyLabel() {
		String layer = selectedLayer();
		if (updating || layer == null || current == null) {
			return;
		}
		int i = labelField.getSelectionIndex();
		double scale = 0;
		try {
			String t = labelScale.getText().replace(" ", "").replace("'", "");
			scale = t.isEmpty() ? 0 : Double.parseDouble(t);
		} catch (NumberFormatException e) {
			/* Always */
		}
		setOnLayer(layer, LABEL, i <= 0 ? null
				: new LayerLabel(labelField.getItem(i), labelSize.getSelection(), PLACES[Math.max(0, labelPlace.getSelectionIndex())], Math.max(0, scale)).encode());
		current.draw();
		ImageCanvas ic = current.getCanvas();
		if (ic != null && !ic.isDisposed()) {
			ic.redraw();
		}
	}

	/* ------------------------------------------------- drag and drop, rename */

	/* The layer dragged in the list (null: no drag of this list) */
	private String draggedLayer;

	/*
	 * Layers dragged in the list change the order; files dropped on the view open
	 * (rasters, vector files as layers, GPX files, point clouds)
	 */
	private void dragAndDrop() {
		org.eclipse.jface.util.LocalSelectionTransfer local = org.eclipse.jface.util.LocalSelectionTransfer.getTransfer();
		org.eclipse.swt.dnd.DragSource ds = new org.eclipse.swt.dnd.DragSource(table, org.eclipse.swt.dnd.DND.DROP_MOVE);
		ds.setTransfer(local);
		ds.addDragListener(new org.eclipse.swt.dnd.DragSourceAdapter() {
			@Override
			public void dragStart(org.eclipse.swt.dnd.DragSourceEvent e) {
				String layer = selectedLayer();
				e.doit = layer != null;
				if (e.doit) {
					local.setSelection(new org.eclipse.jface.viewers.StructuredSelection(layer));
					draggedLayer = layer;
				}
			}

			@Override
			public void dragFinished(org.eclipse.swt.dnd.DragSourceEvent e) {
				local.setSelection(null);
				draggedLayer = null;
			}
		});
		org.eclipse.swt.dnd.DropTarget dt = new org.eclipse.swt.dnd.DropTarget(table,
				org.eclipse.swt.dnd.DND.DROP_MOVE | org.eclipse.swt.dnd.DND.DROP_COPY | org.eclipse.swt.dnd.DND.DROP_DEFAULT);
		dt.setTransfer(local, org.eclipse.swt.dnd.FileTransfer.getInstance());
		dt.addDropListener(new org.eclipse.swt.dnd.DropTargetAdapter() {
			@Override
			public void dragEnter(org.eclipse.swt.dnd.DropTargetEvent e) {
				dragOver(e);
			}

			@Override
			public void dragOperationChanged(org.eclipse.swt.dnd.DropTargetEvent e) {
				dragOver(e);
			}

			@Override
			public void dragOver(org.eclipse.swt.dnd.DropTargetEvent e) {
				/* Not a layer of this list (e.g., files of the Project Explorer, which also offers its selection): the files */
				if (draggedLayer == null) {
					for (org.eclipse.swt.dnd.TransferData d : e.dataTypes) {
						if (org.eclipse.swt.dnd.FileTransfer.getInstance().isSupportedType(d)) {
							e.currentDataType = d;
						}
					}
				}
				if (org.eclipse.swt.dnd.FileTransfer.getInstance().isSupportedType(e.currentDataType)) {
					e.detail = org.eclipse.swt.dnd.DND.DROP_COPY;
					e.feedback = org.eclipse.swt.dnd.DND.FEEDBACK_NONE;
					return;
				}
				e.detail = org.eclipse.swt.dnd.DND.DROP_MOVE;
				e.feedback = org.eclipse.swt.dnd.DND.FEEDBACK_SCROLL
						| (e.item instanceof TableItem it && layerOfRow(it) != null ? (below(it, e.y) ? org.eclipse.swt.dnd.DND.FEEDBACK_INSERT_AFTER
								: org.eclipse.swt.dnd.DND.FEEDBACK_INSERT_BEFORE) : org.eclipse.swt.dnd.DND.FEEDBACK_NONE);
			}

			@Override
			public void drop(org.eclipse.swt.dnd.DropTargetEvent e) {
				if (org.eclipse.swt.dnd.FileTransfer.getInstance().isSupportedType(e.currentDataType)) {
					GeoFiles.dropped(table.getShell(), e.data);
					return;
				}
				String layer = draggedLayer;
				if (layer == null) {
					return;
				}
				/* On a layer: before or after it; on the overlay, the raster or below the rows: to the bottom */
				TableItem it = e.item instanceof TableItem t ? t : null;
				String target = it == null ? null : layerOfRow(it);
				moveTo(layer, target, it != null && below(it, e.y));
			}
		});
	}

	/* The vector layer of a row (null for the overlay and the raster) */
	private static String layerOfRow(TableItem it) {
		return it.getData() instanceof String s && !s.startsWith("\u0000") ? s : null;
	}

	/* The display y in the lower half of the row */
	private boolean below(TableItem it, int displayY) {
		org.eclipse.swt.graphics.Rectangle b = it.getBounds();
		int y = table.toControl(0, displayY).y;
		return y > b.y + b.height / 2;
	}

	/* Renames the selected layer (its group name or its layer property) */
	private void rename() {
		String image = selectedImage();
		if (image != null && current != null) {
			org.eclipse.jface.dialogs.InputDialog d = new org.eclipse.jface.dialogs.InputDialog(getSite().getShell(), "Rename Layer", "The new name of the image layer " + image + ":",
					image, v -> v == null || v.isBlank() ? "The name is empty" : v.trim().equals(image) || GeoImageLayers.find(current, v.trim()) == null ? null : "An image layer has this name");
			if (d.open() == org.eclipse.jface.window.Window.OK && GeoImageLayers.rename(current, image, d.getValue().trim())) {
				refresh(true);
			}
			return;
		}
		String layer = selectedLayer();
		if (layer == null) {
			return;
		}
		org.eclipse.jface.dialogs.InputDialog d = new org.eclipse.jface.dialogs.InputDialog(getSite().getShell(), "Rename Layer", "The new name of the layer " + layer + ":", layer,
				v -> v == null || v.isBlank() ? "The name is empty" : null);
		if (d.open() != org.eclipse.jface.window.Window.OK || d.getValue().trim().equals(layer)) {
			return;
		}
		String name = d.getValue().trim();
		renameLayer(layer, name);
		refresh(true);
		for (TableItem it : table.getItems()) {
			if (name.equals(it.getData())) {
				table.setSelection(it);
			}
		}
		updateControls();
	}

	private void renameLayer(String layer, String name) {
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null) {
			return;
		}
		if (layers(rm).containsKey(name)) {
			MessageDialog.openInformation(getSite().getShell(), "Layers", "There is already a layer " + name + ".");
			return;
		}
		java.util.Set<Integer> groups = new java.util.HashSet<>();
		for (Roi r : rois(layer)) {
			String prop = r.getProperty(GeoVectorLayer.LAYER);
			if (prop != null && !prop.isBlank()) {
				r.setProperty(GeoVectorLayer.LAYER, name);
			} else if (r.getGroup() > 0) {
				groups.add(r.getGroup());
			} else {
				/* The ROIs without layer and group become a layer */
				r.setProperty(GeoVectorLayer.LAYER, name);
			}
		}
		for (int g : groups) {
			Roi.setGroupName(g, name);
		}
		if (current != null) {
			current.draw();
		}
	}

	/* Sets (null: removes) a property on all features of the layer */
	private void setOnLayer(String layer, String key, String value) {
		for (Roi r : rois(layer)) {
			r.setProperty(key, value);
		}
	}

	/* The features of the layer */
	private List<Roi> rois(String layer) {
		RoiManager rm = RoiManager.getInstance2();
		List<Roi> l = new ArrayList<>();
		List<Integer> idx = rm == null ? null : layers(rm).get(layer);
		if (idx != null) {
			for (int i : idx) {
				l.add(rm.getRoi(i));
			}
		}
		return l;
	}

	private void showTable() {
		String layer = selectedLayer();
		if (layer != null) {
			GeoAttributes.showRois(rois(layer), current);
		}
	}

	private void zoomTo() {
		String layer = selectedLayer();
		ImagePlus imp = current;
		if (layer == null || imp == null || imp.getCanvas() == null) {
			return;
		}
		Rectangle2D b = null;
		for (Roi r : RoiGrid.onImage(rois(layer), imp)) {
			Rectangle2D rb = r.getFloatPolygon().getFloatBounds();
			b = b == null ? rb : b.createUnion(rb);
		}
		if (b != null) {
			GeoZoom.zoomTo(imp.getCanvas(), b);
		}
	}

	/* Export and WorldWind with the features of the layer selected in the ROI Manager */
	private void run(String command) {
		String layer = selectedLayer();
		RoiManager rm = RoiManager.getInstance2();
		if (layer == null || rm == null) {
			return;
		}
		List<Integer> idx = layers(rm).get(layer);
		int[] sel = idx.stream().mapToInt(Integer::intValue).toArray();
		rm.setSelectedIndexes(sel);
		Roi f = rm.getRoi(sel[0]);
		GdalExportDialog.preferSelected = true;
		GeoWorldWindDialog.onlyGroup = GdalExport.groupLayerName(f.getGroup());
		try {
			getSite().getService(IHandlerService.class).executeCommand(command, null);
		} catch (Exception e) {
			Shell s = getSite().getShell();
			MessageDialog.openInformation(s, "Layers", "The action is not available now: " + e.getMessage());
		} finally {
			GdalExportDialog.preferSelected = false;
			GeoWorldWindDialog.onlyGroup = null;
		}
	}

	@Override
	public void setFocus() {
		table.setFocus();
	}

	@Override
	public void dispose() {
		for (Image i : swatches) {
			i.dispose();
		}
		swatches.clear();
		if (bold != null) {
			bold.dispose();
		}
		if (colorImage != null) {
			colorImage.dispose();
		}
		super.dispose();
	}
}
