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
package com.eco.bio7.snippets;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import com.eco.bio7.snippets.RecipeBook.Recipe;

/**
 * The dialog for own recipes of the snippets view: new recipes (several, in one
 * category: a selected or a new one) or one recipe to edit (also its category).
 * A recipe has a command (also of several lines) and a description.
 */
final class RecipeDialog extends Dialog {

	/** The name of the tab of all recipes, not possible as a category. */
	static final String RESERVED = "All";

	private final String title;
	private final String languageName;
	private final List<String> categories;
	/* Editing one recipe (no list) */
	private final boolean single;
	private String category;
	private String command;
	private String description;
	/* The recipes of the list (new recipes) */
	private final List<Recipe> list = new ArrayList<>();

	private Combo categoryCombo;
	private Text commandText;
	private Text descriptionText;
	private org.eclipse.swt.widgets.List listWidget;
	private Button remove;
	private Label message;

	/* The result */
	private String resultCategory;
	private final List<Recipe> result = new ArrayList<>();

	/**
	 * A dialog for new recipes.
	 *
	 * @param category the category shown first (e.g., of the selected tab)
	 * @param initial  recipes in the list at the start (e.g., copies of recipes of Bio7) or an empty list
	 */
	static RecipeDialog create(Shell parent, String languageName, List<String> categories, String category, List<Recipe> initial) {
		RecipeDialog d = new RecipeDialog(parent, "New " + languageName + " Recipes", languageName, categories, false);
		d.category = category;
		d.list.addAll(initial);
		return d;
	}

	/** A dialog to edit one recipe (its category, command and description). */
	static RecipeDialog edit(Shell parent, String languageName, List<String> categories, Recipe recipe) {
		RecipeDialog d = new RecipeDialog(parent, "Edit " + languageName + " Recipe", languageName, categories, true);
		d.category = recipe.category();
		d.command = recipe.command();
		d.description = recipe.description();
		return d;
	}

	private RecipeDialog(Shell parent, String title, String languageName, List<String> categories, boolean single) {
		super(parent);
		this.title = title;
		this.languageName = languageName;
		this.categories = categories;
		this.single = single;
	}

	/** The category of the recipes (after OK). */
	String category() {
		return resultCategory;
	}

	/** The recipes (after OK): all of the list or the edited one, with the category. */
	List<Recipe> recipes() {
		return result;
	}

	@Override
	protected void configureShell(Shell shell) {
		super.configureShell(shell);
		shell.setText(title);
	}

