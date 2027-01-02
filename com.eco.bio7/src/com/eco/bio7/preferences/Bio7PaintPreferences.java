package com.eco.bio7.preferences;

import java.io.File;
import java.io.IOException;
import java.net.URL;

import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.FileFieldEditor;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.jface.preference.StringFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.osgi.framework.Bundle;

import com.eco.bio7.Bio7Plugin;
import com.eco.bio7.rcp.ApplicationWorkbenchWindowAdvisor;

public class Bio7PaintPreferences extends FieldEditorPreferencePage
		implements IWorkbenchPreferencePage {

	private MultiLineTextFieldEditor mult;
	/* The perspectives opened at the startup */
	private final java.util.List<BooleanFieldEditor> perspectives = new java.util.ArrayList<>();

	public Bio7PaintPreferences() {
		super(GRID);
		setPreferenceStore(Bio7Plugin.getDefault().getPreferenceStore());
		setDescription("Startup of Bio7: R, Python, startup scripts and commands");

	}

	public void createFieldEditors() {
		/* Started one after the other in a job (the user interface stays usable) */
		addField(new LabelFieldEditor("Start at the startup of Bio7 (in the background):", getFieldEditorParent()));
		addField(new BooleanFieldEditor(com.eco.bio7.rcp.AutoStart.START_R, "Start R", getFieldEditorParent()));
		addField(new BooleanFieldEditor(com.eco.bio7.rcp.AutoStart.START_PYTHON, "Start Python", getFieldEditorParent()));
		addField(new org.eclipse.jface.preference.RadioGroupFieldEditor(com.eco.bio7.rcp.AutoStart.CONSOLE, "The console shows (if both are started):", 2,
				new String[][] { { "R", "R" }, { "Python", "Python" } }, getFieldEditorParent(), false));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		/* Else only with the toolbar actions (or at the startup above) */
		addField(new LabelFieldEditor("Start when used (a script, a chunk, the API):", getFieldEditorParent()));
		addField(new BooleanFieldEditor(com.eco.bio7.rcp.AutoStart.R_ON_USE, "Start R when it is used", getFieldEditorParent()));
		addField(new BooleanFieldEditor(com.eco.bio7.rcp.AutoStart.PYTHON_ON_USE, "Start Python when it is used", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new BooleanFieldEditor("STARTUP_SCRIPTS", "Enable startup scripts", getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		mult=new MultiLineTextFieldEditor("BIO7_STARTUP_COMMANDS", "Startup Commands (Groovy Script)", -1, StringFieldEditor.VALIDATE_ON_KEY_STROKE, getFieldEditorParent());
		addField(mult);
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		/* The perspectives of the perspective bar (at least one is opened) */
		addField(new LabelFieldEditor("Perspectives opened at the startup (Restart to apply):", getFieldEditorParent()));
		perspectives.clear();
		String[][] choices = new String[com.eco.bio7.rcp.StartupPerspectives.IDS.length][];
		for (int i = 0; i < com.eco.bio7.rcp.StartupPerspectives.IDS.length; i++) {
			String id = com.eco.bio7.rcp.StartupPerspectives.IDS[i];
			String name = com.eco.bio7.rcp.StartupPerspectives.NAMES[i];
			BooleanFieldEditor e = new BooleanFieldEditor(com.eco.bio7.rcp.StartupPerspectives.key(id), name, getFieldEditorParent()) {
				@Override
				protected void valueChanged(boolean oldValue, boolean newValue) {
					super.valueChanged(oldValue, newValue);
					checkPerspectives();
				}
			};
			perspectives.add(e);
			addField(e);
			choices[i] = new String[] { name, id };
		}
		addField(new org.eclipse.jface.preference.ComboFieldEditor(com.eco.bio7.rcp.StartupPerspectives.SELECTED, "Selected at the startup:", choices,
				getFieldEditorParent()));
		addField(new SpacerFieldEditor(getFieldEditorParent()));
		addField(new LabelFieldEditor("JDT:", getFieldEditorParent()));
		addField(new BooleanFieldEditor("SHOW_JDT_GUI", "Enable JDT Gui elements", getFieldEditorParent()));
		//addField(new SpacerFieldEditor(getFieldEditorParent()));
		/*addField(new LabelFieldEditor("Additional Default Perspectives:", getFieldEditorParent()));
		addField(new StringFieldEditor("DEFAULT_CUSTOM_PERSPECTIVE1", "Additional perspective at startup (ID)", -1, StringFieldEditor.VALIDATE_ON_KEY_STROKE, getFieldEditorParent()));
		addField(new StringFieldEditor("DEFAULT_CUSTOM_PERSPECTIVE2", "Additional perspective at startup (ID)", -1, StringFieldEditor.VALIDATE_ON_KEY_STROKE, getFieldEditorParent()));
		addField(new StringFieldEditor("DEFAULT_CUSTOM_PERSPECTIVE3", "Additional perspective at startup (ID)", -1, StringFieldEditor.VALIDATE_ON_KEY_STROKE, getFieldEditorParent()));
		*/
		
	}

	/* At least one perspective must be opened at the startup */
	private void checkPerspectives() {
		boolean any = perspectives.stream().anyMatch(BooleanFieldEditor::getBooleanValue);
		setErrorMessage(any ? null : "At least one perspective must be opened at the startup.");
		setValid(any);
	}

	@Override
	protected void initialize() {
		super.initialize();
		checkPerspectives();
	}

	@Override
	protected void performDefaults() {
		super.performDefaults();
		checkPerspectives();
	}

	@Override
	public void propertyChange(org.eclipse.jface.util.PropertyChangeEvent event) {
		super.propertyChange(event);
		/* The validity of the other fields (e.g., the commands) must not hide the rule of the perspectives */
		if (event.getProperty().equals(org.eclipse.jface.preference.FieldEditor.IS_VALID) && isValid()) {
			checkPerspectives();
		}
	}

	public void init(IWorkbench workbench) {
		com.eco.bio7.rcp.StartupPerspectives.setDefaults(Bio7Plugin.getDefault().getPreferenceStore());
		

		

	}

}
