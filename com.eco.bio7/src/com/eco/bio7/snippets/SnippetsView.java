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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.layout.TableColumnLayout;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.text.TextUtilities;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.ColumnWeightData;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.jface.viewers.ViewerFilter;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.texteditor.ITextEditor;

import com.eco.bio7.Bio7Plugin;
import com.eco.bio7.collection.BrowserUtil;
import com.eco.bio7.snippets.RecipeBook.Recipe;

/**
 * The recipes of a language (R, Python) as a table (command, description) with
 * a tab per category (All: all categories) and a search over the commands and
 * descriptions. The actions: insert the recipe into the shell (double click),
 * into the editor (at the cursor), run it in the shell, copy it, the help of its
 * function, the reference card of all recipes (HTML in the Bio7 browser) and
 * the own recipes of the user (new ones, edited and deleted with a dialog).
 */
public abstract class SnippetsView extends ViewPart {

	private static final String ALL = "All";
	/* The function of a recipe for the help: the first name before a '(' (not an assignment) */
	private static final Pattern FUNCTION = Pattern.compile("([A-Za-z_.][\\w.]*)\\s*\\(");

	private TableViewer viewer;
	private Action newRecipes;
	private Action editRecipe;
	private Action deleteRecipes;
	private Action copyToOwn;
	private CTabFolder tabs;
	private Text search;
	private List<Recipe> recipes = List.of();
	private Font font;

	/** The language of the recipes ("r", "python"). */
	protected abstract String language();

	/** The name of the language for the titles (e.g., "R"). */
	protected abstract String languageName();

	/** Sets the code into the input of the shell of the language (opens it if necessary). */
	protected abstract void toShell(String code);

	/** Runs the code in the shell of the language. */
	protected abstract void runInShell(String code);

	/** Opens the help of a function (e.g., "mean"). */
	protected abstract void help(String function);

	/** The name of the help page of a recipe (default: the first function in it). */
	protected String helpName(String command) {
		Matcher m = FUNCTION.matcher(command);
		while (m.find()) {
			String name = m.group(1);
			/* Not a keyword which looks like a call */
			if (!List.of("if", "for", "while", "function", "return", "print", "c", "lambda").contains(name)) {
				return name;
			}
		}
		Matcher word = Pattern.compile("[A-Za-z_.][\\w.]*").matcher(command.replaceFirst("^\\?+\"?", ""));
		return word.find() ? word.group() : null;
	}