	@Override
	protected boolean isResizable() {
		return true;
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite area = (Composite) super.createDialogArea(parent);
		Composite c = new Composite(area, SWT.NONE);
		c.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		c.setLayout(new GridLayout(2, false));
		int width = charWidth(c) * 70;

		label(c, "Category:");
		categoryCombo = new Combo(c, SWT.DROP_DOWN);
		categoryCombo.setItems(categories.toArray(new String[0]));
		categoryCombo.setText(category != null ? category : "");
		categoryCombo.setToolTipText("A category of the list or the name of a new category (a new tab)");
		categoryCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

		Label commandLabel = label(c, "Command:");
		commandLabel.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
		commandText = new Text(c, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
		commandText.setFont(JFaceResources.getTextFont());
		commandText.setText(command != null ? command : "");
		commandText.setToolTipText("The " + languageName + " code (also several lines, e.g., a loop)");
		GridData commandData = new GridData(SWT.FILL, SWT.FILL, true, true);
		commandData.widthHint = width;
		commandData.heightHint = commandText.getLineHeight() * 6;
		commandText.setLayoutData(commandData);

		label(c, "Description:");
		descriptionText = new Text(c, SWT.SINGLE | SWT.BORDER);
		descriptionText.setText(description != null ? description : "");
		descriptionText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

		if (!single) {
			new Label(c, SWT.NONE);
			Composite buttons = new Composite(c, SWT.NONE);
			GridLayout bl = new GridLayout(2, false);
			bl.marginWidth = bl.marginHeight = 0;
			buttons.setLayout(bl);
			Button add = new Button(buttons, SWT.PUSH);
			add.setText("Add to List");
			add.setToolTipText("Adds the recipe to the list below, for the next recipe (all recipes of the list are saved with OK)");
			add.addListener(SWT.Selection, _ -> addFields());
			/* Return in the description: the recipe into the list (not Save All) */
			descriptionText.addListener(SWT.Traverse, e -> {
				if (e.detail == SWT.TRAVERSE_RETURN) {
					e.doit = false;
					e.detail = SWT.TRAVERSE_NONE;
					addFields();
				}
			});
			remove = new Button(buttons, SWT.PUSH);
			remove.setText("Remove");
			remove.setToolTipText("Removes the selected recipes from the list");
			remove.addListener(SWT.Selection, _ -> removeSelected());

			Label listLabel = label(c, "Recipes:");
			listLabel.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
			listWidget = new org.eclipse.swt.widgets.List(c, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
			listWidget.setToolTipText("The recipes which are saved with OK (double click: edit again)");
			GridData listData = new GridData(SWT.FILL, SWT.FILL, true, true);
			listData.widthHint = width;
			listData.heightHint = listWidget.getItemHeight() * 6;
			listWidget.setLayoutData(listData);
			listWidget.addListener(SWT.Selection, _ -> updateButtons());
			listWidget.addListener(SWT.DefaultSelection, _ -> editAgain());
			fillList();
		}

		message = new Label(c, SWT.WRAP);
		message.setForeground(c.getDisplay().getSystemColor(SWT.COLOR_RED));
		message.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		updateButtons();
		(categoryCombo.getText().isBlank() ? categoryCombo : commandText).setFocus();
		return area;
	}

	private static Label label(Composite c, String text) {
		Label l = new Label(c, SWT.NONE);
		l.setText(text);
		return l;
	}

	private static int charWidth(Control c) {
		GC gc = new GC(c);
		gc.setFont(JFaceResources.getTextFont());
		int w = gc.getFontMetrics().getAverageCharacterWidth() > 0 ? (int) Math.ceil(gc.getFontMetrics().getAverageCharacterWidth()) : 8;
		gc.dispose();
		return w;
	}

	/* The recipe of the fields into the list (the fields are cleared for the next one) */
	private boolean addFields() {
		if (commandText.getText().isBlank()) {
			showMessage("Enter a command.");
			commandText.setFocus();
			return false;
		}
		list.add(new Recipe("", commandText.getText(), descriptionText.getText(), true));
		commandText.setText("");
		descriptionText.setText("");
		showMessage("");
		fillList();
		listWidget.setSelection(list.size() - 1);
		listWidget.showSelection();
		updateButtons();
		commandText.setFocus();
		return true;
	}

	private void removeSelected() {
		int[] selected = listWidget.getSelectionIndices();
		for (int i = selected.length - 1; i >= 0; i--) {
			list.remove(selected[i]);
		}
		fillList();
		updateButtons();
	}

	/* A recipe of the list into the fields again (if the fields are empty) */
	private void editAgain() {
		int i = listWidget.getSelectionIndex();
		if (i < 0) {
			return;
		}
		if (!commandText.getText().isBlank()) {
			showMessage("Add or clear the recipe in the fields first.");
			return;
		}
		Recipe r = list.remove(i);
		commandText.setText(r.command());
		descriptionText.setText(r.description());
		fillList();
		updateButtons();
		commandText.setFocus();
	}

	private void fillList() {
		listWidget.removeAll();
		for (Recipe r : list) {
			String text = r.command().strip().replace("\r\n", "\n").replace("\n", "  ⏎ ");
			listWidget.add(r.description().isBlank() ? text : text + "   — " + r.description().strip());
		}
	}

	private void updateButtons() {
		if (remove != null) {
			remove.setEnabled(listWidget.getSelectionCount() > 0);
		}
	}

	private void showMessage(String text) {
		message.setText(text);
		message.getParent().layout(true);
	}

	@Override
	protected void okPressed() {
		String cat = categoryCombo.getText().replaceAll("[\\t\\r\\n]+", " ").strip();
		if (cat.isEmpty()) {
			showMessage("Choose a category or enter the name of a new one.");
			categoryCombo.setFocus();
			return;
		}
		if (cat.equalsIgnoreCase(RESERVED)) {
			showMessage("\"" + RESERVED + "\" is the tab of all recipes: choose another name.");
			categoryCombo.setFocus();
			return;
		}
		if (single) {
			if (commandText.getText().isBlank()) {
				showMessage("Enter a command.");
				commandText.setFocus();
				return;
			}
			result.add(new Recipe(cat, commandText.getText(), descriptionText.getText(), true));
		} else {
			/* A recipe still in the fields is saved too */
			if (!commandText.getText().isBlank() && !addFields()) {
				return;
			}
			if (list.isEmpty()) {
				showMessage("Enter a command (Add to List for several recipes).");
				commandText.setFocus();
				return;
			}
			for (Recipe r : list) {
				result.add(new Recipe(cat, r.command(), r.description(), true));
			}
		}
		resultCategory = cat;
		super.okPressed();
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		createButton(parent, IDialogConstants.OK_ID, single ? "Save" : "Save All", true);
		createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
	}
}
