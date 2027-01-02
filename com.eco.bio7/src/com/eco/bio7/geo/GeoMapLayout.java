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
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import javax.imageio.ImageIO;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.BusyIndicator;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.geo.MapCanvas.Anchor;
import com.eco.bio7.geo.MapCanvas.Family;
import com.eco.bio7.geo.MapCanvas.Paint;
import com.eco.bio7.geo.MapCanvas.Shape;

import ij.CompositeImage;
import ij.ImagePlus;
import ij.gui.ImageCanvas;
import ij.gui.Line;
import ij.gui.Overlay;
import ij.gui.PointRoi;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.gui.TextRoi;
import ij.plugin.frame.RoiManager;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.FloatPolygon;
import ij.process.ImageProcessor;

/**
 * A map layout of a georeferenced image as SVG, PDF or PNG: the raster (the
 * visible area, the selection or the whole image), the ROIs and vector layers
 * as vectors, a title, a description, a grid (longitude/latitude or map
 * coordinates), a north arrow or compass rose, a scale bar with the map scale,
 * a legend and the credits (the coordinate system and the attribution of a
 * background map) in a modern or classic style.
 */
final class GeoMapLayout {

	static final String TITLE = "Map Layout";

	/* The styles */
	private static final String[] STYLES = { "Modern light", "Modern dark", "Modern with sidebar", "Minimal", "Classic", "Atlas (classic with sidebar)",
			"Watercolor (illustrated)", "Vintage", "Antique (parchment)", "Monochrome minimal", "Blueprint" };
	/*
	 * The pages: A1 and A0 for posters (all sizes scale with the page), journal
	 * figures (the width of a column, the height fitted to the map), slides, a
	 * square, a custom size (mm) and the proportions of the map
	 */
	private static final String[] PAGES = { "A4", "A3", "A2", "A1 (poster)", "A0 (poster)", "Letter", "Journal, single column (85 mm)",
			"Journal, double column (180 mm)", "Slide 16:9", "Slide 4:3", "Square", "Custom size", "Fit to the map" };
	private static final double[][] PAGE_SIZES = { { 595.28, 841.89 }, { 841.89, 1190.55 }, { 1190.55, 1683.78 }, { 1683.78, 2383.94 }, { 2383.94, 3370.39 },
			{ 612, 792 }, { 240.94, 0 }, { 510.24, 0 }, { 960, 540 }, { 960, 720 }, { 600, 600 }, { 0, 0 }, { 0, 0 } };
	private static final int JOURNAL_SINGLE = 6, JOURNAL_DOUBLE = 7, SLIDE_WIDE = 8, SLIDE = 9, SQUARE = 10, CUSTOM_PAGE = 11, FIT_PAGE = 12;
	/* Points per millimeter */
	static final double MM = 72 / 25.4;
	/* For a print shop: the bleed (3 mm, the background beyond the page) and the crop marks outside of it */
	private static final String[] PRINTS = { "Page only", "3 mm bleed", "3 mm bleed and crop marks" };
	/* A poster printed on sheets of an office printer (with overlaps to glue) */
	private static final String[] TILES = { "None", "A4 sheets (an extra PDF)", "A3 sheets (an extra PDF)" };
	private static final String[] ORIENTATIONS = { "Like the map", "Landscape", "Portrait" };
	private static final String[] AREAS = { "Visible area of the image", "Whole image", "Bounds of the selection" };
	private static final String[] GRIDS = { "None", "Longitude/latitude", "Map coordinates" };
	private static final String[] COMPASSES = { "Style default", "None", "Arrow", "Compass rose", "Minimal (N)" };
	private static final String[] LEGENDS = { "Style default", "None", "Card in the map", "Boxed in the map (classic)", "Row below the map",
			"Panel beside the map" };
	private static final String[] FORMATS = { "PDF", "SVG", "PDF and SVG", "PNG (300 dpi)", "Preview in ImageJ (no file)" };
	private static final String[] RESOLUTIONS = { "150 dpi", "300 dpi", "600 dpi", "Pixels of the image (no resampling)" };

	private enum Compass {
		NONE, ARROW, ROSE, MINIMAL
	}

	private enum Legend {
		NONE, CARD, BOXED, BELOW, PANEL
	}

	/* A style: colors, fonts and the defaults of the elements */
	private static final class Style {
		String name;
		boolean serif, sidebar, classic, minimal, caps, italicTitle, ornate, mono;
		MapEffects.Tone tone = MapEffects.Tone.NONE;
		MapEffects.Paper paper = MapEffects.Paper.PLAIN;
		Color page, ink, muted, accent, frame, card, cardInk, grid, sidebarBg;
		double cardAlpha = 0.9, gridAlpha = 0.55, frameWidth = 0.6;
		Compass compass = Compass.ARROW;
		Legend legend = Legend.CARD;
	}

	private static Style style(int i) {
		Style s = new Style();
		s.name = STYLES[i];
		switch (i) {
		case 1 -> {
			s.page = new Color(0x14181e);
			s.ink = new Color(0xe8edf2);
			s.muted = new Color(0x9aa5b1);
			s.accent = new Color(0x58a6ff);
			s.frame = new Color(0x2d333b);
			s.card = new Color(0x1c2128);
			s.cardInk = s.ink;
			s.grid = new Color(0xe8edf2);
			s.gridAlpha = 0.45;
		}
		case 2 -> {
			s.sidebar = true;
			s.page = Color.WHITE;
			s.ink = new Color(0x1f2328);
			s.muted = new Color(0x656d76);
			s.accent = new Color(0x0f766e);
			s.frame = new Color(0xd0d7de);
			s.card = Color.WHITE;
			s.cardInk = s.ink;
			s.grid = Color.WHITE;
			s.sidebarBg = new Color(0xf6f8fa);
			s.legend = Legend.PANEL;
		}
		case 3 -> {
			s.minimal = true;
			s.caps = true;
			s.page = Color.WHITE;
			s.ink = new Color(0x111111);
			s.muted = new Color(0x777777);
			s.accent = new Color(0x111111);
			s.frame = new Color(0x111111);
			s.card = Color.WHITE;
			s.cardInk = s.ink;
			s.grid = Color.WHITE;
			s.frameWidth = 0;
			s.compass = Compass.MINIMAL;
			s.legend = Legend.BELOW;
		}
		case 4, 5 -> {
			s.classic = true;
			s.serif = true;
			s.caps = true;
			s.page = i == 4 ? new Color(0xfbf7ec) : Color.WHITE;
			s.ink = new Color(0x2a2620);
			s.muted = new Color(0x6b6256);
			s.accent = i == 4 ? new Color(0x8b2e16) : new Color(0x1d3f6e);
			s.frame = s.ink;
			s.card = s.page;
			s.cardInk = s.ink;
			s.grid = s.ink;
			s.gridAlpha = 0.35;
			s.cardAlpha = 0.92;
			s.frameWidth = 0.5;
			s.compass = Compass.ROSE;
			s.legend = i == 4 ? Legend.BOXED : Legend.PANEL;
			s.sidebar = i == 5;
			s.sidebarBg = i == 5 ? new Color(0xf3f1ea) : null;
		}
		case 6 -> {
			/* Watercolor: a painted map with soft edges on a washed paper, no frame */
			s.serif = true;
			s.italicTitle = true;
			s.page = new Color(0xfbf8f1);
			s.ink = new Color(0x3b3a36);
			s.muted = new Color(0x7a756c);
			s.accent = new Color(0x4f7cac);
			s.frame = s.ink;
			s.card = s.page;
			s.cardInk = s.ink;
			s.cardAlpha = 0.78;
			s.grid = new Color(0x4f7cac);
			s.gridAlpha = 0.35;
			s.frameWidth = 0;
			s.compass = Compass.ROSE;
			s.tone = MapEffects.Tone.WATERCOLOR;
			s.paper = MapEffects.Paper.WASH;
		}
		case 7, 8 -> {
			/* Vintage (aged paper, light sepia) and antique (parchment, sepia, ornate frame) */
			boolean antique = i == 8;
			s.classic = true;
			s.serif = true;
			s.caps = true;
			s.italicTitle = antique;
			s.ornate = antique;
			s.page = antique ? new Color(0xecd9ae) : new Color(0xf3ead3);
			s.ink = antique ? new Color(0x4a3418) : new Color(0x3e2f1c);
			s.muted = antique ? new Color(0x7d6340) : new Color(0x7a6448);
			s.accent = antique ? new Color(0x7a2410) : new Color(0x8a3b12);
			s.frame = s.ink;
			s.card = s.page;
			s.cardInk = s.ink;
			s.cardAlpha = 0.88;
			s.grid = s.ink;
			s.gridAlpha = 0.35;
			s.frameWidth = 0.5;
			s.compass = Compass.ROSE;
			s.legend = Legend.BOXED;
			s.tone = antique ? MapEffects.Tone.SEPIA : MapEffects.Tone.SEPIA_LIGHT;
			s.paper = antique ? MapEffects.Paper.PARCHMENT : MapEffects.Paper.AGED;
		}
		case 9 -> {
			/* Monochrome minimal: black, white and grays */
			s.minimal = true;
			s.caps = true;
			s.mono = true;
			s.page = Color.WHITE;
			s.ink = Color.BLACK;
			s.muted = new Color(0x6e6e6e);
			s.accent = Color.BLACK;
			s.frame = Color.BLACK;
			s.card = Color.WHITE;
			s.cardInk = s.ink;
			s.grid = Color.WHITE;
			s.frameWidth = 0.4;
			s.compass = Compass.MINIMAL;
			s.legend = Legend.BELOW;
			s.tone = MapEffects.Tone.GRAY;
		}
		case 10 -> {
			/* Blueprint: white lines on blue */
			s.caps = true;
			s.page = new Color(0x1d4a85);
			s.ink = new Color(0xf2f6fb);
			s.muted = new Color(0xbcd0ea);
			s.accent = Color.WHITE;
			s.frame = new Color(0xf2f6fb);
			s.card = new Color(0x1d4a85);
			s.cardInk = s.ink;
			s.cardAlpha = 0.85;
			s.grid = Color.WHITE;
			s.gridAlpha = 0.35;
			s.frameWidth = 0.8;
			s.tone = MapEffects.Tone.BLUEPRINT;
		}
		default -> {
			s.page = Color.WHITE;
			s.ink = new Color(0x1f2328);
			s.muted = new Color(0x656d76);
			s.accent = new Color(0x2563eb);
			s.frame = new Color(0xd0d7de);
			s.card = Color.WHITE;
			s.cardInk = s.ink;
			s.grid = Color.WHITE;
		}
		}
		return s;
	}

	/*
	 * The page and print options: the custom size (mm, height 0: fitted to the
	 * map), the poster header (authors, affiliation), the text of a QR code, the
	 * bleed (1: 3 mm, 2: with crop marks) and the tiles (1: A4, 2: A3 sheets)
	 */
	private record Print(double width, double height, String authors, String affiliation, String qr, int bleed, int tiles) {
	}

	/* The options of a layout */
	private record Settings(int style, int page, int orientation, int area, String title, String description, String credits, int grid, int compass,
			int legend, boolean scaleBar, boolean scaleText, boolean rois, boolean overlay, int resolution, int format, boolean open, boolean keep,
			int calBar, boolean overview, String note, String logo, MapStack.Options stack, Print print) {

		Settings withFormat(int f, boolean o) {
			return new Settings(style, page, orientation, area, title, description, credits, grid, compass, legend, scaleBar, scaleText, rois, overlay,
					resolution, f, o, true, calBar, overview, note, logo, stack, print);
		}

		Settings withStack(MapStack.Options st) {
			return new Settings(style, page, orientation, area, title, description, credits, grid, compass, legend, scaleBar, scaleText, rois, overlay,
					resolution, format, open, keep, calBar, overview, note, logo, st, print);
		}

		/* Other print options (a preview exported for a print shop or on sheets) */
		Settings withPrint(int bleed, int tiles) {
			Print q = new Print(print.width(), print.height(), print.authors(), print.affiliation(), print.qr(), bleed, tiles);
			return new Settings(style, page, orientation, area, title, description, credits, grid, compass, legend, scaleBar, scaleText, rois, overlay,
					resolution, format, open, keep, calBar, overview, note, logo, stack, q);
		}

		Settings withTitle(String t) {
			return new Settings(style, page, orientation, area, t, description, credits, grid, compass, legend, scaleBar, scaleText, rois, overlay,
					resolution, format, open, keep, calBar, overview, note, logo, stack, print);
		}

		/* The options of a stack layout: map coordinates instead of the grid (a series: the grid of map coordinates), no overview map;
		 * the tilted layouts without north arrow and scale bar; the calibration bar below the maps (layers: a bar per layer) */
		Settings forStack() {
			if (stack == null) {
				return this;
			}
			int l = stack.layout();
			boolean tilted = l == MapStack.LAYERS || l == MapStack.VOLUME;
			if (l == MapStack.SERIES) {
				return new Settings(style, page, orientation, area, title, description, credits, grid == 0 && stack.coords() != 2 ? 2 : grid, compass, legend,
						scaleBar, scaleText, rois, overlay, resolution, format, open, keep, calBar, overview, note, logo, stack, print);
			}
			boolean side = GeoMapLayout.style(style).sidebar;
			int cb = l == MapStack.LAYERS ? 3 : side || calBar == 3 ? calBar : 2;
			return new Settings(style, page, orientation, area, title, description, credits, 0, tilted ? 1 : compass, legend, !tilted && scaleBar,
					!tilted && scaleText, rois, overlay, resolution, format, open, keep, cb, false, note, logo, stack, print);
		}
	}

	/* The elements of a page which can be moved, resized or hidden in the preview */
	private static final String TITLE_ELEMENT = "Title", LEGEND = "Legend", NORTH = "North arrow", SCALE = "Scale bar", CREDITS = "Credits",
			CALBAR = "Calibration bar", INSET = "Overview map", NOTE = "Text box", LOGO = "Logo", QR = "QR code";
	/* The elements whose texts are text overlays in the preview (edited there), and the names of these overlays */
	private static final java.util.Set<String> TEXT_ELEMENTS = java.util.Set.of(TITLE_ELEMENT, CREDITS, NOTE);
	private static final String TEXT_PREFIX = "Text: ";
	private static final String[] CALBARS = { "In the legend", "Vertical", "Horizontal", "None" };

	/* An element: its natural and its edited rectangle (page points) and its drawing */
	private record Element(double[] natural, double[] target, java.util.function.Consumer<MapCanvas> draw) {
	}

	/* The edits of the elements of a source image (for the page size) */
	private record Edits(double pageW, double pageH, String layout, Map<String, double[]> rects, java.util.Set<String> hidden, List<Roi> extras,
			double scale, Map<String, String> texts) {
	}

	/* The text of the options an element shows (its edited text overlays are kept while it is the same) */
	private static String optionText(Settings s, String element) {
		return switch (element) {
		case TITLE_ELEMENT -> s.title() + "\n" + s.description();
		case CREDITS -> s.credits();
		default -> s.note();
		};
	}

	/* The settings the places of the elements depend on: moved elements apply only to the same layout */
	private static String layoutKey(Settings s) {
		return s.style() + "/" + s.page() + "/" + s.orientation() + "/" + s.legend() + "/" + s.calBar() + "/" + s.compass()
				+ (s.stack() == null ? "" : "/stack" + s.stack().layout());
	}

	/* The property of an image overlay with the SVG file it shows (exported as vectors in SVG) */
	private static final String SVG_FILE = "map_svg";
	/* The full image of a large bitmap element (PNG) for the export; the element shows a smaller copy */
	private static final String IMAGE_FILE = "map_image";
	/* the plot with its white transparent (also when drawn again from the SVG) */
	private static final String WHITE = "map_white";

	/* A preview: its source, options, area, scale (pixels per point) and the natural rectangles of the elements */
	private record Preview(ImagePlus source, Settings set, Rectangle src, double scale, double pageW, double pageH, Map<String, double[]> natural,
			java.util.Set<String> texts) {
	}

	private static final Map<ImagePlus, Edits> EDITS = new java.util.WeakHashMap<>();
	private static final Map<ImagePlus, Preview> PREVIEWS = new java.util.WeakHashMap<>();

	private static Settings last;
	private static Path lastFile;
	private static ImagePlus lastImage;

	private GeoMapLayout() {
	}

	/** The dialog of the layout, then the export. */
	static void export(Shell shell) {
		exportMap(shell, null);
	}

	/**
	 * A new map preview of a raster (the Map Layout dialog with the format
	 * "Preview in ImageJ"), e.g., to add a chart of the raster; null if canceled.
	 */
	static ImagePlus newPreview(Shell shell, ImagePlus raster) {
		java.util.Set<ImagePlus> before = new java.util.HashSet<>(PREVIEWS.keySet());
		exportMap(shell, raster);
		for (Map.Entry<ImagePlus, Preview> e : PREVIEWS.entrySet()) {
			if (!before.contains(e.getKey()) && e.getValue().source == raster) {
				return e.getKey();
			}
		}
		return null;
	}

	/** An open map preview of a raster (or the current map preview), null without. */
	static ImagePlus previewOf(ImagePlus raster) {
		ImagePlus current = ij.WindowManager.getCurrentImage();
		if (current != null && PREVIEWS.containsKey(current)) {
			return current;
		}
		ImagePlus found = null;
		for (Map.Entry<ImagePlus, Preview> e : PREVIEWS.entrySet()) {
			ImagePlus key = e.getKey();
			if (key != null && ij.WindowManager.getImage(key.getID()) != null && (raster == null || e.getValue().source == raster)) {
				found = key;
			}
		}
		return found;
	}

	/** Adds an image (e.g., a chart) to a map preview (width in % of the page), to move and resize it there. */
	static void addToPreview(Shell shell, ImagePlus preview, java.awt.image.BufferedImage image, String name, double percent) {
		Preview p = preview == null ? null : PREVIEWS.get(preview);
		if (p == null) {
			GeoAnalysis.info(shell, "Map Preview", "The map preview was closed.");
			return;
		}
		place(shell, preview, p, null, image, name, percent, false);
	}

	/* The Map Layout dialog of the current image, or of a raster as a preview (raster not null) */
	private static void exportMap(Shell shell, ImagePlus raster) {
		ImagePlus imp;
		if (raster == null) {
			ImagePlus current = ij.WindowManager.getCurrentImage();
			Preview preview = current == null ? null : PREVIEWS.get(current);
			if (preview != null) {
				exportPreview(shell, current, preview);
				return;
			}
			imp = GeoAnalysis.image(shell, TITLE);
			if (imp == null) {
				return;
			}
		} else {
			imp = raster;
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE, "A map of " + imp.getTitle()
				+ " as vector graphics: the raster, the ROIs and vector layers as vectors, with a title, a grid, a north arrow, a scale bar, a legend and the credits "
				+ "(the coordinate system and the attribution of a background map, which its licence asks for).", "Export");
		int style = d.choice("Style:", STYLES, 0,
				"Modern light/dark: a header and cards in the map; sidebar: title, legend and scale beside the map; minimal: the map with a small footer; "
						+ "classic: serif fonts, a neat line, the grid labels outside, a compass rose; atlas: classic with title, legend and scale in a panel beside the map; watercolor: a painted map with soft edges on washed paper; "
						+ "vintage: aged paper and a light sepia; antique: parchment, sepia and an ornate frame; monochrome: black, white and grays; blueprint: white lines on blue");
		int title = d.text("Title:", base(imp), null);
		d.fix(title);
		int description = d.text("Description:", "", "A text below the title (wrapped)");
		int credits = d.text("Author, source:", "", "E.g., the author and the data sources: written with the date, the coordinate system and the map attribution");
		int grid = d.choice("Grid:", GRIDS, 1, "Lines of longitude and latitude (labeled in degrees) or of the map coordinates");
		int compass = d.choice("North arrow:", COMPASSES, 0, "Turned to the north at the center of the map");
		int legend = d.choice("Legend:", LEGENDS, 0, "The vector layers (ROI groups) with their colors and the values or classes of a single band raster");
		int scaleBar = d.check("Scale bar", true, null);
		int scaleText = d.check("Map scale (1 : n, for the printed size)", true, null);
		int calBar = d.choice("Calibration bar:", CALBARS, 0,
				"The colors of a single band raster with their values (or classes): in the legend, as an own bar (vertical or horizontal) or none");
		int overview = d.check("Overview map (the whole image with the area)", false, null);
		int note = d.text("Text box:", "", "A note in a box on the map (e.g., the method or a remark; \\n for a new line)");
		int rois = d.check("ROIs and vector layers of the ROI Manager", true, null);
		int overlay = d.check("Overlay of the image (not the map attribution)", true, null);
		int resolution = d.choice("Raster resolution:", RESOLUTIONS, 1, "The pixels of the raster in the file (fewer for a large image)");
		int format = d.choice("Format:", FORMATS, raster != null ? 4 : 0, null);
		if (raster != null) {
			d.fix(format);
		}
		int open = d.check("Open the file afterwards", true, null);
		int keep = d.check("Keep the elements moved in the preview", true,
				"The title, legend, north arrow, scale bar and credits where they were moved or resized in the preview (Preview in ImageJ: double-click an element, drag it or its handles, then Map Layout exports the preview)");
		/* The page, the poster and the print options in a second column */
		d.column();
		int page = d.choice("Page:", PAGES, 0, "Posters: A1, A0; journal figures: the width of a column, the height fitted to the map; slides; "
				+ "custom size: below; fit to the map: the page has the proportions of the map (800 points wide or high)");
		int custom = d.text("Custom size (mm):", "500 x 700", "Width x height in millimeters (for the page Custom size); only the width: the height fitted to the map");
		int orientation = d.choice("Orientation:", ORIENTATIONS, 0, "Not for slides, squares, journal figures and custom sizes");
		int area = d.choice("Area:", AREAS, 0, null);
		int authors = d.text("Authors:", "", "The authors below the title, e.g. of a poster");
		int affiliation = d.text("Affiliation:", "", "The institutions of the authors below their names");
		int logo = d.file("Logos (image files):", "Images (PNG, JPEG, ...) at the top of the page, e.g. the logos of institutions or projects (several files separated by ;)");
		int qr = d.text("QR code (URL or text):", "", "A QR code at the bottom of the page, e.g. the URL of the data (DOI) or of a project (up to 213 bytes)");
		int print = d.choice("Print shop:", PRINTS, 0, "The background 3 mm beyond the page (bleed) and the crop marks outside of it, as print shops ask for (PDF, SVG and PNG)");
		int tiles = d.choice("Tiles:", TILES, 0,
				"The page also on sheets of an office printer: an extra PDF with a sheet for each part, 10 mm overlaps to cut and glue (e.g. a poster on A4 sheets)");
		d.onChange(x -> {
			boolean file = !FORMATS[4].equals(x.live(format));
			x.enable(open, file);
			int pageIndex = List.of(PAGES).indexOf(x.live(page));
			x.enable(custom, pageIndex == CUSTOM_PAGE);
			x.enable(orientation, pageIndex < JOURNAL_SINGLE || pageIndex == FIT_PAGE);
			x.enable(tiles, file);
			x.setStatus(AREAS[2].equals(x.live(area)) && imp.getRoi() == null ? "There is no selection: the visible area is used." : null);
		});
		if (d.open() != Window.OK) {
			return;
		}
		Settings s = new Settings(d.index(style), d.index(page), d.index(orientation), d.index(area), d.get(title), d.get(description), d.get(credits),
				d.index(grid), d.index(compass), d.index(legend), d.bool(scaleBar), d.bool(scaleText), d.bool(rois), d.bool(overlay), d.index(resolution),
				d.index(format), d.bool(open), d.bool(keep), d.index(calBar), d.bool(overview), d.get(note), d.get(logo), null,
				new Print(size(d.get(custom), 0), size(d.get(custom), 1), d.get(authors), d.get(affiliation), d.get(qr), d.index(print), d.index(tiles)));
		if (!s.print.qr().isBlank() && QrCode.of(s.print.qr()) == null) {
			GeoAnalysis.info(shell, TITLE, "The text of the QR code is too long (up to 213 bytes, e.g. a URL of up to about 200 characters).");
			return;
		}
		if (MapStack.isStack(imp)) {
			/* A stack or hyperstack: the layout of the planes */
			MapStack.Options so = MapStack.dialog(shell, imp, TITLE);
			if (so == null) {
				return;
			}
			if (so.layout() != MapStack.CURRENT) {
				s = s.withStack(so);
			}
		}
		if (!s.keep) {
			EDITS.remove(imp);
		}
		Path file = null;
		if (s.format != 4) {
			file = choose(shell, s, imp);
			if (file == null) {
				return;
			}
		}
		last = s;
		lastFile = file;
		lastImage = imp;
		run(shell, imp, s, file, null);
	}

