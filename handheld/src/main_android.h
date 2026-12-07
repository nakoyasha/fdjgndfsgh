#ifndef MAIN_CLASS
#error "Error: MAIN_CLASS must have been defined to your main class (e.g. #define MAIN_CLASS MyApp)"
#endif

//
// Android NativeActivity glue: EGL setup, input translation and app commands.
//
// Modernised for current Android (API 21 .. 36+):
//  - 64-bit clean, builds with current NDK / clang / libc++
//  - surface size is tracked every frame (multi-window, foldables, rotation)
//  - GUI/touch coordinates are relative to the safe area (display cutout,
//    rounded corners, visible system bars); see setSafeAreaInsets()
//

#include <jni.h>
#include <math.h>
#include <errno.h>
#include <time.h>
#include <atomic>

#include <EGL/egl.h>
#include <GLES/gl.h>

#include <android/log.h>
#include <android/looper.h>
#include <android_native_app_glue.h>

#define TAG "MAIN_CLASS"

#include "platform/log.h"
#include "platform/input/Controller.h"
#include "platform/input/Keyboard.h"
#include "platform/input/Mouse.h"
#include "platform/input/Multitouch.h"

#include "EglConfigPrinter.h"

/**
 * Shared state for our app.
 */
struct ENGINE
{
    struct android_app* app;

    int         render;
    EGLDisplay  display;
    EGLSurface  surface;
    EGLContext  context;
    int         width;
    int         height;
    int         has_focus;
    App*        userApp;
    bool        is_inited;      // EGL has been initialised at least once
    bool        app_inited;     // userApp->init() has been called
    struct AppContext  appContext;
};

//
// Safe-area insets (pixels), written from the Java UI thread via JNI and
// consumed on the native game thread.
//
static std::atomic<int> g_safeInsets[4];        // left, top, right, bottom
static std::atomic<bool> g_safeInsetsDirty(false);
// Back presses delivered through OnBackInvokedCallback (Android 13+)
static std::atomic<int> g_pendingBackPresses(0);

// Back can reach us two ways on Android 13+: OnBackInvokedCallback (Java) and,
// on some devices/keyboards, KEYCODE_BACK through the input queue. Treat
// presses from the two sources that arrive close together as one.
static const double BackDedupeMs = 350.0;
static double g_lastKeyBackMs = -1e9;       // last KEYCODE_BACK release we handled
static double g_lastCallbackBackMs = -1e9;  // last OnBackInvokedCallback we handled
static bool   g_swallowBackUp = false;

static double monotonicMs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1000000.0;
}

// Offset subtracted from every pointer coordinate so that the game sees
// coordinates relative to the safe area. Only touched on the game thread.
static int g_inputOffsetX = 0;
static int g_inputOffsetY = 0;

/**
 * Initialize an EGL context for the current display.
 */
