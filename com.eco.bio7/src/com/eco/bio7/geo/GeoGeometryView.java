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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.prefs.Preferences;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Path;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Scale;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;

import com.eco.bio7.gdal.ui.GdalActivation;
import com.eco.bio7.geo.GeoGeometry.Input;
import com.eco.bio7.geo.GeoGeometry.Options;
import com.eco.bio7.geo.GeoGeometry.Outcome;
import com.eco.bio7.geo.GeoGeometryOps.Item;
import com.eco.bio7.geo.GeoGeometryOps.Relation;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.ImageCanvas;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;

/**
 * The Geometry view: the geometry operations (JTS) on the layers of the
 * current georeferenced image or on vector files, with the parameters of the
 * chosen operation only. The result is previewed on the image while the
 * parameters, the ROIs or the selection change (drawn on the canvas, not added
 * to the image); Apply creates the new ROI layer and/or the vector file.
 */
public class GeoGeometryView extends ViewPart {

	/** The id of the view. */
	public static final String ID = "com.eco.bio7.geo.GeoGeometryView";

	/* Larger inputs (features) are previewed with the Preview button only */
	private static final int LIVE_LIMIT = 3000;
	/* The vertices drawn in the preview at most */
	private static final int DRAW_LIMIT = 400_000;

	/* The kinds of parameters */
	private static final int NUM = 0, RATIO = 1, CHOICE = 2, CHECK = 3, ATTR_A = 4, ATTR_B = 5, INT = 6, TEXT = 7, CHECKS = 8;

	/* A parameter: the option (d1, d2, d3, c1, c2, c3, b1, b2, text), the label, the kind, the items of a choice, the default and the tooltip */
	private record P(String key, String label, int kind, String[] items, String def, String tip) {
	}

	/* A source of an input in the choices */
	private record Src(int code, String layer, String file, String label) {
	}

	/* The preview: shapes in pixel coordinates of the image (kind 0 points, 1 lines, 2 polygons) */
	private record Shape(int kind, List<double[]> parts) {
	}

	private record Preview(ImagePlus imp, List<Shape> shapes, boolean selection) {
	}

	private static volatile Preview preview;

	private static final String CHOOSE = "Vector file...";

	private final Preferences prefs = Preferences.userNodeForPackage(GeoGeometryView.class).node("geometry");
	private final Map<String, String> values = new HashMap<>();
	private final Map<String, Control> controls = new HashMap<>();
	private final List<String> files = new ArrayList<>();
	private List<Src> srcA = new ArrayList<>(), srcB = new ArrayList<>();
	private ScrolledComposite scroll;
	private Composite content, params;
	private Combo category, operation, inputA, inputB, result;
	private Label labelB, status;
	private Text output, name;
	private Button live, previewButton, apply;
	private ImagePlus current;
	private String signature = "";
	private int generation;
	private boolean running;

	/** Shows the view with the operations of a category (GeoGeometry.LAYER, OVERLAY, RELATION, BUILD). */
	static void show(int category) {
		IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
		try {
			if (page.showView(ID) instanceof GeoGeometryView v) {
				v.select(category);
			}
		} catch (PartInitException e) {
			GeoAnalysis.info(page.getWorkbenchWindow().getShell(), "Geometry", "The Geometry view could not be opened: " + e.getMessage());
		}
	}

