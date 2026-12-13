package com.eco.bio7.console;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.widgets.Display;
import org.eclipse.terminal.connector.TerminalState;
import org.eclipse.terminal.control.ITerminalViewControl;
import org.eclipse.terminal.view.core.ITerminalService;
import org.eclipse.terminal.view.core.ITerminalsConnectorConstants;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

/**
 * A shell utility class which opens a terminal and starts a process with
 * arguments.
 */
public class ShellUtil {

	private static final String TERMINALS_VIEW_ID = "org.eclipse.terminal.view.ui.TerminalsView";

	private Map<String, Object> properties;
	private ITerminalService terminalService;

	/**
	 * A method to execute shell commands
	 * 
	 * @param properties a HashMap with terminal properties.
	 */
	public void execShellCommand(HashMap<String, Object> properties) {

		properties.put(ITerminalsConnectorConstants.PROP_TERMINAL_CONNECTOR_ID,
				"org.eclipse.terminal.connector.local.LocalConnector");

		properties.put(ITerminalsConnectorConstants.PROP_DELEGATE_ID,
				"org.eclipse.terminal.connector.local.launcher.local");

		Bundle bundle = FrameworkUtil.getBundle(this.getClass());
		ServiceTracker<ITerminalService, ITerminalService> tracker = new ServiceTracker<>(bundle.getBundleContext(),
				ITerminalService.class, null);
		tracker.open();

		terminalService = tracker.getService();
		if (terminalService != null) {

			if (terminalService != null) {

				Display.getDefault().syncExec(() -> {

					try {
						IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
						page.showView("org.eclipse.terminal.view.ui.TerminalsView");
					} catch (Exception e) {
						e.printStackTrace();
					}

					terminalService.openConsole(properties);
				});
			}

		}
	}

	/**
	 * A method to execute shell commands.
	 * 
	 * @param title       the title (id) of the tab
	 * @param processPath the path to the process
	 * @param processArgs the arguments for the process
	 */
	public void execShellCommand(String title, String processPath, String processArgs) {

		properties = new HashMap<>();

		properties.put(ITerminalsConnectorConstants.PROP_TITLE, title);
		properties.put(ITerminalsConnectorConstants.PROP_PROCESS_PATH, processPath);

		properties.put(ITerminalsConnectorConstants.PROP_PROCESS_ARGS, processArgs);

		properties.put(ITerminalsConnectorConstants.PROP_TERMINAL_CONNECTOR_ID,
				"org.eclipse.terminal.connector.local.LocalConnector");

		properties.put(ITerminalsConnectorConstants.PROP_DELEGATE_ID,
				"org.eclipse.terminal.connector.local.launcher.local");

		Bundle bundle = FrameworkUtil.getBundle(this.getClass());
		ServiceTracker<ITerminalService, ITerminalService> tracker = new ServiceTracker<>(bundle.getBundleContext(),
				ITerminalService.class, null);
		tracker.open();

		terminalService = tracker.getService();
		if (terminalService != null) {

			if (terminalService != null) {
				Display.getDefault().syncExec(() -> {

					try {
						IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
						page.showView("org.eclipse.terminal.view.ui.TerminalsView");
					} catch (Exception e) {
						e.printStackTrace();
					}

					terminalService.openConsole(properties);

				});
			}

		}
	}

	/**
	 * Opens a terminal tab with an interactive shell (the default shell of the local
	 * terminal) which stays open: commands can be sent to it with
	 * {@link #sendCommand(String, String)}, also later in the same session. The
	 * given commands are sent after the shell has started (outside of the user
	 * interface thread before the method returns, so that later commands follow
	 * them; in the user interface thread asynchronously).
	 * <p>
	 * Example:
	 *
	 * <pre>
	 * ShellUtil shell = new ShellUtil();
	 * shell.openShell("pip", "python3 -m pip install numpy");
	 * shell.sendCommand("pip", "python3 -m pip list");
	 * </pre>
	 *
	 * @param title    the title of the tab (if a tab with this title exists, the
	 *                 terminal adds a number: "title (2)")
	 * @param commands commands to execute after the start (optional)
	 */
	public void openShell(String title, String... commands) {

		properties = new HashMap<>();
		properties.put(ITerminalsConnectorConstants.PROP_TITLE, title);
		properties.put(ITerminalsConnectorConstants.PROP_TERMINAL_CONNECTOR_ID,
				"org.eclipse.terminal.connector.local.LocalConnector");
		properties.put(ITerminalsConnectorConstants.PROP_DELEGATE_ID,
				"org.eclipse.terminal.connector.local.launcher.local");
		ITerminalService service = getTerminalService();
		if (service == null) {
			return;
		}
		boolean uiThread = Display.getCurrent() != null;
		Display.getDefault().syncExec(() -> {
			try {
				IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
				page.showView(TERMINALS_VIEW_ID);
			} catch (Exception e) {
				e.printStackTrace();
			}
			CompletableFuture<?> opened = service.openConsole(properties);
			if (uiThread && commands.length > 0) {
				/* The tab is created asynchronously: send the commands when it is connected. */
				opened.thenRunAsync(() -> sendAll(title, commands));
			}
		});
		/* Outside of the user interface thread: sent before the method returns, so later commands follow them. */
		if (!uiThread) {
			sendAll(title, commands);
		}
	}

