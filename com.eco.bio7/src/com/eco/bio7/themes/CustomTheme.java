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

package com.eco.bio7.themes;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import org.eclipse.swt.graphics.RGB;

/**
 * A custom Bio7 theme: a light or dark Bio7 theme as base and the colors of the
 * workbench, the toolbar artwork (an SVG or PNG image which fades over the main
 * toolbar) and the colors of the icons. A theme is stored in a folder
 * (theme.properties, the generated theme.css and the artwork image) and can be
 * exported as one file (*.bio7theme, a zip of the folder).
 */
public class CustomTheme {

	/** The theme ids start with the id of the Eclipse theme, so that Bio7 detects a dark theme. */
	public static final String DARK_ID = "org.eclipse.e4.ui.css.theme.e4_dark";
	public static final String LIGHT_ID = "org.eclipse.e4.ui.css.theme.e4_default";
	/*
	 * The Bio7 light theme of macOS with an own id (e4_default is also registered by
	 * org.eclipse.ui.themes, then its stylesheet wins), see lightThemeId()
	 */
	public static final String LIGHT_MAC_ID = "org.eclipse.e4.ui.css.theme.e4_default_bio7_mac";

	/**
	 * The id of the Bio7 light default theme in the theme engine: macOS has an own id,
	 * the other systems e4_default (the ids of the custom themes keep e4_default).
	 */
	public static String lightThemeId() {
		return "macosx".equals(org.eclipse.core.runtime.Platform.getOS()) ? LIGHT_MAC_ID : LIGHT_ID;
	}
	private static final String CUSTOM = ".custom.";

	public static final String PROPERTIES = "theme.properties";
	public static final String CSS = "theme.css";

	/* macOS: the groups are painted by GroupColors */
	private static final boolean COCOA = "cocoa".equals(org.eclipse.swt.SWT.getPlatform());

	/** The color slots (key, label). */
	public static final String[][] SLOTS = { { "background", "Window background" }, { "viewBackground", "View background" },
			{ "panelBackground", "View panels" }, { "text", "Text" }, { "tabRow", "Tab row" }, { "tabSelected", "Selected tab" },
			{ "tabText", "Tab text" }, { "tabSelectedText", "Selected tab text" }, { "viewToolbarText", "View toolbar text" }, { "tabBorder", "Tab border" }, { "toolbarTop", "Toolbar (top)" },
			{ "toolbarBottom", "Toolbar (bottom)" }, { "toolbarText", "Toolbar text" }, { "statusBar", "Status bar" },
			{ "iconColor", "Icon color" }, { "iconDetail", "Icon detail color" }, { "editorBackground", "Editor background" },
			{ "editorText", "Editor text" }, { "consoleBackground", "Console background" }, { "consoleText", "Console text" },
			{ "widgetBackground", "Buttons" }, { "widgetText", "Buttons text" }, { "fieldBackground", "Text fields" },
			{ "fieldText", "Text fields text" }, { "tabRowEnd", "Tab row (gradient end)" },
			{ "tabSelectedEnd", "Selected tab (gradient end)" }, { "tableHeader", "Table headers" },
			{ "tableHeaderText", "Table headers text" }, { "tableHeaderLine", "Table header lines" }, { "assistBackground", "Code completion" },
			{ "assistText", "Code completion text" }, { "groupBackground", "Groups" }, { "groupBorder", "Group border" },
			{ "inactiveSelection", "Selection (unfocused)" } };

	/** The artwork modes and the fade directions. */
	public static final String[] MODES = { "tile", "stretch" };
	/** The styles of the whole toolbar (flat color, gradient, raised with highlight and shadow). */
	public static final String[] STYLES = { "flat", "gradient", "raised" };
	public static final String[] STYLE_LABELS = { "Flat", "Gradient", "Raised" };
	/* The styles of the push buttons in the views (see ThemeButtons) */
	public static final String[] BUTTON_STYLES = { "native", "flat", "rounded", "round", "soft", "tinted", "glass", "milk", "modern" };
	public static final String[] BUTTON_STYLE_LABELS = { "Native (or the Bio7 view buttons style)", "Flat", "Rounded", "Round", "Soft raised", "Tinted raised",
			"Glass", "Milk glass", "Modern" };
	/* The icon styles ("": the icon style of the icon preferences, see IconColors) */
	public static final String[] ICON_STYLES = { "", "original", "one", "typical", "drawn" };
	public static final String[] ICON_STYLE_LABELS = { "From the icon preferences", "Original", "One color", "Typical colors",
			"Typical colors, drawn" };
	/** The tab rows below the first tab rows with the continuous artwork. */
	public static final String[] LOWER = { "band", "none", "tabs" };
	public static final String[] LOWER_LABELS = { "The picture (like the first tab rows)", "No artwork (the tab row color)",
			"The artwork of the view tabs (image, fade, opacity)" };
	/*
	 * The window layout of the theme (Eclipse 4.42, set in the preferences of the
	 * workbench, see WindowLayout): "" (the default) leaves the setting to the
	 * preferences, so the themes of older versions (without the properties) are not
	 * changed!
	 */
	/** The side of the perspective switcher (preference perspectiveSwitcherSide). */
	public static final String[] SWITCHER_SIDES = { "", "top", "left", "right", "bottom" };
	public static final String[] SWITCHER_SIDE_LABELS = { "As in the preferences", "Top (main toolbar)", "Left side", "Right side", "Bottom (status bar)" };
	/** Shown or hidden: the main toolbar (coolBarVisible) and the perspective bar (perspectiveBarVisible). */
	public static final String[] BAR_STATES = { "", "visible", "hidden" };
	public static final String[] BAR_STATE_LABELS = { "As in the preferences", "Shown", "Hidden" };
	public static final String[] FADES = { "none", "left", "right", "center", "edges" };
	public static final String[] FADE_LABELS = { "No fade", "Visible left, fades to the right", "Visible right, fades to the left",
			"Visible in the center", "Visible at both edges" };

	private final String folderName;
	private String name = "New Theme";
	private String author = "";
	/* The credit of the artwork (e.g., "Image: NASA/JPL-Caltech") and the page of its source, shown on the import */
	private String credit = "";
	private String creditUrl = "";
	private boolean dark = true;
	private final Map<String, RGB> colors = new LinkedHashMap<String, RGB>();
	/* The colors of the theme when it was installed, created or imported (for a reset)! */
	private final Map<String, RGB> originalColors = new LinkedHashMap<String, RGB>();
	private String artwork = "";
	private String mode = "tile";
	private int tileSize = 100;
	private int opacity = 60;
	private String fade = "left";
	private int fadeWidth = 70;
	private String style = "raised";
	/* The font of the views and the text font of the editors and the console ("" = the default, see FontData) */
	private String font = "";
	private String textFont = "";
	/*
	 * The height of the system font of the computer the fonts were chosen on (the
	 * sizes are scaled to the system font of the computer the theme is applied on,
	 * e.g., 13 on macOS, 9 on Windows): a theme without (e.g., the examples) is from
	 * macOS.
	 */
	private double fontReference = MAC_SYSTEM_FONT;
	/** The height of the system font of macOS (the reference of themes without a font reference). */
	public static final double MAC_SYSTEM_FONT = 13;
	private static volatile double systemFontHeight;
	/* The view tab rows: a gradient (to the gradient end colors) and the artwork of the toolbar */
	/* The style of the tab rows (see STYLES): flat, gradient or raised */
	private String tabStyle = "flat";
	/* The style of the push buttons in the views (see BUTTON_STYLES) */
	private String buttonStyle = "native";
	private String iconStyle = "";
	private boolean tabArtwork;
	/* The fade of the artwork in the tab rows (an own setting, see FADES) */
	private String tabFade = "center";
	private int tabFadeWidth = 70;
	/* The opacity of the artwork in the tab rows (an own setting) */
	private int tabOpacity = 60;
	/* An own image of the tab rows (a file in the theme folder) or "" for the image of the toolbar */
	private String tabImage = "";
	/* The toolbar artwork continues in the view tab rows (one picture, see ArtworkRenderer.Band) */
	private boolean artworkContinuous;
	/* The tab rows below the first tab rows with the continuous artwork (see LOWER) */
	private String tabsLower = "band";
	/* The opacity of the fill of the selected view tab (100: opaque, less: the tab row picture shines through) */
	private int tabSelectedOpacity = 100;
	/* The gaps of the window of the theme (see WindowGaps) or -1 for the gaps of the preferences */
	private int gapToolbar = -1;
	private int gapViews = -1;
	/* The window layout of the theme (see SWITCHER_SIDES, BAR_STATES), "": the preferences */
	private String switcherSide = "";
	private String mainToolbar = "";
	private String perspectiveBar = "";

