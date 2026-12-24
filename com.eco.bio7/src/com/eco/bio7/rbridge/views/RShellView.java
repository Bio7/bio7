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

package com.eco.bio7.rbridge.views;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.net.URL;
import java.util.Map;
import java.util.Stack;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.bindings.keys.KeyStroke;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.fieldassist.ControlDecoration;
import org.eclipse.jface.fieldassist.FieldDecoration;
import org.eclipse.jface.fieldassist.FieldDecorationRegistry;
import org.eclipse.jface.fieldassist.SimpleContentProposalProvider;
import org.eclipse.jface.fieldassist.TextContentAdapter;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferenceConverter;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.ISelectionProvider;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.DragSource;
import org.eclipse.swt.dnd.DragSourceEvent;
import org.eclipse.swt.dnd.DragSourceListener;
import org.eclipse.swt.dnd.DropTarget;
import org.eclipse.swt.dnd.DropTargetAdapter;
import org.eclipse.swt.dnd.DropTargetEvent;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.events.ControlAdapter;
import org.eclipse.swt.events.ControlEvent;
import org.eclipse.swt.events.KeyAdapter;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.KeyListener;
import org.eclipse.swt.events.MenuEvent;
import org.eclipse.swt.events.MenuListener;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.MouseListener;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.FontDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.List;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;
import org.osgi.framework.Bundle;
import com.eco.bio7.rbridge.backend.RBackend;
import com.eco.bio7.Bio7Plugin;
import com.eco.bio7.batch.Bio7Dialog;
import com.eco.bio7.collection.BrowserUtil;
import com.eco.bio7.collection.Work;
import com.eco.bio7.compile.BeanShellInterpreter;
import com.eco.bio7.compile.CompileClassAndMultipleClasses;
import com.eco.bio7.compile.GroovyInterpreter;
import com.eco.bio7.compile.JavaScriptInterpreter;
import com.eco.bio7.compile.RInterpreterJob;
import com.eco.bio7.console.ConsolePageParticipant;
import com.eco.bio7.jobs.ImageMacroWorkspaceJob;
import com.eco.bio7.markdownedit.editors.MarkdownEditor;
import com.eco.bio7.preferences.PreferenceConstants;
import com.eco.bio7.rbridge.RCompletionShell;
import com.eco.bio7.rbridge.RFunctions;
import com.eco.bio7.rbridge.RTools;
import com.eco.bio7.rbridge.RBridge;
import com.eco.bio7.rbridge.REval;
import com.eco.bio7.rbridge.RState;
import com.eco.bio7.rbridge.RTable;
import com.eco.bio7.rbridge.TransferDataframeToGridJob;
import com.eco.bio7.rbridge.TransferMatrixToGridJob;
import com.eco.bio7.rbridge.TransferVectorToGridJob;
import com.eco.bio7.rbridge.actions.ExecuteRTextSelection;
import com.eco.bio7.rbridge.actions.OfficeValueToRAction;
import com.eco.bio7.rbridge.actions.OfficeValueToRHeadAction;
import com.eco.bio7.rbridge.completion.ContentProposalAdapter;
import com.eco.bio7.rbridge.completion.ShellCompletion;
import com.eco.bio7.rbridge.completion.StyledTextContentAdapter;
import com.eco.bio7.rcp.ApplicationActionBarAdvisor;
import com.eco.bio7.rcp.ApplicationWorkbenchWindowAdvisor;
import com.eco.bio7.actions.OfficeOpenAction;
import com.eco.bio7.reditor.actions.OpenFileCreateSourceTemplate;
import com.eco.bio7.reditor.actions.SaveFileCreateSourceTemplate;
import com.eco.bio7.reditor.antlr.Parse;
import com.eco.bio7.reditors.REditor;
import com.eco.bio7.util.Util;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.commands.NotEnabledException;
import org.eclipse.core.commands.NotHandledException;
import org.eclipse.core.commands.common.NotDefinedException;
import com.eco.bio7.rffm.RValue;
import com.eco.bio7.rffm.RException;
import com.eco.bio7.rffm.RTypeException;

public class RShellView extends ViewPart {

	private static List listShell;
	private static boolean isConsoleExpanded = true;
	/* The input: a StyledText (bracket highlighting) with the methods of a Text */
	public RShellText text;
	/* The font of the input, the output and the list (disposed with the input) */
	private Font shellFont;
	/* Evaluates the input (Return, Eval) */
	private Listener evaluateInput;
	private SimpleContentProposalProvider prov;
	private ContentProposalAdapter adapter;
	private ContentProposalAdapter adapter2;
	private KeyStroke stroke;
	// private KeyStroke stroke2;
	private String[] history;
	private String[] tempHistory;
	protected RValue isDataframe;
	protected RValue isMatrix;
	private KeyStroke strokeCompletion;
	private static RCompletionShell shellInstance = null;
	// private String t;
	private String url;
	protected String htmlHelpText;
	protected RValue isVector;
	private Button objectsButton;
	private Button iButton;
	private Button xButton;
	private Button removeButton;
	private Button gcButton;

	private Tree tree;
	// private IPreferenceStore store;
	// private CTabItem plotTabItem;
	private Button loadButton_1;
	private Button fontButton;
	public boolean cmdError;
	protected Parse parse;

	private static RShellView instance;
	/* Create the plot tab! */
	private Button loadButton;
	private Button saveButton;
	private SashForm sashForm;
	private ShellCompletion shellCompletion;
	public ControlDecoration txtIndication;
	protected boolean keyPressed;
	public int packageImportSize = 0;
	protected Stack<Menu> menuStack;
	private Menu menuScripts;
	private Menu menu;
	/* The number of the fixed items of the context menu (the script items follow)! */
	private int fixedMenuItems = 6;
	protected String[] listObjectsArray;

	public RShellView() {
		instance = this;
	}

	public ShellCompletion getShellCompletion() {
		return shellCompletion;
	}

	public static List getList_8() {
		return listShell;
	}

	public static void setList_8(List list_8) {
		RShellView.listShell = list_8;
	}

	private static StyledText textConsole;
	/* The styles of the output (colors, links) */
	private static ShellOutput outputStyles;

	public static StyledText getTextConsole() {
		return textConsole;
	}

	public Parse getParser() {
		return parse;
	}

	@Override
	public void createPartControl(final Composite parent) {
		parent.setLayout(new GridLayout(6, true));
		parent.addControlListener(new ControlAdapter() {
			public void controlResized(final ControlEvent e) {

			}
		});
		// initializeToolBar(); Error in WindowBuilder!

		if (RFunctions.getPropsHistInstance() == null) {
			new RFunctions();
		}
		history = RFunctions.getPropsHistInstance().getHistory();

		tempHistory = RFunctions.getPropsHistInstance().getTemphistory();
		/* The history of the former sessions (the newest first) */
		if (history.length > 0 && history[0] == null) {
			java.util.List<String> saved = ShellHistory.load("r");
			for (int i = 0; i < history.length && i < saved.size(); i++) {
				history[i] = saved.get(saved.size() - 1 - i);
			}
		}

		/* Return key listener! */
		/*
		 * ControlDecoration dec = new ControlDecoration(text, SWT.TOP | SWT.LEFT);
		 * FieldDecoration infoFieldIndicator = FieldDecorationRegistry
		 * .getDefault().getFieldDecoration(FieldDecorationRegistry
		 * .DEC_CONTENT_PROPOSAL); dec.setImage(infoFieldIndicator.getImage());
		 * dec.setDescriptionText("Press UP ARROW key to get the History!");
		 */

		stroke = KeyStroke.getInstance(SWT.ARROW_UP);
		strokeCompletion = KeyStroke.getInstance(SWT.ARROW_RIGHT);
		// adapter2 = new ContentProposalAdapter(text, textAdapter2,
		// provCompletion, strokeCompletion, null);

		/*
		 * adapter2.addContentProposalListener(new IContentProposalListener2() {
		 * 
		 * public void proposalPopupClosed(ContentProposalAdapter adapter) {
		 * 
		 * }
		 * 
		 * public void proposalPopupOpened(ContentProposalAdapter adapter) {
		 * 
		 * } });
		 */

		// adapter.setProposalAcceptanceStyle
		// (ContentProposalAdapter.PROPOSAL_REPLACE );

		// stroke2 = KeyStroke.getInstance(SWT.F3);

		Transfer[] types = new Transfer[] { TextTransfer.getInstance() };
		int operations = DND.DROP_MOVE | DND.DROP_COPY | DND.DROP_LINK;

		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		FontData currentFont = PreferenceConverter.getFontData(store, "RShellFonts");

		// Composite composite_1 = new Composite(parent, SWT.NONE);

		// provCompletion = new SimpleContentProposalProvider(new String[] {
		// "a", "b", "c" });

		text = new RShellText(parent, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL);
		/* A StyledText may already have a drop target: then it is used */
		DropTarget target;
		Object existingTarget = text.getData(DND.DROP_TARGET_KEY);
		if (existingTarget instanceof DropTarget dt) {
			target = dt;
		} else {
			target = new DropTarget(text, operations);
		}
		target.setTransfer(types);
		Font font = new Font(Util.getDisplay(), currentFont);
		shellFont = font;
		text.setFont(font);
		text.addDisposeListener(e -> {
			if (shellFont != null && !shellFont.isDisposed()) {
				shellFont.dispose();
			}
		});
		GridData gd_text = new GridData(SWT.FILL, SWT.FILL, true, false, 6, 1);
		gd_text.heightHint = 30;
		// gd_text.widthHint = 570;
		text.setLayoutData(gd_text);
		Util.updateTextHeight(text, font, parent);
		/* Colors of the code; the input grows with its lines (Shift+Return) up to the lines of the preferences, then a scrollbar */
		text.setSyntax("r");
		text.setGrowing(Bio7Plugin.getDefault().getPreferenceStore().getInt("RSHELL_INPUT_LINES"));
		/* A change of the preference applies at once */
		org.eclipse.jface.util.IPropertyChangeListener linesListener = event -> {
			if ("RSHELL_INPUT_LINES".equals(event.getProperty()) && !text.isDisposed()) {
				text.getDisplay().asyncExec(() -> {
					if (!text.isDisposed()) {
						text.setMaxLines(Bio7Plugin.getDefault().getPreferenceStore().getInt("RSHELL_INPUT_LINES"));
					}
				});
			}
		};
		Bio7Plugin.getDefault().getPreferenceStore().addPropertyChangeListener(linesListener);
		text.addDisposeListener(e -> Bio7Plugin.getDefault().getPreferenceStore().removePropertyChangeListener(linesListener));
		txtIndication = new ControlDecoration(text, SWT.TOP | SWT.RIGHT);
		FieldDecoration textDecoration = FieldDecorationRegistry.getDefault()
				.getFieldDecoration(FieldDecorationRegistry.DEC_ERROR);
		Image img = textDecoration.getImage();
		txtIndication.setImage(img);
		txtIndication.setDescriptionText("Parse error! Please enter valid R commands!");
		// hiding it initially
		txtIndication.hide();

		/* Return evaluates the input (see the key listener below, after the completion adapters) */
		evaluateInput = new Listener() {
			public void handleEvent(Event e) {
				/* Started when it is used (preferences) */
				if (RTools.isAlive() || com.eco.bio7.rcp.AutoStart.startROnUse()) {
					if (cmdError == false) {
						evaluate();
					} else {
						Bio7Dialog.message("Parser error!\n\nPlease enter valid R commands!");
					}
				} else {
					String selectionConsole = ConsolePageParticipant.getInterpreterSelection();
					if (selectionConsole.equals("R")) {
						if (cmdError == false) {
							String inhalt = text.getText();

							ConsolePageParticipant.pipeInputToConsole(inhalt, true, true);
							System.out.println(inhalt);
							/* Add text to history! */
							history();
							text.setText("");

						} else {
							Bio7Dialog.message("Parser error!\n\nPlease enter valid R commands!");
						}
					} else {
						Bio7Dialog.message(com.eco.bio7.rcp.AutoStart.NOT_RUNNING_R);
					}
				}
			}
		};

		text.addMouseListener(new MouseListener() {

			@Override
			public void mouseDoubleClick(MouseEvent e) {

			}

			@Override
			public void mouseDown(MouseEvent e) {
				if (keyPressed) {
					/*
					 * Click with a pressed key: the content of the brackets at the click (a bracket
					 * next to it, else the enclosing ones) is selected
					 */
					int[] pair = text.getBracketPair();
					if (pair != null) {
						text.setSelection(pair[0] + 1, pair[1]);
					}
				}

			}

			@Override
			public void mouseUp(MouseEvent e) {
				// TODO Auto-generated method stub

			}
		});

		text.addKeyListener(new KeyListener() {

			@Override
			public void keyPressed(KeyEvent e) {
				/* For the mouse bracket selection press any key! */
				keyPressed = true;

				if (ApplicationWorkbenchWindowAdvisor.getOS().equals("Mac")) {

					if (((e.stateMask & SWT.COMMAND) == SWT.COMMAND) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.stateMask & SWT.ALT) == SWT.ALT && (e.keyCode == 'r')) {

						/*
						 * Add code completion to textfield! At startup load the default R proposals and
						 * add them to the templates! Update completion porposals if a new package has
						 * been loaded!
						 */
						if (RTools.isAliveDialog()) {
							shellCompletion.update();
							System.out.println("\nReloaded code completion!");

						}

					} else if (((e.stateMask & SWT.COMMAND) == SWT.COMMAND) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.stateMask & SWT.ALT) == SWT.ALT && (e.keyCode == 'o')) {

						/*
						 * We us the dialog also for the R editor so we wrap the text in an IDocument!
						 */
						IDocument doc = new Document();
						new OpenFileCreateSourceTemplate(doc, 0, doc.getLength());
						// String a = t.substring(0, text.getCaretPosition());
						// String b = t.substring(text.getCaretPosition(), t.length());
						text.insert(doc.get());

					}

					else if (((e.stateMask & SWT.COMMAND) == SWT.COMMAND) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.stateMask & SWT.ALT) == SWT.ALT && (e.keyCode == 's')) {
						IDocument doc = new Document();
						String ssel[] = getListShell().getSelection();
						String sel;
						if (ssel.length > 0) {
							sel = ssel[0];
						} else {
							sel = null;
						}
						new SaveFileCreateSourceTemplate(doc, 0, doc.getLength(), sel);
						text.insert(doc.get());
					} else if ((((e.stateMask & SWT.COMMAND) == SWT.COMMAND) && (e.stateMask & SWT.ALT) == SWT.ALT)
							&& (e.stateMask & SWT.SHIFT) == SWT.SHIFT && (e.keyCode == 'b')) {
						// String a = t.substring(0, text.getCaretPosition());
						// String b = t.substring(text.getCaretPosition(), t.length());
						// text.setText(a + "<-" + b);
						text.insert("<");
						text.insert("-");
					} else if (((e.stateMask & SWT.COMMAND) == SWT.COMMAND) && ((e.stateMask & SWT.ALT) == SWT.ALT)
							&& (e.stateMask & SWT.SHIFT) == SWT.SHIFT && (e.keyCode == 'n')) {
						// String a = t.substring(0, text.getCaretPosition());
						// String b = t.substring(text.getCaretPosition(), t.length());
						// text.setText(a + "<-" + b);
						text.insert(" %>% ");
					} else if (((e.stateMask & SWT.COMMAND) == SWT.COMMAND) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.stateMask & SWT.ALT) == SWT.ALT && (e.keyCode == 'i')) {
						setHistoryTextInREditor();
					} else if (((e.stateMask & SWT.COMMAND) == SWT.COMMAND) && (e.keyCode == SWT.CR)) {
						/* Write to RMarkdown or REditor with line break! */
						setTxtREditor(text.getText() + System.lineSeparator());
						/* Add text to history and clear text component! */
						history();
						triggerMarkdownAction();
						text.setFocus();

					}

				} else {
					if (((e.stateMask & SWT.CTRL) == SWT.CTRL) && (e.stateMask & SWT.ALT) == SWT.ALT
							&& (e.keyCode == 'r')) {

						/*
						 * Add code completion to textfield! At startup load the default R proposals and
						 * add them to the templates! Update completion porposals if a new package has
						 * been loaded!
						 */
						if (RTools.isAliveDialog()) {
							shellCompletion.update();
							System.out.println("Reloaded code completion!");

						}

					} else if (((e.stateMask & SWT.CTRL) == SWT.CTRL) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.stateMask & SWT.ALT) == SWT.ALT && (e.keyCode == 'o')) {

						/*
						 * We us the dialog also for the R editor so we wrap the text in an IDocument!
						 */
						IDocument doc = new Document();
						new OpenFileCreateSourceTemplate(doc, 0, doc.getLength());
						// a = t.substring(0, text.getCaretPosition());
						// String b = t.substring(text.getCaretPosition(), t.length());
						text.insert(doc.get());

					}

