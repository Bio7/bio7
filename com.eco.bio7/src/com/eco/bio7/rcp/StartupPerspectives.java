package com.eco.bio7.rcp;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.preference.IPreferenceStore;

import com.eco.bio7.Bio7Plugin;

/**
 * The perspectives opened at the startup (in this order in the perspective bar)
 * and the perspective selected at the startup (options of the startup
 * preferences). At least one perspective is opened.
 */
public class StartupPerspectives {

	/** The ids of the perspectives (the order of the perspective bar). */
	public static final String[] IDS = { "com.eco.bio7.rbridge.RPerspective", "com.eco.bio7.pybridge.PythonPerspective",
			"com.eco.bio7.document.DocumentPerspective", "com.eco.bio7.ijmacro.editor.perspectives.ImageJEditPerspective",
			"com.eco.bio7.bio7resource", "com.eco.bio7.rbridge.RImagePerspective", com.eco.bio7.geo.GeoPerspective.ID };

	/** The names of the perspectives. */
	public static final String[] NAMES = { "R", "Python", "Document", "ImageJ Edit", "Resource", "Image Analysis", "Geo" };

	/** The preference of the selected perspective (an id). */
	public static final String SELECTED = "STARTUP_PERSPECTIVE_SELECTED";

	/** The preference of a perspective (opened at the startup). */
	public static String key(String id) {
		return "STARTUP_PERSPECTIVE_" + id;
	}

	/** The defaults: all perspectives, the Geo perspective selected. */
	public static void setDefaults(IPreferenceStore store) {
		for (String id : IDS) {
			store.setDefault(key(id), true);
		}
		store.setDefault(SELECTED, com.eco.bio7.geo.GeoPerspective.ID);
	}

	/** The perspectives to open (at least the selected one or the first). */
	public static List<String> opened() {
		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		setDefaults(store);
		List<String> ids = new ArrayList<>();
		for (String id : IDS) {
			if (store.getBoolean(key(id))) {
				ids.add(id);
			}
		}
		if (ids.isEmpty()) {
			String selected = store.getString(SELECTED);
			ids.add(List.of(IDS).contains(selected) ? selected : com.eco.bio7.geo.GeoPerspective.ID);
		}
		return ids;
	}

	/** The perspective selected at the startup (one of the opened ones). */
	public static String selected() {
		List<String> ids = opened();
		String selected = Bio7Plugin.getDefault().getPreferenceStore().getString(SELECTED);
		return ids.contains(selected) ? selected : ids.get(ids.size() - 1);
	}
}
