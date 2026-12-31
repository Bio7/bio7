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

package com.eco.bio7.util;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferenceConverter;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.osgi.framework.Bundle;

/**
 * Changes the color of the Bio7 *.svg icons. The green of the Bio7 icons
 * (#638d43) and its shades are replaced by the icon color of the preferences
 * (one color for the light and one for the dark theme) and the white details
 * (e.g., the letters of the file icons) by the detail color. The recolored icons are
 * written once to the state location of this plugin and used instead of the
 * original icons. The Eclipse icons and the Bio7 logo keep their colors. A
 * change of the colors is applied after a restart.
 */
public final class IconColors {

	/** Preference key: true if the icons are recolored. */
	public static final String ENABLED = "ICON_COLOR_ENABLED";
	/** Preference key: the icon color of the light theme. */
	public static final String COLOR_LIGHT = "ICON_COLOR_LIGHT";
	/** Preference key: the icon color of the dark theme. */
	public static final String COLOR_DARK = "ICON_COLOR_DARK";
	/** Preference key: the detail color (white by default) of the light theme. */
	public static final String DETAIL_LIGHT = "ICON_DETAIL_LIGHT";
	/** Preference key: the detail color (white by default) of the dark theme. */
	public static final String DETAIL_DARK = "ICON_DETAIL_DARK";
	/** Preference key: the icon style (original, one, typical or drawn). */
	public static final String STYLE = "ICON_STYLE";
	/** The size of the icons of the main toolbar in points (default 20, 16 is the size of Eclipse). */
	public static final String TOOLBAR_ICON_SIZE = "TOOLBAR_ICON_SIZE";
	/** The size of the tools of the ImageJ toolbar in points (16: the size of ImageJ). */
	public static final String IMAGEJ_TOOLBAR_ICON_SIZE = "IMAGEJ_TOOLBAR_ICON_SIZE";
	/** The size of the icons of the view toolbars and tabs in points. */
	public static final String VIEW_ICON_SIZE = "VIEW_ICON_SIZE";
	/** The size of the icons of the buttons of the Bio7 views in points. */
	public static final String BUTTON_ICON_SIZE = "BUTTON_ICON_SIZE";
	/** Icon style: the Bio7 green. */
	public static final String STYLE_ORIGINAL = "original";
	/** The icon style of the active custom theme (empty: the icon style of the preferences). */
	public static final String THEME_STYLE = "ICON_STYLE_THEME";
	/** Icon style: one icon and detail color. */
	public static final String STYLE_ONE = "one";
	/** Icon style: the typical colors of the icon groups (recolored). */
	public static final String STYLE_TYPICAL = "typical";
	/** Icon style: icons drawn in their typical colors (multi-color), else recolored. */
	public static final String STYLE_DRAWN = "drawn";
	/** The bundle with the drawn icons (folder icons/color/bundle/path). */
	private static final String DRAWN_BUNDLE = "com.eco.bio7";

	/** The green of the Bio7 icons. */
	public static final RGB BIO7_GREEN = new RGB(0x63, 0x8d, 0x43);
	/** The default icon color of the dark theme (the light grey of the button texts of the dark theme). */
	public static final RGB DARK_ICON = new RGB(0xdd, 0xdd, 0xdd);
	/** The default detail color of the dark theme (dark details on the light icons). */
	public static final RGB DARK_DETAIL = new RGB(0x2b, 0x2b, 0x2b);
	/** The color of the details of the Bio7 icons. */
	public static final RGB WHITE = new RGB(0xff, 0xff, 0xff);

	/* Shades of the Bio7 green which are recolored (hue distance in degrees, minimal saturation)! */
	private static final float HUE_RANGE = 40f;
	private static final float MIN_SATURATION = 0.12f;
	/* White and light grey tones (without color) which are replaced by the detail color! */
	private static final float MIN_DETAIL_BRIGHTNESS = 0.8f;

	private static final Pattern HEX = Pattern.compile("#([0-9a-fA-F]{6}|[0-9a-fA-F]{3})(?![0-9a-fA-F])");
	private static final Pattern MASK = Pattern.compile("<mask\\b.*?</mask>", Pattern.DOTALL);
	private static final Pattern WHITE_NAME = Pattern.compile("((?:fill|stroke|stop-color)\\s*(?::|=)\\s*[\"']?)white\\b", Pattern.CASE_INSENSITIVE);

