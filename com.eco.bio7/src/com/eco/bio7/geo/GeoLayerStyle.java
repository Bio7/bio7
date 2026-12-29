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
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.eco.bio7.gdal.FieldType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GeometryType;
import com.eco.bio7.gdal.VectorLayer;

import ij.gui.Roi;

/**
 * The style of a vector layer as QGIS style (QML): the color, fill, opacity and
 * width of the features and the label of the Layers view. Written with the
 * exports (in the table layer_styles of a GeoPackage, else as .qml file next to
 * the data file, which QGIS loads with the layer) and read again on import (also
 * a simple style made in QGIS: one symbol, simple labels).
 */
final class GeoLayerStyle {

	/** The table of the styles in a GeoPackage (QGIS). */
	static final String STYLES_TABLE = "layer_styles";

	/* Thin lines: the width of QGIS (mm) for the thinnest width of ImageJ */
	private static final String THIN_MM = "0.26";

	private GeoLayerStyle() {
	}

	/** The style read from a QML document. */
	record Style(Color stroke, Color fill, double width, GeoLayersView.LayerLabel label) {

		/** Sets the style on a ROI (a width below 0: unchanged). */
		void apply(Roi r) {
			if (stroke != null) {
				r.setStrokeColor(stroke);
			}
			r.setFillColor(fill);
			if (width >= 0) {
				r.setStrokeWidth(width);
			}
			r.setProperty(GeoLayersView.LABEL, label == null ? null : label.encode());
		}
	}

	/* -------------------------------------------------------------- writing */

	/**
	 * The QML of a layer of the kind (GdalExport.POINTS, LINES or POLYGONS) with the
	 * style of its first feature; pixelSize: the map units of an image pixel.
	 */
	static String qml(Roi r, String kind, double pixelSize) {
		Color fill = r.getFillColor();
		/* A filled area of ImageJ has no outline color: the outline in the color of the fill */
		Color stroke = r.getStrokeColor() != null ? r.getStrokeColor() : fill != null ? new Color(fill.getRGB()) : Roi.getColor();
		double w = r.getStrokeWidth();
		/* A width of more than one image pixel scales with the map (map units), else thin */
		String width = w > 1 && pixelSize > 0 ? number(w * pixelSize) : THIN_MM;
		String unit = w > 1 && pixelSize > 0 ? "MapUnit" : "MM";
		StringBuilder s = new StringBuilder();
		GeoLayersView.LayerLabel label = GeoLayersView.LayerLabel.decode(r.getProperty(GeoLayersView.LABEL));
		s.append("<!DOCTYPE qgis PUBLIC 'http://mrcc.com/qgis.dtd' 'SYSTEM'>\n");
		s.append("<qgis version=\"3.34.0\" styleCategories=\"Symbology|Labeling\" labelsEnabled=\"").append(label != null ? 1 : 0).append("\">\n");
		s.append(" <renderer-v2 type=\"singleSymbol\" symbollevels=\"0\" enableorderby=\"0\" forceraster=\"0\">\n  <symbols>\n");
		switch (kind) {
			case GdalExport.POINTS -> {
				symbol(s, "marker", "SimpleMarker");
				option(s, "name", "circle");
				option(s, "color", rgba(stroke));
				option(s, "outline_color", "255,255,255,255");
				option(s, "outline_style", "solid");
				option(s, "outline_width", "0.4");
				option(s, "outline_width_unit", "MM");
				option(s, "size", "2.4");
				option(s, "size_unit", "MM");
			}
			case GdalExport.LINES -> {
				symbol(s, "line", "SimpleLine");
				option(s, "line_color", rgba(stroke));
				option(s, "line_style", "solid");
				option(s, "line_width", width);
				option(s, "line_width_unit", unit);
				option(s, "capstyle", "round");
				option(s, "joinstyle", "round");
			}
			default -> {
				symbol(s, "fill", "SimpleFill");
				option(s, "color", fill == null ? "0,0,0,0" : rgba(fill));
				option(s, "style", fill == null ? "no" : "solid");
				option(s, "outline_color", rgba(new Color(stroke.getRed(), stroke.getGreen(), stroke.getBlue())));
				option(s, "outline_style", "solid");
				option(s, "outline_width", width);
				option(s, "outline_width_unit", unit);
				option(s, "joinstyle", "bevel");
			}
		}
		s.append("     </Option>\n    </layer>\n   </symbol>\n  </symbols>\n </renderer-v2>\n");
		if (label != null) {
			labeling(s, label, kind);
		}
		s.append("</qgis>\n");
		return s.toString();
	}

