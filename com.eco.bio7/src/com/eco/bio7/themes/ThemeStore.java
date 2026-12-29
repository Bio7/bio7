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
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.eclipse.e4.core.services.events.IEventBroker;
import org.eclipse.e4.ui.css.swt.theme.ITheme;
import org.eclipse.e4.ui.css.swt.theme.IThemeEngine;
import org.eclipse.e4.ui.model.application.MApplication;
import org.eclipse.jface.preference.IPersistentPreferenceStore;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferenceConverter;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.ui.PlatformUI;
import org.osgi.framework.Bundle;

import com.eco.bio7.util.IconColors;

import com.eco.bio7.Bio7Plugin;

/**
 * The custom themes: stored in folders of the state location (themes/name),
 * registered at the theme engine (next to the Bio7 default themes which are not
 * changed), activated, exported and imported (*.bio7theme files) and the
 * example themes of this plugin.
 */
public final class ThemeStore {

	/** The extension of an exported theme. */
	public static final String EXTENSION = "bio7theme";
	/* The active custom theme (folder name, empty for a default theme)! */
	private static final String ACTIVE = "THEME_ACTIVE_CUSTOM";
	/* The backup of the icon colors (older versions, removed)! */
	private static final String BACKUP = "THEME_ICON_COLORS_BACKUP.";
	private static final String[] ICON_KEYS = { IconColors.COLOR_LIGHT, IconColors.COLOR_DARK, IconColors.DETAIL_LIGHT, IconColors.DETAIL_DARK };
	/* Allowed files in a theme (no code)! */
	private static final Set<String> ALLOWED = Set.of("properties", "svg", "png", "jpg", "jpeg", "gif");
	private static final long MAX_SIZE = 20L * 1024 * 1024;
	/* Images which are converted to PNG when they are chosen as artwork (e.g., TIFF is not supported by SWT)! */
	private static final Set<String> CONVERTED = Set.of("tif", "tiff", "bmp");
	/* The example themes in this plugin! */
	private static final String EXAMPLES = "themes/examples/";
	/*
	 * The version of the example themes: an example of an older version is
	 * installed again if it has not been changed by the user!
	 */
	private static final int EXAMPLES_VERSION = 26;
	/* Examples of earlier versions (removed from Bio7): deleted if installed and unchanged */
	private static final List<String> REMOVED_EXAMPLES = List.of("autumn-harvest", "autumn-leaves", "cloud", "data-science", "dolphin", "dusk",
			"ecological-modeling", "fiery", "fog", "forest-night", "frost", "glacier", "daylight", "halloween", "lavender-haze", "meadow", "modern-light", "pebble", "porcelain", "sage-mist", "sandstone", "science", "spring", "summer", "winter");
	/* The name of the own image of the view tab rows in the theme folder (without the extension) */
	private static final String TAB_IMAGE = "tab-artwork";

	private static final Set<String> REGISTERED = new HashSet<String>();
	private static boolean listening;
	private static boolean iconListener;
	private static boolean applyingIconColors;

	private ThemeStore() {
	}

	/**
	 * Copies the example themes (once), registers the custom themes and activates
	 * the custom theme of the last session (called before the workbench window is
	 * opened, the Bio7 default themes are not changed).
	 */
	public static void startup() {
		/* The views which paint with own colors (e.g., the Snippets view) */
		ViewColors.install();
		/* The canvases of the flow editor: the backgrounds of the custom theme of the last session */
		ViewColors.applyFlowCanvases();
		/* GTK: the tab row of the empty editor area has the height of its tool bar */
		EmptyFolderHeight.install();
		/* The gaps of the window (below the main toolbar, between the views) */
		org.eclipse.swt.widgets.Display.getDefault().asyncExec(WindowGaps::apply);
		installExamples();
		registerAll();
		String active = activeFolder();
		/* The theme of the theme engine (e.g., selected in Preferences > Appearance)! */
		String engineTheme = org.eclipse.core.runtime.preferences.InstanceScope.INSTANCE.getNode("org.eclipse.e4.ui.css.swt.theme").get("themeid", "");
		if (CustomTheme.isCustomThemeId(engineTheme)) {
			active = CustomTheme.folderOf(engineTheme);
		}
		useOwnLightThemeId(engineTheme);
		if (!active.isEmpty()) {
			CustomTheme theme = find(active);
			if (theme != null) {
				activate(theme);
				return;
			}
		}
		/* A default theme: the colors of the views (e.g., the groups) when the workbench is running */
		org.eclipse.swt.widgets.Display.getDefault().asyncExec(ViewColors::apply);
	}

