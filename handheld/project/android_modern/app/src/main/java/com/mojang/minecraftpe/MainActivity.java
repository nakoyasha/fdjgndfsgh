package com.mojang.minecraftpe;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Map;

import com.mojang.android.StringValue;
import com.mojang.android.licensing.LicenseCodes;

import android.app.AlertDialog;
import android.app.Dialog;
import android.app.NativeActivity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.DialogInterface.OnCancelListener;
import android.content.DialogInterface.OnClickListener;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.Bitmap.CompressFormat;
import android.graphics.BitmapFactory;
import android.graphics.Insets;
import android.graphics.Rect;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.preference.PreferenceManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.RoundedCorner;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.inputmethod.InputMethodManager;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/**
 * Java side of the game. The game itself runs in native code
 * (android_main in main_android.cpp); native code calls back into the
 * methods below through JNI, so their names and signatures must not change.
 *
 * Modernised for current Android:
 *  - edge-to-edge, immersive full screen, drawn into the display cutout
 *  - the safe area (cutout, rounded corners, visible bars) is sent to native
 *    code so the GUI and touch controls stay clear of it
 *  - predictive back (OnBackInvokedCallback) on Android 13+
 *  - app-specific storage (no storage permission needed)
 *  - current vibration, window-metrics and key-map APIs
 */
public class MainActivity extends NativeActivity {
	private static final String TAG = "MCPE";

	private boolean _isTouchscreen = true;
	private int _viewDistance = 2;

	private WifiManager.MulticastLock _multicastLock;
	private OnBackInvokedCallback _backCallback;

	/** Called when the activity is first created. */
	@Override
	public void onCreate(Bundle savedInstanceState) {
		getOptionStrings(); // Updates settings
		setVolumeControlStream(AudioManager.STREAM_MUSIC);

		// Must be configured before NativeActivity creates its surface
		setupWindow();

		super.onCreate(savedInstanceState);
		nativeRegisterThis();

		setupInsetsListener();
		setupBackHandling();
		hideSystemBars();
	}

	//
	// Window / edge-to-edge / display cutout
	//
	private void setupWindow() {
		Window w = getWindow();
		w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

		if (Build.VERSION.SDK_INT >= 28) {
			WindowManager.LayoutParams lp = w.getAttributes();
			// Render behind the cutout on every edge; the GUI is kept out of it
			// by the safe-area insets instead of letterboxing the whole game.
			lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
					? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
					: WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
			w.setAttributes(lp);
		}

		if (Build.VERSION.SDK_INT >= 30) {
			w.setDecorFitsSystemWindows(false);
		}
	}

