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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.ColorSelector;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageDataProvider;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Scale;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.osgi.framework.Bundle;

import com.eco.bio7.util.IconColors;

import com.eco.bio7.Bio7Plugin;

/**
 * The preferences of the custom themes: the list of the themes (the Bio7 light
 * and dark default themes can not be changed), the colors, the toolbar artwork,
 * a preview and the buttons to create, duplicate, delete, import, export and
 * activate themes.
 */
public class ThemePreferencePage extends PreferencePage implements IWorkbenchPreferencePage {

	private static final String LIGHT_LABEL = "Bio7 Light (default)";
	private static final String DARK_LABEL = "Bio7 Dark (default)";
	private static final String[] PREVIEW_ICONS = { "icons/maintoolbar/play_pause.svg", "icons/maintoolbar/setup.svg", "icons/maintoolbar/r.svg",
			"icons/maintoolbar/create_project_file.svg", "icons/views/console.svg" };

	private Table table;
	private final List<CustomTheme> themes = new ArrayList<CustomTheme>();
	private CustomTheme current;
	private boolean dirty;
	/* The active theme has been changed (applied when the preferences are applied)! */
	private boolean activeChanged;
	private boolean updating;

	private Composite editor;
	private Text name;
	private Text author;
	private Text credit;
	private Combo base;
	private Combo style;
	private final Map<String, ColorSelector> selectors = new HashMap<String, ColorSelector>();
	private Label artworkLabel;
	/* The font of the views and the text font (editors, console) */
	private Label viewFontLabel, textFontLabel;
	/* The gradient and the artwork in the tab rows of the views */
	private Button tabArtwork;
	private Button continuous;
	private Combo tabsLower;
	private Scale tabSelectedOpacity;
	private Spinner toolbarGap;
	private Spinner viewsGap;
	private Button themeGaps;
	private Label tabImageLabel;
	private Combo tabStyle;
	private Combo buttonStyle;
	/* The style of the buttons of the Bio7 views (all themes with native buttons) */
	private Combo viewButtons;
	private Combo iconStyle;
	/* The window layout of the theme (Eclipse 4.42): perspective switcher, main toolbar, perspective bar */
	private Combo switcherSide;
	private Combo mainToolbar;
	private Combo perspectiveBar;
	private Combo tabFade;
	private Scale tabFadeWidth;
	private Scale tabOpacity;
	private Combo mode;
	private Spinner tileSize;
	private Scale opacity;
	private Combo fade;
	private Scale fadeWidth;
	private Canvas preview;
	private Button duplicate, delete, export, activate;

	private Image previewImage;
	private final List<Image> iconImages = new ArrayList<Image>();
	private String iconKey = "";

	public ThemePreferencePage() {
		setDescription("Custom themes: based on the Bio7 light or dark default theme (the default themes are not changed). A theme can be exported and shared.");
		noDefaultAndApplyButton();
	}

	@Override
	public void init(IWorkbench workbench) {
	}