	/*
	 * macOS: the Bio7 light theme has an own id (e4_default can be the theme of
	 * org.eclipse.ui.themes). The light default theme of an older workspace (or of a
	 * new one, if the system is not dark) is switched to it.
	 */
	private static void useOwnLightThemeId(String engineTheme) {
		if (!"macosx".equals(org.eclipse.core.runtime.Platform.getOS())) {
			return;
		}
		boolean light = CustomTheme.LIGHT_ID.equals(engineTheme) || (engineTheme.isEmpty() && !org.eclipse.swt.widgets.Display.isSystemDarkTheme());
		if (!light) {
			return;
		}
		IThemeEngine engine = engine();
		if (engine == null) {
			return;
		}
		for (org.eclipse.e4.ui.css.swt.theme.ITheme t : engine.getThemes()) {
			if (CustomTheme.LIGHT_MAC_ID.equals(t.getId())) {
				FrameImages.protect();
				engine.setTheme(t, true);
				return;
			}
		}
	}

	/** The folder with the custom themes. */
	public static File folder() {
		File dir = Bio7Plugin.getDefault().getStateLocation().append("themes").toFile();
		dir.mkdirs();
		return dir;
	}

	public static File dir(CustomTheme theme) {
		return new File(folder(), theme.getFolderName());
	}

	/** All custom themes (sorted by name). */
	public static List<CustomTheme> themes() {
		List<CustomTheme> list = new ArrayList<CustomTheme>();
		File[] dirs = folder().listFiles(File::isDirectory);
		if (dirs != null) {
			for (File dir : dirs) {
				try {
					list.add(CustomTheme.load(dir));
				} catch (IOException | RuntimeException e) {
					/* Not a theme! */
				}
			}
		}
		list.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
		return list;
	}

	public static CustomTheme find(String folderName) {
		File dir = new File(folder(), folderName);
		try {
			return dir.isDirectory() ? CustomTheme.load(dir) : null;
		} catch (IOException e) {
			return null;
		}
	}

	/** A new folder name for a theme name. */
	public static String newFolderName(String name) {
		String base = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
		if (base.isEmpty()) {
			base = "theme";
		}
		String folder = base;
		for (int i = 2; new File(folder(), folder).exists(); i++) {
			folder = base + "-" + i;
		}
		return folder;
	}

	public static void save(CustomTheme theme) throws IOException {
		theme.save(dir(theme));
	}

	public static void delete(CustomTheme theme) {
		if (theme.getFolderName().equals(activeFolder())) {
			activateDefault(theme.isDark());
		}
		deleteTree(dir(theme));
	}

	/* ######################## Theme engine ######################## */

	public static IThemeEngine engine() {
		MApplication app = PlatformUI.getWorkbench().getService(MApplication.class);
		return app == null ? null : app.getContext().get(IThemeEngine.class);
	}

	/*
	 * The stylesheet of a theme saved by an older version of Bio7 is generated
	 * again (e.g., with new rules), before the theme engine reads it!
	 */
	private static void updateCss(CustomTheme theme) {
		File css = new File(dir(theme), CustomTheme.CSS);
		try {
			String generated = theme.toCss();
			if (!css.exists() || !generated.equals(Files.readString(css.toPath()))) {
				Files.writeString(css.toPath(), generated);
			}
		} catch (IOException e) {
			/* The old stylesheet is used! */
		}
	}

