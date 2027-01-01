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

import org.eclipse.ui.IFolderLayout;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPerspectiveFactory;

import com.eco.bio7.rbridge.RTable;

/**
 * The perspective of the geodata (GIS): the GDAL actions and the files (left),
 * the ImageJ images as maps (center) with the ImageJ toolbar and the tables
 * below (e.g., the attributes of the ROIs), the Geo panel and the
 * georeferencing (right).
 */
public class GeoPerspective implements IPerspectiveFactory {

	/** The id of the perspective. */
	public static final String ID = "com.eco.bio7.geo.GeoPerspective";

	private static final String IMAGEJ = "com.eco.bio7.imagej";
	private static final String IMAGEJ_TOOLBAR = "com.eco.bio7.ijtoolbar";
	private static final String WORLDWIND = "com.eco.bio7.worldwind.WorldWindView";
	private static final String PROJECT_EXPLORER = "org.eclipse.ui.navigator.ProjectExplorer";
	private static final String CONSOLE = "org.eclipse.ui.console.ConsoleView";

	@Override
	public void createInitialLayout(IPageLayout layout) {
		String editorArea = layout.getEditorArea();
		/* The images are views: the editor area only when an editor is opened (above the maps) */
		layout.setEditorAreaVisible(false);

		IFolderLayout left = layout.createFolder("geoLeft", IPageLayout.LEFT, 0.25f, editorArea);
		left.addView(GdalView.ID);
		left.addView(PROJECT_EXPLORER);

		IFolderLayout bottomLeft = layout.createFolder("geoBottomLeft", IPageLayout.BOTTOM, 0.72f, "geoLeft");
		bottomLeft.addView(CONSOLE);

		/* As wide as the left side: a quarter of the window is a third of the rest (2/3 stays in the middle) */
		IFolderLayout right = layout.createFolder("geoRight", IPageLayout.RIGHT, 0.6667f, editorArea);
		right.addView(GeoView.ID);
		right.addView(GeoLayersView.ID);
		right.addView(GeoGeometryView.ID);
		right.addView(GeoreferenceView.ID);

		/*
		 * The maps: ImageJ and the globe (WorldWind) below the editor area (hidden:
		 * the maps fill the middle; an opened editor gets the upper 40 %)
		 */
		IFolderLayout center = layout.createFolder("geoCenter", IPageLayout.BOTTOM, 0.40f, editorArea);
		center.addView(IMAGEJ);
		center.addPlaceholder(WORLDWIND);
		/* The tables (e.g., the attributes of the ROIs) below the map, the toolbar between them (always visible) */
		IFolderLayout tables = layout.createFolder("geoTables", IPageLayout.BOTTOM, 0.70f, "geoCenter");
		tables.addView(RTable.ID);
		layout.addView(IMAGEJ_TOOLBAR, IPageLayout.BOTTOM, 0.86f, "geoCenter");

		layout.addShowViewShortcut(GdalView.ID);
		layout.addShowViewShortcut(GeoView.ID);
		layout.addShowViewShortcut(GeoGeometryView.ID);
		layout.addShowViewShortcut(GeoLayersView.ID);
		layout.addShowViewShortcut(GeoreferenceView.ID);
		layout.addShowViewShortcut(IMAGEJ);
		layout.addShowViewShortcut(WORLDWIND);
		layout.addShowViewShortcut(PROJECT_EXPLORER);
		layout.addShowViewShortcut(CONSOLE);
		layout.addShowViewShortcut(RTable.ID);
		layout.addPerspectiveShortcut("com.eco.bio7.rbridge.RImagePerspective");
		layout.addPerspectiveShortcut("com.eco.bio7.perspective_3d");
	}
}