	public CustomTheme(String folderName, boolean dark) {
		this.folderName = folderName;
		this.dark = dark;
		setDefaults();
	}

	/** The default colors of the Bio7 light or dark theme. */
	public void setDefaults() {
		colors.clear();
		if (dark) {
			put("background", "1e1e1e");
			put("viewBackground", "1e1e1e");
			put("panelBackground", "1e1e1e");
			put("text", "dddddd");
			put("tabRow", "252526");
			put("tabSelected", "1e1e1e");
			put("tabText", "dddddd");
			put("tabSelectedText", "f7f8f8");
			put("tabBorder", "4b4c4f");
			put("toolbarTop", "41464a");
			put("toolbarBottom", "1e1e1e");
			put("toolbarText", "ebe8e4");
			put("statusBar", "1e1e1e");
			put("iconColor", "dddddd");
			put("iconDetail", "2b2b2b");
			put("editorBackground", "1e1e1e");
			put("editorText", "cccccc");
			put("consoleBackground", "1e1e1e");
			put("consoleText", "cccccc");
			put("widgetBackground", "3c3c3c");
			put("widgetText", "dddddd");
			put("fieldBackground", "2b2b2b");
			put("fieldText", "dddddd");
			put("tabRowEnd", "252526");
			put("viewToolbarText", "cccccc");
			put("tableHeader", "2d2d30");
			put("tableHeaderText", "cccccc");
			put("tableHeaderLine", "4b4c4f");
			put("assistBackground", "2d2d30");
			put("assistText", "cccccc");
			put("groupBackground", "252526");
			put("groupBorder", "3c3c3c");
			put("inactiveSelection", "3a3d41");
			put("tabSelectedEnd", "1e1e1e");
		} else {
			put("background", "ffffff");
			put("viewBackground", "ffffff");
			put("panelBackground", "f4f4f4");
			put("text", "000000");
			put("tabRow", "eeeeee");
			/* The selected tab has the color of the view panel (like the dark theme)! */
			put("tabSelected", "f4f4f4");
			put("tabText", "333333");
			put("tabSelectedText", "000000");
			put("tabBorder", "b6bccc");
			put("toolbarTop", "f6f6f6");
			put("toolbarBottom", "e4e4e4");
			put("toolbarText", "000000");
			put("statusBar", "ececec");
			put("iconColor", "638d43");
			put("iconDetail", "ffffff");
			put("editorBackground", "ffffff");
			put("editorText", "000000");
			put("consoleBackground", "ffffff");
			put("consoleText", "000000");
			put("widgetBackground", "ffffff");
			put("widgetText", "000000");
			put("fieldBackground", "ffffff");
			put("fieldText", "000000");
			put("tabRowEnd", "eeeeee");
			put("viewToolbarText", "000000");
			put("tableHeader", "eeeeee");
			put("tableHeaderText", "000000");
			put("tableHeaderLine", "b6bccc");
			put("assistBackground", "f7f7f7");
			put("assistText", "000000");
			put("groupBackground", "ebebeb");
			put("groupBorder", "d0d0d0");
			put("inactiveSelection", "d8e0ea");
			put("tabSelectedEnd", "f4f4f4");
		}
	}

	private void put(String key, String hex) {
		colors.put(key, parse(hex));
	}

	public String getFolderName() {
		return folderName;
	}

	/** The id of the theme in the theme engine. */
	public String getThemeId() {
		return (dark ? DARK_ID : LIGHT_ID) + CUSTOM + folderName;
	}

	/** True if the id is the id of a custom theme. */
	public static boolean isCustomThemeId(String id) {
		return id != null && id.contains(CUSTOM);
	}

	/** The folder name of a custom theme id. */
	public static String folderOf(String id) {
		return id.substring(id.indexOf(CUSTOM) + CUSTOM.length());
	}

	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public String getAuthor() {
		return author;
	}

	public void setAuthor(String author) {
		this.author = author;
	}

	/** The credit of the artwork (e.g., the source and license of an image), "" if none. */
	public String getCredit() {
		return credit;
	}

	public void setCredit(String credit) {
		this.credit = credit == null ? "" : credit.trim();
	}

	/** The page of the source of the artwork, "" if none. */
	public String getCreditUrl() {
		return creditUrl;
	}

	public void setCreditUrl(String creditUrl) {
		this.creditUrl = creditUrl == null ? "" : creditUrl.trim();
	}

	public boolean isDark() {
		return dark;
	}

	public void setDark(boolean dark) {
		this.dark = dark;
	}

	/*
	 * The view panels (composites and labels of the views) of a dark theme have the
	 * view background, of a light theme a tint between the window background and
	 * the tab row (white panels look empty, like in the Bio7 light theme)!
	 */
	private RGB defaultPanelBackground() {
		RGB view = colors.get("viewBackground");
		if (dark) {
			return view;
		}
		RGB a = colors.get("background"), b = colors.get("tabRow");
		return new RGB((a.red + b.red) / 2, (a.green + b.green) / 2, (a.blue + b.blue) / 2);
	}

	public RGB getColor(String key) {
		return colors.get(key);
	}

	public void setColor(String key, RGB rgb) {
		colors.put(key, rgb);
	}

	/** The current colors are the original colors of the theme (e.g., after an installation). */
	public void markOriginalColors() {
		originalColors.clear();
		originalColors.putAll(colors);
	}

	public boolean hasOriginalColors() {
		return !originalColors.isEmpty();
	}

	/** Sets the colors to the original colors of the theme or of the other theme (e.g., a bundled example). */
	public void resetColors(CustomTheme source) {
		Map<String, RGB> from = source != null ? source.colors : originalColors;
		if (from.isEmpty()) {
			setDefaults();
			return;
		}
		colors.putAll(from);
	}

	public String getArtwork() {
		return artwork;
	}

	public void setArtwork(String artwork) {
		this.artwork = artwork == null ? "" : artwork;
	}

	public String getMode() {
		return mode;
	}

	public void setMode(String mode) {
		this.mode = mode;
	}

	public int getTileSize() {
		return tileSize;
	}

	public void setTileSize(int tileSize) {
		this.tileSize = Math.max(10, Math.min(400, tileSize));
	}

	public int getOpacity() {
		return opacity;
	}

	public void setOpacity(int opacity) {
		this.opacity = Math.max(0, Math.min(100, opacity));
	}

	public String getFade() {
		return fade;
	}

	public void setFade(String fade) {
		this.fade = fade;
	}

	public int getFadeWidth() {
		return fadeWidth;
	}

	public void setFadeWidth(int fadeWidth) {
		this.fadeWidth = Math.max(5, Math.min(100, fadeWidth));
	}

	public String getStyle() {
		return style;
	}

	public void setStyle(String style) {
		this.style = java.util.List.of(STYLES).contains(style) ? style : "raised";
	}

	/**
	 * Returns the font of the views (all widgets and tabs) as a FontData string
	 * (see FontData.toString) or "" for the default font.
	 */
	public String getFont() {
		return font;
	}

	public void setFont(String font) {
		this.font = font == null ? "" : font;
	}

	/**
	 * Returns the text font of the editors and the console as a FontData string
	 * or "" for the default text font.
	 */
	public String getTextFont() {
		return textFont;
	}

	public void setTextFont(String textFont) {
		this.textFont = textFont == null ? "" : textFont;
	}

	/**
	 * The font of the views with the size for the system font of this computer
	 * (e.g., a font of 13 of a theme from macOS is 9 on Windows), "" for the
	 * default font.
	 */
	public String getPlatformFont() {
		return platformFont(font);
	}

	/** The text font with the size for the system font of this computer (see getPlatformFont). */
	public String getPlatformTextFont() {
		return platformFont(textFont);
	}

	/**
	 * Converts the fonts to the sizes of this computer (e.g., before a font is
	 * chosen on this computer): the fonts and the reference of the system font.
	 */
	public void usePlatformFonts() {
		font = getPlatformFont();
		textFont = getPlatformTextFont();
		fontReference = systemFontHeight();
	}

	private String platformFont(String fontData) {
		if (fontData == null || fontData.isEmpty()) {
			return "";
		}
		double system = systemFontHeight();
		if (Math.abs(system - fontReference) < 0.01 || fontReference <= 0) {
			return fontData;
		}
		try {
			org.eclipse.swt.graphics.FontData fd = new org.eclipse.swt.graphics.FontData(fontData);
			long height = Math.max(6, Math.round(fd.getHeight() * system / fontReference));
			/* The portable form of FontData (without the data of the platform, like the themes) */
			return "1|" + fd.getName() + "|" + height + ".0|" + fd.getStyle() + "|";
		} catch (RuntimeException e) {
			return fontData;
		}
	}