static
int
engine_init_display( struct ENGINE* engine )
{
    LOGI("1) Initing display. Get display\n");
    // OpenGL ES 1.x (the renderer is fixed-function)
    const EGLint attribs[] =
    {
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RED_SIZE, 5,
            EGL_GREEN_SIZE, 6,
            EGL_BLUE_SIZE, 5,
            EGL_DEPTH_SIZE, 16,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES_BIT,
            EGL_NONE
    };

    EGLint w = 0, h = 0, format = 0;
    EGLint numConfigs = 0;
    EGLConfig config = 0;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLContext context = EGL_NO_CONTEXT;

    EGLDisplay display = eglGetDisplay( EGL_DEFAULT_DISPLAY );
    if( display == EGL_NO_DISPLAY )
    {
        LOGE( "!!! NO DISPLAY !!! eglGetDisplay" );
        return -1;
    }

    LOGI("2) Initialize egl\n");
    if (!eglInitialize( display, 0, 0 )) {
        LOGE("eglInitialize failed: 0x%x", eglGetError());
        return -1;
    }

    LOGI("3) Choose config\n");
    eglChooseConfig( display, attribs, NULL, 0, &numConfigs );
    if (numConfigs <= 0) {
        LOGE("No matching EGL config");
        return -1;
    }

    EGLConfig* configs = new EGLConfig[numConfigs];
    eglChooseConfig(display, attribs, configs, numConfigs, &numConfigs);

    for (int i = 0; i < numConfigs; ++i) {
        EGLint cfgFormat = 0;
        eglGetConfigAttrib( display, configs[i], EGL_NATIVE_VISUAL_ID, &cfgFormat );
        ANativeWindow_setBuffersGeometry( engine->app->window, 0, 0, cfgFormat );

        EGLSurface surf = eglCreateWindowSurface( display, configs[i], engine->app->window, NULL );
        if (surf != EGL_NO_SURFACE) {
            config = configs[i];
            surface = surf;
            format = cfgFormat;
            break;
        }
    }
    delete[] configs;

    if (surface == EGL_NO_SURFACE) {
        LOGE("Unable to create an EGL window surface: 0x%x", eglGetError());
        return -1;
    }

    LOGI("6) Creating context (visual %d)\n", format);
    context = eglCreateContext( display, config, NULL, NULL );
    if (context == EGL_NO_CONTEXT) {
        LOGE("eglCreateContext failed: 0x%x", eglGetError());
        eglDestroySurface(display, surface);
        return -1;
    }

    LOGI("7) Make current\n");
    if( eglMakeCurrent( display, surface, surface, context ) == EGL_FALSE )
    {
        LOGW("Unable to eglMakeCurrent");
        return -1;
    }
    LOGI("8) Query stats and set values\n");

    eglQuerySurface( display, surface, EGL_WIDTH, &w );
    eglQuerySurface( display, surface, EGL_HEIGHT, &h );

    // NOTE: the old code swapped w/h when the surface was portrait. That
    // stretched the image whenever the window was genuinely portrait (split
    // screen, desktop windows, large screens). Use the real size instead.

    engine->display = engine->appContext.display = display;
    engine->context = engine->appContext.context = context;
    engine->surface = engine->appContext.surface = surface;
    engine->width   = w;
    engine->height  = h;
    LOGI("9) Set-up viewport %d x %d\n", w, h);

    glViewport( 0, 0, w, h );
    LOGI("X) Graphics set-up finished!\n");

    // Sync to every display refresh. (Was 2, i.e. 30 fps on a 60 Hz panel.)
    eglSwapInterval(display, 1);

    // Graphics are lost on surface re-creation; reload them
    if (engine->app_inited) {
        engine->userApp->onGraphicsReset(engine->appContext);
        engine->userApp->setSize(w, h);
    }

    engine->is_inited = true;
    return 0;
}

/**
 * Tear down the EGL context currently associated with the display.
 */
static
void
engine_term_display( struct ENGINE* engine )
{
    if( engine->display != EGL_NO_DISPLAY )
    {
        eglMakeCurrent( engine->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT );

        if( engine->context != EGL_NO_CONTEXT )
        {
            eglDestroyContext( engine->display, engine->context );
        }

        if( engine->surface != EGL_NO_SURFACE )
        {
            eglDestroySurface( engine->display, engine->surface );
        }

        eglTerminate( engine->display );
    }

    engine->display = engine->appContext.display = EGL_NO_DISPLAY;
    engine->context = engine->appContext.context = EGL_NO_CONTEXT;
    engine->surface = engine->appContext.surface = EGL_NO_SURFACE;
}

/**
 * The window can change size without being re-created (multi-window, freeform
 * windows, foldables, rotation on large screens). Poll the EGL surface size
 * and forward changes to the game.
 */
