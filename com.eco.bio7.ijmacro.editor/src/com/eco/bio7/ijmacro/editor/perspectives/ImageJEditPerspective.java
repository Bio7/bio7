package com.eco.bio7.ijmacro.editor.perspectives;

import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPlaceholderFolderLayout;
import org.eclipse.ui.IPerspectiveFactory;
import org.eclipse.ui.IFolderLayout;

public class ImageJEditPerspective implements IPerspectiveFactory {

	/**
	 * Creates the initial layout for a page.
	 */
	public void createInitialLayout(IPageLayout layout) {
		String editorArea = layout.getEditorArea();
		addFastViews(layout);
		addViewShortcuts(layout);
		addPerspectiveShortcuts(layout);
		IFolderLayout explorerFolder = layout.createFolder("explorerFolder", IPageLayout.LEFT, 0.15f, IPageLayout.ID_EDITOR_AREA);
		explorerFolder.addView("org.eclipse.ui.navigator.ProjectExplorer");
		{
			IFolderLayout folderLayout = layout.createFolder("folder", IPageLayout.BOTTOM, 0.5f, "explorerFolder");
			folderLayout.addView("org.eclipse.ui.views.ContentOutline");
			folderLayout.addView("org.eclipse.ui.console.ConsoleView");
			folderLayout.addView("com.eco.bio7.ijmacro.editor.toolbar.debug");
			
		}
		/*
		 * The views of the ImageJ windows (ROI Manager, Image > Adjust dialogs, plugin
		 * windows: custom views) on the right, about as wide as the views on the left
		 */
		IFolderLayout toolsFolder = layout.createFolder("toolsFolder", IPageLayout.RIGHT, 0.8f, editorArea);
		toolsFolder.addPlaceholder("com.eco.bio7.custom_controls:*");
		toolsFolder.addPlaceholder("com.eco.bio7.custom_controls");
		/* The ImageJ-Canvas in the center, the editors open above it */
		layout.addView("com.eco.bio7.imagej", IPageLayout.BOTTOM, 0.25f, editorArea);
		layout.addPlaceholder("com.eco.bio7.image.detachedImage:*", IPageLayout.BOTTOM, 0.5f, "com.eco.bio7.imagej");
		/* The tables (e.g. the measurements of Analyze > Measure) and the Log (a Console view) below the ImageJ-Canvas */
		IPlaceholderFolderLayout tablesFolder = layout.createPlaceholderFolder("com.eco.bio7.imagej.tables", IPageLayout.BOTTOM, 0.7f, "com.eco.bio7.imagej");
		tablesFolder.addPlaceholder("com.eco.bio7.rbridge.RTable");
		tablesFolder.addPlaceholder("org.eclipse.ui.console.ConsoleView:imagej.log");
		/* The ImageJ toolbar (opened from the menu) above the ImageJ-Canvas */
		layout.createPlaceholderFolder(com.eco.bio7.image.ui.IJtoolbar.TOP_FOLDER, IPageLayout.TOP, 0.1f, "com.eco.bio7.imagej").addPlaceholder("com.eco.bio7.ijtoolbar");
	}

	/**
	 * Add fast views to the perspective.
	 */
	private void addFastViews(IPageLayout layout) {
	}

	/**
	 * Add view shortcuts to the perspective.
	 */
	private void addViewShortcuts(IPageLayout layout) {
	}

	/**
	 * Add perspective shortcuts to the perspective.
	 */
	private void addPerspectiveShortcuts(IPageLayout layout) {
	}

}