	@SuppressWarnings("deprecation")
	private void hideSystemBars() {
		Window w = getWindow();
		if (Build.VERSION.SDK_INT >= 30) {
			WindowInsetsController c = w.getInsetsController();
			if (c != null) {
				c.hide(WindowInsets.Type.systemBars());
				c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
			}
		} else {
			w.getDecorView().setSystemUiVisibility(
					View.SYSTEM_UI_FLAG_LAYOUT_STABLE
					| View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
					| View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
					| View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
					| View.SYSTEM_UI_FLAG_FULLSCREEN
					| View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
		}
	}

	private void setupInsetsListener() {
		final View decor = getWindow().getDecorView();
		decor.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
			public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
				reportSafeArea(insets);
				return v.onApplyWindowInsets(insets);
			}
		});
		decor.requestApplyInsets();
	}

	private int _lastSafe[] = { -1, -1, -1, -1 };

	/**
	 * Computes the region the GUI must stay out of, in pixels of the game
	 * surface: the display cutout, rounded display corners and any system bar
	 * that is currently visible (bars are hidden in immersive mode, and
	 * transiently revealed bars don't report insets).
	 */
	@SuppressWarnings("deprecation")
	private void reportSafeArea(WindowInsets insets) {
		int l = 0, t = 0, r = 0, b = 0;

		if (Build.VERSION.SDK_INT >= 30) {
			Insets i = insets.getInsets(WindowInsets.Type.displayCutout() | WindowInsets.Type.systemBars());
			l = i.left; t = i.top; r = i.right; b = i.bottom;
		} else {
			l = insets.getSystemWindowInsetLeft();
			t = insets.getSystemWindowInsetTop();
			r = insets.getSystemWindowInsetRight();
			b = insets.getSystemWindowInsetBottom();
			if (Build.VERSION.SDK_INT >= 28) {
				DisplayCutout dc = insets.getDisplayCutout();
				if (dc != null) {
					l = Math.max(l, dc.getSafeInsetLeft());
					t = Math.max(t, dc.getSafeInsetTop());
					r = Math.max(r, dc.getSafeInsetRight());
					b = Math.max(b, dc.getSafeInsetBottom());
				}
			}
		}

		// Rounded corners: keep the GUI out of the clipped part of each corner.
		// A square of side radius*(1 - 1/sqrt(2)) fits outside the arc's 45 degree point.
		if (Build.VERSION.SDK_INT >= 31) {
			final float k = 0.2929f;
			RoundedCorner c;
			c = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT);
			if (c != null) { int p = (int)(c.getRadius() * k); l = Math.max(l, p); t = Math.max(t, p); }
			c = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT);
			if (c != null) { int p = (int)(c.getRadius() * k); r = Math.max(r, p); t = Math.max(t, p); }
			c = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT);
			if (c != null) { int p = (int)(c.getRadius() * k); l = Math.max(l, p); b = Math.max(b, p); }
			c = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT);
			if (c != null) { int p = (int)(c.getRadius() * k); r = Math.max(r, p); b = Math.max(b, p); }
		}

		if (l == _lastSafe[0] && t == _lastSafe[1] && r == _lastSafe[2] && b == _lastSafe[3])
			return;
		_lastSafe[0] = l; _lastSafe[1] = t; _lastSafe[2] = r; _lastSafe[3] = b;

		Log.i(TAG, "Safe area insets: l=" + l + " t=" + t + " r=" + r + " b=" + b);
		nativeOnSafeAreaChanged(l, t, r, b);
	}

	//
	// Back handling
	//
	private void setupBackHandling() {
		if (Build.VERSION.SDK_INT >= 33) {
			// Android 13+ (and mandatory when targeting 16+): back arrives here,
			// not as KEYCODE_BACK. Always consume it and let the game decide
			// (close a screen, pause, ...), like the original onBackPressed().
			_backCallback = new OnBackInvokedCallback() {
				public void onBackInvoked() {
					nativeOnBackPressed();
				}
			};
			getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
					OnBackInvokedDispatcher.PRIORITY_DEFAULT, _backCallback);
		}
	}

	@Override
	public boolean onKeyUp(int keyCode, KeyEvent event) {
		if (keyCode == KeyEvent.KEYCODE_BACK) {
			// Handled in native code (KEYCODE_BACK via the input queue)
			return true;
		}
		return super.onKeyUp(keyCode, event);
	}

	@Override
	@SuppressWarnings("deprecation")
	public void onBackPressed() {
		// Never let the system finish the activity on back; the game
		// handles back itself (pre-Android 13 via KEYCODE_BACK).
		Log.w(TAG, "Java - onBackPressed");
	}

	@Override
	public void onWindowFocusChanged(boolean hasFocus) {
		super.onWindowFocusChanged(hasFocus);
		if (hasFocus)
			hideSystemBars();
	}

	//
	// Dialogs
	//
	private void createAlertDialog(boolean hasOkButton, boolean hasCancelButton, boolean preventBackKey) {
		AlertDialog.Builder builder = new AlertDialog.Builder(this);

		builder.setTitle("");
		if (preventBackKey)
			builder.setCancelable(false);

		builder.setOnCancelListener(new OnCancelListener() {
			public void onCancel(DialogInterface dialog) {
				onDialogCanceled();
			}
		});

		if (hasOkButton)
			builder.setPositiveButton(android.R.string.ok, new OnClickListener() {
				public void onClick(DialogInterface dialog, int which) { onDialogCompleted(); }});

		if (hasCancelButton)
			builder.setNegativeButton(android.R.string.cancel, new OnClickListener() {
				public void onClick(DialogInterface dialog, int which) { onDialogCanceled(); }});

		mDialog = builder.create();
		mDialog.setOwnerActivity(this);
	}

	private void createFullScreenDialog(boolean preventBackKey) {
		Dialog d = new Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
		d.setCancelable(!preventBackKey);
		d.setOnCancelListener(new OnCancelListener() {
			public void onCancel(DialogInterface dialog) {
				onDialogCanceled();
			}
		});
		d.setOwnerActivity(this);
		mDialog = d;
	}

	/** Keeps a full-screen dialog's content out of the system bars, cutout and keyboard. */
	private void applyDialogInsets(final View content) {
		if (Build.VERSION.SDK_INT < 30)
			return;
		content.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
			public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
				Insets i = insets.getInsets(WindowInsets.Type.systemBars()
						| WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
				v.setPadding(i.left, i.top, i.right, i.bottom);
				return WindowInsets.CONSUMED;
			}
		});
	}

	static private boolean _isPowerVr = false;
	public void setIsPowerVR(boolean status) { MainActivity._isPowerVr = status; }
	static public boolean isPowerVR() { return _isPowerVr; }

	/**
	 * True when the touch screen is the primary input. Only the Xperia Play
	 * (with its slide-out game pad + touch pad) uses the alternative controls.
	 */
	public boolean supportsTouchscreen() {
		if (isXperiaPlay()) return false;
		return true;
	}

	static public boolean isXperiaPlay() {
		final String[] tags = {	android.os.Build.MODEL,
								android.os.Build.DEVICE,
								android.os.Build.PRODUCT};
		for (String tag : tags) {
			if (tag == null) continue;
			tag = tag.toLowerCase();
			if (tag.indexOf("r800") >= 0) return true;
			if (tag.indexOf("so-01d") >= 0) return true;
			if (tag.indexOf("xperia") >= 0 && tag.indexOf("play") >= 0) return true;
		}
		return false;
	}

	public int getKeyFromKeyCode(int keyCode, int metaState, int deviceId) {
		KeyCharacterMap map = null;
		try {
			map = KeyCharacterMap.load(deviceId);
		} catch (Exception e) {
			// e.g. UnavailableException for virtual / disconnected devices
		}
		if (map == null) {
			try {
				map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
			} catch (Exception e) {
				return 0;
			}
		}
		return map.get(keyCode, metaState);
	}

	static public void saveScreenshot(String filename, int w, int h, int[] pixels) {
		Bitmap bitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888);

		File parent = new File(filename).getParentFile();
		if (parent != null && !parent.exists())
			parent.mkdirs();

		FileOutputStream fos = null;
		try {
			fos = new FileOutputStream(filename);
			bitmap.compress(CompressFormat.JPEG, 85, fos);
			fos.flush();
		} catch (FileNotFoundException e) {
			Log.e(TAG, "Couldn't create file: " + filename, e);
		} catch (IOException e) {
			Log.e(TAG, "Couldn't write file: " + filename, e);
		} finally {
			if (fos != null) {
				try { fos.close(); } catch (IOException e) {}
			}
			bitmap.recycle();
		}
	}

	public byte[] getFileDataBytes(String filename) {
		AssetManager assets = getAssets();

		BufferedInputStream bis;
		try {
			InputStream is = assets.open(filename);
			bis = new BufferedInputStream(is);
		} catch (IOException e) {
			Log.w(TAG, "getFileDataBytes: could not open " + filename);
			return null;
		}

		ByteArrayOutputStream s = new ByteArrayOutputStream(4096);
		byte[] tmp = new byte[4096];

		try {
			while (true) {
				int count = bis.read(tmp);
				if (count <= 0) break;
				s.write(tmp, 0, count);
			}
		} catch (IOException e) {
		} finally {
			try { bis.close(); }
			catch (IOException e) {}
		}

		return s.toByteArray();
	}

	public int[] getImageData(String filename) {
		AssetManager assets = getAssets();

		InputStream inputStream = null;
		try {
			inputStream = assets.open(filename);
		} catch (IOException e) {
			Log.w(TAG, "getImageData: Could not open image " + filename);
			return null;
		}

		BitmapFactory.Options opts = new BitmapFactory.Options();
		opts.inScaled = false;
		opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
		// Keep exact colour values for (semi-)transparent pixels; the game does
		// its own blending.
		opts.inPremultiplied = false;

		Bitmap bm;
		try {
			bm = BitmapFactory.decodeStream(inputStream, null, opts);
		} finally {
			try { inputStream.close(); } catch (IOException e) {}
		}
		if (bm == null) {
			Log.w(TAG, "getImageData: Could not decode image " + filename);
			return null;
		}

		int w = bm.getWidth();
		int h = bm.getHeight();

		int[] pixels = new int[w * h + 2];
		pixels[0] = w;
		pixels[1] = h;
		bm.getPixels(pixels, 2, w, 0, 0, w, h);
		bm.recycle();

		return pixels;
	}

	/** Base folder for worlds/options/screenshots ("<base>/games/com.mojang/..."). */
	public String getGameStoragePath() {
		// App-specific external storage: no permission needed on any version,
		// and still reachable from a PC over USB (Android/data/<package>/files).
		File dir = null;
		try {
			dir = getExternalFilesDir(null);
		} catch (Exception e) {
			dir = null;
		}
		if (dir == null)
			dir = getFilesDir();

		File games = new File(dir, "games/com.mojang");
		if (!games.exists())
			games.mkdirs();

		return dir.getAbsolutePath();
	}

	@SuppressWarnings("deprecation")
	private Rect getWindowBounds() {
		if (Build.VERSION.SDK_INT >= 30) {
			WindowMetrics wm = getWindowManager().getCurrentWindowMetrics();
			return wm.getBounds();
		}
		DisplayMetrics metrics = new DisplayMetrics();
		getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
		return new Rect(0, 0, metrics.widthPixels, metrics.heightPixels);
	}

	public int getScreenWidth() {
		Rect r = getWindowBounds();
		return Math.max(r.width(), r.height());
	}
	public int getScreenHeight() {
		Rect r = getWindowBounds();
		return Math.min(r.width(), r.height());
	}
	public float getPixelsPerMillimeter() {
		DisplayMetrics metrics = getResources().getDisplayMetrics();
		return (metrics.xdpi + metrics.ydpi) * 0.5f / 25.4f;
	}

	public int checkLicense() { return LicenseCodes.LICENSE_OK; }

	public String getDateString(int s) {
		synchronized (DateFormat) {
			return DateFormat.format(new Date(s * 1000L));
		}
	}

	public boolean hasBuyButtonWhenInvalidLicense() { return true; }

	public void postScreenshotToFacebook(String filename, int w, int h, int[] pixels) {
		return;
	}

	@Override
	protected void onActivityResult(int requestCode, int resultCode, Intent data) {
		super.onActivityResult(requestCode, resultCode, data);
		if (requestCode == DialogDefinitions.DIALOG_MAINMENU_OPTIONS) {
			_userInputStatus = 1;
		}
	}

	public void quit() {
		runOnUiThread(new Runnable() {
			public void run() { finish(); } });
	}

	public void displayDialog(int dialogId) {

		if (dialogId == DialogDefinitions.DIALOG_CREATE_NEW_WORLD) {
			chooseDialog(R.layout.create_new_world,
				new int[] { R.id.editText_worldName,
							R.id.editText_worldSeed,
							R.id.button_gameMode},
				false, // Don't prevent back key
				R.id.button_createworld_create,
				R.id.button_createworld_cancel
			);
		} else if (dialogId == DialogDefinitions.DIALOG_MAINMENU_OPTIONS) {
			Intent intent = new Intent(this, MainMenuOptionsActivity.class);
			intent.putExtra("preferenceId", R.xml.preferences);
			startActivityForResult(intent, dialogId);
		} else if (dialogId == DialogDefinitions.DIALOG_RENAME_MP_WORLD) {
			chooseDialog(R.layout.rename_mp_world,
				new int[] { R.id.editText_worldNameRename },
				false
			);
		}
	}

	void chooseDialog(final int layoutId, final int[] viewIds) {
		chooseDialog(layoutId, viewIds, true);
	}
	void chooseDialog(final int layoutId, final int[] viewIds, final boolean hasCancelButton) {
		chooseDialog(layoutId, viewIds, hasCancelButton, true);
	}
	void chooseDialog(final int layoutId, final int[] viewIds, final boolean hasCancelButton, final boolean preventBackKey) {
		chooseDialog(layoutId, viewIds, preventBackKey, 0, hasCancelButton? 0 : -1);
	}
	void chooseDialog(final int layoutId, final int[] viewIds, final boolean preventBackKey, final int okButtonId, final int cancelButtonId) {
		_userInputValues.clear();

		runOnUiThread(new Runnable() {
			public void run() {
				if (isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed()))
					return;

				// A layout that brings its own buttons (e.g. "create world") is shown
				// as a real full-screen dialog; a stock AlertDialog adds a rounded
				// panel and padding around it and doesn't respect the display cutout.
				final boolean ownButtons = (okButtonId != 0 && okButtonId != -1);
				if (ownButtons)
					createFullScreenDialog(preventBackKey);
				else
					createAlertDialog(okButtonId==0, cancelButtonId==0, preventBackKey);
				LayoutInflater li = LayoutInflater.from(MainActivity.this);

				try {
					View view = li.inflate(layoutId, null);
					if (okButtonId != 0 && okButtonId != -1) {
						View b = view.findViewById(okButtonId);
						if (b != null)
							b.setOnClickListener(new View.OnClickListener()
								{ public void onClick(View v) { if (mDialog != null) mDialog.dismiss(); onDialogCompleted(); }});
					}
					if (cancelButtonId != 0 && cancelButtonId != -1) {
						View b = view.findViewById(cancelButtonId);
						if (b != null)
							b.setOnClickListener(new View.OnClickListener()
								{ public void onClick(View v) { if (mDialog != null) mDialog.cancel(); }});
					}

					if (ownButtons) {
						applyDialogInsets(view);
						MainActivity.this.mDialog.setContentView(view);
					} else {
						((AlertDialog) MainActivity.this.mDialog).setView(view);
					}

					if (viewIds != null)
						for (int viewId : viewIds) {
							View v = view.findViewById(viewId);
							if (v instanceof StringValue)
								_userInputValues.add( (StringValue) v );
							else if (v instanceof TextView)
								_userInputValues.add(new TextViewReader((TextView)v));
						}

				} catch (Error e) {
					e.printStackTrace();
				}

				MainActivity.this.mDialog.show();
				Window dw = MainActivity.this.mDialog.getWindow();
				if (dw != null) {
					dw.setLayout(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
					dw.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
					if (Build.VERSION.SDK_INT >= 28) {
						WindowManager.LayoutParams lp = dw.getAttributes();
						lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
						dw.setAttributes(lp);
					}
				}
			}
		});
	}

	public void tick() {}

	public String[] getOptionStrings() {
		SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
		Map<String, ?> m = prefs.getAll();

		String[] tmpOut = new String[m.size() * 2];

		int n = 0;
		for (Map.Entry<String, ?> e : m.entrySet()) {
			String key   = e.getKey();
			Object raw   = e.getValue();
			if (key == null || raw == null)
				continue;
			String value = raw.toString();

			//
			// This can be used to correct differences between the different
			// platforms, such as Android not supporting floating point
			// ranges for Sliders/SeekBars: {0..100} - TRANSFORM -> {0..1}
			//
			try {
				if (key.equals(MainMenuOptionsActivity.Controls_UseTouchscreen))
					_isTouchscreen = !isXperiaPlay() || (Boolean) raw;

				if (key.equals(MainMenuOptionsActivity.Graphics_LowQuality))
					_viewDistance = ((Boolean) raw) ? 3 : 2;

				if (key.equals(MainMenuOptionsActivity.Internal_Game_DifficultyPeaceful)) {
					key = MainMenuOptionsActivity.Game_DifficultyLevel;
					value = ((Boolean) raw) ? "0" : "2";
				}

				if (key.equals(MainMenuOptionsActivity.Controls_Sensitivity))
					value = Double.toString( 0.01 * Integer.parseInt(value) );
			} catch (Exception exc) {}

			tmpOut[n++] = key;
			tmpOut[n++] = value;
		}

		// Copy over the enabled preferences
		String[] out = new String[n];
		for (int i = 0; i < n; ++i)
			out[i] = tmpOut[i];

		return out;
	}

	public void buyGame() {}

	public String getPlatformStringVar(int id) {
		if (id == 0) return android.os.Build.MODEL;
		return null;
	}

	public boolean isNetworkEnabled(boolean onlyWifiAllowed) {
		return true;
	}

	private volatile int _userInputStatus = -1;
	private volatile String[] _userInputText = null;
	private final ArrayList<StringValue> _userInputValues = new ArrayList<StringValue>();
	public void initiateUserInput(int id) {
		_userInputText = null;
		_userInputStatus = -1;
	}
	public int getUserInputStatus() { return _userInputStatus; }
	public String[] getUserInputString() { return _userInputText; }

	private Dialog mDialog;
	private final DateFormat DateFormat = new SimpleDateFormat();

	@SuppressWarnings("deprecation")
	public void vibrate(int milliSeconds) {
		Vibrator v;
		if (Build.VERSION.SDK_INT >= 31) {
			VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
			v = vm != null ? vm.getDefaultVibrator() : null;
		} else {
			v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
		}
		if (v == null || !v.hasVibrator())
			return;
		if (Build.VERSION.SDK_INT >= 26)
			v.vibrate(VibrationEffect.createOneShot(Math.max(1, milliSeconds), VibrationEffect.DEFAULT_AMPLITUDE));
		else
			v.vibrate(milliSeconds);
	}

	private void onDialogCanceled() {
		_userInputStatus = 0;
		hideSoftKeyboard();
	}

	private void onDialogCompleted() {
		int size = _userInputValues.size();
		String[] text = new String[size];
		for (int i = 0; i < size; ++i) {
			text[i] = _userInputValues.get(i).getStringValue();
		}
		_userInputText = text;
		_userInputStatus = 1;
		hideSoftKeyboard();
	}

	private void hideSoftKeyboard() {
		InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
		View decor = getWindow().getDecorView();
		if (imm != null && decor != null)
			imm.hideSoftInputFromWindow(decor.getWindowToken(), 0);
	}

	//
	// Lifecycle
	//
	@Override
	protected void onResume() {
		super.onResume();
		hideSystemBars();
		acquireMulticastLock();
	}

	@Override
	protected void onPause() {
		releaseMulticastLock();
		super.onPause();
	}

	@Override
	protected void onStop() {
		nativeStopThis();
		super.onStop();
	}

	@Override
	protected void onDestroy() {
		Log.i(TAG, "onDestroy");

		if (Build.VERSION.SDK_INT >= 33 && _backCallback != null) {
			getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(_backCallback);
			_backCallback = null;
		}
		nativeUnregisterThis();
		super.onDestroy(); // blocks until the native thread has exited

		// The 2013-era engine keeps a lot of global state that isn't designed
		// to be initialised twice in one process. All configuration changes are
		// handled in place (see android:configChanges), so reaching this point
		// means the game is really going away: end the process to guarantee a
		// clean start next time.
		android.os.Process.killProcess(android.os.Process.myPid());
	}

	// LAN games are discovered with UDP broadcasts, which many Wi-Fi drivers
	// drop unless a multicast lock is held.
	private void acquireMulticastLock() {
		try {
			if (_multicastLock == null) {
				WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
				if (wifi == null) return;
				_multicastLock = wifi.createMulticastLock("mcpe-lan");
				_multicastLock.setReferenceCounted(false);
			}
			_multicastLock.acquire();
		} catch (Exception e) {
			Log.w(TAG, "Could not acquire multicast lock", e);
		}
	}

	private void releaseMulticastLock() {
		try {
			if (_multicastLock != null && _multicastLock.isHeld())
				_multicastLock.release();
		} catch (Exception e) {}
	}

	protected boolean isDemo() { return false; }

	//
	// Native interface
	//
	native void nativeRegisterThis();
	native void nativeUnregisterThis();
	native void nativeStopThis();
	native void nativeOnSafeAreaChanged(int left, int top, int right, int bottom);
	native void nativeOnBackPressed();

	static {
		System.loadLibrary("minecraftpe");
	}
}

// see client/gui/screens/DialogDefinitions.h
class DialogDefinitions {
	static final int DIALOG_CREATE_NEW_WORLD = 1;
	static final int DIALOG_NEW_CHAT_MESSAGE = 2;
	static final int DIALOG_MAINMENU_OPTIONS = 3;
	static final int DIALOG_RENAME_MP_WORLD = 4;
}

class TextViewReader implements StringValue {
	public TextViewReader(TextView view) {
		_view = view;
	}
	public String getStringValue() {
		return _view.getText().toString();
	}
	private TextView _view;
}