	/* The width (index 0) or height (1) of a custom size "width x height" in millimeters (0: missing) */
	private static double size(String text, int index) {
		String[] parts = text.trim().split("\\s*[x\u00d7*,;]\\s*|\\s+");
		if (index >= parts.length) {
			return 0;
		}
		try {
			return Math.max(0, Double.parseDouble(parts[index]));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	/* The file of the layout (null if canceled) */
	private static Path choose(Shell shell, Settings s, ImagePlus imp) {
		FileDialog fd = new FileDialog(shell, SWT.SAVE);
		fd.setText(TITLE);
		String ext = s.format == 1 ? "svg" : s.format == 3 ? "png" : "pdf";
		fd.setFilterExtensions(new String[] { "*." + ext });
		fd.setFileName(safe(s.title.isBlank() ? base(imp) : s.title) + "." + ext);
		fd.setOverwrite(true);
		String f = fd.open();
		if (f == null) {
			return null;
		}
		return Path.of(f.toLowerCase(Locale.ROOT).endsWith("." + ext) ? f : f + "." + ext);
	}

	/* The preview with its moved and resized elements as PDF, SVG or PNG */
	/* The state of a preview: the moved or resized elements, the removed ones and the added overlays */
	private record Captured(Map<String, double[]> rects, java.util.Set<String> missing, List<Roi> extras) {
	}

	private static Captured capture(ImagePlus imp, Preview p) {
		Map<String, double[]> rects = new LinkedHashMap<>();
		java.util.Set<String> missing = new java.util.HashSet<>();
		Overlay ov = imp.getOverlay();
		/* The overlays added in the preview (texts, arrows, shapes, plots): exported as they are */
		List<Roi> extras = new ArrayList<>();
		if (ov != null) {
			for (Roi r : ov.toArray()) {
				if (r.getName() == null || !p.natural.containsKey(r.getName())) {
					extras.add(copy(r));
				}
			}
		}
		/* The selected overlay (e.g., a text being edited) if it is not in the overlay */
		Roi sel = imp.getRoi();
		if (sel != null && (ov == null || !ov.contains(sel)) && (sel.getName() == null || !p.natural.containsKey(sel.getName()))) {
			extras.add(copy(sel));
		}
		for (String name : p.natural.keySet()) {
			Roi found = null;
			if (imp.getRoi() != null && name.equals(imp.getRoi().getName())) {
				found = imp.getRoi();
			}
			if (found == null && ov != null) {
				int i = ov.getIndex(name);
				found = i < 0 ? null : ov.get(i);
			}
			if (found == null) {
				missing.add(name);
			} else {
				java.awt.geom.Rectangle2D b = found.getFloatBounds();
				double[] r = { b.getX() / p.scale, b.getY() / p.scale, b.getWidth() / p.scale, b.getHeight() / p.scale };
				/* Only the moved or resized elements (the others follow the layout, e.g., of another style) */
				double[] n = p.natural.get(name);
				double tol = 1.5 / p.scale + 0.5;
				if (n == null || Math.abs(r[0] - n[0]) > tol || Math.abs(r[1] - n[1]) > tol || Math.abs(r[2] - n[2]) > tol || Math.abs(r[3] - n[3]) > tol) {
					rects.put(name, r);
				}
			}
		}
		return new Captured(rects, missing, extras);
	}

	/* The texts of the options of the text elements of a preview (its edited text overlays are kept while they are the same) */
	private static Map<String, String> previewTexts(Preview p) {
		Map<String, String> texts = new java.util.HashMap<>();
		for (String element : p.texts) {
			texts.put(element, optionText(p.set, element));
		}
		return texts;
	}

	private static void exportPreview(Shell shell, ImagePlus imp, Preview p) {
		Captured cap = capture(imp, p);
		Map<String, double[]> rects = cap.rects;
		java.util.Set<String> missing = cap.missing;
		List<Roi> extras = cap.extras;
		long added = extras.stream().filter(r -> r.getName() == null || !r.getName().startsWith(TEXT_PREFIX)).count();
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE + " (Preview)", "Exports the preview of " + p.source.getTitle()
				+ " with the elements where they were moved or resized (double-click an element in the preview to select it, then drag it or its handles)."
				+ " The title, description, credits and text box are text overlays: double-click one to edit its text, or move it."
				+ (added == 0 ? "" : " The " + added + " added overlay element(s) (texts, arrows, shapes, plots) are exported too."),
				"Export");
		Map<String, Integer> shown = new LinkedHashMap<>();
		for (String name : p.natural.keySet()) {
			int f = d.check(name, !missing.contains(name), null);
			d.fix(f);
			shown.put(name, f);
		}
		String[] formats = java.util.Arrays.copyOf(FORMATS, 4);
		int format = d.choice("Format:", formats, 0, null);
		int print = d.choice("Print shop:", PRINTS, p.set.print.bleed(), "The background 3 mm beyond the page (bleed) and the crop marks outside of it, as print shops ask for");
		int tiles = d.choice("Tiles:", TILES, p.set.print.tiles(),
				"The page also on sheets of an office printer: an extra PDF with a sheet for each part, 10 mm overlaps to cut and glue (e.g. a poster on A4 sheets)");
		int open = d.check("Open the file afterwards", true, null);
		if (d.open() != Window.OK) {
			return;
		}
		java.util.Set<String> hidden = new java.util.HashSet<>();
		for (Map.Entry<String, Integer> e : shown.entrySet()) {
			if (!d.bool(e.getValue())) {
				hidden.add(e.getKey());
			} else if (!rects.containsKey(e.getKey())) {
				/* Shown again (removed from the overlay): at its place */
				rects.put(e.getKey(), p.natural.get(e.getKey()));
			}
		}
		EDITS.put(p.source, new Edits(p.pageW, p.pageH, layoutKey(p.set), rects, hidden, extras, p.scale, previewTexts(p)));
		Settings s = p.set.withFormat(d.index(format), d.bool(open)).withPrint(d.index(print), d.index(tiles));
		Path file = choose(shell, s, p.source);
		if (file == null) {
			return;
		}
		last = s;
		lastFile = file;
		lastImage = p.source;
		run(shell, p.source, s, file, p.src);
	}

	/** The last layout again (the same options and file), of the current image. */
	static void again(Shell shell) {
		if (last == null) {
			export(shell);
			return;
		}
		ImagePlus imp = GeoAnalysis.image(shell, TITLE);
		if (imp == null) {
			return;
		}
		if (imp != lastImage && lastFile != null) {
			/* Another image: the dialog (not the file of the other map) */
			export(shell);
			return;
		}
		run(shell, imp, last, lastFile, null);
	}

	private static void run(Shell shell, ImagePlus imp, Settings s, Path file, Rectangle src) {
		if (s.stack != null && s.stack.layout() == MapStack.SERIES) {
			runSeries(shell, imp, s, file, src);
			return;
		}
		String[] error = { null };
		ImagePlus[] preview = { null };
		List<Path> written = new ArrayList<>();
		BusyIndicator.showWhile(shell.getDisplay(), () -> {
			try {
				Page map = Page.of(imp, s, src);
				if (s.format == 4) {
					preview[0] = map.preview();
					PREVIEWS.put(preview[0], new Preview(imp, s, map.src, map.previewScale, map.pageW, map.pageH, map.natural,
							new java.util.HashSet<>(map.textOverlays)));
				} else {
					if (s.format == 0 || s.format == 2) {
						Path pdf = s.format == 2 ? sibling(file, "pdf") : file;
						map.write(map.pdf(s.title), pdf);
						written.add(pdf);
					}
					if (s.format == 1 || s.format == 2) {
						Path svg = s.format == 2 ? sibling(file, "svg") : file;
						map.write(new MapCanvas.Svg(map.canvasW(), map.canvasH()), svg);
						written.add(svg);
					}
					if (s.format == 3) {
						map.write(new MapCanvas.Picture(map.canvasW(), map.canvasH(), 300 / 72.0), file);
						written.add(file);
					}
					if (s.print.tiles() > 0) {
						/* The page on A4 or A3 sheets */
						boolean a3 = s.print.tiles() == 2;
						Path tiles = file.resolveSibling(file.getFileName().toString().replaceFirst("\\.[^.]+$", "") + "_tiles_" + (a3 ? "A3" : "A4") + ".pdf");
						map.tiles(tiles, a3 ? PAGE_SIZES[1][0] : PAGE_SIZES[0][0], a3 ? PAGE_SIZES[1][1] : PAGE_SIZES[0][1], s.title);
						written.add(tiles);
					}
				}
			} catch (IOException | RuntimeException e) {
				error[0] = e.getMessage() == null ? e.toString() : e.getMessage();
			}
		});
		if (error[0] != null) {
			GeoAnalysis.info(shell, TITLE, "The map could not be written: " + error[0]);
			return;
		}
		if (preview[0] != null) {
			preview[0].show();
			/* A stack: the preview follows the c, z and t sliders */
			LivePreview.attach(preview[0], imp);
			return;
		}
		if (s.open) {
			for (Path p : written) {
				Program.launch(p.toString());
			}
		}
	}

	/*
	 * A preview of a stack or hyperstack that follows the c, z and t sliders (and
	 * the display range or the active channels) of its image: drawn again with the
	 * elements moved, resized, hidden or added in the preview.
	 */
	private static final class LivePreview implements ij.ImageListener {
		private final ImagePlus preview, source;
		private String key;
		private volatile boolean pending;

		private LivePreview(ImagePlus preview, ImagePlus source) {
			this.preview = preview;
			this.source = source;
			this.key = key();
		}

		static void attach(ImagePlus preview, ImagePlus source) {
			if (source.getStackSize() > 1) {
				ImagePlus.addImageListener(new LivePreview(preview, source));
			}
		}

		/* The position, the display range and the active channels of the image */
		private String key() {
			String active = source instanceof CompositeImage ci && ci.getActiveChannels() != null ? java.util.Arrays.toString(ci.getActiveChannels()) : "";
			return source.getC() + "/" + source.getZ() + "/" + source.getT() + "/" + source.getDisplayRangeMin() + "/" + source.getDisplayRangeMax() + "/"
					+ active;
		}

		@Override
		public void imageOpened(ImagePlus imp) {
		}

		@Override
		public void imageClosed(ImagePlus imp) {
			if (imp == preview || imp == source) {
				ImagePlus.removeImageListener(this);
			}
		}

		@Override
		public void imageUpdated(ImagePlus imp) {
			if (imp != source || pending || key().equals(key)) {
				return;
			}
			pending = true;
			org.eclipse.swt.widgets.Display d = org.eclipse.swt.widgets.Display.getDefault();
			/* After the slider stopped for a moment */
			d.asyncExec(() -> d.timerExec(250, this::update));
		}

		private void update() {
			pending = false;
			Preview p = PREVIEWS.get(preview);
			if (p == null || preview.getProcessor() == null) {
				ImagePlus.removeImageListener(this);
				return;
			}
			String k = key();
			if (k.equals(key)) {
				return;
			}
			key = k;
			try {
				Captured cap = capture(preview, p);
				EDITS.put(p.source, new Edits(p.pageW, p.pageH, layoutKey(p.set), cap.rects, cap.missing, cap.extras, p.scale, previewTexts(p)));
				Page map = Page.of(source, p.set.withFormat(4, false), p.src);
				ImagePlus np = map.preview();
				preview.deleteRoi();
				preview.setProcessor(np.getProcessor());
				preview.setOverlay(np.getOverlay());
				PREVIEWS.put(preview, new Preview(source, p.set, map.src, map.previewScale, map.pageW, map.pageH, map.natural,
						new java.util.HashSet<>(map.textOverlays)));
			} catch (IOException | RuntimeException e) {
				ij.IJ.log(TITLE + ": the preview could not be drawn again: " + e.getMessage());
			}
		}
	}

	/* A map series: one page per plane (a multipage PDF, numbered SVG or PNG files or a stack of pages in ImageJ) */
	private static void runSeries(Shell shell, ImagePlus imp, Settings s, Path file, Rectangle src) {
		String[] error = { null };
		ImagePlus[] preview = { null };
		List<Path> written = new ArrayList<>();
		BusyIndicator.showWhile(shell.getDisplay(), () -> {
			try {
				Rectangle area = src != null ? src : Page.area(imp, s.area);
				MapStack ms = new MapStack(imp, s.stack, area);
				int n = ms.planes.size();
				MapCanvas.Pdf pdf = null;
				ij.ImageStack pages = null;
				Path pdfFile = s.format == 2 ? sibling(file, "pdf") : file;
				for (int i = 0; i < n; i++) {
					MapStack.Plane plane = ms.planes.get(i);
					String t = plane.label().isBlank() ? s.title : s.title.isBlank() ? plane.label() : s.title + " \u00b7 " + plane.label();
					Page map = Page.of(imp, s.withTitle(t), area, ms, plane, "Page " + (i + 1) + " of " + n);
					if (s.format == 4) {
						double scale = Math.min(2.0, 1600 / Math.max(map.pageW, map.pageH));
						MapCanvas.Picture pic = new MapCanvas.Picture(map.pageW, map.pageH, scale);
						map.paint(pic);
						pic.dispose();
						ij.process.ColorProcessor cp = new ij.process.ColorProcessor(pic.image);
						if (pages == null) {
							pages = new ij.ImageStack(cp.getWidth(), cp.getHeight());
						}
						pages.addSlice(plane.label().isBlank() ? "Page " + (i + 1) : plane.label(), cp);
						continue;
					}
					if (s.format == 0 || s.format == 2) {
						if (pdf == null) {
							pdf = map.pdf(s.title);
						} else {
							pdf.nextPage();
						}
						map.print(pdf);
					}
					String number = String.format(Locale.ROOT, "_%03d", i + 1);
					if (s.format == 1 || s.format == 2) {
						Path svg = numbered(sibling(file, "svg"), number);
						map.write(new MapCanvas.Svg(map.canvasW(), map.canvasH()), svg);
						written.add(svg);
					}
					if (s.format == 3) {
						Path png = numbered(file, number);
						map.write(new MapCanvas.Picture(map.canvasW(), map.canvasH(), 300 / 72.0), png);
						written.add(png);
					}
				}
				if (pdf != null) {
					pdf.write(pdfFile);
					written.add(0, pdfFile);
				}
				if (pages != null) {
					preview[0] = new ImagePlus("Map series of " + imp.getTitle(), pages);
				}
			} catch (IOException | RuntimeException e) {
				error[0] = e.getMessage() == null ? e.toString() : e.getMessage();
			}
		});
		if (error[0] != null) {
			GeoAnalysis.info(shell, TITLE, "The map series could not be written: " + error[0]);
			return;
		}
		if (preview[0] != null) {
			preview[0].show();
			return;
		}
		if (s.open && !written.isEmpty()) {
			/* The PDF or the first file */
			Program.launch(written.get(0).toString());
		}
	}

	/* The file with a number before the extension (e.g., map_001.svg) */
	private static Path numbered(Path file, String number) {
		String n = file.getFileName().toString();
		int dot = n.lastIndexOf('.');
		return file.resolveSibling(dot < 0 ? n + number : n.substring(0, dot) + number + n.substring(dot));
	}

	private static Path sibling(Path file, String ext) {
		String n = file.getFileName().toString().replaceAll("\\.[A-Za-z0-9]+$", "");
		return file.resolveSibling(n + "." + ext);
	}

	private static String base(ImagePlus imp) {
		return imp.getTitle().replaceAll("\\.[A-Za-z0-9]+$", "");
	}

	private static String safe(String name) {
		String s = name.replaceAll("[\\\\/:*?\"<>|]+", "_").trim();
		return s.isEmpty() ? "map" : s;
	}

	/* ========================================================== the map */

	/* A legend entry: a vector layer (0 area, 1 line, 2 point) or a raster class */
	private record Entry(String label, Color color, int kind) {
	}

	/** The content and the layout of a map page. */
	private static final class Page {
		final ImagePlus imp;
		final Settings set;
		final Style st;
		final GeoReference g;
		final Rectangle src;
		double pageW, pageH, k;
		/* The map frame on the page and the scale (points per image pixel) */
		double mx, my, mw, mh, s;
		/* The panel beside the map (sidebar), the header and footer */
		double px, py, pw, ph;
		Compass compass;
		Legend legend;
		final List<Roi> rois = new ArrayList<>();
		final List<Entry> entries = new ArrayList<>();
		/* The raster legend: a ramp (colors, min, max) or classes (entries) */
		Color[] ramp;
		/* The calibration bar: a ramp or classes (with the range and the title of the raster legend) */
		Color[] calRamp;
		final List<Entry> calClasses = new ArrayList<>();
		/* The calibration bar in the map (x, y, w, h), else null */
		double[] calRect;
		/* The top of the free space of the sidebar below the legend */
		double sideFree;
		/* The logos (none: empty) */
		final List<java.awt.image.BufferedImage> logoImages = new ArrayList<>();
		/* The QR code (null without), the lines of the authors and of the affiliation (in the header) */
		QrCode qr;
		String[] authorLines = new String[0], affLines = new String[0];
		/* A page of a fixed width with the height fitted to the map (journal figures, a custom width) */
		boolean widthFitted;
		/* The small pages (journal figures, custom sizes): readable texts (k at least 0.9), smaller margins (mf) */
		boolean small;
		double mf = 1;
		/* Print: the bleed and the slug with the crop marks around the page (points) */
		double bleedPt, slugPt;
		double rampMin, rampMax;
		String rampTitle;
		final List<Entry> classes = new ArrayList<>();
		String attribution;
		String[] descLines = new String[0];
		/* The cards in the map (x, y, w, h): no grid labels there */
		final List<double[]> occupied = new ArrayList<>();
		/* The edited rectangles and the hidden elements; the elements of a preview (else null) */
		final Map<String, double[]> edits = new java.util.HashMap<>();
		final java.util.Set<String> hidden = new java.util.HashSet<>();
		Map<String, Element> elements;
		/* The overlays added in the preview (preview pixels: scale pixels per point) */
		final List<Roi> extras = new ArrayList<>();
		double extraScale = 1;
		/* The elements whose texts are text overlays (edited in the preview), the texts of the preview to become overlays */
		final java.util.Set<String> textOverlays = new java.util.HashSet<>();
		final List<Object[]> capturedTexts = new ArrayList<>();
		/* Of the last preview: the pixels per point and the natural rectangles of the elements */
		double previewScale;
		final Map<String, double[]> natural = new LinkedHashMap<>();
		/* A stack layout: the planes (null for a single map), the plane of a page of a series and its page number */
		MapStack stack;
		MapStack.Plane only;
		String pageNote;
		/* The map frame: fixed points (labels, gaps) and the content in image pixels (mw = vw * s + fw) */
		double fw, fh, vw, vh;
		/* The area for the map frame (points) */
		double areaW, areaH;
		/* Small multiples: the columns and rows */
		int cols = 1, rows = 1;

		private Page(ImagePlus imp, Settings set, Rectangle area, MapStack ms, MapStack.Plane plane) {
			this.imp = imp;
			this.set = set.forStack();
			this.st = style(set.style);
			this.g = GeoReference.of(imp);
			Rectangle a = area != null ? area : area(imp, set.area);
			MapStack.Options so = set.stack;
			if (so != null && so.layout() == MapStack.VOLUME) {
				/* The volume block ends at the cut row and column (its front faces) */
				int x1 = so.cutCol() >= a.x && so.cutCol() < a.x + a.width ? so.cutCol() : a.x + a.width - 1;
				int y1 = so.cutRow() >= a.y && so.cutRow() < a.y + a.height ? so.cutRow() : a.y + a.height - 1;
				a = new Rectangle(a.x, a.y, Math.max(1, x1 - a.x + 1), Math.max(1, y1 - a.y + 1));
			}
			this.src = a;
			if (so != null) {
				stack = ms != null ? ms : new MapStack(imp, so, src);
				only = plane;
				if (so.layout() == MapStack.MULTIPLES) {
					int n = Math.max(1, stack.planes.size());
					if (so.columns() > 0) {
						cols = Math.min(n, so.columns());
					} else {
						cols = (int) Math.max(1, Math.min(n, Math.round(Math.sqrt(n * 1.8 * src.height / src.width))));
						while (cols > 1 && (n + cols - 2) / (cols - 1) == (n + cols - 1) / cols) {
							cols--;
						}
					}
					rows = (n + cols - 1) / cols;
				}
			}
			compass = this.set.compass == 0 ? st.compass : Compass.values()[this.set.compass - 1];
			legend = this.set.legend == 0 ? st.legend : Legend.values()[this.set.legend - 1];
			if (!g.hasLonLat() && compass != Compass.NONE) {
				/* Without a coordinate system the north is unknown */
				compass = Compass.NONE;
			}
			if (plan() && (legend == Legend.CARD || legend == Legend.BOXED)) {
				/* Not over the maps */
				legend = Legend.BELOW;
			}
		}

		static Page of(ImagePlus imp, Settings set, Rectangle area) {
			return of(imp, set, area, null, null, null);
		}

		/** A page: of a stack layout with its planes (null: of the options), of a plane of a series with its page number. */
		static Page of(ImagePlus imp, Settings set, Rectangle area, MapStack ms, MapStack.Plane plane, String pageNote) {
			Page m = new Page(imp, set, area, ms, plane);
			m.pageNote = pageNote;
			m.collect();
			m.layout();
			Edits e = set.keep ? EDITS.get(imp) : null;
			if (e != null && Math.abs(e.pageW - m.pageW) < 0.5 && Math.abs(e.pageH - m.pageH) < 0.5) {
				if (e.layout.equals(layoutKey(set))) {
					/* The same layout: the moved, resized and hidden elements */
					m.edits.putAll(e.rects);
					m.hidden.addAll(e.hidden);
				}
				/* The added texts, arrows, shapes and plots (on the same page), with the edited texts of the title, credits and text box */
				m.extras.addAll(e.extras);
				for (Map.Entry<String, String> t : e.texts.entrySet()) {
					if (t.getValue().equals(optionText(set, t.getKey()))) {
						m.textOverlays.add(t.getKey());
					} else {
						/* Changed in the options: the new text instead of the edited one */
						m.extras.removeIf(r -> (TEXT_PREFIX + t.getKey()).equals(r.getName()));
					}
				}
				m.extraScale = e.scale;
			}
			return m;
		}

		/* The visible area, the whole image or the bounds of the selection (image pixels) */
		private static Rectangle area(ImagePlus imp, int area) {
			Rectangle whole = new Rectangle(0, 0, imp.getWidth(), imp.getHeight());
			if (area == 2 && imp.getRoi() != null && imp.getRoi().isArea()) {
				return imp.getRoi().getBounds().intersection(whole);
			}
			if (area == 0) {
				ImageCanvas c = imp.getCanvas();
				if (c != null && c.getSrcRect() != null) {
					Rectangle r = c.getSrcRect().intersection(whole);
					if (r.width > 1 && r.height > 1) {
						return r;
					}
				}
			}
			return whole;
		}

		/* The ROIs, the legend entries, the raster legend and the attribution */
		private void collect() {
			Map<String, Entry> layers = new LinkedHashMap<>();
			if (set.rois) {
				RoiManager rm = RoiManager.getInstance2();
				if (rm != null && rm.getCount() > 0) {
					List<Roi> all = new ArrayList<>(List.of(rm.getRoisAsArray()));
					/* Without the layers hidden in the Layers view */
					all.removeIf(r -> GeoLayersView.hidden(imp, r));
					for (Roi r : RoiGrid.onImage(all, imp)) {
						if (!(r instanceof TextRoi)) {
							rois.add(r);
							String layer = r.getProperty(GeoVectorLayer.LAYER);
							if (layer == null && r.getGroup() > 0) {
								layer = Roi.getGroupName(r.getGroup());
							}
							if (layer == null || layer.isBlank()) {
								layer = "ROIs";
							}
							layers.putIfAbsent(layer, new Entry(layer, tint(color(r)), kind(r)));
						}
					}
				}
			}
			Overlay ov = imp.getOverlay();
			if (set.overlay && ov != null && !imp.getHideOverlay()) {
				for (Roi r : ov.toArray()) {
					/* Image layers: drawn into the raster */
					if (!(r instanceof TextRoi) && !GeoImageLayers.isLayer(r)) {
						rois.add(r);
						String layer = r.getGroup() > 0 ? Roi.getGroupName(r.getGroup()) : null;
						if (layer != null && !layer.isBlank()) {
							layers.putIfAbsent(layer, new Entry(layer, tint(color(r)), kind(r)));
						}
					}
				}
			}
			entries.addAll(layers.values());
			if (stack != null) {
				stackLegend();
			} else if (imp.getBitDepth() != 24 && !imp.isComposite()) {
				ImageProcessor ip = crop();
				ip.setColorModel(imp.getProcessor().getColorModel());
				ip.setMinAndMax(imp.getProcessor().getMin(), imp.getProcessor().getMax());
				rasterLegend(ip, (int[]) ip.convertToColorProcessor().getPixels());
				if (set.calBar != 0) {
					/* An own calibration bar (or none): not in the legend */
					calRamp = set.calBar == 3 ? null : ramp;
					if (set.calBar != 3) {
						calClasses.addAll(classes);
					}
					ramp = null;
					classes.clear();
				}
			}
			for (String file : (set.logo == null ? "" : set.logo).split(";")) {
				java.awt.image.BufferedImage b = logo(file);
				if (b != null) {
					logoImages.add(b);
				}
			}
			qr = QrCode.of(set.print.qr());
			bleedPt = set.print.bleed() > 0 ? 3 * MM : 0;
			slugPt = set.print.bleed() == 2 ? 10 * MM : 0;
			attribution = attribution(imp);
			String desc = descriptionText();
			if (!desc.isBlank()) {
				descLines = new String[] { desc };
			}
		}

		/* The color ramp of a stack layout (the shared or displayed range of a single channel), not for a composite or RGB */
		private void stackLegend() {
			List<MapStack.Plane> all = stack.allPlanes();
			MapStack.Plane p = only != null ? only : all.isEmpty() ? null : all.get(0);
			int l = stack.o.layout();
			if (p == null || !stack.single(p) || l == MapStack.LAYERS || (only == null && stack.o.range() == 1)) {
				return;
			}
			for (MapStack.Plane q : all) {
				if (q.c() != p.c()) {
					/* Planes of different channels (lookup tables) */
					return;
				}
			}
			double[] r = stack.range(p, p.c());
			rampMin = r[0];
			rampMax = r[1];
			ramp = stack.ramp(p.c(), 64);
			rampTitle = imp.getCalibration().getValueUnit();
			if (rampTitle == null || rampTitle.isBlank() || "Gray Value".equals(rampTitle)) {
				rampTitle = imp.getNChannels() > 1 ? stack.channelName(p.c()) : base(imp);
			}
			if (set.calBar != 0) {
				calRamp = set.calBar == 3 ? null : ramp;
				ramp = null;
			}
		}

		/* A layout of several planes on the page (small multiples, horizontal layers, volume block) */
		boolean plan() {
			return stack != null && only == null;
		}

		/* The calibration bar, scale bar and north arrow in a row below the maps */
		boolean strip() {
			return plan() && !st.sidebar && stack.o.layout() != MapStack.LAYERS;
		}

		/* The fixed parts (points) and the content (image pixels) of the map frame */
		private void parts() {
			fw = fh = 0;
			vw = src.width;
			vh = src.height;
			if (!plan()) {
				return;
			}
			MapStack.Options o = stack.o;
			double w = src.width, h = src.height, cos = Math.cos(Math.PI / 6);
			switch (o.layout()) {
			case MapStack.MULTIPLES -> {
				double lab = cellLabel(), gap = 10 * k, left = o.coords() != 2 ? 14 * k : 0, bottom = o.coords() != 2 ? 13 * k : 0;
				double leftE = o.coords() == 1 ? left : 0, bottomE = o.coords() == 1 ? bottom : 0;
				fw = left + (cols - 1) * (gap + leftE);
				fh = rows * lab + (rows - 1) * (gap + bottomE) + bottom;
				vw = cols * w;
				vh = rows * h;
			}
			case MapStack.LAYERS -> {
				int nc = stack.columns.size(), nl = stack.columns.isEmpty() ? 1 : stack.columns.get(0).size();
				double planeH = (w + h) * 0.5;
				vw = nc * (w + h) * cos;
				vh = planeH + (nl - 1) * planeH * 0.62 + planeH * 0.035;
				fw = layerBarWidth() + (nc - 1) * 16 * k;
				fh = cellLabel() + 4 * k + (o.coords() != 2 ? 22 * k : 4 * k);
			}
			default -> {
				vw = (w + h) * cos;
				vh = (w + h) * 0.5 + volumeDepth();
				double lw = 0;
				for (MapStack.Plane p : stack.planes) {
					lw = Math.max(lw, MapCanvas.textWidth(p.label(), family(), false, labelSize()));
				}
				fw = lw + 10 * k + (o.coords() != 2 ? 40 * k : 0) + volumeLeft();
				fh = o.coords() != 2 ? 18 * k : 4 * k;
			}
			}
		}

		/* The height of the label above a map of the small multiples (and of the column titles) */
		double cellLabel() {
			return stack.o.labels() == 3 && stack.o.layout() == MapStack.MULTIPLES ? 0 : labelSize() * 1.2 + 5 * k;
		}

		double layerBarWidth() {
			return 100 * k;
		}

		/* The space left of the volume block (the coordinate of its west edge) */
		double volumeLeft() {
			return stack.o.coords() != 2 ? 50 * k : 0;
		}

		/* The depth of the volume block (image pixels) */
		double volumeDepth() {
			return 0.28 * (src.width + src.height) * stack.o.depth();
		}

		/* The pixels of the area (of the current slice) */
		private ImageProcessor crop() {
			ImageProcessor whole = imp.getProcessor();
			whole.setRoi(src);
			ImageProcessor ip = whole.crop();
			whole.resetRoi();
			if (imp.getRoi() != null) {
				whole.setRoi(imp.getRoi());
			}
			return ip;
		}

		/* The raster legend of a single band image: classes (few integer values) or a color ramp */
		private void rasterLegend(ImageProcessor crop, int[] rgb) {
			if (imp.getBitDepth() == 24 || imp.isComposite()) {
				return;
			}
			rampTitle = imp.getCalibration().getValueUnit();
			if (rampTitle == null || rampTitle.isBlank() || "Gray Value".equals(rampTitle)) {
				rampTitle = base(imp);
			}
			if (imp.getBitDepth() < 32) {
				TreeMap<Integer, Integer> first = new TreeMap<>();
				int n = crop.getPixelCount();
				for (int i = 0; i < n && first.size() <= 12; i++) {
					first.putIfAbsent(crop.get(i), i);
				}
				if (first.size() <= 12 && first.size() > 1) {
					for (Map.Entry<Integer, Integer> e : first.entrySet()) {
						Object nd = imp.getProperty(GdalImageJ.NODATA);
						if (nd != null && String.valueOf(e.getKey()).equals(String.valueOf(nd).replaceAll("\\.0+$", ""))) {
							continue;
						}
						classes.add(new Entry(String.valueOf(e.getKey()), new Color(rgb[e.getValue()]), 0));
					}
					return;
				}
			}
			ImageProcessor ip = imp.getProcessor();
			rampMin = ip.getMin();
			rampMax = ip.getMax();
			int n = 64;
			ImageProcessor r = ip.createProcessor(n, 1);
			for (int i = 0; i < n; i++) {
				r.putPixelValue(i, 0, rampMin + (rampMax - rampMin) * i / (n - 1));
			}
			r.setColorModel(ip.getColorModel());
			r.setMinAndMax(rampMin, rampMax);
			ColorProcessor c = r.convertToColorProcessor();
			ramp = new Color[n];
			for (int i = 0; i < n; i++) {
				ramp[i] = new Color(c.get(i, 0) & 0xffffff);
			}
		}

		/* ---------------------------------------------------------- layout */

		private void layout() {
			k = 1;
			parts();
			double aspect = (vw + fw / 0.8) / (vh + fh / 0.8);
			boolean landscape = set.orientation == 1 || (set.orientation == 0 && aspect >= 1);
			int pg = set.page;
			double cw = set.print.width() * MM, ch = set.print.height() * MM;
			double fixedW = pg == JOURNAL_SINGLE || pg == JOURNAL_DOUBLE ? PAGE_SIZES[pg][0] : pg == CUSTOM_PAGE && cw > 0 && ch <= 0 ? cw : 0;
			widthFitted = fixedW > 0;
			small = pg == JOURNAL_SINGLE || pg == JOURNAL_DOUBLE || pg == CUSTOM_PAGE;
			if (pg == FIT_PAGE) {
				/* The page with the proportions of the map: the reserved space measured with a first layout */
				pageW = landscape ? 800 : 600;
				pageH = landscape ? 600 : 800;
				place();
				/* The page without its free space: the area of the map with the proportions of the content */
				double reservedH = pageH - areaH, reservedW = pageW - areaW;
				if (landscape) {
					pageH = (areaW - fw) / vw * vh + fh + reservedH;
				} else {
					pageW = (areaH - fh) / vh * vw + fw + reservedW;
				}
			} else if (widthFitted) {
				/* The width of a column: the height of the map with the reserved space measured with a first layout (journal figures: up to 247 mm) */
				pageW = Math.min(fixedW, 14400);
				pageH = pageW * 0.75;
				place();
				double reservedH = pageH - areaH;
				pageH = Math.max(72, Math.min((areaW - fw) / vw * vh + fh + reservedH, pg == CUSTOM_PAGE ? 14400 : 247 * MM));
			} else if (pg == CUSTOM_PAGE) {
				/* Width x height as given (PDF pages up to 200 inches); without a size: A4 */
				pageW = cw > 0 ? Math.min(cw, 14400) : PAGE_SIZES[0][0];
				pageH = ch > 0 ? Math.min(ch, 14400) : PAGE_SIZES[0][1];
			} else if (pg == SLIDE_WIDE || pg == SLIDE || pg == SQUARE) {
				pageW = PAGE_SIZES[pg][0];
				pageH = PAGE_SIZES[pg][1];
			} else {
				double[] p = PAGE_SIZES[pg];
				pageW = landscape ? p[1] : p[0];
				pageH = landscape ? p[0] : p[1];
			}
			place();
			/* Again with the width of the map (the rows of a legend below the map) */
			place();
		}

		/* The places of the map, the header, the panel and the footer */
		private void place() {
			double ref = widthFitted ? pageW : Math.min(pageW, pageH);
			k = small ? Math.max(ref / 595.0, 0.9) : ref / 595.0;
			mf = small ? Math.min(1, ref / (595.0 * 0.9)) : 1;
			double margin = margin();
			double top = margin, bottom = pageH - margin, left = margin, right = pageW - margin;
			/* The header with title, authors, affiliation and description (not in the panel styles, not without texts), left of the logos */
			if (!st.sidebar && !st.minimal && hasHeader()) {
				double tw = (right - left - (logoImages.isEmpty() || st.classic ? 0 : logosSize()[0] + 10 * k)) * (st.classic ? 0.8 : 1);
				descLines = wrap(set.description, family(), false, descSize(), tw);
				authorLines = wrap(set.print.authors(), family(), false, authorSize(), tw);
				affLines = wrap(set.print.affiliation(), family(), false, descSize(), tw);
				top += titleSize() * 1.05;
				if (authorLines.length + affLines.length > 0) {
					top += authorLines.length * authorSize() * 1.35 + affLines.length * descSize() * 1.35 + 2 * k;
				}
				if (descLines.length > 0) {
					top += descLines.length * descSize() * 1.35 + 2 * k;
				}
				top += 12 * k;
			}
			/* The footer: the credits and the elements below the map (see below()) */
			if (st.minimal) {
				descLines = wrap(descriptionText(), family(), false, descSize(), (right - left) * 0.6);
			}
			/* The logos at the top: the space below them (the styles without header) */
			double logoBottom = logoImages.isEmpty() ? 0 : (st.classic ? 34 : 28) * k * mf * 0.6 + logosSize()[1] + 10 * k;
			if (st.minimal) {
				top = Math.max(top, logoBottom);
			}
			double credits = creditLines(creditWidth(right - left)).size() * creditSize() * 1.4;
			if (qr != null && !st.sidebar) {
				/* The QR code beside the credits */
				credits = Math.max(credits, qrSize() + 4 * k);
			}
			double footer = credits + below(mw > 0 ? mw : right - left);
			bottom -= footer;
			/* The panel beside the map */
			boolean panel = st.sidebar || legend == Legend.PANEL;
			if (panel) {
				pw = Math.max(150 * k, Math.min(260 * k, (right - left) * 0.3));
				px = right - pw;
				py = margin;
				ph = pageH - 2 * margin - (st.sidebar ? 0 : footer);
				right = px - 14 * k;
				if (!st.sidebar) {
					/* Only the legend: below the header */
					py = top;
					ph = bottom - top;
				} else if (logoBottom > py) {
					/* The sidebar below the logos */
					ph -= logoBottom - py;
					py = logoBottom;
				}
			}
			/* The neat line and the grid labels outside of the map (classic) */
			double out = frameOut();
			top += out;
			left += out;
			right -= out;
			double aw = right - left, ah = bottom - top;
			areaW = aw;
			areaH = ah;
			parts();
			s = Math.max(1e-6, Math.min((aw - fw) / vw, (ah - fh) / vh));
			mw = vw * s + fw;
			mh = vh * s + fh;
			mx = left + (aw - mw) / 2;
			my = top + (ah - mh) / 2;
			if (!panel || !st.sidebar) {
				/* The map at the top of the free area when the page is higher */
				my = top + Math.min((ah - mh) / 2, 0);
				if (ah - mh > 0) {
					my = top + (ah - mh) * (st.classic ? 0.5 : 0.0);
				}
			}
		}

		/* A header (title, authors, affiliation or description): not without any of them (e.g. a journal figure) */
		boolean hasHeader() {
			for (String t : new String[] { set.title, set.description, set.print.authors(), set.print.affiliation() }) {
				if (t != null && !t.isBlank()) {
					return true;
				}
			}
			return false;
		}

		/* The margin of the page */
		double margin() {
			return (st.classic ? 34 : st.minimal ? 30 : 28) * k * mf;
		}

		double authorSize() {
			return descSize() * 1.15;
		}

		/* The description; in the styles without header (sidebar, minimal) after the authors and the affiliation */
		String descriptionText() {
			String d = set.description == null ? "" : set.description.trim();
			if (!st.sidebar && !st.minimal) {
				return d;
			}
			List<String> parts = new ArrayList<>();
			for (String t : new String[] { set.print.authors(), set.print.affiliation(), d }) {
				if (t != null && !t.isBlank()) {
					parts.add(t.trim());
				}
			}
			return String.join("\n", parts);
		}

		/* The width of the credits beside the QR code (centered in the classic styles: on both sides) */
		double creditWidth(double width) {
			return qr == null ? width : width - (st.classic && !st.sidebar ? 2 : 1) * (qrSize() + 10 * k);
		}

		/* The side of the QR code with its light margin (about 2 cm on A4, 8 cm on A0) */
		double qrSize() {
			return 56 * k;
		}

		/* The width of the logos side by side, their height */
		double[] logosSize() {
			double h = Math.max(titleSize() * 1.5, 30 * k), gap = 8 * k, sum = 0;
			for (java.awt.image.BufferedImage b : logoImages) {
				sum += h * b.getWidth() / b.getHeight();
			}
			int n = logoImages.size();
			double maxW = n == 1 ? Math.min(150 * k, pageW * 0.25) : Math.min(150 * k * n, pageW * 0.45);
			double f = sum + gap * (n - 1) > maxW ? Math.max(0.05, (maxW - gap * (n - 1)) / sum) : 1;
			return new double[] { sum * f + gap * (n - 1), h * f };
		}

		/* The space of the classic frame outside of the map */
		double frameOut() {
			return st.classic ? (set.grid > 0 ? 20 : 7) * k : 0;
		}

		/* The height of the title and description below the map (minimal) */
		double minimalText() {
			boolean title = set.title != null && !set.title.isBlank();
			return st.minimal && (title || descLines.length > 0) ? 12 * k + (title ? titleSize() * 0.75 : 0) + descLines.length * descSize() * 1.35 : 0;
		}

		boolean classicScale() {
			return st.classic && !st.sidebar && (set.scaleBar || set.scaleText) && !plan();
		}

		/* The height of the elements below the map: the frame, the scale (classic), the title (minimal), the legend */
		double below(double width) {
			double h = frameOut() + (classicScale() ? 40 * k : 0) + minimalText() + 6 * k + (strip() ? 42 * k : 0);
			if (legend == Legend.BELOW && hasLegend()) {
				h += 10 * k + belowLegendHeight(width);
			}
			return h;
		}

		/* The color of a vector layer in the style (gray in the monochrome style) */
		Color tint(Color c) {
			return st.mono ? MapEffects.gray(c) : c;
		}

		Family family() {
			return st.serif ? Family.SERIF : Family.SANS;
		}

		double titleSize() {
			return (st.classic ? 22 : st.minimal ? 15 : 20) * k;
		}

		double descSize() {
			return (st.classic ? 10.5 : 9.5) * k;
		}

		double labelSize() {
			return 6.8 * k;
		}

		double creditSize() {
			return 6.6 * k;
		}

		double legendSize() {
			return 8 * k;
		}

		/* ---------------------------------------------------------- drawing */

		/* The page as image: the elements (title, legend, ...) as overlay images to move and resize */
		ImagePlus preview() throws IOException {
			double scale = Math.min(2.0, 1600 / Math.max(pageW, pageH));
			MapCanvas.Picture p = new MapCanvas.Picture(pageW, pageH, scale);
			elements = new LinkedHashMap<>();
			try {
				paint(p);
			} finally {
				p.dispose();
			}
			Overlay ov = new Overlay();
			natural.clear();
			for (Map.Entry<String, Element> e : elements.entrySet()) {
				Element el = e.getValue();
				double[] r = el.natural, t = el.target;
				if (el.draw == null) {
					/* Hidden: its rectangle to show it again */
					natural.put(e.getKey(), t);
					continue;
				}
				int x = (int) Math.round(t[0] * scale), y = (int) Math.round(t[1] * scale);
				int w = (int) Math.max(1, Math.round(t[2] * scale)), h = (int) Math.max(1, Math.round(t[3] * scale));
				double X = x / scale, Y = y / scale, W = w / scale, H = h / scale;
				MapCanvas.Picture q = new MapCanvas.Picture(W, H, scale, true, X, Y);
				double sx = W / r[2], sy = H / r[3];
				q.pushTransform(sx, sy, X - sx * r[0], Y - sy * r[1]);
				el.draw.accept(q);
				q.popTransform();
				q.dispose();
				ij.gui.ImageRoi roi = new ij.gui.ImageRoi(x, y, q.image);
				roi.setName(e.getKey());
				ov.add(roi);
				natural.put(e.getKey(), r);
			}
			elements = null;
			for (Roi r : extras) {
				Roi copy = copy(r);
				if (Math.abs(extraScale - scale) > 1e-9) {
					/* Another scale: only moved (should not happen for the same page) */
					java.awt.geom.Rectangle2D b = copy.getFloatBounds();
					copy.setLocation(b.getX() * scale / extraScale, b.getY() * scale / extraScale);
				}
				ov.add(copy);
			}
			for (Object[] t : capturedTexts) {
				ov.add(textOverlay((String) t[0], (MapCanvas.Text) t[1], scale));
			}
			capturedTexts.clear();
			previewScale = scale;
			ImagePlus out = new ImagePlus("Map layout of " + imp.getTitle(), p.image);
			out.setOverlay(ov);
			return out;
		}

		void write(MapCanvas c, Path file) throws IOException {
			print(c);
			c.write(file);
		}

		/* The size of a file: the page with the bleed and the slug of the crop marks */
		double canvasW() {
			return pageW + 2 * (bleedPt + slugPt);
		}

		double canvasH() {
			return pageH + 2 * (bleedPt + slugPt);
		}

		/* A PDF of the page (with the trim and bleed boxes for a print shop) */
		MapCanvas.Pdf pdf(String title) {
			MapCanvas.Pdf pdf = new MapCanvas.Pdf(canvasW(), canvasH(), title);
			if (bleedPt > 0) {
				pdf.boxes(bleedPt + slugPt, bleedPt, pageW, pageH);
			}
			return pdf;
		}

		/* The page of a file: inside the bleed and the slug, with the crop marks */
		void print(MapCanvas c) throws IOException {
			double o = bleedPt + slugPt;
			if (o == 0) {
				paint(c);
				return;
			}
			c.pushTransform(1, 1, o, o);
			paint(c);
			c.popTransform();
			if (slugPt > 0) {
				/* The crop marks at the corners of the page, outside of the bleed */
				Shape marks = new Shape();
				double from = bleedPt, len = 5 * MM;
				for (double x : new double[] { o, o + pageW }) {
					marks.moveTo(x, o - from - len).lineTo(x, o - from);
					marks.moveTo(x, o + pageH + from).lineTo(x, o + pageH + from + len);
				}
				for (double y : new double[] { o, o + pageH }) {
					marks.moveTo(o - from - len, y).lineTo(o - from, y);
					marks.moveTo(o + pageW + from, y).lineTo(o + pageW + from + len, y);
				}
				c.draw(marks, Paint.stroke(Color.BLACK, 0.25, 1));
			}
		}

		/*
		 * The page on sheets of an office printer (sheetW x sheetH points, upright or
		 * turned: the fewer sheets) in a PDF: 10 mm margins, 10 mm overlaps. Each sheet
		 * (not in the first column or row) is cut at the marks on its left and top and
		 * glued onto the overlap of its neighbor.
		 */
		void tiles(Path file, double sheetW, double sheetH, String title) throws IOException {
			double margin = 10 * MM, overlap = 10 * MM;
			int cols = 0, rows = 0;
			double sw = sheetW, sh = sheetH;
			for (int turn = 0; turn < 2; turn++) {
				double w = turn == 0 ? sheetW : sheetH, h = turn == 0 ? sheetH : sheetW;
				int nc = Math.max(1, (int) Math.ceil((pageW - overlap) / (w - 2 * margin - overlap) - 1e-9));
				int nr = Math.max(1, (int) Math.ceil((pageH - overlap) / (h - 2 * margin - overlap) - 1e-9));
				if (turn == 0 || nc * nr < cols * rows) {
					cols = nc;
					rows = nr;
					sw = w;
					sh = h;
				}
			}
			double tw = sw - 2 * margin, th = sh - 2 * margin;
			String name = title == null || title.isBlank() ? "Map" : title;
			MapCanvas.Pdf pdf = new MapCanvas.Pdf(sw, sh, name + " (tiles)");
			Color gray = new Color(0x70, 0x70, 0x70);
			double tick0 = 2 * MM, tick1 = 8 * MM;
			for (int r = 0; r < rows; r++) {
				for (int col = 0; col < cols; col++) {
					if (r > 0 || col > 0) {
						pdf.nextPage();
					}
					double x0 = col * (tw - overlap), y0 = r * (th - overlap);
					pdf.pushClip(margin, margin, tw, th);
					pdf.pushTransform(1, 1, margin - x0, margin - y0);
					paint(pdf);
					pdf.popTransform();
					pdf.popClip();
					/* The edges of the part (cut the white margins of the outer sheets) and the cut lines of the overlaps */
					Shape edge = new Shape(), cut = new Shape();
					for (double x : new double[] { margin, margin + tw }) {
						edge.moveTo(x, tick0).lineTo(x, tick1).moveTo(x, sh - tick1).lineTo(x, sh - tick0);
					}
					for (double y : new double[] { margin, margin + th }) {
						edge.moveTo(tick0, y).lineTo(tick1, y).moveTo(sw - tick1, y).lineTo(sw - tick0, y);
					}
					if (col > 0) {
						cut.moveTo(margin + overlap, tick0).lineTo(margin + overlap, tick1).moveTo(margin + overlap, sh - tick1).lineTo(margin + overlap, sh - tick0);
					}
					if (r > 0) {
						cut.moveTo(tick0, margin + overlap).lineTo(tick1, margin + overlap).moveTo(sw - tick1, margin + overlap).lineTo(sw - tick0, margin + overlap);
					}
					pdf.draw(edge, Paint.stroke(gray, 0.3, 1));
					pdf.draw(cut, Paint.stroke(Color.BLACK, 0.6, 1).dashed(2, 1.5));
					String label = name + "  \u00b7  row " + (r + 1) + " of " + rows + ", column " + (col + 1) + " of " + cols
							+ (r > 0 || col > 0 ? "  \u00b7  cut at the dashed marks (left, top), glue onto the 10 mm overlap of the neighbor" : "");
					pdf.text(label, margin + 3 * MM, margin - 3 * MM, Family.SANS, false, false, 7, Anchor.START, gray, 1, 0);
				}
			}
			pdf.write(file);
		}

		private void paint(MapCanvas c) throws IOException {
			/* The background also in the bleed (a page for a print shop) */
			double b = bleedPt;
			c.draw(new Shape().rect(-b, -b, pageW + 2 * b, pageH + 2 * b), Paint.fill(st.page, 1));
			paper(c);
			if (st.sidebar && st.sidebarBg != null) {
				c.draw(new Shape().rect(px - 10 * k, -b, pageW - px + 10 * k + b, pageH + 2 * b), Paint.fill(st.sidebarBg, 1));
			}
			if (plan()) {
				switch (stack.o.layout()) {
				case MapStack.MULTIPLES -> multiples(c);
				case MapStack.LAYERS -> layers(c);
				default -> volume(c);
				}
			} else {
				raster(c);
				c.pushClip(mx, my, mw, mh);
				vectors(c);
				labels(c);
				if (set.grid > 0) {
					grid(c, false);
				}
				c.popClip();
				frame(c);
			}
			occupied.clear();
			header(c);
			if (st.sidebar) {
				sidebar(c);
			} else {
				if (legend == Legend.PANEL) {
					element(c, LEGEND, cc -> legendPanel(cc, px, py, pw));
				}
				if (!plan()) {
					mapElements(c);
				}
			}
			extras(c);
			if (set.grid > 0) {
				/* The labels not under the cards of the map */
				grid(c, true);
			}
			footer(c);
			qrCode(c);
			if (elements == null) {
				/* On top: the overlays added in the preview (in a preview they are overlays again) */
				added(c);
			}
		}

		/* The raster: the area as RGB (the display range and the lookup table), no data transparent */
		private void raster(MapCanvas c) throws IOException {
			if (only != null) {
				/* A page of a map series */
				Pix p = pixels(stack.rgb(only), stack.alpha(only), mw, 0);
				c.image(p.argb, p.w, p.h, mx, my, mw, mh, !stack.single(only) || p.resized || st.tone != MapEffects.Tone.NONE);
				return;
			}
			ImageProcessor ip;
			ColorProcessor rgb;
			boolean smooth = imp.getBitDepth() == 24 || imp.isComposite();
			if (imp.isComposite()) {
				ImagePlus flat;
				boolean hidden = imp.getHideOverlay();
				imp.setHideOverlay(true);
				try {
					flat = imp.flatten();
				} finally {
					imp.setHideOverlay(hidden);
				}
				ip = flat.getProcessor();
				ip.setRoi(src);
				rgb = (ColorProcessor) ip.crop();
				ip = rgb;
			} else {
				ImageProcessor whole = imp.getProcessor();
				ip = crop();
				if (ip instanceof ColorProcessor cp) {
					rgb = cp;
				} else {
					ip.setColorModel(whole.getColorModel());
					ip.setMinAndMax(whole.getMin(), whole.getMax());
					rgb = ip.convertToColorProcessor();
				}
			}
			int w = rgb.getWidth(), h = rgb.getHeight();
			int[] px = (int[]) rgb.getPixels();
			/* The image layers over the image (a multiply layer is already composed for the display) */
			if (!imp.getHideOverlay()) {
				List<ij.gui.ImageRoi> images = GeoImageLayers.layers(imp);
				if (!images.isEmpty()) {
					px = px.clone();
					for (ij.gui.ImageRoi ir : images) {
						double op = ir.getOpacity();
						ImageProcessor lp = ir.getProcessor();
						if (op <= 0 || lp.getWidth() != imp.getWidth() || lp.getHeight() != imp.getHeight()) {
							continue;
						}
						int[] lpx = (int[]) (lp instanceof ColorProcessor ? lp : lp.convertToColorProcessor()).getPixels();
						int iw = imp.getWidth();
						for (int y = 0; y < h; y++) {
							for (int x = 0; x < w; x++) {
								int s0 = lpx[(src.y + y) * iw + src.x + x], i = y * w + x;
								double a = (s0 >>> 24) / 255.0 * op;
								if (a > 0) {
									int b = px[i];
									px[i] = 0xff000000 | blend((b >> 16) & 255, (s0 >> 16) & 255, a) << 16 | blend((b >> 8) & 255, (s0 >> 8) & 255, a) << 8 | blend(b & 255, s0 & 255, a);
								}
							}
						}
					}
					rgb = new ColorProcessor(w, h, px);
				}
			}
			/* No data: NaN or the no data value */
			byte[] alpha = new byte[w * h];
			java.util.Arrays.fill(alpha, (byte) 255);
			Object ndv = imp.getProperty(GdalImageJ.NODATA);
			double nd = Double.NaN;
			if (ndv != null) {
				try {
					nd = Double.parseDouble(String.valueOf(ndv));
				} catch (NumberFormatException e) {
					nd = Double.NaN;
				}
			}
			boolean anyTransparent = false;
			if (!(ip instanceof ColorProcessor)) {
				for (int i = 0; i < w * h; i++) {
					float v = ip.getf(i);
					if (Float.isNaN(v) || (!Double.isNaN(nd) && v == nd)) {
						alpha[i] = 0;
						anyTransparent = true;
					}
				}
			}
			Pix p = pixels(rgb, anyTransparent ? alpha : null, mw, 0);
			c.image(p.argb, p.w, p.h, mx, my, mw, mh, smooth || p.resized || st.tone != MapEffects.Tone.NONE);
		}

		/* The ARGB pixels of a raster and their size */
		private record Pix(int[] argb, int w, int h, boolean resized) {
		}

		/*
		 * The pixels of the resolution for a width (points; fewer for a large area) and at most cap pixels
		 * (0: no cap), no data transparent (alpha null: opaque), with the tone of the style
		 */
		private Pix pixels(ColorProcessor rgb, byte[] alpha, double widthPoints, int cap) {
			int w = rgb.getWidth(), h = rgb.getHeight();
			double f = 1;
			if (set.resolution < 3) {
				double dpi = set.resolution == 0 ? 150 : set.resolution == 1 ? 300 : 600;
				f = Math.min(f, widthPoints / 72 * dpi / w);
			}
			if (cap > 0) {
				f = Math.min(f, cap / (double) Math.max(w, h));
			}
			int tw = w, th = h;
			if (f < 1) {
				tw = (int) Math.max(1, Math.round(w * f));
				th = (int) Math.max(1, Math.round(h * f));
			}
			int[] px;
			if (tw != w || th != h) {
				rgb.setInterpolationMethod(ImageProcessor.BILINEAR);
				px = (int[]) rgb.resize(tw, th, true).getPixels();
				if (alpha != null) {
					ByteProcessor a = new ByteProcessor(w, h, alpha);
					a.setInterpolationMethod(ImageProcessor.NONE);
					alpha = (byte[]) a.resize(tw, th).getPixels();
				}
			} else {
				px = ((int[]) rgb.getPixels()).clone();
			}
			for (int i = 0; i < px.length; i++) {
				px[i] = (px[i] & 0xffffff) | ((alpha != null ? alpha[i] & 0xff : 255) << 24);
			}
			/* The tone of the style (sepia, gray, watercolor, blueprint) */
			if (st.tone != MapEffects.Tone.NONE) {
				MapEffects.tone(px, tw, th, st.tone);
			}
			return new Pix(px, tw, th, tw != w);
		}

		/* ---------------------------------------------------------- stack layouts */

		/* Small multiples: a grid of maps (one per plane) with their labels and coordinates */
		private void multiples(MapCanvas c) throws IOException {
			MapStack.Options o = stack.o;
			List<MapStack.Plane> ps = stack.planes;
			double lab = cellLabel(), gap = 10 * k, left = o.coords() != 2 ? 14 * k : 0, bottom = o.coords() != 2 ? 13 * k : 0;
			double leftE = o.coords() == 1 ? left : 0, bottomE = o.coords() == 1 ? bottom : 0;
			double cw = src.width * s, ch = src.height * s;
			double x0 = mx, y0 = my, w0 = mw, h0 = mh;
			try {
				for (int i = 0; i < ps.size(); i++) {
					int col = i % cols, row = i / cols;
					double x = x0 + left + col * (cw + gap + leftE), y = y0 + lab + row * (lab + ch + gap + bottomE);
					MapStack.Plane p = ps.get(i);
					Pix px = pixels(stack.rgb(p), stack.alpha(p), cw, 0);
					c.image(px.argb, px.w, px.h, x, y, cw, ch, !stack.single(p) || px.resized || st.tone != MapEffects.Tone.NONE);
					/* The vectors in the map */
					mx = x;
					my = y;
					mw = cw;
					mh = ch;
					c.pushClip(x, y, cw, ch);
					vectors(c);
					c.popClip();
					c.draw(new Shape().rect(x, y, cw, ch), Paint.stroke(st.frame, Math.max(0.5, st.frameWidth) * k, 1));
					if (lab > 0 && !p.label().isBlank()) {
						double size = labelSize() * 1.2;
						c.text(fit(p.label(), family(), size, cw), x, y - 4 * k, family(), true, false, size, Anchor.START, st.ink, 1, 0);
					}
					boolean lowest = i + cols >= ps.size();
					if (o.coords() == 1 || (o.coords() == 0 && lowest)) {
						ticks(c, x, y + ch, cw, true);
					}
					if (o.coords() == 1 || (o.coords() == 0 && col == 0)) {
						ticks(c, x, y, ch, false);
					}
				}
			} finally {
				mx = x0;
				my = y0;
				mw = w0;
				mh = h0;
			}
		}

		/* The ticks and labels of the map coordinates below (bottom) or left of a map of the area */
		private void ticks(MapCanvas c, double x, double y, double len, boolean bottom) {
			double v0, v1;
			if (bottom) {
				double py = src.y + src.height;
				v0 = g.map(src.x, py)[0];
				v1 = g.map(src.x + src.width, py)[0];
			} else {
				v0 = g.map(src.x, src.y)[1];
				v1 = g.map(src.x, src.y + src.height)[1];
			}
			if (!(Math.abs(v1 - v0) > 0)) {
				return;
			}
			double size = labelSize() * 0.9, t = 2.5 * k;
			int n = (int) Math.max(1, Math.min(4, len / (bottom ? 75 * k : 50 * k)));
			double step = GeoCanvas.nice(Math.abs(v1 - v0) / n);
			double lo = Math.min(v0, v1), hi = Math.max(v0, v1);
			Paint line = Paint.stroke(st.ink, 0.5 * k, 0.8);
			for (long i = (long) Math.ceil(lo / step - 1e-9); i * step <= hi + step * 1e-9; i++) {
				double v = i * step, f = (v - v0) / (v1 - v0);
				if (f < 0.08 || f > 0.92) {
					/* Not at the corners (the labels of the neighbors) */
					continue;
				}
				String label = coordLabel(v, step, bottom);
				if (bottom) {
					double xx = x + f * len;
					c.draw(new Shape().moveTo(xx, y).lineTo(xx, y + t), line);
					c.text(label, xx, y + t + size, family(), false, false, size, Anchor.MIDDLE, st.muted, 1, 0);
				} else {
					double yy = y + f * len;
					c.draw(new Shape().moveTo(x, yy).lineTo(x - t, yy), line);
					c.text(label, x - t - size * 0.3, yy, family(), false, false, size, Anchor.MIDDLE, st.muted, 1, -90);
				}
			}
		}

		/* A coordinate: degrees with the hemisphere (geographic) or the map units (with spaces) */
		private String coordLabel(double v, double step, boolean east) {
			if (g.geographic) {
				return GeoCanvas.degreeLabel(v, step, east ? "E" : "N", east ? "W" : "S");
			}
			return step >= 1 ? group(Math.round(v)) : GeoCanvas.number(v, step);
		}

		/* The coordinate of an edge of the area (map units or degrees with E/N) */
		private String cornerLabel(double px, double py, boolean east, boolean north) {
			double[] a = g.map(src.x, src.y), b = g.map(src.x + src.width, src.y + src.height), m = g.map(px, py);
			String out = "";
			if (east) {
				double step = GeoCanvas.nice(Math.abs(b[0] - a[0]) / 50);
				out = coordLabel(m[0], step, true) + (g.geographic ? "" : " E");
			}
			if (north) {
				double step = GeoCanvas.nice(Math.abs(b[1] - a[1]) / 50);
				out += (out.isEmpty() ? "" : " \u00b7 ") + coordLabel(m[1], step, false) + (g.geographic ? "" : " N");
			}
			return out;
		}

		/* The calibration bar, the scale bar and the north arrow in a row below the maps */
		private void strip(MapCanvas c, double y0) {
			double y = y0 + 8 * k;
			if (calRamp != null || !calClasses.isEmpty()) {
				element(c, CALBAR, cc -> calibrationBar(cc, mx, y, st.ink));
			}
			if (set.scaleBar || set.scaleText) {
				element(c, SCALE, cc -> scaleBar(cc, mx + mw / 2, y + 4 * k, Math.min(mw * 0.3, 170 * k), Anchor.MIDDLE, st.ink, false));
			}
			if (compass != Compass.NONE) {
				double r = 13 * k;
				element(c, NORTH, cc -> compass(cc, mx + mw - r - 4 * k, y + r + 4 * k, r));
			}
		}

		/* Horizontal layers: tilted maps (up to 3 layers) in up to 3 columns, a color bar per layer */
		private void layers(MapCanvas c) throws IOException {
			MapStack.Options o = stack.o;
			int nc = stack.columns.size();
			if (nc == 0) {
				return;
			}
			int nl = stack.columns.get(0).size();
			double w = src.width, h = src.height, a = Math.cos(Math.PI / 6) * s, b = 0.5 * s;
			double planeW = (w + h) * a, planeH = (w + h) * b, step = planeH * 0.62, slab = planeH * 0.035;
			double barW = layerBarWidth(), top = my + cellLabel() + 4 * k, size = labelSize();
			Color edge = st.page.getRed() < 100 ? new Color(0x8b949e) : new Color(0x57606a);
			for (int j = 0; j < nc; j++) {
				double ox = mx + barW + j * (planeW + 16 * k);
				c.text(fit(stack.columnNames.get(j), family(), size * 1.2, planeW), ox + planeW / 2, my + size * 1.2, family(), true, false, size * 1.2,
						Anchor.MIDDLE, st.ink, 1, 0);
				for (int i = nl - 1; i >= 0; i--) {
					double ex = ox + h * a, fy = top + i * step;
					double[] p0 = { ex, fy }, p1 = { ex + w * a, fy + w * b }, p2 = { ex + w * a - h * a, fy + w * b + h * b }, p3 = { ex - h * a, fy + h * b };
					/* The edges of the slab */
					c.draw(new Shape().moveTo(p3[0], p3[1]).lineTo(p2[0], p2[1]).lineTo(p2[0], p2[1] + slab).lineTo(p3[0], p3[1] + slab).close(),
							Paint.fill(edge, 0.9));
					c.draw(new Shape().moveTo(p2[0], p2[1]).lineTo(p1[0], p1[1]).lineTo(p1[0], p1[1] + slab).lineTo(p2[0], p2[1] + slab).close(),
							Paint.fill(edge.darker(), 0.9));
					MapStack.Plane p = stack.columns.get(j).get(i);
					Pix px = pixels(stack.rgb(p), stack.alpha(p), w * a * 1.15, 1200);
					c.image(px.argb, px.w, px.h, w * a, w * b, -h * a, h * b, ex, fy, 1, true);
					c.draw(new Shape().moveTo(p0[0], p0[1]).lineTo(p1[0], p1[1]).lineTo(p2[0], p2[1]).lineTo(p3[0], p3[1]).close(),
							Paint.stroke(edge, 0.5 * k, 1));
				}
				if (o.coords() == 1 || (o.coords() == 0 && j == 0)) {
					/* The corners of the area below the bottom corner of the lowest layer */
					double bx = ox + w * a, by = top + (nl - 1) * step + planeH + slab + size + 3 * k, cs = size * 0.85;
					c.text("NW " + cornerLabel(src.x, src.y, true, true), bx, by, family(), false, false, cs, Anchor.MIDDLE, st.muted, 1, 0);
					c.text("SE " + cornerLabel(src.x + src.width, src.y + src.height, true, true), bx, by + cs * 1.3, family(), false, false, cs,
							Anchor.MIDDLE, st.muted, 1, 0);
				}
			}
			/* The names and color bars of the layers (of the first column) */
			for (int i = 0; i < nl; i++) {
				double cy = top + i * step + planeH / 2;
				MapStack.Plane p = stack.columns.get(0).get(i);
				String name = i < stack.layerNames.size() ? stack.layerNames.get(i) : "";
				double bw = barW - 18 * k;
				c.text(fit(name, family(), size, bw), mx, cy - 6 * k, family(), true, false, size, Anchor.START, st.ink, 1, 0);
				if (stack.single(p)) {
					Color[] r = stack.ramp(p.c(), 32);
					double bh = 6 * k;
					for (int q = 0; q < r.length; q++) {
						double x0 = mx + bw * q / r.length, x1 = mx + bw * (q + 1) / r.length + 0.3;
						c.draw(new Shape().rect(x0, cy - 2 * k, x1 - x0, bh), Paint.fill(r[q], 1));
					}
					c.draw(new Shape().rect(mx, cy - 2 * k, bw, bh), Paint.stroke(st.ink, 0.4 * k, 0.6));
					double[] range = stack.range(p, p.c());
					double st2 = GeoCanvas.nice(Math.abs(range[1] - range[0]) / 20);
					range = new double[] { Math.abs(range[0]) < st2 * 1e-6 ? 0 : range[0], Math.abs(range[1]) < st2 * 1e-6 ? 0 : range[1] };
					c.text(GeoCanvas.number(range[0], st2), mx, cy + bh + size * 0.9, family(), false, false, size * 0.85, Anchor.START, st.muted, 1, 0);
					c.text(GeoCanvas.number(range[1], st2), mx + bw, cy + bh + size * 0.9, family(), false, false, size * 0.85, Anchor.END, st.muted, 1, 0);
				}
			}
		}

		/* Volume block: the top plane and the front faces (the south row and the east column through the planes) */
		private void volume(MapCanvas c) throws IOException {
			MapStack.Options o = stack.o;
			List<MapStack.Plane> ps = new ArrayList<>(stack.planes);
			if (o.lastOnTop()) {
				java.util.Collections.reverse(ps);
			}
			int n = ps.size();
			if (n == 0) {
				return;
			}
			int w = src.width, h = src.height;
			double a = Math.cos(Math.PI / 6) * s, b = 0.5 * s, H = volumeDepth() * s / n, ex = mx + volumeLeft() + h * a, fy = my;
			double alpha = 1 - o.transparency() / 100.0;
			boolean transparent = o.transparency() > 0;
			/* The rows and columns of the faces, the planes inside (transparent) */
			int[] south = new int[w * n], east = new int[h * n];
			Pix[] inside = new Pix[n];
			Pix topPix = null;
			for (int t = 0; t < n; t++) {
				MapStack.Plane p = ps.get(t);
				ColorProcessor rgb = stack.rgb(p);
				byte[] al = stack.alpha(p);
				int[] px = (int[]) rgb.getPixels();
				for (int x = 0; x < w; x++) {
					int i = (h - 1) * w + x;
					south[t * w + x] = (px[i] & 0xffffff) | ((al == null ? 255 : al[i] & 0xff) << 24);
				}
				for (int y = 0; y < h; y++) {
					int i = y * w + w - 1;
					east[t * h + y] = (px[i] & 0xffffff) | ((al == null ? 255 : al[i] & 0xff) << 24);
				}
				if (t == 0) {
					topPix = pixels(rgb, al, w * a * 1.15, 1600);
				} else if (transparent) {
					inside[t] = pixels(rgb, al, w * a * 1.15, 700);
				}
			}
			java.util.function.BiFunction<double[], Double, double[]> at = (xy, t) -> new double[] { ex + xy[0] * a - xy[1] * a,
					fy + xy[0] * b + xy[1] * b + t * H };
			if (transparent) {
				for (int t = n - 1; t >= 1; t--) {
					Pix p = inside[t];
					double[] o0 = at.apply(new double[] { 0, 0 }, (double) t);
					c.image(p.argb, p.w, p.h, w * a, w * b, -h * a, h * b, o0[0], o0[1], alpha, true);
				}
			}
			/* The faces with a light shade */
			double fa = transparent ? alpha : 1;
			double[] sw = at.apply(new double[] { 0, h }, 0.0), se = at.apply(new double[] { w, h }, 0.0), ne = at.apply(new double[] { w, 0 }, 0.0);
			int[] sf = face(south, w, n, 1400), ef = face(east, h, n, 1400);
			int sfw = sf.length / n, efw = ef.length / n;
			/* The colors of the tone (not the painted edges of watercolor and blueprint: the faces are a row per plane) */
			if (st.tone != MapEffects.Tone.NONE && st.tone != MapEffects.Tone.WATERCOLOR && st.tone != MapEffects.Tone.BLUEPRINT) {
				MapEffects.tone(sf, sfw, n, st.tone);
				MapEffects.tone(ef, efw, n, st.tone);
			}
			c.image(sf, sfw, n, w * a, w * b, 0, n * H, sw[0], sw[1], fa, false);
			c.image(ef, efw, n, -h * a, h * b, 0, n * H, ne[0], ne[1], fa, false);
			double[] swB = at.apply(new double[] { 0, h }, (double) n), seB = at.apply(new double[] { w, h }, (double) n),
					neB = at.apply(new double[] { w, 0 }, (double) n);
			c.draw(new Shape().polyline(new double[] { sw[0], se[0], seB[0], swB[0] }, new double[] { sw[1], se[1], seB[1], swB[1] }, 4, true),
					Paint.fill(Color.BLACK, 0.08 * fa));
			c.draw(new Shape().polyline(new double[] { se[0], ne[0], neB[0], seB[0] }, new double[] { se[1], ne[1], neB[1], seB[1] }, 4, true),
					Paint.fill(Color.BLACK, 0.18 * fa));
			Color ink = st.ink;
			if (n <= 60) {
				/* The planes on the faces */
				Paint sep = Paint.stroke(st.page, 0.35 * k, 0.55);
				for (int t = 1; t < n; t++) {
					double[] l = at.apply(new double[] { 0, h }, (double) t), m = at.apply(new double[] { w, h }, (double) t),
							r = at.apply(new double[] { w, 0 }, (double) t);
					c.draw(new Shape().moveTo(l[0], l[1]).lineTo(m[0], m[1]).lineTo(r[0], r[1]), sep);
				}
			}
			/* The top plane */
			double[] nw = at.apply(new double[] { 0, 0 }, 0.0);
			c.image(topPix.argb, topPix.w, topPix.h, w * a, w * b, -h * a, h * b, nw[0], nw[1], transparent ? Math.min(1, alpha + 0.15) : 1, true);
			/* The edges: hidden ones dashed (transparent) */
			Paint line = Paint.stroke(ink, 0.6 * k, 0.9);
			if (transparent) {
				double[] nwB = at.apply(new double[] { 0, 0 }, (double) n);
				Paint dash = Paint.stroke(ink, 0.5 * k, 0.6).dashed(3 * k, 2 * k);
				c.draw(new Shape().moveTo(nw[0], nw[1]).lineTo(nwB[0], nwB[1]), dash);
				c.draw(new Shape().moveTo(swB[0], swB[1]).lineTo(nwB[0], nwB[1]).lineTo(neB[0], neB[1]), dash);
			}
			c.draw(new Shape().polyline(new double[] { nw[0], ne[0], neB[0], seB[0], swB[0], sw[0] }, new double[] { nw[1], ne[1], neB[1], seB[1], swB[1], sw[1] },
					6, true), line);
			c.draw(new Shape().moveTo(sw[0], sw[1]).lineTo(se[0], se[1]).lineTo(ne[0], ne[1]), line);
			c.draw(new Shape().moveTo(se[0], se[1]).lineTo(seB[0], seB[1]), line);
			/* The labels of the planes right of the block (as many as fit) */
			double size = labelSize();
			int every = (int) Math.max(1, Math.ceil(size * 1.3 / H));
			for (int t = 0; t < n; t += every) {
				String label = ps.get(t).label();
				double[] q = at.apply(new double[] { w, 0 }, t + 0.5);
				c.draw(new Shape().moveTo(q[0] + 1.5 * k, q[1]).lineTo(q[0] + 4 * k, q[1]), Paint.stroke(ink, 0.4 * k, 0.7));
				c.text(label, q[0] + 6 * k, q[1] + size * 0.35, family(), false, false, size, Anchor.START, st.muted, 1, 0);
			}
			if (o.coords() != 2) {
				double ty = size + 5 * k, cs = size * 0.9;
				c.text(cornerLabel(src.x, src.y + src.height, true, false), swB[0] - 3 * k, swB[1] + cs * 0.35, family(), false, false, cs, Anchor.END,
						st.muted, 1, 0);
				c.text(cornerLabel(src.x + src.width, src.y + src.height, true, true), seB[0], seB[1] + ty, family(), false, false, cs, Anchor.MIDDLE, st.muted,
						1, 0);
				c.text(cornerLabel(src.x + src.width, src.y, false, true), neB[0] + 6 * k, neB[1] + ty, family(), false, false, cs, Anchor.START, st.muted,
						1, 0);
			}
		}

		/* The rows (planes) of a face with at most max columns (nearest) */
		private static int[] face(int[] face, int w, int n, int max) {
			if (w <= max) {
				return face;
			}
			int[] out = new int[max * n];
			for (int t = 0; t < n; t++) {
				for (int x = 0; x < max; x++) {
					out[t * max + x] = face[t * w + (int) ((x + 0.5) * w / max)];
				}
			}
			return out;
		}

		private static int blend(int a, int b, double t) {
			return (int) Math.round(a + (b - a) * t);
		}

		/* The ROIs and the overlay as vectors */
		private void vectors(MapCanvas c) {
			double lw = Math.max(0.6, 0.9 * k);
			for (Roi r : rois) {
				Color col = tint(color(r));
				Color fill = r.getFillColor();
				if (fill != null && st.mono) {
					fill = new Color(MapEffects.gray(fill).getRGB() & 0xffffff | (fill.getAlpha() << 24), true);
				}
				int kind = kind(r);
				if (kind == 2) {
					FloatPolygon p = r.getFloatPolygon();
					for (int i = 0; i < p.npoints; i++) {
						double x = X(p.xpoints[i] + 0.5), y = Y(p.ypoints[i] + 0.5);
						c.draw(new Shape().circle(x, y, 2.6 * k), Paint.fill(col, 1).withStroke(st.page.getRed() < 100 ? Color.BLACK : Color.WHITE, 0.7 * k, 1));
					}
					continue;
				}
				Shape sh = new Shape();
				if (r instanceof Line l) {
					sh.moveTo(X(l.x1d), Y(l.y1d)).lineTo(X(l.x2d), Y(l.y2d));
				} else {
					Roi[] parts = r instanceof ShapeRoi s2 ? s2.getRois() : new Roi[] { r };
					for (Roi part : parts) {
						FloatPolygon p = part.getFloatPolygon();
						if (p == null || p.npoints < 2) {
							continue;
						}
						double[] xs = new double[p.npoints], ys = new double[p.npoints];
						for (int i = 0; i < p.npoints; i++) {
							xs[i] = X(p.xpoints[i]);
							ys[i] = Y(p.ypoints[i]);
						}
						sh.polyline(xs, ys, p.npoints, kind == 0);
					}
				}
				Paint paint;
				if (kind == 0) {
					paint = fill != null ? Paint.fill(new Color(fill.getRGB() & 0xffffff), fill.getAlpha() / 255.0) : Paint.fill(col, st.classic ? 0.12 : 0.18);
					paint.withStroke(col, lw, 1);
					paint.evenOdd = true;
				} else {
					paint = Paint.stroke(col, lw * 1.3, 1);
				}
				if (st.mono) {
					/* A white casing: the grays are visible on the gray raster */
					c.draw(sh, Paint.stroke(Color.WHITE, lw * 3.2, 0.85));
				}
				c.draw(sh, paint);
			}
		}

		/* The labels of the layers (Layers view) with a halo of the page color; overlapping ones are left out */
		private void labels(MapCanvas c) {
			if (!set.rois) {
				return;
			}
			List<double[]> placed = new ArrayList<>();
			Family fam = family();
			double denominator = scaleDenominator();
			for (Roi r : GeoLayersView.labelled(imp)) {
				GeoLayersView.LayerLabel lb = GeoLayersView.label(imp, r);
				String text = lb == null || !lb.visibleAt(denominator > 0 ? denominator : Double.NaN) ? null : GeoLayersView.labelText(r, lb.field());
				double[] a = text == null ? null : GeoLayersView.anchor(r);
				if (a == null) {
					continue;
				}
				double size = lb.size() * k, w = MapCanvas.textWidth(text, fam, false, size);
				double x = X(a[0]), y = Y(a[1]);
				double[] at = GeoLayersView.place(lb.place(), a[2] == 1, x, y, w, size, 3.5 * k);
				double left = at[0], base = at[1] + size * 0.35;
				double[] box = { left - 1, base - size * 0.8, w + 2, size * 1.05 };
				if (box[0] + box[2] < mx || box[0] > mx + mw || box[1] + box[3] < my || box[1] > my + mh) {
					continue;
				}
				boolean overlaps = false;
				for (double[] p : placed) {
					overlaps |= box[0] < p[0] + p[2] && p[0] < box[0] + box[2] && box[1] < p[1] + p[3] && p[1] < box[1] + box[3];
				}
				if (overlaps) {
					continue;
				}
				placed.add(box);
				/* Two rings of the halo: closed also for small labels */
				double h = Math.max(0.6, 0.12 * size);
				for (double rr : new double[] { h / 2, h }) {
					for (int i = 0; i < 12; i++) {
						double an = i * Math.PI / 6;
						c.text(text, left + rr * Math.cos(an), base + rr * Math.sin(an), fam, false, false, size, Anchor.START, st.page, 1, 0);
					}
				}
				c.text(text, left, base, fam, false, false, size, Anchor.START, st.ink, 1, 0);
			}
		}

		double X(double px) {
			return mx + (px - src.x) * s;
		}

		double Y(double py) {
			return my + (py - src.y) * s;
		}

		/* The image pixel of a page position */
		double[] pixel(double x, double y) {
			return new double[] { src.x + (x - mx) / s, src.y + (y - my) / s };
		}

		/* The paper of the style (a texture of about 0.75 pixels per point, smoothly scaled) and the blueprint grid */
		private void paper(MapCanvas c) throws IOException {
			/* Also in the bleed */
			double b = bleedPt;
			if (st.paper != MapEffects.Paper.PLAIN) {
				int w = (int) Math.max(16, Math.round((pageW + 2 * b) * 0.75)), h = (int) Math.max(16, Math.round((pageH + 2 * b) * 0.75));
				int[] px = MapEffects.paper(st.paper, w, h, st.page);
				c.image(px, w, h, -b, -b, pageW + 2 * b, pageH + 2 * b, true);
			}
			if (st.tone == MapEffects.Tone.BLUEPRINT) {
				double step = 14 * k;
				Shape fine = new Shape(), bold = new Shape();
				int n0 = (int) Math.ceil(b / step);
				for (int n = -n0; n * step <= pageW + b; n++) {
					(Math.floorMod(n, 5) == 0 ? bold : fine).moveTo(n * step, -b).lineTo(n * step, pageH + b);
				}
				for (int n = -n0; n * step <= pageH + b; n++) {
					(Math.floorMod(n, 5) == 0 ? bold : fine).moveTo(-b, n * step).lineTo(pageW + b, n * step);
				}
				c.draw(fine, Paint.stroke(Color.WHITE, 0.25 * k, 0.10));
				c.draw(bold, Paint.stroke(Color.WHITE, 0.4 * k, 0.16));
			}
		}

		/* The ornaments of the corners of the outer frame (antique) */
		private void ornaments(MapCanvas c, double x, double y, double w, double h) {
			double o = 4 * k, sz = 9 * k;
			for (double[] p : new double[][] { { x, y }, { x + w, y }, { x, y + h }, { x + w, y + h } }) {
				Shape sq = new Shape().rect(p[0] - sz / 2, p[1] - sz / 2, sz, sz);
				c.draw(sq, Paint.fill(st.page, 1).withStroke(st.frame, 0.8 * k, 1));
				Shape d = new Shape().moveTo(p[0], p[1] - sz / 2 + 1.5 * k).lineTo(p[0] + sz / 2 - 1.5 * k, p[1]).lineTo(p[0], p[1] + sz / 2 - 1.5 * k)
						.lineTo(p[0] - sz / 2 + 1.5 * k, p[1]).close();
				c.draw(d, Paint.fill(st.accent, 1));
			}
			/* A second, thin line outside */
			c.draw(new Shape().rect(x - o, y - o, w + 2 * o, h + 2 * o), Paint.stroke(st.frame, 0.4 * k, 1));
		}

		private void frame(MapCanvas c) {
			if (st.classic) {
				c.draw(new Shape().rect(mx, my, mw, mh), Paint.stroke(st.frame, 0.5 * k, 1));
				double o = (set.grid > 0 ? 18 : 5) * k;
				c.draw(new Shape().rect(mx - o, my - o, mw + 2 * o, mh + 2 * o), Paint.stroke(st.frame, 1.6 * k, 1));
				if (st.ornate) {
					ornaments(c, mx - o, my - o, mw + 2 * o, mh + 2 * o);
				}
				if (set.grid > 0) {
					c.draw(new Shape().rect(mx - o + 2.6 * k, my - o + 2.6 * k, mw + 2 * o - 5.2 * k, mh + 2 * o - 5.2 * k), Paint.stroke(st.frame, 0.4 * k, 1));
				}
			} else if (st.frameWidth > 0) {
				c.draw(new Shape().rect(mx, my, mw, mh), Paint.stroke(st.frame, st.frameWidth * k, 1));
			}
		}

		/* ---------------------------------------------------------- grid */

		/* A line of the grid: page points and the label */
		private record GridLine(double[] x, double[] y, int n, String label, boolean meridian) {
		}

		private List<GridLine> gridLines() {
			List<GridLine> out = new ArrayList<>();
			if (set.grid == 1 && g.hasLonLat()) {
				int n = 24;
				double[] x = new double[4 * n + 1], y = new double[4 * n + 1];
				for (int i = 0; i < n; i++) {
					double t = (double) i / n;
					setMap(x, y, i, src.x + t * src.width, src.y);
					setMap(x, y, n + i, src.x + src.width, src.y + t * src.height);
					setMap(x, y, 2 * n + i, src.x + src.width - t * src.width, src.y + src.height);
					setMap(x, y, 3 * n + i, src.x, src.y + src.height - t * src.height);
				}
				setMap(x, y, 4 * n, src.x + src.width / 2.0, src.y + src.height / 2.0);
				if (!g.lonLat(x, y)) {
					return out;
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
					return out;
				}
				/* The lines a little beyond the frame (to meet its edges) */
				double el = (lon1 - lon0) * 0.03, ea = (lat1 - lat0) * 0.03;
				double sLon0 = lon0 - el, sLon1 = lon1 + el, sLat0 = Math.max(-89.9, lat0 - ea), sLat1 = Math.min(89.9, lat1 + ea);
				double lonStep = GeoCanvas.degreeStep((lon1 - lon0) / 4), latStep = GeoCanvas.degreeStep((lat1 - lat0) / 4);
				double step = Math.max(lonStep, latStep);
				if (step / Math.min(lonStep, latStep) <= 3) {
					lonStep = step;
					latStep = step;
				}
				int samples = 64;
				for (long i = (long) Math.ceil(lon0 / lonStep - 1e-9), e = Math.min(i + 40, (long) Math.floor(lon1 / lonStep + 1e-9)); i <= e; i++) {
					double lon = i * lonStep;
					double[] lx = new double[samples + 1], ly = new double[samples + 1];
					for (int j = 0; j <= samples; j++) {
						lx[j] = lon;
						ly[j] = sLat0 + (sLat1 - sLat0) * j / samples;
					}
					GridLine l = toPage(lx, ly, GeoCanvas.degreeLabel(lon, lonStep, "E", "W"), true);
					if (l != null) {
						out.add(l);
					}
				}
				for (long i = (long) Math.ceil(lat0 / latStep - 1e-9), e = Math.min(i + 40, (long) Math.floor(lat1 / latStep + 1e-9)); i <= e; i++) {
					double lat = i * latStep;
					if (Math.abs(lat) >= 90 - 1e-9) {
						continue;
					}
					double[] lx = new double[samples + 1], ly = new double[samples + 1];
					for (int j = 0; j <= samples; j++) {
						lx[j] = sLon0 + (sLon1 - sLon0) * j / samples;
						ly[j] = lat;
					}
					GridLine l = toPage(lx, ly, GeoCanvas.degreeLabel(lat, latStep, "N", "S"), false);
					if (l != null) {
						out.add(l);
					}
				}
			} else if (set.grid > 0) {
				double mx0 = Double.MAX_VALUE, mx1 = -Double.MAX_VALUE, my0 = Double.MAX_VALUE, my1 = -Double.MAX_VALUE;
				double[][] corners = { { src.x, src.y }, { src.x + src.width, src.y }, { src.x, src.y + src.height }, { src.x + src.width, src.y + src.height } };
				for (double[] p : corners) {
					double[] m = g.map(p[0], p[1]);
					mx0 = Math.min(mx0, m[0]);
					mx1 = Math.max(mx1, m[0]);
					my0 = Math.min(my0, m[1]);
					my1 = Math.max(my1, m[1]);
				}
				double step = GeoCanvas.nice(Math.max(mx1 - mx0, my1 - my0) / 4);
				if (!(step > 0)) {
					return out;
				}
				double ex = (mx1 - mx0) * 0.03, ey = (my1 - my0) * 0.03;
				for (long i = (long) Math.ceil(mx0 / step), e = Math.min(i + 40, (long) Math.floor(mx1 / step)); i <= e; i++) {
					out.add(mapLine(i * step, my0 - ey, i * step, my1 + ey, GeoCanvas.number(i * step, step), true));
				}
				for (long i = (long) Math.ceil(my0 / step), e = Math.min(i + 40, (long) Math.floor(my1 / step)); i <= e; i++) {
					out.add(mapLine(mx0 - ex, i * step, mx1 + ex, i * step, GeoCanvas.number(i * step, step), false));
				}
			}
			return out;
		}

		private void setMap(double[] x, double[] y, int i, double px, double py) {
			double[] m = g.map(px, py);
			x[i] = m[0];
			y[i] = m[1];
		}

		private GridLine toPage(double[] lon, double[] lat, String label, boolean meridian) {
			if (!g.fromLonLat(lon, lat)) {
				return null;
			}
			double[] x = new double[lon.length], y = new double[lon.length];
			int n = 0;
			for (int i = 0; i < lon.length; i++) {
				if (Double.isFinite(lon[i]) && Double.isFinite(lat[i])) {
					double[] p = g.pixel(lon[i], lat[i]);
					x[n] = X(p[0]);
					y[n] = Y(p[1]);
					n++;
				}
			}
			return n < 2 ? null : new GridLine(x, y, n, label, meridian);
		}

		private GridLine mapLine(double x0, double y0, double x1, double y1, String label, boolean meridian) {
			double[] a = g.pixel(x0, y0), b = g.pixel(x1, y1);
			return new GridLine(new double[] { X(a[0]), X(b[0]) }, new double[] { Y(a[1]), Y(b[1]) }, 2, label, meridian);
		}

		/* The lines (in the clip of the map) or the labels and the ticks at the frame */
		private void grid(MapCanvas c, boolean labels) {
			List<GridLine> lines = gridLines();
			Color gc = st.grid;
			if (!labels) {
				for (GridLine l : lines) {
					Paint p = Paint.stroke(gc, (st.classic ? 0.4 : 0.55) * k, st.gridAlpha);
					if (st.classic) {
						p.dashed(2.5 * k, 2 * k);
					}
					c.draw(new Shape().polyline(l.x, l.y, l.n, false), p);
				}
				return;
			}
			double size = labelSize();
			Family fam = family();
			for (GridLine l : lines) {
				if (st.classic) {
					/* Ticks and labels outside of the frame at all sides */
					for (double[] hit : crossings(l)) {
						double x = hit[0], y = hit[1];
						int side = (int) hit[2];
						double t = 5 * k;
						double lw = MapCanvas.textWidth(l.label, fam, false, size), reach = t + 2.5 * k + size + 2 * k;
						boolean under = switch (side) {
						case 0 -> covered(x - lw / 2, my - reach, lw, reach);
						case 1 -> covered(x - lw / 2, my + mh, lw, reach);
						case 2 -> covered(mx - reach, y - lw / 2, reach, lw);
						default -> covered(mx + mw, y - lw / 2, reach, lw);
						};
						if (under) {
							continue;
						}
						switch (side) {
						case 0 -> {
							c.draw(new Shape().moveTo(x, my).lineTo(x, my - t), Paint.stroke(st.ink, 0.5 * k, 1));
							c.text(l.label, x, my - t - 2.5 * k, fam, false, false, size, Anchor.MIDDLE, st.ink, 1, 0);
						}
						case 1 -> {
							c.draw(new Shape().moveTo(x, my + mh).lineTo(x, my + mh + t), Paint.stroke(st.ink, 0.5 * k, 1));
							c.text(l.label, x, my + mh + t + size + 0.5 * k, fam, false, false, size, Anchor.MIDDLE, st.ink, 1, 0);
						}
						case 2 -> {
							c.draw(new Shape().moveTo(mx, y).lineTo(mx - t, y), Paint.stroke(st.ink, 0.5 * k, 1));
							c.text(l.label, mx - t - 2.5 * k, y, fam, false, false, size, Anchor.MIDDLE, st.ink, 1, -90);
						}
						default -> {
							c.draw(new Shape().moveTo(mx + mw, y).lineTo(mx + mw + t, y), Paint.stroke(st.ink, 0.5 * k, 1));
							c.text(l.label, mx + mw + t + 2.5 * k, y, fam, false, false, size, Anchor.MIDDLE, st.ink, 1, 90);
						}
						}
					}
				} else {
					/* A label in the map at the top (meridians) or left (parallels) border */
					for (double[] hit : crossings(l)) {
						int side = (int) hit[2];
						if (l.meridian ? side != 0 : side != 2) {
							continue;
						}
						double w = MapCanvas.textWidth(l.label, fam, false, size);
						double bx, by;
						if (side == 0) {
							bx = hit[0] - w / 2 - 2.5 * k;
							by = my + 3 * k;
						} else {
							bx = mx + 3 * k;
							by = hit[1] - size / 2 - 2.5 * k;
						}
						if (bx < mx + 2 * k || bx + w + 5 * k > mx + mw - 2 * k || by < my + 2 * k || by + size + 5 * k > my + mh - 2 * k
								|| covered(bx, by, w + 5 * k, size + 4 * k)) {
							continue;
						}
						c.draw(new Shape().roundRect(bx, by, w + 5 * k, size + 4 * k, 2 * k), Paint.fill(st.card, 0.78));
						c.text(l.label, bx + 2.5 * k, by + size + 0.9 * k, fam, false, false, size, Anchor.START, st.cardInk, 1, 0);
					}
				}
			}
		}

		private boolean covered(double x, double y, double w, double h) {
			for (double[] o : occupied) {
				if (x < o[0] + o[2] && x + w > o[0] && y < o[1] + o[3] && y + h > o[1]) {
					return true;
				}
			}
			return false;
		}

		/* Where a grid line meets the frame: { x, y, side } (0 top, 1 bottom, 2 left, 3 right) */
		private List<double[]> crossings(GridLine l) {
			List<double[]> out = new ArrayList<>();
			double x0 = mx, x1 = mx + mw, y0 = my, y1 = my + mh;
			for (int i = 1; i < l.n; i++) {
				double ax = l.x[i - 1], ay = l.y[i - 1], bx = l.x[i], by = l.y[i];
				for (int side = 0; side < 4; side++) {
					boolean horizontal = side < 2;
					double v = side == 0 ? y0 : side == 1 ? y1 : side == 2 ? x0 : x1;
					double a = horizontal ? ay : ax, b = horizontal ? by : bx;
					if ((a - v) * (b - v) <= 0 && a != b) {
						double t = (v - a) / (b - a);
						double x = ax + t * (bx - ax), y = ay + t * (by - ay);
						if (horizontal ? x >= x0 && x <= x1 : y >= y0 && y <= y1) {
							boolean dup = false;
							for (double[] o : out) {
								dup |= o[2] == side && Math.abs(o[0] - x) < 1 && Math.abs(o[1] - y) < 1;
							}
							if (!dup) {
								out.add(new double[] { x, y, side });
							}
						}
					}
				}
			}
			return out;
		}

		/* ---------------------------------------------------------- texts */

		private void header(MapCanvas c) {
			if (st.sidebar || st.minimal || !hasHeader()) {
				return;
			}
			element(c, TITLE_ELEMENT, cc -> {
				double margin = (st.classic ? 34 : 28) * k * mf;
				String t = st.caps ? set.title.toUpperCase(Locale.ROOT) : set.title;
				double y = margin + titleSize() * 0.8;
				if (st.classic) {
					cc.text(t, mx + mw / 2, y, family(), true, st.italicTitle, titleSize(), Anchor.MIDDLE, st.ink, 1, 0);
					/* A rule below the title */
					double w = Math.min(pageW * 0.5, MapCanvas.textWidth(t, family(), true, titleSize()) * 0.7);
					y += titleSize() * 0.35;
					cc.draw(new Shape().moveTo(mx + mw / 2 - w / 2, y).lineTo(mx + mw / 2 + w / 2, y), Paint.stroke(st.accent, 0.8 * k, 1));
					for (String line : authorLines) {
						y += authorSize() * 1.35;
						cc.text(line, mx + mw / 2, y, family(), false, false, authorSize(), Anchor.MIDDLE, st.ink, 1, 0);
					}
					for (String line : affLines) {
						y += descSize() * 1.35;
						cc.text(line, mx + mw / 2, y, family(), false, true, descSize(), Anchor.MIDDLE, st.muted, 1, 0);
					}
					if (authorLines.length + affLines.length > 0) {
						y += 2 * k;
					}
					for (String line : descLines) {
						y += descSize() * 1.35;
						cc.text(line, mx + mw / 2, y, family(), false, true, descSize(), Anchor.MIDDLE, st.muted, 1, 0);
					}
				} else {
					/* An accent mark left of the title */
					cc.draw(new Shape().roundRect(mx, margin + titleSize() * 0.02, 3.2 * k, titleSize() * 0.85, 1.5 * k), Paint.fill(st.accent, 1));
					cc.text(t, mx + 9 * k, y, family(), true, st.italicTitle, titleSize(), Anchor.START, st.ink, 1, 0);
					for (String line : authorLines) {
						y += authorSize() * 1.35;
						cc.text(line, mx + 9 * k, y + 2 * k, family(), false, false, authorSize(), Anchor.START, st.ink, 1, 0);
					}
					for (String line : affLines) {
						y += descSize() * 1.35;
						cc.text(line, mx + 9 * k, y + 2 * k, family(), false, false, descSize(), Anchor.START, st.muted, 1, 0);
					}
					if (authorLines.length + affLines.length > 0) {
						y += 2 * k;
					}
					for (String line : descLines) {
						y += descSize() * 1.35;
						cc.text(line, mx + 9 * k, y + 2 * k, family(), false, false, descSize(), Anchor.START, st.muted, 1, 0);
					}
				}
			});
		}

		/* The texts of the credits: the author, the date, the coordinate system, the map attribution */
		private List<String> creditLines(double width) {
			List<String> parts = new ArrayList<>();
			if (set.credits != null && !set.credits.isBlank()) {
				parts.add(set.credits.trim());
			}
			parts.add(LocalDate.now().toString());
			if (pageNote != null) {
				parts.add(pageNote);
			}
			if (g.crsName != null) {
				parts.add("Coordinate system: " + g.crsName);
			}
			String text = String.join("  \u00b7  ", parts);
			List<String> lines = new ArrayList<>(List.of(wrap(text, family(), false, creditSize(), width)));
			if (attribution != null) {
				lines.addAll(List.of(wrap("Map data: " + attribution, family(), false, creditSize(), width)));
			}
			return lines;
		}

		private void footer(MapCanvas c) {
			if (st.sidebar) {
				/* In the sidebar (see sidebar) */
				return;
			}
			double margin = margin();
			double left = st.classic ? margin : mx, right = st.classic ? pageW - margin : mx + mw;
			element(c, CREDITS, cc -> {
				double y = pageH - margin;
				List<String> lines = creditLines(creditWidth(right - left));
				for (int i = lines.size() - 1; i >= 0; i--) {
					cc.text(lines.get(i), st.classic ? mx + mw / 2 : left, y, family(), false, st.classic, creditSize(),
							st.classic ? Anchor.MIDDLE : Anchor.START, st.muted, 1, 0);
					y -= creditSize() * 1.4;
				}
			});
			double by = my + mh + frameOut();
			if (st.minimal) {
				/* The title, the description and the scale bar below the map */
				double top = by;
				element(c, TITLE_ELEMENT, cc -> {
					double ty = top + 12 * k + titleSize() * 0.75;
					String t = st.caps ? set.title.toUpperCase(Locale.ROOT) : set.title;
					cc.text(t, mx, ty, family(), true, st.italicTitle, titleSize() * 0.75, Anchor.START, st.ink, 1, 0);
					for (String line : descLines) {
						ty += descSize() * 1.35;
						cc.text(line, mx, ty, family(), false, false, descSize(), Anchor.START, st.muted, 1, 0);
					}
				});
				if ((set.scaleBar || set.scaleText) && !plan()) {
					element(c, SCALE, cc -> scaleBar(cc, mx + mw, top + 12 * k, Math.min(mw * 0.3, 160 * k), Anchor.END, st.ink, false));
				}
				by += minimalText();
			}
			if (strip()) {
				strip(c, by);
				by += 42 * k;
			}
			if (classicScale()) {
				double top = by;
				element(c, SCALE, cc -> scaleBar(cc, mx + mw / 2, top + 10 * k, Math.min(mw * 0.36, 220 * k), Anchor.MIDDLE, st.ink, false));
				by += 40 * k;
			}
			if (legend == Legend.BELOW) {
				double top = by;
				element(c, LEGEND, cc -> belowLegend(cc, mx, top + 10 * k, mw));
			}
		}

		/* The cards in the map (modern), the compass rose and the boxed legend (classic) */
		private void mapElements(MapCanvas c) {
			double pad = 8 * k;
			if (compass != Compass.NONE) {
				element(c, NORTH, cc -> {
					double r = (compass == Compass.ROSE ? 30 : 17) * k;
					double cx = mx + mw - pad - r - (st.classic ? 4 * k : 6 * k), cy = my + pad + r + (compass == Compass.ROSE ? 6 * k : 10 * k);
					if (!st.classic && compass != Compass.MINIMAL) {
						cc.draw(new Shape().roundRect(cx - r - 6 * k, cy - r - 12 * k, 2 * r + 12 * k, 2 * r + 18 * k, 6 * k), Paint.fill(st.card, st.cardAlpha));
						occupied.add(new double[] { cx - r - 6 * k, cy - r - 12 * k, 2 * r + 12 * k, 2 * r + 18 * k });
					} else {
						double rr = compass == Compass.ROSE ? r * 0.98 : r * 1.25, dy = compass == Compass.ROSE ? 0 : -3 * k;
						cc.draw(new Shape().circle(cx, cy + dy, rr), Paint.fill(st.card, compass == Compass.ROSE ? 0.75 : 0.7));
						occupied.add(new double[] { cx - rr - 9 * k, cy + dy - rr - 9 * k, 2 * rr + 18 * k, 2 * rr + 18 * k });
					}
					compass(cc, cx, cy, r);
				});
			}
			if ((set.scaleBar || set.scaleText) && !st.classic && !st.minimal) {
				element(c, SCALE, cc -> {
					double w = Math.min(mw * 0.3, 170 * k);
					double used = scaleWidth(w);
					double h = (set.scaleBar ? 24 * k : 14 * k) + (set.scaleBar && set.scaleText && scaleDenominator() > 0 ? 9 * k : 0);
					double x = mx + pad, y = my + mh - pad - h;
					cc.draw(new Shape().roundRect(x, y, used + 20 * k, h, 6 * k), Paint.fill(st.card, st.cardAlpha));
					occupied.add(new double[] { x - 4 * k, y - 4 * k, used + 28 * k, h + 8 * k });
					scaleBar(cc, x + 10 * k, y + 7 * k, w, Anchor.START, st.cardInk, true);
				});
			}
			if (legend == Legend.CARD || legend == Legend.BOXED) {
				element(c, LEGEND, this::legendBox);
			}
		}

		/* The sidebar: the title, the description, the legend, the north, the scale and the credits */
		private void sidebar(MapCanvas c) {
			double x = px, w = pw;
			String t = st.caps ? set.title.toUpperCase(Locale.ROOT) : set.title;
			double ts = titleSize() * 0.9;
			String[] titleLines = wrap(t, family(), true, ts, w), desc = wrap(descriptionText(), family(), false, descSize(), w);
			element(c, TITLE_ELEMENT, cc -> {
				double y = py;
				cc.draw(new Shape().rect(x, y, 26 * k, 3 * k), Paint.fill(st.accent, 1));
				y += 10 * k;
				for (String line : titleLines) {
					y += ts * 1.1;
					cc.text(line, x, y, family(), true, false, ts, Anchor.START, st.ink, 1, 0);
				}
				y += 6 * k;
				for (String line : desc) {
					y += descSize() * 1.4;
					cc.text(line, x, y, family(), false, st.classic, descSize(), Anchor.START, st.muted, 1, 0);
				}
			});
			double legendY = py + 10 * k + titleLines.length * ts * 1.1 + 6 * k + desc.length * descSize() * 1.4 + 16 * k;
			sideFree = legendY;
			if (legend != Legend.NONE && legend != Legend.CARD && legend != Legend.BOXED && hasLegend()) {
				element(c, LEGEND, cc -> legendPanel(cc, x, legendY, w));
				sideFree = legendPanel(new MapCanvas.Bounds(pageW, pageH), x, legendY, w) + 14 * k;
			}
			if (legend == Legend.CARD || legend == Legend.BOXED) {
				element(c, LEGEND, this::legendBox);
			}
			/* The bottom: the north, the scale bar and the credits */
			List<String> credits = creditLines(creditWidth(w));
			double cy = py + ph - Math.max(credits.size() * creditSize() * 1.4, qr == null ? 0 : qrSize() + 4 * k);
			element(c, CREDITS, cc -> {
				double yy = cy + creditSize();
				for (String line : credits) {
					cc.text(line, x, yy, family(), false, false, creditSize(), Anchor.START, st.muted, 1, 0);
					yy += creditSize() * 1.4;
				}
			});
			double bottom = cy - 14 * k;
			if (set.scaleBar || set.scaleText) {
				double h = 22 * k + (set.scaleText && scaleDenominator() > 0 ? 9 * k : 0);
				double top = bottom - h;
				element(c, SCALE, cc -> scaleBar(cc, x, top, Math.min(w * 0.75, 170 * k), Anchor.START, st.ink, true));
				bottom -= h + 12 * k;
			}
			if (compass != Compass.NONE) {
				double r = (compass == Compass.ROSE ? 28 : 16) * k, b = bottom;
				element(c, NORTH, cc -> compass(cc, x + r + 4 * k, b - r - 4 * k, r));
			}
		}

		/* ---------------------------------------------------------- added overlays */

		/* The overlays added in the preview as vectors: texts, arrows, lines, shapes, points and images */
		private void added(MapCanvas c) throws IOException {
			double f = 1 / extraScale;
			for (Roi r : extras) {
				Color stroke = r.getStrokeColor() != null ? r.getStrokeColor() : Roi.getColor();
				double alpha = stroke.getAlpha() / 255.0;
				Color sc = new Color(stroke.getRGB() & 0xffffff);
				double width = (r.getStrokeWidth() > 0 ? r.getStrokeWidth() : 1) * f;
				Color fill = r.getFillColor();
				if (r instanceof ij.gui.ImageRoi ir) {
					java.awt.geom.Rectangle2D b = ir.getFloatBounds();
					String svg = ir.getProperty(SVG_FILE);
					ImageProcessor ip = ir.getProcessor();
					/* The full image of a large bitmap (the element shows a smaller copy) */
					String full = ir.getProperty(IMAGE_FILE);
					if (full != null && svg == null) {
						try {
							java.awt.image.BufferedImage fi = javax.imageio.ImageIO.read(new java.io.File(full));
							if (fi != null) {
								ip = new ColorProcessor(fi.getWidth(), fi.getHeight(), fi.getRGB(0, 0, fi.getWidth(), fi.getHeight(), null, 0, fi.getWidth()));
							}
						} catch (IOException e) {
							/* The pixels of the element */
						}
					}
					int[] px = ((int[]) (ip instanceof ColorProcessor ? ip : ip.convertToColorProcessor()).getPixels()).clone();
					boolean anyAlpha = false;
					for (int v : px) {
						anyAlpha |= (v >>> 24) != 0;
					}
					double op = ir.getOpacity();
					for (int i = 0; i < px.length; i++) {
						int a = anyAlpha ? px[i] >>> 24 : 255;
						px[i] = (px[i] & 0xffffff) | ((int) Math.round(a * op) << 24);
					}
					double x = b.getX() * f, y = b.getY() * f, w = b.getWidth() * f, h = b.getHeight() * f;
					/* The SVG (a plot of R or Python): vectors in the size of the element, with its opacity and transparent white */
					if (svg != null && MapGraphics.drawSvg(c, svg, x, y, w, h, op, "true".equals(ir.getProperty(WHITE)))) {
						continue;
					}
					c.image(px, ip.getWidth(), ip.getHeight(), x, y, w, h, true);
				} else if (r instanceof TextRoi t) {
					addedText(c, t, f, sc, alpha);
				} else if (r instanceof ij.gui.Arrow a) {
					arrow(c, a, f, sc, alpha, width);
				} else if (r instanceof Line l) {
					c.draw(new Shape().moveTo(l.x1d * f, l.y1d * f).lineTo(l.x2d * f, l.y2d * f), Paint.stroke(sc, width, alpha));
				} else if (r instanceof PointRoi pr) {
					FloatPolygon p = pr.getFloatPolygon();
					for (int i = 0; i < p.npoints; i++) {
						c.draw(new Shape().circle((p.xpoints[i] + 0.5) * f, (p.ypoints[i] + 0.5) * f, Math.max(2, 3 * f)), Paint.fill(sc, alpha));
					}
				} else {
					Shape sh = new Shape();
					boolean area = r.isArea();
					Roi[] parts = r instanceof ShapeRoi s2 ? s2.getRois() : new Roi[] { r };
					for (Roi part : parts) {
						FloatPolygon p = part.getFloatPolygon();
						if (p == null || p.npoints < 2) {
							continue;
						}
						double[] xs = new double[p.npoints], ys = new double[p.npoints];
						for (int i = 0; i < p.npoints; i++) {
							xs[i] = p.xpoints[i] * f;
							ys[i] = p.ypoints[i] * f;
						}
						sh.polyline(xs, ys, p.npoints, area);
					}
					Paint paint = fill != null && area ? Paint.fill(new Color(fill.getRGB() & 0xffffff), fill.getAlpha() / 255.0) : new Paint();
					if (fill == null || r.getStrokeColor() != null) {
						paint.withStroke(sc, width, alpha);
					}
					paint.evenOdd = true;
					c.draw(sh, paint);
				}
			}
		}

		/* A text of the text tool: its lines, font, justification, background and angle */
		private void addedText(MapCanvas c, TextRoi t, double f, Color color, double alpha) {
			java.awt.Font font = t.getCurrentFont();
			if (font == null) {
				return;
			}
			java.awt.geom.Rectangle2D b = t.getFloatBounds();
			double x = b.getX() * f, y = b.getY() * f, w = b.getWidth() * f, h = b.getHeight() * f;
			double size = font.getSize2D() * f;
			java.awt.font.LineMetrics lm = font.getLineMetrics("Ag", new java.awt.font.FontRenderContext(null, true, true));
			double lineH = (lm.getAscent() + lm.getDescent() + lm.getLeading()) * f, descent = lm.getDescent() * f;
			String name = font.getFamily().toLowerCase(Locale.ROOT);
			Family fam = (name.contains("serif") && !name.contains("sans")) || name.contains("times") || name.contains("georgia") ? Family.SERIF : Family.SANS;
			double a = -Math.toRadians(t.getAngle()), cos = Math.cos(a), sin = Math.sin(a);
			Color fill = t.getFillColor();
			if (fill != null) {
				Shape box = new Shape().moveTo(x, y).lineTo(x + w * cos, y + w * sin).lineTo(x + w * cos - h * sin, y + w * sin + h * cos)
						.lineTo(x - h * sin, y + h * cos).close();
				c.draw(box, Paint.fill(new Color(fill.getRGB() & 0xffffff), fill.getAlpha() / 255.0));
			}
			int just = t.getJustification();
			Anchor anchor = just == TextRoi.CENTER ? Anchor.MIDDLE : just == TextRoi.RIGHT ? Anchor.END : Anchor.START;
			double ax = just == TextRoi.CENTER ? w / 2 : just == TextRoi.RIGHT ? w : 0;
			String[] lines = t.getText().split("\n");
			for (int i = 0; i < lines.length; i++) {
				double dy = (i + 1) * lineH - descent;
				c.text(lines[i], x + ax * cos - dy * sin, y + ax * sin + dy * cos, fam, font.isBold(), font.isItalic(), size, anchor, color, alpha,
						-t.getAngle());
			}
		}

		/* An arrow: the line and the head(s) of its style */
		private void arrow(MapCanvas c, ij.gui.Arrow a, double f, Color color, double alpha, double width) {
			double x1 = a.x1d * f, y1 = a.y1d * f, x2 = a.x2d * f, y2 = a.y2d * f;
			double len = Math.hypot(x2 - x1, y2 - y1);
			if (len == 0) {
				return;
			}
			double ux = (x2 - x1) / len, uy = (y2 - y1) / len;
			double head = (a.getHeadSize() * 0.9 + a.getStrokeWidth() * 1.5) * f, half = head * 0.45;
			int style = a.getStyle();
			boolean filled = style == ij.gui.Arrow.FILLED || style == ij.gui.Arrow.NOTCHED;
			double sx1 = x1, sy1 = y1, sx2 = x2, sy2 = y2;
			if (filled) {
				sx2 -= ux * head * 0.8;
				sy2 -= uy * head * 0.8;
				if (a.getDoubleHeaded()) {
					sx1 += ux * head * 0.8;
					sy1 += uy * head * 0.8;
				}
			}
			Paint line = Paint.stroke(color, width, alpha);
			line.roundJoin = false;
			c.draw(new Shape().moveTo(sx1, sy1).lineTo(sx2, sy2), line);
			arrowHead(c, x2, y2, ux, uy, head, half, style, color, alpha, width);
			if (a.getDoubleHeaded()) {
				arrowHead(c, x1, y1, -ux, -uy, head, half, style, color, alpha, width);
			}
		}

		private void arrowHead(MapCanvas c, double x, double y, double ux, double uy, double head, double half, int style, Color color, double alpha,
				double width) {
			double bx = x - ux * head, by = y - uy * head, nx = -uy, ny = ux;
			switch (style) {
			case ij.gui.Arrow.OPEN -> c.draw(new Shape().moveTo(bx + nx * half, by + ny * half).lineTo(x, y).lineTo(bx - nx * half, by - ny * half),
					Paint.stroke(color, width, alpha));
			case ij.gui.Arrow.BAR -> c.draw(new Shape().moveTo(x + nx * half, y + ny * half).lineTo(x - nx * half, y - ny * half), Paint.stroke(color, width, alpha));
			case ij.gui.Arrow.HEADLESS -> {
			}
			case ij.gui.Arrow.NOTCHED -> {
				double mx2 = x - ux * head * 0.7, my2 = y - uy * head * 0.7;
				c.draw(new Shape().moveTo(x, y).lineTo(bx + nx * half, by + ny * half).lineTo(mx2, my2).lineTo(bx - nx * half, by - ny * half).close(),
						Paint.fill(color, alpha));
			}
			default -> c.draw(new Shape().moveTo(x, y).lineTo(bx + nx * half, by + ny * half).lineTo(bx - nx * half, by - ny * half).close(),
					Paint.fill(color, alpha));
			}
		}

		/* ---------------------------------------------------------- extras */

		/* A card (modern) or a box (classic) behind an element in the map; no grid labels there */
		private void card(MapCanvas c, double x, double y, double w, double h) {
			if (st.classic) {
				c.draw(new Shape().rect(x, y, w, h), Paint.fill(st.card, st.cardAlpha).withStroke(st.ink, 0.8 * k, 1));
				c.draw(new Shape().rect(x + 2.5 * k, y + 2.5 * k, w - 5 * k, h - 5 * k), Paint.stroke(st.ink, 0.3 * k, 1));
			} else {
				c.draw(new Shape().roundRect(x, y, w, h, 6 * k), Paint.fill(st.card, st.cardAlpha));
			}
			occupied.add(new double[] { x - 4 * k, y - 4 * k, w + 8 * k, h + 8 * k });
		}

		private Color cardInk() {
			return st.classic ? st.ink : st.cardInk;
		}

		/* The calibration bar, the overview map, the text box and the logo */
		private void extras(MapCanvas c) {
			double pad = 8 * k, cp = 9 * k;
			calRect = null;
			if ((calRamp != null || !calClasses.isEmpty()) && (!plan() || st.sidebar)) {
				double[] size = calSize();
				double w = size[0] + 2 * cp, h = size[1] + 2 * cp;
				double x, y;
				if (st.sidebar) {
					x = px - cp;
					y = sideFree - cp;
				} else if (set.calBar == 1) {
					x = mx + mw - pad - w;
					y = my + mh / 2 - h / 2;
				} else {
					x = mx + mw / 2 - w / 2;
					y = my + mh - pad - h;
				}
				calRect = st.sidebar ? null : new double[] { x, y, w, h };
				element(c, CALBAR, cc -> {
					if (!st.sidebar) {
						card(cc, x, y, w, h);
					}
					calibrationBar(cc, x + cp, y + cp, st.sidebar ? st.ink : cardInk());
				});
			}
			double insetBottom = my + pad;
			if (set.overview) {
				double W = imp.getWidth(), H = imp.getHeight();
				double w = Math.min(mw * 0.25, 130 * k), h = w * H / W;
				if (h > mh * 0.35) {
					h = mh * 0.35;
					w = h * W / H;
				}
				double x = mx + pad + 4 * k, y = my + pad + 4 * k + (st.classic ? 0 : 10 * k), iw = w, ih = h;
				insetBottom = y + h + 4 * k;
				element(c, INSET, cc -> overview(cc, x, y, iw, ih));
			}
			if (set.note != null && !set.note.isBlank()) {
				double tw = Math.min(mw * 0.3, 180 * k);
				String[] lines = wrap(set.note, family(), false, legendSize(), tw);
				double lw = 0;
				for (String l : lines) {
					lw = Math.max(lw, MapCanvas.textWidth(l, family(), false, legendSize()));
				}
				double w = lw + 2 * cp, h = lines.length * legendSize() * 1.4 + 2 * cp - legendSize() * 0.4;
				boolean scaleCard = (set.scaleBar || set.scaleText) && !st.classic && !st.minimal && !st.sidebar;
				double x = mx + pad, y = my + mh - pad - h - (scaleCard ? 44 * k : 0);
				if (calRect != null && x < calRect[0] + calRect[2] && x + w > calRect[0] && y < calRect[1] + calRect[3] && y + h > calRect[1]) {
					/* Above the calibration bar */
					y = calRect[1] - pad - h;
				}
				if (set.overview && y < insetBottom) {
					y = insetBottom + pad;
				}
				double fy = y;
				element(c, NOTE, cc -> {
					card(cc, x, fy, w, h);
					double ty = fy + cp + legendSize() * 0.8;
					for (String l : lines) {
						cc.text(l, x + cp, ty, family(), false, st.classic, legendSize(), Anchor.START, cardInk(), 1, 0);
						ty += legendSize() * 1.4;
					}
				});
			}
			if (!logoImages.isEmpty()) {
				/* The logos side by side at the top right */
				double[] size = logosSize();
				double h = size[1], gap = 8 * k;
				double margin = (st.classic ? 34 : 28) * k * mf;
				double x0 = (st.sidebar ? px + pw : pageW - margin) - size[0], y = margin * 0.6;
				element(c, LOGO, cc -> {
					double x = x0;
					for (java.awt.image.BufferedImage b : logoImages) {
						double w = h * b.getWidth() / b.getHeight();
						int[] argb = b.getRGB(0, 0, b.getWidth(), b.getHeight(), null, 0, b.getWidth());
						try {
							cc.image(argb, b.getWidth(), b.getHeight(), x, y, w, h, true);
						} catch (IOException e) {
							throw new java.io.UncheckedIOException(e);
						}
						x += w + gap;
					}
				});
			}
		}

		/* The QR code at the bottom right (right of the credits), black on white with a light margin of 4 modules */
		private void qrCode(MapCanvas c) {
			if (qr == null) {
				return;
			}
			double size = qrSize(), margin = margin();
			double right = st.sidebar ? px + pw : st.classic ? pageW - margin : mx + mw;
			double x = right - size, y = pageH - margin - size;
			element(c, QR, cc -> {
				double m = size / (qr.size + 8);
				cc.draw(new Shape().rect(x, y, size, size), Paint.fill(Color.WHITE, 1));
				Shape dark = new Shape();
				for (int row = 0; row < qr.size; row++) {
					int col = 0;
					while (col < qr.size) {
						if (!qr.modules[row][col]) {
							col++;
							continue;
						}
						int start = col;
						while (col < qr.size && qr.modules[row][col]) {
							col++;
						}
						/* A little higher than a module: no light seams between the rows */
						dark.rect(x + (start + 4) * m, y + (row + 4) * m, (col - start) * m, m * (row + 1 < qr.size ? 1.06 : 1));
					}
				}
				cc.draw(dark, Paint.fill(Color.BLACK, 1));
			});
		}

		/* The width and height of the calibration bar (without the card) */
		private double[] calSize() {
			double size = legendSize(), ts = size * 1.6;
			double titleW = MapCanvas.textWidth(rampTitle, family(), true, size);
			boolean vertical = set.calBar != 2;
			if (!calClasses.isEmpty()) {
				double lw = 0;
				for (Entry e : calClasses) {
					lw = Math.max(lw, MapCanvas.textWidth(e.label, family(), false, size));
				}
				if (vertical) {
					return new double[] { Math.max(titleW, 12 * k + 6 * k + lw), ts + calClasses.size() * size * 1.6 };
				}
				double bw = Math.max(18 * k, lw + 4 * k);
				return new double[] { Math.max(titleW, bw * calClasses.size()), ts + 10 * k + size * 1.5 };
			}
			double lw = 0;
			for (double[] t : calTicks()) {
				lw = Math.max(lw, MapCanvas.textWidth(GeoCanvas.number(t[0], t[1]), family(), false, size));
			}
			if (vertical) {
				return new double[] { Math.max(titleW, 10 * k + 5 * k + lw), ts + 110 * k + size * 0.4 };
			}
			return new double[] { Math.max(titleW, 150 * k + lw), ts + 8 * k + 4 * k + size * 1.1 };
		}

		/* The ticks of the calibration bar: { value, step } */
		private List<double[]> calTicks() {
			List<double[]> out = new ArrayList<>();
			double lo = Math.min(rampMin, rampMax), hi = Math.max(rampMin, rampMax);
			double step = GeoCanvas.nice((hi - lo) / 5);
			if (!(step > 0)) {
				out.add(new double[] { lo, 1 });
				return out;
			}
			for (long i = (long) Math.ceil(lo / step - 1e-9); i * step <= hi + step * 1e-9 && out.size() < 20; i++) {
				out.add(new double[] { i * step, step });
			}
			return out;
		}

		/* The calibration bar from (x, y): the title, the colors and the ticks */
		private void calibrationBar(MapCanvas c, double x, double y, Color ink) {
			double size = legendSize(), ts = size * 1.6;
			Family fam = family();
			boolean vertical = set.calBar != 2;
			c.text(rampTitle, x, y + size * 0.85, fam, true, false, size, Anchor.START, ink, 1, 0);
			double top = y + ts;
			Paint edge = Paint.stroke(ink, 0.4 * k, 0.6);
			if (!calClasses.isEmpty()) {
				double lw = 0;
				for (Entry e : calClasses) {
					lw = Math.max(lw, MapCanvas.textWidth(e.label, fam, false, size));
				}
				double bw = Math.max(18 * k, lw + 4 * k);
				for (int i = 0; i < calClasses.size(); i++) {
					Entry e = calClasses.get(i);
					if (vertical) {
						double yy = top + i * size * 1.6;
						c.draw(new Shape().rect(x, yy, 12 * k, size * 1.2), Paint.fill(e.color, 1).withStroke(ink, 0.3 * k, 0.5));
						c.text(e.label, x + 18 * k, yy + size * 0.95, fam, false, false, size, Anchor.START, ink, 1, 0);
					} else {
						double xx = x + i * bw;
						c.draw(new Shape().rect(xx, top, bw, 10 * k), Paint.fill(e.color, 1).withStroke(ink, 0.3 * k, 0.5));
						c.text(e.label, xx + bw / 2, top + 10 * k + size * 1.2, fam, false, false, size, Anchor.MIDDLE, ink, 1, 0);
					}
				}
				return;
			}
			double lo = rampMin, hi = rampMax, range = hi - lo == 0 ? 1 : hi - lo;
			int n = calRamp.length;
			if (vertical) {
				double bh = 110 * k, bw = 10 * k;
				for (int i = 0; i < n; i++) {
					/* The high values at the top */
					double a = top + bh * (n - 1 - i) / n, b = top + bh * (n - i) / n + 0.3;
					c.draw(new Shape().rect(x, a, bw, b - a), Paint.fill(calRamp[i], 1));
				}
				c.draw(new Shape().rect(x, top, bw, bh), edge);
				for (double[] t : calTicks()) {
					double yy = top + bh * (1 - (t[0] - lo) / range);
					c.draw(new Shape().moveTo(x + bw, yy).lineTo(x + bw + 2.5 * k, yy), Paint.stroke(ink, 0.5 * k, 1));
					c.text(GeoCanvas.number(t[0], t[1]), x + bw + 5 * k, yy + size * 0.35, fam, false, false, size, Anchor.START, ink, 1, 0);
				}
			} else {
				double lw = 0;
				for (double[] t : calTicks()) {
					lw = Math.max(lw, MapCanvas.textWidth(GeoCanvas.number(t[0], t[1]), fam, false, size));
				}
				x += lw / 2;
				double bw = 150 * k, bh = 8 * k;
				for (int i = 0; i < n; i++) {
					double a = x + bw * i / n, b = x + bw * (i + 1) / n + 0.3;
					c.draw(new Shape().rect(a, top, b - a, bh), Paint.fill(calRamp[i], 1));
				}
				c.draw(new Shape().rect(x, top, bw, bh), edge);
				for (double[] t : calTicks()) {
					double xx = x + bw * (t[0] - lo) / range;
					c.draw(new Shape().moveTo(xx, top + bh).lineTo(xx, top + bh + 2.5 * k), Paint.stroke(ink, 0.5 * k, 1));
					c.text(GeoCanvas.number(t[0], t[1]), xx, top + bh + 4 * k + size * 0.8, fam, false, false, size, Anchor.MIDDLE, ink, 1, 0);
				}
			}
		}

		/* The whole image small with the frame of the area */
		private void overview(MapCanvas c, double x, double y, double w, double h) {
			card(c, x - 4 * k, y - 4 * k, w + 8 * k, h + 8 * k);
			ImageProcessor ip;
			if (imp.isComposite() || imp.getBitDepth() == 24) {
				ip = imp.isComposite() ? new ColorProcessor(imp.getImage()) : imp.getProcessor().duplicate();
			} else {
				ip = imp.getProcessor().duplicate().convertToColorProcessor();
			}
			int tw = (int) Math.max(16, Math.min(imp.getWidth(), Math.round(w / 72 * 200)));
			int th = (int) Math.max(1, Math.round((double) tw * imp.getHeight() / imp.getWidth()));
			ip.setInterpolationMethod(ImageProcessor.BILINEAR);
			ColorProcessor small = (ColorProcessor) ip.resize(tw, th, true);
			int[] px = ((int[]) small.getPixels()).clone();
			for (int i = 0; i < px.length; i++) {
				px[i] |= 0xff000000;
			}
			try {
				c.image(px, tw, th, x, y, w, h, true);
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
			c.draw(new Shape().rect(x, y, w, h), Paint.stroke(cardInk(), 0.4 * k, 0.7));
			double sx = w / imp.getWidth(), sy = h / imp.getHeight();
			double fw = Math.max(src.width * sx, 2 * k), fh = Math.max(src.height * sy, 2 * k);
			double fx = x + src.x * sx + (src.width * sx - fw) / 2, fy = y + src.y * sy + (src.height * sy - fh) / 2;
			c.draw(new Shape().rect(fx, fy, fw, fh), Paint.stroke(st.classic ? st.accent : new Color(0xe11d48), 1.2 * k, 1));
		}

		/* The logo of the file (null without or if it cannot be read) */
		private static java.awt.image.BufferedImage logo(String file) {
			if (file == null || file.isBlank()) {
				return null;
			}
			try {
				java.awt.image.BufferedImage b = ImageIO.read(new java.io.File(file.trim()));
				if (b == null) {
					ImagePlus i = ij.IJ.openImage(file.trim());
					b = i == null ? null : i.getBufferedImage();
				}
				return b;
			} catch (IOException | RuntimeException e) {
				System.out.println("Geo: the logo could not be read: " + file);
				return null;
			}
		}

		/* ---------------------------------------------------------- elements */

		/*
		 * An element of the page (moved, resized or hidden in the preview): measured,
		 * then drawn into its edited rectangle; in the base of the preview it is only
		 * measured (it becomes an overlay).
		 */
		private void element(MapCanvas c, String name, java.util.function.Consumer<MapCanvas> full) {
			/* The texts as overlays (edited in the preview): only the rest (e.g., the accent mark of the title) */
			java.util.function.Consumer<MapCanvas> draw = TEXT_ELEMENTS.contains(name) && textOverlays.contains(name)
					? cc -> full.accept(new MapCanvas.WithoutTexts(cc))
					: full;
			if (hidden.contains(name)) {
				if (elements != null) {
					/* Listed (not shown) in the preview, to show it again */
					MapCanvas.Bounds b = new MapCanvas.Bounds(pageW, pageH);
					int n = occupied.size();
					draw.accept(b);
					occupied.subList(n, occupied.size()).clear();
					double[] r = b.rect(2 * k);
					if (r != null) {
						elements.put(name, new Element(r, edits.getOrDefault(name, r), null));
					}
				}
				return;
			}
			int n = occupied.size();
			MapCanvas.Bounds b = new MapCanvas.Bounds(pageW, pageH);
			draw.accept(b);
			List<double[]> added = new ArrayList<>(occupied.subList(n, occupied.size()));
			occupied.subList(n, occupied.size()).clear();
			double[] r = b.rect(2 * k);
			if (r == null) {
				return;
			}
			double[] t = edits.getOrDefault(name, r);
			double sx = t[2] / r[2], sy = t[3] / r[3], tx = t[0] - sx * r[0], ty = t[1] - sy * r[1];
			for (double[] o : added) {
				occupied.add(new double[] { sx * o[0] + tx, sy * o[1] + ty, sx * o[2], sy * o[3] });
			}
			if (elements != null && TEXT_ELEMENTS.contains(name) && !textOverlays.contains(name) && textsToOverlays(name, full, sx, sy, tx, ty)) {
				return;
			}
			if (elements != null) {
				/* The preview: drawn later as an overlay */
				elements.put(name, new Element(r, t, draw));
				return;
			}
			c.pushTransform(sx, sy, tx, ty);
			draw.accept(c);
			c.popTransform();
			occupied.subList(n + added.size(), occupied.size()).clear();
		}

		/*
		 * The preview: the texts of the element become text overlays (to edit them),
		 * the rest an element as before; false if it has no texts
		 */
		private boolean textsToOverlays(String name, java.util.function.Consumer<MapCanvas> full, double sx, double sy, double tx, double ty) {
			MapCanvas.WithoutTexts texts = new MapCanvas.WithoutTexts(null);
			int n = occupied.size();
			texts.pushTransform(sx, sy, tx, ty);
			full.accept(texts);
			texts.popTransform();
			occupied.subList(n, occupied.size()).clear();
			if (texts.texts.isEmpty()) {
				return false;
			}
			for (MapCanvas.Text t : texts.texts) {
				capturedTexts.add(new Object[] { name, t });
			}
			textOverlays.add(name);
			java.util.function.Consumer<MapCanvas> rest = cc -> full.accept(new MapCanvas.WithoutTexts(cc));
			MapCanvas.Bounds b = new MapCanvas.Bounds(pageW, pageH);
			rest.accept(b);
			occupied.subList(n, occupied.size()).clear();
			double[] r = b.rect(2 * k);
			if (r != null) {
				elements.put(name, new Element(r, new double[] { sx * r[0] + tx, sy * r[1] + ty, sx * r[2], sy * r[3] }, rest));
			}
			return true;
		}

		/* A text of the page as a text overlay of the preview (scale pixels per point), exported as it is edited */
		private static TextRoi textOverlay(String element, MapCanvas.Text t, double scale) {
			java.awt.Font font = MapCanvas.textFont(t.family(), t.bold(), t.italic(), (float) (t.size() * scale));
			java.awt.font.LineMetrics lm = font.getLineMetrics("Ag", new java.awt.font.FontRenderContext(null, true, true));
			/* As the export of text overlays: the first baseline one line height minus the descent below the top */
			double top = t.y() * scale - (lm.getAscent() + lm.getDescent() + lm.getLeading()) + lm.getDescent();
			/* Left aligned (centered texts move while they are edited): the left of the text with the widths of the page */
			double w = MapCanvas.textWidth(t.text(), t.family(), t.bold(), t.size()) * scale;
			double left = t.x() * scale - (t.anchor() == Anchor.MIDDLE ? w / 2 : t.anchor() == Anchor.END ? w : 0);
			TextRoi roi = new TextRoi(left, top, t.text(), font);
			roi.setLocation(left, top);
			Color c = t.color();
			roi.setStrokeColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round(255 * Math.max(0, Math.min(1, t.alpha())))));
			roi.setName(TEXT_PREFIX + element);
			return roi;
		}

		/* ---------------------------------------------------------- scale */

		/* The ground distance (meters if known) of a point on the page at the center of the map, and if in meters */
		private double[] groundPerPoint() {
			double cx = src.x + src.width / 2.0, cy = src.y + src.height / 2.0, d = Math.max(1, src.width / 10.0);
			double[] m0 = g.map(cx, cy), m1 = g.map(cx + d, cy);
			double[] l0 = g.lonLat(m0[0], m0[1]), l1 = g.lonLat(m1[0], m1[1]);
			if (l0 != null && l1 != null) {
				return new double[] { GeoMeasure.distance(l0[0], l0[1], l1[0], l1[1]) / (d * s), 1 };
			}
			return new double[] { Math.hypot(m1[0] - m0[0], m1[1] - m0[1]) / (d * s), "m".equals(g.unit) ? 1 : 0 };
		}

		/* The map scale 1 : n of the printed page (0 if not in meters) */
		private double scaleDenominator() {
			double[] gp = groundPerPoint();
			return gp[1] == 1 && gp[0] > 0 ? gp[0] / (0.0254 / 72) : 0;
		}

		/* The width of the scale bar with its texts (for a card) */
		private double scaleWidth(double maxWidth) {
			double[] gp = groundPerPoint();
			if (!(gp[0] > 0)) {
				return 0;
			}
			double value = scaleValue(maxWidth, gp[0]);
			double w = set.scaleBar ? value / gp[0] : 0;
			double n = scaleDenominator();
			if (set.scaleText && n > 0) {
				w = Math.max(w, MapCanvas.textWidth("1 : " + group(round(n)), family(), false, 6.8 * k));
			}
			return w;
		}

		/* The length of the bar in ground units: 1, 2 or 5 * 10^n */
		private static double scaleValue(double maxWidth, double per) {
			double value = GeoCanvas.nice(maxWidth * per * 0.95);
			while (value / per > maxWidth && value > 0) {
				value = GeoCanvas.nice(value * 0.6);
			}
			return value;
		}

		/* A scale bar with its labels (and the map scale) of at most the width, from (x, y) at the top */
		private void scaleBar(MapCanvas c, double x, double y, double maxWidth, Anchor anchor, Color ink, boolean compact) {
			double[] gp = groundPerPoint();
			double per = gp[0];
			boolean meters = gp[1] == 1;
			if (!(per > 0)) {
				return;
			}
			double value = scaleValue(maxWidth, per);
			double len = value / per;
			double x0 = anchor == Anchor.START ? x : anchor == Anchor.MIDDLE ? x - len / 2 : x - len;
			boolean km = meters && value >= 1000;
			String unit = meters ? (km ? "km" : "m") : g.unit;
			double size = 6.8 * k;
			Family fam = family();
			Color light = ink.getRed() > 128 ? new Color(0x14181e) : Color.WHITE;
			double barY = y + size + 3 * k, h = (st.classic ? 4.5 : 3.6) * k;
			if (set.scaleBar) {
				int parts = st.minimal ? 1 : 4;
				for (int i = 0; i < parts; i++) {
					double a = x0 + len * i / parts, b = x0 + len * (i + 1) / parts;
					c.draw(new Shape().rect(a, barY, b - a, h), Paint.fill(i % 2 == 0 ? ink : light, 1));
				}
				c.draw(new Shape().rect(x0, barY, len, h), Paint.stroke(ink, 0.6 * k, 1));
				/* The labels: 0, the half and the length with the unit */
				double[] at = st.minimal ? new double[] { 0, 1 } : new double[] { 0, 0.5, 1 };
				if (at.length == 3) {
					/* The half only if it does not touch the labels at the ends (a short bar, e.g. on a small page) */
					double w0 = MapCanvas.textWidth("0", fam, false, size), wh = MapCanvas.textWidth(plain(km ? value / 2000 : value / 2), fam, false, size);
					double w1 = MapCanvas.textWidth(plain(km ? value / 1000 : value) + (unit.isEmpty() ? "" : " " + unit), fam, false, size);
					double free0 = len / 2 - wh / 2 - (compact ? w0 : w0 / 2), free1 = len / 2 - wh / 2 - (compact ? w1 : w1 / 2);
					if (Math.min(free0, free1) < 3 * k) {
						at = new double[] { 0, 1 };
					}
				}
				for (double t : at) {
					double v = value * t;
					String label = plain(km ? v / 1000 : v);
					if (t == 1) {
						label += unit.isEmpty() ? "" : " " + unit;
					}
					c.text(label, x0 + len * t, y + size, fam, false, false, size, t == 1 && compact ? Anchor.END : t == 0 && compact ? Anchor.START : Anchor.MIDDLE,
							ink, 1, 0);
				}
			}
			if (set.scaleText) {
				double n = scaleDenominator();
				if (n > 0) {
					String t = (st.classic ? "Scale " : "") + "1 : " + group(round(n));
					double ty = (set.scaleBar ? barY + h + size + 3 * k : y + size);
					double tx = anchor == Anchor.START ? x0 : anchor == Anchor.MIDDLE ? x : x;
					c.text(t, tx, ty, fam, false, st.classic, size, anchor, ink, st.classic ? 1 : 0.85, 0);
				}
			}
		}

		/* A number without needless decimals */
		private static String plain(double v) {
			String t = String.format(Locale.ROOT, "%.3f", v).replaceAll("0+$", "");
			return t.endsWith(".") ? t.substring(0, t.length() - 1) : t;
		}

		private static long round(double n) {
			double p = Math.pow(10, Math.max(0, Math.floor(Math.log10(n)) - 2));
			return Math.round(n / p) * (long) p;
		}

		private static String group(long n) {
			return String.format(Locale.ROOT, "%,d", n).replace(',', ' ');
		}

		/* ---------------------------------------------------------- north */

		/* The direction of the north at the center of the map (degrees clockwise from up) */
		private double northAngle() {
			double cx = src.x + src.width / 2.0, cy = src.y + src.height / 2.0;
			double[] m = g.map(cx, cy);
			double[] ll = g.lonLat(m[0], m[1]);
			if (ll == null) {
				return 0;
			}
			double d = Math.max(1e-5, Math.abs(g.pixelSize()) * src.height * 0.05 / 111000.0 * (g.geographic ? 111000 : 1));
			double[] m2 = g.fromLonLat(ll[0], Math.min(89.9, ll[1] + Math.min(d, 0.5)));
			if (m2 == null) {
				return 0;
			}
			double[] p = g.pixel(m2[0], m2[1]);
			return Math.toDegrees(Math.atan2(p[0] - cx, -(p[1] - cy)));
		}

		private void compass(MapCanvas c, double cx, double cy, double r) {
			double a = Math.toRadians(northAngle());
			Color ink = st.classic ? st.ink : st.cardInk;
			Color light = ink.getRed() > 128 ? new Color(0x14181e) : Color.WHITE;
			Family fam = family();
			switch (compass) {
			case ROSE -> {
				c.draw(new Shape().circle(cx, cy, r * 0.62), Paint.stroke(ink, 0.5 * k, 1));
				c.draw(new Shape().circle(cx, cy, r * 0.56), Paint.stroke(ink, 0.3 * k, 1));
				for (int i = 0; i < 8; i++) {
					double len = i % 2 == 0 ? r * 0.92 : r * 0.5, wid = i % 2 == 0 ? r * 0.16 : r * 0.11;
					double d = a + Math.toRadians(45 * i);
					double[] tip = rot(cx, cy, 0, -len, d), lft = rot(cx, cy, -wid, -wid, d), rgt = rot(cx, cy, wid, -wid, d);
					Color dark = i == 0 ? st.accent : ink;
					c.draw(new Shape().moveTo(cx, cy).lineTo(tip[0], tip[1]).lineTo(lft[0], lft[1]).close(), Paint.fill(dark, 1));
					c.draw(new Shape().moveTo(cx, cy).lineTo(tip[0], tip[1]).lineTo(rgt[0], rgt[1]).close(), Paint.fill(light, 1).withStroke(dark, 0.4 * k, 1));
				}
				String[] names = { "N", "E", "S", "W" };
				for (int i = 0; i < 4; i++) {
					double[] p = rot(cx, cy, 0, -(r * 0.92 + (i == 0 ? 7 : 5) * k), a + Math.toRadians(90 * i));
					double size = (i == 0 ? 9 : 6.5) * k;
					c.text(names[i], p[0], p[1] + size * 0.36, fam, i == 0, false, size, Anchor.MIDDLE, ink, 1, 0);
				}
			}
			case MINIMAL -> {
				double[] top = rot(cx, cy, 0, -r * 0.7, a), bot = rot(cx, cy, 0, r * 0.75, a);
				c.draw(new Shape().moveTo(bot[0], bot[1]).lineTo(top[0], top[1]), Paint.stroke(ink, 0.9 * k, 1));
				double[] l = rot(cx, cy, -r * 0.22, -r * 0.3, a), rr = rot(cx, cy, r * 0.22, -r * 0.3, a), t2 = rot(cx, cy, 0, -r * 0.8, a);
				c.draw(new Shape().moveTo(t2[0], t2[1]).lineTo(l[0], l[1]).lineTo(rr[0], rr[1]).close(), Paint.fill(ink, 1));
				double[] n = rot(cx, cy, 0, -r * 0.8 - 7 * k, a);
				c.text("N", n[0], n[1] + 3.3 * k, fam, true, false, 9 * k, Anchor.MIDDLE, ink, 1, 0);
			}
			default -> {
				double[] tip = rot(cx, cy, 0, -r * 0.72, a), lft = rot(cx, cy, -r * 0.42, r * 0.62, a), rgt = rot(cx, cy, r * 0.42, r * 0.62, a),
						notch = rot(cx, cy, 0, r * 0.3, a);
				c.draw(new Shape().moveTo(tip[0], tip[1]).lineTo(lft[0], lft[1]).lineTo(notch[0], notch[1]).close(), Paint.fill(ink, 1));
				c.draw(new Shape().moveTo(tip[0], tip[1]).lineTo(rgt[0], rgt[1]).lineTo(notch[0], notch[1]).close(),
						Paint.fill(light, 1).withStroke(ink, 0.6 * k, 1));
				double[] n = rot(cx, cy, 0, -r * 0.72 - 6.5 * k, a);
				c.text("N", n[0], n[1] + 3.2 * k, fam, true, false, 8.5 * k, Anchor.MIDDLE, ink, 1, 0);
			}
			}
		}

		/* A point (dx, dy) around the center turned by a (clockwise) */
		private static double[] rot(double cx, double cy, double dx, double dy, double a) {
			double cos = Math.cos(a), sin = Math.sin(a);
			return new double[] { cx + dx * cos - dy * sin, cy + dx * sin + dy * cos };
		}

		/* ---------------------------------------------------------- legend */

		private boolean hasLegend() {
			return !entries.isEmpty() || !classes.isEmpty() || ramp != null;
		}

		/* The legend in a card (modern) or box (classic) at the bottom right of the map */
		private void legendBox(MapCanvas c) {
			if (!hasLegend()) {
				return;
			}
			double size = legendSize(), row = size * 1.75, sw = 12 * k;
			Family fam = family();
			String head = st.classic ? "LEGEND" : "Legend";
			double w = MapCanvas.textWidth(head, fam, true, size * 1.05);
			for (Entry e : allEntries()) {
				w = Math.max(w, sw + 6 * k + MapCanvas.textWidth(e.label, fam, false, size));
			}
			if (ramp != null) {
				w = Math.max(w, Math.max(110 * k, MapCanvas.textWidth(rampTitle, fam, false, size)));
			}
			w = Math.min(w, mw * 0.45);
			double h = size * 1.9 + allEntries().size() * row + (ramp != null ? size * 1.6 + 26 * k : 0);
			double pad = 9 * k;
			double x = mx + mw - w - 2 * pad - 8 * k, y = my + mh - h - 2 * pad - 8 * k;
			occupied.add(new double[] { x - 4 * k, y - 4 * k, w + 2 * pad + 8 * k, h + 2 * pad + 8 * k });
			if (st.classic) {
				c.draw(new Shape().rect(x, y, w + 2 * pad, h + 2 * pad), Paint.fill(st.card, st.cardAlpha).withStroke(st.ink, 0.8 * k, 1));
				c.draw(new Shape().rect(x + 2.5 * k, y + 2.5 * k, w + 2 * pad - 5 * k, h + 2 * pad - 5 * k), Paint.stroke(st.ink, 0.3 * k, 1));
			} else {
				c.draw(new Shape().roundRect(x, y, w + 2 * pad, h + 2 * pad, 6 * k), Paint.fill(st.card, st.cardAlpha));
			}
			legendContent(c, x + pad, y + pad, w, head, st.classic ? st.ink : st.cardInk);
		}

		/* The legend in a panel (no box) from y; returns the bottom */
		private double legendPanel(MapCanvas c, double x, double y, double w) {
			if (!hasLegend()) {
				return y;
			}
			String head = st.classic ? "LEGEND" : "Legend";
			return legendContent(c, x, y, w, head, st.ink);
		}

		private List<Entry> allEntries() {
			List<Entry> all = new ArrayList<>(entries);
			all.addAll(classes);
			return all;
		}

		/* The heading, the entries and the ramp; returns the bottom */
		private double legendContent(MapCanvas c, double x, double y, double w, String head, Color ink) {
			double size = legendSize(), row = size * 1.75, sw = 12 * k;
			Family fam = family();
			y += size * 1.05;
			c.text(head, x, y, fam, true, false, size * 1.05, Anchor.START, ink, 1, 0);
			y += size * 0.85;
			for (Entry e : allEntries()) {
				symbol(c, e, x, y + row * 0.5 - sw * 0.35, sw, sw * 0.7);
				c.text(fit(e.label, fam, size, w - sw - 6 * k), x + sw + 6 * k, y + row * 0.5 + size * 0.35, fam, false, false, size, Anchor.START, ink, 1, 0);
				y += row;
			}
			if (ramp != null) {
				y += size * 1.2;
				c.text(fit(rampTitle, fam, size, w), x, y, fam, false, false, size, Anchor.START, ink, 0.85, 0);
				y += 4 * k;
				double bw = Math.min(w, 150 * k), bh = 8 * k;
				for (int i = 0; i < ramp.length; i++) {
					double a = x + bw * i / ramp.length, b = x + bw * (i + 1) / ramp.length + 0.3;
					c.draw(new Shape().rect(a, y, b - a, bh), Paint.fill(ramp[i], 1));
				}
				c.draw(new Shape().rect(x, y, bw, bh), Paint.stroke(ink, 0.4 * k, 0.6));
				double step = Math.abs(rampMax - rampMin) / 4;
				c.text(GeoCanvas.number(rampMin, step), x, y + bh + size * 1.1, fam, false, false, size * 0.9, Anchor.START, ink, 1, 0);
				c.text(GeoCanvas.number(rampMax, step), x + bw, y + bh + size * 1.1, fam, false, false, size * 0.9, Anchor.END, ink, 1, 0);
				y += bh + size * 1.6;
			}
			return y;
		}

		/* The legend as a row below the map */
		private double belowLegendHeight(double width) {
			if (!hasLegend()) {
				return 0;
			}
			int rows = belowRows(width);
			return legendSize() * 1.8 * rows + (ramp != null ? 30 * k : 0);
		}

		private int belowRows(double width) {
			double size = legendSize(), sw = 12 * k, x = 0;
			int rows = allEntries().isEmpty() ? 0 : 1;
			for (Entry e : allEntries()) {
				double w = sw + 5 * k + MapCanvas.textWidth(e.label, family(), false, size) + 16 * k;
				if (x + w > width && x > 0) {
					rows++;
					x = 0;
				}
				x += w;
			}
			return rows;
		}

		private void belowLegend(MapCanvas c, double x0, double y, double width) {
			if (!hasLegend()) {
				return;
			}
			double size = legendSize(), sw = 12 * k, row = size * 1.8, x = x0;
			Family fam = family();
			for (Entry e : allEntries()) {
				double w = sw + 5 * k + MapCanvas.textWidth(e.label, fam, false, size) + 16 * k;
				if (x + w > x0 + width && x > x0) {
					x = x0;
					y += row;
				}
				symbol(c, e, x, y + row * 0.5 - sw * 0.35, sw, sw * 0.7);
				c.text(e.label, x + sw + 5 * k, y + row * 0.5 + size * 0.35, fam, false, false, size, Anchor.START, st.ink, 1, 0);
				x += w;
			}
			if (ramp != null) {
				y += allEntries().isEmpty() ? 0 : row;
				double bw = Math.min(width * 0.5, 180 * k), bh = 7 * k;
				c.text(rampTitle, x0, y + size, fam, false, false, size, Anchor.START, st.ink, 0.85, 0);
				double bx = x0 + MapCanvas.textWidth(rampTitle, fam, false, size) + 10 * k;
				for (int i = 0; i < ramp.length; i++) {
					double a = bx + bw * i / ramp.length, b = bx + bw * (i + 1) / ramp.length + 0.3;
					c.draw(new Shape().rect(a, y + size * 0.1, b - a, bh), Paint.fill(ramp[i], 1));
				}
				double step = Math.abs(rampMax - rampMin) / 4;
				c.text(GeoCanvas.number(rampMin, step), bx, y + bh + size * 1.3, fam, false, false, size * 0.9, Anchor.START, st.ink, 1, 0);
				c.text(GeoCanvas.number(rampMax, step), bx + bw, y + bh + size * 1.3, fam, false, false, size * 0.9, Anchor.END, st.ink, 1, 0);
			}
		}

		/* The symbol of an entry: an area (box), a line or a point */
		private void symbol(MapCanvas c, Entry e, double x, double y, double w, double h) {
			switch (e.kind) {
			case 1 -> c.draw(new Shape().moveTo(x, y + h * 0.7).curveTo(x + w * 0.35, y - h * 0.1, x + w * 0.65, y + h * 1.1, x + w, y + h * 0.3),
					Paint.stroke(e.color, 1.4 * k, 1));
			case 2 -> c.draw(new Shape().circle(x + w / 2, y + h / 2, 2.8 * k), Paint.fill(e.color, 1).withStroke(st.page.getRed() < 100 ? Color.BLACK : Color.WHITE,
					0.6 * k, 1));
			default -> {
				boolean raster = classes.contains(e);
				Paint p = Paint.fill(e.color, raster ? 1 : (st.classic ? 0.25 : 0.3));
				p.withStroke(raster ? new Color(0, 0, 0) : e.color, raster ? 0.3 * k : 0.9 * k, raster ? 0.4 : 1);
				c.draw(st.classic ? new Shape().rect(x, y, w, h) : new Shape().roundRect(x, y, w, h, 1.5 * k), p);
			}
			}
		}

		/* A text shortened with an ellipsis to the width */
		private static String fit(String t, Family fam, double size, double width) {
			if (MapCanvas.textWidth(t, fam, false, size) <= width) {
				return t;
			}
			String s = t;
			while (s.length() > 1 && MapCanvas.textWidth(s + "\u2026", fam, false, size) > width) {
				s = s.substring(0, s.length() - 1);
			}
			return s + "\u2026";
		}
	}

