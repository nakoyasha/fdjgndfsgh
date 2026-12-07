#include "App.h"
#include "AppPlatform_android.h"

// Horrible, I know. / A
#ifndef MAIN_CLASS
#include "main.cpp"
#endif

#include <pthread.h>
#include <unistd.h>
#include <string>

static AppPlatform_android appPlatform;

//
// Where worlds, options and screenshots are stored.
//
// Android 10+ no longer lets apps write to the root of shared storage
// (/sdcard/games/...), so ask the activity for its app-specific directory
// (Android/data/<package>/files, no permission needed, visible over USB).
//
static void setupExternalPath(JNIEnv* env, jobject activity, MAIN_CLASS* app)
{
    LOGI("setupExternalPath");

    std::string path;

    jclass clazz = env->GetObjectClass(activity);
    jmethodID method = env->GetMethodID(clazz, "getGameStoragePath", "()Ljava/lang/String;");
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        method = 0;
    }
    if (method) {
        jstring jpath = (jstring)env->CallObjectMethod(activity, method);
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
            jpath = NULL;
        }
        if (jpath) {
            const char* str = env->GetStringUTFChars(jpath, NULL);
            if (str) {
                path = str;
                env->ReleaseStringUTFChars(jpath, str);
            }
            env->DeleteLocalRef(jpath);
        }
    }
    env->DeleteLocalRef(clazz);

    if (path.empty()) {
        // Last resort: the internal data directory handed to NativeActivity
        LOGW("getGameStoragePath failed, falling back to internal storage");
        path = appPlatform._nativeActivity && appPlatform._nativeActivity->internalDataPath
             ? appPlatform._nativeActivity->internalDataPath : ".";
    }

    app->externalStoragePath = path;
    app->externalCacheStoragePath = path;
    LOGI("Storage path: %s", path.c_str());
}

extern "C" {
JNIEXPORT jint JNICALL
	JNI_OnLoad( JavaVM * vm, void * reserved )
	{
		LOGI("Entering OnLoad\n");
		const int res = appPlatform.init(vm);
		// Always report a valid JNI version, even if a method lookup failed,
		// so the library still loads (missing methods are null-checked later).
		return res > 0 ? res : JNI_VERSION_1_6;
	}

	// Kept for binary compatibility with the Java side. The activity instance
	// is taken from ANativeActivity::clazz in android_main() instead, which is
	// valid for the whole lifetime of the native thread (and survives the
	// activity being re-created in the same process).
	JNIEXPORT void JNICALL
	Java_com_mojang_minecraftpe_MainActivity_nativeRegisterThis(JNIEnv* env, jobject clazz) {
		LOGI("@RegisterThis\n");
	}

	JNIEXPORT void JNICALL
	Java_com_mojang_minecraftpe_MainActivity_nativeUnregisterThis(JNIEnv* env, jobject clazz) {
		LOGI("@UnregisterThis\n");
	}

	JNIEXPORT void JNICALL
	Java_com_mojang_minecraftpe_MainActivity_nativeStopThis(JNIEnv* env, jobject clazz) {
		LOGI("Lost Focus!");
	}

	// Called from the UI thread whenever the window insets change.
	// Values are in pixels of the game surface (the window is edge-to-edge).
	JNIEXPORT void JNICALL
	Java_com_mojang_minecraftpe_MainActivity_nativeOnSafeAreaChanged(JNIEnv* env, jobject clazz,
			jint left, jint top, jint right, jint bottom) {
		g_safeInsets[0] = left;
		g_safeInsets[1] = top;
		g_safeInsets[2] = right;
		g_safeInsets[3] = bottom;
		g_safeInsetsDirty = true;
	}

	// Android 13+ predictive back: the system delivers back through
	// OnBackInvokedCallback instead of KEYCODE_BACK. Forward it to the game.
	JNIEXPORT void JNICALL
	Java_com_mojang_minecraftpe_MainActivity_nativeOnBackPressed(JNIEnv* env, jobject clazz) {
		g_pendingBackPresses++;
	}
}