	/* The height of the system font of this computer (the first value read in the UI thread, else macOS) */
	static double systemFontHeight() {
		double height = systemFontHeight;
		if (height <= 0) {
			org.eclipse.swt.widgets.Display display = org.eclipse.swt.widgets.Display.getCurrent();
			if (display == null) {
				return MAC_SYSTEM_FONT;
			}
			height = display.getSystemFont().getFontData()[0].getHeight();
			systemFontHeight = height;
		}
		return height;
	}

	/** True if the tab rows and the selected tabs have a gradient (to the gradient end colors). */
	public boolean isTabGradient() {
		return !"flat".equals(tabStyle);
	}

	public void setTabGradient(boolean tabGradient) {
		setTabStyle(tabGradient ? "gradient" : "flat");
	}

	/** The style of the tab rows: flat, gradient or raised (see STYLES). */
	public String getTabStyle() {
		return tabStyle;
	}

	public void setTabStyle(String tabStyle) {
		this.tabStyle = java.util.List.of(STYLES).contains(tabStyle) ? tabStyle : "flat";
	}

	/** The style of the push buttons in the views: native, flat, rounded or round (see BUTTON_STYLES). */
	public String getButtonStyle() {
		return buttonStyle;
	}

	public void setButtonStyle(String buttonStyle) {
		this.buttonStyle = java.util.List.of(BUTTON_STYLES).contains(buttonStyle) ? buttonStyle : "native";
	}

	/** The icon style of the theme ("": the icon style of the icon preferences, see ICON_STYLES). */
	public String getIconStyle() {
		return iconStyle;
	}

	public void setIconStyle(String iconStyle) {
		this.iconStyle = java.util.List.of(ICON_STYLES).contains(iconStyle) ? iconStyle : "";
	}

	/** True if the tab rows show the artwork of the toolbar (image, mode, opacity, fade). */
	public boolean isTabArtwork() {
		return tabArtwork;
	}

	public void setTabArtwork(boolean tabArtwork) {
		this.tabArtwork = tabArtwork;
	}

	/** The fade of the artwork in the tab rows (see FADES). */
	public String getTabFade() {
		return tabFade;
	}

	public void setTabFade(String tabFade) {
		this.tabFade = java.util.List.of(FADES).contains(tabFade) ? tabFade : "center";
	}

	/** The width of the fade of the artwork in the tab rows (5 - 100 %). */
	public int getTabFadeWidth() {
		return tabFadeWidth;
	}

	/** The opacity of the artwork in the tab rows (0 - 100 %). */
	public int getTabOpacity() {
		return tabOpacity;
	}

	public void setTabOpacity(int tabOpacity) {
		this.tabOpacity = Math.max(0, Math.min(100, tabOpacity));
	}

	public void setTabFadeWidth(int tabFadeWidth) {
		this.tabFadeWidth = Math.max(5, Math.min(100, tabFadeWidth));
	}

	/**
	 * True if the toolbar artwork continues in the view tab rows: the toolbar and
	 * the tab rows show the parts of one picture (with the image, mode, fade and
	 * opacity of the toolbar artwork).
	 */
	public boolean isArtworkContinuous() {
		return artworkContinuous && artwork != null && !artwork.isEmpty();
	}

	public void setArtworkContinuous(boolean artworkContinuous) {
		this.artworkContinuous = artworkContinuous;
	}

	/**
	 * The tab rows below the first tab rows with the continuous artwork (see LOWER):
	 * the part of the picture of the first tab rows, no artwork or the artwork of
	 * the view tabs (image, fade, opacity).
	 */
	public String getTabsLower() {
		return tabsLower;
	}

	/** The opacity of the fill of the selected view tab (0 - 100 %, less: the picture of the tab row shines through). */
	public int getTabSelectedOpacity() {
		return tabSelectedOpacity;
	}

	public void setTabSelectedOpacity(int tabSelectedOpacity) {
		this.tabSelectedOpacity = Math.max(0, Math.min(100, tabSelectedOpacity));
	}

	/** True if the theme has own gaps of the window (exported with the theme, see WindowGaps). */
	public boolean hasGaps() {
		return gapToolbar >= 0 && gapViews >= 0;
	}

	/** The gap below the main toolbar of the theme or -1 (the gap of the preferences). */
	public int getGapToolbar() {
		return gapToolbar;
	}

	/** The gap between the views of the theme or -1 (the gap of the preferences). */
	public int getGapViews() {
		return gapViews;
	}

	/** Sets the gaps of the window of the theme (-1: the gaps of the preferences). */
	public void setGaps(int toolbar, int views) {
		gapToolbar = toolbar < 0 ? -1 : toolbar;
		gapViews = views < 0 ? -1 : views;
	}

	/** The side of the perspective switcher (see SWITCHER_SIDES) or "" (the preferences). */
	public String getSwitcherSide() {
		return switcherSide;
	}

	public void setSwitcherSide(String side) {
		switcherSide = java.util.List.of(SWITCHER_SIDES).contains(side) ? side : "";
	}

	/** The main toolbar: "visible", "hidden" or "" (the preferences). */
	public String getMainToolbar() {
		return mainToolbar;
	}

	public void setMainToolbar(String state) {
		mainToolbar = java.util.List.of(BAR_STATES).contains(state) ? state : "";
	}

	/** The perspective bar: "visible", "hidden" or "" (the preferences). */
	public String getPerspectiveBar() {
		return perspectiveBar;
	}

	public void setPerspectiveBar(String state) {
		perspectiveBar = java.util.List.of(BAR_STATES).contains(state) ? state : "";
	}

	public void setTabsLower(String tabsLower) {
		this.tabsLower = java.util.List.of(LOWER).contains(tabsLower) ? tabsLower : "band";
	}

	/** An own image of the tab rows (a file in the theme folder) or "" for the image of the toolbar artwork. */
	public String getTabImage() {
		return tabImage;
	}

	public void setTabImage(String tabImage) {
		this.tabImage = tabImage == null ? "" : tabImage;
	}

	/** The image of the artwork in the tab rows: the own image or the image of the toolbar. */
	public String getTabArtworkImage() {
		return tabImage.isEmpty() ? artwork : tabImage;
	}

	/** A copy with another folder name (e.g., for a duplicate). */
	public CustomTheme copy(String newFolder) {
		CustomTheme copy = new CustomTheme(newFolder, dark);
		copy.name = name;
		copy.author = author;
		copy.credit = credit;
		copy.creditUrl = creditUrl;
		copy.colors.clear();
		copy.colors.putAll(colors);
		copy.originalColors.putAll(originalColors);
		copy.artwork = artwork;
		copy.tabImage = tabImage;
		copy.artworkContinuous = artworkContinuous;
		copy.tabsLower = tabsLower;
		copy.tabSelectedOpacity = tabSelectedOpacity;
		copy.gapToolbar = gapToolbar;
		copy.gapViews = gapViews;
		copy.switcherSide = switcherSide;
		copy.mainToolbar = mainToolbar;
		copy.perspectiveBar = perspectiveBar;
		copy.mode = mode;
		copy.tileSize = tileSize;
		copy.opacity = opacity;
		copy.fade = fade;
		copy.fadeWidth = fadeWidth;
		copy.style = style;
		copy.font = font;
		copy.textFont = textFont;
		copy.fontReference = fontReference;
		copy.tabStyle = tabStyle;
		copy.buttonStyle = buttonStyle;
		copy.iconStyle = iconStyle;
		copy.tabArtwork = tabArtwork;
		copy.tabFade = tabFade;
		copy.tabFadeWidth = tabFadeWidth;
		copy.tabOpacity = tabOpacity;
		return copy;
	}

	/* ######################## Storage ######################## */

	public void save(File dir) throws IOException {
		dir.mkdirs();
		Properties p = toProperties();
		try (OutputStream out = Files.newOutputStream(new File(dir, PROPERTIES).toPath())) {
			p.store(out, "Bio7 theme");
		}
		Files.writeString(new File(dir, CSS).toPath(), toCss());
	}

	/** The settings of the theme (sorted, without the date of the file), e.g., to detect changes. */
	public String signature() {
		return new java.util.TreeMap<Object, Object>(toProperties()).toString();
	}