	/* ========================================================== plots */

	/** Adds a plot (e.g., of R or Python) or an image as an overlay to the map preview, to move and resize. */
	static void addPlot(Shell shell) {
		String title = "Add a Plot or Image to the Map Preview";
		ImagePlus cur = ij.WindowManager.getCurrentImage();
		Preview p = cur == null ? null : PREVIEWS.get(cur);
		if (p == null) {
			GeoAnalysis.info(shell, title, "Please create a map preview first (Map Layout with the format \"Preview in ImageJ\"). "
					+ "Then add plots or images, move and resize them and export the preview with Map Layout.");
			return;
		}
		List<ImagePlus> images = new ArrayList<>();
		List<String> items = new ArrayList<>();
		int[] ids = ij.WindowManager.getIDList();
		if (ids != null) {
			for (int id : ids) {
				ImagePlus i = ij.WindowManager.getImage(id);
				if (i != null && i != cur && !PREVIEWS.containsKey(i) && i != p.source) {
					images.add(i);
					items.add(i.getTitle());
				}
			}
		}
		int rIndex = items.size();
		items.add("R: the current plot (as SVG)");
		items.add("Python: the current figure of matplotlib (as SVG)");
		items.add("An image or SVG file (below)");
		items.add("The 3D view as displayed (e.g., a 3D plot of the terrain)");
		GeoOptionsDialog d = new GeoOptionsDialog(shell, title, "A plot of R or Python (transferred as SVG: vectors in the SVG export), an image or an SVG file "
				+ "or an image as an overlay of the preview: double-click it to move and resize it; Map Layout exports it with the map.", "Add");
		int source = d.choice("Plot or image:", items.toArray(new String[0]), 0, null);
		d.fix(source);
		int file = d.file("File (SVG, PNG, JPEG, TIFF, ...):", "E.g., a plot of R (svg(), png()) or of Python (matplotlib savefig)");
		int width = d.text("Width (% of the page):", "35", null);
		int white = d.check("White background transparent", false, "The white pixels transparent (e.g., the background of a plot over the map)");
		if (d.open() != Window.OK) {
			return;
		}
		int index = d.index(source);
		double percent = Math.max(1, Math.min(100, d.number(width, 35)));
		boolean transparent = d.bool(white);
		if (index == rIndex + 3) {
			/* The image of the 3D view (a frame drawn now) */
			java.awt.image.BufferedImage bi;
			try {
				bi = com.eco.bio7.spatial.Plot3D.viewImage(5000);
			} catch (IllegalStateException e) {
				GeoAnalysis.info(shell, title, e.getMessage());
				return;
			}
			place(shell, cur, p, null, bi, "3D view", percent, transparent);
			return;
		}
		if (index == rIndex || index == rIndex + 1) {
			boolean r = index == rIndex;
			/* R or Python writes the SVG (not in the UI thread: they may be busy) */
			Thread t = new Thread(() -> {
				String error;
				String out = null;
				try {
					java.io.File f = java.io.File.createTempFile("map_plot", ".svg");
					f.deleteOnExit();
					out = f.getAbsolutePath();
					error = r ? rPlot(out) : pythonFigure(out);
				} catch (Exception e) {
					error = e.getMessage();
				}
				String fe = error, ff = out;
				shell.getDisplay().asyncExec(() -> {
					if (fe != null) {
						GeoAnalysis.info(shell, title, fe);
					} else if (ij.WindowManager.getImage(cur.getID()) == null) {
						GeoAnalysis.info(shell, title, "The map preview was closed.");
					} else {
						place(shell, cur, p, ff, null, r ? "R plot" : "Python figure", percent, transparent);
					}
				});
			}, "Map plot");
			t.setDaemon(true);
			t.start();
			return;
		}
		if (index < images.size()) {
			ImagePlus plot = images.get(index);
			place(shell, cur, p, null, (plot.getOverlay() != null ? plot.flatten() : plot).getBufferedImage(), plot.getTitle(), percent, transparent);
		} else {
			String f = d.get(file).trim();
			if (f.isEmpty()) {
				GeoAnalysis.info(shell, title, "Please choose a file.");
				return;
			}
			if (f.toLowerCase(Locale.ROOT).endsWith(".svg")) {
				place(shell, cur, p, f, null, Path.of(f).getFileName().toString(), percent, transparent);
			} else {
				ImagePlus i = ij.IJ.openImage(f);
				if (i == null) {
					GeoAnalysis.info(shell, title, "The file could not be read: " + f);
					return;
				}
				place(shell, cur, p, null, i.getBufferedImage(), Path.of(f).getFileName().toString(), percent, transparent);
			}
		}
	}

