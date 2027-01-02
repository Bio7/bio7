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

package com.eco.bio7.spatial;

import static com.jogamp.opengl.GL.GL_GREATER;
import static com.jogamp.opengl.GL2ES1.GL_ALPHA_TEST;
import static com.jogamp.opengl.GL2ES1.GL_LIGHT_MODEL_TWO_SIDE;
import static com.jogamp.opengl.GL2ES1.GL_POINT_SMOOTH;
import static com.jogamp.opengl.fixedfunc.GLLightingFunc.GL_DIFFUSE;
import static com.jogamp.opengl.fixedfunc.GLLightingFunc.GL_LIGHT0;
import static com.jogamp.opengl.fixedfunc.GLLightingFunc.GL_LIGHT1;
import static com.jogamp.opengl.fixedfunc.GLLightingFunc.GL_LIGHT2;
import static com.jogamp.opengl.fixedfunc.GLLightingFunc.GL_LIGHT3;
import static com.jogamp.opengl.fixedfunc.GLLightingFunc.GL_LIGHTING;
import static com.jogamp.opengl.fixedfunc.GLLightingFunc.GL_POSITION;
import static com.jogamp.opengl.fixedfunc.GLLightingFunc.GL_SMOOTH;
import static com.jogamp.opengl.fixedfunc.GLMatrixFunc.GL_MODELVIEW;
import static com.jogamp.opengl.fixedfunc.GLMatrixFunc.GL_PROJECTION;

import java.awt.Font;
import java.awt.image.BufferedImage;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;

import com.eco.bio7.Bio7Plugin;
import com.eco.bio7.compile.Model;
import com.eco.bio7.loader3d.ModelDimensions;
import com.eco.bio7.loader3d.MeshModel;
import com.eco.bio7.methods.Compiled;
import com.eco.bio7.spatial.preferences.Preferences3d;
import com.eco.bio7.util.Util;
import com.jogamp.nativewindow.swt.SWTAccessor;
import com.jogamp.nativewindow.util.Point;
import com.eco.bio7.worldwind.NewtFullscreen;
import com.jogamp.newt.event.KeyEvent;
import com.jogamp.newt.event.KeyListener;
import com.jogamp.newt.event.MouseEvent;
import com.jogamp.newt.event.MouseListener;
import com.jogamp.newt.opengl.GLWindow;
import com.jogamp.newt.swt.NewtCanvasSWT;
import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GL2ES2;
import com.jogamp.opengl.GLAutoDrawable;
import com.jogamp.opengl.GLCapabilities;
import com.jogamp.opengl.GLEventListener;
import com.jogamp.opengl.GLException;
import com.jogamp.opengl.GLProfile;
import com.jogamp.opengl.glu.GLU;
import com.jogamp.opengl.util.awt.TextRenderer;
import com.jogamp.opengl.util.gl2.GLUT;

import ij.ImagePlus;
import ij.ImageStack;
import ij.process.ImageProcessor;

public class SpatialStructure implements KeyListener, MouseListener {
	private static SpatialStructure SpatialStructureInstance = null;
	private initRenderer renderer;
	private NewtCanvasSWT canvas;
	private com.eco.bio7.spatial.FPSAnimator animator;
	private GLU glu;
	private GL2 gl;
	private com.jogamp.opengl.util.gl2.GLUT glut;
	private int canvasHeight, canvasWidth;
	private float scaleValue = 1.0f; // scale for the terrain.
	private boolean keys[] = new boolean[256];
	/* The space key is pressed (space + drag rotates the view while a mouse tool is selected) */
	private volatile boolean spaceDown;
	private int prevMouseX = 0;
	private int prevMouseY = 0;
	private float sizeX = 1000;
	private float sizeY = 1000;
	private float sizeZ = 1000;
	private int mouseButton;
	private float transz = 0.0f;
	private float transx = 0.0f;
	private float transy = 0.0f;
	private float rotatx = 0.0f;
	private float rotaty = 0.0f;
	private float rotatz = 0.0f;
	private boolean doRotateZ;
	private boolean doRotateX;
	private boolean doRotateY;
	public ImagePlus imp;
	public ImageProcessor ip;
	public SpatialLoader space = null;
	private IPreferenceStore store;
	private int dox;
	private int doy;
	private static final int DEFAULT_VIEW_DISTANCE = 2000;
	/* The distance of the camera rotated with the mouse (a float: slow drags and the wheel zoom in small steps) */
	private volatile float doz = DEFAULT_VIEW_DISTANCE;
	/* The closest distance of the camera to the center (else the view flips) */
	private static final float MIN_VIEW_DISTANCE = 5f;

	/**
	 * The input of a model of the 3D view (an agent model of the simulation API):
	 * clicks, drags (with Shift) and keys. The positions are pixels of the OpenGL
	 * surface (from the left and from the top, like the measurement tools).
	 */
	public interface ModelInput {
		/** True if the model handles the input ("click", "drag" or "key"). */
		boolean handles(String event);

		/** A click or a drag at the position (surfaceHeight: the height of the OpenGL surface). */
		void pointer(String event, double x, double y, int surfaceHeight);

		/** A key: a character or the name of a special key (as in JavaScript). */
		void key(String key);
	}

	private static volatile ModelInput modelInput;

	/** Sets the model which gets the clicks, drags and keys of the 3D view (null: none). */
	public static void setModelInput(ModelInput input) {
		modelInput = input;
	}

	/* A drag of the model (Shift + drag), the position of the press (a click: released without a movement) */
	private boolean modelDrag;
	private int pressX = Integer.MIN_VALUE, pressY;

	/* The model gets the input (no measurement tool, not in the walkthrough) */
	private ModelInput inputFor(String event) {
		ModelInput in = modelInput;
		return in != null && !walkthrough && clipping.getTool() == Clipping.TOOL_NONE && in.handles(event) ? in : null;
	}

	/* The names of the special keys (as JavaScript), "" for modifier keys, null for the others */
	private static String specialKey(short code) {
		return switch (code) {
		case KeyEvent.VK_LEFT -> "ArrowLeft";
		case KeyEvent.VK_RIGHT -> "ArrowRight";
		case KeyEvent.VK_UP -> "ArrowUp";
		case KeyEvent.VK_DOWN -> "ArrowDown";
		case KeyEvent.VK_ENTER -> "Enter";
		case KeyEvent.VK_ESCAPE -> "Escape";
		case KeyEvent.VK_BACK_SPACE -> "Backspace";
		case KeyEvent.VK_DELETE -> "Delete";
		case KeyEvent.VK_TAB -> "Tab";
		case KeyEvent.VK_SHIFT, KeyEvent.VK_CONTROL, KeyEvent.VK_ALT, KeyEvent.VK_META, KeyEvent.VK_WINDOWS, KeyEvent.VK_CAPS_LOCK, KeyEvent.VK_ALT_GRAPH -> "";
		default -> null;
		};
	}
	// The texture size the view distance was fitted to (0 = no texture)
	private float fitTextureWidth = 0;
	private float fitTextureHeight = 0;
	private float fitTextureDepth = 0;
	/* The volume rendering of ImageJ stacks! */
	private final VolumeRenderer volume = new VolumeRenderer();
	/* The iso surface of ImageJ stacks! */
	private final IsoSurface isoSurface = new IsoSurface();
	private Runnable modelListener;
	/* The clipping of the volume and the iso surface! */
	private final Clipping clipping = new Clipping();
	/* A point cloud (LAS file, see the Point Cloud tab) */
	private final PointCloudLayer pointCloud = new PointCloudLayer();
	private boolean clippingDrag = false;
	/* The measurements of the iso surface and the volume */
	private final Measurement3d measurement;
	{
		/* The mask (cuts) of the clipping is applied to the data! */
		isoSurface.setClipping(clipping);
		volume.setClipping(clipping);
		measurement = new Measurement3d(isoSurface, volume, clipping);
	}
	private int doxv;
	private int doyv = 0;
	private int dozv;
	/* The model of a mesh file (OBJ, STL, PLY or OFF, see the Model tab) */
	public MeshModel model = null;
	/* The error of the last load of the model or null */
	String modelError;
	private static boolean reloadModel;// For the model reload!
	private static boolean walkthrough = false;
	private static long period = 1000000000L;
	/* The horizontal speed of the walkthrough (see the Camera tab) */
	static double SPEED = 2.0;
	/* The camera of the walkthrough and the flythrough */
	private final WalkCamera walkCamera = new WalkCamera();
	public double xCamSplit = 0, yCamSplit = 0, zCamSplit = 0;
	public double xSplitLookAt = 0, ySplitLookAt = 0, zSplitLookAt = 0;
	private boolean mousePressed;
	private boolean forward;
	private boolean backward;
	private boolean up;
	private boolean down;
	public boolean heightMap;
	private boolean loadModel;
	private boolean splitView = false;
	public static HeightMaps hMap;
	public Textures textures;
	private boolean fromOpenGl;
	private long timeBefore = 0;
	private long timeAfter = 0;
	private long timeDiff = 0;
	private long timeCounter = 0;
	private int frameCounter;
	private long fpsTimeAfter;
	private long fpsTimeCounter;
	private long fpsTimeBefore;
	public static boolean step;
	/* The rotation of the view with the mouse: before the drag and the current rotation */
	private Quaternion LastRot = new Quaternion();
	public Quaternion ThisRot = new Quaternion();
	private final Object matrixLock = new Object();
	private float[] matrix = new float[16];
	private ArcBall arcBall;
	public boolean light1 = true;
	public boolean light2;
	public boolean light3;
	public boolean light4;
	public float lightPos1[] = { 0.0f, 1000.0f, 1000.0f, 1.0f };
	public float lightPos2[] = { 1000.0f, 1000.0f, -2000.0f, 1.0f };
	public float lightPos3[] = { 0.0f, 1000.0f, 1000.0f, 1.0f };
	public float lightPos4[] = { 1000.0f, 1000.0f, -2000.0f, 1.0f };
	public boolean showAxes = true;
	public boolean showQuad = true;
	public float gridSize = 50;
	public boolean showGrid = true;
	public boolean layerYZGrid = false;
	public boolean layerXZGrid = false;
	public boolean layerXYGrid = true;
	/* The grids at the far sides of the box (z max, y max, x max) */
	public boolean layerXYGridMax = false;
	public boolean layerXZGridMax = false;
	public boolean layerYZGridMax = false;
	/* A plot view: the grids at all sides of the box (a cage) */
	public boolean plotView = false;
	/* The grid planes of the plot view (behind the data) */
	public boolean plotGridXY = false;
	public boolean plotGridXZ = true;
	public boolean plotGridYZ = true;
	/* The title of the plot view (lines separated with \n, null = no title) */
	public volatile String plotTitle;
	/* The titles of the axes of the plot view (null = X, Y, Z) */
	public volatile String[] plotAxisTitles = new String[3];
	/*
	 * Logarithmic axes of the plot view: the data of the axis are log10 values
	 * and the numbers are the values 10^v (with minor ticks)
	 */
	public volatile boolean[] plotLogAxes = new boolean[3];
	/* The formats of the axis numbers (java.util.Formatter, e.g., "%.2e", null = automatic) */
	public volatile String[] plotNumberFormats = new String[3];
	/*
	 * The values of the axis numbers at the data bounds (x0, x1, y0, y1, z0, z1,
	 * null = the coordinates): the data is drawn in the coordinates of the box
	 */
	public volatile double[] plotAxisRanges;
	/* The categories of the axes of the plot view (the names at 0, 1, 2, ..., null = numbers) */
	public volatile String[][] plotAxisCategories = new String[3][];
	/* The colors of the texts of the plot view (title, numbers, axis titles, legend; -1 = the color of the lines) */
	public volatile int[] plotTextColors = { -1, -1, -1, -1 };
	/* The font families of the texts of the plot view (title, numbers, axis titles, legend; null = Verdana) */
	public volatile String[] plotFonts = new String[4];
	/* The legend of categories (top left) and the color bar (right) of the view or null */
	public volatile PlotLegend plotLegend;
	public volatile PlotLegend plotColorBar;
	/* The font sizes of the plot view (factors, 1 = default): title, axis titles, axis numbers, legends */
	public volatile float[] plotFontScales = { 1, 1, 1, 1 };
	/* The axis orientation overlay in the top right corner */
	public boolean showAxisGizmo = true;
	/**
	 * The automatic rotation of the scene around its vertical axis (z, the height):
	 * on/off and the speed in degrees per second (negative: the other direction).
	 * Not in the walkthrough. The mouse rotation still works (the axis of the turn
	 * is the z axis of the scene).
	 */
	public volatile boolean autoRotate;
	public volatile float autoRotateSpeed = 10f;
	/* The time of the last frame of the automatic rotation (0: not rotating) */
	private long autoRotateLast;
	private final AxisGizmo axisGizmo = new AxisGizmo();
	/* The pixels per point of the canvas (HiDPI, updated when the canvas is resized) */
	private volatile float canvasPixelScale = 1;
	public boolean hold; // Halt the execution;
	public long fpsTimeDiff2;
	public int fpsTimeDiff;
	public int tempFrameCounter;
	public boolean showFramerate = false;
	public long timeDiffTemp;
	public long ufpsTimeCounter;
	public long timeDiffCounter;
	public long timeCounterTemp;
	public long upscount;
	public long upsTimeCounter;
	protected boolean showUpdateFramerate = false;
	public boolean flythrough = false;
	private SpatialScene scene;
	public boolean setup = false;
	public boolean localLight = true;
	protected boolean customCamera = false;
	public boolean stereo = false;
	private static double customCameraCoordinates[] = { 0, 0, 0, 0, 0, 0 };
	private int anaglyphMiddle = -10, anaglyphOffset = 0;
	public boolean backgroundColour = false;
	public float colorBackground[] = { 0.438f, 0.599f, 1.0f, 0.5f };
	public float colorLines[] = { 0.438f, 0.599f, 1.0f, 0.5f };
	public double objModel1Position[] = { 0, 0, 0 };// The *.obj model position
	public double objModel1Rotation[] = { 0, 0, 0 };// The *.obj model rotation
	public double objModel1Scale = 1;// The scale of the model
	/* The window size! */
	private int width;
	private int height;
	protected boolean takeScreenshot = false;
	public boolean renderToImageJ;
	public ImageStack s;
	public ImagePlus plus;
	public boolean createBufferedImage;
	private SpatialView view;
	private static GLAutoDrawable drawable_;
	private TextRenderer textRenderer;
	private boolean stopMovement = false;
	protected boolean lightenedHeightMap = true;
	protected boolean lightenedObjModel = true;
	private Preferences3d pref3d;
	public int splitOriginX;
	public int splitOriginY;
	public int splitHeight;
	public int splitWidth;
	/* The vertical speed of the flythrough (see the Camera tab) */
	public double heightSpeed = 0.1;
	private boolean isSplitPanelDrawing;
	/* False while the second view of a frame is drawn (the small split view or the second eye of the stereo view) */
	private volatile boolean firstViewPass = true;
	public double spatialExtent = 100000.0f;// The perspective variable
	private static int renderImageTo = 500;
	private static int multiplyDragCameraSpeed = 1;
	private int fixedFps = 60;
	public GLWindow glWindow;
	private AxisLabelsRenderer axisLabelsRenderer;
	/* The renderer of a compiled model with an own profile (without the Bio7 scene)! */
	private final ModelRenderer modelRenderer = new ModelRenderer();
	/* The profile of the compiled model (null = the Bio7 scene) */
	private volatile String modelProfile;
	/* A profile which is not available (the Bio7 scene is used) */
	private volatile String rejectedProfile;
	private volatile boolean profileSwitchPending;