	/**
	 * True if the theme has the values of the signature (see signature): the
	 * properties of a newer version (e.g., new colors with a fallback, fonts) which
	 * are not in the signature of an older version are not compared!
	 */
	public boolean matchesSignature(String signature) {
		if (signature.equals(signature())) {
			return true;
		}
		if (!signature.startsWith("{") || !signature.endsWith("}")) {
			return false;
		}
		for (Map.Entry<Object, Object> e : new java.util.TreeMap<Object, Object>(toProperties()).entrySet()) {
			String key = e.getKey().toString();
			boolean inSignature = signature.startsWith("{" + key + "=") || signature.contains(", " + key + "=");
			if (!inSignature) {
				continue;
			}
			String entry = key + "=" + e.getValue();
			boolean same = (signature.startsWith("{" + entry) || signature.contains(", " + entry))
					&& (signature.contains(entry + ", ") || signature.endsWith(entry + "}"));
			if (!same) {
				return false;
			}
		}
		return true;
	}

	private Properties toProperties() {
		Properties p = new Properties();
		p.setProperty("name", name);
		p.setProperty("author", author);
		/* Only if set (the themes without a credit keep their properties) */
		if (!credit.isEmpty()) {
			p.setProperty("credit", credit);
		}
		if (!creditUrl.isEmpty()) {
			p.setProperty("credit.url", creditUrl);
		}
		p.setProperty("base", dark ? "dark" : "light");
		for (Map.Entry<String, RGB> e : colors.entrySet()) {
			p.setProperty("color." + e.getKey(), hex(e.getValue()));
		}
		p.setProperty("artwork", artwork);
		p.setProperty("artwork.mode", mode);
		p.setProperty("artwork.size", Integer.toString(tileSize));
		p.setProperty("artwork.opacity", Integer.toString(opacity));
		p.setProperty("artwork.fade", fade);
		p.setProperty("artwork.fadeWidth", Integer.toString(fadeWidth));
		p.setProperty("toolbar.style", style);
		p.setProperty("font", font);
		p.setProperty("font.text", textFont);
		/* Only another reference than macOS (the themes of macOS and the examples are not changed) */
		if (Math.abs(fontReference - MAC_SYSTEM_FONT) >= 0.01) {
			p.setProperty("font.reference", Double.toString(fontReference));
		}
		p.setProperty("tabs.style", tabStyle);
		p.setProperty("buttons.style", buttonStyle);
		p.setProperty("icons.style", iconStyle);
		p.setProperty("tabs.artwork", String.valueOf(tabArtwork));
		p.setProperty("tabs.image", tabImage);
		p.setProperty("artwork.continuous", String.valueOf(artworkContinuous));
		p.setProperty("tabs.lower", tabsLower);
		p.setProperty("tabs.selectedOpacity", String.valueOf(tabSelectedOpacity));
		if (hasGaps()) {
			p.setProperty("layout.gapToolbar", String.valueOf(gapToolbar));
			p.setProperty("layout.gapViews", String.valueOf(gapViews));
		}
		/* Only if set (the themes without stay compatible with older versions of Bio7) */
		if (!switcherSide.isEmpty()) {
			p.setProperty("layout.perspectiveSwitcher", switcherSide);
		}
		if (!mainToolbar.isEmpty()) {
			p.setProperty("layout.mainToolbar", mainToolbar);
		}
		if (!perspectiveBar.isEmpty()) {
			p.setProperty("layout.perspectiveBar", perspectiveBar);
		}
		p.setProperty("tabs.fade", tabFade);
		p.setProperty("tabs.fadeWidth", String.valueOf(tabFadeWidth));
		p.setProperty("tabs.opacity", String.valueOf(tabOpacity));
		for (Map.Entry<String, RGB> e : originalColors.entrySet()) {
			p.setProperty("original.color." + e.getKey(), hex(e.getValue()));
		}
		return p;
	}

	public static CustomTheme load(File dir) throws IOException {
		try (InputStream in = Files.newInputStream(new File(dir, PROPERTIES).toPath())) {
			return load(in, dir.getName());
		}
	}

	/** Loads the theme description (e.g., of a bundled example). */
	public static CustomTheme load(InputStream in, String folderName) throws IOException {
		Properties p = new Properties();
		p.load(in);
		boolean dark = !"light".equalsIgnoreCase(p.getProperty("base", "dark"));
		CustomTheme t = new CustomTheme(folderName, dark);
		t.name = p.getProperty("name", folderName);
		t.author = p.getProperty("author", "");
		t.setCredit(p.getProperty("credit", ""));
		t.setCreditUrl(p.getProperty("credit.url", ""));
		for (String[] slot : SLOTS) {
			String v = p.getProperty("color." + slot[0]);
			if (v != null && v.matches("#?[0-9a-fA-F]{6}")) {
				t.colors.put(slot[0], parse(v));
			}
		}
		if (p.getProperty("color.panelBackground") == null) {
			/* A theme of an older version (the view panels were the view background)! */
			t.colors.put("panelBackground", t.defaultPanelBackground());
		}
		/* A theme of an older version: the editors and the console like the views */
		for (String[] fallback : new String[][] { { "editorBackground", "viewBackground" }, { "editorText", "text" },
				{ "consoleBackground", "viewBackground" }, { "consoleText", "text" }, { "viewToolbarText", "text" },
				{ "tableHeader", "tabRow" }, { "tableHeaderText", "text" }, { "tableHeaderLine", "tabBorder" },
				{ "assistBackground", "editorBackground" }, { "assistText", "editorText" }, { "groupBackground", "panelBackground" },
				{ "groupBorder", "tabBorder" } }) {
			if (p.getProperty("color." + fallback[0]) == null) {
				t.colors.put(fallback[0], t.colors.get(fallback[1]));
			}
		}
		/* A theme of an older version: the unfocused selection a light tint of the icon color over the view background */
		if (p.getProperty("color.inactiveSelection") == null) {
			RGB view = t.colors.get("viewBackground"), icon = t.colors.get("iconColor");
			double f = t.dark ? 0.22 : 0.16;
			t.colors.put("inactiveSelection", new RGB((int) Math.round(view.red * (1 - f) + icon.red * f),
					(int) Math.round(view.green * (1 - f) + icon.green * f), (int) Math.round(view.blue * (1 - f) + icon.blue * f)));
		}
		for (String[] slot : SLOTS) {
			String v = p.getProperty("original.color." + slot[0]);
			if (v != null && v.matches("#?[0-9a-fA-F]{6}")) {
				t.originalColors.put(slot[0], parse(v));
			}
		}
		if (!t.originalColors.isEmpty()) {
			/* All slots (e.g., a slot of a newer version)! */
			for (Map.Entry<String, RGB> e : t.colors.entrySet()) {
				t.originalColors.putIfAbsent(e.getKey(), e.getValue());
			}
		}
		String art = p.getProperty("artwork", "");
		/* Only a file in the theme folder (no paths)! */
		t.artwork = art.contains("/") || art.contains("\\") || art.contains("..") ? "" : art;
		t.mode = p.getProperty("artwork.mode", "tile");
		t.tileSize = parseInt(p.getProperty("artwork.size"), 100);
		t.opacity = parseInt(p.getProperty("artwork.opacity"), 60);
		t.fade = p.getProperty("artwork.fade", "left");
		t.fadeWidth = parseInt(p.getProperty("artwork.fadeWidth"), 70);
		t.setStyle(p.getProperty("toolbar.style", "raised"));
		t.setFont(p.getProperty("font", ""));
		t.setTextFont(p.getProperty("font.text", ""));
		try {
			t.fontReference = Double.parseDouble(p.getProperty("font.reference", Double.toString(MAC_SYSTEM_FONT)));
		} catch (NumberFormatException e) {
			t.fontReference = MAC_SYSTEM_FONT;
		}
		/* The style of the tab rows (an older theme: the gradient switch) */
		t.setTabStyle(p.getProperty("tabs.style", Boolean.parseBoolean(p.getProperty("tabs.gradient", "false")) ? "gradient" : "flat"));
		t.setTabArtwork(Boolean.parseBoolean(p.getProperty("tabs.artwork", "false")));
		t.setButtonStyle(p.getProperty("buttons.style", "native"));
		/* Older themes without an icon style: the icon style of the preferences */
		t.setIconStyle(p.getProperty("icons.style", ""));
		t.artworkContinuous = Boolean.parseBoolean(p.getProperty("artwork.continuous", "false"));
		t.setTabsLower(p.getProperty("tabs.lower", "band"));
		t.setTabSelectedOpacity(parseInt(p.getProperty("tabs.selectedOpacity"), 100));
		t.setGaps(parseInt(p.getProperty("layout.gapToolbar"), -1), parseInt(p.getProperty("layout.gapViews"), -1));
		t.setSwitcherSide(p.getProperty("layout.perspectiveSwitcher", ""));
		t.setMainToolbar(p.getProperty("layout.mainToolbar", ""));
		t.setPerspectiveBar(p.getProperty("layout.perspectiveBar", ""));
		String tabArt = p.getProperty("tabs.image", "");
		/* Only a file in the theme folder (no paths)! */
		t.tabImage = tabArt.contains("/") || tabArt.contains("\\") || tabArt.contains("..") ? "" : tabArt;
		/* A theme without an own fade of the tab rows: the fade of the toolbar */
		t.setTabFade(p.getProperty("tabs.fade", t.fade));
		t.setTabFadeWidth(parseInt(p.getProperty("tabs.fadeWidth"), t.fadeWidth));
		/* A theme without an own opacity of the tab rows: the opacity of the toolbar */
		t.setTabOpacity(parseInt(p.getProperty("tabs.opacity"), t.opacity));
		/* A theme without the gradient end colors: no gradient (the colors of the tabs) */
		if (p.getProperty("color.tabRowEnd") == null) {
			t.colors.put("tabRowEnd", t.colors.get("tabRow"));
			t.colors.put("tabSelectedEnd", t.colors.get("tabSelected"));
		}
		/* A theme without the colors of the text fields: the colors of the buttons */
		if (p.getProperty("color.fieldBackground") == null && p.getProperty("color.widgetBackground") != null) {
			t.colors.put("fieldBackground", t.colors.get("widgetBackground"));
			t.colors.put("fieldText", t.colors.get("widgetText"));
		}
		t.setTileSize(t.tileSize);
		t.setOpacity(t.opacity);
		t.setFadeWidth(t.fadeWidth);
		return t;
	}

