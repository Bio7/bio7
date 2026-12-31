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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.BusyIndicator;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.FieldType;

import ij.IJ;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.gui.RoiListener;
import ij.plugin.frame.RoiManager;

/**
 * A vector layer for digitizing on a georeferenced image (e.g., over a
 * background map): a ROI group with declared fields (text, integer, real).
 * Drawn polygons and lines are added to the layer when they are completed
 * (other selections with "Add Selection to the Layer"); each feature gets the
 * fields, edited in the Table view (ROI Attributes). The layer is saved as
 * GeoPackage with the declared field types; opened again ("Vector as ROIs") it
 * can be edited further.
 */
final class GeoVectorLayer {

	private static final String TITLE = "Vector Layer", TITLE_ADD = "Add Selection to the Layer", TITLE_SAVE = "Save the Vector Layer";
	/* The properties of a feature: its layer and the declared fields (name=type;...) */
	static final String LAYER = "geo_layer", TYPES = "geo_types";
	private static final String[] GEOMETRIES = { "Polygons (areas)", "Lines", "Points" };
	private static final String[] TOOLS = { "polygon", "polyline", "point" };
	/* The drawing tools (ImageJ tool names) and their geometry (index of GEOMETRIES) */
	private static final String[] DRAW = { "Polygon (areas)", "Rectangle (areas)", "Oval (areas)", "Freehand (areas)", "Segmented line (lines)", "Straight line (lines)",
			"Freehand line (lines)", "Point (points)", "Multi-point (points, one feature with several points)" };
	private static final String[] DRAW_TOOLS = { "polygon", "rectangle", "oval", "freehand", "polyline", "line", "freeline", "point", "multipoint" };
	private static final int[] DRAW_GEOMETRY = { 0, 0, 0, 0, 1, 1, 1, 2, 2 };
	private static final String[] FIELD_TYPES = { "text", "integer", "real", "date", "datetime", "boolean" };

	/* The layer being edited */
	private static final class Active {
		String name;
		int group;
		int geometry;
		/* The ImageJ tool */
		String tool;
		Map<String, String> types;
		ImagePlus imp;
		Path file;
		boolean auto;
		/* The snapping distance in screen pixels (0: off) */
		int snap;
		/* The area, the perimeter or the length of each feature as fields */
		boolean measure;
	}

	/* The ROI completed last (added by the listener, not snapped again on the mouse release) */
	private static Roi completed;
	private static final String HOOKED = "com.eco.bio7.geo.snap";

	private static Active active;
	private static RoiListener listener;

	private GeoVectorLayer() {
	}

	/* ---------------------------------------------------------------- the declared fields */

	/** The declared fields of a feature (name to text, integer or real), empty if none. */
	static Map<String, String> types(Roi r) {
		Map<String, String> m = new LinkedHashMap<>();
		String s = r == null ? null : r.getProperty(TYPES);
		if (s == null || s.isBlank()) {
			return m;
		}
		for (String f : s.split(";")) {
			int i = f.indexOf('=');
			if (i > 0) {
				m.put(f.substring(0, i), f.substring(i + 1));
			}
		}
		return m;
	}

	/** Declares a feature of a layer with its fields (name to text, integer or real). */
	static void declare(Roi r, String layer, Map<String, String> types) {
		if (r == null) {
			return;
		}
		StringBuilder s = new StringBuilder();
		for (Map.Entry<String, String> e : types.entrySet()) {
			s.append(s.length() > 0 ? ";" : "").append(e.getKey()).append('=').append(e.getValue());
		}
		r.setProperty(LAYER, layer);
		r.setProperty(TYPES, s.toString());
	}

	/** The type of a field for GDAL (text, integer, real, date, datetime, boolean). */
	static FieldType fieldType(String type) {
		return switch (type == null ? "" : type) {
		case "integer" -> FieldType.INTEGER64;
		case "real" -> FieldType.REAL;
		case "date" -> FieldType.DATE;
		case "datetime" -> FieldType.DATETIME;
		case "boolean" -> FieldType.BOOLEAN;
		default -> FieldType.STRING;
		};
	}

	/** The type name of a GDAL field type (time and unknown types: text). */
	static String typeName(FieldType type) {
		return switch (type) {
		case INTEGER, INTEGER64 -> "integer";
		case REAL -> "real";
		case DATE -> "date";
		case DATETIME -> "datetime";
		case BOOLEAN -> "boolean";
		default -> "text";
		};
	}