	/** Registers the theme (once, the stylesheet is read again when the theme is set). */
	public static void register(CustomTheme theme) {
		IThemeEngine engine = engine();
		if (engine == null || REGISTERED.contains(theme.getThemeId())) {
			return;
		}
		for (ITheme t : engine.getThemes()) {
			if (t.getId().equals(theme.getThemeId())) {
				REGISTERED.add(theme.getThemeId());
				return;
			}
		}
		try {
			String css = new File(dir(theme), CustomTheme.CSS).toURI().toString();
			engine.registerTheme(theme.getThemeId(), theme.getName() + " (Custom)", css);
			REGISTERED.add(theme.getThemeId());
		} catch (IllegalArgumentException e) {
			REGISTERED.add(theme.getThemeId());
		}
	}

	public static void registerAll() {
		for (CustomTheme theme : themes()) {
			updateCss(theme);
			register(theme);
		}
		listenToThemeChanges();
		listenToIconColors();
		/* The window layout of the active theme (perspective switcher, toolbars) */
		IThemeEngine engine = engine();
		ITheme active = engine == null ? null : engine.getActiveTheme();
		WindowLayout.apply(active != null && CustomTheme.isCustomThemeId(active.getId()) ? find(CustomTheme.folderOf(active.getId())) : null);
	}

	/*
	 * The icon colors changed in the icon preferences are the icon colors of the
	 * active custom theme (stored in the theme)!
	 */
	private static void listenToIconColors() {
		if (iconListener) {
			return;
		}
		iconListener = true;
		IconColors.getPreferenceStore().addPropertyChangeListener(event -> {
			String active = activeFolder();
			if (active.isEmpty() || applyingIconColors) {
				return;
			}
			CustomTheme theme = find(active);
			if (theme == null) {
				return;
			}
			String property = event.getProperty();
			IPreferenceStore icons = IconColors.getPreferenceStore();
			String color = theme.isDark() ? IconColors.COLOR_DARK : IconColors.COLOR_LIGHT;
			String detail = theme.isDark() ? IconColors.DETAIL_DARK : IconColors.DETAIL_LIGHT;
			if (property.equals(color) || property.equals(detail)) {
				theme.setColor("iconColor", PreferenceConverter.getColor(icons, color));
				theme.setColor("iconDetail", PreferenceConverter.getColor(icons, detail));
				try {
					save(theme);
				} catch (IOException e) {
					/* The theme keeps its colors! */
				}
			}
		});
	}

	/** The folder of the active custom theme or an empty string. */
	public static String activeFolder() {
		return Bio7Plugin.getDefault().getPreferenceStore().getString(ACTIVE);
	}

	/** Activates a custom theme (colors, artwork and icon colors). */
	public static void activate(CustomTheme theme) {
		try {
			/* The stylesheet is written again (e.g., with the stylesheets of new plugins)! */
			save(theme);
		} catch (IOException e) {
			/* The stylesheet of the last save! */
		}
		register(theme);
		IThemeEngine engine = engine();
		if (engine == null) {
			return;
		}
		Bio7Plugin.getDefault().getPreferenceStore().setValue(ACTIVE, theme.getFolderName());
		setIconColors(theme);
		setEngineTheme(engine, theme.getThemeId());
		ToolbarArtwork.setTheme(theme, dir(theme));
		/* After the preferences of the theme (stylesheets)! */
		org.eclipse.swt.widgets.Display.getDefault().asyncExec(() -> {
			setEditorBackground(theme);
			ViewColors.apply();
		});
		flush();
	}

	/*
	 * The theme engine does nothing if the theme is already active, so the changed
	 * stylesheet of the active theme (e.g., new colors) is loaded with "force"
	 * (ThemeEngine, not in the interface)!
	 */
	private static void setEngineTheme(IThemeEngine engine, String id) {
		/* The frames of the toolbars keep valid images (else an endless restyling, see FrameImages) */
		FrameImages.protect();
		ITheme active = engine.getActiveTheme();
		if (active != null && id.equals(active.getId())) {
			try {
				engine.getClass().getMethod("setTheme", ITheme.class, boolean.class, boolean.class).invoke(engine, active, true, true);
				return;
			} catch (ReflectiveOperationException | RuntimeException e) {
				/* The normal method! */
			}
		}
		engine.setTheme(id, true);
	}