	/* ######################## CSS ######################## */

	/** The base stylesheet of the Bio7 theme for the operating system. */
	private String baseStylesheet() {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		String base = "platform:/plugin/com.eco.bio7.themes/css/";
		if (os.startsWith("mac")) {
			return base + (dark ? "e4-dark_mac.css" : "e4_default_bio7_mac.css");
		} else if (os.startsWith("windows")) {
			return base + (dark ? "e4-dark_win.css" : "e4_default_bio7_windows.css");
		}
		return base + (dark ? "e4-dark.css" : "e4_default_bio7_linux.css");
	}

	/*
	 * The stylesheets which other plugins contribute to the base theme (extension
	 * point org.eclipse.e4.ui.css.swt.theme, e.g., the preferences of the editors in
	 * the dark theme), because they are only applied for the id of the base theme!
	 */
	private java.util.List<String> contributedStylesheets() {
		java.util.List<String> sheets = new java.util.ArrayList<String>();
		String baseId = dark ? DARK_ID : LIGHT_ID;
		String os = org.eclipse.core.runtime.Platform.getOS();
		for (org.eclipse.core.runtime.IConfigurationElement e : org.eclipse.core.runtime.Platform.getExtensionRegistry()
				.getConfigurationElementsFor("org.eclipse.e4.ui.css.swt.theme")) {
			if (!"stylesheet".equals(e.getName()) || e.getAttribute("uri") == null) {
				continue;
			}
			String sheetOs = e.getAttribute("os");
			if (sheetOs != null && !sheetOs.isEmpty() && !sheetOs.equals(os)) {
				continue;
			}
			for (org.eclipse.core.runtime.IConfigurationElement ref : e.getChildren("themeid")) {
				if (baseId.equals(ref.getAttribute("refid"))) {
					String uri = e.getAttribute("uri");
					sheets.add(uri.contains(":") ? uri : "platform:/plugin/" + e.getContributor().getName() + "/" + uri.replaceAll("^/+", ""));
					break;
				}
			}
		}
		return sheets;
	}

