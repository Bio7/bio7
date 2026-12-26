/*******************************************************************************
 * Copyright (c) 2007-2025 M. Austenfeld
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

package com.eco.bio7.rbridge;

import java.awt.image.BufferedImage;
import java.awt.image.DirectColorModel;
import java.awt.image.IndexColorModel;
import java.awt.image.WritableRaster;
import org.eclipse.jface.resource.ColorRegistry;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.nebula.widgets.grid.Grid;
import org.eclipse.nebula.widgets.grid.GridColumn;
import org.eclipse.nebula.widgets.grid.GridItem;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

/**
 * This class gives access to the Table component (based on the Nebula Grid
 * Widget) of Bio7.
 * 
 * @author Bio7
 * 
 */
public class Bio7Grid {

	private static Grid grid;
	private static String value;
	private static String[][] values;
	private static int colCount;
	private static int itemCount;
	protected static GridItem[] items;
	private static String[] dataVector;

	/**
	 * Returns the current Bio7 table component for a custom sheet.
	 * 
	 * @return a grid component.
	 */
	public static Grid getGrid() {
		Display display = PlatformUI.getWorkbench().getDisplay();
		display.syncExec(new Runnable() {
			public void run() {
				grid = RTable.getGrid();

			}
		});

		return grid;
	}
	