	private static final Map<String, URL> CACHE = new ConcurrentHashMap<String, URL>();

	/* The colors of this session (a change is applied after a restart)! */
	private static RGB sessionColor;
	private static RGB sessionDetail;
	private static String sessionStyle;
	private static String sessionGroups;

	private IconColors() {
	}

	/** The preference store with the icon colors (defaults are set). */
	public static IPreferenceStore getPreferenceStore() {
		IPreferenceStore store = Activator.getDefault().getPreferenceStore();
		store.setDefault(ENABLED, true);
		PreferenceConverter.setDefault(store, COLOR_LIGHT, BIO7_GREEN);
		PreferenceConverter.setDefault(store, COLOR_DARK, DARK_ICON);
		PreferenceConverter.setDefault(store, DETAIL_LIGHT, WHITE);
		PreferenceConverter.setDefault(store, DETAIL_DARK, DARK_DETAIL);
		/* Without a stored style: the colors of earlier versions (one color if enabled) */
		store.setDefault(STYLE, store.getBoolean(ENABLED) ? STYLE_ONE : STYLE_ORIGINAL);
		store.setDefault(ButtonStyle.STYLE, ButtonStyle.NATIVE);
		store.setDefault(TOOLBAR_ICON_SIZE, 20);
		store.setDefault(VIEW_ICON_SIZE, 16);
		store.setDefault(IMAGEJ_TOOLBAR_ICON_SIZE, 16);
		store.setDefault(BUTTON_ICON_SIZE, 16);
		return store;
	}

	/**
	 * The icon style of the preferences. Without a stored style it is "one" if
	 * the icon colors are enabled (the colors of earlier versions), else
	 * "original".
	 */
	public static String getPreferenceStyle() {
		IPreferenceStore store = getPreferenceStore();
		/* The style of the active custom theme */
		String theme = store.getString(THEME_STYLE);
		if (STYLE_ORIGINAL.equals(theme) || STYLE_ONE.equals(theme) || STYLE_TYPICAL.equals(theme) || STYLE_DRAWN.equals(theme)) {
			return theme;
		}
		String style = store.getString(STYLE);
		if (STYLE_ORIGINAL.equals(style) || STYLE_ONE.equals(style) || STYLE_TYPICAL.equals(style) || STYLE_DRAWN.equals(style)) {
			return style;
		}
		return store.getBoolean(ENABLED) ? STYLE_ONE : STYLE_ORIGINAL;
	}

	/** The icon style which is used in this session. */
	public static synchronized String getStyle() {
		if (sessionStyle == null) {
			try {
				sessionStyle = getPreferenceStyle();
			} catch (RuntimeException e) {
				sessionStyle = STYLE_ORIGINAL;
			}
		}
		return sessionStyle;
	}

	/** The colors of all groups in the preferences as text (to detect a change). */
	public static String getPreferenceGroups() {
		IPreferenceStore store = getPreferenceStore();
		StringBuilder b = new StringBuilder();
		for (IconGroups.Group g : IconGroups.GROUPS) {
			for (RGB c : IconGroups.colors(store, g)) {
				b.append(hex(c));
			}
		}
		return b.toString();
	}

	/** The colors of all groups (as text) which are used in this session. */
	public static synchronized String getSessionGroups() {
		if (sessionGroups == null) {
			try {
				sessionGroups = getPreferenceGroups();
			} catch (RuntimeException e) {
				sessionGroups = "";
			}
		}
		return sessionGroups;
	}

	/** True if the style uses the colors of the groups. */
	private static boolean typical() {
		String style = getStyle();
		return STYLE_TYPICAL.equals(style) || STYLE_DRAWN.equals(style);
	}

	/** The icon color of the preferences for the light or dark theme. */
	public static RGB getPreferenceColor(boolean dark) {
		IPreferenceStore store = getPreferenceStore();
		if (STYLE_ORIGINAL.equals(getPreferenceStyle())) {
			return BIO7_GREEN;
		}
		return PreferenceConverter.getColor(store, dark ? COLOR_DARK : COLOR_LIGHT);
	}

	/** The detail color of the preferences for the light or dark theme. */
	public static RGB getPreferenceDetail(boolean dark) {
		IPreferenceStore store = getPreferenceStore();
		if (STYLE_ORIGINAL.equals(getPreferenceStyle())) {
			return WHITE;
		}
		return PreferenceConverter.getColor(store, dark ? DETAIL_DARK : DETAIL_LIGHT);
	}

