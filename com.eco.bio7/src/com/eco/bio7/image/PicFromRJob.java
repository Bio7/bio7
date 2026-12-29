/*******************************************************************************
 * Copyright (c) 2007-2025 M. Austenfeld
 * 
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * Contributors:
 * Marcel Austenfeld - initial API and implementation
 *******************************************************************************/

package com.eco.bio7.image;

import ij.ImagePlus;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.DoubleProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.ShortProcessor;
import org.eclipse.core.resources.WorkspaceJob;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import com.eco.bio7.rbridge.backend.RBackend;

import com.eco.bio7.batch.Bio7Dialog;
import com.eco.bio7.rbridge.RTools;
import com.eco.bio7.rbridge.RBridge;
import com.eco.bio7.rffm.RValue;
import com.eco.bio7.rffm.RException;
import com.eco.bio7.rffm.RTypeException;

class PicFromRJob extends WorkspaceJob {

	private ImagePlus imp;
	private double[][] matrix = null;
	private int type;
	private ImageProcessor ip;
	private String name;
	private int transferDataType;
	private RValue bolExists;
	private RValue bolXExists;
	private RValue bolYExists;
	private RValue bolRawExists;
	private RValue bolDoubleExists;
	private RBackend c;
	private RValue isNumeric;

	public PicFromRJob(int type, String matrixName, int tranferDoubleType) {
		super("Transfer image from R");
		this.type = type;
		this.name = matrixName;
		this.transferDataType = tranferDoubleType;
	}

	public IStatus runInWorkspace(IProgressMonitor monitor) {

		monitor.beginTask("Transfer image from R", IProgressMonitor.UNKNOWN);
		c = RBridge.getBackend();
		try {
			picFromR();
		} catch (Throwable e) {
			/* No silent failure: the error as a message */
			Bio7Dialog.message("Pic-> (image from R) failed:\n" + e);
		}

		return Status.OK_STATUS;
	}
	/*
	   This method creates an ImageJ image from the given named data in R.
       Image type: 0=ColourProcessor, 1=ByteProcessor, 2=FloatProcessor,3=ShortProcessor, 4=DoubleProcessor
       Transfer typ: 0=Double, 1=Integer, 2=Byte.
    */