	/**
	 * Creates a new grid and fills the grid with the given 2d array.
	 * 
	 * @param val
	 *            a 2d-array of type String.
	 * @param name the name of the grid.        
	 */
	public static void setValues(final String[][] val,final String name) {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					Grid grid = RTable.getGrid();
					if (grid != null) {
						grid = new Spread().spread(RTable.getTabFolder(), val[0].length, val.length, name);
						RTable.setGrid(grid);
					}
					for (int i = 0; i < val.length; i++) {
						for (int j = 0; j < val[0].length; j++) {
							grid.getItem(i).setText(j, val[i][j]);
						}
					}
				}
			});
		}
	}

	/**
	 * Creates a new sheet from the specified columns, rows.
	 * 
	 * @param columns
	 *            the amount of columns.
	 * @param rows
	 *            the amount of rows.
	 * @param name
	 *            the name of the sheet.
	 */
	public static void createSheet(final int columns, final int rows, final String name) {
		Display display = PlatformUI.getWorkbench().getDisplay();
		display.syncExec(new Runnable() {
			public void run() {
				Grid grid = RTable.getGrid();
				if (grid != null) {
					grid = new Spread().spread(RTable.getTabFolder(), columns, rows, name);
					RTable.setGrid(grid);
				}
			}
		});
	}

	/**
	 * Sets the values in the current active sheet.
	 * 
	 * @param val
	 *            a 2d-array of type String.
	 */
	public static void setValues(final String[][] val) {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			/* Not undoable: the undo history of the sheet is cleared (ignored while a step is recorded)! */
			GridHistory.clear(grid);
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					for (int i = 0; i < val.length; i++) {
						for (int j = 0; j < val[0].length; j++) {
							grid.getItem(i).setText(j, val[i][j]);
						}
					}
				}
			});
		}
	}

	/**
	 * Returns the values of the current active sheet.
	 * 
	 * @return the sheet values of type String.
	 */
	public static String[][] getValues() {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					values = new String[grid.getItemCount()][grid.getColumnCount()];
					for (int i = 0; i < grid.getItemCount(); i++) {
						for (int j = 0; j < grid.getColumnCount(); j++) {
							values[i][j] = grid.getItem(i).getText(j);
						}
					}
				}
			});
		}
		return values;
	}

	/**
	 * Set the value at the specified item (row, column).
	 * 
	 * @param row
	 *            the row.
	 * @param column
	 *            the column.
	 * @param val
	 *            the value of type String
	 */
	public static void setValue(final int row, final int column, final String val) {
		final Grid grid = RTable.getGrid();

		if (grid != null) {
			/* Not undoable: the undo history of the sheet is cleared (ignored while a step is recorded)! */
			GridHistory.clear(grid);
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					grid.getItem(row).setText(column, val);
				}
			});
		}
	}

	/**
	 * Returns the sheet value from the specified item (row, column).
	 * 
	 * @param row
	 *            the row index.
	 * @param column
	 *            the column index.
	 * @return the value.
	 */
	public static String getValue(final int row, final int column) {
		final Grid grid = RTable.getGrid();
		if (grid != null) {

			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					value = grid.getItem(row).getText(column);

				}
			});
		}
		return value;

	}

	/**
	 * Returns the amount of columns.
	 * 
	 * @return an integer value.
	 */
	public static int getColumnCount() {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					colCount = grid.getColumnCount();

				}
			});
		}
		return colCount;

	}

	/**
	 * Returns the amount of rows.
	 * 
	 * @return an integer value.
	 */
	public static int getItemCount() {

		final Grid grid = RTable.getGrid();
		if (grid != null) {

			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					itemCount = grid.getItemCount();

				}
			});
		}
		return itemCount;
	}

	/**
	 * Sets the background colors in the current active sheet.
	 * 
	 * @param row
	 *            the row
	 * @param column
	 *            the column
	 * @param r
	 *            r the red component.
	 * @param g
	 *            g the green component.
	 * @param b
	 *            b the blue component.
	 * 
	 */
	public static void setColor(final int row, final int column, final int r, final int g, final int b) {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			/* Not undoable: the undo history of the sheet is cleared (ignored while a step is recorded)! */
			GridHistory.clear(grid);
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					ColorRegistry colorRegistry = JFaceResources.getColorRegistry();
					String colorAsString="RGB {"+r+", "+g+", "+b+"}";
					Color col=colorRegistry.get(colorAsString);
					if(col==null){
						colorRegistry.put(colorAsString, new RGB(r,g,b));
						/* The registered color (else the first call of a color sets no color) */
						col=colorRegistry.get(colorAsString);
					}
					grid.getItem(row).setBackground(column, col);

				}
			});
		}
	}

	/**
	 * Returns the selection as a String array of the active sheet.
	 * 
	 * @return a String array.
	 */
	public static String[] getSelection() {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					Point[] sel = grid.getCellSelection();

					dataVector = new String[sel.length];

					for (int i = 0; i < sel.length; i++) {

						dataVector[i] = grid.getItem(sel[i].y).getText(sel[i].x);

					}
				}
			});
		}
		return dataVector;
	}

	/**
	 * Creates a row in the current grid.
	 * 
	 * @param index
	 *            the index of the row.
	 * @param height
	 *            the height of the row.
	 */
	public static void createRow(final int index, final int height) {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			/* Not undoable: the undo history of the sheet is cleared (ignored while a step is recorded)! */
			GridHistory.clear(grid);
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					new GridItem(grid, SWT.NONE, index).setHeight(height);
					grid.layout();
				}
			});
		}

	}

	/**
	 * Creates a column in the current grid.
	 * 
	 * @param index
	 *            the index for the column.
	 * @param width
	 *            the width of the column.
	 * @param titel
	 *            the title for the column.
	 * 
	 */

	/**
	 * Returns the title of a column of a sheet like in a spreadsheet: A, B, ...,
	 * Z, AA, AB, ... (the title of the columns of the Bio7 table, e.g., for ranges
	 * of cells like B2:B51).
	 *
	 * @param index the index of the column (0 based)
	 * @return the title
	 */
	public static String columnName(int index) {
		StringBuilder b = new StringBuilder();
		int c = index + 1;
		while (c > 0) {
			b.insert(0, (char) ('A' + (c - 1) % 26));
			c = (c - 1) / 26;
		}
		return b.toString();
	}

	/**
	 * The columns with an own title (e.g., of a CSV file or of attributes), not
	 * the letter of their position: kept when the columns are lettered again.
	 */
	public static java.util.Set<GridColumn> titledColumns(Grid grid) {
		java.util.Set<GridColumn> titled = new java.util.HashSet<GridColumn>();
		for (int i = 0; i < grid.getColumnCount(); i++) {
			GridColumn c = grid.getColumn(i);
			if (!c.getText().equals(columnName(i))) {
				titled.add(c);
			}
		}
		return titled;
	}

	/**
	 * The letters of their position as titles of the columns (e.g., after a
	 * column was added or deleted), except the columns with an own title.
	 */
	public static void letterColumns(Grid grid, java.util.Set<GridColumn> titled) {
		for (int i = 0; i < grid.getColumnCount(); i++) {
			GridColumn c = grid.getColumn(i);
			if (!titled.contains(c)) {
				c.setText(columnName(i));
			}
		}
	}

	/**
	 * Asks for the title of a column and renames it (an undoable step); an empty
	 * title: the letter of its position. UI thread.
	 */
	public static void renameColumn(Grid grid, int index) {
		if (grid == null || grid.isDisposed() || index < 0 || index >= grid.getColumnCount()) {
			return;
		}
		GridColumn column = grid.getColumn(index);
		org.eclipse.jface.dialogs.InputDialog dialog = new org.eclipse.jface.dialogs.InputDialog(grid.getShell(), "Rename Column",
				"The title of the column (empty: " + columnName(index) + "):", column.getText(), null);
		if (dialog.open() != org.eclipse.jface.window.Window.OK) {
			return;
		}
		String title = dialog.getValue().trim().isEmpty() ? columnName(index) : dialog.getValue().trim();
		if (!title.equals(column.getText())) {
			GridHistory.of(grid).recordGrid("Rename Column", () -> column.setText(title));
		}
	}

	/* The widths of the columns before they were fitted to the content (the data of a sheet) */
	private static final String FITTED_WIDTHS = "bio7.fittedColumnWidths";
	/* The maximum width of a fitted column (e.g., a long text) */
	private static final int MAX_FITTED_WIDTH = 600;

	/**
	 * Returns true if the columns of a sheet are fitted to the content (see
	 * fitColumns).
	 */
	public static boolean isFitted(Grid grid) {
		return grid != null && !grid.isDisposed() && grid.getData(FITTED_WIDTHS) != null;
	}

	/**
	 * Fits the widths of the columns of a sheet to the content (the widest text
	 * of a column and its title, at most 600 points) or restores the widths before
	 * (in the user interface thread). For large sheets the texts with the most
	 * characters of each column are measured.
	 *
	 * @param grid the sheet
	 * @param fit  true fits the columns, false restores the widths before
	 */
	public static void fitColumns(Grid grid, boolean fit) {
		if (grid == null || grid.isDisposed()) {
			return;
		}
		int columns = grid.getColumnCount();
		if (!fit) {
			int[] before = (int[]) grid.getData(FITTED_WIDTHS);
			grid.setData(FITTED_WIDTHS, null);
			if (before != null) {
				for (int c = 0; c < columns; c++) {
					grid.getColumn(c).setWidth(c < before.length ? before[c] : 50);
				}
			}
			return;
		}
		int[] before = new int[columns];
		for (int c = 0; c < columns; c++) {
			before[c] = grid.getColumn(c).getWidth();
		}
		int rows = grid.getItemCount();
		/* The candidates of each column: the 20 texts with the most characters and the cells with an image */
		final int k = 20;
		int[][] longest = new int[columns][k];
		int[][] lengths = new int[columns][k];
		java.util.List<java.util.List<Integer>> images = new java.util.ArrayList<>();
		for (int c = 0; c < columns; c++) {
			java.util.Arrays.fill(longest[c], -1);
			java.util.Arrays.fill(lengths[c], -1);
			images.add(new java.util.ArrayList<>());
		}
		for (int r = 0; r < rows; r++) {
			GridItem item = grid.getItem(r);
			for (int c = 0; c < columns; c++) {
				int len = item.getText(c).length();
				int[] l = lengths[c];
				if (len > l[k - 1]) {
					/* Sorted insertion (descending) */
					int i = k - 1;
					while (i > 0 && l[i - 1] < len) {
						l[i] = l[i - 1];
						longest[c][i] = longest[c][i - 1];
						i--;
					}
					l[i] = len;
					longest[c][i] = r;
				}
				if (item.getImage(c) != null && images.get(c).size() < 50) {
					images.get(c).add(r);
				}
			}
		}
		org.eclipse.swt.graphics.GC gc = new org.eclipse.swt.graphics.GC(grid);
		try {
			for (int c = 0; c < columns; c++) {
				GridColumn column = grid.getColumn(c);
				gc.setFont(grid.getFont());
				int width = column.getHeaderRenderer().computeSize(gc, SWT.DEFAULT, SWT.DEFAULT, column).x;
				java.util.Set<Integer> candidates = new java.util.LinkedHashSet<>();
				for (int r : longest[c]) {
					if (r >= 0) {
						candidates.add(r);
					}
				}
				candidates.addAll(images.get(c));
				for (int r : candidates) {
					GridItem item = grid.getItem(r);
					gc.setFont(item.getFont(c) != null ? item.getFont(c) : grid.getFont());
					width = Math.max(width, column.getCellRenderer().computeSize(gc, SWT.DEFAULT, SWT.DEFAULT, item).x);
				}
				column.setWidth(Math.max(20, Math.min(MAX_FITTED_WIDTH, width + 2)));
			}
		} finally {
			gc.dispose();
		}
		grid.setData(FITTED_WIDTHS, before);
	}

	public static void createColumn(final int index, final int width, final String titel) {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			/* Not undoable: the undo history of the sheet is cleared (ignored while a step is recorded)! */
			GridHistory.clear(grid);
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					GridColumn column = null;
					column = new GridColumn(grid, SWT.NONE, grid.getColumnCount());
					column.setWidth(width);
					column.setText(titel);

				}
			});
		}

	}

	/**
	 * Creates an image in the selected grid cell.
	 * 
	 * @param row
	 *            the row.
	 * @param column
	 *            the column.
	 * @param image
	 *            the SWT image.
	 */
	public static void setImage(final int row, final int column, final Image image) {
		final Grid grid = RTable.getGrid();
		if (grid != null) {
			/* Not undoable: the undo history of the sheet is cleared (ignored while a step is recorded)! */
			GridHistory.clear(grid);
			Display display = PlatformUI.getWorkbench().getDisplay();
			display.syncExec(new Runnable() {
				public void run() {
					GridItem item = grid.getItem(row);
					Image old = item.getImage(column);
					if (old == image) {
						return;
					}
					item.setImage(column, image);
					retainImage(item, image);
					releaseImage(old);
				}
			});
		}

	}

	/*
	 * The grid owns the images set with setImage (e.g. created with toSWTImage). An
	 * image is disposed if no cell uses it anymore (replaced or row removed)!
	 */
	private static final java.util.Map<Image, Integer> imageReferences = new java.util.HashMap<Image, Integer>();

	private static final String IMAGES_RELEASED = "com.eco.bio7.grid.imagesReleased";

	private static void retainImage(GridItem item, Image image) {
		if (image == null) {
			return;
		}
		imageReferences.merge(image, 1, Integer::sum);
		if (item.getData(IMAGES_RELEASED) == null) {
			item.setData(IMAGES_RELEASED, Boolean.TRUE);
			item.addDisposeListener(e -> {
				for (int i = 0; i < item.getParent().getColumnCount(); i++) {
					releaseImage(item.getImage(i));
				}
			});
		}
	}

	private static void releaseImage(Image image) {
		if (image == null) {
			return;
		}
		Integer count = imageReferences.get(image);
		if (count == null) {
			/* Not set by this class (owned by the caller)! */
			return;
		}
		if (count > 1) {
			imageReferences.put(image, count - 1);
		} else {
			imageReferences.remove(image);
			if (!image.isDisposed()) {
				image.dispose();
			}
		}
	}

	private static ImageData convertToSWT(BufferedImage bufferedImage) {
		if (bufferedImage.getColorModel() instanceof DirectColorModel) {
			DirectColorModel colorModel = (DirectColorModel) bufferedImage.getColorModel();
			PaletteData palette = new PaletteData(colorModel.getRedMask(), colorModel.getGreenMask(), colorModel.getBlueMask());
			ImageData data = new ImageData(bufferedImage.getWidth(), bufferedImage.getHeight(), colorModel.getPixelSize(), palette);
			WritableRaster raster = bufferedImage.getRaster();
			int[] pixelArray = new int[3];
			for (int y = 0; y < data.height; y++) {
				for (int x = 0; x < data.width; x++) {
					raster.getPixel(x, y, pixelArray);
					int pixel = palette.getPixel(new RGB(pixelArray[0], pixelArray[1], pixelArray[2]));
					data.setPixel(x, y, pixel);
				}
			}
			return data;
		} else if (bufferedImage.getColorModel() instanceof IndexColorModel) {
			IndexColorModel colorModel = (IndexColorModel) bufferedImage.getColorModel();
			int size = colorModel.getMapSize();
			byte[] reds = new byte[size];
			byte[] greens = new byte[size];
			byte[] blues = new byte[size];
			colorModel.getReds(reds);
			colorModel.getGreens(greens);
			colorModel.getBlues(blues);
			RGB[] rgbs = new RGB[size];
			for (int i = 0; i < rgbs.length; i++) {
				rgbs[i] = new RGB(reds[i] & 0xFF, greens[i] & 0xFF, blues[i] & 0xFF);
			}
			PaletteData palette = new PaletteData(rgbs);
			ImageData data = new ImageData(bufferedImage.getWidth(), bufferedImage.getHeight(), colorModel.getPixelSize(), palette);
			data.transparentPixel = colorModel.getTransparentPixel();
			WritableRaster raster = bufferedImage.getRaster();
			int[] pixelArray = new int[1];
			for (int y = 0; y < data.height; y++) {
				for (int x = 0; x < data.width; x++) {
					raster.getPixel(x, y, pixelArray);
					data.setPixel(x, y, pixelArray[0]);
				}
			}
			return data;
		}
		return null;
	}

	/**
	 * Creates a SWT image from a Java BufferedImage.
	 * 
	 * @param bufferedImage
	 *            the image.
	 * @return returns a SWT image. If the image is set in the grid with
	 *         setImage(...) it is disposed by the grid, else it must be disposed by
	 *         the caller.
	 */
	public static Image toSWTImage(BufferedImage bufferedImage) {
		/* Scripts run outside the SWT thread (Display.getCurrent() is null there)! */
		Display display = PlatformUI.getWorkbench().getDisplay();
		ImageData data = convertToSWT(bufferedImage);
		Image[] image = new Image[1];
		display.syncExec(() -> image[0] = new Image(display, data));
		return image[0];
	}

}