static void engine_check_resize( struct ENGINE* engine )
{
    if (engine->surface == EGL_NO_SURFACE)
        return;

    EGLint w = 0, h = 0;
    eglQuerySurface( engine->display, engine->surface, EGL_WIDTH, &w );
    eglQuerySurface( engine->display, engine->surface, EGL_HEIGHT, &h );
    if (w <= 0 || h <= 0)
        return;

    if (w != engine->width || h != engine->height) {
        LOGI("Surface resized: %d x %d -> %d x %d\n", engine->width, engine->height, w, h);
        engine->width = w;
        engine->height = h;
        glViewport(0, 0, w, h);
        if (engine->app_inited)
            engine->userApp->setSize(w, h);
    }
}

/**
 * Apply safe-area insets reported by the Java side (if they changed).
 */
static void engine_apply_safe_area( struct ENGINE* engine )
{
    if (!g_safeInsetsDirty.exchange(false))
        return;

    const int l = g_safeInsets[0].load();
    const int t = g_safeInsets[1].load();
    const int r = g_safeInsets[2].load();
    const int b = g_safeInsets[3].load();
    LOGI("Safe area insets: l=%d t=%d r=%d b=%d\n", l, t, r, b);

    if (engine->app_inited) {
        engine->userApp->setSafeAreaInsets(l, t, r, b);
    } else {
        // Re-flag so they get applied right after init
        g_safeInsetsDirty = true;
    }
}

//
// Mouse / touch feeding. Coordinates are translated into safe-area space.
//
static inline short toInputX(float x) { return (short)((int)x - g_inputOffsetX); }
static inline short toInputY(float y) { return (short)((int)y - g_inputOffsetY); }

static void mouseDown(int buttonId, float x, float y) {
    Mouse::feed(buttonId, 1, toInputX(x), toInputY(y));
}

static void mouseUp(int buttonId, float x, float y) {
    Mouse::feed(buttonId, 0, toInputX(x), toInputY(y));
}

static void mouseMove(float x, float y) {
    Mouse::feed(0, 0, toInputX(x), toInputY(y));
}

__inline static float padXtoSigned(int x) {
    return (x - 483.0f) * 0.002070393374741201f;
}
__inline static float padYtoSigned(int y) {
    return (y - 180.0f) * 0.005555555555555556f;
}

static void trackpadPress(int x, int y) {
    Controller::feed(1, Controller::STATE_TOUCH, padXtoSigned(x), padYtoSigned(y));
}
static void trackpadMove(int x, int y) {
    Controller::feed(1, Controller::STATE_MOVE, padXtoSigned(x), padYtoSigned(y));
}
static void trackpadRelease(int x, int y) {
    Controller::feed(1, Controller::STATE_RELEASE, padXtoSigned(x), padYtoSigned(y));
}

// Non-touchscreen input (Xperia Play touchpad, mouse-only devices)
static
int32_t
handle_xperia_input( struct android_app* app, AInputEvent* event )
{
    if( AInputEvent_getType(event) == AINPUT_EVENT_TYPE_MOTION )
    {
        int nPointerCount   = AMotionEvent_getPointerCount( event );
        int nSourceId       = AInputEvent_getSource( event );
        int nAction     = AMOTION_EVENT_ACTION_MASK & AMotionEvent_getAction( event );
        int isTrackpad  =(nSourceId == AINPUT_SOURCE_TOUCHPAD);
        int n;

        for( n = 0 ; n < nPointerCount ; ++n )
        {
            // We don't care about secondary pointers right now
            if( !isTrackpad ) {
                if (nAction == AMOTION_EVENT_ACTION_POINTER_DOWN || nAction == AMOTION_EVENT_ACTION_POINTER_UP )
                    continue;
            }

            float fx = AMotionEvent_getX( event, n );
            float fy = AMotionEvent_getY( event, n );
            int x = (int)fx;
            int y = (int)fy;

            if( nAction == AMOTION_EVENT_ACTION_DOWN || nAction == AMOTION_EVENT_ACTION_POINTER_DOWN ) {
                if (isTrackpad) trackpadPress(x, y);
                else            mouseDown(1, fx, fy);
            }
            else if( nAction == AMOTION_EVENT_ACTION_UP || nAction == AMOTION_EVENT_ACTION_POINTER_UP ) {
                if (isTrackpad) trackpadRelease(x, y);
                else            mouseUp(1, fx, fy);
            } else if (nAction == AMOTION_EVENT_ACTION_MOVE ) {
                if (isTrackpad) trackpadMove(x, y);
                else            mouseMove(fx, fy);
            }
        }
        return 1;
    }
    return 0;
}