	/* Writes the current plot of R as SVG (in R a copy of the current device); returns an error or null */
	private static String rPlot(String file) {
		com.eco.bio7.rbridge.backend.RBackend c = com.eco.bio7.rbridge.RBridge.getBackend();
		if (c == null) {
			return "R is not running.";
		}
		String path = file.replace("\\", "/").replace("'", "\\'");
		try {
			com.eco.bio7.rffm.RValue v = c.withTimeout(30_000).eval("local({ if (dev.cur() == 1) return('none'); cur <- dev.cur(); "
					+ "on.exit(if (cur %in% dev.list()) dev.set(cur)); s <- dev.size('in'); "
					+ "if (!capabilities('cairo')) return('cairo'); dev.copy(svg, filename = '" + path + "', width = s[1], height = s[2]); dev.off(); 'ok' })");
			String r = v.firstString();
			return switch (r) {
			case "ok" -> null;
			case "none" -> "R has no plot. Please plot in R first.";
			case "cairo" -> "R can't write SVG (no cairo). Please save the plot as PNG and add the file.";
			default -> r;
			};
		} catch (Exception e) {
			return "The plot of R could not be transferred: " + e.getMessage();
		}
	}

	/* Writes the current figure of matplotlib as SVG; returns an error or null */
	private static String pythonFigure(String file) {
		com.eco.bio7.pyffm.PySession s = com.eco.bio7.pybridge.EmbeddedPython.session();
		if (s == null) {
			return "Python is not running.";
		}
		int figure = com.eco.bio7.pybridge.PythonPlotView.currentFigure();
		int[] open = s.openFigures();
		if (figure == 0 && open.length > 0) {
			figure = open[open.length - 1];
		}
		if (figure == 0) {
			return "Python has no figure. Please plot with matplotlib first.";
		}
		try {
			s.saveFigure(figure, Path.of(file), "svg", 0);
			return null;
		} catch (Exception e) {
			return "The figure of Python could not be transferred: " + e.getMessage();
		}
	}