	private static void symbol(StringBuilder s, String type, String layerClass) {
		s.append("   <symbol type=\"").append(type).append("\" name=\"0\" alpha=\"1\" clip_to_extent=\"1\" force_rhr=\"0\">\n");
		s.append("    <layer class=\"").append(layerClass).append("\" enabled=\"1\" locked=\"0\" pass=\"0\">\n     <Option type=\"Map\">\n");
	}

	private static void option(StringBuilder s, String name, String value) {
		s.append("      <Option type=\"QString\" name=\"").append(name).append("\" value=\"").append(xml(value)).append("\"/>\n");
	}

	/*
	 * The simple labeling of QGIS: points over the point in a quadrant with a
	 * distance, lines horizontal, polygons over the centroid
	 */
	private static void labeling(StringBuilder s, GeoLayersView.LayerLabel label, String kind) {
		String place = label.place() == null || label.place().equals("auto") ? (kind.equals(GdalExport.POINTS) ? "right" : "center") : label.place();
		int quad = switch (place) {
			case "right" -> 5;
			case "left" -> 3;
			case "above" -> 1;
			case "below" -> 7;
			default -> 4;
		};
		int placement = kind.equals(GdalExport.LINES) ? 4 : 1;
		s.append(" <labeling type=\"simple\">\n  <settings calloutType=\"simple\">\n");
		s.append("   <text-style fieldName=\"").append(xml(label.field())).append("\" isExpression=\"0\" fontSize=\"").append(number(label.size()))
				.append("\" fontSizeUnit=\"Point\" textColor=\"31,35,40,255\" textOpacity=\"1\" fontWeight=\"50\" fontItalic=\"0\" multilineHeight=\"1\">\n");
		s.append("    <text-buffer bufferDraw=\"1\" bufferSize=\"0.8\" bufferSizeUnits=\"MM\" bufferColor=\"255,255,255,255\" bufferOpacity=\"1\" bufferJoinStyle=\"128\"/>\n");
		s.append("   </text-style>\n");
		s.append("   <placement placement=\"").append(placement).append("\" quadOffset=\"").append(quad).append("\" dist=\"").append(quad == 4 ? 0 : 1)
				.append("\" distUnits=\"MM\" offsetType=\"0\"/>\n");
		boolean limited = label.maxScale() > 0;
		/* scaleMax: the most zoomed out scale with labels (the minimum scale of QGIS) */
		s.append("   <rendering scaleVisibility=\"").append(limited ? 1 : 0).append("\" scaleMin=\"0\" scaleMax=\"").append(limited ? number(label.maxScale()) : "0")
				.append("\" obstacle=\"1\" displayAll=\"0\"/>\n");
		s.append("  </settings>\n </labeling>\n");
	}