	private void sendAll(String title, String... commands) {

		for (String command : commands) {
			if (!sendCommand(title, command)) {
				break;
			}
		}
	}

	/**
	 * Sends a command to the running shell of a terminal tab, as if typed and
	 * confirmed with Enter. The tab is found by its title (also "title (2)" etc.,
	 * the newest connected one). Called outside of the user interface thread, the
	 * method waits up to 10 seconds for the tab and its connection (e.g. directly
	 * after {@link #openShell(String, String...)}); in the user interface thread it
	 * tries once.
	 * <p>
	 * The method returns when the command was sent, not when it has finished.
	 *
	 * @param title   the title of the tab
	 * @param command the command (without a line break)
	 * @return true if the command was sent
	 */
	public boolean sendCommand(String title, String command) {

		if (Display.getCurrent() != null) {
			return send(title, command);
		}
		long end = System.currentTimeMillis() + 10000;
		while (true) {
			boolean[] sent = { false };
			Display.getDefault().syncExec(() -> sent[0] = send(title, command));
			if (sent[0]) {
				return true;
			}
			if (System.currentTimeMillis() > end) {
				return false;
			}
			try {
				Thread.sleep(100);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	/**
	 * The result of a command run with {@link #runCommand(String, String, long)}.
	 *
	 * @param exitCode the exit code of the command (0: success)
	 * @param output   what the command printed (standard output and error)
	 */
	public record CommandResult(int exitCode, String output) {
	}

	/**
	 * Sends a command to the running shell of a terminal tab (see
	 * {@link #sendCommand(String, String)}) and waits until it has finished. The
	 * command runs in the shell of the tab as usual and its output is shown there;
	 * in addition the output is copied into a temporary file and, when the command
	 * has finished, its exit code is written to a second file (a marker file). The
	 * method waits for the marker file.
	 * <p>
	 * For macOS and Linux shells (sh, bash, zsh). The output is piped (tee): a
	 * program that checks for a terminal may print without colors or progress bars.
	 * Input still comes from the terminal (e.g. a password for sudo). Not in the
	 * user interface thread (see {@link #runCommandAsync(String, String)}).
	 *
	 * @param title         the title of the tab
	 * @param command       the command (without a line break)
	 * @param timeoutMillis the maximum time to wait
	 * @return the exit code and the output, or null if the tab wasn't found or the
	 *         command didn't finish in time
	 */
	public CommandResult runCommand(String title, String command, long timeoutMillis) {

		if (Display.getCurrent() != null) {
			throw new IllegalStateException("runCommand waits for the command: use runCommandAsync in the user interface thread");
		}
		Path out = null, code = null, codeTmp = null;
		try {
			out = Files.createTempFile("bio7_shell_", ".out");
			code = Files.createTempFile("bio7_shell_", ".code");
			Files.delete(code); // created by the shell when the command has finished
			codeTmp = Path.of(code + ".tmp");
			/*
			 * { command; echo $? > code.tmp; } 2>&1 | tee out; mv code.tmp code: the exit
			 * code of the command itself (not of tee), the marker after the complete
			 * output.
			 */
			String cmd = command.strip().replaceAll("[;\\s]+$", ""); // no ";;" below
			String wrapped = "{ " + cmd + "\n echo $? > " + quote(codeTmp) + "; } 2>&1 | tee " + quote(out)
					+ "; mv " + quote(codeTmp) + " " + quote(code);
			if (!sendCommand(title, wrapped.replace("\n", ";"))) {
				return null;
			}
			long end = System.currentTimeMillis() + timeoutMillis;
			while (!Files.exists(code)) {
				if (System.currentTimeMillis() > end) {
					return null;
				}
				Thread.sleep(50);
			}
			int exitCode = Integer.parseInt(Files.readString(code).trim());
			String output = Files.readString(out, StandardCharsets.UTF_8);
			return new CommandResult(exitCode, output);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		} catch (IOException | NumberFormatException e) {
			e.printStackTrace();
			return null;
		} finally {
			for (Path p : new Path[] { out, code, codeTmp }) {
				try {
					if (p != null) {
						Files.deleteIfExists(p);
					}
				} catch (IOException e) {
					// a temporary file
				}
			}
		}
	}

	/**
	 * Like {@link #runCommand(String, String, long)} (waits at most one hour), but
	 * returns at once: the result comes with the future, e.g.
	 * {@code runCommandAsync("pip", "pip list").thenAccept(r -> ...)}. Can be called
	 * in the user interface thread.
	 *
	 * @param title   the title of the tab
	 * @param command the command (without a line break)
	 * @return the result (null if the tab wasn't found or the command didn't finish
	 *         in time)
	 */
	public CompletableFuture<CommandResult> runCommandAsync(String title, String command) {

		return CompletableFuture.supplyAsync(() -> runCommand(title, command, 3600000));
	}

	/* A path in single quotes for the shell */
	private static String quote(Path path) {

		return "'" + path.toString().replace("'", "'\\''") + "'";
	}

	/* In the user interface thread: the newest connected tab with the title */
	private static boolean send(String title, String command) {

		ITerminalViewControl terminal = findTerminal(title);
		if (terminal == null) {
			return false;
		}
		return terminal.pasteString(command + "\r");
	}

	/*
	 * The terminal control of the newest connected tab with the title, or null.
	 * Only public API: the Terminals view adapts to its CTabFolder, the data of a
	 * tab item is its ITerminalViewControl.
	 */
	private static ITerminalViewControl findTerminal(String title) {

		IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
		if (window == null || window.getActivePage() == null) {
			return null;
		}
		Pattern numbered = Pattern.compile(Pattern.quote(title) + " \\(\\d+\\)");
		ITerminalViewControl found = null;
		for (IViewReference ref : window.getActivePage().getViewReferences()) {
			if (!TERMINALS_VIEW_ID.equals(ref.getId())) {
				continue;
			}
			IViewPart view = ref.getView(false);
			CTabFolder folder = view == null ? null : view.getAdapter(CTabFolder.class);
			if (folder == null || folder.isDisposed()) {
				continue;
			}
			for (CTabItem item : folder.getItems()) {
				String text = item.getText();
				if (!item.isDisposed() && item.getData() instanceof ITerminalViewControl terminal
						&& (text.equals(title) || numbered.matcher(text).matches())
						&& terminal.getState() == TerminalState.CONNECTED) {
					found = terminal; // the items are in the order of creation: the last is the newest
				}
			}
		}
		return found;
	}

	private ITerminalService getTerminalService() {

		if (terminalService == null) {
			Bundle bundle = FrameworkUtil.getBundle(this.getClass());
			ServiceTracker<ITerminalService, ITerminalService> tracker = new ServiceTracker<>(
					bundle.getBundleContext(), ITerminalService.class, null);
			tracker.open();
			terminalService = tracker.getService();
		}
		return terminalService;
	}

	/**
	 * A method to terminate the current process.
	 */
	public void terminateProcess() {
		terminalService.terminateConsole(properties);
	}

	/**
	 * A method to terminate the current process.
	 * 
	 * @param properties the properties the process started with.
	 */
	public void terminateProcess(HashMap<String, Object> properties) {
		this.properties = properties;
		terminalService.terminateConsole(properties);
	}

	/**
	 * A method to close the current process.
	 */
	public void closeProcess() {
		terminalService.closeConsole(properties);
	}

	/**
	 * A method to close the current process.
	 * 
	 * @param properties the properties the process started with.
	 */
	public void closeProcess(HashMap<String, Object> properties) {
		this.properties = properties;
		terminalService.closeConsole(properties);
	}

}