	/**
	 * The stylesheet of the theme: the Bio7 theme and the colors of the theme. The
	 * main toolbar is painted by {@link ToolbarArtwork} (gradient and artwork).
	 */
	public String toCss() {
		StringBuilder css = new StringBuilder();
		css.append("/* Bio7 custom theme \"").append(name.replace("*/", "")).append("\" (generated, based on the Bio7 ")
				.append(dark ? "dark" : "light").append(" theme) */\n\n");
		css.append("@import url(\"").append(baseStylesheet()).append("\");\n");
		/* The stylesheets of other plugins for the base theme (e.g., the colors of the editors)! */
		for (String sheet : contributedStylesheets()) {
			css.append("@import url(\"").append(sheet).append("\");\n");
		}
		css.append("\n");
		/*
		 * The popups of the code completion (the editors without own colors, e.g., R,
		 * Python, ImageJ macro, the JDT editors have own preferences), the additional
		 * information and the hovers: the colors of the JFace color registry are set
		 * with the preferences of the workbench (like the base dark theme)!
		 */
		css.append("IEclipsePreferences#org-eclipse-ui-workbench:bio7-custom-theme {\n\tpreferences:\n");
		for (String[] pref : new String[][] { { "CONTENT_ASSIST_BACKGROUND_COLOR", "assistBackground" }, { "CONTENT_ASSIST_FOREGROUND_COLOR", "assistText" },
				{ "org.eclipse.ui.workbench.INFORMATION_BACKGROUND", "assistBackground" }, { "org.eclipse.ui.workbench.INFORMATION_FOREGROUND", "assistText" },
				{ "org.eclipse.ui.workbench.HOVER_BACKGROUND", "assistBackground" }, { "org.eclipse.ui.workbench.HOVER_FOREGROUND", "assistText" } }) {
			RGB rgb = colors.get(pref[1]);
			css.append("\t\t'").append(pref[0]).append('=').append(rgb.red).append(',').append(rgb.green).append(',').append(rgb.blue).append("'\n");
		}
		css.append("}\n\n");
		colorDefinition(css, c("viewBackground"), "DARK_BACKGROUND");
		colorDefinition(css, c("text"), "DARK_FOREGROUND");
		colorDefinition(css, c("tabRow"), "ACTIVE_UNSELECTED_TABS_COLOR_START", "ACTIVE_UNSELECTED_TABS_COLOR_END",
				"INACTIVE_UNSELECTED_TABS_COLOR_START", "INACTIVE_UNSELECTED_TABS_COLOR_END");
		colorDefinition(css, c("tabSelected"), "ACTIVE_TAB_BG_START", "ACTIVE_TAB_BG_END", "INACTIVE_TAB_BG_START", "INACTIVE_TAB_BG_END",
				"ACTIVE_NOFOCUS_TAB_BG_START", "ACTIVE_NOFOCUS_TAB_BG_END");
		colorDefinition(css, c("tabText"), "ACTIVE_TAB_UNSELECTED_TEXT_COLOR", "INACTIVE_TAB_TEXT_COLOR");
		colorDefinition(css, c("tabSelectedText"), "ACTIVE_TAB_SELECTED_TEXT_COLOR", "ACTIVE_NOFOCUS_TAB_SELECTED_TEXT_COLOR",
				"ACTIVE_TAB_TEXT_COLOR", "ACTIVE_NOFOCUS_TAB_TEXT_COLOR");
		colorDefinition(css, c("tabBorder"), "ACTIVE_TAB_OUTER_KEYLINE_COLOR", "ACTIVE_TAB_INNER_KEYLINE_COLOR", "ACTIVE_TAB_OUTLINE_COLOR",
				"INACTIVE_TAB_OUTER_KEYLINE_COLOR", "INACTIVE_TAB_INNER_KEYLINE_COLOR", "INACTIVE_TAB_OUTLINE_COLOR");

		rule(css, ".MTrimmedWindow.topLevel,\n.MPartSashContainer,\n#org-eclipse-ui-trim-vertical1,\n#org-eclipse-ui-trim-vertical2",
				"background-color: " + c("background") + ";");
		rule(css, ".MPartStack,\n.MPartStack.active,\n.MPartStack.active.noFocus",
				"swt-unselected-tabs-color: " + c("tabRow") + ";\n\tswt-selected-tab-fill: " + c("tabSelected") + " " + c("tabSelected")
						+ " 100% 100%;\n\tswt-outer-keyline-color: " + c("tabBorder") + ";\n\tswt-tab-outline: " + c("tabBorder") + ";");
		/*
		 * The tab rows with the tab row color, a gradient or the artwork (painted by
		 * ThemeTabRendering, also flat: the default renderer fills the empty part of
		 * the tab row with the color of the selected tab), the selected tabs with a gradient
		 */
		rule(css, ".MPartStack,\n.MPartStack.active,\n.MPartStack.active.noFocus",
				"swt-tab-renderer: url('bundleclass://com.eco.bio7/com.eco.bio7.themes.ThemeTabRendering');"
						+ (isTabGradient() ? "\n\tswt-selected-tab-fill: " + c("tabSelected") + " " + c("tabSelectedEnd") + " 100% 100%;" : ""));
		/* The selected editor tab has the color of the editors (the view background)! */
		rule(css, "#org-eclipse-ui-editorss CTabFolder,\n#org-eclipse-ui-editorss CTabFolder.active",
				"swt-selected-tab-fill: " + c("viewBackground") + ";\n\tswt-selected-tab-highlight: " + c("viewBackground")
						+ ";\n\tswt-unselected-tabs-color: " + editorAreaTabRow() + ";");
		rule(css, "CTabItem", "color: " + c("tabText") + ";");
		/* The selected tab of the tab folders in the views (the base themes: a grey gradient)! */
		rule(css, "CTabItem:selected", "background-color: " + c("tabSelected") + ";\n\tcolor: " + c("tabSelectedText") + ";");
		/*
		 * The background of a tab item of a view is the background of the tab row (the
		 * base themes: ".View"). After "CTabItem:selected" (the same specificity)!
		 */
		rule(css, "CTabItem.MPart", "background-color: " + c("tabRow") + ";");
		/*
		 * The background of a tab item is the background of its folder (the empty part
		 * of the tab row and the wrapped tool bars): the base dark theme sets the color
		 * of the selected tab (ACTIVE_TAB_BG_END) with more specific selectors!
		 */
		rule(css, ".MPartStack > CTabItem,\n.MPartStack > CTabItem CLabel,\n.MPartStack.active > CTabItem,\n"
				+ ".MPartStack.active > CTabItem CLabel,\nCTabFolder.MArea CTabItem,\nCTabFolder.MArea CTabItem CLabel,\n"
				+ "CTabFolder > Composite#ToolbarComposite", "background-color: " + c("tabRow") + ";");
		/* The tab folders in the views (e.g., the options of the views)! */
		rule(css, ".MPart CTabFolder", "background-color: " + c("tabRow") + ";\n\tcolor: " + c("tabText") + ";");
		/* The view tool bars in the tab rows! */
		rule(css, "CTabFolder ToolBar,\nCTabFolder .MToolBar,\n.MPartStack .MToolBar,\nCTabFolder ToolItem",
				"background-color: " + c("tabRow") + ";\n\tcolor: " + c("viewToolbarText") + ";");
		/* The tool bars of views with an own color in the base themes (more specific selectors)! */
		rule(css, "#org-eclipse-ui-console-ConsoleView.MToolBar,\n#com-eco-bio7-browser-Browser.MToolBar,\n"
				+ "#com-eco-bio7-browser-Browser.MToolBar Label,\n#com-eco-bio7-imagej.MToolBar,\n#com-eco-bio7-thumbnails.MToolBar,\n"
				+ "#com-eco-bio7-thumbnails.MToolBar Label,\n#com-eco-bio7-rbridge-RTable.MToolBar,\nComposite #com-eco-bio7-rbridge-RTable.MToolBar,\n"
				+ "#com-eco-bio7-rbridge-RTable.MToolBar Label,\n#org-eclipse-ui-views-ContentOutline.MToolBar,\n"
				+ "#com-eco-bio7-ijmacro-editor-toolbar-debug.MToolBar", "background-color: " + c("tabRow") + ";\n\tcolor: " + c("viewToolbarText") + ";");
		/*
		 * Not ".MPart": the tab items have the classes of their parts and the
		 * background of a tab item is the background of the tab row (white tab rows)!
		 */
		/* macOS: not the groups (their content would cover the box painted by GroupColors) */
		rule(css, "Composite.MPart,\n.MPart Composite,\n.MPart Label,\n.MPart CLabel,\n" + (COCOA ? "" : ".MPart Group,\n") + ".MPart Link,\n"
				+ ".MPart Sash,\n.MPart SashForm,\n.MPart ScrolledComposite,\n.MPart Canvas,\n.MPart Form,\n.MPart ScrolledForm,\n"
				+ ".MPart Section,\n.MPart ViewForm", "background-color: " + c("panelBackground") + ";\n\tcolor: " + c("text") + ";");
		/*
		 * Windows: check boxes, radio buttons and sliders paint the system background
		 * (macOS: transparent). Not the push buttons (they keep the native look)!
		 */
		/* The labels of the check boxes and radio buttons have the text color (like the labels, not the push buttons) */
		rule(css, ".MPart Button[style~='SWT.CHECK'],\n.MPart Button[style~='SWT.RADIO'],\n.MPart Scale,\n.MPart Slider",
				"background-color: " + c("panelBackground") + ";\n\tcolor: " + c("text") + ";");
		/* The buttons in the views */
		rule(css, ".MPart Button", "background-color: " + c("widgetBackground") + ";\n\tcolor: " + c("widgetText") + ";");
		/* The text fields and the text areas of the views (e.g., the output of the R shell, not the editors) */
		/* ".MPart Composite > StyledText": the more specific rule of the base dark theme (a grey background) */
		rule(css, ".MPart Text,\n.MPart Spinner,\n.MPart Combo,\n.MPart CCombo,\n.MPart DateTime,\n.View StyledText,\n.MPart Composite > StyledText",
				"background-color: " + c("fieldBackground") + ";\n\tcolor: " + c("fieldText") + ";");
		/* The console (the text area and its page)! */
		rule(css, "#org-eclipse-ui-console-ConsoleView .MPart > Composite,\n#org-eclipse-ui-console-ConsoleView .MPart StyledText,\n"
				+ "#org-eclipse-ui-console-ConsoleView .MPart PageBook Label,\n"
				+ ".MPartStack.active #org-eclipse-ui-console-ConsoleView .MPart > Composite,\n"
				+ ".MPartStack.active #org-eclipse-ui-console-ConsoleView .MPart StyledText,\n"
				+ ".MPartStack.active #org-eclipse-ui-console-ConsoleView .MPart PageBook Label",
				"background-color: " + c("consoleBackground") + ";\n\tcolor: " + c("consoleText") + ";");
		/* The content of the views (lists, trees, tables)! */
		rule(css, ".MPart Tree,\n.MPart Table,\n.MPart List,\n.MPart Grid", "background-color: " + c("viewBackground") + ";\n\tcolor: " + c("text") + ";");
		/* The column headers of the tables and trees (e.g., the Packages views of R and Python, dialogs): not the native gray header */
		rule(css, "Table,\nTree", "swt-header-background-color: " + c("tableHeader") + ";\n\tswt-header-color: " + c("tableHeaderText") + ";");
		/*
		 * The work areas with the darker background of the console (after the rules
		 * above, more specific): the ImageJ-Canvas (the tab folder of the images and the
		 * empty area), the input of the R-Shell and the sheets of the Table view
		 */
		/*
		 * The CSS engine uses the simple class names: the input of the R-Shell is a
		 * RShellText (not matched by StyledText), the history of the R-Shell a List.
		 * The description of the console ("Bio7 Console") above the console page.
		 */
		rule(css, "#com-eco-bio7-imagej CTabFolder,\n#com-eco-bio7-imagej Composite,\n#com-eco-bio7-imagej Canvas,\n"
				+ "#com-eco-bio7-imagej Label,\n#com-eco-bio7-RShell StyledText,\n#com-eco-bio7-RShell RShellText,\n#com-eco-bio7-RShell List,\n#com-eco-bio7-PythonShell StyledText,\n#com-eco-bio7-PythonShell RShellText,\n#com-eco-bio7-PythonShell List,\n"
				+ "#com-eco-bio7-rbridge-RTable Grid,\n#com-eco-bio7-rbridge-RTable CTabFolder,\n"
				+ "#com-eco-bio7-rbridge-debug-DebugTextView StyledText,\n"
				+ "#org-eclipse-ui-console-ConsoleView .MPart Composite,\n#org-eclipse-ui-console-ConsoleView .MPart Label",
				"background-color: " + c("consoleBackground") + ";\n\tcolor: " + c("consoleText") + ";");
		/*
		 * The empty part of the tab rows of the images (ImageJ-Canvas) and of the sheets
		 * (Table): the renderer fills it with the color of the unselected tabs (else a
		 * lighter strip above the work area)
		 */
		rule(css, "#com-eco-bio7-imagej CTabFolder,\n#com-eco-bio7-rbridge-RTable CTabFolder", "swt-unselected-tabs-color: " + c("consoleBackground") + ";");
		/*
		 * The empty editor area and the Outline (its page with the message or the tree)
		 * with the darker background of the work areas (the onboarding controls in the
		 * middle of the empty editor area: see EditorOnboarding)
		 */
		rule(css, "#org-eclipse-ui-editorss,\n#org-eclipse-ui-editorss CTabFolder,\nCTabFolder.MArea,\n"
				+ "#org-eclipse-ui-views-ContentOutline .MPart Composite,\n#org-eclipse-ui-views-ContentOutline .MPart Label,\n"
				+ "#org-eclipse-ui-views-ContentOutline .MPart Tree,\n#org-eclipse-ui-navigator-ProjectExplorer .MPart Tree,\n"
				+ "#org-eclipse-ui-navigator-ProjectExplorer .MPart Composite,\n#org-eclipse-ui-navigator-ProjectExplorer Tree,\n"
				+ "#org-eclipse-ui-navigator-ProjectExplorer Composite,\n#com-eco-bio7-rbridge-RTable Composite",
				"background-color: " + c("consoleBackground") + ";\n\tcolor: " + c("consoleText") + ";");
		/* The Geometry Selections view (a scrolled composite) like the other views */
		rule(css, "#com-eco-bio7-image-TransferGeometryView ScrolledComposite,\n#com-eco-bio7-image-TransferGeometryView Composite",
				"background-color: " + c("panelBackground") + ";\n\tcolor: " + c("text") + ";");
		/*
		 * The widgets in the groups have the color of the groups (macOS: the groups are
		 * custom boxes with the color, see GroupColors), not the group itself: it has
		 * the color of its parent (around the rounded box)!
		 */
		rule(css, ".MPart Group Composite,\n.MPart Group Label,\n.MPart Group CLabel,\n.MPart Group Link,\n.MPart Group Canvas,\n"
				+ ".MPart Group ScrolledComposite,\n.MPart Group Button[style~='SWT.CHECK'],\n.MPart Group Button[style~='SWT.RADIO'],\n"
				+ ".MPart Group Scale,\n.MPart Group Slider" + (COCOA ? "" : ",\n.MPart Group"),
				"background-color: " + c("groupBackground") + ";");
		/*
		 * The canvases of the views (e.g., the sliders of the Options Space view):
		 * the base dark theme gives them a fixed grey (".MPartStack.active CTabFolder
		 * Canvas", more specific than ".MPart Canvas"), only the panel of the default
		 * dark theme has this grey. More specific: the color of the panel and of the
		 * groups (the rule of the groups after the rule of the panel).
		 */
		rule(css, ".MPartStack .MPart Canvas,\n.MPartStack.active .MPart Canvas", "background-color: " + c("panelBackground") + ";\n\tcolor: " + c("text") + ";");
		rule(css, ".MPartStack .MPart Group Canvas,\n.MPartStack.active .MPart Group Canvas", "background-color: " + c("groupBackground") + ";");
		/* The links of the forms (e.g., "Create a project..." in the empty Project Explorer have a white background) */
		rule(css, ".MPart Hyperlink,\n.MPart ImageHyperlink,\n.MPart FormText", "background-color: " + c("panelBackground") + ";");
		/*
		 * The dialogs (e.g., the preferences, the wizards): the modal shells and their
		 * widgets like the widgets of the views!
		 */
		rule(css, dialog("", "Composite", "Label", "CLabel", COCOA ? "Link" : "Group", "Link", "Sash", "SashForm", "ScrolledComposite", "Canvas",
				"PageBook", "ViewForm", "Form", "ScrolledForm", "Section", "Hyperlink", "ImageHyperlink", "FormText", "TabFolder", "CTabFolder",
				"Button[style~='SWT.CHECK']", "Button[style~='SWT.RADIO']", "Scale", "Slider", "ProgressBar"),
				"background-color: " + c("panelBackground") + ";\n\tcolor: " + c("text") + ";");
		rule(css, dialog(COCOA ? "Group Composite" : "Group", "Group Composite", "Group Label", "Group CLabel", "Group Link", "Group Canvas", "Group Button[style~='SWT.CHECK']",
				"Group Button[style~='SWT.RADIO']", "Group Scale", "Group Slider"), "background-color: " + c("groupBackground") + ";");
		rule(css, dialog("Button"), "background-color: " + c("widgetBackground") + ";\n\tcolor: " + c("widgetText") + ";");
		rule(css, dialog("Text", "Spinner", "Combo", "CCombo", "DateTime", "StyledText"),
				"background-color: " + c("fieldBackground") + ";\n\tcolor: " + c("fieldText") + ";");
		rule(css, dialog("Tree", "Table", "List", "Grid"), "background-color: " + c("viewBackground") + ";\n\tcolor: " + c("text") + ";");
		/*
		 * The main toolbar (the gradient and the artwork are painted over it)! All
		 * selectors of the base stylesheets with a gradient get a plain color: a CSS
		 * gradient paints over the artwork when a control is resized (e.g., when an
		 * editor is opened) and its images are not disposed.
		 */
		rule(css, ".MTrimBar,\n#org-eclipse-ui-main-toolbar,\n#PerspectiveSwitcher,\n#org-eclipse-ui-main-toolbar .MToolBar,\n"
				+ "#org-eclipse-ui-main-toolbar .MToolControl,\n#org-eclipse-ui-main-toolbar ImageBasedFrame,\n"
				+ "#org-eclipse-ui-main-toolbar ToolBar,\n#org-eclipse-ui-main-toolbar #PerspectiveSwitcher,\n#PerspectiveSwitcher ToolBar",
				"background-color: " + c("toolbarBottom") + ";\n\tcolor: " + c("toolbarText") + ";");
		/* The items have no own background (the toolbar background is painted by ToolbarArtwork)! */
		rule(css, "#org-eclipse-ui-main-toolbar ToolItem,\n#PerspectiveSwitcher ToolItem", "color: " + c("toolbarText") + ";");
		rule(css, "#PerspectiveSwitcher ToolBar", "color: " + c("toolbarText") + ";");
		/*
		 * The status line and the progress area (the base dark theme: the dark background,
		 * the view background of the theme)!
		 */
		rule(css, "StatusLine,\n#org-eclipse-ui-StatusLine,\n#org-eclipse-ui-StatusLine CLabel,\n#org-eclipse-ui-ProgressBar,\n"
				+ "#org-eclipse-ui-ProgressBar Composite,\n#org-eclipse-ui-ProgressBar Canvas",
				"background-color: " + c("statusBar") + ";\n\tcolor: " + c("text") + ";");
		/* The heap status paints with its own colors (set with setBackground and setForeground, the rest see ViewColors)! */
		rule(css, "#org-eclipse-ui-trim-status,\n#org-eclipse-ui-trim-status Composite,\n#org-eclipse-ui-trim-status Label,\nHeapStatus",
				"background-color: " + c("statusBar") + ";\n\tcolor: " + c("text") + ";");
		/* The font of the views (all widgets and the tabs) */
		String fontCss = fontCss(getPlatformFont());
		if (fontCss != null) {
			rule(css, ".MPart,\n.MPart Composite,\n.MPart Label,\n.MPart CLabel,\n.MPart Button,\n.MPart Text,\n.MPart Combo,\n"
					+ ".MPart CCombo,\n.MPart Spinner,\n.MPart List,\n.MPart Tree,\n.MPart Table,\n.MPart Grid,\n.MPart Group,\n"
					+ ".MPart Link,\n.MPart ToolBar,\n.MPart CTabFolder,\nCTabItem,\n.MPartStack,\n.MPartStack CTabItem", fontCss);
			/* The tool bars with text (the views, e.g., the console, the main toolbar, the perspectives, the status bar); the menus are native */
			rule(css, "CTabFolder ToolBar,\nCTabFolder .MToolBar,\n.MPartStack .MToolBar,\n.MToolBar,\n#org-eclipse-ui-main-toolbar ToolBar,\n"
					+ "#PerspectiveSwitcher ToolBar,\n#org-eclipse-ui-trim-status Label,\n#org-eclipse-ui-trim-status Composite,\n"
					/* The tool bars with an own font size in the base themes (more specific selectors) */
					+ "#org-eclipse-ui-console-ConsoleView.MToolBar,\n#com-eco-bio7-browser-Browser.MToolBar,\n#com-eco-bio7-imagej.MToolBar,\n"
					+ "#com-eco-bio7-thumbnails.MToolBar,\n#com-eco-bio7-rbridge-RTable.MToolBar,\n#org-eclipse-ui-views-ContentOutline.MToolBar,\n"
					+ "#com-eco-bio7-ijmacro-editor-toolbar-debug.MToolBar,\n#PerspectiveSwitcher ToolBar", fontCss);
		}
		/* The text font of the editors and the console (and the text areas of the views) */
		String textFontCss = fontCss(getPlatformTextFont());
		if (textFontCss != null) {
			/* The Bio7 editors use the Bio7 text font (see EditorFonts), the other editors the text font of Eclipse */
			rule(css, "FontDefinition#org-eclipse-jface-textfont,\nFontDefinition#org-eclipse-debug-ui-consoleFont,\nFontDefinition#com-eco-bio7-textfont", textFontCss);
			rule(css, ".View StyledText,\n#org-eclipse-ui-console-ConsoleView .MPart StyledText", textFontCss);
			/*
			 * The minimap (a view with a StyledText) shows the editor text scaled down (see
			 * MinimapWidget: 20% of the font height, rounded up). The rule above would give
			 * it the full text font: a more specific rule with the scaled font!
			 */
			String minimapFontCss = fontCss(getPlatformTextFont(), 0.2f);
			if (minimapFontCss != null) {
				rule(css, "#org-eclipse-ui-views-minimap-MinimapView .MPart StyledText,\n#org-eclipse-ui-views-minimap-MinimapView StyledText", minimapFontCss);
			}
		}
		return css.toString();
	}

