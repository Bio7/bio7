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

package com.eco.bio7.worldwind;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Scale;

import com.eco.bio7.worldwind.swt.WorldWindowNewtCanvasSWT;

import gov.nasa.worldwind.layers.LayerList;
import gov.nasa.worldwind.layers.RenderableLayer;
import worldw.Activator;

public class LayerCompositeDynamic extends Composite {

	private int number;
	private Image image;

	/**
	 * Create the composite
	 * 
	 * @param parent
	 * @param style
	 */
	public LayerCompositeDynamic(Composite parent, int style, final RenderableLayer layer) {
		super(parent, style);
		/*
		 * Important to set the layout data for this composite to scale relative to the
		 * parent!
		 */
		this.setBackground(parent.getBackground());
		this.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, false, 1, 1));
		setLayout(new GridLayout(5, true));
		final Button b = new Button(this, SWT.CHECK);
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 1, 1));
		b.setText("Dynamic");
		b.setSelection(true);
		b.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {

				if (b.getSelection()) {
					layer.setEnabled(true);
					WorldWindView.getWwd().redraw();

				} else {
					layer.setEnabled(false);
					WorldWindView.getWwd().redraw();
				}

				WorldWindView.getWwd().redraw();
			}
		});
		final Scale scale = new Scale(this, SWT.NONE);
		GridData gd_scale = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
		scale.setLayoutData(gd_scale);
		scale.setMinimum(1);
		scale.setMaximum(1000);
		scale.setSelection(1000);
		scale.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				DynamicLayer.setPeriod(scale.getSelection());

			}
		});

		final Button r = new Button(this, SWT.NONE);
		GridData gd_r = new GridData(SWT.FILL, SWT.CENTER, true, false, 1, 1);
		r.setLayoutData(gd_r);
		// r.setText("X");
		image = Activator.getImageDescriptor("/pics/deleteaction.png").createImage();
		r.setImage(image);
		/* The images of the buttons with the composite, also when it is disposed otherwise (e.g. a new layer list) */
		addDisposeListener(e -> {
			if (image != null && !image.isDisposed())
				image.dispose();
		});
		r.setSelection(true);
		r.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {

				WorldWindowNewtCanvasSWT wwd = WorldWindView.getWwd();
				if (wwd != null) {
					LayerList layers = wwd.getModel().getLayers();
					layers.remove(layer);
					dispose(); // disposes the image (see the dispose listener)
					WorldWindOptionsView.computeScrolledSize();

					wwd.redraw();
				}

			}
		});

		final Button setupButton = new Button(this, SWT.NONE);
		GridData gd_setupButton = new GridData(SWT.FILL, SWT.CENTER, true, false, 1, 1);
		setupButton.setLayoutData(gd_setupButton);
		setupButton.addSelectionListener(new SelectionAdapter() {
			public void widgetSelected(final SelectionEvent e) {
				DynamicLayer.invokeSetup();
			}
		});
		setupButton.setText("Setup");
		//
	}

	public void addComponents(final SurfaceImage si) {

	}

	public void setListNumber(int number) {
		this.setNumber(number);
	}

	@Override
	public void dispose() {

		super.dispose();
	}

	@Override
	protected void checkSubclass() {
		// Disable the check that prevents subclassing of SWT components
	}

	public int getNumber() {
		return number;
	}

	public void setNumber(int number) {
		this.number = number;
	}

}