	@Override
	protected Control createContents(Composite parent) {
		Composite area = new Composite(parent, SWT.NONE);
		area.setLayout(new GridLayout(2, false));
		area.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

		table = new Table(area, SWT.BORDER | SWT.SINGLE | SWT.FULL_SELECTION);
		GridData td = new GridData(SWT.FILL, SWT.FILL, true, false);
		td.heightHint = 80;
		table.setLayoutData(td);
		table.addListener(SWT.Selection, e -> select());

		Composite buttons = new Composite(area, SWT.NONE);
		GridLayout bl = new GridLayout(1, true);
		bl.marginWidth = 0;
		buttons.setLayout(bl);
		buttons.setLayoutData(new GridData(SWT.FILL, SWT.TOP, false, false));
		button(buttons, "New", e -> newTheme());
		duplicate = button(buttons, "Duplicate", e -> duplicateTheme());
		delete = button(buttons, "Delete", e -> deleteTheme());
		button(buttons, "Import...", e -> importTheme());
		export = button(buttons, "Export...", e -> exportTheme());
		activate = button(buttons, "Activate", e -> activateSelected());

		/* A canvas, so that the preview is not changed by the active theme (CSS)! */
		preview = new Canvas(area, SWT.DOUBLE_BUFFERED);
		GridData pd = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
		pd.heightHint = 84;
		preview.setLayoutData(pd);
		preview.addPaintListener(com.eco.bio7.util.SafeEvents.guardPaint("ThemePreferencePage painting", e -> paintPreview(e.gc)));
		preview.addListener(SWT.Resize, e -> {
			disposePreview();
			preview.redraw();
		});

		/* The gaps of the window (all themes, also the default themes): applied directly */
		Group layoutGroup = new Group(area, SWT.NONE);
		layoutGroup.setText("Layout (all themes)");
		layoutGroup.setLayout(new GridLayout(4, false));
		layoutGroup.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));
		new Label(layoutGroup, SWT.NONE).setText("Gap below the main toolbar:");
		toolbarGap = new Spinner(layoutGroup, SWT.BORDER);
		toolbarGap.setValues(WindowGaps.getToolbarGap(), 0, 10, 0, 1, 2);
		toolbarGap.setToolTipText("The space between the main toolbar and the views (points, the workbench default is "
				+ WindowGaps.DEFAULT_GAP + ").\n0: the views are directly below the toolbar (e.g., for the continuous artwork).");
		new Label(layoutGroup, SWT.NONE).setText("Gap between the views:");
		viewsGap = new Spinner(layoutGroup, SWT.BORDER);
		viewsGap.setValues(WindowGaps.getViewsGap(), WindowGaps.MIN_GAP_VIEWS, 10, 0, 1, 2);
		viewsGap.setToolTipText("The space between the views (points, the workbench default is " + WindowGaps.DEFAULT_GAP
				+ ").\nThe gap is also the area to drag the border between two views (at least " + WindowGaps.MIN_GAP_VIEWS + " point).");
		themeGaps = new Button(layoutGroup, SWT.CHECK);
		themeGaps.setText("Save the gaps with the selected theme (exported with the theme)");
		themeGaps.setToolTipText("The theme has its own gaps (e.g., no gaps for a continuous artwork), the other themes have the gaps above.");
		themeGaps.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1));
		toolbarGap.addListener(SWT.Modify, e -> gapsChanged());
		viewsGap.addListener(SWT.Modify, e -> gapsChanged());
		themeGaps.addListener(SWT.Selection, e -> gapsChanged());

		/* The Bio7 dialogs (styled by the theme) or the native dialogs of the system, applied directly */
		Group dialogGroup = new Group(area, SWT.NONE);
		dialogGroup.setText("Dialogs (all themes)");
		dialogGroup.setLayout(new GridLayout(3, false));
		dialogGroup.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));
		dialogOption(dialogGroup, com.eco.bio7.util.ThemedDialogs.COLOR, "Bio7 color dialog",
				"The color dialog of Bio7 follows the theme (e.g., dark in a dark theme) and keeps the recent colors.\n"
						+ "Off: the native color dialog of the system (on Windows always light).");
		dialogOption(dialogGroup, com.eco.bio7.util.ThemedDialogs.FONT, "Bio7 font dialog",
				"The font dialog of Bio7 follows the theme and can show only the fixed-width fonts (for code).\n"
						+ "Off: the native font dialog of the system (on Windows always light).");
		dialogOption(dialogGroup, com.eco.bio7.util.ThemedDialogs.MESSAGE, "Bio7 message boxes",
				"The messages and questions of Bio7 follow the theme.\nOff: the native message boxes of the system (on Windows always light).");

		/* The style of the buttons of the Bio7 views (the themes with native buttons), applied after a restart */
		Group buttonGroup = new Group(area, SWT.NONE);
		buttonGroup.setText("Buttons of the Bio7 views (all themes)");
		buttonGroup.setLayout(new GridLayout(2, false));
		buttonGroup.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));
		new Label(buttonGroup, SWT.NONE).setText("Style:");
		viewButtons = new Combo(buttonGroup, SWT.READ_ONLY);
		for (String[] st : com.eco.bio7.util.ButtonStyle.STYLES) {
			viewButtons.add(st[0]);
		}
		viewButtons.select(buttonIndex(com.eco.bio7.util.IconColors.getPreferenceStore().getString(com.eco.bio7.util.ButtonStyle.STYLE)));
		viewButtons.setToolTipText("The look of the push buttons of the Bio7 views (applied after a restart).\n"
				+ "A theme with an own button style (Buttons below) uses its style.");

		editor = new Composite(area, SWT.NONE);
		editor.setLayout(new GridLayout(4, false));
		editor.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, false, 2, 1));

		new Label(editor, SWT.NONE).setText("Name:");
		name = new Text(editor, SWT.BORDER);
		name.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		name.addListener(SWT.Modify, e -> changed());
		new Label(editor, SWT.NONE).setText("Author:");
		author = new Text(editor, SWT.BORDER);
		author.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		author.addListener(SWT.Modify, e -> changed());
		new Label(editor, SWT.NONE).setText("Based on:");
		base = new Combo(editor, SWT.READ_ONLY);
		base.setItems("Bio7 Light", "Bio7 Dark");
		base.addListener(SWT.Selection, e -> changeBase());
		new Label(editor, SWT.NONE).setText("Toolbar:");
		style = new Combo(editor, SWT.READ_ONLY);
		style.setItems(CustomTheme.STYLE_LABELS);
		style.addListener(SWT.Selection, e -> changed());
		new Label(editor, SWT.NONE).setText("Buttons:");
		buttonStyle = new Combo(editor, SWT.READ_ONLY);
		buttonStyle.setItems(CustomTheme.BUTTON_STYLE_LABELS);
		buttonStyle.setToolTipText("The push buttons of the views (not of the dialogs):\nNative: the buttons of the system (or the style of 'Buttons of the Bio7 views' above).\n"
				+ "Flat: boxes in the colors 'Buttons' and 'Buttons text'\nwith the color 'Group border'. Rounded: the boxes with rounded corners.\nRound: the ends of the boxes are half circles.\n"
				+ "Soft raised, Tinted raised, Glass, Milk glass, Modern: the button styles of 'Buttons of the Bio7 views'\nin the color 'Buttons' (also the ImageJ toolbar, applied after a restart).");
		buttonStyle.addListener(SWT.Selection, e -> changed());
		new Label(editor, SWT.NONE).setText("Icons:");
		iconStyle = new Combo(editor, SWT.READ_ONLY);
		iconStyle.setItems(CustomTheme.ICON_STYLE_LABELS);
		iconStyle.setToolTipText("The icon style of the theme (applied after a restart).\n'From the icon preferences': the style of Preferences > Icons.");
		iconStyle.addListener(SWT.Selection, e -> changed());
		/* The window layout of the theme (preferences of the workbench, set by the CSS of the theme) */
		new Label(editor, SWT.NONE).setText("Perspectives:");
		switcherSide = new Combo(editor, SWT.READ_ONLY);
		switcherSide.setItems(CustomTheme.SWITCHER_SIDE_LABELS);
		switcherSide.setToolTipText("The place of the perspective switcher with this theme:\nTop: in the main toolbar. Left, right: a vertical bar at the side of the window.\n"
				+ "Bottom: in the status bar. 'As in the preferences': the theme does not change the place.\nA place the switcher is dragged to is kept until the setting changes.");
		switcherSide.addListener(SWT.Selection, e -> changed());
		new Label(editor, SWT.NONE).setText("Main toolbar:");
		mainToolbar = new Combo(editor, SWT.READ_ONLY);
		mainToolbar.setItems(CustomTheme.BAR_STATE_LABELS);
		mainToolbar.setToolTipText("Shows or hides the main toolbar with this theme (e.g., a clean window without the toolbar and its artwork).\n"
				+ "'As in the preferences': the theme does not change it. Window > Appearance > Show Toolbar of a window has precedence.");
		mainToolbar.addListener(SWT.Selection, e -> changed());
		new Label(editor, SWT.NONE).setText("Perspective bar:");
		perspectiveBar = new Combo(editor, SWT.READ_ONLY);
		perspectiveBar.setItems(CustomTheme.BAR_STATE_LABELS);
		perspectiveBar.setToolTipText("Shows or hides the perspective switcher with this theme.\n'As in the preferences': the theme does not change it.");
		perspectiveBar.addListener(SWT.Selection, e -> changed());
		/* The credit of the artwork (e.g., the source and license of an image), shown when the theme is imported */
		new Label(editor, SWT.NONE).setText("Credits:");
		credit = new Text(editor, SWT.BORDER);
		credit.setToolTipText("The credit of the artwork, e.g., 'Image: NASA/JPL-Caltech' (shown when the theme is imported)");
		credit.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		credit.addListener(SWT.Modify, e -> changed());

		Group colors = new Group(editor, SWT.NONE);
		colors.setText("Colors");
		colors.setLayout(new GridLayout(8, false));
		colors.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 4, 1));
		for (String[] slot : CustomTheme.SLOTS) {
			new Label(colors, SWT.NONE).setText(slot[1] + ":");
			ColorSelector selector = new com.eco.bio7.util.ThemedColorSelector(colors);
			selector.addListener(e -> changed());
			selectors.put(slot[0], selector);
		}
		Button reset = new Button(colors, SWT.PUSH);
		reset.setText("Reset Colors");
		reset.setToolTipText("Resets the colors to the original colors of the theme");
		reset.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 4, 1));
		reset.addListener(SWT.Selection, e -> resetColors());

		Group tabs = new Group(editor, SWT.NONE);
		tabs.setText("View Tabs");
		tabs.setLayout(new GridLayout(2, false));
		tabs.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 4, 1));
		/* Flat, gradient (to the gradient end colors) or raised like the toolbar */
		new Label(tabs, SWT.NONE).setText("Style:");
		tabStyle = new Combo(tabs, SWT.READ_ONLY);
		tabStyle.setItems(CustomTheme.STYLE_LABELS);
		tabStyle.setToolTipText("Flat: the tab row color. Gradient: to the colors 'Tab row (gradient end)' and 'Selected tab (gradient end)'.\nRaised: the gradient with a light top and a dark bottom edge.");
		tabStyle.addListener(SWT.Selection, e -> changed());
		tabArtwork = new Button(tabs, SWT.CHECK);
		tabArtwork.setText("Artwork (the image below with the mode of the toolbar artwork, an own fade and opacity)");
		tabArtwork.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		tabArtwork.addListener(SWT.Selection, e -> changed());
		/* An own image of the tab rows or the image of the toolbar artwork */
		Composite tabImageRow = new Composite(tabs, SWT.NONE);
		GridLayout tabImageLayout = new GridLayout(4, false);
		tabImageLayout.marginWidth = 0;
		tabImageRow.setLayout(tabImageLayout);
		tabImageRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		new Label(tabImageRow, SWT.NONE).setText("Image:");
		tabImageLabel = new Label(tabImageRow, SWT.NONE);
		tabImageLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		button(tabImageRow, "Choose...", e -> chooseTabImage());
		button(tabImageRow, "Same as Toolbar", e -> {
			if (current != null) {
				ThemeStore.removeTabImage(current);
				changed();
			}
		});
		/* The tab rows have an own fade of the artwork */
		Composite tabFadeRow = new Composite(tabs, SWT.NONE);
		GridLayout tabFadeLayout = new GridLayout(6, false);
		tabFadeLayout.marginWidth = 0;
		tabFadeRow.setLayout(tabFadeLayout);
		tabFadeRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		new Label(tabFadeRow, SWT.NONE).setText("Fade:");
		tabFade = new Combo(tabFadeRow, SWT.READ_ONLY);
		tabFade.setItems(CustomTheme.FADE_LABELS);
		tabFade.addListener(SWT.Selection, e -> changed());
		new Label(tabFadeRow, SWT.NONE).setText("Fade width:");
		tabFadeWidth = new Scale(tabFadeRow, SWT.HORIZONTAL);
		scale(tabFadeWidth, 5, 100);
		tabFadeWidth.addListener(SWT.Selection, e -> changed());
		new Label(tabFadeRow, SWT.NONE).setText("Opacity:");
		tabOpacity = new Scale(tabFadeRow, SWT.HORIZONTAL);
		scale(tabOpacity, 0, 100);
		tabOpacity.addListener(SWT.Selection, e -> changed());
		/* The tab rows below the first row (the continuous artwork of the toolbar) */
		Composite lowerRow = new Composite(tabs, SWT.NONE);
		GridLayout lowerLayout = new GridLayout(4, false);
		lowerLayout.marginWidth = 0;
		lowerRow.setLayout(lowerLayout);
		lowerRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		new Label(lowerRow, SWT.NONE).setText("Tab rows below the first row:");
		tabsLower = new Combo(lowerRow, SWT.READ_ONLY);
		tabsLower.setItems(CustomTheme.LOWER_LABELS);
		tabsLower.setToolTipText("With the continuous toolbar artwork (see Toolbar Artwork): the tab rows which are not directly below the toolbar\n"
				+ "show the picture of the first tab rows, no artwork or the artwork of the view tabs (e.g., an own image).");
		tabsLower.addListener(SWT.Selection, e -> changed());
		/* The selected tab: opaque or the picture of the tab row shines through */
		new Label(lowerRow, SWT.NONE).setText("Selected tab opacity:");
		tabSelectedOpacity = new Scale(lowerRow, SWT.HORIZONTAL);
		scale(tabSelectedOpacity, 0, 100);
		tabSelectedOpacity.setToolTipText("100: the selected tab has its color (opaque), less: the picture of the tab row shines through");
		tabSelectedOpacity.addListener(SWT.Selection, e -> changed());

		Group fonts = new Group(editor, SWT.NONE);
		fonts.setText("Fonts");
		fonts.setLayout(new GridLayout(4, false));
		fonts.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 4, 1));
		new Label(fonts, SWT.NONE).setText("Font (views, widgets):");
		viewFontLabel = new Label(fonts, SWT.NONE);
		viewFontLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		button(fonts, "Choose...", e -> chooseFont(false));
		button(fonts, "Default", e -> {
			current.setFont("");
			changed();
		});
		new Label(fonts, SWT.NONE).setText("Text font (editors, console):");
		textFontLabel = new Label(fonts, SWT.NONE);
		textFontLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		button(fonts, "Choose...", e -> chooseFont(true));
		button(fonts, "Default", e -> {
			current.setTextFont("");
			changed();
		});

		Group art = new Group(editor, SWT.NONE);
		art.setText("Toolbar Artwork (SVG, PNG, JPG, GIF, TIFF, BMP)");
		art.setLayout(new GridLayout(6, false));
		art.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 4, 1));
		new Label(art, SWT.NONE).setText("Image:");
		artworkLabel = new Label(art, SWT.NONE);
		artworkLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
		button(art, "Choose...", e -> chooseArtwork());
		button(art, "Remove", e -> {
			current.setArtwork("");
			changed();
		});
		new Label(art, SWT.NONE).setText("Mode:");
		mode = new Combo(art, SWT.READ_ONLY);
		mode.setItems("Tile (pattern)", "Stretch (image)");
		mode.addListener(SWT.Selection, e -> changed());
		new Label(art, SWT.NONE).setText("Tile size (%):");
		tileSize = new Spinner(art, SWT.BORDER);
		tileSize.setValues(100, 10, 400, 0, 10, 50);
		tileSize.addListener(SWT.Modify, e -> changed());
		new Label(art, SWT.NONE).setText("Opacity:");
		opacity = new Scale(art, SWT.HORIZONTAL);
		scale(opacity, 0, 100);
		opacity.addListener(SWT.Selection, e -> changed());
		new Label(art, SWT.NONE).setText("Fade:");
		fade = new Combo(art, SWT.READ_ONLY);
		fade.setItems(CustomTheme.FADE_LABELS);
		fade.addListener(SWT.Selection, e -> changed());
		fade.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false, 3, 1));
		new Label(art, SWT.NONE).setText("Fade width:");
		fadeWidth = new Scale(art, SWT.HORIZONTAL);
		scale(fadeWidth, 5, 100);
		fadeWidth.addListener(SWT.Selection, e -> changed());
		/* One picture from the toolbar to the first view tab rows */
		continuous = new Button(art, SWT.CHECK);
		continuous.setText("Continue in the view tab rows (one picture from the toolbar to the tabs below it)");
		continuous.setToolTipText("The toolbar and the tab rows of the views show the parts of one picture (the image, mode, fade and opacity above).\n"
				+ "The tab rows directly below the toolbar continue the picture, the other tab rows repeat it.");
		continuous.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 6, 1));
		continuous.addListener(SWT.Selection, e -> changed());

		area.addDisposeListener(e -> {
			disposePreview();
			disposeIcons();
		});

		fillTable(ThemeStore.activeFolder());
		return area;
	}

	private static void scale(Scale scale, int min, int max) {
		scale.setMinimum(min);
		scale.setMaximum(max);
		scale.setIncrement(1);
		scale.setPageIncrement(10);
		scale.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
	}

	private Button button(Composite parent, String text, org.eclipse.swt.widgets.Listener listener) {
		Button b = new Button(parent, SWT.PUSH);
		b.setText(text);
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
		b.addListener(SWT.Selection, listener);
		return b;
	}

	/* ######################## List ######################## */

	private void fillTable(String selectFolder) {
		themes.clear();
		themes.addAll(ThemeStore.themes());
		table.removeAll();
		String active = ThemeStore.activeFolder();
		boolean darkActive = com.eco.bio7.util.Util.isDarkTheme();
		new TableItem(table, SWT.NONE).setText(LIGHT_LABEL + (active.isEmpty() && !darkActive ? "  \u2713 active" : ""));
		new TableItem(table, SWT.NONE).setText(DARK_LABEL + (active.isEmpty() && darkActive ? "  \u2713 active" : ""));
		int select = darkActive ? 1 : 0;
		for (int i = 0; i < themes.size(); i++) {
			CustomTheme t = themes.get(i);
			new TableItem(table, SWT.NONE).setText(t.getName() + (t.isDark() ? "  (dark)" : "  (light)")
					+ (t.getFolderName().equals(active) ? "  \u2713 active" : ""));
			if (t.getFolderName().equals(selectFolder)) {
				select = i + 2;
			}
		}
		table.setSelection(select);
		select();
	}

	private void select() {
		saveCurrent();
		int index = table.getSelectionIndex();
		current = index >= 2 ? themes.get(index - 2) : null;
		boolean custom = current != null;
		setEnabled(editor, custom);
		duplicate.setEnabled(index >= 0);
		delete.setEnabled(custom);
		export.setEnabled(custom);
		activate.setEnabled(index >= 0);
		CustomTheme shown = custom ? current : new CustomTheme("default", index == 1);
		updating = true;
		/* The gaps of the theme (if it has own gaps) or of the preferences */
		themeGaps.setEnabled(custom);
		themeGaps.setSelection(custom && current.hasGaps());
		toolbarGap.setSelection(custom && current.hasGaps() ? current.getGapToolbar() : WindowGaps.getPreferenceToolbarGap());
		viewsGap.setSelection(custom && current.hasGaps() ? current.getGapViews() : WindowGaps.getPreferenceViewsGap());
		name.setText(custom ? current.getName() : index == 1 ? DARK_LABEL : LIGHT_LABEL);
		author.setText(shown.getAuthor());
		credit.setText(shown.getCredit() + (shown.getCreditUrl().isEmpty() ? "" : " - " + shown.getCreditUrl()));
		base.select(shown.isDark() ? 1 : 0);
		style.select(Math.max(0, List.of(CustomTheme.STYLES).indexOf(shown.getStyle())));
		for (String[] slot : CustomTheme.SLOTS) {
			selectors.get(slot[0]).setColorValue(shown.getColor(slot[0]));
		}
		artworkLabel.setText(shown.getArtwork().isEmpty() ? "(none)" : shown.getArtwork());
		viewFontLabel.setText(CustomTheme.describeFont(shown.getPlatformFont()));
		textFontLabel.setText(CustomTheme.describeFont(shown.getPlatformTextFont()));
		tabStyle.select(Math.max(0, List.of(CustomTheme.STYLES).indexOf(shown.getTabStyle())));
		buttonStyle.select(Math.max(0, List.of(CustomTheme.BUTTON_STYLES).indexOf(shown.getButtonStyle())));
		iconStyle.select(Math.max(0, List.of(CustomTheme.ICON_STYLES).indexOf(shown.getIconStyle())));
		switcherSide.select(Math.max(0, List.of(CustomTheme.SWITCHER_SIDES).indexOf(shown.getSwitcherSide())));
		mainToolbar.select(Math.max(0, List.of(CustomTheme.BAR_STATES).indexOf(shown.getMainToolbar())));
		perspectiveBar.select(Math.max(0, List.of(CustomTheme.BAR_STATES).indexOf(shown.getPerspectiveBar())));
		tabArtwork.setSelection(shown.isTabArtwork());
		tabImageLabel.setText(tabImageText(shown));
		tabFade.select(Math.max(0, List.of(CustomTheme.FADES).indexOf(shown.getTabFade())));
		tabFadeWidth.setSelection(shown.getTabFadeWidth());
		tabOpacity.setSelection(shown.getTabOpacity());
		mode.select("stretch".equals(shown.getMode()) ? 1 : 0);
		tileSize.setSelection(shown.getTileSize());
		opacity.setSelection(shown.getOpacity());
		fade.select(Math.max(0, List.of(CustomTheme.FADES).indexOf(shown.getFade())));
		fadeWidth.setSelection(shown.getFadeWidth());
		continuous.setSelection(shown.isArtworkContinuous());
		tabsLower.select(Math.max(0, List.of(CustomTheme.LOWER).indexOf(shown.getTabsLower())));
		tabSelectedOpacity.setSelection(shown.getTabSelectedOpacity());
		updating = false;
		dirty = false;
		disposePreview();
		preview.redraw();
	}

	private static void setEnabled(Control control, boolean enabled) {
		control.setEnabled(enabled);
		if (control instanceof Composite) {
			for (Control child : ((Composite) control).getChildren()) {
				setEnabled(child, enabled);
			}
		}
	}

	/*
	 * The gaps: of the selected custom theme (saved and exported with the theme) or
	 * of the preferences (all themes without own gaps), applied directly!
	 */
	private void gapsChanged() {
		if (updating) {
			return;
		}
		int toolbar = toolbarGap.getSelection(), views = viewsGap.getSelection();
		if (current != null && themeGaps.getSelection()) {
			current.setGaps(toolbar, views);
		} else if (current != null && current.hasGaps()) {
			/* Without own gaps: the gaps of the preferences again (not the gaps of the theme) */
			current.setGaps(-1, -1);
			updating = true;
			toolbarGap.setSelection(WindowGaps.getPreferenceToolbarGap());
			viewsGap.setSelection(WindowGaps.getPreferenceViewsGap());
			updating = false;
			toolbar = toolbarGap.getSelection();
			views = viewsGap.getSelection();
		}
		if (current != null) {
			/* The active theme (in memory) gets the gaps for the preview */
			CustomTheme active = ToolbarArtwork.getTheme();
			if (active != null && active.getFolderName().equals(current.getFolderName())) {
				active.setGaps(current.getGapToolbar(), current.getGapViews());
			}
			dirty = true;
		}
		if (current == null || !themeGaps.getSelection()) {
			WindowGaps.setGaps(toolbar, views);
		} else {
			WindowGaps.apply();
		}
	}

	/* ######################## Editing ######################## */

	private void changed() {
		if (updating || current == null) {
			return;
		}
		current.setName(name.getText().trim().isEmpty() ? "Unnamed" : name.getText().trim());
		current.setAuthor(author.getText().trim());
		setCredit(current, credit.getText());
		for (String[] slot : CustomTheme.SLOTS) {
			current.setColor(slot[0], selectors.get(slot[0]).getColorValue());
		}
		current.setMode(mode.getSelectionIndex() == 1 ? "stretch" : "tile");
		current.setStyle(CustomTheme.STYLES[Math.max(0, style.getSelectionIndex())]);
		current.setTileSize(tileSize.getSelection());
		current.setOpacity(opacity.getSelection());
		current.setFade(CustomTheme.FADES[Math.max(0, fade.getSelectionIndex())]);
		current.setFadeWidth(fadeWidth.getSelection());
		current.setArtworkContinuous(continuous.getSelection());
		current.setTabsLower(CustomTheme.LOWER[Math.max(0, tabsLower.getSelectionIndex())]);
		current.setTabSelectedOpacity(tabSelectedOpacity.getSelection());
		current.setTabStyle(CustomTheme.STYLES[Math.max(0, tabStyle.getSelectionIndex())]);
		current.setButtonStyle(CustomTheme.BUTTON_STYLES[Math.max(0, buttonStyle.getSelectionIndex())]);
		current.setIconStyle(CustomTheme.ICON_STYLES[Math.max(0, iconStyle.getSelectionIndex())]);
		current.setSwitcherSide(CustomTheme.SWITCHER_SIDES[Math.max(0, switcherSide.getSelectionIndex())]);
		current.setMainToolbar(CustomTheme.BAR_STATES[Math.max(0, mainToolbar.getSelectionIndex())]);
		current.setPerspectiveBar(CustomTheme.BAR_STATES[Math.max(0, perspectiveBar.getSelectionIndex())]);
		current.setTabArtwork(tabArtwork.getSelection());
		current.setTabFade(CustomTheme.FADES[Math.max(0, tabFade.getSelectionIndex())]);
		current.setTabFadeWidth(tabFadeWidth.getSelection());
		current.setTabOpacity(tabOpacity.getSelection());
		artworkLabel.setText(current.getArtwork().isEmpty() ? "(none)" : current.getArtwork());
		tabImageLabel.setText(tabImageText(current));
		tabImageLabel.getParent().layout();
		viewFontLabel.setText(CustomTheme.describeFont(current.getPlatformFont()));
		textFontLabel.setText(CustomTheme.describeFont(current.getPlatformTextFont()));
		viewFontLabel.getParent().layout();
		dirty = true;
		disposePreview();
		preview.redraw();
	}

	private void changeBase() {
		if (updating || current == null) {
			return;
		}
		boolean dark = base.getSelectionIndex() == 1;
		if (dark != current.isDark()) {
			/* A new id (the base is a part of the id), so the theme is saved in a new folder! */
			current.setDark(dark);
			if (MessageDialog.openQuestion(getShell(), "Theme", "Use the default colors of the Bio7 " + (dark ? "dark" : "light") + " theme?")) {
				current.setDefaults();
				showColors();
			}
			changed();
		}
	}

	/* The original colors of the theme (an example: its bundled colors, a new theme: the Bio7 colors)! */
	private void resetColors() {
		if (current == null) {
			return;
		}
		current.resetColors(current.hasOriginalColors() ? null : ThemeStore.bundledExample(current));
		showColors();
	}

	private void showColors() {
		updating = true;
		for (String[] slot : CustomTheme.SLOTS) {
			selectors.get(slot[0]).setColorValue(current.getColor(slot[0]));
		}
		updating = false;
		changed();
	}

	/* Selects the font of the views or the text font (editors, console) */
	private void chooseFont(boolean text) {
		if (current == null) {
			return;
		}
		com.eco.bio7.util.ThemedFontDialog dialog = new com.eco.bio7.util.ThemedFontDialog(getShell());
		dialog.setText(text ? "Text Font (Editors, Console)" : "Font (Views, Widgets)");
		/* The fonts with the sizes of this computer (also the other font of the theme) */
		String value = text ? current.getPlatformTextFont() : current.getPlatformFont();
		org.eclipse.swt.graphics.FontData initial = null;
		if (!value.isEmpty()) {
			try {
				initial = new org.eclipse.swt.graphics.FontData(value);
			} catch (RuntimeException e) {
				initial = null;
			}
		}
		if (initial == null) {
			initial = (text ? org.eclipse.jface.resource.JFaceResources.getTextFont() : getShell().getDisplay().getSystemFont()).getFontData()[0];
		}
		dialog.setFontList(new org.eclipse.swt.graphics.FontData[] { initial });
		org.eclipse.swt.graphics.FontData selected = dialog.open();
		if (selected == null) {
			return;
		}
		current.usePlatformFonts();
		if (text) {
			current.setTextFont(selected.toString());
		} else {
			current.setFont(selected.toString());
		}
		changed();
	}

	private void chooseArtwork() {
		FileDialog dialog = new FileDialog(getShell(), SWT.OPEN);
		dialog.setFilterExtensions(new String[] { "*.svg;*.png;*.jpg;*.jpeg;*.gif;*.tif;*.tiff;*.bmp", "*.*" });
		dialog.setFilterNames(new String[] { "Images (SVG, PNG, JPG, GIF, TIFF, BMP)", "All Files" });
		String file = dialog.open();
		if (file == null || current == null) {
			return;
		}
		try {
			ThemeStore.save(current);
			current.setArtwork(ThemeStore.copyArtwork(current, new File(file)));
			changed();
		} catch (IOException e) {
			MessageDialog.openError(getShell(), "Theme", e.getMessage());
		}
	}

	/* The own image of the tab rows or the image of the toolbar */
	private static String tabImageText(CustomTheme theme) {
		if (!theme.getTabImage().isEmpty()) {
			return theme.getTabImage();
		}
		return theme.getArtwork().isEmpty() ? "Same as toolbar (none)" : "Same as toolbar (" + theme.getArtwork() + ")";
	}

	private void chooseTabImage() {
		FileDialog dialog = new FileDialog(getShell(), SWT.OPEN);
		dialog.setFilterExtensions(new String[] { "*.svg;*.png;*.jpg;*.jpeg;*.gif;*.tif;*.tiff;*.bmp", "*.*" });
		dialog.setFilterNames(new String[] { "Images (SVG, PNG, JPG, GIF, TIFF, BMP)", "All Files" });
		String file = dialog.open();
		if (file == null || current == null) {
			return;
		}
		try {
			ThemeStore.save(current);
			current.setTabImage(ThemeStore.copyTabImage(current, new File(file)));
			/* The image is shown in the tab rows */
			if (!current.isTabArtwork()) {
				current.setTabArtwork(true);
				tabArtwork.setSelection(true);
			}
			changed();
		} catch (IOException e) {
			MessageDialog.openError(getShell(), "Theme", e.getMessage());
		}
	}

	private void saveCurrent() {
		if (current != null && dirty) {
			if (current.getFolderName().equals(ThemeStore.activeFolder())) {
				activeChanged = true;
			}
			try {
				ThemeStore.save(current);
			} catch (IOException e) {
				MessageDialog.openError(getShell(), "Theme", "The theme could not be saved: " + e.getMessage());
			}
			dirty = false;
		}
	}

	/* ######################## Buttons ######################## */

	private void newTheme() {
		boolean dark = current != null ? current.isDark() : table.getSelectionIndex() == 1;
		CustomTheme theme = new CustomTheme(ThemeStore.newFolderName("New Theme"), dark);
		theme.setName("New Theme");
		theme.markOriginalColors();
		store(theme);
	}

	private void duplicateTheme() {
		CustomTheme source = current != null ? current : new CustomTheme("default", table.getSelectionIndex() == 1);
		String newName = (current != null ? current.getName() : table.getSelectionIndex() == 1 ? "Bio7 Dark" : "Bio7 Light") + " Copy";
		CustomTheme theme = source.copy(ThemeStore.newFolderName(newName));
		theme.setName(newName);
		/* The colors of the duplicate when it was created! */
		theme.markOriginalColors();
		if (current != null && !current.getArtwork().isEmpty()) {
			try {
				ThemeStore.save(theme);
				File art = new File(ThemeStore.dir(current), current.getArtwork());
				Files.copy(art.toPath(), new File(ThemeStore.dir(theme), current.getArtwork()).toPath(),
						java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException e) {
				theme.setArtwork("");
			}
		}
		/* The own image of the tab rows */
		if (current != null && !current.getTabImage().isEmpty()) {
			try {
				ThemeStore.save(theme);
				File art = new File(ThemeStore.dir(current), current.getTabImage());
				Files.copy(art.toPath(), new File(ThemeStore.dir(theme), current.getTabImage()).toPath(),
						java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			} catch (IOException e) {
				theme.setTabImage("");
			}
		}
		store(theme);
	}

	private void store(CustomTheme theme) {
		saveCurrent();
		try {
			ThemeStore.save(theme);
			ThemeStore.register(theme);
		} catch (IOException e) {
			MessageDialog.openError(getShell(), "Theme", e.getMessage());
		}
		current = null;
		fillTable(theme.getFolderName());
	}

	private void deleteTheme() {
		if (current == null || !MessageDialog.openConfirm(getShell(), "Theme", "Delete the theme \"" + current.getName() + "\"?")) {
			return;
		}
		ThemeStore.delete(current);
		current = null;
		dirty = false;
		fillTable("");
	}

	private void importTheme() {
		FileDialog dialog = new FileDialog(getShell(), SWT.OPEN);
		dialog.setFilterExtensions(new String[] { "*." + ThemeStore.EXTENSION, "*.zip", "*.*" });
		String file = dialog.open();
		if (file == null) {
			return;
		}
		try {
			saveCurrent();
			CustomTheme theme = ThemeStore.importTheme(new File(file));
			current = null;
			fillTable(theme.getFolderName());
			showCredit(theme);
		} catch (IOException | RuntimeException e) {
			MessageDialog.openError(getShell(), "Theme", "The theme could not be imported: " + e.getMessage());
		}
	}

	/* The credit of the artwork of an imported theme (e.g., the source and license of an image) */
	private void showCredit(CustomTheme theme) {
		if (theme.getCredit().isEmpty() && theme.getCreditUrl().isEmpty()) {
			return;
		}
		StringBuilder text = new StringBuilder("The theme '" + theme.getName() + "' uses artwork with this credit:\n\n");
		if (!theme.getCredit().isEmpty()) {
			text.append(theme.getCredit()).append("\n");
		}
		if (!theme.getCreditUrl().isEmpty()) {
			text.append("Source: ").append(theme.getCreditUrl()).append("\n");
		}
		text.append("\nThe credit is shown in the field 'Credits' of the theme.");
		MessageDialog.openInformation(getShell(), "Theme Credits", text.toString());
	}

	/* The field "Credits": the credit and the page of the source (after " - " if it is a link) */
	private static void setCredit(CustomTheme theme, String text) {
		String value = text.trim();
		int dash = value.lastIndexOf(" - ");
		if (dash >= 0 && value.substring(dash + 3).trim().matches("(?i)https?://\\S+")) {
			theme.setCredit(value.substring(0, dash));
			theme.setCreditUrl(value.substring(dash + 3));
		} else {
			theme.setCredit(value);
			theme.setCreditUrl("");
		}
	}

	private void exportTheme() {
		if (current == null) {
			return;
		}
		FileDialog dialog = new FileDialog(getShell(), SWT.SAVE);
		dialog.setFilterExtensions(new String[] { "*." + ThemeStore.EXTENSION });
		dialog.setFileName(current.getFolderName() + "." + ThemeStore.EXTENSION);
		dialog.setOverwrite(true);
		String file = dialog.open();
		if (file == null) {
			return;
		}
		/* One extension (the save dialog of macOS can add the extension of the filter to the given name) */
		String extension = "." + ThemeStore.EXTENSION;
		while (file.endsWith(extension + extension)) {
			file = file.substring(0, file.length() - extension.length());
		}
		if (!file.endsWith(extension)) {
			file += extension;
		}
		try {
			ThemeStore.export(current, new File(file));
		} catch (IOException e) {
			MessageDialog.openError(getShell(), "Theme", "The theme could not be exported: " + e.getMessage());
		}
	}

	private void activateSelected() {
		saveCurrent();
		int index = table.getSelectionIndex();
		boolean dark;
		if (index < 2) {
			dark = index == 1;
			ThemeStore.activateDefault(dark);
		} else {
			dark = current.isDark();
			ThemeStore.activate(current);
		}
		String folder = current == null ? "" : current.getFolderName();
		current = null;
		fillTable(folder);
		if (ThemeStore.iconColorsChanged(dark)) {
			if (MessageDialog.openQuestion(getShell(), "Theme", "The icon colors and the icon and button styles of the theme are applied after a restart. Restart Bio7 now?")) {
				ThemeStore.restartWhenDialogsClosed();
				/* The preferences dialog is closed like with "Apply and Close" (all pages are saved), then Bio7 restarts */
				org.eclipse.swt.widgets.Button ok = okButton(getShell());
				if (ok != null && !ok.isDisposed()) {
					ok.notifyListeners(org.eclipse.swt.SWT.Selection, new org.eclipse.swt.widgets.Event());
				}
			}
		}
	}

	/*
	 * The "Apply and Close" button of the dialog (the id of a JFace dialog button is
	 * its data). Not the default button: Windows makes a clicked push button the
	 * default button (e.g., "Activate", which would open this question again)!
	 */
	private static org.eclipse.swt.widgets.Button okButton(org.eclipse.swt.widgets.Composite parent) {
		for (org.eclipse.swt.widgets.Control child : parent.getChildren()) {
			if (child instanceof org.eclipse.swt.widgets.Button button && Integer.valueOf(org.eclipse.jface.dialogs.IDialogConstants.OK_ID).equals(button.getData())) {
				return button;
			}
			if (child instanceof org.eclipse.swt.widgets.Composite composite) {
				org.eclipse.swt.widgets.Button found = okButton(composite);
				if (found != null) {
					return found;
				}
			}
		}
		return null;
	}

	/* A check box for a Bio7 dialog (default on), saved at once */
	private static void dialogOption(Composite parent, String preference, String text, String tip) {
		org.eclipse.jface.preference.IPreferenceStore store = com.eco.bio7.Bio7Plugin.getDefault().getPreferenceStore();
		store.setDefault(preference, true);
		Button check = new Button(parent, SWT.CHECK);
		check.setText(text);
		check.setToolTipText(tip);
		check.setSelection(store.getBoolean(preference));
		check.addListener(SWT.Selection, e -> {
			store.setValue(preference, check.getSelection());
			if (store instanceof org.eclipse.jface.preference.IPersistentPreferenceStore persistent) {
				try {
					persistent.save();
				} catch (java.io.IOException ex) {
					/* Written at shutdown */
				}
			}
		});
	}

	/* The index of a button style in the combo (native if unknown) */
	private static int buttonIndex(String value) {
		String[][] styles = com.eco.bio7.util.ButtonStyle.STYLES;
		for (int i = 0; i < styles.length; i++) {
			if (styles[i][1].equals(value)) {
				return i;
			}
		}
		return 0;
	}

	@Override
	protected void performDefaults() {
		super.performDefaults();
		if (viewButtons != null && !viewButtons.isDisposed()) {
			viewButtons.select(buttonIndex(com.eco.bio7.util.IconColors.getPreferenceStore().getDefaultString(com.eco.bio7.util.ButtonStyle.STYLE)));
		}
	}

	@Override
	public boolean performOk() {
		/* The button style of the Bio7 views */
		boolean buttonsChanged = false;
		if (viewButtons != null && !viewButtons.isDisposed()) {
			org.eclipse.jface.preference.IPreferenceStore store = com.eco.bio7.util.IconColors.getPreferenceStore();
			store.setValue(com.eco.bio7.util.ButtonStyle.STYLE, com.eco.bio7.util.ButtonStyle.STYLES[Math.max(0, viewButtons.getSelectionIndex())][1]);
			buttonsChanged = !com.eco.bio7.util.ButtonStyle.getPreferenceStyle().equals(com.eco.bio7.util.ButtonStyle.getStyle());
		}
		saveCurrent();
		/*
		 * The changes of the active theme are applied! The active theme of the
		 * preferences (set at once), not the theme of the artwork: it is changed later
		 * (asyncExec), e.g., after a default theme was activated and the dialog is
		 * closed at once for the restart, the custom theme would be activated again
		 */
		String activeFolder = ThemeStore.activeFolder();
		if (!activeFolder.isEmpty()) {
			CustomTheme saved = ThemeStore.find(activeFolder);
			if (saved != null) {
				ThemeStore.activate(saved);
			}
		}
		if (activeChanged) {
			activeChanged = false;
			if (MessageDialog.openQuestion(getShell(), "Theme",
					"The changes of the active theme have been applied. Some colors (e.g., of the icons and of open editors) are applied completely after a restart.\n\nRestart Bio7 now?")) {
				/* After the preferences dialog was closed */
				ThemeStore.restartWhenDialogsClosed();
			}
		} else if (buttonsChanged) {
			if (MessageDialog.openQuestion(getShell(), "Theme", "The style of the buttons of the Bio7 views is applied after a restart. Restart Bio7 now?")) {
				ThemeStore.restartWhenDialogsClosed();
			}
		}
		return true;
	}

	/* ######################## Preview ######################## */

	private void paintPreview(GC gc) {
		Point size = preview.getSize();
		CustomTheme t = current != null ? current : new CustomTheme("default", table.getSelectionIndex() == 1);
		File dir = current != null ? ThemeStore.dir(current) : null;
		int bar = 30;
		if (previewImage == null) {
			int w = size.x;
			previewImage = new Image(preview.getDisplay(), (ImageDataProvider) zoom -> ArtworkRenderer.render(t, dir, w, bar, zoom));
		}
		gc.drawImage(previewImage, 0, 0);
		/* The icons of the toolbar! */
		List<Image> icons = icons(t.getColor("iconColor"), t.getColor("iconDetail"));
		for (int i = 0; i < icons.size(); i++) {
			gc.drawImage(icons.get(i), 10 + i * 26, (bar - 16) / 2);
		}
		gc.setForeground(color(t.getColor("toolbarText")));
		gc.drawText("Toolbar", size.x - 70, (bar - gc.getFontMetrics().getHeight()) / 2, true);
		/* The tabs! */
		int tabY = bar, tabH = 24;
		gc.setBackground(color(t.getColor("background")));
		gc.fillRectangle(0, tabY, size.x, size.y - tabY);
		gc.setBackground(color(t.getColor("tabRow")));
		gc.fillRectangle(4, tabY + 4, size.x - 8, tabH);
		gc.setBackground(color(t.getColor("tabSelected")));
		gc.fillRectangle(4, tabY + 4, 90, tabH);
		gc.setForeground(color(t.getColor("tabBorder")));
		gc.drawRectangle(4, tabY + 4, size.x - 9, size.y - tabY - 9);
		gc.setForeground(color(t.getColor("tabSelectedText")));
		gc.drawText("R-Shell", 14, tabY + 8, true);
		gc.setForeground(color(t.getColor("tabText")));
		gc.drawText("Packages", 106, tabY + 8, true);
		/* The view! */
		gc.setBackground(color(t.getColor("viewBackground")));
		gc.fillRectangle(5, tabY + 4 + tabH, size.x - 10, size.y - tabY - tabH - 10);
		gc.setForeground(color(t.getColor("text")));
		gc.drawText("x <- rnorm(100)   # The text of a view", 14, tabY + tabH + 12, true);
		/* The panel of a view (e.g., with buttons and labels)! */
		int panelY = tabY + tabH + 12 + gc.getFontMetrics().getHeight() + 8;
		if (panelY < size.y - 10) {
			gc.setBackground(color(t.getColor("panelBackground")));
			gc.fillRectangle(5, panelY, size.x - 10, size.y - panelY - 5);
			gc.drawText("View panel", 14, panelY + 4, true);
		}
	}

	private Color color(RGB rgb) {
		return new Color(preview.getDisplay(), rgb);
	}

	/* The preview icons with the icon colors of the theme! */
	private List<Image> icons(RGB color, RGB detail) {
		String key = CustomTheme.hex(color) + CustomTheme.hex(detail);
		if (key.equals(iconKey)) {
			return iconImages;
		}
		disposeIcons();
		iconKey = key;
		Bundle bundle = Platform.getBundle("com.eco.bio7");
		if (bundle == null) {
			return iconImages;
		}
		File tmp = Bio7Plugin.getDefault().getStateLocation().append("themepreview").toFile();
		tmp.mkdirs();
		for (int i = 0; i < PREVIEW_ICONS.length; i++) {
			URL url = FileLocator.find(bundle, IPath.fromPortableString(PREVIEW_ICONS[i]));
			if (url == null) {
				continue;
			}
			try (InputStream in = url.openStream()) {
				String svg = IconColors.recolor(new String(in.readAllBytes(), StandardCharsets.UTF_8), color, detail);
				File file = new File(tmp, i + "_" + key + ".svg");
				Files.writeString(file.toPath(), svg);
				file.deleteOnExit();
				Image image = ImageDescriptor.createFromURL(file.toURI().toURL()).createImage(false);
				if (image != null) {
					iconImages.add(image);
				}
			} catch (IOException | RuntimeException e) {
				/* Next icon! */
			}
		}
		return iconImages;
	}

	private void disposePreview() {
		if (previewImage != null) {
			previewImage.dispose();
			previewImage = null;
		}
	}

	private void disposeIcons() {
		for (Image image : iconImages) {
			image.dispose();
		}
		iconImages.clear();
		iconKey = "";
	}
}
