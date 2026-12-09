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

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.ui.internal.WorkbenchPlugin;

import com.eco.bio7.Bio7Plugin;

/**
 * The window layout of a custom theme (Eclipse 4.42): the side of the
 * perspective switcher and the main toolbar and the perspective bar shown or
 * hidden. The values are set in the preferences of the workbench (the windows
 * follow them directly) when a theme becomes active.
 * <p>
 * A theme without a value (e.g., the themes of older versions) leaves the
 * preference as it is. A value set by a theme is reset to the default when a
 * theme without the value becomes active, so the layout of a theme does not
 * stay with the other themes.
 */
final class WindowLayout {

	/* The preferences of the workbench (org.eclipse.ui.internal.IPreferenceConstants) */
	private static final String SWITCHER_SIDE = "perspectiveSwitcherSide";
	private static final String COOLBAR_VISIBLE = "coolBarVisible";
	private static final String PERSPECTIVEBAR_VISIBLE = "perspectiveBarVisible";
	/* Bio7: the preference was set by a theme (reset to the default by a theme without) */
	private static final String SET_BY_THEME = "THEME_LAYOUT_SET.";

	private WindowLayout() {
	}

	/** Applies the window layout of the theme (null: a theme without a layout, e.g., the default themes). */
	static void apply(CustomTheme theme) {
		IPreferenceStore workbench;
		try {
			workbench = WorkbenchPlugin.getDefault().getPreferenceStore();
		} catch (RuntimeException e) {
			return;
		}
		String side = theme == null ? "" : theme.getSwitcherSide();
		String toolbar = theme == null ? "" : theme.getMainToolbar();
		String bar = theme == null ? "" : theme.getPerspectiveBar();
		set(workbench, SWITCHER_SIDE, side.isEmpty() ? null : side);
		set(workbench, COOLBAR_VISIBLE, toolbar.isEmpty() ? null : String.valueOf("visible".equals(toolbar)));
		set(workbench, PERSPECTIVEBAR_VISIBLE, bar.isEmpty() ? null : String.valueOf("visible".equals(bar)));
	}

	/* Sets the value of the theme or (null) resets a value which was set by a theme */
	private static void set(IPreferenceStore workbench, String key, String value) {
		IPreferenceStore bio7 = Bio7Plugin.getDefault().getPreferenceStore();
		if (value != null) {
			if (!value.equals(workbench.getString(key))) {
				workbench.setValue(key, value);
			}
			bio7.setValue(SET_BY_THEME + key, true);
		} else if (bio7.getBoolean(SET_BY_THEME + key)) {
			workbench.setToDefault(key);
			bio7.setValue(SET_BY_THEME + key, false);
		}
	}
}