	/* Adds the plot (an SVG file or an image) to the preview, in the middle, percent of the page wide */
	private static void place(Shell shell, ImagePlus cur, Preview p, String svgFile, java.awt.image.BufferedImage bi, String name, double percent,
			boolean transparent) {
		String title = "Add a Plot or Image to the Map Preview";
		double pageW = p.pageW, scale = p.scale;
		double w = pageW * percent / 100;
		if (svgFile != null) {
			java.awt.Dimension sz = svgSize(svgFile);
			if (sz == null) {
				GeoAnalysis.info(shell, title, "The SVG file could not be read: " + svgFile);
				return;
			}
			/* For the preview twice its pixels (the export renders the SVG again) */
			int pw = (int) Math.round(w * scale * 2), ph = (int) Math.round(pw * (double) sz.height / sz.width);
			bi = renderSvg(svgFile, pw, ph);
			if (bi == null) {
				GeoAnalysis.info(shell, title, "The SVG file could not be read: " + svgFile);
				return;
			}
		}
		if (bi.getWidth() > 4000 || bi.getHeight() > 4000) {
			double r = 4000.0 / Math.max(bi.getWidth(), bi.getHeight());
			java.awt.image.BufferedImage small = new java.awt.image.BufferedImage((int) (bi.getWidth() * r), (int) (bi.getHeight() * r),
					java.awt.image.BufferedImage.TYPE_INT_ARGB);
			java.awt.Graphics2D g = small.createGraphics();
			g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
			g.drawImage(bi, 0, 0, small.getWidth(), small.getHeight(), null);
			g.dispose();
			bi = small;
		}
		java.awt.image.BufferedImage argb = new java.awt.image.BufferedImage(bi.getWidth(), bi.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
		java.awt.Graphics2D g = argb.createGraphics();
		g.drawImage(bi, 0, 0, null);
		g.dispose();
		if (transparent) {
			for (int y = 0; y < argb.getHeight(); y++) {
				for (int x = 0; x < argb.getWidth(); x++) {
					int v = argb.getRGB(x, y);
					if ((v >> 16 & 255) > 245 && (v >> 8 & 255) > 245 && (v & 255) > 245) {
						argb.setRGB(x, y, v & 0x00ffffff);
					}
				}
			}
		}
		double rw = w * scale, rh = rw * argb.getHeight() / argb.getWidth();
		/*
		 * A large bitmap (e.g., the 3D view of a Retina display): the preview draws a
		 * copy of twice its displayed size (fast), the export the full image of a file
		 */
		String imageFile = null;
		int dw = (int) Math.max(1, Math.round(rw * 2)), dh = (int) Math.max(1, Math.round(rh * 2));
		if (svgFile == null && argb.getWidth() > dw * 1.25) {
			try {
				java.io.File file = java.io.File.createTempFile("map_image", ".png");
				file.deleteOnExit();
				javax.imageio.ImageIO.write(argb, "png", file);
				imageFile = file.getAbsolutePath();
				java.awt.image.BufferedImage small = new java.awt.image.BufferedImage(dw, dh, java.awt.image.BufferedImage.TYPE_INT_ARGB);
				java.awt.Graphics2D sg = small.createGraphics();
				sg.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
				sg.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY);
				/* In steps of halves (a sharp copy, not only the nearest pixels of a bicubic step) */
				java.awt.image.BufferedImage src = argb;
				while (src.getWidth() / 2 >= dw) {
					java.awt.image.BufferedImage half = new java.awt.image.BufferedImage(src.getWidth() / 2, Math.max(1, src.getHeight() / 2), java.awt.image.BufferedImage.TYPE_INT_ARGB);
					java.awt.Graphics2D hg = half.createGraphics();
					hg.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
					hg.drawImage(src, 0, 0, half.getWidth(), half.getHeight(), null);
					hg.dispose();
					src = half;
				}
				sg.drawImage(src, 0, 0, dw, dh, null);
				sg.dispose();
				argb = small;
			} catch (IOException e) {
				/* The full image in the element */
				imageFile = null;
			}
		}
		Overlay ov = cur.getOverlay();
		if (ov == null) {
			ov = new Overlay();
			cur.setOverlay(ov);
		}
		/* Each further plot a bit lower right (not exactly over the last one) */
		int plots = 0;
		for (Roi r : ov.toArray()) {
			plots += r.getName() != null && r.getName().startsWith("Plot: ") ? 1 : 0;
		}
		double step = 24 * scale * (plots % 8);
		double rx = Math.min(cur.getWidth() - rw, (cur.getWidth() - rw) / 2 + step), ry = Math.min(cur.getHeight() - rh, (cur.getHeight() - rh) / 2 + step);
		rx = Math.max(0, rx);
		ry = Math.max(0, ry);
		ij.gui.ImageRoi roi = new ij.gui.ImageRoi((int) rx, (int) ry, argb);
		roi.setBounds(new java.awt.geom.Rectangle2D.Double(Math.floor(rx), Math.floor(ry), Math.max(1, Math.round(rw)), Math.max(1, Math.round(rh))));
		roi.setName("Plot: " + name);
		if (svgFile != null) {
			roi.setProperty(SVG_FILE, svgFile);
		}
		if (imageFile != null) {
			roi.setProperty(IMAGE_FILE, imageFile);
		}
		if (transparent) {
			roi.setProperty(WHITE, "true");
		}
		/* Only an overlay element (double-click to move and resize it, as the other elements) */
		ov.add(roi);
		cur.updateAndDraw();
	}