	/* ######################## Editor background ######################## */

	private static final String EDITORS = "org.eclipse.ui.editors";
	private static final String EDITOR_BACKGROUND = "AbstractTextEditor.Color.Background";
	private static final String EDITOR_BACKGROUND_DEFAULT = "AbstractTextEditor.Color.Background.SystemDefault";
	private static final String EDITOR_FOREGROUND = "AbstractTextEditor.Color.Foreground";
	private static final String EDITOR_FOREGROUND_DEFAULT = "AbstractTextEditor.Color.Foreground.SystemDefault";
	private static final String EDITOR_SET = "THEME_EDITOR_BACKGROUND_SET";

	/* The text editors have the editor background and text color of the custom theme! */
	private static void setEditorBackground(CustomTheme theme) {
		RGB background = theme.getColor("editorBackground");
		RGB text = theme.getColor("editorText");
		org.eclipse.core.runtime.preferences.IEclipsePreferences node = org.eclipse.core.runtime.preferences.InstanceScope.INSTANCE.getNode(EDITORS);
		node.putBoolean(EDITOR_BACKGROUND_DEFAULT, false);
		node.put(EDITOR_BACKGROUND, background.red + "," + background.green + "," + background.blue);
		node.putBoolean(EDITOR_FOREGROUND_DEFAULT, false);
		node.put(EDITOR_FOREGROUND, text.red + "," + text.green + "," + text.blue);
		Bio7Plugin.getDefault().getPreferenceStore().setValue(EDITOR_SET, true);
		try {
			node.flush();
		} catch (org.osgi.service.prefs.BackingStoreException e) {
			/* Written at shutdown! */
		}
		flush();
	}

	/* The editor background of a custom theme is removed (the default theme sets its own)! */
	private static void removeEditorBackground() {
		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		if (!store.getBoolean(EDITOR_SET)) {
			return;
		}
		org.eclipse.core.runtime.preferences.IEclipsePreferences node = org.eclipse.core.runtime.preferences.InstanceScope.INSTANCE.getNode(EDITORS);
		node.remove(EDITOR_BACKGROUND);
		node.remove(EDITOR_BACKGROUND_DEFAULT);
		node.remove(EDITOR_FOREGROUND);
		node.remove(EDITOR_FOREGROUND_DEFAULT);
		store.setToDefault(EDITOR_SET);
		try {
			node.flush();
		} catch (org.osgi.service.prefs.BackingStoreException e) {
			/* Written at shutdown! */
		}
	}

	/**
	 * Restarts Bio7 when no dialog is open anymore (e.g., the preferences dialog
	 * which asked for the restart): a restart with an open modal dialog can fail
	 * silently (Windows, Linux). If the workbench doesn't restart, the user is told
	 * to restart Bio7 manually.
	 */
	public static void restartWhenDialogsClosed() {
		org.eclipse.swt.widgets.Display display = PlatformUI.getWorkbench().getDisplay();
		display.asyncExec(new Runnable() {
			private int waited;

			@Override
			public void run() {
				if (display.isDisposed() || PlatformUI.getWorkbench().isClosing()) {
					return;
				}
				/* The dialog is closed after the button which asked for the restart (wait at most a minute) */
				if (modalShellOpen(display) && waited++ < 300) {
					display.timerExec(200, this);
					return;
				}
				flush();
				if (!PlatformUI.getWorkbench().restart()) {
					org.eclipse.jface.dialogs.MessageDialog.openInformation(display.getActiveShell(), "Restart",
							"Bio7 could not be restarted automatically. Please restart Bio7 to apply the changes.");
				}
			}
		});
	}

	private static boolean modalShellOpen(org.eclipse.swt.widgets.Display display) {
		int modal = org.eclipse.swt.SWT.APPLICATION_MODAL | org.eclipse.swt.SWT.PRIMARY_MODAL | org.eclipse.swt.SWT.SYSTEM_MODAL;
		for (org.eclipse.swt.widgets.Shell shell : display.getShells()) {
			if (!shell.isDisposed() && shell.isVisible() && (shell.getStyle() & modal) != 0) {
				return true;
			}
		}
		return false;
	}