	SpatialStructure(SpatialView view) {
		this.view = view;
		SpatialStructureInstance = this;
		renderer = new initRenderer();
		arcBall = new ArcBall(800.0f, 600.0f);

		/*
		 * GLProfile glprofile = GLProfile.getDefault(); canvas = new GLCanvas(new
		 * GLCapabilities(glprofile)); canvas.setSize(new Dimension(canvasWidth,
		 * canvasHeight));
		 */

		GLProfile glprofile = getSceneProfile();

		glWindow = GLWindow.create(capabilities(glprofile));
		// canvas = new GLCanvas(new GLCapabilities(glprofile));

		canvas = new NewtCanvasSWT(view.top, SWT.NO_BACKGROUND, glWindow);
		canvas.setSize(canvasWidth, canvasHeight);
		/* The HiDPI scale (NEWT sizes are pixels on some platforms) for the overlays! */
		canvas.addListener(SWT.Resize, _ -> updateCanvasPixelScale());
		/* A move to a display with another resolution (no resize event of the canvas) */
		canvas.addListener(SWT.ZoomChanged, _ -> updateCanvasPixelScale());
		canvas.addListener(SWT.Show, _ -> updateCanvasPixelScale());
		final Shell canvasShell = canvas.getShell();
		final Listener moveListener = _ -> updateCanvasPixelScale();
		canvasShell.addListener(SWT.Move, moveListener);
		canvas.addListener(SWT.Dispose, _ -> {
			if (!canvasShell.isDisposed()) {
				canvasShell.removeListener(SWT.Move, moveListener);
			}
		});
		/*
		 * Workaround for HiDPI scaling on Windows: NewtCanvasSWT sizes the NEWT window
		 * with the SWT client area in points but NEWT on Windows expects pixels. Our
		 * listeners are called after the NewtCanvasSWT listeners and correct the size!
		 */
		if (Util.getOS().equals("Windows")) {
			Listener hiDpiSizeListener = new Listener() {
				public void handleEvent(Event event) {
					updateHiDpiWindowSize();
				}
			};
			canvas.addListener(SWT.Resize, hiDpiSizeListener);
			canvas.addListener(SWT.Paint, com.eco.bio7.util.SafeEvents.guard("SpatialStructure painting", hiDpiSizeListener));
		}
		// canvas.setData(gldata);

		// glWindow.setSize(new Dimension(canvasWidth, canvasHeight));

		glWindow.addGLEventListener(renderer);

		canvas.setFocus();
		glWindow.addKeyListener(this);
		glWindow.addMouseListener(this);
		glWindow.addWindowListener(activation);
		// canvas.addMouseMotionListener(this);
		// canvas.addMouseWheelListener(this);

		/* Create the custom preferences store! */
		pref3d = new Preferences3d();

		store = Bio7Plugin.getDefault().getPreferenceStore();
		/* Default value for the fps Animator! */
		store.setDefault("fps", true);
		store.setDefault("spatialExtent", 100000.0);
		/* The plot view (the grids at all sides of the box) from the preferences! */
		store.setDefault("plotView", false);
		plotView = store.getBoolean("plotView");
		store.setDefault("showAxisGizmo", true);
		showAxisGizmo = store.getBoolean("showAxisGizmo");
		/* The speed of the automatic rotation (the rotation itself is off at the start) */
		store.setDefault("autoRotateSpeed", 10f);
		autoRotateSpeed = store.getFloat("autoRotateSpeed");
		/* Get the split view coordinates from the preferences! */
		pref3d.getSplitViewCameraValues();

		/* Get the model coordinates from the preferences! */
		pref3d.getModelValues();
		/* Load the default spatial extent of the space! */
		spatialExtent = store.getDouble("spatialExtent");
		hMap = new HeightMaps();
		textures = new Textures(hMap);
		textures.createNewTexture = true;

		walkCamera.reset();
	}

	/*
	 * The capabilities of the 3D window: a depth buffer with 24 bits (the default of
	 * JOGL is 16 bits: close surfaces can't be separated at a distance). Without
	 * it the closest available format is chosen.
	 */
	private static GLCapabilities capabilities(GLProfile profile) {
		GLCapabilities capabilities = new GLCapabilities(profile);
		capabilities.setDepthBits(24);
		return capabilities;
	}

	/**
	 * Returns the OpenGL profile of the Bio7 scene: the newest compatibility
	 * profile with the fixed function pipeline (e.g., OpenGL 4 on Windows and
	 * Linux, OpenGL 2.1 on macOS) or the default profile (see the preference
	 * "openglMaxCompatible").
	 * 
	 * @return the profile
	 */
	public static GLProfile getSceneProfile() {
		IPreferenceStore prefs = Bio7Plugin.getDefault().getPreferenceStore();
		prefs.setDefault("openglMaxCompatible", true);
		if (prefs.getBoolean("openglMaxCompatible")) {
			try {
				GLProfile profile = GLProfile.getMaxFixedFunc(true);
				if (profile != null && profile.isGL2()) {
					return profile;
				}
			} catch (GLException e) {
				System.out.println("No compatibility profile available: " + e.getMessage());
			}
		}
		return GLProfile.getDefault();
	}

	/* The profile requested by the compiled model (null = the Bio7 scene)! */
	private String requestedProfile() {
		Model eco = Compiled.getModel();
		if (eco == null) {
			return null;
		}
		String profile;
		try {
			profile = eco.getGLProfile();
		} catch (RuntimeException e) {
			e.printStackTrace();
			return null;
		}
		return profile != null && !profile.equals(rejectedProfile) ? profile : null;
	}

	/*
	 * Called in the OpenGL thread: true if the compiled model requests another
	 * profile (the OpenGL window is created again in the SWT thread)!
	 */
	private boolean profileChanged() {
		if (profileSwitchPending) {
			return true;
		}
		String requested = requestedProfile();
		if (java.util.Objects.equals(requested, modelProfile)) {
			return false;
		}
		profileSwitchPending = true;
		Display.getDefault().asyncExec(() -> switchProfile(requested));
		return true;
	}

	/* Creates the OpenGL window with the profile (null = the Bio7 scene)! */
	private void switchProfile(String profileName) {
		try {
			if (canvas.isDisposed()) {
				return;
			}
			GLProfile profile;
			if (profileName == null) {
				profile = getSceneProfile();
			} else {
				try {
					profile = GLProfile.get(profileName);
				} catch (GLException e) {
					/* Not available: the Bio7 scene */
					rejectedProfile = profileName;
					System.out.println("The OpenGL profile " + profileName + " of the model is not available: " + e.getMessage());
					return;
				}
			}
			GLWindow oldWindow = glWindow;
			if (animator != null) {
				animator.remove(oldWindow);
			}
			GLWindow window = GLWindow.create(capabilities(profile));
			window.addGLEventListener(profileName == null ? renderer : modelRenderer);
			window.addKeyListener(this);
			window.addMouseListener(this);
			window.addWindowListener(activation);
			modelProfile = profileName;
			glWindow = window;
			canvas.setNEWTChild(window);
			oldWindow.destroy();
			if (animator != null) {
				animator.add(window);
			}
			System.out.println("3D view: OpenGL profile " + profile.getName()
					+ (profileName == null ? " (Bio7 scene)" : " (model without the Bio7 scene)"));
		} finally {
			profileSwitchPending = false;
		}
	}

	/**
	 * Creates the OpenGL context of the Bio7 scene again, e.g., after the
	 * preference "openglMaxCompatible" was changed (not if a compiled model has
	 * an own profile).
	 */
	public void recreateSceneContext() {
		if (modelProfile == null && !profileSwitchPending) {
			profileSwitchPending = true;
			Display.getDefault().asyncExec(() -> switchProfile(null));
		}
	}

	/**
	 * Returns true if the compiled model renders with an own profile without the
	 * Bio7 scene (see Model.getGLProfile).
	 * 
	 * @return true if the model has an own profile
	 */
	public boolean isModelProfile() {
		return modelProfile != null;
	}