static int convertAndroidKeyCodeToWindowsKeyCode(int keyCode) {
	switch(keyCode) {
		case AKEYCODE_DEL:   return Keyboard::KEY_BACKSPACE;
		case AKEYCODE_ENTER: return Keyboard::KEY_RETURN;
		default: return 0;
	}
}

static
int32_t
handle_keyboard_input( struct android_app* app, AInputEvent* event )
{
    if( AInputEvent_getType(event) == AINPUT_EVENT_TYPE_KEY )
    {
       struct ENGINE* engine = (struct ENGINE*)app->userData;
       bool isDown = AKeyEvent_getAction(event) == AKEY_EVENT_ACTION_DOWN;
       int keyCode = AKeyEvent_getKeyCode(event);
       int metaState = AKeyEvent_getMetaState(event);
       int deviceId = AInputEvent_getDeviceId(event);
       bool pressedBack = (keyCode == AKEYCODE_BACK) && ((metaState & AMETA_ALT_ON) == 0);
       bool isRepeat = AKeyEvent_getRepeatCount(event) > 0;
       if (!isRepeat){
		   if (!pressedBack) {
               int key = convertAndroidKeyCodeToWindowsKeyCode(keyCode);
               if (key == 0) key = keyCode;
			   Keyboard::feed(key, isDown);
			   if(isDown) {
				   int uniChar = engine->appContext.platform->getKeyFromKeyCode(keyCode, metaState, deviceId);
				   if(uniChar > 31 && uniChar < 127) {
					   Keyboard::feedText((char)uniChar);
				   }
			   }
		   }
       }
       if (pressedBack)
       {
           if (!engine->app_inited)
               return 1;
           if (isRepeat)
               return 1;
           // Already handled through OnBackInvokedCallback?
           if (isDown && monotonicMs() - g_lastCallbackBackMs < BackDedupeMs) {
               g_swallowBackUp = true;
               return 1;
           }
           if (!isDown && g_swallowBackUp) {
               g_swallowBackUp = false;
               return 1;
           }
           if (!isDown)
               g_lastKeyBackMs = monotonicMs();
           if (!engine->userApp->handleBack(isDown))
           {
               return 0;
           }
           return 1;
       }

       bool volumeButton = (keyCode == AKEYCODE_VOLUME_UP) || (keyCode == AKEYCODE_VOLUME_DOWN) || (keyCode == AKEYCODE_VOLUME_MUTE);
       bool handled = !volumeButton;
       return handled;
    }

    return 0;
}