	/* The preferences are written immediately (e.g., before a restart)! */
	private static void flush() {
		for (IPreferenceStore store : new IPreferenceStore[] { Bio7Plugin.getDefault().getPreferenceStore(), IconColors.getPreferenceStore() }) {
			if (store instanceof IPersistentPreferenceStore && store.needsSaving()) {
				try {
					((IPersistentPreferenceStore) store).save();
				} catch (IOException e) {
					/* Written at shutdown! */
				}
			}
		}
	}

	/** Activates the Bio7 light or dark default theme (not changed by the custom themes). */
	public static void activateDefault(boolean dark) {
		Bio7Plugin.getDefault().getPreferenceStore().setValue(ACTIVE, "");
		restoreIconColors();
		removeEditorBackground();
		ToolbarArtwork.setTheme(null, null);
		IThemeEngine engine = engine();
		if (engine != null) {
			FrameImages.protect();
			engine.setTheme(dark ? CustomTheme.DARK_ID : CustomTheme.lightThemeId(), true);
		}
		/* After the stylesheets of the default theme (e.g., the colors of the memory display follow its background) */
		org.eclipse.swt.widgets.Display.getDefault().asyncExec(ViewColors::apply);
		flush();
	}

	/* The artwork follows the theme of the Eclipse theme selection (e.g., Preferences > Appearance)! */
	private static void listenToThemeChanges() {
		if (listening) {
			return;
		}
		IEventBroker broker = PlatformUI.getWorkbench().getService(IEventBroker.class);
		if (broker == null) {
			return;
		}
		listening = true;
		/* Also for a theme switch of the Eclipse preferences (see FrameImages) */
		org.eclipse.swt.widgets.Display display = org.eclipse.swt.widgets.Display.getDefault();
		display.asyncExec(() -> FrameImages.install(display));
		/* The readable drop-down lists of the combos (Windows, a dark theme) */
		display.asyncExec(() -> WindowsDarkMode.install(display));
		broker.subscribe(IThemeEngine.Events.THEME_CHANGED, event -> {
			Object t = event.getProperty(IThemeEngine.Events.THEME);
			String id = t instanceof ITheme ? ((ITheme) t).getId() : null;
			/*
			 * The window layout of the theme (also of the active theme saved again in the
			 * editor), after the other handlers of the event (e.g., the reset of the
			 * preferences set by the stylesheet of the previous theme)!
			 */
			CustomTheme layout = CustomTheme.isCustomThemeId(id) ? find(CustomTheme.folderOf(id)) : null;
			org.eclipse.swt.widgets.Display.getDefault().asyncExec(() -> WindowLayout.apply(layout));
			if (CustomTheme.isCustomThemeId(id)) {
				CustomTheme theme = find(CustomTheme.folderOf(id));
				CustomTheme current = ToolbarArtwork.getTheme();
				if (theme != null && (current == null || !current.getFolderName().equals(theme.getFolderName()))) {
					Bio7Plugin.getDefault().getPreferenceStore().setValue(ACTIVE, theme.getFolderName());
					ToolbarArtwork.setTheme(theme, dir(theme));
					org.eclipse.swt.widgets.Display.getDefault().asyncExec(() -> {
						setEditorBackground(theme);
						ViewColors.apply();
					});
					flush();
				}
			} else if (ToolbarArtwork.getTheme() != null) {
				Bio7Plugin.getDefault().getPreferenceStore().setValue(ACTIVE, "");
				ToolbarArtwork.setTheme(null, null);
				removeEditorBackground();
				ViewColors.apply();
				flush();
			} else {
				/* Between the default themes (e.g., the grid selection of the dark theme) after the theme was changed */
				org.eclipse.swt.widgets.Display.getDefault().asyncExec(ViewColors::apply);
			}
		});
	}

	/* ######################## Icon colors ######################## */