	/*
	 * A copy of an overlay element. Not clone() for images: it sets the image
	 * again and so loses the size of a resized plot (and the transparency).
	 */
	private static Roi copy(Roi r) {
		if (!(r instanceof ij.gui.ImageRoi ir)) {
			return (Roi) r.clone();
		}
		ImageProcessor ip = ir.getProcessor();
		ColorProcessor cp = (ColorProcessor) (ip instanceof ColorProcessor ? ip : ip.convertToColorProcessor());
		java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(cp.getWidth(), cp.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
		bi.setRGB(0, 0, cp.getWidth(), cp.getHeight(), (int[]) cp.getPixels(), 0, cp.getWidth());
		java.awt.geom.Rectangle2D b = ir.getFloatBounds();
		ij.gui.ImageRoi c = new ij.gui.ImageRoi((int) b.getX(), (int) b.getY(), bi);
		c.setBounds(new java.awt.geom.Rectangle2D.Double(b.getX(), b.getY(), b.getWidth(), b.getHeight()));
		c.setOpacity(ir.getOpacity());
		c.setName(ir.getName());
		for (String key : new String[] { SVG_FILE, IMAGE_FILE, WHITE }) {
			if (ir.getProperty(key) != null) {
				c.setProperty(key, ir.getProperty(key));
			}
		}
		return c;
	}

	/* The parser of SVG warns about CSS it ignores (e.g., the * rule of matplotlib): only errors */
	private static final java.util.logging.Logger JSVG_LOG = java.util.logging.Logger.getLogger("com.github.weisj.jsvg");
	static {
		JSVG_LOG.setLevel(java.util.logging.Level.SEVERE);
	}

	/* The size of an SVG file (null if it cannot be read) */
	private static java.awt.Dimension svgSize(String file) {
		try {
			com.github.weisj.jsvg.SVGDocument doc = MapGraphics.loadSvg(file);
			if (doc == null) {
				return null;
			}
			com.github.weisj.jsvg.view.FloatSize sz = doc.size();
			return new java.awt.Dimension(Math.max(1, Math.round(sz.width)), Math.max(1, Math.round(sz.height)));
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/* An SVG file rendered to w x h pixels (null if it cannot be read) */
	private static java.awt.image.BufferedImage renderSvg(String file, int w, int h) {
		try {
			com.github.weisj.jsvg.SVGDocument doc = MapGraphics.loadSvg(file);
			if (doc == null || w < 1 || h < 1) {
				return null;
			}
			java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
			java.awt.Graphics2D g = bi.createGraphics();
			g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			doc.render((java.awt.Component) null, g, new com.github.weisj.jsvg.view.ViewBox(0, 0, w, h));
			g.dispose();
			return bi;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/* ========================================================== helpers */

	/* The lines of a text wrapped to the width */
	private static String[] wrap(String text, Family fam, boolean bold, double size, double width) {
		if (text == null || text.isBlank()) {
			return new String[0];
		}
		List<String> lines = new ArrayList<>();
		for (String para : text.trim().split("\\s*(\\\\n|\\n)\\s*")) {
			StringBuilder line = new StringBuilder();
			for (String word : para.split("\\s+")) {
				String next = line.length() == 0 ? word : line + " " + word;
				if (MapCanvas.textWidth(next, fam, bold, size) > width && line.length() > 0) {
					lines.add(line.toString());
					line = new StringBuilder(word);
				} else {
					line = new StringBuilder(next);
				}
			}
			if (line.length() > 0) {
				lines.add(line.toString());
			}
		}
		return lines.toArray(new String[0]);
	}

	/* The color of a ROI: its stroke color, the color of its group, else the ROI color */
	private static Color color(Roi r) {
		Color c = r.getStrokeColor();
		if (c == null && r.getGroup() > 0) {
			c = Roi.getGroupColor(r.getGroup());
		}
		if (c == null) {
			c = Roi.getColor();
		}
		return new Color(c.getRGB() & 0xffffff);
	}

	/* 0 area, 1 line, 2 point */
	private static int kind(Roi r) {
		if (r instanceof PointRoi || r.getType() == Roi.POINT) {
			return 2;
		}
		return r.isLine() ? 1 : 0;
	}

	/* The attribution of a background map (property, the overlay text or the info) */
	static String attribution(ImagePlus imp) {
		Object p = imp.getProperty(GeoNewImage.ATTRIBUTION);
		if (p instanceof String s && !s.isBlank()) {
			return s;
		}
		Overlay ov = imp.getOverlay();
		if (ov != null) {
			for (Roi r : ov.toArray()) {
				if (r instanceof TextRoi t && "Map attribution".equals(t.getName())) {
					return t.getText().trim();
				}
			}
		}
		Object info = imp.getProperty("Info");
		if (info instanceof String s) {
			for (String line : s.split("\n")) {
				if (line.startsWith("Background map: ")) {
					return line.substring("Background map: ".length()).trim();
				}
			}
		}
		return null;
	}
}