	/*
	 * Dates: 2026-12-28 (also 2026/12/28), 28.12.2026, and the short date of the
	 * system (e.g. 28.12.26 or 12/28/2026); times: 14:30, 14:30:00, 14:30:00.5
	 */
	private static final List<java.time.format.DateTimeFormatter> DATES = dateFormats();
	private static final java.time.format.DateTimeFormatter TIME = new java.time.format.DateTimeFormatterBuilder().appendPattern("H:mm").optionalStart()
			.appendPattern(":ss").optionalStart().appendFraction(java.time.temporal.ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd().optionalEnd()
			.toFormatter().withResolverStyle(java.time.format.ResolverStyle.STRICT);

	private static List<java.time.format.DateTimeFormatter> dateFormats() {
		Set<String> patterns = new LinkedHashSet<>(List.of("uuuu-M-d", "d.M.uuuu"));
		try {
			String local = java.time.format.DateTimeFormatterBuilder.getLocalizedDateTimePattern(java.time.format.FormatStyle.SHORT, null,
					java.time.chrono.IsoChronology.INSTANCE, Locale.getDefault(java.util.Locale.Category.FORMAT));
			/* One or two digits for day and month; the year with four or two digits */
			String flexible = local.replaceAll("d+", "d").replaceAll("M+", "M");
			patterns.add(flexible.replaceAll("y+", "uuuu"));
			patterns.add(flexible.replaceAll("y+", "uu"));
		} catch (RuntimeException e) {
			/* Only the fixed formats */
		}
		patterns.add("d.M.uu");
		List<java.time.format.DateTimeFormatter> out = new ArrayList<>();
		for (String pattern : patterns) {
			try {
				out.add(java.time.format.DateTimeFormatter.ofPattern(pattern).withResolverStyle(java.time.format.ResolverStyle.STRICT));
			} catch (IllegalArgumentException e) {
				/* A pattern of the system which can't be used */
			}
		}
		return out;
	}

	private static java.time.LocalDate parseDate(String t) {
		String d = t.matches("\\d{4}/\\d{1,2}/\\d{1,2}") ? t.replace('/', '-') : t;
		for (java.time.format.DateTimeFormatter f : DATES) {
			try {
				return java.time.LocalDate.parse(d, f);
			} catch (java.time.format.DateTimeParseException e) {
				/* The next format */
			}
		}
		throw new IllegalArgumentException(t);
	}

	/** The text of a value in the standard form of its type (2026-12-28, 2026-12-28 14:30:00, true); an error if it doesn't fit. */
	static String normalized(FieldType type, String v) {
		Object o = value(type, v);
		return o == null ? "" : type == FieldType.INTEGER || type == FieldType.INTEGER64 || type == FieldType.REAL ? v.trim() : String.valueOf(o);
	}

	/** The format of a type for a tooltip, e.g. "date (2026-12-28)". */
	static String formatHint(String type) {
		return switch (type == null ? "" : type) {
		case "integer" -> "integer (whole number)";
		case "real" -> "real (number, e.g. 2.5)";
		case "date" -> "date (2026-12-28; also 28.12.2026)";
		case "datetime" -> "date and time (2026-12-28 14:30:00)";
		case "boolean" -> "boolean (true or false; also yes/no, 1/0)";
		default -> "text";
		};
	}

	/*
	 * The value of a field for GDAL (Long, Double, Boolean or text; dates as
	 * 2026-12-28 14:30:00), null if empty; an error if it doesn't fit the type
	 */
	static Object value(FieldType type, String v) {
		if (v == null || v.isBlank()) {
			return null;
		}
		String t = v.trim();
		try {
			switch (type) {
			case INTEGER, INTEGER64:
				if (GdalExport.fieldType(List.of(t)) == FieldType.INTEGER64) {
					return Long.valueOf(t);
				}
				break;
			case REAL:
				if (GdalExport.fieldType(List.of(t)) != FieldType.STRING) {
					return Double.valueOf(t);
				}
				break;
			case BOOLEAN:
				switch (t.toLowerCase(Locale.ROOT)) {
				case "true", "yes", "y", "1", "t":
					return Boolean.TRUE;
				case "false", "no", "n", "0", "f":
					return Boolean.FALSE;
				default:
					break;
				}
				break;
			case DATE:
				return parseDate(t).toString();
			case DATETIME: {
				/* The date, then the time after a space or T (without: midnight) */
				String[] parts = t.split("[ T]+", 2);
				java.time.LocalDate d = parseDate(parts[0]);
				java.time.LocalTime time = parts.length > 1 ? java.time.LocalTime.parse(parts[1], TIME) : java.time.LocalTime.MIDNIGHT;
				return d + " " + time.format(java.time.format.DateTimeFormatter.ofPattern(time.getNano() != 0 ? "HH:mm:ss.SSS" : "HH:mm:ss"));
			}
			default:
				return v;
			}
		} catch (RuntimeException e) {
			/* Not a date */
		}
		throw new IllegalArgumentException("The value \"" + v + "\" is not " + switch (type) {
		case INTEGER, INTEGER64 -> "an integer";
		case REAL -> "a number";
		case BOOLEAN -> "true or false (also yes/no, 1/0)";
		case DATE -> "a date (e.g. 2026-12-28)";
		default -> "a date and time (e.g. 2026-12-28 14:30:00)";
		});
	}

	/** True for the fields written from the ROI itself (name, group, colours, ...). */
	static boolean isFixed(String field) {
		return GdalExport.isFixed(field);
	}

	/*
	 * A dialog for a new field (name and type): the fields text with the new
	 * field appended, null if cancelled
	 */
	static String addField(Shell shell, String current) {
		String base = current == null ? "" : current.trim().replaceAll("[,;\\s]+$", "");
		String[] result = new String[1];
		org.eclipse.jface.dialogs.Dialog dialog = new org.eclipse.jface.dialogs.Dialog(shell) {
			private org.eclipse.swt.widgets.Text name;
			private org.eclipse.swt.widgets.Combo type;
			private org.eclipse.swt.widgets.Label error;

			@Override
			protected void configureShell(Shell s) {
				super.configureShell(s);
				s.setText("Add Field");
			}

			@Override
			protected org.eclipse.swt.widgets.Control createDialogArea(org.eclipse.swt.widgets.Composite parent) {
				org.eclipse.swt.widgets.Composite c = (org.eclipse.swt.widgets.Composite) super.createDialogArea(parent);
				c.setLayout(new org.eclipse.swt.layout.GridLayout(2, false));
				new org.eclipse.swt.widgets.Label(c, SWT.NONE).setText("Name:");
				name = new org.eclipse.swt.widgets.Text(c, SWT.BORDER);
				org.eclipse.swt.layout.GridData nd = new org.eclipse.swt.layout.GridData(SWT.FILL, SWT.CENTER, true, false);
				nd.widthHint = 220;
				name.setLayoutData(nd);
				name.setMessage("e.g. landuse");
				name.setToolTipText("Letters, digits and _ (not first a digit)");
				new org.eclipse.swt.widgets.Label(c, SWT.NONE).setText("Type:");
				type = new org.eclipse.swt.widgets.Combo(c, SWT.READ_ONLY);
				type.setItems(FIELD_TYPES);
				type.select(0);
				type.setToolTipText("text: any text, integer: whole numbers, real: numbers with decimals, date: 2026-12-28, "
						+ "datetime: 2026-12-28 14:30:00, boolean: true or false");
				error = new org.eclipse.swt.widgets.Label(c, SWT.WRAP);
				org.eclipse.swt.layout.GridData ed = new org.eclipse.swt.layout.GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
				ed.widthHint = 280;
				/* Room for a message of two lines (the dialog doesn't grow) */
				ed.heightHint = convertHeightInCharsToPixels(2);
				error.setLayoutData(ed);
				name.addListener(SWT.Modify, e -> validate());
				type.addListener(SWT.Selection, e -> validate());
				return c;
			}

			@Override
			protected void createButtonsForButtonBar(org.eclipse.swt.widgets.Composite parent) {
				super.createButtonsForButtonBar(parent);
				validate();
			}

			/* The fields with the new one: checked like the typed fields */
			private void validate() {
				org.eclipse.swt.widgets.Button ok = getButton(OK);
				if (ok == null) {
					return;
				}
				String n = name.getText().trim();
				String text = n.isEmpty() ? null : (base.isEmpty() ? "" : base + ", ") + n + ":" + type.getText();
				String message = "";
				if (text != null) {
					try {
						parseFields(text);
					} catch (IllegalArgumentException ex) {
						message = ex.getMessage();
						text = null;
					}
				}
				error.setText(message);
				error.getParent().layout(true);
				ok.setEnabled(text != null);
				result[0] = text;
			}
		};
		return dialog.open() == Window.OK ? result[0] : null;
	}

	/*
	 * The fields of the text "name:type, name:type" (type: text, integer or real;
	 * without type: text)
	 */
	static Map<String, String> parseFields(String text) {
		Map<String, String> m = new LinkedHashMap<>();
		if (text == null || text.isBlank()) {
			return m;
		}
		for (String part : text.split("[,;\\n]")) {
			String p = part.trim();
			if (p.isEmpty()) {
				continue;
			}
			int i = p.indexOf(':');
			String name = (i > 0 ? p.substring(0, i) : p).trim(), type = i > 0 ? p.substring(i + 1).trim().toLowerCase(Locale.ROOT) : "text";
			if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
				throw new IllegalArgumentException("The field name \"" + name + "\" is not valid: letters, digits and _ (not first a digit)");
			}
			if (isFixed(name) || name.equalsIgnoreCase("fid") || name.equalsIgnoreCase("geom") || name.startsWith("geo_")) {
				throw new IllegalArgumentException("The field name \"" + name + "\" is reserved (name, group, type, colours, fid, geom, geo_...)");
			}
			type = switch (type) {
			case "text", "string", "str", "" -> "text";
			case "integer", "int", "long" -> "integer";
			case "real", "double", "float", "number", "numeric" -> "real";
			case "date" -> "date";
			case "datetime", "date_time", "timestamp" -> "datetime";
			case "boolean", "bool", "logical" -> "boolean";
			default -> throw new IllegalArgumentException("The type \"" + type + "\" of the field " + name + " is not known: text, integer, real, date, datetime or boolean");
			};
			for (String k : m.keySet()) {
				if (k.equalsIgnoreCase(name)) {
					throw new IllegalArgumentException("The field " + name + " is defined twice");
				}
			}
			m.put(name, type);
		}
		return m;
	}