					else if (((e.stateMask & SWT.CTRL) == SWT.CTRL) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.stateMask & SWT.ALT) == SWT.ALT && (e.keyCode == 's')) {
						IDocument doc = new Document();
						String ssel[] = getListShell().getSelection();
						String sel;
						if (ssel.length > 0) {
							sel = ssel[0];
						} else {
							sel = null;
						}
						new SaveFileCreateSourceTemplate(doc, 0, doc.getLength(), sel);
						text.insert(doc.get());
					} else if (((e.stateMask & SWT.ALT) == SWT.ALT) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.keyCode == '-')) {
						// String a = t.substring(0, text.getCaretPosition());
						// String b = t.substring(text.getCaretPosition(), t.length());
						// text.setText(a + "<-" + b);
						text.insert("<-");

					} else if (((e.stateMask & SWT.ALT) == SWT.ALT) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.keyCode == 'n')) {
						// String a = t.substring(0, text.getCaretPosition());
						// String b = t.substring(text.getCaretPosition(), t.length());
						// text.setText(a + "<-" + b);
						text.insert(" %>% ");
					} else if (((e.stateMask & SWT.CTRL) == SWT.CTRL) && (e.stateMask & SWT.SHIFT) == SWT.SHIFT
							&& (e.keyCode == 'i')) {
						setHistoryTextInREditor();

					} else if (((e.stateMask & SWT.CTRL) == SWT.CTRL) && (e.keyCode == SWT.CR)) {
						/* Write to RMarkdown or REditor with line break! */
						setTxtREditor(text.getText() + System.lineSeparator());
						/* Add text to history and clear text component! */
						history();
						triggerMarkdownAction();
						text.setFocus();
					}
				}
				RShellText text = (RShellText) e.getSource();
				String command = text.getText();
				/*
				 * Here we parse the command(s) which comes from the textfield! Parsing is very
				 * fast so we don't need a text listener delay here. Each key stroke is
				 * evaluated!
				 */
				if (parse == null) {
					parse = new Parse(null);
					cmdError = parse.parseShellSource(command, text.getCaretPosition());

				} else {
					cmdError = parse.parseShellSource(command, text.getCaretPosition());
				}
				if (cmdError) {
					/* The message of the error (e.g., "Column 7: unexpected ')'") */
					String message = parse.getShellError();
					if (message != null) {
						txtIndication.setDescriptionText(message);
					}
					txtIndication.show();
				} else {
					txtIndication.hide();
				}

			}

			@Override
			public void keyReleased(KeyEvent e) {
				/* For the mouse bracket selection release the key! */
				keyPressed = false;

				RShellText text = (RShellText) e.getSource();
				String command = text.getText();
				/*
				 * Here we parse the command(s) which comes from the textfield! Parsing is very
				 * fast so we don't need a text listener delay here. Each key stroke is
				 * evaluated!
				 */
				if (parse == null) {
					parse = new Parse(null);
					cmdError = parse.parseShellSource(command, text.getCaretPosition());

				} else {
					cmdError = parse.parseShellSource(command, text.getCaretPosition());
				}
				if (cmdError) {
					/* The message of the error (e.g., "Column 7: unexpected ')'") */
					String message = parse.getShellError();
					if (message != null) {
						txtIndication.setDescriptionText(message);
					}
					txtIndication.show();
				} else {
					txtIndication.hide();
				}

			}

		});
		prov = new SimpleContentProposalProvider(history);
		adapter = new ContentProposalAdapter(text, new StyledTextContentAdapter(), prov, stroke, null);
		/* The history with Up only on the first line (in a block of several lines Up moves to the line above) */
		adapter.setTriggerCondition(text::isCaretOnFirstLine);
		/* Add code completion to textfield! */
		shellCompletion = new ShellCompletion(this, text, new StyledTextContentAdapter());
		REditor.setShellCompletion(shellCompletion);
		/*
		 * Added after the completion adapters: they get Return first (accepting a
		 * proposal sets doit to false). Return evaluates the input, Alt+Shift+Up selects
		 * the enclosing brackets (repeated: the next outer ones)
		 */
		text.addListener(SWT.KeyDown, e -> {
			if (!e.doit) {
				return;
			}
			int modifiers = e.stateMask & SWT.MODIFIER_MASK;
			if ((e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) && modifiers == 0) {
				e.doit = false;
				evaluateInput.handleEvent(e);
			} else if ((e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) && modifiers == SWT.SHIFT) {
				/* A new line (the input grows) */
				e.doit = false;
				text.insert("\n");
			} else if (modifiers == SWT.CTRL && (e.keyCode == 'r' || e.keyCode == 'R')) {
				/* The history searched */
				e.doit = false;
				searchHistory();
			} else if (e.keyCode == SWT.ARROW_UP && modifiers == (SWT.ALT | SWT.SHIFT)) {
				e.doit = false;
				text.selectEnclosing();
			}
		});

		Button btnEvaluate = new Button(parent, SWT.F2);
		GridData gd_btnEvaluate = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_btnEvaluate.heightHint = 40;
		btnEvaluate.setLayoutData(gd_btnEvaluate);
		btnEvaluate.setText("Eval");
		btnEvaluate.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(SelectionEvent e) {
				if (RTools.isAlive() || com.eco.bio7.rcp.AutoStart.startROnUse()) {
					if (cmdError == false) {
						evaluate();
					} else {
						Bio7Dialog.message("Parser error!\n\nPlease enter valid R commands!");
					}
				} else {
					String selectionConsole = ConsolePageParticipant.getInterpreterSelection();
					if (selectionConsole.equals("R")) {
						if (cmdError == false) {
							String inhalt = text.getText();

							ConsolePageParticipant.pipeInputToConsole(inhalt, true, true);
							System.out.println(inhalt);
							/* Add text to history! */
							history();
							text.setText("");

						} else {
							Bio7Dialog.message("Parser error!\n\nPlease enter valid R commands!");
						}
					} else {
						Bio7Dialog.message(com.eco.bio7.rcp.AutoStart.NOT_RUNNING_R);
					}
				}
			}

		});
		loadButton = new Button(parent, SWT.NONE);
		GridData gd_loadButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_loadButton.heightHint = 40;
		loadButton.setLayoutData(gd_loadButton);
		loadButton.setToolTipText("Import Data to R/Load R History");
		loadButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				IDocument doc = new Document();
				OpenFileCreateSourceTemplate ofct = new OpenFileCreateSourceTemplate(doc, 0, doc.getLength());
				// a = t.substring(0, text.getCaretPosition());
				// String b = t.substring(text.getCaretPosition(), t.length());
				text.insert(doc.get());
				if (ofct.getExtension() != null) {
					if (ofct.getExtension().equals("*.Rhistory")) {
						loadScript(ofct.getFilePath());
						System.out.println("Loaded R-Shell history");
					}
				}
			}
		});
		loadButton.setText("Load");
		saveButton = new Button(parent, SWT.NONE);
		GridData gd_saveButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_saveButton.heightHint = 40;
		saveButton.setLayoutData(gd_saveButton);
		saveButton.setToolTipText("Export R Data/Save R History");
		saveButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				IDocument doc = new Document();
				String ssel[] = getListShell().getSelection();
				String sel;
				if (ssel.length > 0) {
					sel = ssel[0];
				} else {
					sel = null;
				}
				SaveFileCreateSourceTemplate sfcst = new SaveFileCreateSourceTemplate(doc, 0, doc.getLength(), sel);
				text.insert(doc.get());
				if (sfcst.getExtension() != null) {
					if (sfcst.getExtension().equals("*.Rhistory")) {
						saveScript(sfcst.getFilePath());
						System.out.println("Saved R-Shell history");
					}
				}
			}
		});
		saveButton.setText("Save");

		final Button rhelpButton = new Button(parent, SWT.NONE);
		GridData gd_rhelpButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_rhelpButton.heightHint = 40;
		rhelpButton.setLayoutData(gd_rhelpButton);
		rhelpButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {

				if (RTools.isAliveDialog()) {
					if (RState.isBusy() == false) {
						RState.setBusy(true);
						Job job = new Job("Html help") {
							@Override
							protected IStatus run(IProgressMonitor monitor) {
								monitor.beginTask("Help ...", IProgressMonitor.UNKNOWN);

								try {
									RBridge.getBackend()
											.eval("try(help.start(remote=paste(\"file://\", R.home(), sep=\"\")))");

								} catch (RException e1) {

									e1.printStackTrace();
								}

								monitor.done();
								return Status.OK_STATUS;
							}

						};
						job.addJobChangeListener(new JobChangeAdapter() {
							public void done(IJobChangeEvent event) {
								if (event.getResult().isOK()) {

									RState.setBusy(false);
								} else {

									RState.setBusy(false);
								}
							}
						});
						// job.setSystem(true);
						job.schedule();
					} else {
						Bio7Dialog.message("R is busy!");
					}
				}

			}
		});
		rhelpButton.setText("R Doc");

		Button helpButton = new Button(parent, SWT.NONE);
		GridData gd_helpButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_helpButton.heightHint = 40;
		gd_helpButton.widthHint = 51;
		helpButton.setLayoutData(gd_helpButton);
		helpButton.addSelectionListener(new SelectionAdapter() {

			public void widgetSelected(SelectionEvent e) {

				htmlHelpText = null;
				if (RTools.isAliveDialog()) {
					if (RState.isBusy() == false) {
						RState.setBusy(true);
						Job job = new Job("Html help") {
							private String cssPath;

							@Override
							protected IStatus run(IProgressMonitor monitor) {
								monitor.beginTask("Help ...", IProgressMonitor.UNKNOWN);

								RBackend c = RBridge.getBackend();

								Display display = PlatformUI.getWorkbench().getDisplay();

								display.syncExec(new Runnable() {

									public void run() {
										String selText = text.getSelectionText();
										if (selText.isEmpty()) {
											htmlHelpText = text.getText();

											if (htmlHelpText.isEmpty()) {

												htmlHelpText = null;
											}
										} else {
											htmlHelpText = selText;
										}

									}
								});
								if (htmlHelpText != null) {

									String out = null;
									try {
										c.eval("try(.bio7TempHtmlHelpFile <- paste(tempfile(), \".html\", sep=\"\"))")
												.toString();
									} catch (RException e2) {
										// TODO Auto-generated catch block
										e2.printStackTrace();
									}
									/* The CSS of the theme (a custom theme or the dark theme) for the R HTML help file! */
									String themeCss = com.eco.bio7.util.HtmlTheme.getCssPath();
									if (themeCss != null) {
										cssPath = themeCss;
										// String css = Util.fileToString(path);
										try {
											c.assign(".pathcss", cssPath);
										} catch (RException e) {
											// TODO Auto-generated catch block
											e.printStackTrace();
										}
										try {
											c.eval("try(tools::Rd2HTML(utils:::.getHelpFile(?" + htmlHelpText
													+ "),.bio7TempHtmlHelpFile,package=\"tools\", stages=c(\"install\", \"render\"),stylesheet = .pathcss))");
										} catch (RException e) {
											// TODO Auto-generated catch block
											e.printStackTrace();
										}

									}

									else {

										try {
											c.eval("try(tools::Rd2HTML(utils:::.getHelpFile(?" + htmlHelpText
													+ "),.bio7TempHtmlHelpFile,package=\"tools\", stages=c(\"install\", \"render\")))");
										} catch (RException e) {
											// TODO Auto-generated catch block
											e.printStackTrace();
										}

									}
									try {
										try {
											out = (String) c.eval("try(.bio7TempHtmlHelpFile)").firstString();
										} catch (RException e) {
											// TODO Auto-generated catch block
											e.printStackTrace();
										}
									} catch (RTypeException e) {

										e.printStackTrace();
									}

									String pattern = "file:///" + out;
									url = pattern.replace("\\", "/");

									url = pattern.replace("\\", "/");

									//Work.openView("com.eco.bio7.browser.Browser");
									display.syncExec(new Runnable() {

										public void run() {
											BrowserUtil.setLocation(url);
										}
									});

								}

								monitor.done();
								return Status.OK_STATUS;
							}

						};
						job.addJobChangeListener(new JobChangeAdapter() {
							public void done(IJobChangeEvent event) {
								if (event.getResult().isOK()) {

									RState.setBusy(false);
								} else {

									RState.setBusy(false);
								}
							}
						});
						// job.setSystem(true);
						job.schedule();
					} else {
						Bio7Dialog.message("R is busy!");
					}
				}

			}
		});
		helpButton.setText("?");

		Button btnNewButton = new Button(parent, SWT.NONE);
		GridData gd_btnNewButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_btnNewButton.heightHint = 40;
		gd_btnNewButton.widthHint = 86;
		btnNewButton.setLayoutData(gd_btnNewButton);
		btnNewButton.addSelectionListener(new SelectionAdapter() {
			@Override
			public void widgetSelected(SelectionEvent e) {
				/* Break the evaluate line selection action! */
				ExecuteRTextSelection lineSelection = ExecuteRTextSelection.getInstance();
				lineSelection.stopEvaluation();

				String interpreterSelection = ConsolePageParticipant.getInterpreterSelection();
				Process RProcess = ConsolePageParticipant.getConsolePageParticipantInstance().getRProcess();
				/* Embedded R: interrupt the evaluation in the process of Bio7 */
				if (RProcess == null && com.eco.bio7.rbridge.backend.Backends.isEmbeddedRunning()) {
					com.eco.bio7.rbridge.backend.EmbeddedR.interrupt();
					return;
				}
				if (Bio7Dialog.getOS().equals("Windows")) {
					Bundle bundle = Platform.getBundle("com.eco.bio7.os");

					URL locationUrl = FileLocator.find(bundle, new Path("/"), null);
					URL fileUrl = null;
					try {
						fileUrl = FileLocator.toFileURL(locationUrl);
					} catch (IOException e2) {

						e2.printStackTrace();
					}
					File fi = new File(fileUrl.getPath());
					String pathBundle = null;

					pathBundle = fi.toString() + "/win/64";

					if (interpreterSelection.equals("R")) {
						try {

							Process p = Runtime.getRuntime()
									.exec(pathBundle + "/SendSignalCtrlC.exe " + RProcess.pid());

						} catch (IOException ex) {
							ex.printStackTrace();
						}

					}
				} else {
					if (interpreterSelection.equals("R")) {
						try {
							Process p = Runtime.getRuntime().exec("kill -INT " + RProcess.pid());

						} catch (IOException ex) {
							ex.printStackTrace();
						}
						// System.out.println(rPid.getPidUnix(RProcess));
					}

				}

			}
		});

		btnNewButton.setToolTipText("Interrupt R execution");
		Image btnNewButtonImage = Bio7Plugin.getImageDescriptor("/icons/views/deleteaction.svg").createImage();
		btnNewButton.setImage(btnNewButtonImage);
		btnNewButton.addDisposeListener(e -> btnNewButtonImage.dispose()); // the icon with the button

		/*
		 * fd_composite_1.top = new FormAttachment(0, 10); fd_composite_1.left = new
		 * FormAttachment(0, 5); fd_composite_1.right = new FormAttachment(100, -5);
		 */
		/*
		 * tab.setTabHeight(22); tab.addSelectionListener(new SelectionListener() {
		 * public void itemClosed(CTabFolderEvent event) {
		 * 
		 * }
		 * 
		 * public void widgetDefaultSelected(SelectionEvent e) {
		 * 
		 * }
		 * 
		 * public void widgetSelected(SelectionEvent e) {
		 * 
		 * } });
		 * 
		 * final CTabItem objectsTabItem = new CTabItem(tab, SWT.NONE);
		 * objectsTabItem.setText("Objects");
		 * 
		 * tab.setSelection(objectsTabItem);
		 */
		// tab.setControl(composite);

		Label separator = new Label(parent, SWT.HORIZONTAL | SWT.SEPARATOR);
		GridData gd_label = new GridData(SWT.FILL, SWT.FILL, true, false, 6, 1);

		separator.setLayoutData(gd_label);
		objectsButton = new Button(parent, SWT.NONE);
		GridData gd_objectsButton = new GridData(SWT.FILL, SWT.CENTER, true, false, 1, 1);
		gd_objectsButton.heightHint = 40;
		objectsButton.setLayoutData(gd_objectsButton);
		objectsButton.setToolTipText("List the current R workspace objects (command 'ls')");
		objectsButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					displayRObjectsInternal();

					// createAttachedPackageTree();
				}

			}
		});
		objectsButton.setText("List");

		removeButton = new Button(parent, SWT.NONE);
		GridData gd_removeButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_removeButton.heightHint = 40;
		removeButton.setLayoutData(gd_removeButton);
		removeButton.setToolTipText("Remove selected variables from the workspace");
		removeButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				removeSelectedVars();
				displayRObjects();
			}
		});
		removeButton.setText("Del");
		/*
		 * loadButton_1 = new Button(composite, SWT.NONE); GridData gd_loadButton_1 =
		 * new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		 * gd_loadButton_1.heightHint = 40; loadButton_1.setLayoutData(gd_loadButton_1);
		 * loadButton_1.
		 * setToolTipText("Saves the current workspace to \nthe temporary location");
		 * loadButton_1.addSelectionListener(new SelectionAdapter() { public void
		 * widgetSelected(final SelectionEvent e) { if (RTools.isAliveDialog()) {
		 * fastSaveRWorkspace(); } }
		 * 
		 * }); loadButton_1.setImage(Bio7Plugin.getImageDescriptor(
		 * "/icons/views/savefile.svg").createImage());
		 */

		gcButton = new Button(parent, SWT.NONE);
		GridData gd_gcButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_gcButton.heightHint = 40;
		gcButton.setLayoutData(gd_gcButton);
		gcButton.setToolTipText("Causes a garbage collection to take place");
		gcButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					if (RState.isBusy() == false) {

						RTools.printJob("gc()");

					} else {
						Bio7Dialog.message("R is busy!");
					}
				}

			}
		});
		gcButton.setText("Gc");
		/*
		 * plotTabItem = new CTabItem(tab, SWT.NONE); plotTabItem.setText("Plot Data");
		 */
		// new RPlot(tab, SWT.NONE, plotTabItem);

		xButton = new Button(parent, SWT.NONE);
		GridData gd_xButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_xButton.heightHint = 40;
		xButton.setLayoutData(gd_xButton);
		xButton.setToolTipText("Clear the text field");
		xButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				textConsole.setText("");
			}
		});
		xButton.setText("Clear");
		fontButton = new Button(parent, SWT.NONE);
		GridData gd_fontButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_fontButton.heightHint = 40;
		fontButton.setLayoutData(gd_fontButton);
		fontButton.setToolTipText("Changes the fonts for the list and \nthe results view.\nChanges are stored");
		fontButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();

				FontData defaultFont = PreferenceConverter.getFontData(store, "RShellFonts");
				com.eco.bio7.util.ThemedFontDialog fd = new com.eco.bio7.util.ThemedFontDialog(new Shell(), SWT.NONE);
				fd.setText("Select Font");
				fd.setRGB(new RGB(0, 0, 0));

				fd.setFontData(defaultFont);
				FontData newFont = fd.open();
				if (newFont == null)
					return;
				Font oldFont = shellFont;
				
				Font font = new Font(Util.getDisplay(), newFont);
				shellFont = font;
				text.setFont(font);
				Util.updateTextHeight(text, font, parent);
				text.updateHeight();
				textConsole.setFont(font);
				listShell.setFont(font);
				if (oldFont != null && !oldFont.isDisposed()) {
					oldFont.dispose();

				}
				Color color = new Color(Util.getDisplay(), fd.getRGB());
				textConsole.setForeground(color);
				listShell.setForeground(color);
				PreferenceConverter.setValue(store, "RShellFonts", newFont);

			}
		});
		fontButton.setText("Font");

		iButton = new Button(parent, SWT.NONE);
		GridData gd_iButton = new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1);
		gd_iButton.heightHint = 40;
		iButton.setLayoutData(gd_iButton);
		Image iButtonImage = Bio7Plugin.getImageDescriptor("/icons/views/helpaction.svg").createImage();
		iButton.setImage(iButtonImage);
		iButton.addDisposeListener(e -> iButtonImage.dispose()); // the icon with the button
		iButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {

				if (ApplicationWorkbenchWindowAdvisor.getOS().equals("Mac")) {
					textConsole.setText("Expression textfield:\n\n"
							+ "STRG + SPACE (Change in pref.!) = Open code completion!\n"
							+ "ESC =  Close code completion!\n" + "UP ARROW =  Open history!\n" + "SHIFT + RETURN = New line (a block of several lines)!\n" + "CTRL + R = Search the history!\n"
							+ "CMD + ALT + SHIFT + I = Transfer history to opened R editor!\n"
							+ "CMD + ALT + SHIFT + R = Refresh code completion!\n"
							+ "CMD + ALT + SHIFT + O = Open file and create load file template!\n"
							+ "CMD + ALT + SHIFT + S = Save file and create save file template!\n"
							+ "CMD + ALT + SHIFT + B = Create assign operator ('<-')!\n"
							+ "CMD + ALT + SHIFT + N = Create pipe operator ('%>%')!\n"
							+ "Key + Mouse Click (before bracket) - select matching brackets!\n\n"
							+ "Objects panel (left):\n\n"
							+ "Selection + 'C' key = Concatenate selected variables in Expression textfield!\n"
							+ "Selection + 'A' key = Comma seperate selected variables in Expression textfield!\n"
							+ "Right-Click = Menu\n"
							+ "Select variable(s) = To show, summarize, plot, transfer and convert data!\n\n"
							+ "R Snippets:\n\n" + "Double-Click = Add template to the R-Shell textfield!\n"
							+ "Double-Right-Click = Add template to the R editor!\n"

					);

				} else {
					textConsole.setText("Expression textfield:\n\n"
							+ "STRG + SPACE (Change in pref.!) = Open code completion!\n"
							+ "ESC =  Close code completion!\n" + "UP ARROW =  Open history!\n" + "SHIFT + RETURN = New line (a block of several lines)!\n" + "CTRL + R = Search the history!\n"
							+ "STRG + SHIFT + I = Transfer history to opened R editor!\n"
							+ "STRG + ALT + R = Refresh code completion!\n"
							+ "STRG + SHIFT + ALT + O = Open file and create load file template!\n"
							+ "STRG + SHIFT + ALT + S = Save file and create save file template!\n"
							+ "SHIFT + ALT + - = Create assign operator ('<-')!\n"
							+ "SHIFT + ALT + N = Create pipe operator ('%>%')!\n"
							+ "Key + Mouse Click (before bracket) - select matching brackets!\n\n"
							+ "Objects panel (left):\n\n"
							+ "Selection + 'C' key = Concatenate selected variables in Expression textfield!\n"
							+ "Selection + 'A' key = Comma seperate selected variables in Expression textfield!\n"
							+ "Right-Click = Menu\n"
							+ "Select variable(s) = To show, summarize, plot, transfer and convert data!\n\n"
							+ "R Snippets:\n\n" + "Double-Click = Add template to the R-Shell textfield!\n"
							+ "Double-Right-Click = Add template to the R editor!\n"

					);
				}

			}
		});
		sashForm = new SashForm(parent, SWT.NONE);
		sashForm.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 7, 1));

		SashForm sashForm_1 = new SashForm(sashForm, SWT.VERTICAL);

		listShell = new List(sashForm_1, SWT.V_SCROLL | SWT.MULTI | SWT.H_SCROLL | SWT.BORDER);
		listShell.addKeyListener(new KeyAdapter() {
			@Override
			public void keyPressed(KeyEvent e) {
				// System.out.println(e.keyCode);
				StringBuffer sb = new StringBuffer();
				if (e.keyCode == 99) {// 'c'
					addChars(sb, "+");
				} else if (e.keyCode == 97) {// 'a'
					addChars(sb, ",");
				}

			}

			private void addChars(StringBuffer sb, String c) {
				String[] sels = listShell.getSelection();
				for (int i = 0; i < sels.length; i++) {

					if (i < (sels.length - 1)) {
						sb.append(sels[i] + c);
					} else {
						sb.append(sels[i]);
					}

				}

				String t = text.getText();
				String a = t.substring(0, text.getCaretPosition());
				String b = t.substring(text.getCaretPosition(), t.length());
				text.setText(a + sb.toString() + b);
				sb = null;
			}
		});
		listShell.addMouseListener(new MouseAdapter() {
			public void mouseDoubleClick(final MouseEvent e) {
				/*
				 * if (RState.isBusy() == false) { boolean[] bolExists = null; String selected =
				 * list_8.getItem(list_8.getSelectionIndex());
				 * 
				 * if (e.button != 3) { if (RTools.isAliveDialog()) { RBackend c =
				 * RBridge.getBackend();
				 * 
				 * try { RValue bolDataExists = c.eval("exists(\"" + selected
				 * + "\")"); bolExists = bolDataExists.booleans(); } catch (RException e2) {
				 * 
				 * e2.printStackTrace(); }
				 * 
				 * if (bolExists[0]) {
				 * 
				 * RTools.printJob("" + selected + ""); } else {
				 * Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n" +
				 * "Please refresh the list!"); }
				 * 
				 * }
				 * 
				 * } else {
				 * 
				 * if (RTools.isAliveDialog()) { RBackend c = RBridge.getBackend();
				 * 
				 * try { RValue bolDataExists = c.eval("exists(\"" + selected
				 * + "\")"); bolExists = bolDataExists.booleans(); } catch (RException e2) {
				 * 
				 * e2.printStackTrace(); }
				 * 
				 * if (bolExists[0]) {
				 * 
				 * RTools.printJob("summary(" + selected + ")"); } else {
				 * Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n" +
				 * "Please refresh the list!"); }
				 * 
				 * }
				 * 
				 * } } else { Bio7Dialog.message("R is busy!"); }
				 */
			}
		});
		listShell.addSelectionListener(new SelectionAdapter() {
			private boolean[] bolExists;

			public void widgetSelected(final SelectionEvent e) {
				if (RState.isBusy() == false) {
					/* This avoids a deadlock under MacOSX! */
					int in = listShell.getSelectionIndex();
					if (in >= 0) {
						String selected = listShell.getItem(listShell.getSelectionIndex());
						RBackend c = RBridge.getBackend();
						if (RTools.isAliveDialog()) {

							try {
								RValue bolDataExists = c.eval("try(exists(\"" + selected + "\"))");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								String type = null;
								String cl = null;
								String[] size = null;
								String sizeList = null;
								StringBuffer buf = new StringBuffer();
								boolean[] bolRaw = null;
								buf.append("(");
								try {

									cl = c.eval("class(" + selected + ")").firstString();
									type = c.eval("typeof(" + selected + ")").firstString();

									RValue bolRawExists = c.eval("is.null(dim(" + selected + "))");
									bolRaw = bolRawExists.booleans();
									if (bolRaw[0]) {
										sizeList = c.eval("length(" + selected + ")").firstString();
									} else {

										size = c.eval("dim(" + selected + ")").strings();
										for (int i = 0; i < size.length; i++) {
											if (i < size.length - 1) {
												buf.append(size[i] + ":");
											} else {
												buf.append(size[i]);
											}
										}
									}
									buf.append(")");
									if (bolRaw != null && bolRaw[0] == true) {
										textConsole.setText("Object description:\n\n" + "type    = " + type + "\n"
												+ "class   = " + cl + "\n" + "size     = " + sizeList);
									} else {
										textConsole.setText("Object description:\n\n" + "type    = " + type + "\n"
												+ "class   = " + cl + "\n" + "dim     = " + buf.toString());

									}
									// "{length("+selected+")}else
									// {dim("+selected+")}").strings();
								} catch (RTypeException e1) {
									// TODO Auto-generated catch block
									textConsole.setText("Data class and type can't be displayed!");
									// e1.printStackTrace();
								} catch (RException e1) {
									// TODO Auto-generated catch block
									textConsole.setText("Data class and type can't be displayed!");
									// e1.printStackTrace();
								}

								buf = null;
							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}

							for (int i = 0; i < types.length; i++) {

							}
							/* Transfer selected names to the R workspace! */
							try {
								c.assign(".r_shell_vars", listShell.getSelection());
							} catch (RException e1) {
								// TODO Auto-generated catch block
								e1.printStackTrace();
							}
						}
					}
				}

				else {
					Bio7Dialog.message("R is busy!");

				}
			}
		});
		final DragSource source = new DragSource(listShell, operations);
		source.setTransfer(types);
		source.addDragListener(new DragSourceListener() {
			public void dragStart(DragSourceEvent event) {
				if (listShell.getItemCount() > 0) {
					if (listShell.getSelectionIndex() >= 0) {

						if (listShell.getItem(listShell.getSelectionIndex()).length() != 0) {
							event.doit = true;
						} else {
							event.doit = false;
						}

					} else {
						event.doit = false;
					}
				}
			}

			public void dragSetData(DragSourceEvent event) {
				if (listShell.getItemCount() > 0) {
					event.data = listShell.getItem(listShell.getSelectionIndex());
				} else {
					event.data = " ";
				}
			}

			public void dragFinished(DragSourceEvent event) {
				if (event.detail == DND.DROP_MOVE) {

				}

			}
		});

		menu = new Menu(listShell);
		menu.addMenuListener(new MenuListener() {

			public void menuHidden(MenuEvent e) {

			}

			@Override
			public void menuShown(MenuEvent e) {
				MenuItem[] menuItems = menu.getItems();
				// Only delete the extra script menu items!
				for (int i = fixedMenuItems; i < menuItems.length; i++) {
					if (menuItems[i] != null) {
						menuItems[i].dispose();
					}
				}
				/* Here we create the submenus with actions for the scripts recursively! */
				menuStack = new Stack<Menu>();
				menuStack.push(menu);
				String loc = store.getString(PreferenceConstants.D_RSHELL_SCRIPTS);
				createSubMenus(loc);
				/* The heading of the scripts (a gray, not selectable item) */
				if (menu.getItemCount() > fixedMenuItems) {
					MenuItem heading = new MenuItem(menu, SWT.PUSH, fixedMenuItems);
					heading.setText("Scripts");
					heading.setEnabled(false);
				}

			}
		});
		listShell.setMenu(menu);

		final MenuItem newItemMenuItem_20 = new MenuItem(menu, SWT.NONE);
		newItemMenuItem_20.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RState.isBusy() == false) {
					boolean[] bolExists = null;
					int selIndex = listShell.getSelectionIndex();
					if (selIndex != -1) {
						String selected = listShell.getItem(selIndex);

						if (RTools.isAliveDialog()) {
							RBackend c = RBridge.getBackend();

							try {
								RValue bolDataExists = c.eval("exists(\"" + selected + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								RTools.printJob("" + selected + "");
								System.out.println();
							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						}
					}

				} else {
					Bio7Dialog.message("R is busy!");
				}

			}
		});
		newItemMenuItem_20.setText("Show");

		final MenuItem newItemMenuItem = new MenuItem(menu, SWT.NONE);
		newItemMenuItem.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					RBackend c = RBridge.getBackend();

					if (RState.isBusy() == false) {
						boolean[] bolExists = null;
						int selIndex = listShell.getSelectionIndex();
						if (selIndex != -1) {
							String selected = listShell.getItem(selIndex);
							try {
								RValue bolDataExists = c.eval("exists(\"" + selected + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								RTools.printJob("summary(" + selected + ")");
								System.out.println();
							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						}
					}
				} else {
					Bio7Dialog.message("R is busy!");

				}

			}
		});
		newItemMenuItem.setText("Summary");

		final MenuItem newItemMenuItem_8 = new MenuItem(menu, SWT.CASCADE);
		newItemMenuItem_8.setText("Filter");
		final Menu menu_81 = new Menu(newItemMenuItem_8);
		newItemMenuItem_8.setMenu(menu_81);

		final MenuItem newItemMenuItem_11 = new MenuItem(menu_81, SWT.NONE);
		newItemMenuItem_11.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				RValue x = null;
				listShell.removeAll();

				if (RTools.isAliveDialog()) {
					if (RState.isBusy() == false) {
						String[] v = null;
						// List all variables in the R workspace!

						try {

							RBackend con = RBridge.getBackend();

							con.eval(".bio7TempVarEnvironment <- new.env()");

							con.eval(
									".bio7TempVarEnvironment$workspVar<-NULL;try(for(i in 1:length(ls())){if(is.matrix(get(ls()[i]))==TRUE){.bio7TempVarEnvironment$workspVar<-append(.bio7TempVarEnvironment$workspVar,ls()[i])}})");
							x = RBridge.getBackend().eval(".bio7TempVarEnvironment$workspVar");
							if (x.isNull() == false) {
								try {
									v = x.strings();
								} catch (RTypeException e1) {

									e1.printStackTrace();
								}
							}
							con.eval("try(rm(workspVar,envir=.bio7TempVarEnvironment))");
						} catch (RException e1) {

							e1.printStackTrace();
						}
						if (v != null) {
							for (int i = 0; i < v.length; i++) {

								listShell.add(v[i]);

							}
						}
					} else {
						Bio7Dialog.message("R is busy!");

					}

				}

			}
		});
		newItemMenuItem_11.setText("Matrices");

		final MenuItem newItemMenuItem_10 = new MenuItem(menu_81, SWT.NONE);
		newItemMenuItem_10.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				RValue x = null;
				listShell.removeAll();

				if (RTools.isAliveDialog()) {
					if (RState.isBusy() == false) {
						String[] v = null;
						// List all variables in the R workspace!

						try {
							RBackend con = RBridge.getBackend();

							con.eval(".bio7TempVarEnvironment <- new.env()");
							con.eval(
									".bio7TempVarEnvironment$workspVar<-NULL;try(for(i in 1:length(ls())){if(is.vector(get(ls()[i]))==TRUE){.bio7TempVarEnvironment$workspVar<-append(.bio7TempVarEnvironment$workspVar,ls()[i])}})");
							x = RBridge.getBackend().eval(".bio7TempVarEnvironment$workspVar");
							if (x.isNull() == false) {
								try {
									v = x.strings();
								} catch (RTypeException e1) {

									e1.printStackTrace();
								}
							}
							con.eval("try(rm(workspVar,envir=.bio7TempVarEnvironment))");
						} catch (RException e1) {

							e1.printStackTrace();
						}
						if (v != null) {
							for (int i = 0; i < v.length; i++) {
								if (v[i].equals(".varWorkspaceType") == false) {
									listShell.add(v[i]);
								}

							}
						}
					} else {
						Bio7Dialog.message("R is busy!");

					}

				}

			}
		});
		newItemMenuItem_10.setText("Vectors");

		final MenuItem newItemMenuItem_9 = new MenuItem(menu_81, SWT.NONE);
		newItemMenuItem_9.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				RValue x = null;
				listShell.removeAll();

				if (RTools.isAliveDialog()) {
					if (RState.isBusy() == false) {
						String[] v = null;
						// List all variables in the R workspace!

						try {
							RBackend con = RBridge.getBackend();

							con.eval(".bio7TempVarEnvironment <- new.env()");
							con.eval(
									".bio7TempVarEnvironment$workspVar<-NULL;try(for(i in 1:length(ls())){if(is.function(get(ls()[i]))==TRUE){.bio7TempVarEnvironment$workspVar<-append(.bio7TempVarEnvironment$workspVar,ls()[i])}})");
							x = RBridge.getBackend().eval(".bio7TempVarEnvironment$workspVar");
							if (x.isNull() == false) {
								try {
									v = x.strings();
								} catch (RTypeException e1) {

									e1.printStackTrace();
								}
							}
							con.eval("try(rm(workspVar,envir=.bio7TempVarEnvironment))");
						} catch (RException e1) {

							e1.printStackTrace();
						}
						if (v != null) {
							for (int i = 0; i < v.length; i++) {

								listShell.add(v[i]);

							}
						}
					} else {
						Bio7Dialog.message("R is busy!");

					}

				}

			}
		});
		newItemMenuItem_9.setText("Functions");

		final MenuItem newItemMenuItem_12 = new MenuItem(menu_81, SWT.NONE);
		newItemMenuItem_12.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				RValue x = null;
				listShell.removeAll();

				if (RTools.isAliveDialog()) {
					if (RState.isBusy() == false) {
						String[] v = null;
						// List all variables in the R workspace!

						try {
							RBackend con = RBridge.getBackend();

							con.eval(".bio7TempVarEnvironment <- new.env()");
							con.eval(
									".bio7TempVarEnvironment$workspVar<-NULL;try(for(i in 1:length(ls())){if(is.factor(get(ls()[i]))==TRUE){.bio7TempVarEnvironment$workspVar<-append(.bio7TempVarEnvironment$workspVar,ls()[i])}})");
							x = RBridge.getBackend().eval(".bio7TempVarEnvironment$workspVar");
							if (x.isNull() == false) {
								try {
									v = x.strings();
								} catch (RTypeException e1) {

									e1.printStackTrace();
								}
							}
							con.eval("try(rm(workspVar,envir=.bio7TempVarEnvironment))");
						} catch (RException e1) {

							e1.printStackTrace();
						}
						if (v != null) {
							for (int i = 0; i < v.length; i++) {

								listShell.add(v[i]);

							}
						}
					} else {
						Bio7Dialog.message("R is busy!");

					}

				}

			}
		});
		newItemMenuItem_12.setText("Factor");

		final MenuItem newItemMenuItem_4 = new MenuItem(menu_81, SWT.NONE);
		newItemMenuItem_4.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				RValue x = null;
				listShell.removeAll();

				if (RTools.isAliveDialog()) {
					if (RState.isBusy() == false) {
						String[] v = null;
						// List all variables in the R workspace!

						try {
							RBackend con = RBridge.getBackend();

							con.eval(".bio7TempVarEnvironment <- new.env()");
							con.eval(
									".bio7TempVarEnvironment$workspVar<-NULL;try(for(i in 1:length(ls())){if(is.data.frame(get(ls()[i]))==TRUE){.bio7TempVarEnvironment$workspVar<-append(.bio7TempVarEnvironment$workspVar,ls()[i])}})");
							x = RBridge.getBackend().eval(".bio7TempVarEnvironment$workspVar");
							if (x.isNull() == false) {
								try {
									v = x.strings();
								} catch (RTypeException e1) {

									e1.printStackTrace();
								}
							}
							con.eval("try(rm(workspVar,envir=.bio7TempVarEnvironment))");
						} catch (RException e1) {

							e1.printStackTrace();
						}
						if (v != null) {
							for (int i = 0; i < v.length; i++) {

								listShell.add(v[i]);

							}
						}
					} else {
						Bio7Dialog.message("R is busy!");

					}

				}

			}
		});
		newItemMenuItem_4.setText("Dataframes");

		final MenuItem newSubmenuMenuItem = new MenuItem(menu, SWT.CASCADE);
		newSubmenuMenuItem.setText("Convert");

		final Menu menu_1 = new Menu(newSubmenuMenuItem);
		newSubmenuMenuItem.setMenu(menu_1);

		final MenuItem newItemMenuItem_1 = new MenuItem(menu_1, SWT.NONE);
		newItemMenuItem_1.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					RBackend c = RBridge.getBackend();

					if (RState.isBusy() == false) {
						boolean[] bolExists = null;

						String[] selected = listShell.getSelection();
						if (selected.length == 1) {

							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To dataframe",
										"Create a name for the dataframe!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									RTools.printJob("" + input + "<-as.data.frame(" + selected[0] + ")");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						} else if (selected.length > 1) {
							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To dataframe",
										"Create a name for the dataframe!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									try {
										c.eval("" + input + "<-data.frame(" + selected[0] + ")");
									} catch (RException e1) {

										e1.printStackTrace();
									}
									for (int i = 1; i < selected.length; i++) {
										try {
											c.eval("" + input + "<-cbind(" + input + "," + selected[i] + ")");
										} catch (RException e1) {

											e1.printStackTrace();
										}
									}
									RTools.printJob("" + input + "");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}

						}
					} else {
						Bio7Dialog.message("R is busy!");

					}
				}
			}
		});
		newItemMenuItem_1.setText("To Dataframe");

		final MenuItem newItemMenuItem_2 = new MenuItem(menu_1, SWT.NONE);
		newItemMenuItem_2.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					RBackend c = RBridge.getBackend();

					if (RState.isBusy() == false) {
						boolean[] bolExists = null;

						String[] selected = listShell.getSelection();
						if (selected.length == 1) {

							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To Matrix",
										"Create a name for the matrix!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									RTools.printJob("" + input + "<-as.matrix(" + selected[0] + ")");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						} else if (selected.length > 1) {
							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To Matrix",
										"Create a name for the matrix!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									try {
										c.eval("" + input + "<-NULL");
										c.eval("" + input + "<-cbind(" + input + "," + selected[0] + ")");
									} catch (RException e1) {

										e1.printStackTrace();
									}
									for (int i = 1; i < selected.length; i++) {
										try {
											c.eval("" + input + "<-cbind(" + input + "," + selected[i] + ")");
										} catch (RException e1) {

											e1.printStackTrace();
										}
									}
									RTools.printJob("" + input + "");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}

						}
					} else {
						Bio7Dialog.message("R is busy!");

					}
				}

			}
		});
		newItemMenuItem_2.setText("To Matrix");

		MenuItem mntmToList = new MenuItem(menu_1, SWT.NONE);
		mntmToList.addSelectionListener(new SelectionAdapter() {
			@Override
			public void widgetSelected(SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					RBackend c = RBridge.getBackend();

					if (RState.isBusy() == false) {
						boolean[] bolExists = null;

						String[] selected = listShell.getSelection();
						if (selected.length == 1) {

							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To list of objects",
										"Create a name for the List!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									try {
										c.eval("try(" + input + "<-list())");
										c.eval("try(" + input + "[[1]]<-" + selected[0] + ")");
									} catch (RException e1) {

										e1.printStackTrace();
									}

									RTools.printJob("" + input + "");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						} else if (selected.length > 1) {
							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To list",
										"Create a name for the list!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									try {
										c.eval("try(" + input + "<-list())");
									} catch (RException e1) {

										e1.printStackTrace();
									}
									for (int i = 0; i < selected.length; i++) {
										try {
											c.eval("try(" + input + "[[" + (i + 1) + "]]<-" + selected[i] + ")");
										} catch (RException e1) {

											e1.printStackTrace();
										}
									}
									RTools.printJob("" + input + "");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}

						}
					} else {
						Bio7Dialog.message("R is busy!");

					}
				}

			}
		});
		mntmToList.setText("To List of Objects");

		final MenuItem newItemMenuItem_3 = new MenuItem(menu_1, SWT.NONE);
		newItemMenuItem_3.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					RBackend c = RBridge.getBackend();

					if (RState.isBusy() == false) {
						boolean[] bolExists = null;

						String[] selected = listShell.getSelection();
						if (selected.length == 1) {

							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To Vector",
										"Create a name for the vector!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									RTools.printJob("" + input + "<-as.vector(" + selected[0] + ")");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						} else {
							Bio7Dialog.message("Please select only one Variable!");
						}
					} else {
						Bio7Dialog.message("R is busy!");

					}
				}
			}
		});
		newItemMenuItem_3.setText("To Vector");

		final MenuItem newItemMenuItem_19 = new MenuItem(menu_1, SWT.NONE);
		newItemMenuItem_19.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					RBackend c = RBridge.getBackend();

					if (RState.isBusy() == false) {
						boolean[] bolExists = null;

						String[] selected = listShell.getSelection();
						if (selected.length == 1) {

							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To Vector",
										"Create a name for the vector!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									RTools.printJob("" + input + "<-as.numeric(" + selected[0] + ")");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						} else {

						}
					} else {
						Bio7Dialog.message("R is busy!");

					}
				}

			}
		});
		newItemMenuItem_19.setText("To Numeric");

		final MenuItem menuItem = new MenuItem(menu_1, SWT.NONE);
		menuItem.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					RBackend c = RBridge.getBackend();

					if (RState.isBusy() == false) {
						boolean[] bolExists = null;

						String[] selected = listShell.getSelection();
						if (selected.length == 1) {

							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To Factor",
										"Create a name for the factor!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									RTools.printJob("" + input + "<-as.factor(" + selected[0] + ")");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						} else {

						}
					} else {
						Bio7Dialog.message("R is busy!");

					}
				}

			}
		});
		menuItem.setText("To Factor");

		final MenuItem newItemMenuItem_13 = new MenuItem(menu_1, SWT.NONE);
		newItemMenuItem_13.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTools.isAliveDialog()) {
					RBackend c = RBridge.getBackend();

					if (RState.isBusy() == false) {
						boolean[] bolExists = null;

						String[] selected = listShell.getSelection();
						if (selected.length == 1) {

							try {
								RValue bolDataExists = c.eval("exists(\"" + selected[0] + "\")");
								bolExists = bolDataExists.booleans();
							} catch (RException e2) {

								e2.printStackTrace();
							}

							if (bolExists[0]) {

								InputDialog inp = new InputDialog(Util.getShell(), "To Character",
										"Create a name for the character!", selected[0], null);

								if (inp.open() == Dialog.OK) {
									String input = inp.getValue();
									RTools.printJob("" + input + "<-as.character(" + selected[0] + ")");
								}

							} else {
								Bio7Dialog.message("Data not existent in\n" + "the current workspace.\n"
										+ "Please refresh the list!");
							}
						} else {

						}
					} else {
						Bio7Dialog.message("R is busy!");

					}
				}

			}
		});
		newItemMenuItem_13.setText("To Character");

		/* Plots of the selected variables (several together), with attributes in a dialog */
		final MenuItem plotMenuItem = new MenuItem(menu, SWT.CASCADE);
		plotMenuItem.setText("Plot");
		final Menu plotMenu = new Menu(plotMenuItem);
		plotMenuItem.setMenu(plotMenu);
		for (String[] k : com.eco.bio7.plot.PlotOptions.KINDS) {
			MenuItem item = new MenuItem(plotMenu, SWT.PUSH);
			item.setText(k[1]);
			item.addListener(SWT.Selection, _ -> plotSelected(com.eco.bio7.plot.PlotOptions.last().withKind(k[0])));
		}
		new MenuItem(plotMenu, SWT.SEPARATOR);
		MenuItem plotOptions = new MenuItem(plotMenu, SWT.PUSH);
		plotOptions.setText("Plot with Options...");
		/* The plot view (R): the data of the workspace for the roles of the plot type, the options, the source */
		plotOptions.addListener(SWT.Selection, _ -> com.eco.bio7.plot.PlotView.open("R", new com.eco.bio7.plot.PlotView.Target() {
			public java.util.List<String> variables() {
				return plotWorkspaceVariables();
			}

			public void plot(com.eco.bio7.plot.PlotOptions o, com.eco.bio7.plot.PlotData d) {
				if (!RTools.isAliveDialog()) {
					return;
				}
				if (RState.isBusy()) {
					Bio7Dialog.message("R is busy!");
					return;
				}
				RTools.printJob(RShellPlots.code(d, o));
			}

			public String source(com.eco.bio7.plot.PlotOptions o, com.eco.bio7.plot.PlotData d) {
				return RShellPlots.code(d, o);
			}
		}, com.eco.bio7.plot.PlotData.of(java.util.List.of(listShell.getSelection()))));

		final MenuItem toPythonMenuItem = new MenuItem(menu, SWT.PUSH);
		toPythonMenuItem.setText("To Python");
		toPythonMenuItem.addListener(SWT.Selection, _ -> toPython(listShell.getSelection()));

		final MenuItem newSubmenuMenuItem_1 = new MenuItem(menu, SWT.CASCADE);
		newSubmenuMenuItem_1.setText("Transfer to Table");

		final Menu menu_2 = new Menu(newSubmenuMenuItem_1);
		newSubmenuMenuItem_1.setMenu(menu_2);

		final MenuItem newItemMenuItem_5 = new MenuItem(menu_2, SWT.NONE);
		newItemMenuItem_5.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTable.getInstance() != null) {
					if (RTools.isAliveDialog()) {
						List l = RShellView.getList_8();

						String[] name = l.getSelection();

						if (name.length >= 1) {
							try {
								isDataframe = (RValue) RBridge.getBackend()
										.eval("try(is.data.frame(" + name[0] + "))");

							} catch (RException e1) {

								e1.printStackTrace();
							}
							boolean[] bolE = isDataframe.booleans();

							if (bolE[0]) {
								if (RState.isBusy() == false) {
									RState.setBusy(true);
									TransferDataframeToGridJob job = new TransferDataframeToGridJob(true, name[0]);
									System.out.println("Transferred");

									job.addJobChangeListener(new JobChangeAdapter() {
										public void done(IJobChangeEvent event) {
											if (event.getResult().isOK()) {

												RState.setBusy(false);
											} else {

												RState.setBusy(false);
											}
										}
									});

									job.schedule();
								} else {
									Bio7Dialog.message("R is busy!");
								}

							} else {
								Bio7Dialog.message(
										"Selected variable can't be transferred.\nVariable must be a dataframe with head!");
							}

						}
					}
				} else {
					Bio7Dialog.message("No Grid view available!");
				}
			}
		});
		newItemMenuItem_5.setText("Dataframe with Head");

		final MenuItem newItemMenuItem_6 = new MenuItem(menu_2, SWT.NONE);
		newItemMenuItem_6.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTable.getInstance() != null) {
					if (RTools.isAliveDialog()) {
						List l = RShellView.getList_8();
						String[] name = l.getSelection();
						// for (int i = 0; i < name.length; i++) {
						if (name.length >= 1) {
							try {
								isDataframe = (RValue) RBridge.getBackend()
										.eval("try(is.data.frame(" + name[0] + "))");

							} catch (RException e1) {

								e1.printStackTrace();
							}
							boolean[] bolE = isDataframe.booleans();
							if (bolE[0]) {

								if (RState.isBusy() == false) {
									RState.setBusy(true);
									TransferDataframeToGridJob job = new TransferDataframeToGridJob(false, name[0]);

									job.addJobChangeListener(new JobChangeAdapter() {
										public void done(IJobChangeEvent event) {
											if (event.getResult().isOK()) {

												RState.setBusy(false);
											} else {

												RState.setBusy(false);
											}
										}
									});

									job.schedule();
								} else {
									Bio7Dialog.message("R is busy!");
								}

							} else {
								Bio7Dialog.message(
										"Selected variable can't be transferred.\nVariable must be a dataframe!");

							}
							// }
						}
					}
				} else {
					Bio7Dialog.message("No Grid view available!");
				}
			}
		});
		newItemMenuItem_6.setText("Dataframe");

		new MenuItem(menu_2, SWT.SEPARATOR);

		final MenuItem newItemMenuItem_7 = new MenuItem(menu_2, SWT.NONE);
		newItemMenuItem_7.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				if (RTable.getInstance() != null) {
					if (RTools.isAliveDialog()) {
						List l = RShellView.getList_8();
						String[] name = l.getSelection();
						if (name.length >= 1) {
							// for (int i = 0; i < name.length; i++) {
							try {
								isMatrix = RBridge.getBackend().eval("try(is.matrix(" + name[0] + "))");

							} catch (RException e1) {

								e1.printStackTrace();
							}
							boolean[] bolE = isMatrix.booleans();
							if (bolE[0]) {

								if (RState.isBusy() == false) {
									RState.setBusy(true);
									TransferMatrixToGridJob job = new TransferMatrixToGridJob(name[0]);

									job.addJobChangeListener(new JobChangeAdapter() {
										public void done(IJobChangeEvent event) {
											if (event.getResult().isOK()) {

												RState.setBusy(false);
											} else {

												RState.setBusy(false);
											}
										}
									});
									// job.setSystem(true);
									job.schedule();
								} else {
									Bio7Dialog.message("R is busy!");
								}

							} else {
								Bio7Dialog.message(
										"Selected variable can't be transferred.\nVariable must be a numeric matrix!");
							}
						}
					}
				} else {
					Bio7Dialog.message("No Grid view available!");
				}
			}
		});
		newItemMenuItem_7.setText("Matrix");

		new MenuItem(menu_2, SWT.SEPARATOR);

		MenuItem VectorRow = new MenuItem(menu_2, SWT.NONE);
		VectorRow.addSelectionListener(new SelectionAdapter() {

			public void widgetSelected(SelectionEvent e) {
				if (RTable.getInstance() != null) {
					if (RTools.isAliveDialog()) {
						List l = RShellView.getList_8();
						String[] name = l.getSelection();
						if (name.length >= 1) {
							// for (int i = 0; i < name.length; i++) {
							try {
								isVector = RBridge.getBackend().eval("try(is.vector(" + name[0] + "))");

							} catch (RException e1) {

								e1.printStackTrace();
							}
							boolean[] bolE = isVector.booleans();
							if (bolE[0]) {

								if (RState.isBusy() == false) {
									RState.setBusy(true);
									TransferVectorToGridJob job = new TransferVectorToGridJob(name[0], true);

									job.addJobChangeListener(new JobChangeAdapter() {
										public void done(IJobChangeEvent event) {
											if (event.getResult().isOK()) {

												RState.setBusy(false);
											} else {

												RState.setBusy(false);
											}
										}
									});
									// job.setSystem(true);
									job.schedule();
								} else {
									Bio7Dialog.message("R is busy!");
								}

							} else {
								Bio7Dialog.message(
										"Selected variable can't be transferred.\nVariable must be of type character or numeric!");
							}
						}
					}
				} else {
					Bio7Dialog.message("No Grid view available!");
				}
			}

		});
		VectorRow.setText("Vector to Rows");

		MenuItem VectorColumn = new MenuItem(menu_2, SWT.NONE);
		VectorColumn.addSelectionListener(new SelectionAdapter() {
			@Override
			public void widgetSelected(SelectionEvent e) {
				if (RTable.getInstance() != null) {
					if (RTools.isAliveDialog()) {
						List l = RShellView.getList_8();
						String[] name = l.getSelection();
						if (name.length >= 1) {
							// for (int i = 0; i < name.length; i++) {
							try {
								isVector = RBridge.getBackend().eval("try(is.vector(" + name[0] + "))");

							} catch (RException e1) {

								e1.printStackTrace();
							}
							boolean[] bolE = isVector.booleans();
							if (bolE[0]) {

								if (RState.isBusy() == false) {
									RState.setBusy(true);
									TransferVectorToGridJob job = new TransferVectorToGridJob(name[0], false);

									job.addJobChangeListener(new JobChangeAdapter() {
										public void done(IJobChangeEvent event) {
											if (event.getResult().isOK()) {

												RState.setBusy(false);
											} else {

												RState.setBusy(false);
											}
										}
									});
									// job.setSystem(true);
									job.schedule();
								} else {
									Bio7Dialog.message("R is busy!");
								}

							} else {
								Bio7Dialog.message(
										"Selected variable can't be transferred.\nVariable must be of type character or numeric!");
							}
						}
					}
				} else {
					Bio7Dialog.message("No Grid view available!");
				}

			}
		});
		VectorColumn.setText("Vector to Columns");

		new MenuItem(menu_2, SWT.SEPARATOR);
		/* Several selected objects (x, y, ...) and the elements of a list: a column or row each, the names as header */
		for (String[] t : new String[][] { { "Selected as Columns", "columns" }, { "Selected as Rows", "rows" }, { "List Elements as Columns", "list_columns" },
				{ "List Elements as Rows", "list_rows" } }) {
			MenuItem item = new MenuItem(menu_2, SWT.NONE);
			item.setText(t[0]);
			item.addListener(SWT.Selection, _ -> transferToTable(listShell.getSelection(), t[1]));
		}

		/*
		 * The actions of R (formerly the R main menu): R (start, interrupt), the
		 * workspace, Editor (evaluation) and Data
		 */
		new MenuItem(menu, SWT.SEPARATOR);
		org.eclipse.ui.IWorkbenchWindow window = getSite().getWorkbenchWindow();
		/* R: Start R (R Console if R runs) and Interrupt R, updated when shown */
		com.eco.bio7.rbridge.actions.StartRAction startR = new com.eco.bio7.rbridge.actions.StartRAction("Start R", window);
		MenuItem rItem = new MenuItem(menu, SWT.CASCADE);
		rItem.setText("R");
		rItem.setMenu(startR.getMenu(menu));
		addActions(menu, new com.eco.bio7.rbridge.actions.LoadRWorkspace("Load Workspace", window),
				new com.eco.bio7.rbridge.actions.SaveRWorkspace("Save Workspace", window));
		/* Evaluation (the line or the selection: "Evaluate" in the context menu of the editor) */
		addActions(cascade(menu, "Evaluation"), new com.eco.bio7.rbridge.actions.PrintExpression("Evaluate Expression", window),
				new com.eco.bio7.rbridge.actions.ClipboardRScipt("Evaluate Clipboard", window));
		addActions(cascade(menu, "Data"), new com.eco.bio7.rbridge.actions.ClipboardRValues("Get Clipboard Data", window),
				new com.eco.bio7.rbridge.actions.ClearRWorkspace("Remove All Objects", window));

		createLibreOfficeMenu(menu);

		new MenuItem(menu, SWT.SEPARATOR);
		fixedMenuItems = menu.getItemCount();

		listShell.setFont(font);

		sashForm_1.setWeights(new int[] { 1 });
		textConsole = new StyledText(sashForm, SWT.MULTI | SWT.V_SCROLL | SWT.BORDER);
		/* Colors (errors, warnings, the run time) and links of file references of errors */
		outputStyles = ShellOutput.install(textConsole);
		// textConsole = new StyledText(sashForm, SWT.WRAP | SWT.MULTI | SWT.V_SCROLL |
		// SWT.H_SCROLL | SWT.BORDER);
		// textConsole.setTextLimit(5000);
		textConsole.setFont(font);

		sashForm.setWeights(new int[] { 233, 319 });
		target.addDropListener(new DropTargetAdapter() {
			public void drop(DropTargetEvent event) {
				if (event.data == null) {
					event.detail = DND.DROP_NONE;
					return;
				}

				text.setText((String) event.data);
			}
		});
	}

	/* List files and folders recursively! */
	/* The LibreOffice actions (connection, spreadsheet, data transfer to R) as a submenu! */
	private void createLibreOfficeMenu(Menu parent) {
		IWorkbenchWindow window = getSite().getWorkbenchWindow();
		MenuItem libreOffice = new MenuItem(parent, SWT.CASCADE);
		libreOffice.setText("LibreOffice");
		Menu sub = new Menu(libreOffice);
		libreOffice.setMenu(sub);
		addActionItem(sub, "Open LibreOffice Connection", ApplicationActionBarAdvisor.getOpenofficeconnection());
		new MenuItem(sub, SWT.SEPARATOR);
		addActionItem(sub, "Open Spreadsheet", new OfficeOpenAction("Open Spreadsheet", window));
		new MenuItem(sub, SWT.SEPARATOR);
		addActionItem(sub, "Data to R", new OfficeValueToRAction("Data to R", window));
		addActionItem(sub, "Data with Head to R", new OfficeValueToRHeadAction("Data with Head to R", window));
	}

	private static void addActionItem(Menu parent, String text, IAction action) {
		MenuItem item = new MenuItem(parent, SWT.PUSH);
		item.setText(text);
		item.setEnabled(action != null);
		item.addListener(SWT.Selection, e -> action.run());
	}

	/* A submenu of the context menu */
	private static Menu cascade(Menu parent, String text) {
		MenuItem item = new MenuItem(parent, SWT.CASCADE);
		item.setText(text);
		Menu sub = new Menu(item);
		item.setMenu(sub);
		return sub;
	}

	/* Actions as menu items (with their shortcuts) */
	private static void addActions(Menu menu, org.eclipse.jface.action.IAction... actions) {
		for (org.eclipse.jface.action.IAction action : actions) {
			new org.eclipse.jface.action.ActionContributionItem(action).fill(menu, -1);
		}
	}

	public void createSubMenus(String directoryName) {
		File directory = new File(directoryName);
		File[] fList = directory.listFiles();
		for (File file : fList) {
			if (file.isFile()) {
				createScriptSubmenus(file);
			} else if (file.isDirectory()) {
				String name = file.getName();
				if (name.startsWith("_") == false) {
					Menu men = menuStack.peek();
					MenuItem mntmRScripts = new MenuItem(men, SWT.CASCADE);
					mntmRScripts.setText(name.replace("_", " "));
					menuScripts = new Menu(mntmRScripts);
					mntmRScripts.setMenu(menuScripts);
					menuStack.push(menuScripts);
					/*
					 * menuScripts.addMenuListener(new MenuListener() {
					 * 
					 * public void menuHidden(MenuEvent e) {
					 * 
					 * }
					 * 
					 * @Override public void menuShown(MenuEvent e) {
					 * 
					 * // plugins_ = new MenuItem[Menus.getPlugins().length]; MenuItem[] menuItems =
					 * menuScripts.getItems(); // Only delete the plugins menu items and menus! for
					 * (int i = 0; i < menuItems.length; i++) { if (menuItems[i] != null) {
					 * menuItems[i].dispose(); } }
					 * 
					 * } });
					 */

					createSubMenus(file.getAbsolutePath());
				}
			}

		}
		/* Leave the menu! */
		menuStack.pop();

	}

	/* Create a menu item and action for the different files! */
	public void createScriptSubmenus(File file) {

		String name = file.getName();
		int lastIndexOf = name.lastIndexOf(".");
		if (lastIndexOf > 0 == false || name.startsWith("_") || name.endsWith(".class")) {
			return;
		}

		Menu submenu = menuStack.peek();

		MenuItem item = new MenuItem(submenu, SWT.NONE);

		item.setText(name.substring(0, lastIndexOf).replace("_", " "));

		item.addSelectionListener(new SelectionListener() {

			public void widgetSelected(SelectionEvent e) {

				/*
				 * if (text.equals("Empty")) { System.out.println("No script available!"); }
				 */

				if (file.getName().endsWith(".R") || file.getName().endsWith(".r")) {
					if (RTools.isAliveDialog()) {
						if (RState.isBusy() == false) {
							RState.setBusy(true);
							final RInterpreterJob Do = new RInterpreterJob(null, file.toString());
							Do.addJobChangeListener(new JobChangeAdapter() {
								public void done(IJobChangeEvent event) {
									if (event.getResult().isOK()) {
										int countDev = RTools.getDisplayNumber();
										RState.setBusy(false);
										if (countDev > 0) {
											RTools.closeAndDisplay();
										}

										displayRObjects();
									}
								}
							});
							Do.setUser(true);
							Do.schedule();
						} else {

							Bio7Dialog.message("R is busy!");
						}

					}
				} else if (file.getName().endsWith(".ijm")) {
					ImageMacroWorkspaceJob job = new ImageMacroWorkspaceJob(file);

					job.addJobChangeListener(new JobChangeAdapter() {
						public void done(IJobChangeEvent event) {
							if (event.getResult().isOK()) {

							}
						}
					});

					job.schedule();
				}

				else if (file.getName().endsWith(".bsh")) {

					BeanShellInterpreter.interpretJob(null, file.toString());

				} else if (file.getName().endsWith(".groovy")) {

					GroovyInterpreter.interpretJob(null, file.toString());

				} else if (file.getName().endsWith(".py")) {

					com.eco.bio7.pybridge.PythonScripts.runFile(file.toString());
				} else if (file.getName().endsWith(".js")) {

					JavaScriptInterpreter.interpretJob(null, file.toString());

				} else if (file.getName().endsWith(".java")) {

					Job job = new Job("Compile Java") {
						@Override
						protected IStatus run(IProgressMonitor monitor) {
							monitor.beginTask("Compile Java...", IProgressMonitor.UNKNOWN);
							String name = file.getName().replaceFirst("[.][^.]+$", "");
							// IWorkspace workspace =
							// ResourcesPlugin.getWorkspace();
							IPath location = Path.fromOSString(file.getAbsolutePath());

							// IFile ifile =
							// workspace.getRoot().getFileForLocation(location);
							CompileClassAndMultipleClasses cp = new CompileClassAndMultipleClasses();
							try {
								cp.compileAndLoad(new File(location.toOSString()),
										new File(location.toOSString()).getParent(), name, null, true);
							} catch (Exception e) {
								// TODO Auto-generated catch block
								// Bio7Dialog.message(e.getMessage());
							}

							monitor.done();
							return Status.OK_STATUS;
						}

					};
					job.addJobChangeListener(new JobChangeAdapter() {
						public void done(IJobChangeEvent event) {
							if (event.getResult().isOK()) {

							} else {

							}
						}
					});
					// job.setSystem(true);
					job.schedule();

				}

				else if (file.getName().endsWith(".txt")) {
					File fileToOpen = file;

					if (fileToOpen.exists() && fileToOpen.isFile()) {
						IFileStore fileStore = EFS.getLocalFileSystem().getStore(fileToOpen.toURI());
						IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();

						try {
							IDE.openEditorOnFileStore(page, fileStore);
						} catch (PartInitException ex) {
							// Put your exception handler here if you wish to
						}
					} else {
						// Do something if the file does not exist
					}
				}

			}

			public void widgetDefaultSelected(SelectionEvent e) {

			}
		});

	}

	private void loadScript(String file) {
		StringBuffer buffer = new StringBuffer();
		// String file = Bio7Dialog.openFile(new String[] { "*.txt", "*" });
		if (file != null) {
			File fil = new File(file);

			try {

				FileReader fileReader = new FileReader(fil);
				BufferedReader reader = new BufferedReader(fileReader);
				String str;

				int i = 0;
				while ((str = reader.readLine()) != null) {
					if (i < history.length) {
						history[i] = str;

						buffer.append(str);

						i++;
					}
				}
				reader.close();

			} catch (IOException ex) {

			}
			prov.setProposals(history);
		}
	}

	private void saveScript(String file) {
		StringBuffer buffer = new StringBuffer();
		for (int i = 0; i < history.length; i++) {
			buffer.append(history[i]);
			buffer.append(System.getProperty("line.separator"));
		}

		if (file != null) {
			File fil = new File(file);
			FileWriter fileWriter = null;
			try {
				fileWriter = new FileWriter(fil);

				BufferedWriter buffWriter = new BufferedWriter(fileWriter);

				String write = buffer.toString();
				buffWriter.write(write, 0, write.length());
				buffWriter.close();
			} catch (IOException ex) {

			} finally {
				try {
					fileWriter.close();
				} catch (IOException ex) {

				}
			}
		}

	}

	public ContentProposalAdapter getAdapter() {
		return adapter;
	}

	public void setAdapter(ContentProposalAdapter adapter) {
		this.adapter = adapter;
	}

	public ContentProposalAdapter getAdapter2() {
		return adapter2;
	}

	public void setAdapter2(ContentProposalAdapter adapter2) {
		this.adapter2 = adapter2;
	}

	public SimpleContentProposalProvider getProv() {
		return prov;
	}

	public void setProv(SimpleContentProposalProvider prov) {
		this.prov = prov;
	}

	public String[] getTemphistory() {
		return tempHistory;
	}

	public void setTemphistory(String[] temphistory) {
		this.tempHistory = temphistory;
	}

	public static RCompletionShell getShellInstance() {
		return shellInstance;
	}

	public void setInDocument(List aList) {
		IEditorPart editor = (IEditorPart) PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage()
				.getActiveEditor();
		if (editor != null && editor instanceof REditor) {

			String[] items = aList.getSelection();
			if (items.length > 0) {
				ITextEditor editor2 = (ITextEditor) editor;

				IDocumentProvider dp = editor2.getDocumentProvider();
				IDocument doc = dp.getDocument(editor.getEditorInput());

				ISelectionProvider sp = editor2.getSelectionProvider();
				ISelection selectionsel = sp.getSelection();
				ITextSelection selection = (ITextSelection) selectionsel;

				int off = selection.getOffset();

				try {
					doc.replace(off, 0, items[0] + System.lineSeparator());
				} catch (BadLocationException e1) {
					e1.printStackTrace();
				}

				int er = 0;
				try {
					er = doc.getLineOffset(selection.getStartLine() + 1);
				} catch (BadLocationException e) {
					// TODO Auto-generated catch block
					e.printStackTrace();
				}
				ITextEditor textEditor = (ITextEditor) editor;
				textEditor.selectAndReveal(er, 0);
			}
		}
	}

	private void evaluate() {
		try {
			/*
			 * The comments (# outside of texts) are removed: else they would hide the end
			 * of the evaluated code; lines of a block are joined to one line
			 */
			String tex = prepareInput(text.getText());
			if (tex != null && !tex.isBlank()) {
				/*
				 * Omit escape sequences. Lead to an error if a windows path is specified wrong
				 * by chance!
				 * 
				 * if (ApplicationWorkbenchWindowAdvisor.getOS().equals("Windows")) { tex =
				 * tex.replace("\\", "/"); }
				 */
				// System.out.println(tex);

				if (tex.contains(";")) {

					/* Not the semicolons in quotes and brackets! */
					String[] t = splitExpressions(tex);
					/*
					 * Before the job runs we store the package size if we need to reload the
					 * package completion (the job will get 0!)
					 */
					/*
					 * Before the job runs we store the package size if we need to reload the
					 * package completion (the job will get 0!)
					 */
					if (parse != null) {
						Map map = parse.getShellCurrentPackageImports();
						if (map != null) {
							packageImportSize = map.size();
						}
					}
					/* Send multiple expressions and evaluate them! */
					com.eco.bio7.rbridge.RTools.printJobs(t, started());
					/* Linebreak in the job for multiple expressions! */

				} else {
					/*
					 * Before the job runs we store the package size if we need to reload the
					 * package completion (the job will get 0!)
					 */
					if (parse != null) {
						Map map = parse.getShellCurrentPackageImports();
						if (map != null) {
							packageImportSize = map.size();
						}
					}
					com.eco.bio7.rbridge.RTools.printJob(tex, started());
					System.out.println();

				}

			}
		} catch (RuntimeException ev) {

			ev.printStackTrace();
		}
		/* Add text to history! */
		history();

	}

	/*
	 * The input for the evaluation: without comments, the lines of a block (Shift+
	 * Return, a recipe of several lines) joined to one line
	 */
	static String prepareInput(String input) {
		if (input == null) {
			return null;
		}
		String code = input.replace("\r\n", "\n").replace('\r', '\n');
		if (!code.contains("\n")) {
			return removeComment(code);
		}
		StringBuilder b = new StringBuilder();
		for (String line : code.split("\n")) {
			b.append(removeComment(line)).append('\n');
		}
		return joinLines(b.toString());
	}

	/**
	 * Lines of R code as one line for the R-Shell (it splits a line only at the ';'
	 * outside of brackets): joined with a space where the expression goes on
	 * (after '{', '(', ',' or an operator, before '}', ')' or else), else with ';'.
	 *
	 * @param code the lines (without comments)
	 * @return one line
	 */
	public static String joinLines(String code) {
		if (!code.contains("\n")) {
			return code;
		}
		StringBuilder b = new StringBuilder();
		String previous = null;
		for (String raw : code.split("\n")) {
			String line = raw.strip();
			if (line.isEmpty()) {
				continue;
			}
			if (previous != null) {
				boolean goesOn = previous.matches(".*(\\{|\\(|\\[|,|<-|<<-|->|\\|>|%[^%]*%|[-+*/^&|<>=~!]|\\belse)$")
						|| line.matches("^(\\}|\\)|\\]|else\\b).*");
				b.append(goesOn ? " " : "; ");
			}
			b.append(line);
			previous = line;
		}
		return b.toString();
	}

	/* The evaluation has started: the view busy, at the end the run time in the output */
	private Runnable started() {
		long start = System.nanoTime();
		org.eclipse.ui.progress.IWorkbenchSiteProgressService service = getSite().getService(org.eclipse.ui.progress.IWorkbenchSiteProgressService.class);
		if (service != null) {
			service.incrementBusy();
		}
		return () -> Util.getDisplay().asyncExec(() -> {
			if (service != null) {
				service.decrementBusy();
			}
			if (outputStyles != null && textConsole != null && !textConsole.isDisposed() && isConsoleExpanded) {
				outputStyles.appendTime(System.nanoTime() - start);
			}
		});
	}

	/* The history searched (Ctrl+R): the selected entry in the input */
	private void searchHistory() {
		java.util.List<String> entries = new java.util.ArrayList<>();
		for (int i = history.length - 1; i >= 0; i--) {
			if (history[i] != null && !history[i].isBlank()) {
				entries.add(history[i]);
			}
		}
		String entry = ShellHistory.search(getSite().getShell(), entries);
		if (entry != null) {
			text.setText(entry);
			text.setCaretOffset(text.getCharCount());
			text.setFocus();
		}
	}

	/*
	 * The line without its comment: the text from a # which is not in a text ("...",
	 * '...') or a name (`...`), e.g., x <- 1; y <- "#FF0000" # the color
	 */
	static String removeComment(String line) {
		if (line == null) {
			return null;
		}
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quote != 0) {
				if (c == '\\' && quote != '`') {
					i++;
				} else if (c == quote) {
					quote = 0;
				}
			} else if (c == '"' || c == '\'' || c == '`') {
				quote = c;
			} else if (c == '#') {
				return line.substring(0, i).stripTrailing();
			}
		}
		return line;
	}

	/*
	 * The expressions of a line separated by semicolons. A semicolon in a text
	 * ("...", '...' or `...`, e.g., a macro: bio7_ij_macro('run("Blobs (25K)");'))
	 * or in brackets (e.g., function(x) { a; b }) does not separate.
	 */
	static String[] splitExpressions(String line) {
		java.util.List<String> expressions = new java.util.ArrayList<>();
		int start = 0;
		int depth = 0;
		char quote = 0;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quote != 0) {
				if (c == '\\' && quote != '`') {
					/* The escaped character */
					i++;
				} else if (c == quote) {
					quote = 0;
				}
			} else if (c == '"' || c == '\'' || c == '`') {
				quote = c;
			} else if (c == '(' || c == '[' || c == '{') {
				depth++;
			} else if (c == ')' || c == ']' || c == '}') {
				depth--;
			} else if (c == ';' && depth <= 0) {
				expressions.add(line.substring(start, i));
				start = i + 1;
			}
		}
		expressions.add(line.substring(start));
		return expressions.toArray(new String[0]);
	}

	/*
	 * This method is called when the job from the
	 * com.eco.bio7.rbridge.RTools.printJob(tex)method has finished! If a package
	 * was detected the package list job is executed which calls (after finished)
	 * the job function REval.listRObjects(). If no package has been called the
	 * REval.listRObjects() is called to show new objects in the R-Shell view.
	 */
	public void updatePackageImports() {
		if (packageImportSize > 0) {
			shellCompletion.update();
		} else {
			REval.listRObjects();
		}
	}

	private void history() {
		for (int i = 0; i < history.length - 1; i++) {

			tempHistory[i + 1] = history[i];

		}
		for (int j = 0; j < history.length; j++) {
			history[j] = tempHistory[j];
		}

		history[0] = text.getText();
		prov.setProposals(history);
		/* The history for the next sessions (the oldest first) */
		java.util.List<String> entries = new java.util.ArrayList<>();
		for (int i = history.length - 1; i >= 0; i--) {
			if (history[i] != null && !history[i].isBlank()) {
				entries.add(history[i]);
			}
		}
		ShellHistory.save("r", entries);
		text.setText("");
		text.setFocus();
	}

	@Override
	public void setFocus() {

	}

	/*
	 * private void initializeToolBar() { IToolBarManager toolBarManager =
	 * getViewSite().getActionBars().getToolBarManager(); }
	 */

	public static boolean isConsoleExpanded() {

		return isConsoleExpanded;
	}

	public static void setTextConsole(final String text) {
		final Display display = PlatformUI.getWorkbench().getDisplay();
		display.syncExec(new Runnable() {

			public void run() {
				if (textConsole != null && textConsole.isDisposed() == false) {
					if (text != null) {
						textConsole.setText(text);
					}
				}
			}
		});
	}

	private void fastSaveRWorkspace() {
		IPreferenceStore store = null;
		String path = null;
		try {
			store = Bio7Plugin.getDefault().getPreferenceStore();
		} catch (RuntimeException ex) {

			ex.printStackTrace();
		}
		if (store != null) {
			path = store.getString(PreferenceConstants.P_TEMP_R);
		}

		String selected = path + "\\tempCurrent";

		File dir = new File(path);
		if (dir.canWrite()) {

			if (ApplicationWorkbenchWindowAdvisor.getOS().equals("Windows")) {
				selected = selected.replace("\\", "\\\\");
			}

			if (selected != null) {

				String save = "try(save.image(file =\"" + selected + ".RData" + "\", version = NULL, ascii = FALSE))";
				if (RState.isBusy() == false) {
					RState.setBusy(true);

					RInterpreterJob Do = new RInterpreterJob(save, null);

					Do.addJobChangeListener(new JobChangeAdapter() {
						public void done(IJobChangeEvent event) {
							if (event.getResult().isOK()) {
								RState.setBusy(false);
							} else {
								RState.setBusy(false);
							}

						}
					});

					Do.setUser(true);
					Do.schedule();

				} else {
					Bio7Dialog.message("R is busy!");
				}
			}
		} else {
			Bio7Dialog.message("Directory is not writable!");
		}
	}

	/*
	 * Update the R object list in the R-Shell used by all hard implemented eval
	 * actions if the update preference is true
	 * (by default is)!
	 */
	public void displayRObjects() {

		IPreferenceStore store = Bio7Plugin.getDefault().getPreferenceStore();
		boolean updateRShellObjects = store.getBoolean("UPDATE_VAR_RSHELL");
		if (updateRShellObjects == true) {
			/*
			 * An automatic update (e.g., after a transfer from Python, several in a row):
			 * no message if R is busy (also with a former update), it follows when R is
			 * free. Several requests meanwhile are one update.
			 */
			if (!refreshPending) {
				refreshPending = true;
				Display display = Util.getDisplay();
				display.asyncExec(() -> refreshWhenFree(display, AUTO_REFRESH_TRIES));
			}
		}

	}

	/* An automatic update waits for R at most AUTO_REFRESH_TRIES * AUTO_REFRESH_DELAY ms */
	private static final int AUTO_REFRESH_TRIES = 120;
	private static final int AUTO_REFRESH_DELAY = 500;
	private volatile boolean refreshPending;

	/* UI thread */
	private void refreshWhenFree(Display display, int tries) {
		if (listShell == null || listShell.isDisposed()) {
			refreshPending = false;
			return;
		}
		if (RState.isBusy()) {
			if (tries > 0) {
				display.timerExec(AUTO_REFRESH_DELAY, () -> refreshWhenFree(display, tries - 1));
			} else {
				refreshPending = false;
			}
			return;
		}
		/* A request from now on needs a new update (this one may list the objects before it) */
		refreshPending = false;
		displayRObjectsInternal();
	}

	/*
	 * Same method as above but without the dependence of the preference value. Only
	 * used by the 'List' action!
	 */
	public void displayRObjectsInternal() {

		if (RState.isBusy() == false) {
			RState.setBusy(true);
			Job job = new Job("List Objects") {
				@Override
				protected IStatus run(IProgressMonitor monitor) {
					monitor.beginTask("List Objects...", IProgressMonitor.UNKNOWN);
					RValue x = null;

					// List all variables in the R workspace!

					try {
						RBackend con = RBridge.getBackend();

						con.eval(".bio7TempVarEnvironment <- new.env()");
						con.eval(".bio7TempVarEnvironment$workspVar <-ls()");

						// RBridge.getBackend().eval("try(.varRWorkspaceObjects<-ls())");
						x = con.eval("try(.bio7TempVarEnvironment$workspVar)");
						try {
							listObjectsArray = x.strings();
						} catch (RTypeException e1) {

							e1.printStackTrace();
						}
						con.eval("try(rm(workspVar,envir=.bio7TempVarEnvironment))");

					} catch (RException e1) {

						e1.printStackTrace();
					}
					Display dis = Util.getDisplay();
					dis.syncExec(new Runnable() {

						public void run() {
							int tempIndex = listShell.getTopIndex();
							int[] selIndex = listShell.getSelectionIndices();
							listShell.setVisible(false);
							listShell.removeAll();
							listShell.setItems(listObjectsArray);
							listShell.setSelection(selIndex);
							listShell.setTopIndex(tempIndex);
							listShell.setVisible(true);
						}
					});

					monitor.done();
					return Status.OK_STATUS;
				}

			};
			job.addJobChangeListener(new JobChangeAdapter() {
				public void done(IJobChangeEvent event) {
					if (event.getResult().isOK()) {

						RState.setBusy(false);
					} else {

						RState.setBusy(false);
					}
				}
			});
			// job.setSystem(true);
			job.schedule();
		} else {
			Bio7Dialog.message("R is busy!");
		}

	}

	/*
	 * Transfers the selected R objects to Python (starts Python if necessary):
	 * vectors and matrices become numpy arrays, data frames pandas DataFrames,
	 * named lists dicts. Names which are not valid in Python get a '_'.
	 */
	private void toPython(String[] selected) {
		if (selected == null || selected.length == 0) {
			Bio7Dialog.message("Please select one or more objects!");
			return;
		}
		if (!RTools.isAliveDialog()) {
			return;
		}
		if (RState.isBusy()) {
			Bio7Dialog.message("R is busy!");
			return;
		}
		if (!com.eco.bio7.pybridge.PythonImageTransfer.ensurePython()) {
			return;
		}
		Job job = new Job("Transfer to Python") {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask("Transfer Data ...", IProgressMonitor.UNKNOWN);
				RState.setBusy(true);
				StringBuilder done = new StringBuilder();
				try {
					for (String name : selected) {
						String py = pythonName(name);
						String expr = name.matches("[A-Za-z.][A-Za-z0-9._]*") ? name : "`" + name.replace("`", "\\`") + "`";
						com.eco.bio7.pybridge.PythonUtil.rToPython(expr, py);
						done.append(done.isEmpty() ? "" : ", ").append(name.equals(py) ? name : name + " -> " + py);
					}
					com.eco.bio7.pybridge.EmbeddedPython.print("\nTransferred to Python: " + done + "\n", false);
					com.eco.bio7.pybridge.EmbeddedPython.prompt();
				} catch (Exception ex) {
					Bio7Dialog.message("Transfer to Python failed:\n" + ex.getMessage());
				} finally {
					RState.setBusy(false);
					monitor.done();
				}
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/* A valid Python name for an R name (e.g., my.data -> my_data) */
	static String pythonName(String rName) {
		String n = rName.replaceAll("[^A-Za-z0-9_]", "_");
		if (n.isEmpty() || Character.isDigit(n.charAt(0))) {
			n = "_" + n;
		}
		return java.util.Set.of("False", "None", "True", "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif", "else",
				"except", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise", "return", "try",
				"while", "with", "yield").contains(n) ? n + "_" : n;
	}

	/*
	 * Several selected objects (columns, rows: one each) or the elements of the
	 * selected list, data frame or matrix (list_columns, list_rows) into a new
	 * sheet of the table, the names as header
	 */
	private void transferToTable(String[] selected, String mode) {
		if (selected == null || selected.length == 0) {
			Bio7Dialog.message("Please select one or more objects!");
			return;
		}
		if (!RTools.isAliveDialog()) {
			return;
		}
		if (RState.isBusy()) {
			Bio7Dialog.message("R is busy!");
			return;
		}
		boolean list = mode.startsWith("list");
		String sheet = list ? selected[0] : com.eco.bio7.rbridge.TableTransfer.sheetName(java.util.List.of(selected));
		String code = com.eco.bio7.rbridge.TableTransfer.rCode(list ? new String[] { selected[0] } : selected, mode);
		Job job = new Job("Transfer to Table") {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask("Transfer Data ...", IProgressMonitor.UNKNOWN);
				RState.setBusy(true);
				try {
					String[] result = RBridge.getBackend().eval(code).strings();
					java.util.List<String[]> rows = com.eco.bio7.rbridge.TableTransfer.rRows(result);
					Display.getDefault().asyncExec(() -> {
						String error = com.eco.bio7.rbridge.TableTransfer.show(sheet, rows);
						if (error != null) {
							Bio7Dialog.message(error);
						}
					});
				} catch (Exception ex) {
					Bio7Dialog.message("Transfer to Table failed:\n" + ex.getMessage());
				} finally {
					RState.setBusy(false);
					monitor.done();
				}
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/* The variables of the workspace and the columns of the data frames (df$col) for the plot view */
	private java.util.List<String> plotWorkspaceVariables() {
		java.util.List<String> names = new java.util.ArrayList<>();
		try {
			if (RBridge.getBackend() != null && !RState.isBusy()) {
				RValue x = RBridge.getBackend().eval("local({ out <- character(); for (n in ls(globalenv())) { x <- get(n, envir = globalenv()); "
						+ "if (is.data.frame(x)) { cn <- names(x); q <- ifelse(make.names(cn) == cn, cn, paste0('`', cn, '`')); out <- c(out, n, paste0(n, '$', q)) } "
						+ "else if (is.atomic(x) && length(x) > 0) out <- c(out, n) }; out })");
				if (x != null && !x.isNull()) {
					names.addAll(java.util.List.of(x.strings()));
				}
			}
		} catch (Exception e) {
			/* R busy: the names of the list */
		}
		if (names.isEmpty()) {
			names.addAll(java.util.List.of(listShell.getItems()));
		}
		return names;
	}

	/* Plots the selected variables with the graphics of R (the plot view of Bio7) */
	private void plotSelected(com.eco.bio7.plot.PlotOptions options) {
		String[] sel = listShell.getSelection();
		if (sel.length == 0) {
			Bio7Dialog.message("Please select one or more variables in the list.");
			return;
		}
		plotVariables(sel, options);
	}

	private void plotVariables(String[] sel, com.eco.bio7.plot.PlotOptions options) {
		if (!RTools.isAliveDialog()) {
			return;
		}
		if (RState.isBusy()) {
			Bio7Dialog.message("R is busy!");
			return;
		}
		RTools.printJob(RShellPlots.code(sel, options));
	}

	private void removeSelectedVars() {
		RValue x = null;

		if (RTools.isAliveDialog()) {
			if (RState.isBusy() == false) {
				com.eco.bio7.util.ThemedMessageBox message = new com.eco.bio7.util.ThemedMessageBox(Util.getShell(), SWT.ICON_QUESTION | SWT.YES | SWT.NO);
				message.setMessage("Do you really want to remove the selected object(s)?");
				message.setText("Remove objects");
				int response = message.open();
				if (response == SWT.YES) {
					String[] data = listShell.getSelection();

					try {
						for (int i = 0; i < data.length; i++) {
							if (data[i].equals(".bio7Device") == false) {
								RBridge.getBackend().eval("try(remove(" + data[i] + "))");
							} else {
								System.out.println(
										"Variable .bio7Device wasn't deleted\nNecessary function definition (defined in the R plot preferences) for the default plot device in Bio7!");
							}
						}

					} catch (RException e1) {

						e1.printStackTrace();
					}

					String[] v = null;
					listShell.removeAll();
					// List all variables in the R workspace!

					try {
						RBackend con = RBridge.getBackend();

						con.eval(".bio7TempVarEnvironment <- new.env()");
						con.eval(".bio7TempVarEnvironment$workspVar <-ls()");
						// RBridge.getBackend().eval(".varRWorkspaceObject<-ls()");
						x = RBridge.getBackend().eval("try(.bio7TempVarEnvironment$workspVar)");
						try {
							v = x.strings();
						} catch (RTypeException e1) {

							e1.printStackTrace();
						}
						con.eval("try(rm(workspVar,envir=.bio7TempVarEnvironment))");
					} catch (RException e1) {

						e1.printStackTrace();
					}

					for (int i = 0; i < v.length; i++) {

						listShell.add(v[i]);

					}

				}
			} else {
				Bio7Dialog.message("R is busy!");
			}
		}
	}

	public static RShellView getInstance() {
		return instance;
	}

	/** Sets code into the input of the R-Shell (e.g., a recipe of the R Snippets view). */
	public void setCode(String code) {
		text.setText(code);
		text.setCaretOffset(code.length());
		text.setFocus();
	}

	/** Evaluates code as if it was typed into the input (e.g., a recipe of the R Snippets view). */
	public void evaluate(String code) {
		setCode(code);
		evaluate();
	}

	public static List getListShell() {
		return listShell;
	}

	/**
	 * Returns the position of the closing bracket after <code>startPosition</code>.
	 * 
	 * @param startPosition - the beginning position
	 * @param openBracket   - the character that represents the open bracket
	 * @param closeBracket  - the character that represents the close bracket
	 * @param document      - the document being searched
	 * @return the location of the closing bracket.
	 * @throws BadLocationException in case <code>startPosition</code> is invalid in
	 *                              the document
	 */
	protected int searchForClosingBracket(int startPosition, char openBracket, char closeBracket, IDocument document)
			throws BadLocationException {
		int stack = 1;
		int closePosition = startPosition + 1;
		int length = document.getLength();
		char nextChar;

		while (closePosition < length && stack > 0) {
			nextChar = document.getChar(closePosition);
			if (nextChar == openBracket && nextChar != closeBracket)
				stack++;
			else if (nextChar == closeBracket)
				stack--;
			closePosition++;
		}

		if (stack == 0)
			return closePosition - 1;
		return -1;

	}

	private void setHistoryTextInREditor() {
		StringBuffer buff = new StringBuffer();
		/* Revers order! */
		for (int i = history.length - 1; i >= 0; i--) {
			if (history[i].isEmpty() == false) {
				buff.append(history[i]);
				if (i > 0) {
					buff.append(System.lineSeparator());
				}
			}

		}

		String txt = buff.toString();
		setTxtREditor(txt);
	}

	private void setTxtREditor(String txt) {
		if (txt.length() > 0) {
			IEditorPart editor = (IEditorPart) PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage()
					.getActiveEditor();
			if (editor != null && editor instanceof REditor || editor instanceof MarkdownEditor) {

				ITextEditor editor2 = (ITextEditor) editor;

				IDocumentProvider dp = editor2.getDocumentProvider();
				IDocument doc = dp.getDocument(editor.getEditorInput());

				ISelectionProvider sp = editor2.getSelectionProvider();
				ISelection selectionsel = sp.getSelection();
				ITextSelection selection = (ITextSelection) selectionsel;

				int off = selection.getOffset();

				try {
					doc.replace(off, 0, txt);
				} catch (BadLocationException e1) {
					e1.printStackTrace();
				}
				editor2.selectAndReveal(off + txt.length(), 0);
				// editor2.setFocus();//Focus with cursor blinking!
			}
		}
	}

	/**
	 * Returns the position of the open bracket before <code>startPosition</code>.
	 * 
	 * @param startPosition - the beginning position
	 * @param openBracket   - the character that represents the open bracket
	 * @param closeBracket  - the character that represents the close bracket
	 * @param document      - the document being searched
	 * @return the location of the starting bracket.
	 * @throws BadLocationException in case <code>startPosition</code> is invalid in
	 *                              the document
	 */
	protected int searchForOpenBracket(int startPosition, char openBracket, char closeBracket, IDocument document)
			throws BadLocationException {
		int stack = 1;
		int openPos = startPosition - 1;
		char nextChar;

		while (openPos >= 0 && stack > 0) {
			nextChar = document.getChar(openPos);
			if (nextChar == closeBracket && nextChar != openBracket)
				stack++;
			else if (nextChar == openBracket)
				stack--;
			openPos--;
		}

		if (stack == 0)
			return openPos + 1;
		return -1;
	}

	/* Execute the markdown action! */
	private void triggerMarkdownAction() {
		String commandId = "com.eco.bio7.RMarkdownAction";
		Work.executeCommand(commandId);
	}
}