	/**
	 * The CSS of the local HTML pages in the Bio7 browser (e.g., the R help) with
	 * the colors of the theme: the view background, the text, the links in the
	 * color of the view toolbar text, the code in the colors of the text fields
	 * and the tables with the lines of the table headers.
	 */
	public String htmlCss() {
		String bg = c("viewBackground"), text = c("text"), link = c("viewToolbarText");
		String code = c("fieldBackground"), codeText = c("fieldText"), line = c("tableHeaderLine"), head = c("tableHeader");
		return "body {\n\tbackground: " + bg + ";\n\tcolor: " + text + ";\n}\n\n"
				+ "h1, h2, h3, h4, h5, h6 {\n\tbackground: transparent;\n\tcolor: " + text + ";\n}\n\n"
				+ "h1 {\n\tfont-size: x-large;\n\ttext-align: center;\n}\n\nh2 {\n\tfont-size: large;\n}\n\n"
				+ "a, a:visited {\n\tbackground: transparent;\n\tcolor: " + link + ";\n}\n\n"
				+ "pre, code, kbd, samp, tt {\n\tbackground: " + code + ";\n\tcolor: " + codeText + ";\n}\n\n"
				+ "pre {\n\tpadding: 0.4em;\n\tborder: 1px solid " + line + ";\n}\n\n"
				+ "table, td, th {\n\tborder-color: " + line + ";\n\tcolor: " + text + ";\n}\n\n"
				+ "th {\n\tbackground: " + head + ";\n}\n\n"
				+ "hr {\n\tborder: none;\n\tborder-top: 1px solid " + line + ";\n}\n\n"
				+ "em.navigation {\n\tfont-weight: bold;\n\tfont-style: normal;\n\tbackground: transparent;\n\tcolor: " + c("tabText") + ";\n}\n\n"
				+ "img.toplogo {\n\tvertical-align: middle;\n}\n\n"
				+ "span.acronym {\n\tfont-size: small;\n}\n\n"
				+ "span.env, span.file, span.option, span.samp {\n\tfont-family: monospace;\n}\n\n"
				+ "span.pkg {\n\tfont-weight: bold;\n}\n";
	}

