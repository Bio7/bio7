package com.eco.bio7.rpreferences;

import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.jface.preference.StringFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

import com.eco.bio7.reditor.Bio7REditorPlugin;

public class RCodePreferences extends FieldEditorPreferencePage implements IWorkbenchPreferencePage, PropertyChangeListener {

	public RCodePreferences() {
		super(GRID);

		setPreferenceStore(Bio7REditorPlugin.getDefault().getPreferenceStore());
		// setDescription("R Code Preferences");
	}

	public void createFieldEditors() {

		addField(new LabelFieldEditor("Code Folding:", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new BooleanFieldEditor("FUNCTIONS_FOLDING", "Functions", getFieldEditorParent()));
		addField(new BooleanFieldEditor("FOR_LOOP_FOLDING", "For loop", getFieldEditorParent()));
		addField(new BooleanFieldEditor("WHILE_LOOP_FOLDING", "While loop", getFieldEditorParent()));
		addField(new BooleanFieldEditor("REPEAT_LOOP_FOLDING", "Repeat loop", getFieldEditorParent()));
		addField(new BooleanFieldEditor("IF_CONDITION_FOLDING", "If condition", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new LabelFieldEditor("Code context:", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new BooleanFieldEditor("SHOW_INFOPOPUP", "Show Infopopup", getFieldEditorParent()));
		addField(new BooleanFieldEditor("R_EDITOR_HOVERS", "Enable Hovers (all, also in the context menu of the editor)", getFieldEditorParent()));
		addField(new BooleanFieldEditor("SHOW_HOVERPOPUP", "Show Hover Popup", getFieldEditorParent()));
		addField(new BooleanFieldEditor("SHOW_HOVERPOPUP_STR", "Show Hover Object Popup (str())", getFieldEditorParent()));
		addField(new BooleanFieldEditor("MARK_WORDS", "Mark selected words", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new LabelFieldEditor("Code completion/templates:", getFieldEditorParent()));
		addField(new BooleanFieldEditor("TYPED_CODE_COMPLETION", "Open code completion/templates when typing", getFieldEditorParent()));
		addField(new BooleanFieldEditor("INSERT_ALL_ARGUMENTS", "Insert a function with all its arguments (else only the brackets, the preview shows the parameters)", getFieldEditorParent()));
		addField(new StringFieldEditor("ACTIVATION_CHARS", "Activation chars (Restart to apply!)", -1, StringFieldEditor.VALIDATE_ON_KEY_STROKE, getFieldEditorParent()));
		addField(new LabelFieldEditor("Use e.g. '3' if 'Open code completion/templates when typing' is enabled else use the default value(s)!", getFieldEditorParent()));
		addField(new IntegerFieldEditor("ACTIVATION_AMOUNT_CHAR_COMPLETION", "Activate Templates after word length!", getFieldEditorParent()));
		addField(new org.eclipse.jface.preference.ComboFieldEditor(com.eco.bio7.reditor.actions.PackageCompletionOnOpen.MODE,
				"Packages of an opened script (library(), require()):",
				new String[][] { { "Attach (library(), as 'Reload package completion')", com.eco.bio7.reditor.actions.PackageCompletionOnOpen.ATTACH },
						{ "Load only for the code completion (not attached)", com.eco.bio7.reditor.actions.PackageCompletionOnOpen.LOAD },
						{ "Off", com.eco.bio7.reditor.actions.PackageCompletionOnOpen.OFF } },
				getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new LabelFieldEditor("Editor performance:", getFieldEditorParent()));
		addField(new BooleanFieldEditor("EDITOR_TO_OUTLINE", "Show editor position in 'Outline' view", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new LabelFieldEditor("Automatic close:", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new BooleanFieldEditor("CLOSE_BRACES", "{Braces}", getFieldEditorParent()));
		addField(new BooleanFieldEditor("CLOSE_PARENTHESES", "(Parentheses)", getFieldEditorParent()));
		addField(new BooleanFieldEditor("CLOSE_BRACKETS", "[Brackets]", getFieldEditorParent()));
		addField(new BooleanFieldEditor("CLOSE_DOUBLE_QUOTE", "\"Strings\"", getFieldEditorParent()));
		addField(new BooleanFieldEditor("CLOSE_SINGLEQUOTE", "'Strings'", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new LabelFieldEditor("Automatic indent:", getFieldEditorParent()));
		addField(new BooleanFieldEditor("REDITOR_EDIT_INDENT", "Automatically indent", getFieldEditorParent()));
		addField(new BooleanFieldEditor("CLOSE_BRACES_LINEBREAK", "{Braces - with linebreak}", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new LabelFieldEditor("Spell Checking:", getFieldEditorParent()));
		addField(new BooleanFieldEditor("CHECK_SPELLING_REDITOR", "Enable Spell Checking", getFieldEditorParent()));
	}

	public void init(IWorkbench workbench) {

		/*
		 * IPreferenceStore store =
		 * Bio7REditorPlugin.getDefault().getPreferenceStore();
		 * store.setDefault("FUNCTIONS_FOLDING", true);
		 * store.setDefault("FOR_LOOP_FOLDING", true);
		 * store.setDefault("WHILE_LOOP_FOLDING", true);
		 * store.setDefault("REPEAT_LOOP_FOLDING", true);
		 * store.setDefault("IF_CONDITION_FOLDING", true);
		 * 
		 * store.setDefault("SHOW_INFOPOPUP", true);
		 * store.setDefault("MARK_WORDS", true);
		 * store.setDefault("TYPED_CODE_COMPLETION", false);
		 * store.setDefault("EDITOR_TO_OUTLINE", true);
		 */

	}

	public boolean performOk() {

		return super.performOk();
	}

	public void propertyChange(PropertyChangeEvent evt) {

	}

}
