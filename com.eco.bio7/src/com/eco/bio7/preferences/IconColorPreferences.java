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

package com.eco.bio7.preferences;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.ColorFieldEditor;
import org.eclipse.jface.preference.ColorSelector;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.RadioGroupFieldEditor;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.util.PropertyChangeEvent;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

import com.eco.bio7.Bio7Plugin;
import com.eco.bio7.util.ButtonStyle;
import com.eco.bio7.util.IconColors;
import com.eco.bio7.util.IconGroups;
import com.eco.bio7.util.ThemedColorSelector;

/**
 * The preferences of the icons: the icon style (the Bio7 green, one color, the
 * typical colors of the icon groups recolored or drawn), the colors of the
 * groups and the style of the buttons of the Bio7 views. A preview shows icons
 * and buttons with the selected settings in the light and the dark theme. A
 * change is applied after a restart.
 */
public class IconColorPreferences extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

	/* Some icons for the preview! */
	private static final String[] PREVIEW = { "icons/maintoolbar/play_pause.svg", "icons/views/savefile.svg", "icons/views/deleteaction.svg",
			"icons/maintoolbar/create_project_file.svg", "icons/maintoolbar/r.svg", "icons/editor/python.svg", "icons/editor/java.svg",
			"icons/views/imagejview.svg", "icons/views/tableview.svg", "icons/views/linechartview.svg", "icons/views/geoview.svg",
			"icons/geo/vectorlayer.svg", "icons/geo/openvector.svg", "icons/geo/saveraster.svg", "icons/views/console.svg",
			"icons/maintoolbar/setup.svg" };
	/* The icons of the preview buttons (the last button has a text)! */
	private static final String[] BUTTONS = { "icons/geo/openraster.svg", "icons/views/savefile.svg", "icons/editor/rinterpret.svg",
			"icons/views/deleteaction.svg", "icons/views/tableview.svg" };

	/* Size of a preview row, distance of the icons and margin! */
	private static final int ROW = 32;
	private static final int STEP = 26;
	private static final int PAD = 10;

	private RadioGroupFieldEditor style;
	private ColorFieldEditor light;
	private ColorFieldEditor dark;
	private ColorFieldEditor detailLight;
	private ColorFieldEditor detailDark;
	private String styleValue;
	private String buttonValue;
	private final List<ColorSelector[]> groupSelectors = new ArrayList<>();
	private final List<Label> groupLabels = new ArrayList<>();
	private Canvas preview;
	private final List<Image> lightImages = new ArrayList<Image>();
	private final List<Image> darkImages = new ArrayList<Image>();
	private final List<Image> lightButtons = new ArrayList<Image>();
	private final List<Image> darkButtons = new ArrayList<Image>();
	private int previewCount;

	public IconColorPreferences() {
		super(GRID);
		setPreferenceStore(IconColors.getPreferenceStore());
		String description = "The look of the Bio7 icons (*.svg).\nThe Eclipse icons and the Bio7 logo keep their colors.\nA change of the style or colors is applied after a restart, the icon sizes at once.";
		/* The styles of the active custom theme win (Preferences > Theme) */
		String themeIcons = IconColors.getPreferenceStore().getString(IconColors.THEME_STYLE);
		if (!themeIcons.isEmpty()) {
			description += "\nThe active theme sets the icon style (Preferences Appearance): the setting below applies with the other themes.";
		}
		setDescription(description);
	}

	@Override
	public void init(IWorkbench workbench) {
	}

	@Override
	protected void createFieldEditors() {
		Composite parent = getFieldEditorParent();
		IPreferenceStore store = getPreferenceStore();
		styleValue = store.getString(IconColors.STYLE);
		/* The buttons of the preview in the button style (Preferences Appearance) */
		buttonValue = ButtonStyle.getPreferenceStyle();
		style = new RadioGroupFieldEditor(IconColors.STYLE, "Icon style", 1,
				new String[][] { { "Bio7 green (original)", IconColors.STYLE_ORIGINAL }, { "One color (icon and detail color below)", IconColors.STYLE_ONE },
						{ "Typical colors, recolored by function (group colors below)", IconColors.STYLE_TYPICAL },
						{ "Typical colors, drawn (multi-color icons, else recolored)", IconColors.STYLE_DRAWN } },
				parent, true);
		addField(style);
		light = new com.eco.bio7.util.ThemedColorFieldEditor(IconColors.COLOR_LIGHT, "Icon color (light theme)", parent);
		addField(light);
		dark = new com.eco.bio7.util.ThemedColorFieldEditor(IconColors.COLOR_DARK, "Icon color (dark theme)", parent);
		addField(dark);
		detailLight = new com.eco.bio7.util.ThemedColorFieldEditor(IconColors.DETAIL_LIGHT, "Detail color (light theme)", parent);
		addField(detailLight);
		detailDark = new com.eco.bio7.util.ThemedColorFieldEditor(IconColors.DETAIL_DARK, "Detail color (dark theme)", parent);
		addField(detailDark);
		groupTable(parent);
		/* The icon sizes (the *.svg icons rendered sharp, others scaled) */
		addField(new org.eclipse.jface.preference.ComboFieldEditor(IconColors.TOOLBAR_ICON_SIZE, "Main toolbar icon size (points):",
				com.eco.bio7.rcp.IconSize.MAIN_SIZES, parent));
		addField(new org.eclipse.jface.preference.ComboFieldEditor(IconColors.IMAGEJ_TOOLBAR_ICON_SIZE, "ImageJ toolbar icon size (points):",
				com.eco.bio7.rcp.IconSize.SIZES, parent));
		addField(new org.eclipse.jface.preference.ComboFieldEditor(IconColors.VIEW_ICON_SIZE, "View toolbar and tab icon size (points):",
				com.eco.bio7.rcp.IconSize.SIZES, parent));
		addField(new org.eclipse.jface.preference.ComboFieldEditor(IconColors.BUTTON_ICON_SIZE, "Button icon size of the Bio7 views (points):",
				com.eco.bio7.rcp.IconSize.SIZES, parent));
		Label label = new Label(parent, SWT.NONE);
		label.setText("Preview (light and dark theme):");
		GridData gd = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		gd.verticalIndent = 10;
		label.setLayoutData(gd);
		/* A canvas, so that the light and dark background is not changed by the theme (CSS)! */
		preview = new Canvas(parent, SWT.DOUBLE_BUFFERED);
		GridData cd = new GridData(SWT.LEFT, SWT.TOP, false, false, 3, 1);
		cd.widthHint = PAD * 2 + PREVIEW.length * STEP - (STEP - 16);
		cd.heightHint = 2 * ROW + 2 * BUTTON_ROW;
		preview.setLayoutData(cd);
		preview.addPaintListener(com.eco.bio7.util.SafeEvents.guardPaint("IconColorPreferences painting", e -> paintPreview(e.gc)));
		preview.addDisposeListener(e -> disposeImages());
	}

	/* The colors of the icon groups (icon and detail color of the light and dark theme)! */
	private void groupTable(Composite parent) {
		Group box = new Group(parent, SWT.NONE);
		box.setText("Colors of the icon groups (typical colors)");
		box.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
		box.setLayout(new GridLayout(1, false));
		ScrolledComposite scroll = new ScrolledComposite(box, SWT.V_SCROLL);
		GridData sd = new GridData(SWT.FILL, SWT.TOP, true, false);
		sd.heightHint = 140;
		scroll.setLayoutData(sd);
		Composite table = new Composite(scroll, SWT.NONE);
		GridLayout tl = new GridLayout(5, false);
		tl.verticalSpacing = 2;
		table.setLayout(tl);
		String[] heads = { "Group", "Light", "Detail", "Dark", "Detail" };
		for (String h : heads) {
			Label l = new Label(table, SWT.NONE);
			l.setText(h);
		}
		IPreferenceStore store = getPreferenceStore();
		for (IconGroups.Group g : IconGroups.GROUPS) {
			Label name = new Label(table, SWT.NONE);
			name.setText(g.name());
			name.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			groupLabels.add(name);
			RGB[] colors = IconGroups.colors(store, g);
			ColorSelector[] selectors = new ColorSelector[4];
			for (int i = 0; i < 4; i++) {
				ColorSelector s = new ThemedColorSelector(table);
				s.setColorValue(colors[i]);
				s.addListener(e -> updatePreview());
				selectors[i] = s;
			}
			groupSelectors.add(selectors);
		}
		scroll.setContent(table);
		scroll.setExpandHorizontal(true);
		scroll.setExpandVertical(true);
		scroll.setMinSize(table.computeSize(SWT.DEFAULT, SWT.DEFAULT));
	}

	@Override
	protected void initialize() {
		super.initialize();
		updatePreview();
	}

	/* The icon size of the buttons and the height of a row of buttons in the preview */
	private static final int BUTTON_ICON = 16;
	private static final int BUTTON_ROW = BUTTON_ICON + 14 + 12;

	/* The icons and buttons with the light settings on a light and with the dark settings on a dark background! */
	private void paintPreview(GC gc) {
		Point s = preview.getSize();
		int br = BUTTON_ROW;
		Color lightBg = new Color(preview.getDisplay(), 0xf5, 0xf5, 0xf5);
		Color darkBg = new Color(preview.getDisplay(), 0x1e, 0x1e, 0x1e);
		gc.setBackground(lightBg);
		gc.fillRectangle(0, 0, s.x, ROW);
		gc.fillRectangle(0, 2 * ROW, s.x, br);
		gc.setBackground(darkBg);
		gc.fillRectangle(0, ROW, s.x, ROW);
		gc.fillRectangle(0, 2 * ROW + br, s.x, br);
		for (int i = 0; i < lightImages.size(); i++) {
			gc.drawImage(lightImages.get(i), PAD + i * STEP, (ROW - 16) / 2);
		}
		for (int i = 0; i < darkImages.size(); i++) {
			gc.drawImage(darkImages.get(i), PAD + i * STEP, ROW + (ROW - 16) / 2);
		}
		paintButtons(gc, lightButtons, 2 * ROW, br, false);
		paintButtons(gc, darkButtons, 2 * ROW + br, br, true);
	}

	private void paintButtons(GC gc, List<Image> images, int y, int rowHeight, boolean darkTheme) {
		int bh = BUTTON_ICON + 14;
		int bw = BUTTON_ICON + 30;
		int x = PAD;
		String st = buttonValue == null || buttonValue.isEmpty() ? ButtonStyle.NATIVE : buttonValue;
		for (int i = 0; i < images.size(); i++) {
			Image img = images.get(i);
			boolean text = i == images.size() - 1;
			int w = text ? bw + 50 : bw;
			if (ButtonStyle.NATIVE.equals(st)) {
				/* Like the native push buttons */
				gc.setBackground(darkTheme ? new Color(0x5a, 0x5a, 0x5a) : new Color(255, 255, 255));
				gc.fillRoundRectangle(x, y + (rowHeight - bh) / 2, w, bh, 10, 10);
				gc.drawImage(img, x + (text ? 8 : (w - BUTTON_ICON) / 2), y + (rowHeight - BUTTON_ICON) / 2);
				if (text) {
					gc.setForeground(darkTheme ? new Color(0xe6, 0xe6, 0xe6) : new Color(0x1d, 0x1d, 0x1d));
					gc.drawText("Table", x + 14 + BUTTON_ICON, y + (rowHeight - gc.getFontMetrics().getHeight()) / 2, true);
				}
			} else {
				ButtonStyle.paint(gc, x, y + (rowHeight - bh) / 2, w, bh, st, ButtonStyle.tint(img), img, text ? "Table" : "", i == 1, false, true, false,
						darkTheme);
			}
			x += w + 8;
		}
	}

	@Override
	public void propertyChange(PropertyChangeEvent event) {
		super.propertyChange(event);
		if (event.getSource() == style && event.getNewValue() instanceof String v) {
			styleValue = v;
		}
		updatePreview();
	}

	@Override
	protected void performDefaults() {
		super.performDefaults();
		IPreferenceStore store = getPreferenceStore();
		styleValue = store.getDefaultString(IconColors.STYLE);
		for (int i = 0; i < IconGroups.GROUPS.size(); i++) {
			IconGroups.Group g = IconGroups.GROUPS.get(i);
			RGB[] d = { g.light(), g.lightDetail(), g.dark(), g.darkDetail() };
			for (int j = 0; j < 4; j++) {
				groupSelectors.get(i)[j].setColorValue(d[j]);
			}
		}
		updatePreview();
	}

	/* The colors of a group in the table! */
	private RGB[] groupColors(int index) {
		ColorSelector[] s = groupSelectors.get(index);
		return new RGB[] { s[0].getColorValue(), s[1].getColorValue(), s[2].getColorValue(), s[3].getColorValue() };
	}

	/* Creates the preview icons and buttons with the selected settings! */
	private void updatePreview() {
		if (preview == null || preview.isDisposed()) {
			return;
		}
		String st = styleValue == null ? IconColors.STYLE_ONE : styleValue;
		boolean on = !IconColors.STYLE_ORIGINAL.equals(st);
		boolean typical = IconColors.STYLE_TYPICAL.equals(st) || IconColors.STYLE_DRAWN.equals(st);
		disposeImages();
		for (String path : PREVIEW) {
			add(lightImages, icon(path, st, false));
			add(darkImages, icon(path, st, true));
		}
		for (String path : BUTTONS) {
			add(lightButtons, icon(path, st, false));
			add(darkButtons, icon(path, st, true));
		}
		light.setEnabled(on, getFieldEditorParent());
		dark.setEnabled(on, getFieldEditorParent());
		detailLight.setEnabled(on, getFieldEditorParent());
		detailDark.setEnabled(on, getFieldEditorParent());
		for (int i = 0; i < groupSelectors.size(); i++) {
			groupLabels.get(i).setEnabled(typical);
			for (ColorSelector s : groupSelectors.get(i)) {
				s.setEnabled(typical);
			}
		}
		preview.redraw();
	}

	private static void add(List<Image> list, Image image) {
		if (image != null) {
			list.add(image);
		}
	}

	/* An icon with the selected settings! */
	private Image icon(String path, String st, boolean darkTheme) {
		return previewImage(path, st, darkTheme);
	}

	/* The recolored or drawn icon (a temporary file, so that the icon is sharp on high resolution displays)! */
	private Image previewImage(String path, String st, boolean darkTheme) {
		URL url = FileLocator.find(Bio7Plugin.getDefault().getBundle(), IPath.fromPortableString(path));
		if (url == null) {
			return null;
		}
		try (InputStream in = url.openStream()) {
			String svg = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			String result = null;
			if (IconColors.STYLE_DRAWN.equals(st)) {
				URL drawn = FileLocator.find(Bio7Plugin.getDefault().getBundle(), IPath.fromPortableString("icons/color/" + Bio7Plugin.PLUGIN_ID + "/" + path));
				if (drawn != null) {
					try (InputStream d = drawn.openStream()) {
						result = new String(d.readAllBytes(), StandardCharsets.UTF_8);
					}
				}
			}
			if (result == null && (IconColors.STYLE_TYPICAL.equals(st) || IconColors.STYLE_DRAWN.equals(st))) {
				/* A composed icon in two colors (the colors of the table) */
				result = com.eco.bio7.util.IconParts.recolor(svg, path, darkTheme, g -> groupColors(IconGroups.GROUPS.indexOf(g)));
			}
			if (result == null && (IconColors.STYLE_TYPICAL.equals(st) || IconColors.STYLE_DRAWN.equals(st))) {
				IconGroups.Group g = IconGroups.of(path);
				if (g != null) {
					RGB[] c = groupColors(IconGroups.GROUPS.indexOf(g));
					result = darkTheme ? IconColors.recolor(svg, c[2], c[3]) : IconColors.recolor(svg, c[0], c[1]);
				}
			}
			if (result == null) {
				if (IconColors.STYLE_ORIGINAL.equals(st)) {
					result = svg;
				} else {
					RGB color = (darkTheme ? dark : light).getColorSelector().getColorValue();
					RGB detail = (darkTheme ? detailDark : detailLight).getColorSelector().getColorValue();
					result = IconColors.recolor(svg, color, detail);
				}
			}
			File dir = Bio7Plugin.getDefault().getStateLocation().append("iconpreview").toFile();
			dir.mkdirs();
			File file = new File(dir, (previewCount++) + ".svg");
			Files.writeString(file.toPath(), result, StandardCharsets.UTF_8);
			file.deleteOnExit();
			return ImageDescriptor.createFromURL(file.toURI().toURL()).createImage(false);
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	private void disposeImages() {
		for (List<Image> list : List.of(lightImages, darkImages, lightButtons, darkButtons)) {
			for (Image image : list) {
				image.dispose();
			}
			list.clear();
		}
	}

	@Override
	public boolean performOk() {
		boolean ok = super.performOk();
		IPreferenceStore store = getPreferenceStore();
		for (int i = 0; i < IconGroups.GROUPS.size(); i++) {
			IconGroups.store(store, IconGroups.GROUPS.get(i), groupColors(i));
		}
		/* The switch of earlier versions */
		store.setValue(IconColors.ENABLED, !IconColors.STYLE_ORIGINAL.equals(store.getString(IconColors.STYLE)));
		boolean darkTheme = com.eco.bio7.util.Util.isDarkTheme();
		boolean changed = !IconColors.getPreferenceStyle().equals(IconColors.getStyle())
				|| !IconColors.getPreferenceColor(darkTheme).equals(IconColors.getColor())
				|| !IconColors.getPreferenceDetail(darkTheme).equals(IconColors.getDetailColor());
		if (!changed && (IconColors.STYLE_TYPICAL.equals(IconColors.getStyle()) || IconColors.STYLE_DRAWN.equals(IconColors.getStyle()))) {
			changed = !IconColors.getPreferenceGroups().equals(sessionGroupsText());
		}
		if (changed) {
			if (MessageDialog.openQuestion(getShell(), "Icons", "The icon settings are applied after a restart. Restart Bio7 now?")) {
				/* After the preferences dialog was closed (a restart with an open dialog can fail) */
				com.eco.bio7.themes.ThemeStore.restartWhenDialogsClosed();
			}
		}
		return ok;
	}

	/* The group colors of this session (stored when the page was opened)! */
	private String sessionGroupsText() {
		return IconColors.getSessionGroups();
	}
}