	@Override
	public void createPartControl(Composite parent) {
		scroll = new ScrolledComposite(parent, SWT.V_SCROLL | SWT.H_SCROLL);
		scroll.setExpandHorizontal(true);
		scroll.setExpandVertical(true);
		content = new Composite(scroll, SWT.NONE);
		GridLayout gl = new GridLayout(2, false);
		gl.marginWidth = 6;
		gl.verticalSpacing = 4;
		content.setLayout(gl);
		scroll.setContent(content);

		label(content, "Operation:");
		Composite op = new Composite(content, SWT.NONE);
		GridLayout ol = new GridLayout(2, false);
		ol.marginWidth = ol.marginHeight = 0;
		op.setLayout(ol);
		op.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		category = new Combo(op, SWT.READ_ONLY);
		GeoOptionsDialog.systemListColors(category);
		category.setItems(GeoGeometry.CATEGORIES);
		category.setToolTipText("Layer: one layer; Overlay: two layers; Relations: select, join, nearest; Construct: new geometries");
		operation = new Combo(op, SWT.READ_ONLY);
		GeoOptionsDialog.systemListColors(operation);
		operation.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

		label(content, "Input:");
		inputA = new Combo(content, SWT.READ_ONLY);
		GeoOptionsDialog.systemListColors(inputA);
		inputA.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		inputA.setToolTipText("The selection (of the ROI Manager, else of the image), a layer of the ROI Manager (Layers view) or a vector file");
		labelB = label(content, "Second:");
		inputB = new Combo(content, SWT.READ_ONLY);
		GeoOptionsDialog.systemListColors(inputB);
		inputB.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

		params = new Composite(content, SWT.NONE);
		GridLayout pl = new GridLayout(2, false);
		pl.marginWidth = pl.marginHeight = 0;
		params.setLayout(pl);
		params.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));

		Composite pv = new Composite(content, SWT.NONE);
		GridLayout vl = new GridLayout(2, false);
		vl.marginWidth = vl.marginHeight = 0;
		pv.setLayout(vl);
		pv.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		live = new Button(pv, SWT.CHECK);
		live.setText("Live preview");
		live.setToolTipText("Draws the result on the image while the parameters, the ROIs or the selection change (up to " + LIVE_LIMIT + " features)");
		live.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		live.setSelection(prefs.getBoolean("live", true));
		previewButton = new Button(pv, SWT.PUSH);
		previewButton.setText("Preview");
		previewButton.setToolTipText("Computes the preview now (also for vector files and large layers)");
		status = new Label(content, SWT.WRAP);
		GridData sg = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
		sg.widthHint = 180;
		status.setLayoutData(sg);

		label(content, "Result:");
		result = new Combo(content, SWT.READ_ONLY);
		GeoOptionsDialog.systemListColors(result);
		result.setItems("New ROI layer", "Vector file", "ROI layer and vector file");
		result.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		result.select(Math.max(0, Math.min(2, prefs.getInt("result", 0))));
		label(content, "File:");
		Composite fo = new Composite(content, SWT.NONE);
		GridLayout fl = new GridLayout(2, false);
		fl.marginWidth = fl.marginHeight = 0;
		fo.setLayout(fl);
		fo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		output = new Text(fo, SWT.BORDER);
		output.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		output.setText(prefs.get("output", ""));
		output.setToolTipText("GeoPackage (.gpkg: a new or replaced layer of the file), GeoJSON, Shapefile or FlatGeobuf");
		Button browse = new Button(fo, SWT.PUSH);
		browse.setText("...");
		browse.setToolTipText("Choose the output file");
		label(content, "Name:");
		name = new Text(content, SWT.BORDER);
		name.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		name.setMessage("(the operation)");
		name.setToolTipText("The name of the new layer");
		apply = new Button(content, SWT.PUSH);
		apply.setText("Apply");
		apply.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));

		category.addListener(SWT.Selection, e -> {
			operation.setItems(GeoGeometry.OPS[category.getSelectionIndex()]);
			operation.select(Math.max(0, Math.min(operation.getItemCount() - 1, prefs.getInt("op" + category.getSelectionIndex(), 0))));
			operationChanged();
		});
		operation.addListener(SWT.Selection, e -> operationChanged());
		inputA.addListener(SWT.Selection, e -> sourceChosen(inputA, srcA));
		inputB.addListener(SWT.Selection, e -> sourceChosen(inputB, srcB));
		live.addListener(SWT.Selection, e -> {
			prefs.putBoolean("live", live.getSelection());
			if (live.getSelection()) {
				schedule();
			} else {
				clearPreview();
			}
		});
		previewButton.addListener(SWT.Selection, e -> preview(true));
		result.addListener(SWT.Selection, e -> {
			prefs.putInt("result", result.getSelectionIndex());
			output.setEnabled(result.getSelectionIndex() != GeoGeometry.TO_ROIS);
			browse.setEnabled(output.getEnabled());
		});
		output.setEnabled(result.getSelectionIndex() != GeoGeometry.TO_ROIS);
		browse.setEnabled(output.getEnabled());
		browse.addListener(SWT.Selection, e -> {
			FileDialog fd = new FileDialog(getSite().getShell(), SWT.SAVE);
			fd.setFilterExtensions(new String[] { "*.gpkg", "*.geojson", "*.shp", "*.fgb" });
			fd.setFilterNames(new String[] { "GeoPackage", "GeoJSON", "Shapefile", "FlatGeobuf" });
			fd.setOverwrite(false);
			String f = fd.open();
			if (f != null) {
				output.setText(f);
				prefs.put("output", f);
			}
		});
		apply.addListener(SWT.Selection, e -> apply());

		for (String f : prefs.get("files", "").split("\n")) {
			if (!f.isBlank() && java.nio.file.Files.isRegularFile(java.nio.file.Path.of(f))) {
				files.add(f);
			}
		}
		current = WindowManager.getCurrentImage();
		category.select(Math.max(0, Math.min(3, prefs.getInt("category", 0))));
		operation.setItems(GeoGeometry.OPS[category.getSelectionIndex()]);
		operation.select(Math.max(0, Math.min(operation.getItemCount() - 1, prefs.getInt("op" + category.getSelectionIndex(), 0))));
		operationChanged();

		/* Follows the current image, the layers and the ROIs */
		Display d = parent.getDisplay();
		Runnable[] tick = new Runnable[1];
		tick[0] = () -> {
			if (content.isDisposed()) {
				return;
			}
			ImagePlus imp = WindowManager.getCurrentImage();
			if (imp != current) {
				current = imp;
				clearPreview();
			}
			String sig = signature(imp);
			if (!sig.equals(signature)) {
				signature = sig;
				refreshSources();
				schedule();
			}
			d.timerExec(600, tick[0]);
		};
		d.timerExec(600, tick[0]);
	}

	/** Selects a category (from the buttons of the GDAL view). */
	void select(int c) {
		if (category.isDisposed() || c < 0 || c > 3) {
			return;
		}
		GdalActivation.ensureLoaded(getSite().getShell());
		if (category.getSelectionIndex() != c) {
			category.select(c);
			operation.setItems(GeoGeometry.OPS[c]);
			operation.select(Math.max(0, Math.min(operation.getItemCount() - 1, prefs.getInt("op" + c, 0))));
			operationChanged();
		}
	}

	/* ------------------------------ parameters ------------------------------ */

	private static P[] params(int cat, int op) {
		String[] each = { "Each feature", "All features together" };
		return switch (cat) {
		case GeoGeometry.LAYER -> switch (op) {
		case 0 -> new P[] { new P("d1", "Distance (m):", NUM, null, "10", "Negative: polygons shrink"), new P("d2", "Segments:", INT, null, "8", "Per quarter circle (smoothness)"),
				new P("c1", "Line ends:", CHOICE, new String[] { "Round", "Flat", "Square" }, "0", null), new P("c3", "Result:", CHOICE, new String[] { "Each feature", "Merged into one" }, "0", null),
				new P("b1", "Ring only (without the feature)", CHECK, null, "false", "Only the band: outside of the polygon, or inside along its border with a negative distance; with its area (ring_m2, ring_ha)") };
		case 1 -> new P[] { new P("text", "Attribute:", ATTR_A, null, "", "Features with the same value are united; empty: all together") };
		case 2 -> new P[] { new P("d1", "Tolerance (m):", NUM, null, "1", null),
				new P("c2", "Method:", CHOICE, new String[] { "Topology preserving", "Douglas-Peucker (fast)", "Shared borders (no gaps)" }, "0", "Shared borders: polygons without overlaps (a coverage)") };
		case 3 -> new P[] { new P("c3", "Hull of:", CHOICE, each, "0", null) };
		case 4 -> new P[] { new P("d3", "Ratio:", RATIO, null, "0.3", "0: tight, 1: the convex hull"), new P("b1", "Holes", CHECK, null, "false", null), new P("c3", "Hull of:", CHOICE, each, "0", null) };
		case 5 -> new P[] { new P("c2", "Point:", CHOICE, new String[] { "Centroid", "Inside the feature", "Pole of inaccessibility" }, "0",
				"The centroid can lie outside of bent polygons; the pole is farthest from the border (with the radius)") };
		case 6 -> new P[] { new P("c2", "Shape:", CHOICE, new String[] { "Box", "Rotated rectangle", "Circle" }, "1", "Rotated rectangle: length, width and azimuth"), new P("c3", "Shape of:", CHOICE, each, "0", null) };
		case 10 -> new P[] { new P("text", "Measure:", CHECKS, GeoGeometryOps.SHAPE_MEASURES, "11110111", null),
				new P("d1", "Edge distance (m):", NUM, null, "10", "Core area: the area farther than this from the edge (e.g., habitat without edge effects)") };
		default -> new P[0];
		};
		case GeoGeometry.RELATION -> {
			String[] rel = new String[Relation.values().length];
			for (int i = 0; i < rel.length; i++) {
				rel[i] = Relation.values()[i].label;
			}
			yield switch (op) {
			case 0 -> new P[] { new P("c1", "Input:", CHOICE, rel, "0", "The relation of the input features to the second layer"), new P("d1", "Distance (m):", NUM, null, "10", "For \"is within the distance of\""),
					new P("b1", "Invert (features without the relation)", CHECK, null, "false", null) };
			case 1 -> new P[] { new P("c1", "Input:", CHOICE, rel, "0", null), new P("d1", "Distance (m):", NUM, null, "10", "For \"is within the distance of\""),
					new P("text", "Statistics of:", ATTR_B, null, "", "Sum, mean, minimum and maximum of a numeric attribute of the matches (e.g., tree height)"),
					new P("b2", "Keep features without a match", CHECK, null, "true", null) };
			case 2 -> new P[] { new P("b2", "As connecting lines", CHECK, null, "false", "The lines from each feature to its nearest neighbour (touching neighbours: no line, a dot in the preview)"),
					new P("b1", "Skip touching neighbours", CHECK, null, "false", "Touching and overlapping features are no neighbours: the distance to the nearest separate feature (e.g., patches of a land cover map)") };
			default -> new P[] { new P("d1", "Count within (m):", NUM, null, "10", "n_within: the features of the second layer within this distance"),
					new P("b1", "Shape difference (Hausdorff, Fr\u00e9chet)", CHECK, null, "false", "The largest deviation of the outline from the nearest or most overlapping feature of the second layer") };
			};
		}
		case GeoGeometry.BUILD -> switch (op) {
		case 2 -> new P[] { new P("d1", "Cell size (m):", NUM, null, "100", "The side of the squares, the distance of the hexagon centres"),
				new P("c1", "Shape:", CHOICE, new String[] { "Squares", "Hexagons" }, "0", null),
				new P("c2", "Cells:", CHOICE, new String[] { "All of the extent", "Touching the features", "Clipped to the features" }, "1", null) };
		case 3 -> new P[] { new P("c3", "Count:", CHOICE, new String[] { "Per feature", "Per hectare" }, "0", null), new P("d2", "Number:", NUM, null, "10", null),
				new P("d3", "Min. distance (m):", NUM, null, "0", "Points at least this far apart (within a feature)"), new P("text", "Seed:", TEXT, null, "1", "The same seed gives the same points") };
		case 4 -> new P[] { new P("d1", "Spacing (m):", NUM, null, "10", null), new P("b1", "Points at the line ends", CHECK, null, "true", null) };
		default -> new P[0];
		};
		default -> new P[0];
		};
	}

	private String key(String k) {
		return category.getSelectionIndex() + "." + operation.getSelectionIndex() + "." + k;
	}

	private void operationChanged() {
		int cat = category.getSelectionIndex(), op = operation.getSelectionIndex();
		prefs.putInt("category", cat);
		prefs.putInt("op" + cat, op);
		for (Control c : params.getChildren()) {
			c.dispose();
		}
		controls.clear();
		for (P p : params(cat, op)) {
			String v = values.computeIfAbsent(key(p.key()), k -> prefs.get(k, p.def()));
			build(p, v);
		}
		boolean second = GeoGeometry.needsSecond(cat, op);
		labelB.setText(cat == GeoGeometry.BUILD ? "Clip to:" : "Second:");
		((GridData) labelB.getLayoutData()).exclude = !second;
		((GridData) inputB.getLayoutData()).exclude = !second;
		labelB.setVisible(second);
		inputB.setVisible(second);
		refreshSources();
		relayout();
		schedule();
	}

	private void build(P p, String v) {
		String k = key(p.key());
		if (p.kind() == CHECKS) {
			/* Several checks, stored as a text of 1 and 0 */
			Label l = label(params, p.label());
			l.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 2, 1));
			boolean[] f = GeoGeometry.flags(v, p.items().length);
			Button[] bs = new Button[p.items().length];
			for (int i = 0; i < bs.length; i++) {
				Button b = new Button(params, SWT.CHECK);
				b.setText(p.items()[i]);
				b.setSelection(f[i]);
				GridData g = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
				g.horizontalIndent = 8;
				b.setLayoutData(g);
				bs[i] = b;
				b.addListener(SWT.Selection, e -> {
					StringBuilder s = new StringBuilder();
					for (Button x : bs) {
						s.append(x.getSelection() ? '1' : '0');
					}
					changed(k, s.toString());
				});
			}
			return;
		}
		if (p.kind() == CHECK) {
			Button b = new Button(params, SWT.CHECK);
			b.setText(p.label());
			b.setSelection(Boolean.parseBoolean(v));
			b.setToolTipText(p.tip());
			b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
			b.addListener(SWT.Selection, e -> changed(k, String.valueOf(b.getSelection())));
			controls.put(p.key(), b);
			return;
		}
		Label l = label(params, p.label());
		l.setToolTipText(p.tip());
		switch (p.kind()) {
		case CHOICE -> {
			Combo c = new Combo(params, SWT.READ_ONLY);
			GeoOptionsDialog.systemListColors(c);
			c.setItems(p.items());
			c.select(Math.max(0, Math.min(p.items().length - 1, parseInt(v))));
			c.setToolTipText(p.tip());
			c.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			c.addListener(SWT.Selection, e -> {
				changed(k, String.valueOf(c.getSelectionIndex()));
				enableDistance();
			});
			controls.put(p.key(), c);
		}
		case ATTR_A, ATTR_B -> {
			Combo c = new Combo(params, SWT.DROP_DOWN);
			c.setText(v);
			c.setToolTipText(p.tip());
			c.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			c.addListener(SWT.Modify, e -> changed(k, c.getText().trim()));
			c.setData("attributes", p.kind() == ATTR_A ? "A" : "B");
			controls.put(p.key(), c);
		}
		case INT -> {
			Spinner s = new Spinner(params, SWT.BORDER);
			s.setValues(Math.max(1, parseInt(v)), 1, 64, 0, 1, 4);
			s.setToolTipText(p.tip());
			s.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			s.addListener(SWT.Modify, e -> changed(k, String.valueOf(s.getSelection())));
			controls.put(p.key(), s);
		}
		case NUM, RATIO -> {
			Composite c = new Composite(params, SWT.NONE);
			GridLayout g = new GridLayout(2, false);
			g.marginWidth = g.marginHeight = 0;
			c.setLayout(g);
			c.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			Text t = new Text(c, SWT.BORDER);
			GridData tg = new GridData(SWT.LEFT, SWT.CENTER, false, false);
			tg.widthHint = 56;
			t.setLayoutData(tg);
			t.setText(v);
			t.setToolTipText(p.tip());
			Scale s = new Scale(c, SWT.HORIZONTAL);
			s.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			s.setMinimum(0);
			s.setMaximum(1000);
			s.setPageIncrement(50);
			boolean ratio = p.kind() == RATIO;
			s.setToolTipText(ratio ? "0 to 1" : "0.1 to 10000 (logarithmic)");
			s.setSelection(toScale(parse(v), ratio));
			boolean[] own = new boolean[1];
			s.addListener(SWT.Selection, e -> {
				double x = fromScale(s.getSelection(), ratio);
				/* The sign of a typed negative distance is kept */
				if (!ratio && parse(t.getText()) < 0) {
					x = -x;
				}
				own[0] = true;
				t.setText(format(x, ratio));
				own[0] = false;
			});
			t.addListener(SWT.Modify, e -> {
				changed(k, t.getText().trim().replace(',', '.'));
				if (!own[0]) {
					s.setSelection(toScale(parse(t.getText()), ratio));
				}
			});
			controls.put(p.key(), t);
			c.setData("text", t);
		}
		default -> {
			Text t = new Text(params, SWT.BORDER);
			t.setText(v);
			t.setToolTipText(p.tip());
			t.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			t.addListener(SWT.Modify, e -> changed(k, t.getText().trim()));
			controls.put(p.key(), t);
		}
		}
	}

	/* The distance of relations only for "is within the distance of" */
	private void enableDistance() {
		if (category.getSelectionIndex() == GeoGeometry.RELATION && controls.get("d1") instanceof Text t && controls.get("c1") instanceof Combo c) {
			boolean on = c.getSelectionIndex() == Relation.DISTANCE.ordinal();
			t.getParent().setEnabled(on);
			for (Control x : t.getParent().getChildren()) {
				x.setEnabled(on);
			}
		}
	}

	private void changed(String k, String v) {
		values.put(k, v);
		prefs.put(k, v);
		schedule();
	}

	private static int toScale(double v, boolean ratio) {
		if (ratio) {
			return (int) Math.round(Math.max(0, Math.min(1, v)) * 1000);
		}
		double a = Math.abs(v);
		return a <= 0.1 ? 0 : (int) Math.round(Math.min(1000, (Math.log10(a) + 1) * 200));
	}

	private static double fromScale(int s, boolean ratio) {
		if (ratio) {
			return s / 1000.0;
		}
		return s == 0 ? 0 : Math.pow(10, s / 200.0 - 1);
	}

	/* A number with about three significant digits */
	private static String format(double x, boolean ratio) {
		if (ratio) {
			return String.format(Locale.ROOT, "%.2f", x);
		}
		double a = Math.abs(x);
		java.math.BigDecimal b = new java.math.BigDecimal(x).round(new java.math.MathContext(a >= 100 ? 3 : 2));
		return b.stripTrailingZeros().toPlainString();
	}

	/* ------------------------------ inputs ------------------------------ */

	/* The choices of the inputs: the selection, the layers of the ROI Manager, the files, the image extent */
	private void refreshSources() {
		int cat = category.getSelectionIndex(), op = operation.getSelectionIndex();
		List<String> layers = GeoGeometry.layers();
		List<Src> a = new ArrayList<>(), b = new ArrayList<>();
		if (cat == GeoGeometry.BUILD) {
			b.add(new Src(GeoGeometry.NONE, null, null, "None"));
		}
		if (cat == GeoGeometry.RELATION && op >= 2) {
			b.add(new Src(GeoGeometry.SAME, null, null, "The same layer"));
		}
		for (List<Src> l : List.of(a, b)) {
			l.add(new Src(GeoGeometry.SELECTION, null, null, "Selection"));
			for (String n : layers) {
				l.add(new Src(GeoGeometry.ROI_LAYER, n, null, "Layer: " + n));
			}
			for (String f : files) {
				l.add(new Src(GeoGeometry.FILE, null, f, "File: " + java.nio.file.Path.of(f).getFileName()));
			}
		}
		if (cat == GeoGeometry.BUILD && op == 2) {
			a.add(new Src(GeoGeometry.IMAGE, null, null, "Extent of the image"));
		}
		a.add(new Src(GeoGeometry.NONE, null, CHOOSE, CHOOSE));
		b.add(new Src(GeoGeometry.NONE, null, CHOOSE, CHOOSE));
		srcA = fill(inputA, a, "srcA");
		srcB = fill(inputB, b, "srcB" + cat);
		updateAttributes();
	}

	/* Fills a choice, keeping the chosen item (else the remembered one, else a layer for the second input) */
	private List<Src> fill(Combo c, List<Src> l, String pref) {
		String old = c.getSelectionIndex() >= 0 ? c.getText() : prefs.get(pref, "");
		String[] items = new String[l.size()];
		for (int i = 0; i < items.length; i++) {
			items[i] = l.get(i).label();
		}
		if (!java.util.Arrays.equals(items, c.getItems())) {
			c.setItems(items);
		}
		int i = java.util.Arrays.asList(items).indexOf(old);
		if (i < 0 || CHOOSE.equals(old)) {
			/* The second input: the second layer by default */
			i = c == inputB && items.length > 2 && !items[0].startsWith("Layer") ? Math.min(1, items.length - 2) : 0;
			if (c == inputB) {
				for (int k = 0; k < l.size(); k++) {
					if (l.get(k).code() == GeoGeometry.ROI_LAYER && (inputA.getSelectionIndex() < 0 || !l.get(k).label().equals(inputA.getText()))) {
						i = k;
						break;
					}
				}
				if (category.getSelectionIndex() == GeoGeometry.BUILD) {
					i = 0;
				}
			}
		}
		c.select(i);
		c.setData("pref", pref);
		return l;
	}

	private void sourceChosen(Combo c, List<Src> l) {
		int i = c.getSelectionIndex();
		if (i >= 0 && CHOOSE.equals(l.get(i).file())) {
			FileDialog fd = new FileDialog(getSite().getShell(), SWT.OPEN);
			fd.setFilterExtensions(new String[] { "*.gpkg;*.shp;*.geojson;*.json;*.fgb;*.kml;*.gml;*.sqlite;*.tab;*.gpx", "*.*" });
			String f = fd.open();
			if (f != null) {
				files.remove(f);
				files.add(0, f);
				while (files.size() > 8) {
					files.remove(files.size() - 1);
				}
				prefs.put("files", String.join("\n", files));
				prefs.put((String) c.getData("pref"), "File: " + java.nio.file.Path.of(f).getFileName());
				c.deselectAll();
			} else {
				c.select(0);
			}
			refreshSources();
		} else if (i >= 0) {
			prefs.put((String) c.getData("pref"), c.getText());
		}
		updateAttributes();
		schedule();
	}

	/* The attribute names of the inputs in the attribute choices */
	private void updateAttributes() {
		ImagePlus imp = current;
		for (Control x : controls.values()) {
			if (x instanceof Combo c && c.getData("attributes") instanceof String which) {
				List<Src> l = "A".equals(which) ? srcA : srcB;
				Combo in = "A".equals(which) ? inputA : inputB;
				int i = in.getSelectionIndex();
				List<String> names = new ArrayList<>();
				if (i >= 0 && i < l.size() && imp != null && GeoReference.of(imp) != null) {
					Src s = l.get(i);
					if (s.code() == GeoGeometry.SELECTION || s.code() == GeoGeometry.ROI_LAYER) {
						try {
							names = GeoGeometry.attributes(GeoGeometry.rois(imp, s.code() == GeoGeometry.ROI_LAYER ? s.layer() : null));
						} catch (RuntimeException e) {
							/* No names */
						}
					}
				}
				String text = c.getText();
				String[] items = names.toArray(new String[0]);
				if (!java.util.Arrays.equals(items, c.getItems())) {
					c.setItems(items);
					c.setText(text);
				}
			}
		}
	}

	private Src source(Combo c, List<Src> l) {
		int i = c.getSelectionIndex();
		return i >= 0 && i < l.size() ? l.get(i) : new Src(GeoGeometry.NONE, null, null, "");
	}

	/* The options of the view */
	private Options options() {
		int cat = category.getSelectionIndex(), op = operation.getSelectionIndex();
		Src a = source(inputA, srcA), b = GeoGeometry.needsSecond(cat, op) ? source(inputB, srcB) : new Src(GeoGeometry.NONE, null, null, "");
		java.util.function.Function<String, String> v = k -> values.getOrDefault(key(k), "");
		return new Options(cat, op, new int[] { CHOOSE.equals(a.file()) ? GeoGeometry.NONE : a.code(), CHOOSE.equals(b.file()) ? GeoGeometry.NONE : b.code() },
				new String[] { a.layer(), b.layer() }, new String[] { a.file(), b.file() }, parse(v.apply("d1")), parse(v.apply("d2")), parse(v.apply("d3")), parseInt(v.apply("c1")),
				parseInt(v.apply("c2")), parseInt(v.apply("c3")), Boolean.parseBoolean(v.apply("b1")), Boolean.parseBoolean(v.apply("b2")), v.apply("text"), result.getSelectionIndex(),
				output.getText().trim(), name.getText().trim());
	}

	/* ------------------------------ preview ------------------------------ */

	private void schedule() {
		int g = ++generation;
		if (!live.getSelection() || running) {
			return;
		}
		content.getDisplay().timerExec(350, () -> {
			if (g == generation && !content.isDisposed()) {
				preview(false);
			}
		});
	}

	/* Computes the preview in a thread (force: also vector files and large layers) */
	private void preview(boolean force) {
		ImagePlus imp = WindowManager.getCurrentImage();
		current = imp;
		boolean geo = imp != null && GeoReference.of(imp) != null;
		Options o = options();
		String problem = GeoGeometry.check(new Options(o.category(), o.op(), o.src(), o.layer(), o.file(), 0, 0, 0, 0, 0, 0, false, false, "", GeoGeometry.TO_FILE, "", ""), geo);
		if (!geo) {
			problem = "Open a georeferenced image for the preview (vector files are computed with Apply).";
		}
		if (problem != null) {
			clearPreview();
			setStatus(problem);
			return;
		}
		if (!force && (o.src()[0] == GeoGeometry.FILE || o.src()[1] == GeoGeometry.FILE)) {
			clearPreview();
			setStatus("A vector file is an input: press Preview.");
			return;
		}
		Input[] rois;
		try {
			rois = GeoGeometry.roiInputs(imp, o);
		} catch (RuntimeException e) {
			setStatus("The ROIs could not be read: " + e.getMessage());
			return;
		}
		int n = 0;
		for (Input in : rois) {
			n += in == null ? 0 : in.items().size();
		}
		if (!force && n > LIVE_LIMIT) {
			clearPreview();
			setStatus(n + " features: press Preview.");
			return;
		}
		int g = generation;
		setStatus("Computing...");
		double[] gt = GdalExport.geoTransform(imp);
		Thread t = new Thread(() -> {
			String text;
			Preview pv = null;
			try {
				Outcome r = GeoGeometry.execute(o, rois, imp, new GeoGeometryOps.Progress() {
					@Override
					public void worked(int done, int total) {
					}

					@Override
					public boolean cancelled() {
						return g != generation;
					}
				});
				boolean sel = r.items() == null;
				List<Item> items = sel ? new ArrayList<>() : r.items();
				if (sel) {
					for (int i : r.selected()) {
						items.add(r.first().items().get(i));
					}
				}
				int[] vertices = new int[1];
				List<Shape> shapes = new ArrayList<>();
				for (Item it : items) {
					shape(it.geometry(), gt, shapes, vertices);
				}
				pv = new Preview(imp, shapes, sel);
				text = sel ? items.size() + " of " + r.first().items().size() + " features match" : items.size() + (items.size() == 1 ? " feature" : " features") + kind(items);
				if (!sel && items.size() > 1 && o.category() == GeoGeometry.RELATION && o.op() == 2 && items.stream().allMatch(it -> Double.valueOf(0).equals(it.attributes().get("nn_dist")))) {
					text += ". All distances are 0: the features touch or overlap their neighbours (see \"Skip touching neighbours\")";
				}
				if (!sel && !items.isEmpty() && measures(o)) {
					text += "\n" + values(items.get(0), r.first());
				}
				if (vertices[0] > DRAW_LIMIT) {
					text += " (drawn in part)";
				}
				if (r.note() != null) {
					text += ". " + r.note();
				}
				if (r.utm() != null) {
					text += " Computed in " + r.utm() + ".";
				}
			} catch (RuntimeException | LinkageError e) {
				text = e.getMessage() == null ? e.toString() : e.getMessage();
			}
			String fin = text;
			Preview fp = pv;
			Display.getDefault().asyncExec(() -> {
				if (g != generation || content.isDisposed()) {
					return;
				}
				setStatus("Preview: " + fin);
				preview = fp;
				redraw(imp);
			});
		}, "Geometry preview");
		t.setDaemon(true);
		t.start();
	}

	/* The operations that add measurements (shown for the first feature in the preview) */
	private static boolean measures(Options o) {
		return o.category() == GeoGeometry.LAYER && (o.op() == 9 || o.op() == 10 || o.op() == 6 || o.op() == 5)
				|| o.category() == GeoGeometry.RELATION && o.op() >= 1;
	}

	/* The new attributes of a result feature: "name: key value, ..." */
	private static String values(Item it, Input first) {
		Map<String, Object> old = it.source() >= 0 && it.source() < first.items().size() ? first.items().get(it.source()).attributes() : Map.of();
		StringBuilder s = new StringBuilder();
		Object n = it.attributes().get("name");
		s.append(n != null ? n : "First feature").append(':');
		for (Map.Entry<String, Object> e : it.attributes().entrySet()) {
			if (old.containsKey(e.getKey())) {
				continue;
			}
			Object v = e.getValue();
			String t = v instanceof Double d ? (Double.isFinite(d) ? new java.math.BigDecimal(d).round(new java.math.MathContext(Math.abs(d) >= 1000 ? 6 : 3)).stripTrailingZeros().toPlainString() : "-")
					: v == null ? "-" : String.valueOf(v);
			s.append(' ').append(e.getKey()).append(' ').append(t).append(',');
		}
		s.setLength(s.length() - 1);
		return s.toString();
	}

	private static String kind(List<Item> items) {
		if (items.isEmpty()) {
			return "";
		}
		String t = items.get(0).geometry().getGeometryType();
		for (Item it : items) {
			if (!it.geometry().getGeometryType().replace("Multi", "").equals(t.replace("Multi", ""))) {
				return "";
			}
		}
		return " (" + t.replace("Multi", "").toLowerCase(Locale.ROOT) + "s)";
	}

	/* The geometry as shapes in pixel coordinates */
	private static void shape(Geometry g, double[] gt, List<Shape> shapes, int[] vertices) {
		if (vertices[0] > DRAW_LIMIT) {
			return;
		}
		if (g instanceof Point p) {
			shapes.add(new Shape(0, List.of(pixels(new Coordinate[] { p.getCoordinate() }, gt))));
			vertices[0]++;
		} else if (g instanceof LineString l) {
			shapes.add(new Shape(1, List.of(pixels(l.getCoordinates(), gt))));
			vertices[0] += l.getNumPoints();
		} else if (g instanceof Polygon p) {
			List<double[]> rings = new ArrayList<>();
			rings.add(pixels(p.getExteriorRing().getCoordinates(), gt));
			for (int i = 0; i < p.getNumInteriorRing(); i++) {
				rings.add(pixels(p.getInteriorRingN(i).getCoordinates(), gt));
			}
			shapes.add(new Shape(2, rings));
			vertices[0] += p.getNumPoints();
		} else {
			for (int i = 0; i < g.getNumGeometries(); i++) {
				shape(g.getGeometryN(i), gt, shapes, vertices);
			}
		}
	}

	/* Map coordinates to pixels: x0, y0, x1, y1, ... */
	private static double[] pixels(Coordinate[] c, double[] gt) {
		double det = gt[1] * gt[5] - gt[2] * gt[4];
		double[] p = new double[c.length * 2];
		for (int i = 0; i < c.length; i++) {
			double dx = c[i].x - gt[0], dy = c[i].y - gt[3];
			p[2 * i] = (gt[5] * dx - gt[2] * dy) / det;
			p[2 * i + 1] = (-gt[4] * dx + gt[1] * dy) / det;
		}
		return p;
	}

	private void clearPreview() {
		ImagePlus imp = preview != null ? preview.imp() : null;
		preview = null;
		redraw(imp);
		if (status != null && !status.isDisposed()) {
			setStatus("");
		}
	}

	private static void redraw(ImagePlus imp) {
		if (imp == null) {
			return;
		}
		GeoCanvas.attach(imp);
		ImageCanvas c = imp.getCanvas();
		if (c != null && !c.isDisposed()) {
			c.redraw();
		}
	}

	/** Draws the preview of the Geometry view on the canvas of the image (called by GeoCanvas). */
	static void paintPreview(ImagePlus imp, GeoCanvas.Viewport c, GC gc) {
		Preview p = preview;
		if (p == null || p.imp() != imp || p.shapes().isEmpty()) {
			return;
		}
		Display d = Display.getCurrent();
		Color line = p.selection() ? new Color(0, 150, 220) : new Color(230, 110, 20);
		int alpha = gc.getAlpha();
		int width = gc.getLineWidth();
		gc.setAntialias(SWT.ON);
		gc.setLineWidth(2);
		gc.setForeground(line);
		gc.setBackground(line);
		gc.setFillRule(SWT.FILL_EVEN_ODD);
		java.awt.Rectangle src = c.getSrcRect();
		Rectangle view = c.getClientArea();
		for (Shape s : p.shapes()) {
			double[] first = s.parts().get(0);
			if (s.kind() == 1 && first.length == 4 && first[0] == first[2] && first[1] == first[3]) {
				/* A line of length 0 (e.g., to a touching neighbour): a ring */
				int x = (int) Math.round(c.screenX(first[0])), y = (int) Math.round(c.screenY(first[1]));
				if (view.contains(x, y)) {
					gc.setAlpha(255);
					gc.drawOval(x - 4, y - 4, 8, 8);
				}
				continue;
			}
			if (s.kind() == 0) {
				int x = (int) Math.round(c.screenX(first[0])), y = (int) Math.round(c.screenY(first[1]));
				if (view.contains(x, y)) {
					gc.setAlpha(255);
					gc.fillOval(x - 4, y - 4, 9, 9);
				}
				continue;
			}
			if (!visible(s, src)) {
				continue;
			}
			Path path = new Path(d);
			try {
				for (double[] ring : s.parts()) {
					for (int i = 0; i < ring.length; i += 2) {
						float x = (float) c.screenX(ring[i]), y = (float) c.screenY(ring[i + 1]);
						if (i == 0) {
							path.moveTo(x, y);
						} else {
							path.lineTo(x, y);
						}
					}
					if (s.kind() == 2) {
						path.close();
					}
				}
				if (s.kind() == 2) {
					gc.setAlpha(60);
					gc.fillPath(path);
				}
				gc.setAlpha(230);
				gc.setLineDash(new int[] { 6, 3 });
				gc.drawPath(path);
				gc.setLineDash(null);
			} finally {
				path.dispose();
			}
		}
		gc.setAlpha(alpha);
		gc.setLineWidth(width);
		line.dispose();
	}

	/* The shape overlaps the visible part of the image */
	private static boolean visible(Shape s, java.awt.Rectangle src) {
		double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
		double[] r = s.parts().get(0);
		for (int i = 0; i < r.length; i += 2) {
			minX = Math.min(minX, r[i]);
			maxX = Math.max(maxX, r[i]);
			minY = Math.min(minY, r[i + 1]);
			maxY = Math.max(maxY, r[i + 1]);
		}
		return maxX >= src.x && minX <= src.x + src.width && maxY >= src.y && minY <= src.y + src.height;
	}

	/* ------------------------------ apply ------------------------------ */

	private void apply() {
		ImagePlus imp = WindowManager.getCurrentImage();
		boolean geo = imp != null && GeoReference.of(imp) != null;
		Options o = options();
		String problem = GeoGeometry.check(o, geo);
		if (problem == null) {
			problem = GeoGeometry.checkOutput(o);
		}
		if (problem != null) {
			GeoAnalysis.info(getSite().getShell(), "Geometry", problem);
			return;
		}
		Input[] rois = geo ? GeoGeometry.roiInputs(imp, o) : new Input[2];
		for (int k = 0; k < 2; k++) {
			if (rois[k] != null && rois[k].items().isEmpty()) {
				GeoAnalysis.info(getSite().getShell(), "Geometry", "The " + (k == 0 ? "input" : "second layer") + " has no ROIs with a geometry.");
				return;
			}
		}
		prefs.put("output", output.getText().trim());
		running = true;
		apply.setEnabled(false);
		setStatus("Applying...");
		GeoGeometry.apply(getSite().getShell(), imp, o, rois, () -> {
			running = false;
			if (!content.isDisposed()) {
				apply.setEnabled(true);
				clearPreview();
				signature = "";
			}
		});
	}

	/* ------------------------------ helpers ------------------------------ */

	/* The image, the ROIs of the ROI Manager (geometry, layer, selection) and the selection of the image */
	private static String signature(ImagePlus imp) {
		StringBuilder s = new StringBuilder();
		s.append(imp == null ? 0 : imp.getID());
		RoiManager rm = RoiManager.getInstance2();
		if (rm != null) {
			Roi[] all = rm.getRoisAsArray();
			s.append('|').append(all.length).append('|').append(java.util.Arrays.toString(rm.getSelectedIndexes()));
			if (all.length <= 20_000) {
				long h = 0;
				for (Roi r : all) {
					h = h * 31 + r.getBounds().hashCode();
					h = h * 31 + r.getGroup();
					h = h * 31 + (r.getName() == null ? 0 : r.getName().hashCode());
					h = h * 31 + java.util.Objects.hashCode(r.getProperty(GeoVectorLayer.LAYER));
				}
				s.append('|').append(h);
			}
		}
		Roi sel = imp == null ? null : imp.getRoi();
		if (sel != null) {
			s.append('|').append(sel.getBounds()).append(sel.getType()).append(sel.size());
		}
		return s.toString();
	}

	private void setStatus(String text) {
		if (status.isDisposed()) {
			return;
		}
		status.setText(text == null ? "" : text);
		status.setToolTipText(text);
		relayout();
	}

	private void relayout() {
		content.layout(true, true);
		scroll.setMinSize(content.computeSize(SWT.DEFAULT, SWT.DEFAULT).x / 2, content.computeSize(SWT.DEFAULT, SWT.DEFAULT).y);
	}

	private static Label label(Composite c, String text) {
		Label l = new Label(c, SWT.NONE);
		l.setText(text);
		l.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
		return l;
	}

	private static double parse(String s) {
		try {
			return Double.parseDouble(s.trim().replace(',', '.'));
		} catch (NumberFormatException | NullPointerException e) {
			return 0;
		}
	}

	private static int parseInt(String s) {
		return (int) Math.round(parse(s));
	}

	@Override
	public void setFocus() {
		operation.setFocus();
	}

	@Override
	public void dispose() {
		generation++;
		ImagePlus imp = preview != null ? preview.imp() : null;
		preview = null;
		redraw(imp);
		super.dispose();
	}
}