	/** The detail color which is used in this session. */
	public static synchronized RGB getDetailColor() {
		if (sessionDetail == null) {
			try {
				sessionDetail = getPreferenceDetail(Util.isDarkTheme());
			} catch (RuntimeException e) {
				sessionDetail = WHITE;
			}
		}
		return sessionDetail;
	}

	/** The icon color which is used in this session. */
	public static synchronized RGB getColor() {
		if (sessionColor == null) {
			try {
				sessionColor = getPreferenceColor(Util.isDarkTheme());
			} catch (RuntimeException e) {
				sessionColor = BIO7_GREEN;
			}
		}
		return sessionColor;
	}

	/** True if the icons are displayed with other colors than the Bio7 green and white. */
	public static boolean isActive() {
		return typical() || !BIO7_GREEN.equals(getColor()) || !WHITE.equals(getDetailColor());
	}

	/**
	 * Like {@link AbstractUIPlugin#imageDescriptorFromPlugin(String, String)} but
	 * a *.svg icon is returned with the icon color.
	 */
	public static ImageDescriptor imageDescriptorFromPlugin(String bundleId, String path) {
		/* The created images keep their source (rendered again in a larger icon size) */
		if (isActive() && isSvg(path)) {
			URL url = recolored(bundleId, path);
			if (url != null) {
				return IconSources.track(ImageDescriptor.createFromURL(url));
			}
		}
		return IconSources.track(AbstractUIPlugin.imageDescriptorFromPlugin(bundleId, path));
	}

	/**
	 * Returns the recolored icon for an icon URI of the application model
	 * (platform:/plugin/bundle/path.svg) or the URI itself.
	 */
	public static String recolorURI(String uri) {
		String original = originalURI(uri);
		if (original != null) {
			/* An icon which was recolored with other colors (e.g., stored in the model)! */
			uri = original;
		}
		if (uri == null || !isActive() || !isSvg(uri) || !uri.startsWith("platform:/plugin/")) {
			return uri;
		}
		String rest = uri.substring("platform:/plugin/".length());
		int slash = rest.indexOf('/');
		if (slash < 0) {
			return uri;
		}
		URL url = recolored(rest.substring(0, slash), rest.substring(slash + 1));
		return url == null ? uri : url.toString();
	}