static void internal_process_input(struct android_app* app, struct android_poll_source* source) {
	AInputEvent* event = NULL;
	while (app->inputQueue && AInputQueue_getEvent(app->inputQueue, &event) >= 0) {
		LOGV("New input event: type=%d\n", AInputEvent_getType(event));
		bool isBackButtonDown = AInputEvent_getType(event) == AINPUT_EVENT_TYPE_KEY
			&& AKeyEvent_getKeyCode(event) == AKEYCODE_BACK
			&& AKeyEvent_getAction(event) == AKEY_EVENT_ACTION_DOWN;
		// Back is intercepted by the IME on some versions, which would leave the
		// app unresponsive; don't pre-dispatch it while the keyboard is shown.
		if(!(appPlatform.isKeyboardVisible() && isBackButtonDown)) {
			if (AInputQueue_preDispatchEvent(app->inputQueue, event)) {
				continue;
			}
		}
		int32_t handled = 0;
		if (app->onInputEvent != NULL) handled = app->onInputEvent(app, event);
		AInputQueue_finishEvent(app->inputQueue, event, handled);
	}
}

void
android_main( struct android_app* state )
{
    struct ENGINE engine;

    memset( (void*)&engine, 0, sizeof(engine) );
    engine.display = EGL_NO_DISPLAY;
    engine.surface = EGL_NO_SURFACE;
    engine.context = EGL_NO_CONTEXT;
    state->userData     = (void*)&engine;
    state->onAppCmd     = engine_handle_cmd;
    state->onInputEvent = engine_handle_input;

    // Attach this thread to the VM once for its whole lifetime. All JNI calls
    // into the activity happen on this thread; JVMAttacher sees the existing
    // attachment and won't attach/detach on every call.
    JNIEnv* env = NULL;
    state->activity->vm->AttachCurrentThread(&env, NULL);

    appPlatform._nativeActivity = state->activity;
    appPlatform.instance = state->activity->clazz;
    appPlatform.initConsts();

    App* app = new MAIN_CLASS();

    engine.userApp      = app;
    engine.app          = state;
    engine.is_inited    = false;
    engine.app_inited   = false;
    engine.appContext.doRender = true;
    engine.appContext.platform = &appPlatform;

    setupExternalPath(env, state->activity->clazz, (MAIN_CLASS*)app);

    if( state->savedState != NULL )
    {
        // We are starting with a previous saved state; restore from it.
       app->loadState(state->savedState, (int)state->savedStateSize);
    }

    bool teardownPhase = false;

    // our 'main loop'
    while( 1 )
    {
        // Read all pending events. (ALooper_pollAll is removed from current
        // NDK headers; pollOnce + handling POLL_CALLBACK is the replacement.)
        int ident;
        int events;
        struct android_poll_source* source;

        for (;;) {
            source = NULL;
            ident = ALooper_pollOnce( 0, NULL, &events, (void**)&source );
            if (ident == ALOOPER_POLL_CALLBACK)
                continue;
            if (ident < 0)
                break;

            if( source != NULL ) {
                if(source->id == LOOPER_ID_INPUT) {
					// Back button is intercepted by the ime on android 4.1/4.2 resulting in the application stopping to respond.
					internal_process_input( state, source );
				} else {
					source->process( state, source );
				}
            }
        }

        // Check if we are exiting.
        if( state->destroyRequested )
        {
            if (engine.app_inited && engine.surface != EGL_NO_SURFACE)
                app->onAppSuspended();
            delete app;
            engine_term_display( &engine );
            appPlatform.instance = 0;
            state->activity->vm->DetachCurrentThread();
            return;
        }

        if (!engine.app_inited && engine.is_inited && engine.surface != EGL_NO_SURFACE) {
            app->init(engine.appContext);
            engine.app_inited = true;
            app->setSize(engine.width, engine.height);
        }

        if (engine.app_inited) {
            engine_apply_safe_area(&engine);
            engine_check_resize(&engine);

            // Keep touch coordinates in safe-area space (see Minecraft::setSize)
            Minecraft* mc = (Minecraft*)(MAIN_CLASS*)app;
            g_inputOffsetX = mc->safeLeft;
            g_inputOffsetY = mc->safeTop;

            // Back presses from OnBackInvokedCallback (Android 13+)
            int backs = g_pendingBackPresses.exchange(0);
            for (; backs > 0; --backs) {
                const double now = monotonicMs();
                if (now - g_lastKeyBackMs < BackDedupeMs)
                    continue; // same press already arrived as KEYCODE_BACK
                g_lastCallbackBackMs = now;
                app->handleBack(true);
                app->handleBack(false);
            }
        }

        if (engine.app_inited && engine.has_focus && engine.surface != EGL_NO_SURFACE) {
            app->update();
        } else {
            sleepMs(50);
        }

        if (!teardownPhase && app->wantToQuit()) {
            teardownPhase = true;
            LOGI("tearing down!");
            ANativeActivity_finish(state->activity);
        }
    }
}