	@Override
	public void createPartControl(Composite parent) {
		Composite container = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = layout.marginHeight = 0;
		layout.verticalSpacing = 2;
		container.setLayout(layout);

		search = new Text(container, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
		search.setMessage("Search the recipes (command or description)");
		search.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		search.addModifyListener(_ -> viewer.refresh());

		tabs = new CTabFolder(container, SWT.TOP | SWT.FLAT);
		GridData tabData = new GridData(SWT.FILL, SWT.TOP, true, false);
		tabData.heightHint = tabs.getTabHeight() + 2;
		tabs.setLayoutData(tabData);
		tabs.addListener(SWT.Selection, _ -> viewer.refresh());

		Composite tableArea = new Composite(container, SWT.NONE);
		tableArea.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		TableColumnLayout columns = new TableColumnLayout();
		tableArea.setLayout(columns);
		viewer = new TableViewer(tableArea, SWT.MULTI | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
		viewer.getTable().setHeaderVisible(true);
		viewer.getTable().setLinesVisible(true);
		viewer.setContentProvider(ArrayContentProvider.getInstance());
		font = JFaceResources.getTextFont();

		TableViewerColumn command = new TableViewerColumn(viewer, SWT.LEFT);
		command.getColumn().setText("Command");
		command.setLabelProvider(new ColumnLabelProvider() {
			@Override
			public String getText(Object element) {
				/* A recipe of several lines in one row (the tooltip shows the lines) */
				return ((Recipe) element).command().replace("\n", "  \u23CE ");
			}

			@Override
			public Font getFont(Object element) {
				return font;
			}

			@Override
			public String getToolTipText(Object element) {
				Recipe r = (Recipe) element;
				return r.command() + "\n\n" + r.description() + (r.own() ? "\n(own recipe)" : "");
			}
		});
		columns.setColumnData(command.getColumn(), new ColumnWeightData(55, 120));

		TableViewerColumn description = new TableViewerColumn(viewer, SWT.LEFT);
		description.getColumn().setText("Description");
		description.setLabelProvider(new ColumnLabelProvider() {
			@Override
			public String getText(Object element) {
				Recipe r = (Recipe) element;
				return r.description() + (r.own() ? "  (own)" : "");
			}

			@Override
			public String getToolTipText(Object element) {
				return ((Recipe) element).description();
			}
		});
		columns.setColumnData(description.getColumn(), new ColumnWeightData(45, 120));
		org.eclipse.jface.viewers.ColumnViewerToolTipSupport.enableFor(viewer);

		viewer.addFilter(new ViewerFilter() {
			@Override
			public boolean select(Viewer v, Object parentElement, Object element) {
				Recipe r = (Recipe) element;
				CTabItem tab = tabs.getSelection();
				String category = tab == null ? ALL : tab.getText();
				String text = search.getText().strip().toLowerCase(Locale.ROOT);
				/* The search goes over all categories */
				if (!text.isEmpty()) {
					return r.command().toLowerCase(Locale.ROOT).contains(text) || r.description().toLowerCase(Locale.ROOT).contains(text)
							|| r.category().toLowerCase(Locale.ROOT).contains(text);
				}
				return category.equals(ALL) || r.category().equals(category);
			}
		});
		viewer.addDoubleClickListener(_ -> withSelection(this::toShell));

		createActions();
		load();
	}

	/* The recipes again (e.g., after a change of the own recipes) */
	private void load() {
		load(null);
	}

	/* The recipes again, the tab of the category is selected (null: the selected tab stays) */
	private void load(String category) {
		recipes = RecipeBook.load(language());
		String selected = category != null ? category : tabs.getSelection() != null ? tabs.getSelection().getText() : null;
		for (CTabItem item : tabs.getItems()) {
			item.dispose();
		}
		new CTabItem(tabs, SWT.NONE).setText(ALL);
		for (String name : RecipeBook.categories(recipes)) {
			new CTabItem(tabs, SWT.NONE).setText(name);
		}
		CTabItem select = tabs.getItem(0);
		for (CTabItem item : tabs.getItems()) {
			if (item.getText().equals(selected)) {
				select = item;
			}
		}
		tabs.setSelection(select);
		viewer.setInput(recipes);
	}

	private void withSelection(java.util.function.Consumer<String> action) {
		if (viewer.getStructuredSelection().getFirstElement() instanceof Recipe r) {
			action.accept(r.command());
		}
	}

	private Action action(String text, String tooltip, ImageDescriptor image, Runnable run) {
		Action a = new Action(text) {
			@Override
			public void run() {
				run.run();
			}
		};
		a.setToolTipText(tooltip);
		if (image != null) {
			a.setImageDescriptor(image);
		}
		return a;
	}

	private void createActions() {
		Action shell = action("Insert into Shell", "Sets the recipe into the " + languageName() + " shell (double click)",
				Bio7Plugin.getImageDescriptor("/icons/views/console.svg"), () -> withSelection(this::toShell));
		Action editor = action("Insert into Editor", "Inserts the recipe at the cursor of the active editor",
				Bio7Plugin.getImageDescriptor("/icons/eclipse/insert.svg"), () -> withSelection(this::toEditor));
		Action run = action("Run", "Runs the recipe in the " + languageName() + " shell", Bio7Plugin.getImageDescriptor("/icons/maintoolbar/play.svg"),
				() -> withSelection(this::runInShell));
		Action copy = action("Copy", "Copies the recipe to the clipboard",
				PlatformUI.getWorkbench().getSharedImages().getImageDescriptor(ISharedImages.IMG_TOOL_COPY), () -> withSelection(this::copy));
		Action helpAction = action("Help", "The help of the function of the recipe", Bio7Plugin.getImageDescriptor("/icons/help_contents.svg"),
				() -> withSelection(c -> {
					String name = helpName(c);
					if (name != null) {
						help(name);
					}
				}));
		Action card = action("Reference Card", "All recipes as a reference card (HTML) in the Bio7 browser (printable)",
				Bio7Plugin.getImageDescriptor("/icons/editor/htmlfile.svg"), this::referenceCard);
		newRecipes = action("New Recipes...", "New own recipes (several) in a selected or a new category", null, () -> newRecipes(List.of()));
		editRecipe = action("Edit Recipe...", "Edits the selected own recipe (also its category)", null, this::editRecipe);
		deleteRecipes = action("Delete Recipes", "Deletes the selected own recipes (Delete key)", null, this::deleteRecipes);
		copyToOwn = action("Copy to Own Recipes...", "Copies the selected recipes of Bio7 to the own recipes (to change them)", null,
				() -> newRecipes(selection().stream().filter(x -> !x.own()).toList()));

		IToolBarManager tb = getViewSite().getActionBars().getToolBarManager();
		tb.add(shell);
		tb.add(editor);
		tb.add(run);
		tb.add(copy);
		tb.add(helpAction);
		tb.add(new Separator());
		tb.add(card);
		IMenuManager menu = getViewSite().getActionBars().getMenuManager();
		menu.add(card);
		menu.add(new Separator());
		menu.add(newRecipes);

		MenuManager context = new MenuManager();
		context.add(shell);
		context.add(editor);
		context.add(run);
		context.add(copy);
		context.add(helpAction);
		context.add(new Separator());
		context.add(newRecipes);
		context.add(editRecipe);
		context.add(deleteRecipes);
		context.add(copyToOwn);
		viewer.getTable().setMenu(context.createContextMenu(viewer.getTable()));
		viewer.addSelectionChangedListener(_ -> updateActions());
		/* The Delete key deletes the selected own recipes */
		viewer.getTable().addListener(SWT.KeyDown, e -> {
			if ((e.keyCode == SWT.DEL || e.keyCode == SWT.BS) && (e.stateMask & SWT.MODIFIER_MASK) == 0 && deleteRecipes.isEnabled()) {
				deleteRecipes();
			}
		});
		updateActions();
	}

	private void copy(String code) {
		Clipboard clipboard = new Clipboard(viewer.getTable().getDisplay());
		clipboard.setContents(new Object[] { code }, new Transfer[] { TextTransfer.getInstance() });
		clipboard.dispose();
	}

	/* Inserts the recipe as a line at the cursor of the active text editor */
	private void toEditor(String code) {
		IEditorPart part = getSite().getPage().getActiveEditor();
		if (!(part instanceof ITextEditor editor)) {
			return;
		}
		IDocument doc = editor.getDocumentProvider().getDocument(editor.getEditorInput());
		if (!(editor.getSelectionProvider().getSelection() instanceof ITextSelection sel)) {
			return;
		}
		try {
			int offset = sel.getOffset();
			int length = sel.getLength();
			IRegion line = doc.getLineInformationOfOffset(offset);
			String before = doc.get(line.getOffset(), offset - line.getOffset());
			String content = doc.get(line.getOffset(), line.getLength());
			String indent = content.substring(0, content.length() - content.stripLeading().length());
			String delimiter = TextUtilities.getDefaultLineDelimiter(doc);
			String text;
			if (before.isBlank() && length == 0 && !content.isBlank()) {
				/* At the start of a line with code: the recipe above it, with its indentation */
				offset = line.getOffset();
				text = indent + indent(code, indent, delimiter) + delimiter;
			} else if (before.isBlank()) {
				/* An empty line or a selection: the recipe with the indentation before the cursor */
				text = indent(code, before, delimiter) + delimiter + (length == 0 ? "" : before);
			} else {
				/* Else on the next line (the line is not split), with the indentation of the line */
				if (length == 0) {
					offset = line.getOffset() + line.getLength();
				}
				text = delimiter + indent + indent(code, indent, delimiter);
				/* Text after a selection: on its own line */
				IRegion last = doc.getLineInformationOfOffset(offset + length);
				if (!doc.get(offset + length, last.getOffset() + last.getLength() - offset - length).isBlank()) {
					text += delimiter + indent;
				}
			}
			doc.replace(offset, length, text);
			editor.selectAndReveal(offset + text.length(), 0);
			getSite().getPage().activate(editor);
		} catch (BadLocationException e) {
			/* The document has changed */
		}
	}

	/* The lines after the first one with the indentation (e.g., of a Python block; not the empty lines) */
	private static String indent(String code, String indentation, String delimiter) {
		String[] lines = code.split("\n", -1);
		StringBuilder b = new StringBuilder(lines[0]);
		for (int i = 1; i < lines.length; i++) {
			b.append(delimiter).append(lines[i].isEmpty() ? "" : indentation + lines[i]);
		}
		return b.toString();
	}

	/* ---------------- Own recipes with a dialog ---------------- */

	/* The selected recipes */
	private List<Recipe> selection() {
		return viewer.getStructuredSelection().toList().stream().filter(Recipe.class::isInstance).map(Recipe.class::cast).toList();
	}

	private void updateActions() {
		List<Recipe> sel = selection();
		long own = sel.stream().filter(Recipe::own).count();
		editRecipe.setEnabled(sel.size() == 1 && own == 1);
		deleteRecipes.setEnabled(own > 0);
		copyToOwn.setEnabled(own < sel.size());
	}

	/* The category for new recipes: the selected tab, else the category of the last own recipe */
	private String defaultCategory() {
		CTabItem tab = tabs.getSelection();
		if (tab != null && !tab.getText().equals(ALL)) {
			return tab.getText();
		}
		String category = "My Recipes";
		for (Recipe r : recipes) {
			if (r.own()) {
				category = r.category();
			}
		}
		return category;
	}

	/* New own recipes (several, in one category); initial: e.g., copies of recipes of Bio7 */
	private void newRecipes(List<Recipe> initial) {
		String category = initial.isEmpty() ? defaultCategory() : initial.get(0).category();
		RecipeDialog d = RecipeDialog.create(viewer.getTable().getShell(), languageName(), RecipeBook.categories(recipes), category, initial);
		if (d.open() != org.eclipse.jface.window.Window.OK) {
			return;
		}
		try {
			RecipeBook.addOwn(language(), languageName(), d.recipes());
		} catch (IOException e) {
			error("Cannot save the recipes", e);
			return;
		}
		reloadAndSelect(d.category(), d.recipes());
	}

	private void editRecipe() {
		List<Recipe> sel = selection();
		if (sel.size() != 1 || !sel.get(0).own()) {
			return;
		}
		Recipe old = sel.get(0);
		RecipeDialog d = RecipeDialog.edit(viewer.getTable().getShell(), languageName(), RecipeBook.categories(recipes), old);
		if (d.open() != org.eclipse.jface.window.Window.OK) {
			return;
		}
		try {
			if (!RecipeBook.replaceOwn(language(), languageName(), old, d.recipes().get(0))) {
				org.eclipse.jface.dialogs.MessageDialog.openWarning(viewer.getTable().getShell(), "Edit Recipe",
						"The recipe is no longer in the file of the own recipes (changed meanwhile?). The recipes are read again.");
				load();
				return;
			}
		} catch (IOException e) {
			error("Cannot save the recipe", e);
			return;
		}
		reloadAndSelect(d.category(), d.recipes());
	}

	private void deleteRecipes() {
		List<Recipe> own = selection().stream().filter(Recipe::own).toList();
		if (own.isEmpty()) {
			return;
		}
		StringBuilder b = new StringBuilder(own.size() == 1 ? "Delete this own recipe?\n" : "Delete these " + own.size() + " own recipes?\n");
		for (int i = 0; i < Math.min(own.size(), 10); i++) {
			b.append("\n").append(own.get(i).command().strip().replace("\n", "  \u23CE "));
		}
		if (own.size() > 10) {
			b.append("\n...");
		}
		if (!org.eclipse.jface.dialogs.MessageDialog.openConfirm(viewer.getTable().getShell(), "Delete Recipes", b.toString())) {
			return;
		}
		try {
			RecipeBook.deleteOwn(language(), languageName(), own);
		} catch (IOException e) {
			error("Cannot delete the recipes", e);
			return;
		}
		load();
	}

	/* The recipes again with the tab of the category, the saved recipes are selected */
	private void reloadAndSelect(String category, List<Recipe> saved) {
		load(category);
		List<Recipe> select = saved.stream().map(RecipeBook::normalized).filter(java.util.Objects::nonNull).toList();
		viewer.setSelection(new org.eclipse.jface.viewers.StructuredSelection(select), true);
		updateActions();
	}

	private void error(String text, IOException e) {
		Bio7Plugin.getDefault().getLog().error(text + " " + RecipeBook.userFile(language()), e);
		org.eclipse.jface.dialogs.MessageDialog.openError(viewer.getTable().getShell(), languageName() + " Recipes", text + ":\n" + e.getMessage());
	}

	/* All recipes (or the ones of the search) as HTML in the browser of Bio7 */
	private void referenceCard() {
		try {
			String html = ReferenceCard.html(languageName() + " Reference Card", recipes);
			File file = File.createTempFile("bio7-" + language() + "-reference-card", ".html");
			file.deleteOnExit();
			Files.writeString(file.toPath(), html, StandardCharsets.UTF_8);
			BrowserUtil.setLocation(file.toURI().toString());
		} catch (IOException e) {
			Bio7Plugin.getDefault().getLog().error("Cannot create the reference card", e);
		}
	}

	/** The selected recipe or null. */
	protected Recipe selected() {
		return viewer.getStructuredSelection() instanceof IStructuredSelection s && s.getFirstElement() instanceof Recipe r ? r : null;
	}

	@Override
	public void setFocus() {
		search.setFocus();
	}
}