	private static void setIconColors(CustomTheme theme) {
		IPreferenceStore icons = IconColors.getPreferenceStore();
		applyingIconColors = true;
		try {
			icons.setValue(IconColors.ENABLED, true);
			PreferenceConverter.setValue(icons, theme.isDark() ? IconColors.COLOR_DARK : IconColors.COLOR_LIGHT, theme.getColor("iconColor"));
			PreferenceConverter.setValue(icons, theme.isDark() ? IconColors.DETAIL_DARK : IconColors.DETAIL_LIGHT, theme.getColor("iconDetail"));
			/* The icon and button style of the theme (empty or native: the styles of the icon preferences) */
			if (theme.getIconStyle().isEmpty()) {
				icons.setToDefault(IconColors.THEME_STYLE);
			} else {
				icons.setValue(IconColors.THEME_STYLE, theme.getIconStyle());
			}
			String buttons = theme.getButtonStyle();
			if (com.eco.bio7.util.ButtonStyle.isStyle(buttons) && !com.eco.bio7.util.ButtonStyle.NATIVE.equals(buttons)) {
				icons.setValue(com.eco.bio7.util.ButtonStyle.THEME_STYLE, buttons);
			} else {
				icons.setToDefault(com.eco.bio7.util.ButtonStyle.THEME_STYLE);
			}
		} finally {
			applyingIconColors = false;
		}
	}

	/* The Bio7 default themes have the default icon colors (the Bio7 green and white)! */
	private static void restoreIconColors() {
		IPreferenceStore icons = IconColors.getPreferenceStore();
		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		applyingIconColors = true;
		try {
			icons.setToDefault(IconColors.ENABLED);
			icons.setToDefault(IconColors.THEME_STYLE);
			icons.setToDefault(com.eco.bio7.util.ButtonStyle.THEME_STYLE);
			for (String key : ICON_KEYS) {
				icons.setToDefault(key);
				/* The backup of older versions! */
				store.setToDefault(BACKUP + key);
			}
		} finally {
			applyingIconColors = false;
		}
	}

	/** True if the icon colors of the session differ from the icon colors of the theme (a restart is needed). */
	public static boolean iconColorsChanged(boolean dark) {
		RGB color = IconColors.getPreferenceColor(dark);
		RGB detail = IconColors.getPreferenceDetail(dark);
		return dark == com.eco.bio7.util.Util.isDarkTheme() && (!color.equals(IconColors.getColor()) || !detail.equals(IconColors.getDetailColor()))
				/* The icon and button styles (e.g., of the theme) */
				|| !IconColors.getPreferenceStyle().equals(IconColors.getStyle())
				|| !com.eco.bio7.util.ButtonStyle.getPreferenceStyle().equals(com.eco.bio7.util.ButtonStyle.getStyle());
	}

	/* ######################## Export and import ######################## */