	/* The CSS of a font (FontData string) or null for the default font */
	private static String fontCss(String fontData) {
		return fontCss(fontData, 1f);
	}

	/* The CSS of a font (FontData string) with the height scaled (rounded up, at least 1pt) or null for the default font */
	private static String fontCss(String fontData, float scale) {
		if (fontData == null || fontData.isEmpty()) {
			return null;
		}
		try {
			org.eclipse.swt.graphics.FontData fd = new org.eclipse.swt.graphics.FontData(fontData);
			int height = Math.max(1, (int) Math.ceil(fd.getHeight() * scale));
			return "font-family: '" + availableFont(fd.getName()).replace("'", "") + "';\n\tfont-size: " + height + "pt;\n\tfont-weight: "
					+ ((fd.getStyle() & org.eclipse.swt.SWT.BOLD) != 0 ? "bold" : "normal") + ";\n\tfont-style: "
					+ ((fd.getStyle() & org.eclipse.swt.SWT.ITALIC) != 0 ? "italic" : "normal") + ";";
		} catch (RuntimeException e) {
			return null;
		}
	}

	/*
	 * A font name can be a list of alternatives (e.g., "Inter, Segoe UI, Helvetica
	 * Neue"): the first installed font (the stylesheet is written on the computer of
	 * the user) or else the first name!
	 */
	static String availableFont(String names) {
		String[] list = names.split(",");
		if (list.length == 1) {
			return names.trim();
		}
		org.eclipse.swt.widgets.Display display = org.eclipse.swt.widgets.Display.getCurrent();
		if (display != null) {
			for (String name : list) {
				String n = name.trim();
				if (!n.isEmpty() && (display.getFontList(n, true).length > 0 || display.getFontList(n, false).length > 0)) {
					return n;
				}
			}
		}
		return list[0].trim();
	}

	/** A short description of a font (FontData string), e.g., "Verdana 12 bold", or "Default". */
	public static String describeFont(String fontData) {
		if (fontData == null || fontData.isEmpty()) {
			return "Default";
		}
		try {
			org.eclipse.swt.graphics.FontData fd = new org.eclipse.swt.graphics.FontData(fontData);
			return availableFont(fd.getName()) + " " + fd.getHeight() + ((fd.getStyle() & org.eclipse.swt.SWT.BOLD) != 0 ? " bold" : "")
					+ ((fd.getStyle() & org.eclipse.swt.SWT.ITALIC) != 0 ? " italic" : "");
		} catch (RuntimeException e) {
			return "Default";
		}
	}

	private String c(String key) {
		return "#" + hex(colors.get(key));
	}

	/*
	 * The tab row of the editor area: since Eclipse 4.42 a single tab row color is
	 * also set as the background of the whole tab folder (SWT: with a gradient its
	 * last color), e.g., of the empty editor area. The last color (a gradient part
	 * of 0 %) is the background of the editor area (see the rule with the console
	 * background below), the tab row keeps its color!
	 */
	private String editorAreaTabRow() {
		return c("tabRow") + " " + c("tabRow") + " " + c("consoleBackground") + " 100% 100%";
	}

	private static void colorDefinition(StringBuilder css, String color, String... names) {
		for (String n : names) {
			css.append("ColorDefinition#org-eclipse-ui-workbench-").append(n).append(" {\n\tcolor: ").append(color).append(";\n}\n\n");
		}
	}

	/**
	 * The CSS class of the non-modal Bio7 dialogs (e.g., the CSV Reader) which are
	 * styled like the modal dialogs:
	 * {@code shell.setData("org.eclipse.e4.ui.css.CssClassName", CustomTheme.DIALOG_CLASS)}.
	 */
	public static final String DIALOG_CLASS = "Bio7Dialog";

	/* The selectors of the widgets in the dialogs (the modal shells and the Bio7 dialogs), "" for the shells */
	private static String dialog(String... widgets) {
		StringBuilder selector = new StringBuilder();
		for (String shell : new String[] { "Shell[style~='SWT.APPLICATION_MODAL']", "Shell[style~='SWT.PRIMARY_MODAL']", "Shell." + DIALOG_CLASS }) {
			for (String widget : widgets) {
				if (selector.length() > 0) {
					selector.append(",\n");
				}
				selector.append(shell);
				if (!widget.isEmpty()) {
					selector.append(' ').append(widget);
				}
			}
		}
		return selector.toString();
	}

	private static void rule(StringBuilder css, String selector, String body) {
		css.append(selector).append(" {\n\t").append(body).append("\n}\n\n");
	}

	/* ######################## Helper ######################## */

	public static String hex(RGB rgb) {
		return String.format(Locale.ROOT, "%02x%02x%02x", rgb.red, rgb.green, rgb.blue);
	}

	public static RGB parse(String hex) {
		hex = hex.startsWith("#") ? hex.substring(1) : hex;
		int v = Integer.parseInt(hex, 16);
		return new RGB((v >> 16) & 0xff, (v >> 8) & 0xff, v & 0xff);
	}

	private static int parseInt(String s, int def) {
		try {
			return s == null ? def : Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			return def;
		}
	}
}