	/* Unbinds the shader program, the vertex array and the buffers of a model! */
	private static void resetModelState(GL gl) {
		if (gl.isGL2ES2()) {
			GL2ES2 es2 = gl.getGL2ES2();
			es2.glUseProgram(0);
			if (gl.isFunctionAvailable("glBindVertexArray")) {
				gl.getGL2ES3().glBindVertexArray(0);
			}
		}
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
		gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, 0);
		gl.glActiveTexture(GL.GL_TEXTURE0);
	}

	/*
	 * The renderer of a compiled model with an own profile (see
	 * Model.getGLProfile): only the model draws (without the Bio7 scene)!
	 */
	private class ModelRenderer implements GLEventListener {

		public void init(GLAutoDrawable drawable) {
			drawable.getGL().setSwapInterval(0);
			drawable_ = drawable;
			Model eco = Compiled.getModel();
			if (eco != null) {
				try {
					eco.setup(drawable);
				} catch (RuntimeException e) {
					e.printStackTrace();
				}
			}
		}

		public void display(GLAutoDrawable drawable) {
			if (profileChanged()) {
				return;
			}
			/* The step timing of the control panel (canStep)! */
			renderer.getFps(drawable);
			Model eco = Compiled.getModel();
			if (eco == null) {
				return;
			}
			try {
				if (setup) {
					setup = false;
					eco.setup(drawable);
				}
				if (fromOpenGl) {
					eco.run(drawable);
				}
			} catch (RuntimeException e) {
				e.printStackTrace();
			}
		}

		public void reshape(GLAutoDrawable drawable, int x, int y, int width, int height) {
			drawable.getGL().glViewport(0, 0, width, Math.max(1, height));
		}

		public void dispose(GLAutoDrawable drawable) {
		}
	}

	/*
	 * The scale of the pixels of the view for the axis orientation overlay (its
	 * viewport is sized in pixels). On macOS the size of the NEWT window is in points
	 * and its surface in pixels: their ratio is the current scale, also after the
	 * window has been moved to a display with another resolution (the size of the
	 * canvas in points doesn't change, so there is no resize event). On the other
	 * platforms the scale of SWT is used (updated, e.g., by a zoom change event).
	 */
	private float overlayPixelScale() {
		if (Util.getOS().equals("Mac") && glWindow != null) {
			int w = glWindow.getWidth(), sw = glWindow.getSurfaceWidth();
			if (w > 0 && sw > 0) {
				return sw / (float) w;
			}
		}
		return canvasPixelScale;
	}

	private void updateCanvasPixelScale() {
		if (canvas.isDisposed()) {
			return;
		}
		Rectangle points = canvas.getClientArea();
		Rectangle pixels = SWTAccessor.getClientAreaInPixels(canvas);
		if (points.width > 0 && pixels.width > 0) {
			canvasPixelScale = pixels.width / (float) points.width;
		}
	}

	/* Resize the NEWT window to the client area of the canvas in pixels! */
	private void updateHiDpiWindowSize() {
		/*
		 * Only resize when the NEWT window is embedded as a child. During a reparent
		 * operation the NEWT window is temporarily a top-level window and a resize would
		 * show it in the taskbar!
		 */
		if (canvas.isDisposed() || glWindow.isFullscreen() || !glWindow.isNativeValid() || glWindow.getParent() == null) {
			return;
		}
		Rectangle pixelArea = SWTAccessor.getClientAreaInPixels(canvas);
		if (pixelArea.width > 0 && pixelArea.height > 0 && (glWindow.getWidth() != pixelArea.width || glWindow.getHeight() != pixelArea.height)) {
			glWindow.setSize(pixelArea.width, pixelArea.height);
		}
	}

	public class initRenderer implements GLEventListener {

		public void init(GLAutoDrawable drawable) {

			gl = drawable.getGL().getGL2();
			/* Switch off to wait for the monitor to refresh! */
			gl.setSwapInterval(0);
			glu = new GLU();
			glut = new GLUT();
			drawable_ = drawable;
			width = drawable.getSurfaceWidth();
			height = drawable.getSurfaceHeight();

			setSplitScreenSize(0, 0, width / 3, height / 3);
			/*
			 * Reload the textures and objects in the custom method(avoid crashes)thread!
			 */
			GlSetup();
			Font font = new Font("Verdana", Font.BOLD, 12);
			textRenderer = new TextRenderer(font, true, false);
			space = new SpatialLoader(gl);
			scene = new SpatialScene();
			/* A new context: the axis numbers stay enabled, a (stored) plot view with the numbers */
			boolean numbers = axisLabelsRenderer != null && axisLabelsRenderer.isEnabled();
			axisLabelsRenderer = new AxisLabelsRenderer(0, 1000, 0, 1000, 0, 1000);
			axisLabelsRenderer.setEnabled(numbers || plotView);
			/* A new context: the volume texture is created again! */
			volume.contextLost();
			isoSurface.contextLost();
			textures.createTexture(gl,drawable);
			addLight(gl);
			/* Load the.obj model from the path! */
			if (loadModel) {
				space.loadObjModel();// loads the model from an object file!
				notifyModelListener();
			}

			gl.glClearColor(colorBackground[0], colorBackground[1], colorBackground[2], colorBackground[3]);
			gl.glClearDepth(1.0f);

			gl.glDepthFunc(GL2.GL_LEQUAL);
			gl.glEnable(GL2.GL_DEPTH_TEST);
			gl.glShadeModel(GL_SMOOTH);
			gl.glHint(GL2.GL_PERSPECTIVE_CORRECTION_HINT, GL2.GL_NICEST);

			gl.glEnable(GL2.GL_BLEND);
			gl.glBlendFunc(GL2.GL_SRC_ALPHA, GL2.GL_ONE_MINUS_SRC_ALPHA);
			/* Enable the alpha test */
			gl.glEnable(GL_ALPHA_TEST);
			gl.glAlphaFunc(GL_GREATER, 0); // Render if alpha > 0

			gl.glLightModelf(GL_LIGHT_MODEL_TWO_SIDE, 0);

			// Set the lines are antialiased
			gl.glEnable(GL_POINT_SMOOTH);
			gl.glEnable(GL2.GL_LINE_SMOOTH);

			gl.glHint(GL2.GL_LINE_SMOOTH_HINT, GL2.GL_NICEST);
			gl.glLineWidth(1.0f);

			if (animator == null) {
				/* Default fps to avoid unnecessary loops! */
				if (pref3d.isFixedFps()) {

					Display display = PlatformUI.getWorkbench().getDisplay();
					display.syncExec(new Runnable() {

						public void run() {
							fixedFps = store.getInt("fixedFps");
						}
					});
					animator = new com.eco.bio7.spatial.FPSAnimator(drawable, fixedFps, true);

				} else {
					animator = new com.eco.bio7.spatial.FPSAnimator(drawable, 60, true);
				}
				//

				animator.start();

			}

		}

		private void addLight(GL2 gl)

		{

			gl.glEnable(GL_LIGHTING);
			gl.glEnable(GL_LIGHT0);

			float[] whiteLight = { 1.0f, 1.0f, 1.0f, 1.0f }; // bright white

			gl.glLightfv(GL_LIGHT0, GL_DIFFUSE, whiteLight, 0);

			gl.glLightfv(GL_LIGHT1, GL_DIFFUSE, whiteLight, 0);
			gl.glLightfv(GL_LIGHT2, GL_DIFFUSE, whiteLight, 0);
			gl.glLightfv(GL_LIGHT3, GL_DIFFUSE, whiteLight, 0);

			lightPosition(gl);
		}

		public void switchLight(GL2 gl) {
			if (light1) {
				gl.glEnable(GL_LIGHT0);
			} else {
				gl.glDisable(GL_LIGHT0);
			}
			if (light2) {
				gl.glEnable(GL_LIGHT1);
			} else {
				gl.glDisable(GL_LIGHT1);
			}
			if (light3) {
				gl.glEnable(GL_LIGHT2);
			} else {
				gl.glDisable(GL_LIGHT2);
			}
			if (light4) {
				gl.glEnable(GL_LIGHT3);
			} else {
				gl.glDisable(GL_LIGHT3);
			}

		}

		private void lightPosition(GL2 gl) {
			gl.glLightfv(GL_LIGHT0, GL_POSITION, lightPos1, 0);
			gl.glLightfv(GL_LIGHT1, GL_POSITION, lightPos2, 0);
			gl.glLightfv(GL_LIGHT2, GL_POSITION, lightPos3, 0);
			gl.glLightfv(GL_LIGHT3, GL_POSITION, lightPos4, 0);
		}

		public void upsrate(GLAutoDrawable drawable) {

			textRenderer.beginRendering(drawable.getSurfaceWidth(), drawable.getSurfaceHeight());
			textRenderer.setColor(0, 0, 0, 1);

			textRenderer.draw("Step Fps: " + timeCounterTemp, 0, 20);

			textRenderer.endRendering();
		}

		/* The rotation is handled here! */
		void reset() {
			synchronized (matrixLock) {
				LastRot.setIdentity(); // Reset Rotation
				ThisRot.setIdentity(); // Reset Rotation
			}
		}

		void startDrag(Point MousePt) {
			synchronized (matrixLock) {
				LastRot.set(ThisRot);
			}
			arcBall.click(MousePt);
		}

		void drag(Point MousePt) {
			Quaternion ThisQuat = new Quaternion();

			arcBall.drag(MousePt, ThisQuat);
			// Rotation as quaternion
			synchronized (matrixLock) {
				/* The rotation of the drag after the rotation before the drag */
				ThisRot.mul(ThisQuat, LastRot);

			}
		}

		public void display(GLAutoDrawable drawable) {
			/* The compiled model requests an own profile (without the Bio7 scene)! */
			if (profileChanged()) {
				return;
			}
			/* Before the cameras of the frame (e.g., a model takes the state of the frame and sets the custom camera) */
			Runnable frameStart = beforeFrame;
			if (frameStart != null) {
				try {
					frameStart.run();
				} catch (RuntimeException e) {
					e.printStackTrace();
				}
			}
			gl = drawable.getGL().getGL2();
			gl.glClear(GL2.GL_COLOR_BUFFER_BIT | GL2.GL_DEPTH_BUFFER_BIT);
			if (backgroundColour) {

				gl.glClearColor(colorBackground[0], colorBackground[1], colorBackground[2], colorBackground[3]);

				backgroundColour = false;

			}
			synchronized (matrixLock) {
				ThisRot.get(matrix);
			}
			autoRotate();

			if (localLight == false) {
				lightPosition(gl);

				switchLight(gl);
			}

			width = drawable.getSurfaceWidth();
			height = drawable.getSurfaceHeight();

			arcBall.setBounds((float) width, (float) height);

			gl.glScalef(scaleValue, scaleValue, scaleValue);

			if (splitView) {

				getFps(drawable);
				gl.glViewport(0, 0, width, height);

				gl.glLoadIdentity();
				isSplitPanelDrawing = false;
				views(drawable, 1);

				gl.glEnable(GL2.GL_SCISSOR_TEST);
				gl.glScissor(splitOriginX, splitOriginY, splitWidth, splitHeight);

				gl.glClear(GL2.GL_COLOR_BUFFER_BIT | GL2.GL_DEPTH_BUFFER_BIT);
				gl.glDisable(GL2.GL_SCISSOR_TEST);

				gl.glViewport(splitOriginX, splitOriginY, splitWidth, splitHeight);

				gl.glLoadIdentity();
				isSplitPanelDrawing = true;
				/* The second view of the frame: no step of the model, no move of the walkthrough */
				firstViewPass = false;
				views(drawable, 2);
				firstViewPass = true;
				/* Render the results to an image or to images! */
				// renderImages();

			}

			else {// The view - not splitted!
				isSplitPanelDrawing = false;

				if (stereo) {

					gl.glColorMask(true, false, false, true);
					gl.glViewport(anaglyphMiddle - anaglyphOffset, 0, width, height);
					gl.glScissor(anaglyphMiddle - anaglyphOffset, 0, width, height);
					gl.glLoadIdentity();
					views(drawable, 0);

					gl.glColorMask(false, true, true, true);
					gl.glViewport(0, 0, width, height);
					gl.glScissor(0, 0, width, height);
					gl.glLoadIdentity();
					/* The second eye of the frame: no step of the model, no move of the walkthrough */
					firstViewPass = false;
					views(drawable, 0);
					firstViewPass = true;

				} else {
					gl.glColorMask(true, true, true, true);
					gl.glViewport(0, 0, width, height);
					gl.glLoadIdentity();

					views(drawable, 0);
				}
				/* Render the results to an image or to images! */
				// renderImages();

				getFps(drawable);

			}
			/*
			 * The axis orientation overlay in the top right corner (like in Blender) with
			 * the current scale of the display (also after a move of the window to a
			 * display with another resolution)!
			 */
			/* Not in the image of the view (see Plot3D.viewImage, e.g., for a map) */
			if (showAxisGizmo && !Plot3D.capturePending()) {
				axisGizmo.render(gl, width, height, overlayPixelScale());
			}
			/* The texts are created again for a display with another resolution */
			if (scene != null) {
				scene.setSurfaceScale(overlayPixelScale());
			}
			/* The title of the plot view at the top of the view */
			String title = plotTitle;
			if (title != null && !title.isBlank() && scene != null) {
				scene.setTextColors(plotTextColors);
				scene.setFonts(plotFonts);
				scene.drawPlotTitle(gl, title, width, height, canvasPixelScale, plotFontScales[0]);
			} else if (scene != null) {
				scene.noPlotTitle();
			}
			/* The legend and the color bar */
			PlotLegend legend = plotLegend, colorBar = plotColorBar;
			if ((legend != null || colorBar != null) && scene != null) {
				scene.setTextColors(plotTextColors);
				scene.setFonts(plotFonts);
				scene.drawLegends(gl, legend, colorBar, width, height, canvasPixelScale, plotFontScales[3]);
			}
			/* The image of the frame if requested (see Plot3D.viewImage) */
			Plot3D.captureFrame(drawable);

		}

		/*
		 * private void renderImages() {
		 * 
		 * If true takes a screenshot! if (takeScreenshot) { if
		 * (CanvasView.getCanvas_view() != null) { takeScreenshot(); takeScreenshot =
		 * false; } }
		 * 
		 * if (createBufferedImage) { if (CanvasView.getCanvas_view() != null) {
		 * 
		 * BufferedImage im = null;// = Screenshot.readToBufferedImage(width, height);
		 * imp = new ImagePlus("Spatial", im); ip = imp.getProcessor(); s = new
		 * ImageStack(width, height);
		 * 
		 * s.addSlice(null, ip); s.addSlice(null, ip); plus = new ImagePlus("Stack", s);
		 * // We make it visible! plus.show(); // imp.show();
		 * 
		 * createBufferedImage = false; } }
		 * 
		 * if (renderToImageJ) {
		 * 
		 * renderToImageJ();
		 * 
		 * } }
		 */

		/*
		 * The automatic rotation: the angle around the z axis of the scene grows with
		 * the time (the same speed at each frame rate; a pause of the rendering, e.g.,
		 * a hidden view, is no jump)
		 */
		private void autoRotate() {
			long now = System.nanoTime();
			if (!autoRotate || walkthrough) {
				autoRotateLast = 0;
				return;
			}
			if (autoRotateLast != 0) {
				float seconds = Math.min(0.25f, (now - autoRotateLast) / 1e9f);
				rotatz = (rotatz + autoRotateSpeed * seconds) % 360f;
			}
			autoRotateLast = now;
		}

		private void views(GLAutoDrawable drawable, int view) {

			viewPerspective(view);// According to selected view mode change
			// the camera!

			/*
			 * A camera copied from the walkthrough (or the flythrough) shows the scene
			 * like in the walkthrough (without the rotation of the mouse)
			 */
			final boolean walkFrame = isWalkFrame(view);
			if (walkFrame && !walkthrough) {
				gl.glPushMatrix();
				gl.glRotatef(-90.0f, 1.0f, 0.0f, 0.0f);
			} else {
				gl.glTranslatef(transx, transy, transz);
				gl.glPushMatrix();
				gl.glMultMatrixf(matrix, 0);

				gl.glRotatef(rotatx, 1.0f, 0.0f, 0.0f);

				gl.glRotatef(rotaty, 0.0f, 1.0f, 0.0f);

				gl.glRotatef(rotatz, 0.0f, 0.0f, 1.0f);
			}
			gl.glScalef(scaleValue, scaleValue, scaleValue);// here you can
			/*
			 * In octant mode rotate around the center of the grid axes (with a texture
			 * around the center of the image)!
			 */
			double[] data = getTextureExtent() == null ? dataBounds : null;
			if (!walkFrame && data != null) {
				/* The data of a model (e.g., a script) in the center of the view, scaled to the default size */
				double scale = getDataScale();
				gl.glScaled(scale, scale, scale);
				gl.glTranslated(-(data[0] + data[1]) / 2, -(data[2] + data[3]) / 2, -(data[4] + data[5]) / 2);
			} else if (!walkFrame && !HeightMaps.isCartesian()) {
				float centerZ;
				float[] stack = getStackExtent();
				if (stack != null) {
					centerZ = stack[2] / 2.0f;
				} else {
					centerZ = getTextureExtent() != null ? 0 : sizeZ / 2.0f;
				}
				gl.glTranslatef(-getAxisSizeX() / 2.0f, -getAxisSizeY() / 2.0f, -centerZ);
			}
			if (stereo) {
				gl.glClear(GL2.GL_COLOR_BUFFER_BIT | GL2.GL_DEPTH_BUFFER_BIT);
				gl.glDepthMask(true);
			}

			if (localLight) {
				lightPosition(gl);
				switchLight(gl);
			}

			if (textures.createNewTexture) {

				textures.createTexture(gl,drawable);
				textures.createNewTexture = false;
			}
			fitViewToTexture();
			drawSpace(gl,drawable);

			/* Load the.obj model from the path! */
			if (reloadModel) {
				space.loadObjModel();
				reloadModel = false;
				notifyModelListener();
			}
			if (loadModel && model != null) {
				gl.glPushMatrix();
				gl.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);

				gl.glTranslated(objModel1Position[0], objModel1Position[1], objModel1Position[2]);
				gl.glRotated(objModel1Rotation[0], 1, 0, 0);
				gl.glRotated(objModel1Rotation[1], 0, 1, 0);
				gl.glRotated(objModel1Rotation[2], 0, 0, 1);
				gl.glScaled(objModel1Scale, objModel1Scale, objModel1Scale);
				gl.glPushAttrib(GL2.GL_ENABLE_BIT);
				/* The scale also scales the normals (too bright or too dark lighting)! */
				gl.glEnable(GL2.GL_NORMALIZE);
				/* Switch if the model should be affected by the light! */
				if (lightenedObjModel == false) {
					gl.glDisable(GL_LIGHTING);
				} else {
					gl.glEnable(GL_LIGHTING);
				}
				model.draw(gl);
				gl.glPopAttrib();
				gl.glPopMatrix();

			}

			/* The movement of the walkthrough keys (once per frame, not again in the second view) */
			if (walkthrough && firstViewPass) {
				if (forward) {
					walkCamera.move(SPEED, flythrough, heightSpeed);
				} else if (backward) {
					walkCamera.move(-SPEED, false, 0);
				} else if (up) {
					walkCamera.rise(WalkCamera.RISE_STEP + heightSpeed);
				} else if (down) {
					walkCamera.rise(-(WalkCamera.RISE_STEP + heightSpeed));
				}
			}

			if (setup) {
				GlSetup();
				setup = false;
			}

			ecoMain();

			/* A plot of the plot API (see Plot3D, also without a running model) */
			try {
				Plot3D.render(gl, glut, SpatialStructure.this);
			} catch (RuntimeException e) {
				e.printStackTrace();
			}

			/*
			 * The iso surface and the transparent volume after the opaque objects, with
			 * the clipping (box and plane) and the slice of the cutting plane!
			 */
			boolean cartesian = HeightMaps.isCartesian();
			double[] bounds = clippingBounds(cartesian);
			/* For the mouse tools (eraser, plane) of the clipping */
			int[] dataSize = isoSurface.isDisplayed() ? isoSurface.getDataSize() : volume.getDataSize();
			if (dataSize != null) {
				clipping.setDataSize(dataSize[0], dataSize[1], dataSize[2]);
			}
			/* Without a stack the clipping box and the plane cut the point cloud */
			double[] clipBounds = bounds != null ? bounds
					: pointCloud.isDisplayed() ? pointCloud.getSceneBounds(SpatialStructure.this, cartesian) : null;
			clipping.setView(gl, clipBounds, HeightMaps.isFlipVertically());
			if (clipping.isSlice() && bounds != null) {
				volume.renderSlice(gl, cartesian, clipping.planePolygon(bounds));
			}
			/* A cut mesh is closed (no clip planes needed)! */
			boolean cutMesh = clipping.isCutMesh();
			if (cutMesh) {
				isoSurface.render(gl, cartesian);
			}
			clipping.begin(gl, clipBounds);
			pointCloud.render(gl, SpatialStructure.this, cartesian,
					glWindow.getSurfaceWidth() / (float) Math.max(1, glWindow.getWidth()));
			if (!cutMesh) {
				isoSurface.render(gl, cartesian);
			}
			volume.render(gl, cartesian);
			/* A detail of a pyramid (instead of the displayed surface in the clipping box) */
			measurement.renderDetail(gl, bounds, HeightMaps.isFlipVertically());
			clipping.end(gl);
			if (clipBounds != null && clipping.isPlaneEnabled()) {
				clipping.drawOutline(gl, clipBounds);
			}
			measurement.render(gl, bounds, HeightMaps.isFlipVertically(), cartesian,
					glWindow.getSurfaceWidth() / (float) Math.max(1, glWindow.getWidth()));

			gl.glPopMatrix();
			gl.glFlush();

		}

		private void viewPerspective(int view) {
			if (walkthrough) {
				LastRot.setIdentity(); // Reset Rotation
				ThisRot.setIdentity(); // Reset Rotation
				ThisRot.get(matrix);
				rotatx = -90.0f;
				rotaty = 0.0f;
				rotatz = 0.0f;
				transx = 0.0f;
				transy = 0.0f;
				if (localLight) {
					lightPosition(gl);

					switchLight(gl);
				}
			}
			switch (cameraOf(view)) {
			case CAMERA_WALK: {
				double[] c = walkCamera.getCamera();
				glu.gluLookAt(c[0], c[1], c[2], c[3], c[4], c[5], 0, 1, 0);
				break;
			}
			case CAMERA_CUSTOM:
				glu.gluLookAt(customCameraCoordinates[0], customCameraCoordinates[1], customCameraCoordinates[2],
						customCameraCoordinates[3], customCameraCoordinates[4], customCameraCoordinates[5], 0, 1, 0);
				break;
			case CAMERA_SPLIT:
				glu.gluLookAt(xCamSplit, yCamSplit, zCamSplit, xSplitLookAt, ySplitLookAt, zSplitLookAt, 0, 1, 0);
				break;
			case CAMERA_MAIN:
				glu.gluLookAt(mainCameraCoordinates[0], mainCameraCoordinates[1], mainCameraCoordinates[2],
						mainCameraCoordinates[3], mainCameraCoordinates[4], mainCameraCoordinates[5], 0, 1, 0);
				break;
			default:
				/* The camera rotated with the mouse */
				glu.gluLookAt(dox, doy, doz, 0, 0, 0, 0, 1, 0);
			}
		}

		private void drawQuad() {
			if (showQuad) {
				scene.drawQuadLines(gl, getSpatialStructureInstance());
			}
		}

		/*
		 * private void takeScreenshot() { BufferedImage im = null;//
		 * Screenshot.readToBufferedImage(width, height); ImagePlus imp = new
		 * ImagePlus("Spatial", im); imp.show();
		 * 
		 * }
		 */

		/*
		 * private void renderToImageJ() {
		 * 
		 * if (CanvasView.getCanvas_view() != null) {
		 * 
		 * if (s.getWidth() == width && s.getHeight() == height) { if (s.getSize() <
		 * renderImageTo) { BufferedImage im = null;//
		 * Screenshot.readToBufferedImage(width, height);
		 * 
		 * ImagePlus imp = new ImagePlus("Spatial", im);
		 * 
		 * ImageProcessor ip = imp.getProcessor();
		 * 
		 * s.addSlice(null, ip); StackWindow sw = (StackWindow)
		 * WindowManager.getCurrentWindow(); if (sw != null) { sw.updateSliceSelector();
		 * } else { renderToImageJ = false; Options3d.setRenderImageJFrames(true);
		 * 
		 * }
		 * 
		 * } else { renderToImageJ = false; Options3d.setRenderImageJFrames(true);
		 * 
		 * }
		 * 
		 * } else { renderToImageJ = false; Options3d.setRenderImageJFrames(true);
		 * 
		 * } } else { renderToImageJ = false; Options3d.setRenderImageJFrames(true);
		 * 
		 * } }
		 */

		public void GlSetup() {

			Model eco = Compiled.getModel();
			if (eco != null) {
				try {
					eco.setup(gl, glu, glut);
					eco.setup(drawable_);
				} catch (RuntimeException e) {

					e.printStackTrace();
				}
				resetModelState(gl);
			}

		}

		private void ecoMain() {
			if (fromOpenGl) {
				Model eco = Compiled.getModel();
				if (eco != null) {
					try {
						eco.run(gl, glu, glut);
						eco.run(drawable_);
					} catch (RuntimeException e) {
						eco = null;
						e.printStackTrace();
					}
					resetModelState(gl);

				}
			}
		}

		/* Some frame rate calculations! */
		public void getFps(GLAutoDrawable drawable) {
			fpsTimeBefore = System.nanoTime();
			timeBefore = fpsTimeBefore;
			/** **************************************** */

			timeDiff = timeBefore - timeAfter;

			upsTimeCounter += timeDiff;

			if (upsTimeCounter >= 1000000000L) {
				timeCounterTemp = upscount;
				upscount = 0;
				upsTimeCounter = 0;

			}

			if (timeCounter >= period) { //
				if (hold == true) {
					step = false;
				} else {
					step = true;
					upscount++;

				}

				timeCounter = 0;

			} else {
				timeCounter += timeDiff;
				step = false;

			}

			/* The text is not drawn with the profile of a model (no fixed function)! */
			boolean scene = modelProfile == null;
			if (showUpdateFramerate && scene) {
				upsrate(drawable);
			}
			/** ************************************************** */
			if (showFramerate && scene) {
				textRenderer.beginRendering(drawable.getSurfaceWidth(), drawable.getSurfaceHeight());
				textRenderer.setColor(0, 0, 0, 1);

				fpsTimeDiff2 = fpsTimeBefore - fpsTimeAfter;

				if (fpsTimeCounter >= 1000000000L) { //

					textRenderer.draw("Fps: " + frameCounter, 0, 5);
					tempFrameCounter = frameCounter;
					fpsTimeCounter = 0;
					frameCounter = 0;

				} else {
					fpsTimeCounter += fpsTimeDiff2;
					frameCounter++;
					textRenderer.draw("Fps: " + tempFrameCounter, 0, 5);
				}

				textRenderer.endRendering();
			}
			fpsTimeAfter = System.nanoTime();
			/** ********************************** */
			timeAfter = fpsTimeAfter;
		}

		public void framerate(GLAutoDrawable drawable) {

		}

		public void reshape(GLAutoDrawable drawable, int xstart, int ystart, int width, int height) {

			final GL2 gl = drawable.getGL().getGL2();
			final GLU glu = new GLU();
			setSplitScreenSize(0, 0, width / 3, height / 3);
			if (height <= 0)
				height = 1;
			float h = (float) width / (float) height;
			gl.glViewport(0, 0, width, height);
			gl.glMatrixMode(GL_PROJECTION);
			gl.glLoadIdentity();
			glu.gluPerspective(45.0f, h, 1.0, spatialExtent);
			gl.glMatrixMode(GL_MODELVIEW);
			gl.glLoadIdentity();

		}

		public void displayChanged(GLAutoDrawable drawable, boolean modeChanged, boolean deviceChanged) {
		}

		@Override
		public void dispose(GLAutoDrawable arg0) {
			// TODO Auto-generated method stub

		}

	}

	public BufferedImage getImage() {
		BufferedImage im = null;// Screenshot.readToBufferedImage(width, height);
		return im;
	}

	public void keyReleased(KeyEvent evt) {
		/*
		 * Changed for newt. Enabled auto repeat, see:
		 * https://jogamp.org/deployment/webstart/javadoc/jogl/javadoc/com/jogamp/newt/
		 * event/KeyListener.html#keyReleased(com.jogamp.newt.event.KeyEvent)!
		 */
		if (evt.isAutoRepeat()) {
			return;
		}
		SpatialEvents.setKeyReleased(true);
		SpatialEvents.setKeyReleaseEvent(evt);

		keys[evt.getKeyCode()] = false;
		if (evt.getKeyCode() == KeyEvent.VK_SPACE) {
			spaceDown = false;
		}
		/* Release the movement keys for the walkthrough! */
		doRotateX = false;
		doRotateY = false;
		doRotateZ = false;
		forward = false;
		backward = false;
		up = false;
		down = false;
	}

	public void keyPressed(KeyEvent evt) {
		SpatialEvents.setKeyPressed(true);
		SpatialEvents.setKeyPressEvent(evt);
		/* A model with key(): the keys go to the model (not to the shortcuts of the view) */
		ModelInput keyInput = evt.isMetaDown() || evt.isControlDown() ? null : inputFor("key");
		if (keyInput != null) {
			String special = specialKey(evt.getKeyCode());
			char c = evt.getKeyChar();
			String key = special != null ? (special.isEmpty() ? null : special) : (c >= ' ' && c != 127 && c != 0xFFFF ? String.valueOf(c) : null);
			if (key != null) {
				keyInput.key(key);
			}
			return;
		}

		if (evt.getKeyCode() == KeyEvent.VK_SPACE) {
			/* Space + drag rotates the view while a mouse tool is selected */
			spaceDown = true;
		}
		/* Cmd/Ctrl + Z: undo the removal of a part of the iso surface, with Shift (or Cmd/Ctrl + Y): redo */
		/*
		 * The typed character decides (the key code is the position of the key on a
		 * US keyboard: on a German keyboard the key Z has the code of Y); without a
		 * character the key code
		 */
		char keyChar = Character.toLowerCase(evt.getKeyChar());
		boolean letter = keyChar >= 'a' && keyChar <= 'z';
		boolean undoKey = letter ? keyChar == 'z' : evt.getKeyCode() == KeyEvent.VK_Z;
		boolean redoKey = letter ? keyChar == 'y' : evt.getKeyCode() == KeyEvent.VK_Y;
		if ((evt.isMetaDown() || evt.isControlDown()) && (undoKey || redoKey)) {
			/* (Also the menu of the workbench may handle the key: once) */
			if (redoKey || evt.isShiftDown()) {
				SurfaceUndo.redo();
			} else {
				SurfaceUndo.undo();
			}
			return;
		}
		if (walkthrough == false) {
			int keyCode = evt.getKeyCode();
			switch (keyCode) {
			case KeyEvent.VK_LEFT:
				transx--;
				break;
			case KeyEvent.VK_RIGHT:
				transx++;
				break;
			case KeyEvent.VK_UP:
				transy--;
				break;
			case KeyEvent.VK_DOWN:
				transy++;
				break;
			case KeyEvent.VK_X:
				doRotateX = true;
				break;
			case KeyEvent.VK_Y:
				doRotateY = true;
				break;
			case KeyEvent.VK_Z:
				doRotateZ = true;
				break;
			case KeyEvent.VK_T:

				break;
			case KeyEvent.VK_A:
				dox++;
				break;
			case KeyEvent.VK_S:
				doy++;
				break;
			case KeyEvent.VK_D:
				doz = doz + 10;
				break;
			case KeyEvent.VK_F:
				doxv = doxv + 10;
				break;
			case KeyEvent.VK_G:
				doyv = doyv + 10;
				break;
			case KeyEvent.VK_H:
				dozv = dozv + 10;
				break;
			case KeyEvent.VK_DELETE:
			case KeyEvent.VK_BACK_SPACE:
				/* The active point of the selected measurement (Shift: the measurement) is deleted */
				final boolean whole = evt.isShiftDown();
				new Thread(() -> measurement.deleteSelected(whole), "Delete Measurement Point").start();
				break;
			case KeyEvent.VK_ESCAPE:
				if (glWindow.isFullscreen()) {
					view.recreateGLCanvas();
				} else if (Clipping.isMeasureTool(clipping.getTool())) {
					/* Escape switches the measurement tool off (the mouse rotates the view again) */
					clipping.setTool(Clipping.TOOL_NONE);
				}
				break;
			case KeyEvent.VK_F2:
			case KeyEvent.VK_F3:
			case KeyEvent.VK_F4:
			case KeyEvent.VK_F5:
				/* The fullscreen keys of all Bio7 views (see NewtFullscreen)! */
				view.fullscreenKey(NewtFullscreen.functionKey(evt.getKeyCode()));
				break;

			default:

				break;
			}
		} else {
			processKey(evt);// The walkthrough keys!
		}
	}

	/**
	 * Resets the camera and the display settings of the 3D view to the defaults
	 * (like at the first start): the rotation, the zoom and the translation, the
	 * camera modes (walkthrough, split view, stereo), the size of the space, the grids, axes, box, plot
	 * view and the axis orientation overlay, the lights, the colors, the step
	 * rate, the settings of the height map and the fitting to the data of a model
	 * (see setDataBounds). The loaded data (texture, volume, iso surface, model)
	 * is kept.
	 */
	public void resetToDefaults() {
		synchronized (matrixLock) {
			LastRot.setIdentity();
			ThisRot.setIdentity();
		}
		transx = 0;
		transy = 0;
		transz = 0;
		rotatx = 0;
		rotaty = 0;
		rotatz = 0;
		scaleValue = 1.0f;
		dox = 0;
		doy = 0;
		doxv = 0;
		doyv = 0;
		walkthrough = false;
		flythrough = false;
		SPEED = 2.0;
		heightSpeed = 0.1;
		splitView = false;
		stereo = false;
		customCamera = false;
		customCameraInMainView = false;
		mainCamera = false;
		/* The coordinates of the cameras: in the space of the mouse rotation again */
		customCameraWalkFrame = false;
		splitCameraWalkFrame = false;
		mainCameraWalkFrame = false;
		walkCamera.reset();
		/* The camera distance fitted to the displayed data */
		doz = getDefaultViewDistance();
		/* The time: one step per second */
		period = 1000000000L;
		hold = false;
		/* The check boxes of the camera tab (split view, custom camera, ...) */
		Options3d.updateCameraModes();
		showFramerate = false;
		showUpdateFramerate = false;
		/* The lights */
		light1 = true;
		light2 = false;
		light3 = false;
		light4 = false;
		localLight = true;
		setLightPos1(0, 1000, 1000);
		setLightPos2(1000, 1000, -2000);
		setLightPos3(0, 1000, 1000);
		setLightPos4(1000, 1000, -2000);
		/* The size of the space (Size X, Y, Z: -1000 to +1000), without the bounds of the data of a model */
		dataBounds = null;
		sizeX = 1000;
		sizeY = 1000;
		sizeZ = 1000;
		/* The grids, axes, box and overlays */
		showAxes = true;
		showQuad = true;
		gridSize = 50;
		showGrid = true;
		layerXYGrid = true;
		layerXZGrid = false;
		layerYZGrid = false;
		layerXYGridMax = false;
		layerXZGridMax = false;
		layerYZGridMax = false;
		plotView = false;
		plotGridXY = false;
		plotGridXZ = true;
		plotGridYZ = true;
		resetPlotLabels();
		showAxisGizmo = true;
		autoRotate = false;
		if (axisLabelsRenderer != null) {
			axisLabelsRenderer.setEnabled(false);
		}
		if (scene != null) {
			scene.setColorCubeLines(new float[] { 0, 0, 0, 1 });
		}
		colorBackground = new float[] { 0.438f, 0.599f, 1.0f, 0.5f };
		backgroundColour = true;
		/* The height map (Cartesian mode like at the start) */
		heightMap = false;
		lightenedHeightMap = true;
		lightenedObjModel = true;
		HeightMaps.cartesian = true;
		HeightMaps.setInverse(false);
		HeightMaps.setFlipVertically(false);
		HeightMaps.setDynamicMap(true);
		HeightMaps.setWireframe(false);
		HeightMaps.setGraphicsCardSwitch(false);
		if (hMap != null) {
			hMap.detail = 16;
			hMap.setScale(1);
		}
	}

	/* The keys of the walkthrough: the arrow keys (Ctrl + Left/Right: sideways), Page Up/Down; Escape, fullscreen keys */
	private void processKey(KeyEvent e) {
		int keyCode = e.getKeyCode();
		if (keyCode == KeyEvent.VK_LEFT) {
			if (e.isControlDown()) {
				walkCamera.strafe(-SPEED);
			} else {
				walkCamera.turn(-WalkCamera.TURN_STEP);
			}
		} else if (keyCode == KeyEvent.VK_RIGHT) {
			if (e.isControlDown()) {
				walkCamera.strafe(SPEED);
			} else {
				walkCamera.turn(WalkCamera.TURN_STEP);
			}
		} else if (keyCode == KeyEvent.VK_UP) {
			forward = true;
		} else if (keyCode == KeyEvent.VK_DOWN) {
			backward = true;
		} else if (keyCode == KeyEvent.VK_PAGE_UP) {
			up = true;
		} else if (keyCode == KeyEvent.VK_PAGE_DOWN) {
			down = true;
		} else if (keyCode == KeyEvent.VK_ESCAPE) {
			if (glWindow.isFullscreen()) {
				view.recreateGLCanvas();
			}
		} else if (NewtFullscreen.functionKey((short) keyCode) > 0) {
			/* The fullscreen keys of all Bio7 views (see NewtFullscreen)! */
			view.fullscreenKey(NewtFullscreen.functionKey((short) keyCode));
		}
	}

	public void keyTyped(KeyEvent evt) {
		SpatialEvents.setKeyTyped(true);
		SpatialEvents.setKeyTypedEvent(evt);

	}

	public void mouseExited(MouseEvent evt) {
		SpatialEvents.setMouseExited(true);
		SpatialEvents.setMouseExitedEvent(evt);

	}

	public void mousePressed(MouseEvent evt) {
		SpatialEvents.setMousePressed(true);
		SpatialEvents.setPressEvent(evt);

		mousePressed = true;
		activateView();
		prevMouseX = evt.getX();
		prevMouseY = evt.getY();
		mouseButton = evt.getButton();
		/* The model: Shift + drag (the view is not rotated), a click (released at the press position) */
		pressX = evt.getButton() == 1 ? evt.getX() : Integer.MIN_VALUE;
		pressY = evt.getY();
		ModelInput dragInput = evt.getButton() == 1 && evt.isShiftDown() ? inputFor("drag") : null;
		modelDrag = dragInput != null;
		if (modelDrag) {
			clippingDrag = false;
			dragInput.pointer("drag", evt.getX(), evt.getY(), glWindow.getSurfaceHeight());
			return;
		}
		/* A click on the number of a measured object selects the object (NEWT: pixel units)! */
		if (evt.getButton() == 1 && !walkthrough && measurement.selectLabelAt(evt.getX(), evt.getY())) {
			clippingDrag = false;
			renderer.startDrag(new Point(evt.getX(), evt.getY()));
			return;
		}
		/*
		 * The mouse tools of the clipping (eraser, plane) and of the measurements with
		 * the left mouse button (NEWT: pixel units)! With the Alt (Option) key or the
		 * space key pressed the view is rotated (also while a tool is selected, e.g.,
		 * within a measurement).
		 */
		boolean rotateKey = evt.isAltDown() || spaceDown;
		clippingDrag = evt.getButton() == 1 && !walkthrough && !rotateKey
				&& clipping.toolPressed(evt.getX(), evt.getY(), evt.isShiftDown(), evt.getClickCount());
		if (clippingDrag) {
			return;
		}
		/* Important for the rotation! */
		renderer.startDrag(new Point(evt.getX(), evt.getY()));

	}

	public void mouseDragged(MouseEvent e) {
		SpatialEvents.setMouseDragged(true);
		SpatialEvents.setDragEvent(e);
		if (modelDrag) {
			ModelInput in = modelInput;
			if (in != null) {
				in.pointer("drag", e.getX(), e.getY(), glWindow.getSurfaceHeight());
			}
			return;
		}
		if (clippingDrag) {
			clipping.toolDragged(e.getX(), e.getY());
			return;
		}
		if (stopMovement == false) {
			int x = e.getX();
			int y = e.getY();
			if (walkthrough == false) {
				if (mouseButton == 1) {

					renderer.drag(new Point(e.getX(), e.getY()));

				}

				else if (mouseButton == 2) {

					// Dimension size = e.getComponent().getSize();

					float thetaY = 360.0f * ((float) (x - prevMouseX) / (float) glWindow.getWidth());
					float thetaX = 360.0f * ((float) (prevMouseY - y) / (float) glWindow.getHeight());

					prevMouseX = x;
					prevMouseY = y;

					transx += thetaY;
					transy += thetaX;

				} else if (mouseButton == 3) {
					// Dimension size = e.getComponent().getSize();

					float thetaY = 360.0f * ((float) (x - prevMouseX) / (float) glWindow.getWidth());
					float thetaX = 360.0f * ((float) (prevMouseY - y) / (float) glWindow.getHeight());

					prevMouseX = x;
					prevMouseY = y;

					/* Faster for large distances (e.g., a large texture)! */
					float distanceSpeed = Math.max(1.0f, doz / (float) DEFAULT_VIEW_DISTANCE);
					doz = Math.max(MIN_VIEW_DISTANCE, doz + thetaY * multiplyDragCameraSpeed * distanceSpeed);// adjust camera speed for the distance to the object!

				}
			} else {
				/* The walkthrough: the mouse turns and tilts the view (a drag over the view: 360 degrees) */
				double turn = 360.0 * (x - prevMouseX) / glWindow.getWidth();
				double tilt = 360.0 * (prevMouseY - y) / glWindow.getHeight();
				prevMouseX = x;
				prevMouseY = y;
				walkCamera.turn(turn);
				walkCamera.tilt(tilt);
			}
		}
	}

	public void mouseEntered(MouseEvent evt) {
		SpatialEvents.setMouseEntered(true);
		SpatialEvents.setMouseEnteredEvent(evt);
		/*
		 * A mouse tool (ruler, eraser): the 3D view gets the focus, so the first click
		 * is not only used to activate the OpenGL window (macOS)
		 */
		if (clipping.getTool() != Clipping.TOOL_NONE) {
			focusView();
		}
	}

	/**
	 * Gives the focus to the OpenGL window of the 3D view (e.g., after a mouse tool
	 * has been selected), so that the first click in the view is handled as a click
	 * and is not only used to activate the window (macOS).
	 */
	/*
	 * The OpenGL window got the keyboard: the 3D view is the active part of the
	 * workbench (the shortcuts of the menu, e.g., Undo and Redo, go to the 3D
	 * view; on macOS they don't reach the OpenGL window)
	 */
	private final com.jogamp.newt.event.WindowAdapter activation = new com.jogamp.newt.event.WindowAdapter() {
		@Override
		public void windowGainedFocus(com.jogamp.newt.event.WindowEvent e) {
			activateView(true);
		}
	};

	/* Activates the 3D view in the workbench (if another part is active) */
	private void activateView() {
		activateView(false);
	}

	/*
	 * Activates the 3D view in the workbench. If the OpenGL window reported the
	 * focus (not a click): only if it still has the focus and no other control
	 * (e.g., an opened editor) has the keyboard. Else an opened editor was not the
	 * active part (e.g., the Compile action of the toolbar was not shown).
	 */
	private void activateView(boolean fromFocus) {
		SpatialView part = view;
		if (part == null) {
			return;
		}
		org.eclipse.swt.widgets.Display display = PlatformUI.getWorkbench().getDisplay();
		display.asyncExec(() -> {
			try {
				if (fromFocus && !hasKeyboard(display)) {
					return;
				}
				org.eclipse.ui.IWorkbenchPage page = part.getSite() != null ? part.getSite().getPage() : null;
				if (page != null && page.getActivePart() != part) {
					page.activate(part);
				}
			} catch (RuntimeException ex) {
				/* The view is closed */
			}
		});
	}

	/* True if the OpenGL window has the keyboard (no other control of the workbench) */
	private boolean hasKeyboard(org.eclipse.swt.widgets.Display display) {
		GLWindow window = glWindow;
		if (window == null || !window.isNativeValid() || !window.hasFocus()) {
			return false;
		}
		org.eclipse.swt.widgets.Control focus = display.getFocusControl();
		for (org.eclipse.swt.widgets.Control c = focus; c != null; c = c.getParent()) {
			if (c == canvas) {
				return true;
			}
		}
		return focus == null;
	}

	public void focusView() {
		GLWindow window = glWindow;
		if (window != null && window.isNativeValid()) {
			window.requestFocus(false);
		}
	}

	public void mouseClicked(MouseEvent evt) {
		if (evt.getButton() == 2) {
			SpatialEvents.setMouseWheelClicked(true);
			SpatialEvents.setWheelClickEvent(evt);

		}
		if (evt.getButton() == 3) {
			SpatialEvents.setRightMouseClicked(true);
			SpatialEvents.setRightClickEvent(evt);

		} else if (evt.getClickCount() == 1) {
			SpatialEvents.setMouseClicked(true);
			SpatialEvents.setClickEvent(evt);
		} else if (evt.getClickCount() == 2) {
			SpatialEvents.setMouseDoubleClicked(true);
			SpatialEvents.setDoubleClickEvent(evt);

		} else if (evt.getClickCount() == 3) {
			SpatialEvents.setMouseTripleClicked(true);
			SpatialEvents.setTripleClickEvent(evt);
		}
	}

	public void mouseReleased(MouseEvent evt) {
		mousePressed = false;
		/* A click of the model: the left button released (almost) where it was pressed, without Shift */
		boolean wasModelDrag = modelDrag;
		modelDrag = false;
		if (!wasModelDrag && evt.getButton() == 1 && pressX != Integer.MIN_VALUE && !evt.isShiftDown() && !clippingDrag
				&& Math.abs(evt.getX() - pressX) <= 3 && Math.abs(evt.getY() - pressY) <= 3) {
			ModelInput in = inputFor("click");
			if (in != null) {
				in.pointer("click", evt.getX(), evt.getY(), glWindow.getSurfaceHeight());
			}
		}
		pressX = Integer.MIN_VALUE;
		if (clippingDrag) {
			clippingDrag = false;
			clipping.toolReleased(evt.getX(), evt.getY());
		}
		SpatialEvents.setMouseDragged(false);
		SpatialEvents.setDragEvent(null);

	}

	public NewtCanvasSWT getCanvas() {
		return canvas;
	}

	public void mouseMoved(MouseEvent e) {
		SpatialEvents.setMouseMoved(true);
		SpatialEvents.setMouseMoveEvent(e);
		/* The preview of the measurement tools (e.g., what a click of the volume tool measures) */
		if (!walkthrough) {
			clipping.toolMoved(e.getX(), e.getY());
		}
	}

	public void mouseWheelMoved(MouseEvent e) {
		SpatialEvents.setMouseWheelMoved(true);
		SpatialEvents.setMouseWheelEvent(e);
		/*
		 * The wheel (and the scrolling of a trackpad) zooms the camera rotated with the
		 * mouse: each step of the wheel 10% (like the exported HTML pages)
		 */
		if (walkthrough || stopMovement) {
			return;
		}
		float[] rotation = e.getRotation();
		float steps = rotation != null && rotation.length > 1 ? rotation[1] : 0;
		if (steps == 0 || Float.isNaN(steps)) {
			return;
		}
		/* Upwards (away from the user): closer */
		doz = (float) Math.max(MIN_VIEW_DISTANCE, doz * Math.pow(1.1, -steps));
	}

	public com.eco.bio7.spatial.FPSAnimator getLoop() {
		return animator;
	}

	public initRenderer getRenderer() {
		return renderer;
	}

	public float getSizeX() {
		return sizeX;
	}

	public void setSizeX(float sizeX) {
		this.sizeX = sizeX;
	}

	public float getSizeY() {
		return sizeY;
	}

	public void setSizeY(float sizeY) {
		this.sizeY = sizeY;
	}

	public float getSizeZ() {
		return sizeZ;
	}

	/**
	 * Returns the size (width, height) of the displayed texture (or of a displayed
	 * volume if no texture is displayed) or null if nothing is displayed.
	 * 
	 * @return the texture width and height or null
	 */
	public float[] getTextureExtent() {
		if (textures != null && textures.showTexture && textures.tex != null) {
			return new float[] { textures.tex.getWidth(), textures.tex.getHeight() };
		}
		float[] stack = getStackExtent();
		if (stack != null) {
			return new float[] { stack[0], stack[1] };
		}
		return null;
	}

	/**
	 * The calibration of the ImageJ stack of the displayed volume or iso surface
	 * (if no texture is displayed), else null.
	 * 
	 * @return the calibration or null
	 */
	public ij.measure.Calibration getStackCalibration() {
		if (getStackExtent() == null) {
			return null;
		}
		ImagePlus image = volume.isDisplayed() ? volume.getImage() : isoSurface.getImage();
		return image != null ? image.getCalibration() : null;
	}

	/*
	 * The size (width, height, depth) of a displayed volume or iso surface of an
	 * ImageJ stack if no texture is displayed, else null!
	 */
	private float[] getStackExtent() {
		if (textures != null && textures.showTexture && textures.tex != null) {
			return null;
		}
		if (volume.isDisplayed()) {
			return new float[] { volume.getWidth(), volume.getHeight(), volume.getDepth() };
		}
		if (isoSurface.isDisplayed()) {
			return new float[] { isoSurface.getWidth(), isoSurface.getHeight(), isoSurface.getDepth() };
		}
		return null;
	}

	/**
	 * Returns the point cloud (a LAS file, see the Point Cloud tab).
	 * 
	 * @return the point cloud layer
	 */
	public PointCloudLayer getPointCloud() {
		return pointCloud;
	}

	/**
	 * Returns the clipping (box, cutting plane and slice) of the volume and the iso
	 * surface.
	 * 
	 * @return the clipping
	 */
	public Clipping getClipping() {
		return clipping;
	}

	/**
	 * Returns the measurements of the iso surface and the volume.
	 * 
	 * @return the measurements
	 */
	public Measurement3d getMeasurement() {
		return measurement;
	}

	/**
	 * Returns the bounds (x0, x1, y0, y1, z0, z1) of the box fitted to the
	 * displayed rendering: the extent of a volume or iso surface, of a texture
	 * (with the range of the heights of a height map) or else the size of the
	 * space (Size X, Y, Z).
	 * 
	 * @return the bounds
	 */
	public double[] getSceneBounds() {
		boolean cartesian = HeightMaps.isCartesian();
		double[] stack = clippingBounds(cartesian);
		if (stack != null) {
			return stack;
		}
		float[] extent = getTextureExtent();
		if (extent != null) {
			double w = extent[0], h = extent[1];
			double z0 = 0, z1 = 0;
			float[] heights = hMap != null ? hMap.getHeightRange() : null;
			if (heights != null) {
				z0 = heights[0];
				z1 = heights[1];
			}
			return cartesian ? new double[] { -w / 2, w / 2, -h / 2, h / 2, z0, z1 }
					: new double[] { 0, w, 0, h, z0, z1 };
		}
		double[] data = dataBounds;
		if (data != null) {
			return data.clone();
		}
		return cartesian ? new double[] { -sizeX, sizeX, -sizeY, sizeY, -sizeZ, sizeZ }
				: new double[] { 0, sizeX, 0, sizeY, 0, sizeZ };
	}

	/* The bounds of the data of a model (see setDataBounds) or null */
	private volatile double[] dataBounds;

	/**
	 * Removes the title, the axis titles, the logarithmic axes and the number
	 * formats of the plot view.
	 */
	public void resetPlotLabels() {
		plotTitle = null;
		plotAxisTitles = new String[3];
		plotLogAxes = new boolean[3];
		plotNumberFormats = new String[3];
		plotAxisRanges = null;
		plotAxisCategories = new String[3][];
		plotTextColors = new int[] { -1, -1, -1, -1 };
		plotFonts = new String[4];
		plotLegend = null;
		plotColorBar = null;
		plotFontScales = new float[] { 1, 1, 1, 1 };
	}

	/**
	 * Sets the bounds of the data of a model (e.g., the spheres of a script) for
	 * the box, the grids, the plot view with the axis numbers and the camera (if
	 * no texture, volume or iso surface is displayed). The data is moved into the
	 * center of the view.
	 * 
	 * @param bounds x0, x1, y0, y1, z0, z1 or null (the size of the space)
	 */
	public void setDataBounds(double[] bounds) {
		if (bounds != null && bounds.length != 6) {
			throw new IllegalArgumentException("The bounds need six values: x0, x1, y0, y1, z0, z1");
		}
		/* The same bounds again: the camera (e.g., zoomed with the mouse) is kept */
		if (java.util.Arrays.equals(bounds, dataBounds)) {
			return;
		}
		dataBounds = bounds != null ? bounds.clone() : null;
		/* The camera distance fitted to the data */
		doz = getDefaultViewDistance();
	}

	/**
	 * Returns the scale of the data of a model in the view: the largest side of
	 * the bounds (see setDataBounds) is displayed with the size 1000 (like the
	 * default space), so that small and large data fit the camera.
	 * 
	 * @return the scale (1 without bounds)
	 */
	public double getDataScale() {
		double[] b = dataBounds;
		if (b == null) {
			return 1;
		}
		double size = Math.max(b[1] - b[0], Math.max(b[3] - b[2], b[5] - b[4]));
		return size > 0 ? 1000 / size : 1;
	}

	/**
	 * Returns the bounds of the data of a model (see setDataBounds) or null.
	 * 
	 * @return x0, x1, y0, y1, z0, z1 or null
	 */
	public double[] getDataBounds() {
		double[] b = dataBounds;
		return b != null ? b.clone() : null;
	}

	/* The extent of a displayed stack (x0, x1, y0, y1, z0, z1) or null! */
	private double[] clippingBounds(boolean cartesian) {
		if (getStackExtent() == null) {
			return null;
		}
		double ax = getAxisSizeX(), ay = getAxisSizeY(), az = getAxisSizeZ();
		return cartesian ? new double[] { -ax, ax, -ay, ay, -az, az } : new double[] { 0, ax, 0, ay, 0, az };
	}

	/**
	 * Returns the iso surface renderer for ImageJ stacks.
	 * 
	 * @return the iso surface
	 */
	public IsoSurface getIsoSurface() {
		return isoSurface;
	}

	/**
	 * A listener which is called (in the OpenGL thread) when an *.obj model has
	 * been loaded.
	 * 
	 * @param listener the listener
	 */
	public void setModelListener(Runnable listener) {
		this.modelListener = listener;
	}

	private void notifyModelListener() {
		Runnable listener = modelListener;
		if (listener != null) {
			listener.run();
		}
	}

	/**
	 * Returns a description of the loaded *.obj model.
	 * 
	 * @return the description
	 */
	public String getModelInfo() {
		MeshModel m = model;
		if (m == null) {
			if (modelError != null) {
				return "The model can't be loaded: " + modelError;
			}
			return loadModel ? "The model can't be loaded (see the error log)" : "No model loaded";
		}
		ModelDimensions dims = m.getModelDims();
		String size = String.format("%.4g x %.4g x %.4g", dims.getWidth(), dims.getHeight(), dims.getDepth());
		return m.getName() + " (" + m.getFormat() + "): " + m.getReport() + ", size " + size
				+ (loadModel ? "" : " (hidden)");
	}

	/**
	 * Returns the volume renderer for ImageJ stacks.
	 * 
	 * @return the volume renderer
	 */
	public VolumeRenderer getVolumeRenderer() {
		return volume;
	}

	/**
	 * Returns the length of the x axis. If a texture is displayed the axis is as
	 * long as the texture width (Cartesian: from -width/2 to +width/2).
	 * 
	 * @return the length of the x axis
	 */
	public float getAxisSizeX() {
		float[] extent = getTextureExtent();
		if (extent == null) {
			return sizeX;
		}
		return HeightMaps.isCartesian() ? extent[0] / 2 : extent[0];
	}

	/**
	 * Returns the length of the z axis. If a texture is displayed the axis is as
	 * long as the longer texture side (Cartesian: from -side/2 to +side/2).
	 * 
	 * @return the length of the z axis
	 */
	public float getAxisSizeZ() {
		float[] extent = getTextureExtent();
		if (extent == null) {
			return sizeZ;
		}
		/* A stack: as long as the depth of the stack! */
		float[] stack = getStackExtent();
		float side = stack != null ? stack[2] : Math.max(extent[0], extent[1]);
		return HeightMaps.isCartesian() ? side / 2 : side;
	}

	/**
	 * Returns the length of the y axis. If a texture is displayed the axis is as
	 * long as the texture height (Cartesian: from -height/2 to +height/2).
	 * 
	 * @return the length of the y axis
	 */
	public float getAxisSizeY() {
		float[] extent = getTextureExtent();
		if (extent == null) {
			return sizeY;
		}
		return HeightMaps.isCartesian() ? extent[1] / 2 : extent[1];
	}

	public void setSizeZ(float sizeZ) {
		this.sizeZ = sizeZ;
	}

	public static SpatialStructure getSpatialStructureInstance() {
		return SpatialStructureInstance;
	}

	public float getTransz() {
		return transz;
	}

	public void setTransz(float transz) {
		this.transz = transz;
	}

	public float getTransx() {
		return transx;
	}

	public void setTransx(float transx) {
		this.transx = transx;
	}

	public float getTransy() {
		return transy;
	}

	public void setTransy(float transy) {
		this.transy = transy;
	}

	public float getRotatx() {
		return rotatx;
	}

	public void setRotatx(float rotatx) {
		this.rotatx = rotatx;
	}

	public float getRotaty() {
		return rotaty;
	}

	public void setRotaty(float rotaty) {
		this.rotaty = rotaty;
	}

	public float getRotatz() {
		return rotatz;
	}

	public void setRotatz(float rotatz) {
		this.rotatz = rotatz;
	}

	public static boolean isReloadModel() {
		return reloadModel;
	}

	public static void setReloadModel(boolean reloadModel) {
		SpatialStructure.reloadModel = reloadModel;
	}

	public static long getPeriod() {
		return period;
	}

	public static void setPeriod(long period) {
		SpatialStructure.period = period;
	}

	public static boolean isWalkthrough() {
		return walkthrough;
	}

	public static void setWalkthrough(boolean walkthrough) {
		boolean changed = SpatialStructure.walkthrough != walkthrough;
		SpatialStructure.walkthrough = walkthrough;
		if (changed) {
			Options3d.updateCameraModes();
		}
	}

	public GL2 getGl() {
		return gl;
	}

	public boolean isHeightMap() {
		return heightMap;
	}

	public void setHeightMap(boolean heightMap) {
		this.heightMap = heightMap;
	}

	public boolean isLoadModel() {
		return loadModel;
	}

	public void setLoadModel(boolean loadModel) {
		this.loadModel = loadModel;
	}

	public boolean isSplitView() {
		return splitView;
	}

	public void setSplitView(boolean splitView) {
		boolean changed = this.splitView != splitView;
		this.splitView = splitView;
		if (changed) {
			/* The check boxes of the camera tab show the state */
			Options3d.updateCameraModes();
		}
	}

	/**
	 * Returns true if the custom camera is used (see setCustomCamera).
	 * 
	 * @return true if the custom camera is enabled
	 */
	public boolean isCustomCamera() {
		return customCamera;
	}

	/**
	 * Enables the custom camera (the position and the look at of setCustomCamera).
	 * 
	 * @param enabled true to use the custom camera
	 */
	/* The cameras of a viewport (see cameraOf) */
	private static final int CAMERA_ORBIT = 0, CAMERA_WALK = 1, CAMERA_CUSTOM = 2, CAMERA_SPLIT = 3, CAMERA_MAIN = 4;

	/*
	 * The camera of the main view (position and look at): another perspective
	 * instead of the camera rotated with the mouse (e.g., with the custom camera
	 * in the small view of the split view)
	 */
	private boolean mainCamera = false;
	private boolean mainCameraWalkFrame = false;
	private final double[] mainCameraCoordinates = { 0, 0, 1000, 0, 0, 0 };

	/* The custom camera is displayed in the main view (with the split view the small view shows the normal camera) */
	private boolean customCameraInMainView = false;
	/* The custom camera and the split view camera show the scene like the walkthrough (e.g., copied from it) */
	private static boolean customCameraWalkFrame = false;
	private boolean splitCameraWalkFrame = false;

	/*
	 * The camera of a viewport: 0 = the view without the split view, 1 = the main
	 * view and 2 = the small view of the split view
	 */
	private int cameraOf(int view) {
		if (walkthrough) {
			return view == 2 ? (customCamera ? CAMERA_CUSTOM : CAMERA_SPLIT) : CAMERA_WALK;
		}
		boolean customInMain = customCamera && customCameraInMainView;
		int main = mainCamera ? CAMERA_MAIN : CAMERA_ORBIT;
		if (view == 1) {
			return customInMain ? CAMERA_CUSTOM : main;
		}
		if (view == 2) {
			return customInMain ? CAMERA_ORBIT : customCamera ? CAMERA_CUSTOM : CAMERA_SPLIT;
		}
		return customCamera ? CAMERA_CUSTOM : main;
	}

	/* True if the scene of a viewport is transformed like in the walkthrough */
	private boolean isWalkFrame(int view) {
		if (walkthrough) {
			return true;
		}
		int camera = cameraOf(view);
		return camera == CAMERA_CUSTOM && customCameraWalkFrame || camera == CAMERA_SPLIT && splitCameraWalkFrame
				|| camera == CAMERA_MAIN && mainCameraWalkFrame;
	}

	/**
	 * Uses the camera of the main view (see setMainCamera) instead of the camera
	 * rotated with the mouse (the custom camera has priority if it is displayed in
	 * the main view).
	 * 
	 * @param enabled true to use the main view camera
	 */
	public void setMainCameraEnabled(boolean enabled) {
		boolean changed = mainCamera != enabled;
		mainCamera = enabled;
		if (changed) {
			Options3d.updateCameraModes();
		}
	}

	public boolean isMainCameraEnabled() {
		return mainCamera;
	}

	/**
	 * Sets the position and the look at of the main view camera.
	 */
	public void setMainCamera(double xpos, double ypos, double zpos, double xlook, double ylook, double zlook) {
		mainCameraCoordinates[0] = xpos;
		mainCameraCoordinates[1] = ypos;
		mainCameraCoordinates[2] = zpos;
		mainCameraCoordinates[3] = xlook;
		mainCameraCoordinates[4] = ylook;
		mainCameraCoordinates[5] = zlook;
	}

	/**
	 * Returns the position and the look at of the main view camera.
	 * 
	 * @return x, y, z of the position and of the look at
	 */
	public double[] getMainCamera() {
		return mainCameraCoordinates.clone();
	}

	/**
	 * Shows the scene of the main view camera like the walkthrough (see
	 * setCustomCameraWalkFrame).
	 * 
	 * @param walkFrame true for the coordinates of the walkthrough
	 */
	public void setMainCameraWalkFrame(boolean walkFrame) {
		boolean changed = mainCameraWalkFrame != walkFrame;
		mainCameraWalkFrame = walkFrame;
		if (changed) {
			Options3d.updateCameraModes();
		}
	}

	public boolean isMainCameraWalkFrame() {
		return mainCameraWalkFrame;
	}

	/**
	 * Returns the position and the look at of the camera rotated with the mouse
	 * (the normal camera of the view, looking at the center).
	 * 
	 * @return x, y, z of the position and of the look at
	 */
	public double[] getViewCamera() {
		return new double[] { dox, doy, doz, 0, 0, 0 };
	}

	/**
	 * Displays the custom camera in the main view: with the split view the small
	 * view shows the normal camera (rotated with the mouse). Else the custom
	 * camera is displayed in the small view of the split view.
	 * 
	 * @param mainView true for the main view
	 */
	public void setCustomCameraInMainView(boolean mainView) {
		boolean changed = customCameraInMainView != mainView;
		customCameraInMainView = mainView;
		if (changed) {
			Options3d.updateCameraModes();
		}
	}

	public boolean isCustomCameraInMainView() {
		return customCameraInMainView;
	}

	/**
	 * Shows the scene of the custom camera like the walkthrough (the coordinates
	 * of the walkthrough, e.g., copied with "From Walk/Flythrough"), without the
	 * rotation of the mouse.
	 * 
	 * @param walkFrame true for the coordinates of the walkthrough
	 */
	public static void setCustomCameraWalkFrame(boolean walkFrame) {
		boolean changed = customCameraWalkFrame != walkFrame;
		customCameraWalkFrame = walkFrame;
		if (changed) {
			Options3d.updateCameraModes();
		}
	}

	public static boolean isCustomCameraWalkFrame() {
		return customCameraWalkFrame;
	}

	/**
	 * Shows the scene of the split view camera like the walkthrough (see
	 * setCustomCameraWalkFrame).
	 * 
	 * @param walkFrame true for the coordinates of the walkthrough
	 */
	public void setSplitCameraWalkFrame(boolean walkFrame) {
		boolean changed = splitCameraWalkFrame != walkFrame;
		splitCameraWalkFrame = walkFrame;
		if (changed) {
			Options3d.updateCameraModes();
		}
	}

	public boolean isSplitCameraWalkFrame() {
		return splitCameraWalkFrame;
	}

	/**
	 * Returns the position and the look at of the custom camera.
	 * 
	 * @return x, y, z of the position and of the look at
	 */
	public static double[] getCustomCamera() {
		return customCameraCoordinates.clone();
	}

	/**
	 * Returns the position and the look at of the walkthrough (and flythrough)
	 * camera.
	 * 
	 * @return x, y, z of the position and of the look at
	 */
	public double[] getWalkthroughCamera() {
		return walkCamera.getCamera();
	}

	public void setCustomCameraEnabled(boolean enabled) {
		boolean changed = customCamera != enabled;
		customCamera = enabled;
		if (changed) {
			Options3d.updateCameraModes();
		}
	}

	public static HeightMaps getHeightMapInstance() {
		return hMap;
	}

	public boolean isFromOpenGl() {
		return fromOpenGl;
	}

	public void setFromOpenGl(boolean fromOpenGl) {
		boolean changed = this.fromOpenGl != fromOpenGl;
		this.fromOpenGl = fromOpenGl;
		if (changed) {
			/* The play/pause button shows the state (e.g., started by a script) */
			Options3d.updatePlayPause();
		}
	}

	/*
	 * True if a step is due: only in the first view of a frame (not again in the
	 * small view of the split view or for the second eye of the stereo view)
	 */
	public boolean canStep() {
		return step && firstViewPass;
	}

	/**
	 * Returns true while the first view of a frame is drawn (the main view; false
	 * for the small view of the split view and for the second eye of the stereo
	 * view). Things which are done once per frame (e.g., an overlay) can be
	 * guarded with it.
	 * 
	 * @return true for the first view of a frame
	 */
	public boolean isFirstViewPass() {
		return firstViewPass;
	}

	public void setLightPos1(float x, float y, float z) {

		this.lightPos1[0] = x;
		this.lightPos1[1] = y;
		this.lightPos1[2] = z;
	}

	public void setLightPos2(float x, float y, float z) {
		this.lightPos2[0] = x;
		this.lightPos2[1] = y;
		this.lightPos2[2] = z;

	}

	public float[] getLightPos1() {
		return lightPos1;
	}

	public float[] getLightPos2() {
		return lightPos2;
	}

	public float[] getLightPos3() {
		return lightPos3;
	}

	public void setLightPos3(float x, float y, float z) {
		this.lightPos3[0] = x;
		this.lightPos3[1] = y;
		this.lightPos3[2] = z;
	}

	public float[] getLightPos4() {
		return lightPos4;
	}

	public void setLightPos4(float x, float y, float z) {
		this.lightPos4[0] = x;
		this.lightPos4[1] = y;
		this.lightPos4[2] = z;
	}

	public com.eco.bio7.spatial.FPSAnimator getAnimator() {
		return animator;
	}

	public void setAnimator(com.eco.bio7.spatial.FPSAnimator animatore) {
		animator = animatore;
	}

	public float getGridSize() {
		return gridSize;
	}

	public void setGridSize(float gridSize) {
		this.gridSize = gridSize;
	}

	/**
	 * Called at the start of each frame of the 3D view, before the cameras are set:
	 * a model can take one state for all views of the frame and set the custom
	 * camera from it (setCustomCamera in run() would apply to the next frame).
	 */
	public static volatile Runnable beforeFrame;

	public static void setCustomCamera(double xpos, double ypos, double zpos, double xlook, double ylook,
			double zlook) {
		customCameraCoordinates[0] = xpos;
		customCameraCoordinates[1] = ypos;
		customCameraCoordinates[2] = zpos;
		customCameraCoordinates[3] = xlook;
		customCameraCoordinates[4] = ylook;
		customCameraCoordinates[5] = zlook;

	}

	public float[] getColorBackground() {
		return colorBackground;
	}

	public void setColorBackground(float[] colorBackground) {
		this.colorBackground = colorBackground;
	}

	public SpatialScene getScene() {
		return scene;
	}

	public static GLAutoDrawable getDrawable() {
		return drawable_;
	}

	public static void setRenderImageTo(int renderImageTo) {
		SpatialStructure.renderImageTo = renderImageTo;
	}

	public double getXCamPos() {
		return walkCamera.getX();
	}

	public double getYCamPos() {
		return walkCamera.getY();
	}

	public double getZCamPos() {
		return walkCamera.getZ();
	}

	public Quaternion getLastRot() {
		return LastRot;
	}

	public void setLastRot(Quaternion lastRot) {
		LastRot = lastRot;
	}

	public Quaternion getThisRot() {
		return ThisRot;
	}

	public void setThisRot(Quaternion thisRot) {
		ThisRot = thisRot;
	}

	public boolean isStopMovement() {
		return stopMovement;
	}

	public void setStopMovement(boolean stop) {
		stopMovement = stop;
	}

	/* Set the values for the split view camera! */
	public void setSplitCameraValues(int x, int y, int z, int xl, int yl, int zl) {
		xCamSplit = x;
		yCamSplit = y;
		zCamSplit = z;
		xSplitLookAt = xl;
		ySplitLookAt = yl;
		zSplitLookAt = zl;

	}

	public void setSplitScreenSize(int x, int y, int width, int height) {
		splitOriginX = x;
		splitOriginY = y;
		splitHeight = height;
		splitWidth = width;
	}

	/* Draws the quad and the height map in (positive) cartesian view! */
	/*
	 * The grids, the box and the axes (with the numbers) or the plot view (the
	 * grids behind the data and the axes at the front edges of the box)!
	 */
	private void drawGridAndAxes(GL2 gl, boolean cartesian) {
		boolean numbers = axisLabelsRenderer != null && axisLabelsRenderer.isEnabled();
		if (plotView) {
			scene.drawPlotView(gl, this, numbers);
			return;
		}
		if (cartesian) {
			scene.drawGrid(gl, this);
			this.renderer.drawQuad();
		} else {
			scene.drawGrid2(gl, this);
		}
		scene.showAxes(gl, this);
		if (axisLabelsRenderer != null) {
			axisLabelsRenderer.renderAxisLabels(gl, this);
		}
	}

	private void drawSpace(GL2 gl, GLAutoDrawable drawable) {
		/* The rotation of the scene for the axis orientation overlay (of the main view, not of the small split view) */
		if (!isSplitPanelDrawing) {
			axisGizmo.capture(gl);
		}
		if (textures.isRenderImage() == false) {

			if (hMap.cartesian == true) {

				if (textures.tex != null) {
					hMap.OriginX = -(int) (textures.tex.getWidth() / 2);
					hMap.OriginY = -(int) (textures.tex.getHeight() / 2);
				}
				if (textures.showTexture == true && textures.tex != null) {

					gl.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
					if (heightMap) {
						if (lightenedHeightMap == false) {
							gl.glDisable(GL_LIGHTING);
						}
						hMap.renderDynamicHeightMap(gl,drawable);
					} else {
						/* No Height Map, just a texture! */
						gl.glDisable(GL_LIGHTING);
						hMap.renderDynamicTexture(gl, drawable);
					}

				}

				gl.glDisable(GL_LIGHTING);

				drawGridAndAxes(gl, true);
				gl.glEnable(GL_LIGHTING);

			} else {

				hMap.OriginX = 0;
				hMap.OriginY = 0;

				if (textures.showTexture == true && textures.tex != null) {

					gl.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
					if (heightMap) {
						if (lightenedHeightMap == false) {
							gl.glDisable(GL_LIGHTING);
						}
						hMap.renderDynamicHeightMap(gl,drawable);
					} else {
						gl.glDisable(GL_LIGHTING);
						hMap.renderDynamicTexture(gl,drawable);
					}

				}

				gl.glDisable(GL_LIGHTING);
				drawGridAndAxes(gl, false);
				gl.glEnable(GL_LIGHTING);

			}

		} else {

			if (hMap.cartesian == true) {

				hMap.OriginX = -(int) (hMap.imageWidth / 2);
				hMap.OriginY = -(int) (hMap.imageHeight / 2);
				if (textures.showTexture == true && textures.tex != null) {

					gl.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
					if (heightMap) {
						if (lightenedHeightMap == false) {
							gl.glDisable(GL_LIGHTING);
						}
						hMap.RenderHeightMap(textures.tex, gl,drawable);
					} else {
						gl.glDisable(GL_LIGHTING);
						hMap.renderTexture(textures.tex, gl,drawable);
						gl.glEnable(GL_LIGHTING);
					}

				}

				gl.glDisable(GL_LIGHTING);

				drawGridAndAxes(gl, true);
				gl.glEnable(GL_LIGHTING);

			} else {

				hMap.OriginX = 0;
				hMap.OriginY = 0;
				if (textures.showTexture == true && textures.tex != null) {

					gl.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
					if (heightMap) {
						if (lightenedHeightMap == false) {
							gl.glDisable(GL_LIGHTING);
						}

						hMap.RenderHeightMap(textures.tex, gl,drawable);
					} else {
						/* It makes no sense to light a single textured quad! */
						gl.glDisable(GL_LIGHTING);
						hMap.renderTexture(textures.tex, gl,drawable);

					}

				}

				gl.glDisable(GL_LIGHTING);
				drawGridAndAxes(gl, false);
				gl.glEnable(GL_LIGHTING);

			}
		}
		/* The grids at the far sides of the box or the cage of a plot view! */
		gl.glDisable(GL_LIGHTING);
		scene.drawGridCage(gl, this);
		gl.glEnable(GL_LIGHTING);
	}

	public Preferences3d getPref3d() {
		return pref3d;
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	/* This method comes from the preferences! */
	public void setModelValues(int x, int y, int z, int x2, int y2, int z2, int x3) {
		objModel1Position = new double[] { x, y, z };
		objModel1Rotation = new double[] { x2, y2, z2 };
		objModel1Scale = x3;

	}

	public boolean isSplitPanelDrawing() {
		return isSplitPanelDrawing;
	}

	public SpatialView getView() {
		return view;
	}

	public static void setMultiplyDragCameraSpeed(int multiplyDragCameraSpeed) {
		SpatialStructure.multiplyDragCameraSpeed = multiplyDragCameraSpeed;
	}

	/* Set view distance to object! */
	public void setDoz(int doz) {
		this.doz = doz;
	}

	/**
	 * Returns the default view distance: 2000 or, if a texture is displayed, a
	 * distance that shows the texture like the default 1000 units grid.
	 * 
	 * @return the default view distance
	 */
	public int getDefaultViewDistance() {
		float[] extent = getTextureExtent();
		if (extent == null) {
			/* The data of a model is scaled to the default size (see getDataScale) */
			return DEFAULT_VIEW_DISTANCE;
		}
		float size = Math.max(extent[0], extent[1]);
		float[] stack = getStackExtent();
		if (stack != null) {
			size = Math.max(size, stack[2]);
		}
		return Math.max(10, Math.round(DEFAULT_VIEW_DISTANCE * size / 1000.0f));
	}

	/*
	 * Zooms in or out if the size of the displayed texture changed (or the texture
	 * is hidden), so that the image is neither too close nor too far!
	 */
	private void fitViewToTexture() {
		float[] extent = getTextureExtent();
		float width = extent != null ? extent[0] : 0;
		float height = extent != null ? extent[1] : 0;
		float[] stack = getStackExtent();
		float depth = stack != null ? stack[2] : 0;
		if (width != fitTextureWidth || height != fitTextureHeight || depth != fitTextureDepth) {
			fitTextureWidth = width;
			fitTextureHeight = height;
			fitTextureDepth = depth;
			doz = getDefaultViewDistance();
		}
	}
	// Add getter method:
	public AxisLabelsRenderer getAxisLabelsRenderer() {
	    return axisLabelsRenderer;
	}

}