	/*
	 * The original icon URI (platform:/plugin/bundle/path) of a recolored icon
	 * (state location/icons/colors/bundle/path) or null!
	 */
	private static String originalURI(String uri) {
		if (uri == null || !uri.startsWith("file:")) {
			return null;
		}
		try {
			String icons = Activator.getDefault().getStateLocation().append("icons").toFile().toURI().toString();
			if (!uri.startsWith(icons)) {
				return null;
			}
			String rest = uri.substring(icons.length()).replaceAll("^/+", "");
			/* colors/bundle/path! */
			int first = rest.indexOf('/');
			return first < 0 ? null : "platform:/plugin/" + rest.substring(first + 1);
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** Returns the recolored icon for the URL of a *.svg icon or the URL itself. */
	public static URL recolor(URL url, String bundleId, String path) {
		if (url == null || !isActive() || !isSvg(path)) {
			return url;
		}
		URL result = recolored(bundleId, path);
		return result == null ? url : result;
	}

	/**
	 * The recolored icon (a file which is created once) of a *.svg icon in a
	 * bundle or null if the icon keeps its colors.
	 */
	public static URL recolored(String bundleId, String path) {
		if (bundleId == null || !isActive() || !isSvg(path)) {
			return null;
		}
		if (!bundleId.startsWith("com.eco.bio7")) {
			return null;
		}
		String clean = path.replace("$nl$/", "").replaceAll("^/+", "");
		String key = bundleId + "/" + clean;
		URL cached = CACHE.get(key);
		if (cached != null) {
			return cached;
		}
		Bundle bundle = Platform.getBundle(bundleId);
		if (bundle == null) {
			return null;
		}
		URL source = FileLocator.find(bundle, IPath.fromPortableString(clean));
		if (source == null) {
			return null;
		}
		try {
			String svg = read(source);
			if (keepsColors(clean, svg)) {
				return null;
			}
			RGB color = getColor();
			RGB detail = getDetailColor();
			String folder = WHITE.equals(detail) ? hex(color) : hex(color) + "_" + hex(detail);
			String recolored = null;
			if (typical()) {
				boolean dark = Util.isDarkTheme();
				/* One folder for all icons of the style (the original path is restored from the folder below it) */
				folder = getStyle() + "_" + (dark ? "dark_" : "light_") + Integer.toHexString((getSessionGroups() + folder).hashCode());
				if (STYLE_DRAWN.equals(getStyle())) {
					recolored = drawn(bundleId, clean);
				}
				if (recolored == null && multiColor(svg)) {
					/* An icon which has already several typical colors (e.g., the Eclipse debug icons) */
					recolored = svg;
				}
				if (recolored == null) {
					/* A composed icon: base shape and badge in the colors of their groups */
					recolored = IconParts.recolor(svg, clean, dark, g -> IconGroups.colors(getPreferenceStore(), g));
				}
				if (recolored == null) {
					IconGroups.Group group = IconGroups.of(clean);
					if (group != null) {
						RGB[] c = IconGroups.colors(getPreferenceStore(), group);
						recolored = dark ? recolor(svg, c[2], c[3]) : recolor(svg, c[0], c[1]);
					}
				}
			}
			if (recolored == null) {
				recolored = recolor(svg, color, detail);
			}
			File file = Activator.getDefault().getStateLocation().append("icons").append(folder).append(bundleId).append(clean).toFile();
			/* Written again if changed (e.g., by a new version of the icon or of the recoloring)! */
			if (!file.exists() || !recolored.equals(Files.readString(file.toPath(), StandardCharsets.UTF_8))) {
				file.getParentFile().mkdirs();
				Files.writeString(file.toPath(), recolored, StandardCharsets.UTF_8);
			}
			URL url = file.toURI().toURL();
			CACHE.put(key, url);
			return url;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** True if the svg has saturated colors of clearly different hues (an icon in several colors). */
	public static boolean multiColor(String svg) {
		List<Float> hues = new ArrayList<Float>();
		Matcher m = HEX.matcher(svg);
		while (m.find()) {
			float[] hsb = parse(m.group(1)).getHSB();
			if (hsb[1] >= 0.25f && hsb[2] >= 0.25f) {
				for (Float h : hues) {
					if (Math.abs(hueDistance(hsb[0], h)) >= 90f) {
						return true;
					}
				}
				hues.add(hsb[0]);
			}
		}
		return false;
	}

	/* The drawn (multi-color) version of an icon or null! */
	private static String drawn(String bundleId, String path) {
		Bundle bundle = Platform.getBundle(DRAWN_BUNDLE);
		if (bundle == null) {
			return null;
		}
		URL url = FileLocator.find(bundle, IPath.fromPortableString("icons/color/" + bundleId + "/" + path));
		if (url == null) {
			return null;
		}
		try {
			return read(url);
		} catch (IOException e) {
			return null;
		}
	}

	/** True if a drawn (multi-color) version of the icon exists. */
	public static boolean hasDrawn(String bundleId, String path) {
		Bundle bundle = Platform.getBundle(DRAWN_BUNDLE);
		return bundle != null && FileLocator.find(bundle, IPath.fromPortableString("icons/color/" + bundleId + "/" + path)) != null;
	}

	/* The Eclipse icons and the Bio7 logo keep their colors! */
	private static boolean keepsColors(String path, String svg) {
		String head = svg.length() > 600 ? svg.substring(0, 600) : svg;
		if (head.contains("eclipse.platform.images")) {
			return true;
		}
		String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
		return path.contains("bio7app/") || name.startsWith("bio7") || name.startsWith("logo");
	}

	/**
	 * Replaces the Bio7 green and its shades in the svg text by the given color.
	 * The difference to the Bio7 green (hue, saturation, brightness) is kept, so
	 * that lighter and darker shades stay lighter and darker.
	 */
	public static String recolor(String svg, RGB target) {
		return recolor(svg, target, WHITE);
	}

	/**
	 * Replaces the Bio7 green and its shades by the given color and the white
	 * details (white and light grey tones) by the detail color.
	 */
	public static String recolor(String svg, RGB target, RGB detail) {
		return recolor(svg, BIO7_GREEN, target, detail);
	}

	/**
	 * Replaces the base color and its shades by the given color and the white
	 * details by the detail color (e.g., for the icons of plugins with another
	 * main color than the Bio7 green).
	 */
	public static String recolor(String svg, RGB baseColor, RGB target, RGB detail) {
		return recolor(svg, new RGB[] { baseColor }, target, detail);
	}

	/**
	 * Replaces several base colors and their shades by the given color (each color
	 * of the svg from the base nearest in hue, in one pass) and the white details by
	 * the detail color.
	 */
	public static String recolor(String svg, RGB[] baseColors, RGB target, RGB detail) {
		float[][] bases = new float[baseColors.length][];
		for (int i = 0; i < baseColors.length; i++) {
			bases[i] = baseColors[i].getHSB();
		}
		float[] to = target.getHSB();
		float[] det = detail.getHSB();
		boolean details = !WHITE.equals(detail);
		if (details) {
			svg = replaceOutsideMasks(svg);
		}
		/* The colors of the masks (black and white) define the transparency and are not changed! */
		List<int[]> masks = new ArrayList<int[]>();
		Matcher mm = MASK.matcher(svg);
		while (mm.find()) {
			masks.add(new int[] { mm.start(), mm.end() });
		}
		Matcher m = HEX.matcher(svg);
		StringBuilder out = new StringBuilder(svg.length());
		while (m.find()) {
			if (inside(masks, m.start())) {
				m.appendReplacement(out, Matcher.quoteReplacement(m.group()));
				continue;
			}
			RGB rgb = parse(m.group(1));
			float[] hsb = rgb.getHSB();
			String replacement = m.group();
			float[] base = bases[0];
			float dh = hueDistance(hsb[0], base[0]);
			for (float[] b : bases) {
				float d = hueDistance(hsb[0], b[0]);
				if (Math.abs(d) < Math.abs(dh)) {
					base = b;
					dh = d;
				}
			}
			if (hsb[1] >= MIN_SATURATION && Math.abs(dh) <= HUE_RANGE) {
				float h = (to[0] + dh + 360f) % 360f;
				float s = clamp(hsb[1] * ratio(to[1], base[1]));
				float b = clamp(hsb[2] * ratio(to[2], base[2]));
				replacement = "#" + hex(new RGB(h, s, b));
			} else if (details && hsb[1] < MIN_SATURATION && hsb[2] >= MIN_DETAIL_BRIGHTNESS) {
				/* Lighter tones stay lighter (the brightness of the detail color is scaled)! */
				replacement = "#" + hex(new RGB(det[0], det[1], clamp(det[2] * hsb[2])));
			}
			m.appendReplacement(out, Matcher.quoteReplacement(replacement));
		}
		m.appendTail(out);
		return out.toString();
	}

	/* The color name white as hex color (outside of the masks), so that it is replaced by the detail color! */
	private static String replaceOutsideMasks(String svg) {
		StringBuilder out = new StringBuilder(svg.length());
		Matcher mm = MASK.matcher(svg);
		int last = 0;
		while (mm.find()) {
			out.append(WHITE_NAME.matcher(svg.substring(last, mm.start())).replaceAll("$1#ffffff"));
			out.append(mm.group());
			last = mm.end();
		}
		out.append(WHITE_NAME.matcher(svg.substring(last)).replaceAll("$1#ffffff"));
		return out.toString();
	}

	private static boolean inside(List<int[]> ranges, int index) {
		for (int[] r : ranges) {
			if (index >= r[0] && index < r[1]) {
				return true;
			}
		}
		return false;
	}

	private static boolean isSvg(String path) {
		return path != null && path.toLowerCase(Locale.ROOT).endsWith(".svg");
	}

	private static float hueDistance(float h, float base) {
		float d = (h - base) % 360f;
		if (d > 180f) {
			d -= 360f;
		} else if (d < -180f) {
			d += 360f;
		}
		return d;
	}

	private static float ratio(float to, float base) {
		return base <= 0f ? 1f : to / base;
	}

	private static float clamp(float v) {
		return Math.max(0f, Math.min(1f, v));
	}

	private static RGB parse(String hex) {
		if (hex.length() == 3) {
			hex = "" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2);
		}
		int v = Integer.parseInt(hex, 16);
		return new RGB((v >> 16) & 0xFF, (v >> 8) & 0xFF, v & 0xFF);
	}

	/** The color as hex string without '#', e.g., 638d43. */
	public static String hex(RGB rgb) {
		return String.format(Locale.ROOT, "%02x%02x%02x", rgb.red, rgb.green, rgb.blue);
	}

	private static String read(URL url) throws IOException {
		try (InputStream in = url.openStream()) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			in.transferTo(out);
			return out.toString(StandardCharsets.UTF_8);
		}
	}
}