	/**
	 * Exports the theme folder as one file (zip). A theme without own gaps is
	 * exported with the gaps of the preferences (the gaps of the exported look,
	 * e.g., no gap below the toolbar for a continuous artwork)!
	 */
	public static void export(CustomTheme theme, File file) throws IOException {
		save(theme);
		File dir = dir(theme);
		File tmp = null;
		File properties = new File(dir, CustomTheme.PROPERTIES);
		if (!theme.hasGaps()) {
			tmp = Files.createTempDirectory("bio7theme").toFile();
			CustomTheme exported = theme.copy(theme.getFolderName());
			exported.setGaps(WindowGaps.getPreferenceToolbarGap(), WindowGaps.getPreferenceViewsGap());
			exported.save(tmp);
			properties = new File(tmp, CustomTheme.PROPERTIES);
		}
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
			File[] files = dir.listFiles(File::isFile);
			if (files != null) {
				for (File f : files) {
					if (allowed(f.getName()) || f.getName().equals(CustomTheme.CSS)) {
						/* The description with the gaps (see above) */
						File source = f.getName().equals(CustomTheme.PROPERTIES) ? properties : f;
						zip.putNextEntry(new ZipEntry(f.getName()));
						Files.copy(source.toPath(), zip);
						zip.closeEntry();
					}
				}
			}
		} finally {
			if (tmp != null) {
				deleteTree(tmp);
			}
		}
	}

	/**
	 * The bundled example theme with the folder name of the theme or null (e.g., for
	 * the original colors of an example installed by an older version).
	 */
	public static CustomTheme bundledExample(CustomTheme theme) {
		URL url = Bio7Plugin.getDefault().getBundle().getEntry(EXAMPLES + theme.getFolderName() + "/" + CustomTheme.PROPERTIES);
		if (url == null) {
			return null;
		}
		try (InputStream in = url.openStream()) {
			return CustomTheme.load(in, theme.getFolderName());
		} catch (IOException e) {
			return null;
		}
	}

	/** Imports a theme file (only the theme description and images, no subfolders). */
	public static CustomTheme importTheme(File file) throws IOException {
		File tmp = Files.createTempDirectory("bio7theme").toFile();
		try {
			long total = 0;
			try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(file.toPath()))) {
				ZipEntry entry;
				while ((entry = zip.getNextEntry()) != null) {
					String name = entry.getName();
					if (entry.isDirectory() || name.contains("/") || name.contains("\\") || name.contains("..") || !allowed(name)) {
						continue;
					}
					File out = new File(tmp, name);
					total += Files.copy(zip, out.toPath(), StandardCopyOption.REPLACE_EXISTING);
					if (total > MAX_SIZE) {
						throw new IOException("The theme is too large (max. 20 MB).");
					}
				}
			}
			if (!new File(tmp, CustomTheme.PROPERTIES).isFile()) {
				throw new IOException("The file contains no theme (theme.properties is missing).");
			}
			CustomTheme loaded = CustomTheme.load(tmp);
			CustomTheme theme = loaded.copy(newFolderName(loaded.getName()));
			if (!theme.hasOriginalColors()) {
				theme.markOriginalColors();
			}
			File dir = dir(theme);
			dir.mkdirs();
			File[] files = tmp.listFiles(File::isFile);
			if (files != null) {
				for (File f : files) {
					Files.copy(f.toPath(), new File(dir, f.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
				}
			}
			save(theme);
			register(theme);
			return theme;
		} finally {
			deleteTree(tmp);
		}
	}

	/** Copies an image into the theme folder (the artwork of the theme). */
	public static String copyArtwork(CustomTheme theme, File image) throws IOException {
		return copyImage(theme, image, "artwork");
	}

	/** Copies an image into the theme folder (the own image of the view tab rows). */
	public static String copyTabImage(CustomTheme theme, File image) throws IOException {
		return copyImage(theme, image, TAB_IMAGE);
	}

	/** Removes the own image of the view tab rows (the tab rows show the toolbar image again). */
	public static void removeTabImage(CustomTheme theme) {
		File[] old = dir(theme).listFiles((d, n) -> n.startsWith(TAB_IMAGE + "."));
		if (old != null) {
			for (File f : old) {
				f.delete();
			}
		}
		theme.setTabImage("");
	}

	/* The image is stored as <prefix>.<extension>, an older image with the prefix is replaced */
	private static String copyImage(CustomTheme theme, File image, String prefix) throws IOException {
		String extension = image.getName().substring(image.getName().lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
		boolean convert = CONVERTED.contains(extension);
		if ((!allowed(image.getName()) && !convert) || image.getName().endsWith(".properties")) {
			throw new IOException("Only SVG, PNG, JPG, GIF, TIFF or BMP images are supported.");
		}
		if (image.length() > MAX_SIZE) {
			throw new IOException("The image is too large (max. 20 MB).");
		}
		java.awt.image.BufferedImage converted = null;
		if (convert) {
			converted = javax.imageio.ImageIO.read(image);
			if (converted == null) {
				throw new IOException("The image cannot be read (unsupported " + extension.toUpperCase(Locale.ROOT) + " format).");
			}
		}
		File dir = dir(theme);
		dir.mkdirs();
		String name = prefix + "." + (convert ? "png" : extension);
		File[] old = dir.listFiles((d, n) -> n.startsWith(prefix + "."));
		if (old != null) {
			for (File f : old) {
				f.delete();
			}
		}
		if (converted != null) {
			/* Stored as PNG (supported by SWT and in shared themes)! */
			javax.imageio.ImageIO.write(converted, "png", new File(dir, name));
		} else {
			Files.copy(image.toPath(), new File(dir, name).toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
		return name;
	}

	private static boolean allowed(String name) {
		int dot = name.lastIndexOf('.');
		return dot > 0 && ALLOWED.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
	}

	/* ######################## Examples ######################## */

	/** Copies the example themes of this plugin (once, a deleted example is not copied again). */
	public static void installExamples() {
		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		removeExamples(store);
		Bundle bundle = Bio7Plugin.getDefault().getBundle();
		Enumeration<String> paths = bundle.getEntryPaths(EXAMPLES);
		if (paths == null) {
			return;
		}
		while (paths.hasMoreElements()) {
			String path = paths.nextElement();
			String folder = path.substring(EXAMPLES.length()).replace("/", "");
			if (folder.isEmpty() || store.getInt("THEME_EXAMPLE_VERSION." + folder) >= EXAMPLES_VERSION) {
				continue;
			}
			File dir = new File(folder(), folder);
			if (store.getBoolean("THEME_EXAMPLE_INSTALLED." + folder) && !unchangedExample(dir, store.getString("THEME_EXAMPLE_SIGNATURE." + folder))) {
				/* Changed by the user (or deleted): not installed again! */
				store.setValue("THEME_EXAMPLE_VERSION." + folder, EXAMPLES_VERSION);
				continue;
			}
			Enumeration<String> files = bundle.getEntryPaths(path);
			if (files == null) {
				continue;
			}
			dir.mkdirs();
			while (files.hasMoreElements()) {
				String file = files.nextElement();
				URL url = bundle.getEntry(file);
				try (InputStream in = url.openStream()) {
					Files.copy(in, new File(dir, file.substring(file.lastIndexOf('/') + 1)).toPath(), StandardCopyOption.REPLACE_EXISTING);
				} catch (IOException e) {
					/* Next file! */
				}
			}
			try {
				/* Writes the stylesheet (for the operating system)! */
				CustomTheme theme = CustomTheme.load(dir);
				theme.markOriginalColors();
				save(theme);
				store.setValue("THEME_EXAMPLE_SIGNATURE." + folder, theme.signature());
			} catch (IOException e) {
				deleteTree(dir);
				continue;
			}
			store.setValue("THEME_EXAMPLE_INSTALLED." + folder, true);
			store.setValue("THEME_EXAMPLE_VERSION." + folder, EXAMPLES_VERSION);
		}
		flush();
	}

	/*
	 * Deletes the installed examples which were removed from Bio7, if they are
	 * unchanged (a theme changed by the user is kept) and not active.
	 */
	private static void removeExamples(IPreferenceStore store) {
		String active = activeFolder();
		for (String folder : REMOVED_EXAMPLES) {
			if (!store.getBoolean("THEME_EXAMPLE_INSTALLED." + folder)) {
				continue;
			}
			File dir = new File(folder(), folder);
			if (dir.isDirectory() && !folder.equals(active) && unchangedExample(dir, store.getString("THEME_EXAMPLE_SIGNATURE." + folder))) {
				deleteTree(dir);
			}
			if (!dir.exists()) {
				store.setToDefault("THEME_EXAMPLE_INSTALLED." + folder);
				store.setToDefault("THEME_EXAMPLE_SIGNATURE." + folder);
				store.setToDefault("THEME_EXAMPLE_VERSION." + folder);
			}
		}
	}

	/*
	 * True if the installed example is unchanged. The examples of the first version
	 * have no signature (installed again, the themes were new in this version)!
	 */
	private static boolean unchangedExample(File dir, String signature) {
		if (!dir.isDirectory()) {
			return false;
		}
		if (signature.isEmpty()) {
			return true;
		}
		try {
			return CustomTheme.load(dir).matchesSignature(signature);
		} catch (IOException e) {
			return false;
		}
	}

	private static void deleteTree(File file) {
		File[] children = file.listFiles();
		if (children != null) {
			for (File c : children) {
				deleteTree(c);
			}
		}
		file.delete();
	}

}