	private void picFromR() {
		if (RTools.isAliveDialog()) {
			/* An array with more than two dimensions or a list of matrices: a stack or hyperstack */
			if (!name.isEmpty()) {
				try {
					if (com.eco.bio7.image.r.ImageArrayR.isStack(c, name)) {
						ImagePlus stack = com.eco.bio7.image.r.ImageArrayR.fromR(c, name, type);
						show(stack);
						return;
					}
				} catch (RException | IllegalArgumentException e) {
					Bio7Dialog.message("Image from R: " + e.getMessage());
					return;
				}
			}
			/* The RGB data of Pic<- (RGB Byte) as a colour image */
			if (!name.isEmpty() && (type == 0 || transferDataType == 3) && rgbFromR()) {
				return;
			}
			if (transferDataType == 3) {
				Bio7Dialog.message("RGB Byte: an integer matrix (pixels, 3) or the vectors\n" + name + "_R, " + name + "_G, " + name + "_B with imageSizeX\nand imageSizeY are required (see Pic<- with RGB Byte)!");
				return;
			}
			if (name.isEmpty() == false && name != null) {
				try {
					bolExists = c.eval("try(exists(\"" + name + "\"))");

				} catch (RException e1) {
					// TODO Auto-generated catch block
					throw new IllegalStateException(e1.getMessage(), e1);
				}
				boolean[] bolE = bolExists.booleans();
				/*
				 * if(bolE[0]){
				 */
				if (bolE[0] && name.equals("image") == false) {
					try {
						isNumeric = c.eval("try(is.numeric(" + name + ")||is.raw(" + name + "))");
					} catch (RException e) {
						// TODO Auto-generated catch block
						throw new IllegalStateException(e.getMessage(), e);
					}

					boolean[] bolNumeric = isNumeric.booleans();

					if (bolNumeric[0]) {

						/*****************************************************************************************/
						/* Transfer doubles! */
						if (transferDataType == 0) {

							RValue bol = null;
							try {
								bol = c.eval("try(is.matrix(" + name + "))");
							} catch (RException e1) {

								throw new IllegalStateException(e1.getMessage(), e1);
							}
							boolean[] bo = bol.booleans();
							/************************ as matrix! **************************/
							if (bo[0]) {
								try {
									matrix = c.eval("try(" + name + ")").matrix();
								} catch (RTypeException e) {

									throw new IllegalStateException(e.getMessage(), e);
								} catch (RException e) {

									throw new IllegalStateException(e.getMessage(), e);
								}

								if (matrix != null) {
									if (type == 0) {
										ip = new ColorProcessor(matrix.length, matrix[0].length);
										for (int i = 0; i < matrix.length; i++) {
											for (int u = 0; u < matrix[0].length; u++) {
												int value = (int) (matrix[i][u]);
												ip.putPixel(i, u, value);

											}

										}
									} else if (type == 1) {
										ip = new ByteProcessor(matrix.length, matrix[0].length);
										for (int i = 0; i < matrix.length; i++) {
											for (int u = 0; u < matrix[0].length; u++) {
												int value = (int) (matrix[i][u]);
												ip.putPixel(i, u, value);

											}

										}
									} else if (type == 2) {
										ip = new FloatProcessor(matrix.length, matrix[0].length);
										for (int i = 0; i < matrix.length; i++) {
											for (int u = 0; u < matrix[0].length; u++) {
												double value = (matrix[i][u]);
												ip.putPixelValue(i, u, value);

											}

										}
										ip.resetMinAndMax();
									} else if (type == 4) {
										ip = new DoubleProcessor(matrix.length, matrix[0].length);
										for (int i = 0; i < matrix.length; i++) {
											for (int u = 0; u < matrix[0].length; u++) {
												double value = (matrix[i][u]);
												ip.putPixelValue(i, u, value);

											}

										}
										ip.resetMinAndMax();
									} else {
										ip = new ShortProcessor(matrix.length, matrix[0].length);
										for (int i = 0; i < matrix.length; i++) {
											for (int u = 0; u < matrix[0].length; u++) {
												double value = (matrix[i][u]);
												ip.putPixelValue(i, u, value);

											}

										}
										ip.resetMinAndMax();
									}

									imp = new ImagePlus(name, ip);
									show(imp);
									matrix = null;
								}
							}
							/************************ as list! **************************/
							else {
								try {
									bolXExists = c.eval("try(exists(\"imageSizeX\"))");
									bolYExists = c.eval("try(exists(\"imageSizeY\"))");
								} catch (RException e1) {

									throw new IllegalStateException(e1.getMessage(), e1);
								}
								boolean[] bolX = bolXExists.booleans();
								boolean[] bolY = bolYExists.booleans();
								if (bolX[0] == true && bolY[0] == true) {
									double[] imageData = null;
									int imagesSizeY;
									try {
										imagesSizeY = (int) c.eval("try(imageSizeY)").firstDouble();

										int imagesSizeX = (int) c.eval("try(imageSizeX)").firstDouble();
										/*
										 * We can proof for integer as transfer
										 * data type so we don't have to proof
										 * for byte, too! integers can be
										 * transfered as doubles!
										 */
										bolDoubleExists = c.eval("try(is.double(" + name + "))");
										boolean[] bolInteger = bolDoubleExists.booleans();
										if (bolInteger[0]) {
											imageData = c.eval("try(" + name + ")").doubles();
										} else {
											/*
											 * Again we only need to convert the
											 * data to integers!
											 */
											imageData = c.eval("try(as.integer(" + name + "))").doubles();
										}

										if (imageData != null) {
											if (type == 0) {
												ip = new ColorProcessor(imagesSizeX, imagesSizeY);

												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														double value = (imageData[i * imagesSizeX + u]);
														ip.putPixel(u, i, (int) value);

													}

												}
											} else if (type == 1) {
												ip = new ByteProcessor(imagesSizeX, imagesSizeY);
												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														double value = (imageData[i * imagesSizeX + u]);

														ip.putPixelValue(u, i, value);

													}

												}
											} else if (type == 2) {
												ip = new FloatProcessor(imagesSizeX, imagesSizeY);
												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														double value = (imageData[i * imagesSizeX + u]);
														ip.putPixelValue(u, i, value);

													}

												}
												ip.resetMinAndMax();
											} else if (type == 4) {
												ip = new DoubleProcessor(imagesSizeX, imagesSizeY);
												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														double value = (imageData[i * imagesSizeX + u]);
														ip.putPixelValue(u, i, value);

													}

												}
												ip.resetMinAndMax();
											} else {
												ip = new ShortProcessor(imagesSizeX, imagesSizeY);
												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														double value = (imageData[i * imagesSizeX + u]);
														ip.putPixelValue(u, i, value);

													}

												}
												ip.resetMinAndMax();
											}