	/**
	 * Writes the styles of the layers (table name: QML) to the table layer_styles
	 * of a GeoPackage, as default styles (QGIS loads them with the layers).
	 */
	static void writeGpkg(GdalDataset ds, Map<String, String> styles) {
		if (styles.isEmpty()) {
			return;
		}
		VectorLayer t = ds.createLayer(STYLES_TABLE, null, GeometryType.NONE);
		for (String f : new String[] { "f_table_catalog", "f_table_schema", "f_table_name", "f_geometry_column", "styleName", "styleQML", "styleSLD" }) {
			t.createField(f, FieldType.STRING);
		}
		t.createField("useAsDefault", FieldType.INTEGER);
		for (String f : new String[] { "description", "owner", "ui" }) {
			t.createField(f, FieldType.STRING);
		}
		t.createField("update_time", FieldType.DATETIME);
		String now = java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' ');
		for (Map.Entry<String, String> e : styles.entrySet()) {
			Map<String, Object> a = new java.util.LinkedHashMap<String, Object>();
			a.put("f_table_catalog", "");
			a.put("f_table_schema", "");
			a.put("f_table_name", e.getKey());
			a.put("f_geometry_column", "geom");
			a.put("styleName", e.getKey());
			a.put("styleQML", e.getValue());
			a.put("styleSLD", "");
			a.put("useAsDefault", 1);
			a.put("description", "");
			a.put("owner", "");
			a.put("ui", null);
			a.put("update_time", now);
			t.addFeature(a, null);
		}
		t.sync();
	}

	/** Writes the style next to a data file (name.qml for name.shp, name.geojson, ...). */
	static void writeSidecar(Path dataFile, String qml) throws IOException {
		Files.writeString(sidecar(dataFile), qml, StandardCharsets.UTF_8);
	}

	static Path sidecar(Path dataFile) {
		String n = dataFile.getFileName().toString();
		int dot = n.lastIndexOf('.');
		return dataFile.resolveSibling((dot > 0 ? n.substring(0, dot) : n) + ".qml");
	}

	/* -------------------------------------------------------------- reading */

	/**
	 * The style of a layer of a vector file: the default style in layer_styles of
	 * a GeoPackage, else the .qml file next to the file; null if none or not
	 * readable. pixelSize: the map units of an image pixel of the target image.
	 */
	static Style read(GdalDataset ds, Path file, String layer, double pixelSize) {
		String qml = null;
		if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gpkg")) {
			qml = gpkgQml(ds, layer);
		}
		if (qml == null) {
			Path sc = sidecar(file);
			try {
				if (Files.isRegularFile(sc)) {
					qml = Files.readString(sc, StandardCharsets.UTF_8);
				}
			} catch (IOException e) {
				/* Without style */
			}
		}
		return qml == null ? null : parse(qml, pixelSize);
	}

	private static String gpkgQml(GdalDataset ds, String layer) {
		boolean exists = false;
		for (VectorLayer l : ds.layers()) {
			exists |= STYLES_TABLE.equals(l.name());
		}
		if (!exists) {
			return null;
		}
		try (VectorLayer r = ds.executeSql("SELECT styleQML FROM " + STYLES_TABLE + " WHERE f_table_name = '" + layer.replace("'", "''")
				+ "' ORDER BY useAsDefault DESC, update_time DESC LIMIT 1")) {
			if (r == null) {
				return null;
			}
			String[] q = new String[1];
			r.forEach(f -> {
				if (q[0] == null && f.attributes().get("styleQML") instanceof String s && !s.isBlank()) {
					q[0] = s;
				}
			});
			return q[0];
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** The style of a QML document (one symbol and simple labels; null if another renderer). */
	static Style parse(String qml, double pixelSize) {
		try {
			DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
			f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
			f.setFeature("http://xml.org/sax/features/external-general-entities", false);
			f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
			f.setExpandEntityReferences(false);
			DocumentBuilder b = f.newDocumentBuilder();
			Document d = b.parse(new ByteArrayInputStream(qml.getBytes(StandardCharsets.UTF_8)));
			Element root = d.getDocumentElement();
			Element renderer = first(root, "renderer-v2");
			if (renderer == null || !"singleSymbol".equals(renderer.getAttribute("type"))) {
				return null;
			}
			Element symbol = first(renderer, "symbol");
			Element layer = symbol == null ? null : first(symbol, "layer");
			if (layer == null) {
				return null;
			}
			Map<String, String> o = options(layer);
			String cls = layer.getAttribute("class");
			double alpha = parseDouble(symbol.getAttribute("alpha"), 1);
			Color stroke = null, fill = null;
			double width = -1;
			switch (cls) {
				case "SimpleMarker" -> stroke = color(o.get("color"), alpha);
				case "SimpleLine" -> {
					stroke = color(o.get("line_color"), alpha);
					width = width(o.get("line_width"), o.get("line_width_unit"), pixelSize);
				}
				case "SimpleFill" -> {
					stroke = color(o.get("outline_color"), alpha);
					if (!"no".equals(o.get("style"))) {
						fill = color(o.get("color"), alpha);
						if (fill != null && fill.getAlpha() == 0) {
							fill = null;
						}
					}
					width = "no".equals(o.get("outline_style")) ? -1 : width(o.get("outline_width"), o.get("outline_width_unit"), pixelSize);
				}
				default -> {
					return null;
				}
			}
			if (stroke != null && fill == null && stroke.getAlpha() == 255) {
				/* Opaque outlines without fill: as the ROI color */
				stroke = new Color(stroke.getRGB());
			}
			return new Style(stroke, fill, width, label(root));
		} catch (Exception e) {
			return null;
		}
	}

	private static GeoLayersView.LayerLabel label(Element root) {
		if (!"1".equals(root.getAttribute("labelsEnabled"))) {
			return null;
		}
		Element labeling = first(root, "labeling");
		if (labeling == null || !"simple".equals(labeling.getAttribute("type"))) {
			return null;
		}
		Element text = first(labeling, "text-style");
		if (text == null || "1".equals(text.getAttribute("isExpression")) || text.getAttribute("fieldName").isBlank()) {
			return null;
		}
		double size = parseDouble(text.getAttribute("fontSize"), 11);
		Element placement = first(labeling, "placement");
		String place = "auto";
		if (placement != null && "1".equals(placement.getAttribute("placement"))) {
			place = switch (placement.getAttribute("quadOffset")) {
				case "5" -> "right";
				case "3" -> "left";
				case "1" -> "above";
				case "7" -> "below";
				case "4" -> "center";
				default -> "auto";
			};
		}
		Element rendering = first(labeling, "rendering");
		double scale = rendering != null && "1".equals(rendering.getAttribute("scaleVisibility")) ? parseDouble(rendering.getAttribute("scaleMax"), 0) : 0;
		return new GeoLayersView.LayerLabel(text.getAttribute("fieldName"), Math.max(5, Math.min(72, size)), place, Math.max(0, scale));
	}

	/* The options of a symbol layer: <Option name= value=/> (QGIS 3.26 and later) or <prop k= v=/> */
	private static Map<String, String> options(Element layer) {
		Map<String, String> m = new java.util.HashMap<String, String>();
		NodeList all = layer.getElementsByTagName("Option");
		for (int i = 0; i < all.getLength(); i++) {
			Element e = (Element) all.item(i);
			if (e.hasAttribute("name") && e.hasAttribute("value")) {
				m.putIfAbsent(e.getAttribute("name"), e.getAttribute("value"));
			}
		}
		NodeList props = layer.getElementsByTagName("prop");
		for (int i = 0; i < props.getLength(); i++) {
			Element e = (Element) props.item(i);
			m.putIfAbsent(e.getAttribute("k"), e.getAttribute("v"));
		}
		return m;
	}

	private static Element first(Element parent, String tag) {
		NodeList l = parent.getElementsByTagName(tag);
		for (int i = 0; i < l.getLength(); i++) {
			Node n = l.item(i);
			if (n instanceof Element e) {
				return e;
			}
		}
		return null;
	}

	/* r,g,b,a (QGIS 3.28 and later may append ",rgb:..." with fractions) */
	private static Color color(String v, double alpha) {
		if (v == null || v.isBlank()) {
			return null;
		}
		String[] p = v.split(",");
		if (p.length < 3) {
			return null;
		}
		try {
			int r = Integer.parseInt(p[0].trim()), g = Integer.parseInt(p[1].trim()), b = Integer.parseInt(p[2].trim());
			int a = p.length > 3 && p[3].trim().matches("\\d+") ? Integer.parseInt(p[3].trim()) : 255;
			a = (int) Math.round(a * Math.max(0, Math.min(1, alpha)));
			return new Color(clamp(r), clamp(g), clamp(b), clamp(a));
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/* The width in image pixels: map units with the pixel size, else the thinnest width (0) */
	private static double width(String v, String unit, double pixelSize) {
		double w = parseDouble(v, 0);
		if ("MapUnit".equals(unit) && pixelSize > 0) {
			return Math.round(w / pixelSize * 10) / 10.0;
		}
		return 0;
	}

	private static int clamp(int v) {
		return Math.max(0, Math.min(255, v));
	}

	private static double parseDouble(String s, double def) {
		try {
			return s == null || s.isBlank() ? def : Double.parseDouble(s.trim());
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private static String rgba(Color c) {
		return c.getRed() + "," + c.getGreen() + "," + c.getBlue() + "," + c.getAlpha();
	}

	private static String number(double d) {
		return d == Math.rint(d) ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.6g", d).replaceAll("0+$", "").replaceAll("\\.$", "");
	}

	private static String xml(String s) {
		return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
	}

	/** The layer is the table of the styles (not imported as layer). */
	static boolean isStylesTable(String layer) {
		return STYLES_TABLE.equals(layer);
	}
}