static
int32_t
handle_touch_input( struct android_app* app, AInputEvent* event )
{
    if( AInputEvent_getType(event) != AINPUT_EVENT_TYPE_MOTION )
        return 0;

    int nSourceId   = AInputEvent_getSource( event );
	if (nSourceId == AINPUT_SOURCE_TOUCHPAD)
		return 0;

    int fullAction  = AMotionEvent_getAction( event );
    int nAction     = AMOTION_EVENT_ACTION_MASK & fullAction;
    int pointerIndex = (fullAction & AMOTION_EVENT_ACTION_POINTER_INDEX_MASK) >> AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT;
    int pointerId = AMotionEvent_getPointerId(event, pointerIndex);
    float x = AMotionEvent_getX(event, pointerIndex);
    float y = AMotionEvent_getY(event, pointerIndex);

    switch (nAction) {
        case AMOTION_EVENT_ACTION_POINTER_DOWN:
        case AMOTION_EVENT_ACTION_DOWN:
            mouseDown(1, x, y);
            Multitouch::feed(1, 1, toInputX(x), toInputY(y), (char)pointerId);
            break;
        case AMOTION_EVENT_ACTION_POINTER_UP:
        case AMOTION_EVENT_ACTION_UP:
            mouseUp(1, x, y);
            Multitouch::feed(1, 0, toInputX(x), toInputY(y), (char)pointerId);
            break;
        case AMOTION_EVENT_ACTION_CANCEL: {
            // Gesture navigation / system took over the touch stream:
            // release every pointer so nothing stays "held down".
            int pcount = AMotionEvent_getPointerCount(event);
            for (int i = 0; i < pcount; ++i) {
                int pp = AMotionEvent_getPointerId(event, i);
                float xx = AMotionEvent_getX(event, i);
                float yy = AMotionEvent_getY(event, i);
                Multitouch::feed(1, 0, toInputX(xx), toInputY(yy), (char)pp);
            }
            mouseUp(1, x, y);
            break;
        }
        case AMOTION_EVENT_ACTION_MOVE: {
    		int pcount = AMotionEvent_getPointerCount(event);
    		for (int i = 0; i < pcount; ++i) {
    			int pp = AMotionEvent_getPointerId(event, i);
    			float xx = AMotionEvent_getX(event, i);
    			float yy = AMotionEvent_getY(event, i);
                mouseMove(xx, yy);
                Multitouch::feed(0, 0, toInputX(xx), toInputY(yy), (char)pp);
    		}
            break;
        }
        default:
            break;
    }
    return 0;
}

/**
 * Process the next input event.
 */
static
int32_t
engine_handle_input( struct android_app* app, AInputEvent* event )
{
    if (AInputEvent_getType(event) == AINPUT_EVENT_TYPE_KEY)
        return handle_keyboard_input(app, event);

    const bool isTouchscreen = ((struct ENGINE*)app->userData)->appContext.platform->supportsTouchscreen();
    if (isTouchscreen) {
        return handle_touch_input(app, event);
    } else {
        // Xperia Play touchpad / devices without a touch screen
        return handle_xperia_input(app, event);
    }
}

/**
 * Process the next main command.
 */
static
void
engine_handle_cmd( struct android_app* app, int32_t cmd )
{
    struct ENGINE* engine = (struct ENGINE*)app->userData;
    switch( cmd )
    {
        case APP_CMD_SAVE_STATE:
        {
            void* savedState = 0;
            int savedStateSize = 0;
            if (engine->app_inited)
                engine->userApp->saveState(&savedState, &savedStateSize);
            if (savedStateSize > 0) {
                app->savedState = savedState;
                app->savedStateSize = (size_t)savedStateSize;
            }
        }
        break;

        case APP_CMD_INIT_WINDOW:
            if( engine->app->window != NULL )
                engine_init_display( engine );
            break;

        case APP_CMD_TERM_WINDOW:
            engine_term_display( engine );
            break;

        case APP_CMD_WINDOW_RESIZED:
        case APP_CMD_CONFIG_CHANGED:
        case APP_CMD_CONTENT_RECT_CHANGED:
            engine_check_resize( engine );
            break;

        case APP_CMD_GAINED_FOCUS:
        case APP_CMD_LOST_FOCUS:
            break;

        case APP_CMD_PAUSE:
            engine->has_focus = 0;
            // Save now: a backgrounded app can be killed without warning.
            if (engine->app_inited && engine->surface != EGL_NO_SURFACE)
                engine->userApp->onAppSuspended();
            break;
        case APP_CMD_RESUME:
            engine->has_focus = 1;
            break;
        default:
            break;
    }
}

/**
 * This is the main entry point of a native application that is using
 * android_native_app_glue.  It runs in its own thread, with its own
 * event loop for receiving input events and doing other things (rendering).
 */
void
android_main( struct android_app* state );