											imp = new ImagePlus(name, ip);
											show(imp);

										}

									} catch (RTypeException e) {

										throw new IllegalStateException(e.getMessage(), e);
									} catch (RException e) {

										throw new IllegalStateException(e.getMessage(), e);
									}
									imageData = null;

								} else {
									Bio7Dialog.message("The size variables (imageSizeX, imageSizeY)\n are not available!");
								}
							}
							/************************************* Transfer integers! *******************************************/

						} else if (transferDataType == 1) {

							try {
								bolXExists = c.eval("try(exists(\"imageSizeX\"))");
								bolYExists = c.eval("try(exists(\"imageSizeY\"))");
							} catch (RException e1) {

								throw new IllegalStateException(e1.getMessage(), e1);
							}
							boolean[] bolX = bolXExists.booleans();
							boolean[] bolY = bolYExists.booleans();
							if (bolX[0] == true && bolY[0] == true) {
								int[] imageData = null;
								int imagesSizeY;
								try {
									imagesSizeY = (int) c.eval("try(imageSizeY)").firstDouble();

									int imagesSizeX = (int) c.eval("try(imageSizeX)").firstDouble();
									bolDoubleExists = c.eval("try(is.integer(" + name + "))");
									boolean[] bolInteger = bolDoubleExists.booleans();
									if (bolInteger[0]) {
										imageData = c.eval("try(" + name + ")").ints();
									} else {
										imageData = c.eval("try(as.integer(" + name + "))").ints();
									}

									if (imageData != null) {
										if (type == 0) {
											ip = new ColorProcessor(imagesSizeX, imagesSizeY);

											for (int i = 0; i < imagesSizeY; i++) {

												for (int u = 0; u < imagesSizeX; u++) {
													int value = (imageData[i * imagesSizeX + u]);
													ip.putPixel(u, i, value);

												}

											}
										} else if (type == 1) {
											ip = new ByteProcessor(imagesSizeX, imagesSizeY);
											for (int i = 0; i < imagesSizeY; i++) {

												for (int u = 0; u < imagesSizeX; u++) {
													int value = (imageData[i * imagesSizeX + u]);

													ip.putPixel(u, i, value);

												}

											}
										} else if (type == 2) {
											ip = new FloatProcessor(imagesSizeX, imagesSizeY);
											for (int i = 0; i < imagesSizeY; i++) {

												for (int u = 0; u < imagesSizeX; u++) {
													int value = (imageData[i * imagesSizeX + u]);
													ip.putPixelValue(u, i, value);

												}

											}
											ip.resetMinAndMax();
										} else if (type == 4) {
											ip = new DoubleProcessor(imagesSizeX, imagesSizeY);
											for (int i = 0; i < imagesSizeY; i++) {

												for (int u = 0; u < imagesSizeX; u++) {
													int value = (imageData[i * imagesSizeX + u]);
													ip.putPixelValue(u, i, value);

												}

											}
											ip.resetMinAndMax();
										} else {
											ip = new ShortProcessor(imagesSizeX, imagesSizeY);
											for (int i = 0; i < imagesSizeY; i++) {

												for (int u = 0; u < imagesSizeX; u++) {
													int value = (imageData[i * imagesSizeX + u]);
													ip.putPixel(u, i, value);

												}

											}
											ip.resetMinAndMax();
										}

										imp = new ImagePlus(name, ip);
										show(imp);

									}

								} catch (RTypeException e) {

									throw new IllegalStateException(e.getMessage(), e);
								} catch (RException e) {

									throw new IllegalStateException(e.getMessage(), e);
								}
								imageData = null;
							} else {
								Bio7Dialog.message("The size variables (imageSizeX, imageSizeY)\n are not available!");
							}
						}
						/************************************** Transfer Bytes! **************************************************************/

						else if (transferDataType == 2) {

							byte[] imageData;
							int imagesSizeY;
							try {
								bolRawExists = c.eval("try(is.raw(" + name + "))");
								bolXExists = c.eval("try(exists(\"imageSizeX\"))");
								bolYExists = c.eval("try(exists(\"imageSizeY\"))");

							} catch (RException e1) {
								throw new IllegalStateException(e1.getMessage(), e1);
							}
							boolean[] bolRaw = bolRawExists.booleans();
							boolean[] bolX = bolXExists.booleans();
							boolean[] bolY = bolYExists.booleans();
							if (bolRaw[0] == true) {
								if (bolX[0] == true && bolY[0] == true) {
									try {
										imagesSizeY = (int) c.eval("try(imageSizeY)").firstDouble();

										int imagesSizeX = (int) c.eval("try(imageSizeX)").firstDouble();
										imageData = c.eval("try(" + name + ")").bytes();

										if (imageData != null) {
											if (type == 0) {
												ip = new ColorProcessor(imagesSizeX, imagesSizeY);

												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														int value = (imageData[i * imagesSizeX + u]);
														ip.putPixel(u, i, value & 0xff);

													}

												}
											} else if (type == 1) {
												ip = new ByteProcessor(imagesSizeX, imagesSizeY);
												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														byte value = (imageData[i * imagesSizeX + u]);

														ip.putPixel(u, i, value & 0xff);

													}

												}
											} else if (type == 2) {
												ip = new FloatProcessor(imagesSizeX, imagesSizeY);
												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														int value = (imageData[i * imagesSizeX + u]);
														ip.putPixelValue(u, i, value & 0xff);

													}

												}
												ip.resetMinAndMax();
											} else if (type == 4) {
												ip = new DoubleProcessor(imagesSizeX, imagesSizeY);
												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														int value = (imageData[i * imagesSizeX + u]);
														ip.putPixelValue(u, i, value & 0xff);

													}

												}
												ip.resetMinAndMax();
											} else {
												ip = new ShortProcessor(imagesSizeX, imagesSizeY);
												for (int i = 0; i < imagesSizeY; i++) {

													for (int u = 0; u < imagesSizeX; u++) {
														int value = (imageData[i * imagesSizeX + u]);
														ip.putPixel(u, i, value & 0xff);

													}

												}
												ip.resetMinAndMax();
											}

											imp = new ImagePlus(name, ip);
											show(imp);

										}
									} catch (RTypeException e) {

										Bio7Dialog.message("An transfer error occured!\n" + "Please select the correct image type!\n" + "For a byte transfer a list has to be present!\n");
									} catch (RException e) {

										throw new IllegalStateException(e.getMessage(), e);
									}
									imageData = null;

								} else {
									Bio7Dialog.message("The size variables (imageSizeX, imageSizeY)\n are not available!");
								}
							} else {

								Bio7Dialog.message("Raw data (as.raw(yourData)) is required for the byte transfer!");
							}

						}

					} else {
						Bio7Dialog.message("Specified image data is not numeric!");
					}
				} else {
					Bio7Dialog.message("Specified image data not existent\n" + "in the R workspace!\n (The word image is also forbidden for\n a transfer to ImageJ!)");
				}
			} else {
				Bio7Dialog.message("No image data name specified!");
			}
		}
	}

	/* Shown in the thread of the user interface (as for Python) */
	private static void show(ImagePlus image) {
		org.eclipse.swt.widgets.Display.getDefault().asyncExec(() -> {
			try {
				image.show();
			} catch (Throwable e) {
				Bio7Dialog.message("Pic-> (image from R): the image could not be shown:\n" + e);
			}
		});
	}

	/*
	 * A colour image from the RGB data of Pic<- (RGB Byte): the integer matrix
	 * (pixels, 3: R, G, B) or the vectors name_R, name_G, name_B, the pixels in the
	 * order of the rows with imageSizeX and imageSizeY. False if the data is not
	 * available (e.g., packed RGB values for Colour).
	 */
	private boolean rgbFromR() {
		try {
			if (!c.eval("exists('imageSizeX') && exists('imageSizeY')").booleans()[0]) {
				return false;
			}
			int w = (int) c.eval("imageSizeX").firstDouble();
			int h = (int) c.eval("imageSizeY").firstDouble();
			int n = w * h;
			double[] r, g, b;
			String test = "exists('" + name + "') && is.matrix(" + name + ") && ncol(" + name + ") == 3 && nrow(" + name + ") == " + n;
			if (c.eval(test).booleans()[0]) {
				double[] v = c.eval("as.double(" + name + ")").doubles();
				r = java.util.Arrays.copyOfRange(v, 0, n);
				g = java.util.Arrays.copyOfRange(v, n, 2 * n);
				b = java.util.Arrays.copyOfRange(v, 2 * n, 3 * n);
			} else if (c.eval("all(sapply(paste0('" + name + "', c('_R', '_G', '_B')), function(v) exists(v) && length(get(v)) == " + n + "))").booleans()[0]) {
				r = c.eval("as.double(as.integer(" + name + "_R))").doubles();
				g = c.eval("as.double(as.integer(" + name + "_G))").doubles();
				b = c.eval("as.double(as.integer(" + name + "_B))").doubles();
			} else {
				return false;
			}
			int[] px = new int[n];
			for (int i = 0; i < n; i++) {
				px[i] = 0xff000000 | (channel(r[i]) << 16) | (channel(g[i]) << 8) | channel(b[i]);
			}
			show(new ImagePlus(name, new ColorProcessor(w, h, px)));
			return true;
		} catch (RException e) {
			throw new IllegalStateException(e.getMessage(), e);
		}
	}

	private static int channel(double v) {
		return Double.isNaN(v) ? 0 : (int) Math.max(0, Math.min(255, Math.round(v)));
	}

}