	/* ---------------------------------------------------------------- new or continued layer */

	/** Asks for a new layer (or one of the ROI Manager to continue) and starts digitizing. */
	static void edit(Shell shell) {
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null || GdalExport.geoTransform(imp) == null) {
			GeoAnalysis.info(shell, TITLE, "Open or create a georeferenced image first (e.g., New Georeferenced Image with a background map).");
			return;
		}
		RoiManager rm = RoiManager.getInstance2();
		/* The layers of the ROI Manager: the ROI groups with a name */
		Map<String, Integer> layers = new LinkedHashMap<>();
		if (rm != null) {
			for (Roi r : rm.getRoisAsArray()) {
				String n = r.getGroup() > 0 ? Roi.getGroupName(r.getGroup()) : null;
				if (n != null && !n.isBlank()) {
					layers.putIfAbsent(n, r.getGroup());
				}
			}
		}
		String[] choices = new String[layers.size() + 1];
		choices[0] = "New layer";
		int k = 1;
		for (String n : layers.keySet()) {
			choices[k++] = "Continue: " + n;
		}
		/* A free name for a new layer */
		int free = layers.size() + 1;
		while (layers.containsKey("layer_" + free)) {
			free++;
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, "Digitize features on " + imp.getTitle()
				+ ": draw them with the tool; each drawn feature is added to the layer (else with \"Add Selection to the Layer\"). "
				+ "The fields are edited in the Table view.", "Start");
		int layer = d.choice("Layer:", choices, 0, "A new layer (a ROI group), or a layer of the ROI Manager (e.g., a saved layer opened with \"Vector as ROIs\") to continue");
		/* Opens with a new layer and a free name (not the remembered ones: a layer of them may exist) */
		d.fix(layer);
		int name = d.text("Name of the new layer:", "layer_" + free, "The name of the ROI group and of the layer in the GeoPackage");
		d.fix(name);
		int geometry = d.choice("Drawing tool (geometry):", DRAW, 0,
				"The tool and the kind of the features of a new layer (areas, lines or points). Areas, lines and points are saved as polygons, lines and points "
						+ "(rectangles and ovals as polygons). For a layer to continue: a tool of its geometry");
		int fields = d.text("Fields (name:type, ...):", "", "E.g. \"landuse:text, height:real, count:integer, visited:date\" (types: text, integer, real, "
				+ "date, datetime, boolean; or add them with +). "
				+ "For a layer to continue: additional fields (its fields are kept)");
		d.button(fields, "+", "Adds a field: its name and type", current -> addField(d.getShell(), current));
		int auto = d.check("Add each drawn feature automatically", true,
				"A completed polygon or segmented line (double click), a rectangle, an oval, a freehand shape, a line or a point is added on the mouse release; "
						+ "else (and for multi-point) each selection is added with \"Add Selection to the Layer\"");
		int measure = d.check("Measure the features (area and perimeter, or length)", false,
				"Fields of each feature (real numbers), measured again when the feature is edited: area_m2 and perimeter_m, or length_m "
						+ "(geodesic for longitude/latitude, else area, perimeter, length in the units of the coordinate system)");
		int snap = d.text("Snap distance (screen pixels, 0: off):", "10",
				"The vertices of a new or edited polygon or line snap to the vertices (else the edges) of the other ROIs within this distance on the screen; "
						+ "along a shared border the vertices of the neighbour are added (no gaps, no overlaps). A feature of the layer edited on the image "
						+ "(selected in the ROI Manager or the table; a moved vertex or the whole feature) is snapped and stored in the ROI Manager on the mouse release");
		d.onChange(x -> {
			boolean isNew = choices[0].equals(x.live(layer));
			x.enable(name, isNew);
		});
		if (d.open() != Window.OK) {
			return;
		}
		try {
			Map<String, String> added = parseFields(d.get(fields));
			Active a = new Active();
			a.imp = imp;
			a.auto = d.bool(auto);
			a.measure = d.bool(measure);
			a.snap = (int) Math.max(0, Math.min(100, d.number(snap, 10)));
			a.types = new LinkedHashMap<>();
			if (rm == null) {
				rm = new RoiManager();
			}
			if (d.index(layer) == 0) {
				a.name = d.get(name).trim();
				if (!a.name.matches("[A-Za-z0-9_][A-Za-z0-9_ .-]*")) {
					throw new IllegalArgumentException("The name of the layer \"" + a.name + "\" is not valid: letters, digits, _ . - and spaces");
				}
				if (layers.containsKey(a.name)) {
					throw new IllegalArgumentException("A layer " + a.name + " exists: choose \"Continue: " + a.name + "\"");
				}
				Set<Integer> used = new HashSet<>();
				for (Roi r : rm.getRoisAsArray()) {
					used.add(r.getGroup());
				}
				a.group = GdalImageJ.layerGroup(a.name, used);
				if (a.group <= 0) {
					throw new IllegalArgumentException("There is no free ROI group for the layer");
				}
				a.geometry = DRAW_GEOMETRY[d.index(geometry)];
				a.tool = DRAW_TOOLS[d.index(geometry)];
				a.types.putAll(added);
			} else {
				a.name = choices[d.index(layer)].substring("Continue: ".length());
				a.group = layers.get(a.name);
				List<Roi> rois = rois(rm, a.group);
				/* The fields: declared, else the attributes of the features (as text) */
				for (Roi r : rois) {
					a.types.putAll(types(r));
				}
				for (Roi r : rois) {
					for (String f : GdalExport.attributes(r).keySet()) {
						a.types.putIfAbsent(f, "text");
					}
				}
				for (Map.Entry<String, String> e : added.entrySet()) {
					String existing = a.types.keySet().stream().filter(f -> f.equalsIgnoreCase(e.getKey())).findFirst().orElse(null);
					if (existing == null) {
						a.types.put(e.getKey(), e.getValue());
					} else if (!a.types.get(existing).equals(e.getValue())) {
						/* A field of the layer again: only with its type */
						throw new IllegalArgumentException("The layer has the field " + existing + " as " + a.types.get(existing) + ", not as " + e.getValue());
					}
				}
				a.geometry = rois.isEmpty() ? DRAW_GEOMETRY[d.index(geometry)] : rois.get(0).isArea() ? 0 : rois.get(0).isLine() ? 1 : 2;
				/* The chosen tool if it draws the geometry of the layer */
				a.tool = DRAW_GEOMETRY[d.index(geometry)] == a.geometry ? DRAW_TOOLS[d.index(geometry)] : TOOLS[a.geometry];
				for (Roi r : rois) {
					declare(r, a.name, a.types);
				}
				a.file = file(rois);
			}
			active = a;
			install();
			hook(imp);
			IJ.setTool(a.tool);
			rm.runCommand(imp, "Show All");
			GeoAttributes.showAll(imp);
			IJ.showStatus("Vector layer " + a.name + " on " + imp.getTitle() + (a.auto ? ": draw to add" : ": Add Selection adds") + (a.snap > 0 ? ", snapping " + a.snap + " px" : ""));
		} catch (RuntimeException e) {
			GeoAnalysis.info(shell, TITLE, e.getMessage());
		}
	}

	/* The ROIs of a group in the order of the ROI Manager */
	private static List<Roi> rois(RoiManager rm, int group) {
		List<Roi> out = new ArrayList<>();
		for (Roi r : rm.getRoisAsArray()) {
			if (r.getGroup() == group) {
				out.add(r);
			}
		}
		return out;
	}

	/* The GeoPackage the features were read from or saved to (property geo_file), null if none */
	private static Path file(List<Roi> rois) {
		for (Roi r : rois) {
			String f = r.getProperty("geo_file");
			if (f != null && !f.isBlank()) {
				return Path.of(f);
			}
		}
		return null;
	}

	/* Adds completed polygons and lines of the image of the layer */
	private static void install() {
		if (listener != null) {
			return;
		}
		listener = (imp, id) -> {
			Active a = active;
			if (id != RoiListener.COMPLETED || a == null || !a.auto || imp == null || imp != a.imp) {
				return;
			}
			Roi roi = imp.getRoi();
			/* Polygons and segmented lines of the tool of the layer (the other tools are added on the mouse release) */
			if (roi == null || !fits(roi, a.geometry) || !(a.tool.equals("polygon") && roi.getType() == Roi.POLYGON || a.tool.equals("polyline") && roi.getType() == Roi.POLYLINE)) {
				return;
			}
			completed = roi;
			Display.getDefault().asyncExec(() -> {
				/* Still the selection (not cancelled) */
				if (imp.getRoi() == roi) {
					add(a, roi);
				}
			});
		};
		Roi.addRoiListener(listener);
	}

	/*
	 * The ROI type of a tool whose selections are added on the mouse release (-1:
	 * polygons and segmented lines are added when completed, multi-point with Add
	 * Selection; selections of other tools, e.g. the wand, also with Add Selection)
	 */
	private static int toolType(String tool) {
		return switch (tool) {
		case "rectangle" -> Roi.RECTANGLE;
		case "oval" -> Roi.OVAL;
		case "freehand" -> Roi.FREEROI;
		case "line" -> Roi.LINE;
		case "freeline" -> Roi.FREELINE;
		case "point" -> Roi.POINT;
		default -> -1;
		};
	}

	/* A click without a drag (no area or no length) */
	private static boolean empty(Roi roi) {
		if (roi.getType() == Roi.POINT) {
			return false;
		}
		java.awt.geom.Rectangle2D b = roi.getFloatBounds();
		return roi.isArea() ? b.getWidth() < 1 || b.getHeight() < 1 : b.getWidth() < 1 && b.getHeight() < 1;
	}

	private static boolean fits(Roi roi, int geometry) {
		return switch (geometry) {
		case 0 -> roi.isArea();
		case 1 -> roi.isLine();
		default -> roi.getType() == Roi.POINT;
		};
	}

	/* ---------------------------------------------------------------- features */

	/* Names a field of the Results table can not have (kept by the ROIs or the export) */
	private static final Set<String> RESERVED = Set.of("name", "group", "group_name", "type", "c", "z", "t", "stroke", "fill", "text", "fid");

	/**
	 * The ROIs of the ROI Manager (without a layer, e.g. of Analyze Particles, the
	 * Wand tool or ROI Manager operations, or the selected ones) as a new vector
	 * layer: a ROI group with declared fields, optionally measured and with the
	 * columns of the Results table as fields (a row for each ROI in the order of
	 * the ROI Manager, e.g. Analyze Particles with "Display results" and "Add to
	 * Manager").
	 */
	static void fromRois(Shell shell) {
		String title = "ROIs to Vector Layer";
		ImagePlus imp = WindowManager.getCurrentImage();
		if (imp == null || GdalExport.geoTransform(imp) == null) {
			GeoAnalysis.info(shell, title, "Open or create a georeferenced image first.");
			return;
		}
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null || rm.getCount() == 0) {
			GeoAnalysis.info(shell, title, "The ROI Manager is empty: add ROIs first (e.g., Analyze > Analyze Particles with \"Add to Manager\", the Wand tool or Add [t]).");
			return;
		}
		Roi[] all = rm.getRoisAsArray();
		/* The ROIs without a layer and the selected ones (indexes of the ROI Manager) */
		List<Integer> free = new ArrayList<>(), selected = new ArrayList<>();
		Set<String> layerNames = new HashSet<>();
		for (int i = 0; i < all.length; i++) {
			String g = all[i].getGroup() > 0 ? Roi.getGroupName(all[i].getGroup()) : null;
			if (g != null && !g.isBlank()) {
				layerNames.add(g);
			}
			if (all[i].getProperty(LAYER) == null && (g == null || g.isBlank())) {
				free.add(i);
			}
		}
		for (int i : rm.getSelectedIndexes()) {
			selected.add(i);
		}
		String[] sources = { "ROIs without a layer (" + free.size() + ")", "Selected ROIs of the ROI Manager (" + selected.size() + ")" };
		ij.measure.ResultsTable rt = ij.measure.ResultsTable.getResultsTable();
		int rows = rt == null ? 0 : rt.size();
		String base = "particles";
		String freeName = base;
		for (int k = 2; layerNames.contains(freeName); k++) {
			freeName = base + "_" + k;
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, title, "ROIs of the ROI Manager on " + imp.getTitle()
				+ " as a vector layer (a ROI group with fields): e.g. of Analyze Particles, the Wand tool, a segmentation or ROI Manager operations. "
				+ "Save it with \"Save the Vector Layer\" or export it with \"Export ROIs as Vector Layers\".", "Create");
		int source = d.choice("ROIs:", sources, selected.isEmpty() ? 0 : 1, null);
		d.fix(source);
		int name = d.text("Name of the layer:", freeName, "The name of the ROI group and of the layer in the GeoPackage");
		d.fix(name);
		int measure = d.check("Measure the features (area and perimeter, or length)", true,
				"Fields area_m2 and perimeter_m, or length_m (geodesic for longitude/latitude, else in the units of the coordinate system)");
		int results = d.check("Columns of the Results table as fields (" + rows + " rows)", rows > 0,
				"A row for each ROI in the order of the ROI Manager, e.g. Analyze Particles with \"Display results\" and \"Add to Manager\" "
						+ "(an empty ROI Manager and Results table before), or Measure of the ROI Manager");
		int table = d.check("Show the attributes in the table", true, null);
		d.onChange(x -> {
			int n = (sources[0].equals(x.live(source)) ? free : selected).size();
			boolean fits = rows > 0 && rows == n;
			x.enable(results, fits);
			x.setStatus(n == 0 ? "No ROIs." : rows > 0 && !fits ? "The Results table has " + rows + " rows, not " + n + ": no fields from it." : null);
		});
		if (d.open() != Window.OK) {
			return;
		}
		List<Integer> indexes = d.index(source) == 0 ? free : selected;
		try {
			if (indexes.isEmpty()) {
				throw new IllegalArgumentException("No ROIs.");
			}
			String layer = d.get(name).trim();
			if (!layer.matches("[A-Za-z0-9_][A-Za-z0-9_ .-]*")) {
				throw new IllegalArgumentException("The name of the layer \"" + layer + "\" is not valid: letters, digits, _ . - and spaces");
			}
			if (layerNames.contains(layer)) {
				throw new IllegalArgumentException("A layer " + layer + " exists in the ROI Manager: choose another name");
			}
			List<Roi> rois = new ArrayList<>();
			for (int i : indexes) {
				rois.add(all[i]);
			}
			/* One geometry for a layer */
			Set<Integer> kinds = new HashSet<>();
			for (Roi r : rois) {
				kinds.add(r.isArea() ? 0 : r.isLine() ? 1 : 2);
			}
			if (kinds.size() > 1) {
				throw new IllegalArgumentException("The ROIs are areas, lines and points mixed: a layer has one geometry (select the ROIs of one kind)");
			}
			Map<String, String> types = new LinkedHashMap<>();
			/* The columns of the Results table: numbers as real, else text */
			if (d.bool(results) && rows == rois.size()) {
				for (String h : rt.getHeadings()) {
					if (h == null || h.isBlank()) {
						continue;
					}
					boolean label = h.equals("Label") && rt.getLabel(0) != null;
					int col = label ? -1 : rt.getColumnIndex(h);
					if (!label && col < 0) {
						continue;
					}
					String field = fieldName(h);
					while (RESERVED.contains(field.toLowerCase(Locale.ROOT)) || types.containsKey(field)) {
						field = field + "_1";
					}
					String[] values = new String[rows];
					boolean numbers = !label;
					for (int r = 0; r < rows; r++) {
						values[r] = label ? rt.getLabel(r) : rt.getStringValue(col, r);
						if (numbers && values[r] != null && !values[r].isBlank()) {
							try {
								Double.parseDouble(values[r].trim());
							} catch (NumberFormatException e) {
								numbers = false;
							}
						}
					}
					for (int r = 0; r < rows; r++) {
						if (values[r] != null) {
							rois.get(r).setProperty(field, numbers ? GeoAnalysis.number(rt.getValueAsDouble(col, r)) : values[r]);
						}
					}
					types.put(field, numbers ? "real" : "text");
				}
			}
			if (d.bool(measure)) {
				GeoAttributes.measureGeometry(rois, imp);
				for (Roi r : rois) {
					for (String k : GeoAttributes.measurements(r)) {
						types.putIfAbsent(k, "real");
					}
				}
			}
			Set<Integer> used = new HashSet<>();
			for (Roi r : all) {
				used.add(r.getGroup());
			}
			int group = GdalImageJ.layerGroup(layer, used);
			if (group <= 0) {
				throw new IllegalArgumentException("There is no free ROI group for the layer");
			}
			int k = 0;
			for (int j = 0; j < rois.size(); j++) {
				Roi r = rois.get(j);
				r.setGroup(group);
				declare(r, layer, types);
				GeoAttributes.id(r);
				RoiGrid.tag(r, imp);
				rm.rename(indexes.get(j), layer + " " + (++k));
			}
			rm.runCommand(imp, "Show All");
			if (d.bool(table)) {
				GeoAttributes.showAll(imp);
			}
			System.out.println("Geo: vector layer \"" + layer + "\" of " + rois.size() + " ROIs" + (types.isEmpty() ? "" : ", fields " + String.join(", ", types.keySet())));
		} catch (RuntimeException e) {
			GeoAnalysis.info(shell, title, e.getMessage());
		}
	}

	/* A field name of a column of the Results table (letters, digits and _; %Area: pct_Area) */
	private static String fieldName(String heading) {
		String f = heading.replace("%", "pct_").replaceAll("[^A-Za-z0-9_]+", "_").replaceAll("^_+|_+$", "");
		if (f.isEmpty()) {
			f = "field";
		}
		return Character.isDigit(f.charAt(0)) ? "f_" + f : f;
	}

	/** Adds the selection of the image to the layer being edited. */
	static void addSelection(Shell shell) {
		Active a = active;
		if (a == null || a.imp == null || WindowManager.getImage(a.imp.getID()) == null) {
			GeoAnalysis.info(shell, TITLE_ADD, "Start a layer with \"Vector Layer\" first.");
			return;
		}
		Roi roi = a.imp.getRoi();
		if (roi == null) {
			GeoAnalysis.info(shell, TITLE_ADD, "Draw a selection on " + a.imp.getTitle() + " first.");
			return;
		}
		if (!fits(roi, a.geometry)) {
			GeoAnalysis.info(shell, TITLE_ADD, "The layer " + a.name + " has " + GEOMETRIES[a.geometry].toLowerCase(Locale.ROOT) + ": the selection is a " + roi.getTypeAsString() + ".");
			return;
		}
		add(a, roi);
	}

	/* The feature: a copy of the selection in the group of the layer with the fields */
	private static void add(Active a, Roi roi) {
		RoiManager rm = RoiManager.getInstance2() != null ? RoiManager.getInstance2() : new RoiManager();
		Set<String> names = new LinkedHashSet<>();
		for (Roi r : rm.getRoisAsArray()) {
			if (r.getName() != null) {
				names.add(r.getName());
			}
		}
		int n = rois(rm, a.group).size() + 1;
		while (names.contains(a.name + " " + n)) {
			n++;
		}
		Roi snapped = a.snap > 0 ? snap(roi, a.imp, a.snap) : null;
		Roi f = (Roi) (snapped != null ? snapped : roi).clone();
		f.setName(a.name + " " + n);
		f.setGroup(a.group);
		measure(a, f);
		declare(f, a.name, a.types);
		if (a.file != null) {
			f.setProperty("geo_file", a.file.toString());
		}
		RoiGrid.tag(f, a.imp);
		GeoAttributes.id(f);
		rm.addRoi(f);
		a.imp.deleteRoi();
		rm.runCommand(a.imp, "Show All");
		GeoAttributes.showAll(a.imp);
		GeoAttributes.follow(f);
	}

	/* The area, the perimeter or the length of a feature as fields (real) of the layer */
	private static void measure(Active a, Roi f) {
		if (!a.measure || a.geometry == 2) {
			return;
		}
		GeoAttributes.measureGeometry(List.of(f), a.imp);
		for (String k : GeoAttributes.measurements(f)) {
			a.types.putIfAbsent(k, "real");
		}
	}

	/* ---------------------------------------------------------------- snapping */

	/* Snaps an edited selection (a moved vertex or ROI) on the mouse release */
	private static void hook(ImagePlus imp) {
		ij.gui.ImageCanvas canvas = imp.getCanvas();
		if (canvas == null || canvas.isDisposed() || canvas.getData(HOOKED) != null) {
			return;
		}
		canvas.setData(HOOKED, Boolean.TRUE);
		canvas.addMouseListener(new org.eclipse.swt.events.MouseAdapter() {
			@Override
			public void mouseUp(org.eclipse.swt.events.MouseEvent e) {
				Active a = active;
				Roi roi = imp.getRoi();
				if (a == null || a.imp != imp || roi == null || roi == completed || roi.getState() == Roi.CONSTRUCTING) {
					return;
				}
				/*
				 * A new feature of a tool without completion (rectangle, oval, freehand, line, point):
				 * added on the mouse release (polygons and segmented lines when completed, multi-point with Add Selection)
				 */
				if (a.auto && roi.getProperty(GeoAttributes.ID) == null && fits(roi, a.geometry) && roi.getType() == toolType(a.tool)) {
					Roi drawn = roi;
					Display.getDefault().asyncExec(() -> {
						if (imp.getRoi() == drawn && active == a && !empty(drawn)) {
							add(a, drawn);
						}
					});
					return;
				}
				Roi snapped = a.snap > 0 ? snap(roi, imp, a.snap) : null;
				if (snapped != null) {
					imp.setRoi(snapped);
					roi = snapped;
				}
				/* An edited feature of the layer (selected from the ROI Manager or the table): stored in the ROI Manager */
				String id = roi.getProperty(GeoAttributes.ID);
				RoiManager rm = RoiManager.getInstance2();
				if (id == null || rm == null || roi.getGroup() != a.group) {
					return;
				}
				for (int i = 0; i < rm.getCount(); i++) {
					Roi stored = rm.getRoi(i);
					if (id.equals(stored.getProperty(GeoAttributes.ID))) {
						if (!samePolygon(stored, roi)) {
							if (a.measure) {
								measure(a, roi);
								declare(roi, a.name, a.types);
							}
							rm.setRoi(roi, i);
							GeoAttributes.showAll(imp);
							IJ.showStatus(roi.getName() + (snapped != null ? " snapped and" : "") + " updated in the ROI Manager");
						}
						return;
					}
				}
			}
		});
	}

	/*
	 * A copy of a polygon or line whose vertices snap to the vertices, else the
	 * edges, of the other ROIs of the ROI Manager within the distance (screen
	 * pixels); along a shared border the vertices of the neighbour are inserted.
	 * Null if nothing changed (or the ROI is no polygon or line).
	 */
	static Roi snap(Roi roi, ImagePlus imp, int screenPixels) {
		if (!(roi instanceof ij.gui.PolygonRoi) || roi.getType() == Roi.POINT || roi instanceof ij.gui.PolygonRoi pr && pr.isSplineFit()) {
			return null;
		}
		ij.gui.ImageCanvas canvas = imp.getCanvas();
		double tol = screenPixels / (canvas != null && canvas.getMagnification() > 0 ? canvas.getMagnification() : 1);
		RoiManager rm = RoiManager.getInstance2();
		if (rm == null) {
			return null;
		}
		Roi s = snap(roi, rm.getRoisAsArray(), tol);
		if (s != null) {
			s.setImage(imp);
		}
		return s;
	}

	/* The snapping to other ROIs (candidates) within a distance in image pixels, see snap(roi, imp, screenPixels) */
	static Roi snap(Roi roi, Roi[] candidates, double tol) {
		if (!(roi instanceof ij.gui.PolygonRoi) || roi.getType() == Roi.POINT || roi instanceof ij.gui.PolygonRoi pr && pr.isSplineFit()) {
			return null;
		}
		boolean closed = roi.isArea();
		ij.process.FloatPolygon p = roi.getFloatPolygon();
		java.awt.geom.Rectangle2D.Double box = new java.awt.geom.Rectangle2D.Double(roi.getXBase() - tol, roi.getYBase() - tol, roi.getFloatWidth() + 2 * tol, roi.getFloatHeight() + 2 * tol);
		String id = roi.getProperty(GeoAttributes.ID);
		/* The outlines of the other ROIs near the ROI */
		List<ij.process.FloatPolygon> targets = new ArrayList<>();
		List<Boolean> targetClosed = new ArrayList<>();
		for (Roi t : candidates) {
			if (t == roi || t.getType() == Roi.POINT || id != null && id.equals(t.getProperty(GeoAttributes.ID))) {
				continue;
			}
			if (!box.intersects(t.getXBase(), t.getYBase(), Math.max(1e-9, t.getFloatWidth()), Math.max(1e-9, t.getFloatHeight()))) {
				continue;
			}
			Roi[] parts = t instanceof ij.gui.ShapeRoi sr ? sr.getRois() : new Roi[] { t };
			for (Roi part : parts) {
				targets.add(part.getFloatPolygon());
				targetClosed.add(part.isArea());
			}
		}
		if (targets.isEmpty()) {
			return null;
		}
		int n = p.npoints;
		float[] x = java.util.Arrays.copyOf(p.xpoints, n), y = java.util.Arrays.copyOf(p.ypoints, n);
		/* The target of each snapped vertex (-1: not snapped) */
		int[] on = new int[n];
		java.util.Arrays.fill(on, -1);
		boolean changed = false;
		for (int i = 0; i < n; i++) {
			double best = tol;
			float bx = 0, by = 0;
			int bt = -1;
			/* The vertices first */
			for (int k = 0; k < targets.size(); k++) {
				ij.process.FloatPolygon t = targets.get(k);
				for (int j = 0; j < t.npoints; j++) {
					double d = Math.hypot(t.xpoints[j] - x[i], t.ypoints[j] - y[i]);
					if (d <= best) {
						best = d;
						bx = t.xpoints[j];
						by = t.ypoints[j];
						bt = k;
					}
				}
			}
			/* Else the edges */
			if (bt < 0) {
				for (int k = 0; k < targets.size(); k++) {
					ij.process.FloatPolygon t = targets.get(k);
					int segments = targetClosed.get(k) ? t.npoints : t.npoints - 1;
					for (int j = 0; j < segments; j++) {
						int j2 = (j + 1) % t.npoints;
						double[] q = nearest(x[i], y[i], t.xpoints[j], t.ypoints[j], t.xpoints[j2], t.ypoints[j2]);
						double d = Math.hypot(q[0] - x[i], q[1] - y[i]);
						if (d <= best) {
							best = d;
							bx = (float) q[0];
							by = (float) q[1];
							bt = k;
						}
					}
				}
			}
			if (bt >= 0) {
				on[i] = bt;
				if (bx != x[i] || by != y[i]) {
					x[i] = bx;
					y[i] = by;
					changed = true;
				}
			}
		}
		/* A shared border: the vertices of the neighbour between two vertices snapped to it */
		List<float[]> out = new ArrayList<>();
		int segments = closed ? n : n - 1;
		for (int i = 0; i < n; i++) {
			out.add(new float[] { x[i], y[i] });
			if (i >= segments) {
				continue;
			}
			int i2 = (i + 1) % n;
			if (on[i] < 0 || on[i] != on[i2]) {
				continue;
			}
			ij.process.FloatPolygon t = targets.get(on[i]);
			double dx = x[i2] - x[i], dy = y[i2] - y[i], len2 = dx * dx + dy * dy;
			if (len2 <= 0) {
				continue;
			}
			List<double[]> between = new ArrayList<>();
			for (int j = 0; j < t.npoints; j++) {
				double u = ((t.xpoints[j] - x[i]) * dx + (t.ypoints[j] - y[i]) * dy) / len2;
				if (u <= 1e-6 || u >= 1 - 1e-6) {
					continue;
				}
				double d = Math.hypot(x[i] + u * dx - t.xpoints[j], y[i] + u * dy - t.ypoints[j]);
				if (d <= tol) {
					between.add(new double[] { u, t.xpoints[j], t.ypoints[j] });
				}
			}
			between.sort((a1, a2) -> Double.compare(a1[0], a2[0]));
			for (double[] b : between) {
				out.add(new float[] { (float) b[1], (float) b[2] });
				changed = true;
			}
		}
		if (!changed) {
			return null;
		}
		float[] ox = new float[out.size()], oy = new float[out.size()];
		for (int i = 0; i < out.size(); i++) {
			ox[i] = out.get(i)[0];
			oy[i] = out.get(i)[1];
		}
		int type = roi.getType() == Roi.FREEROI || roi.getType() == Roi.TRACED_ROI ? Roi.POLYGON : roi.getType() == Roi.FREELINE ? Roi.POLYLINE : roi.getType();
		ij.gui.PolygonRoi s = new ij.gui.PolygonRoi(new ij.process.FloatPolygon(ox, oy), type);
		s.copyAttributes(roi);
		s.setPosition(roi.getCPosition(), roi.getZPosition(), roi.getTPosition());
		/* The properties (attributes, ids, grid tags) */
		String props = roi.getPropertyCount() > 0 ? roi.getProperties() : null;
		if (props != null) {
			for (String line : props.split("\n")) {
				int i = line.indexOf(": ");
				String v = i > 0 ? roi.getProperty(line.substring(0, i)) : null;
				if (v != null) {
					s.setProperty(line.substring(0, i), v);
				}
			}
		}
		return s;
	}

	private static boolean samePolygon(Roi r1, Roi r2) {
		ij.process.FloatPolygon p1 = r1.getFloatPolygon(), p2 = r2.getFloatPolygon();
		if (p1.npoints != p2.npoints) {
			return false;
		}
		for (int i = 0; i < p1.npoints; i++) {
			if (p1.xpoints[i] != p2.xpoints[i] || p1.ypoints[i] != p2.ypoints[i]) {
				return false;
			}
		}
		return true;
	}

	/* The nearest point of the segment (x1, y1)-(x2, y2) to (px, py) */
	private static double[] nearest(double px, double py, double x1, double y1, double x2, double y2) {
		double dx = x2 - x1, dy = y2 - y1, len2 = dx * dx + dy * dy;
		double u = len2 <= 0 ? 0 : Math.max(0, Math.min(1, ((px - x1) * dx + (py - y1) * dy) / len2));
		return new double[] { x1 + u * dx, y1 + u * dy };
	}

	/* ---------------------------------------------------------------- saving */

	/** The layer being digitized: its name, image and ROIs (with the declared fields). */
	record Layer(String name, ImagePlus imp, Roi[] rois) {
	}

	/** True if a layer is being digitized. */
	static boolean isActive() {
		return active != null;
	}

	/**
	 * The ROIs of the layer being digitized with the declared fields for all
	 * features (also those drawn before a field was added). Null with a message:
	 * no layer, no features or a value which doesn't fit the type of its field.
	 */
	static Layer declaredLayer(Shell shell, String title) {
		RoiManager rm = RoiManager.getInstance2();
		Active a = active;
		ImagePlus imp = a != null && a.imp != null ? a.imp : WindowManager.getCurrentImage();
		if (a == null || rm == null || imp == null) {
			GeoAnalysis.info(shell, title, "Start a layer with \"Vector Layer\" first (also to continue a layer of the ROI Manager).");
			return null;
		}
		List<Roi> rois = rois(rm, a.group);
		if (rois.isEmpty()) {
			GeoAnalysis.info(shell, title, "The layer " + a.name + " has no features.");
			return null;
		}
		/* The values must fit the declared types (checked before anything is written) */
		for (Roi r : rois) {
			Map<String, String> values = GdalExport.attributes(r);
			for (Map.Entry<String, String> t : a.types.entrySet()) {
				String v = values.get(t.getKey());
				try {
					value(fieldType(t.getValue()), v);
				} catch (IllegalArgumentException e) {
					GeoAnalysis.info(shell, title, e.getMessage() + " (field " + t.getKey() + ", " + r.getName() + "): correct it in the Table view.");
					return null;
				}
			}
		}
		for (Roi r : rois) {
			declare(r, a.name, a.types);
		}
		return new Layer(a.name, imp, rois.toArray(new Roi[0]));
	}

	/**
	 * Saves the layer being edited (else asks for a layer of the ROI Manager) as
	 * GeoPackage with the declared field types.
	 *
	 * @param as asks for the file (else the file of the layer, if any)
	 */
	static void save(Shell shell, boolean as) {
		Layer layer = declaredLayer(shell, TITLE_SAVE);
		if (layer == null) {
			return;
		}
		Active a = active;
		ImagePlus imp = layer.imp();
		List<Roi> rois = List.of(layer.rois());
		Path file = a.file;
		if (file == null || as) {
			FileDialog fd = new FileDialog(shell, SWT.SAVE);
			fd.setText(TITLE_SAVE + " " + a.name);
			fd.setFilterExtensions(new String[] { "*.gpkg" });
			fd.setFilterNames(new String[] { "GeoPackage (*.gpkg)" });
			/* Without extension (the file dialog of macOS adds the one of the filter) */
			fd.setFileName(a.name.replaceAll("[^\\w.-]+", "_"));
			fd.setOverwrite(true);
			String f = fd.open();
			if (f == null) {
				return;
			}
			file = Path.of(f.toLowerCase(Locale.ROOT).endsWith(".gpkg") ? f : f + ".gpkg");
		}
		Path target = file;
		Exception[] failed = new Exception[1];
		GdalExport.Result[] result = new GdalExport.Result[1];
		BusyIndicator.showWhile(shell.getDisplay(), () -> {
			try {
				result[0] = GdalExport.export(imp, rois.toArray(new Roi[0]), target, GdalExport.Format.GEOPACKAGE, true, false, false);
			} catch (Exception e) {
				failed[0] = e;
			}
		});
		if (failed[0] != null) {
			GeoAnalysis.info(shell, TITLE_SAVE, "The layer was not saved: " + failed[0].getMessage());
			return;
		}
		a.file = target;
		for (Roi r : rois) {
			r.setProperty("geo_file", target.toString());
		}
		System.out.println("Geo: vector layer " + a.name + ": " + result[0].describe() + " saved to " + target + (Files.exists(target) ? "" : " (not written)"));
	}
}
