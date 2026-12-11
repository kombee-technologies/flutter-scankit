package xyz.bczl.flutter_scankit;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.LifecycleOwner;

import com.huawei.hms.hmsscankit.OnLightVisibleCallBack;
import com.huawei.hms.hmsscankit.OnResultCallback;
import com.huawei.hms.hmsscankit.RemoteView;
import com.huawei.hms.hmsscankit.ScanUtil;
import com.huawei.hms.ml.scan.HmsScan;
import com.huawei.hms.ml.scan.HmsScanAnalyzerOptions;

import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.embedding.engine.plugins.lifecycle.HiddenLifecycleReference;
import io.flutter.plugin.common.BinaryMessenger;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.PluginRegistry;

@SuppressWarnings("deprecation")
public class ScanKitCustomMode implements LifecycleEventObserver, OnResultCallback, OnLightVisibleCallBack {
    private static final String TAG = "ScanKitCustomMode";
    public static final int REQUEST_CODE_PHOTO = 0X1113;

    /** Longest edge (px) a picked photo is decoded at. Plenty for QR/barcodes, bounded memory. */
    private static final int MAX_PHOTO_DIMENSION = 2000;

    /**
     * Minimum gap between releasing one RemoteView's camera and resuming the next.
     * Some devices fail to reopen the camera if the previous session is still closing
     * (e.g. quickly leaving and re-entering the scan screen).
     */
    private static final long CAMERA_REOPEN_DELAY_MS = 600;
    private static long lastDisposedTime = 0;

    /** Photo decoding runs off the main thread to avoid ANRs on large images. */
    private static final ExecutorService photoDecodeExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ScanKitPhotoDecode");
        t.setDaemon(true);
        return t;
    });

    private final static int EVENT_SCAN_RESULT = 0;
    private final static int EVENT_LIGHT_VISIBLE = 1;

    private int scanTypes = 0;
    private RemoteView remoteView;
    private FrameLayout containerView;
    private Lifecycle lifecycle;
    private final EventChannel mEventChannel;
    private EventChannel.EventSink mEvents;

    private Activity mActivity;
    private ActivityPluginBinding mActivityBinding;
    private PluginRegistry.ActivityResultListener activityResultListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable resumeRunnable = null;
    private volatile boolean isDisposed = false;
    private boolean isStarted = false;
    private boolean isResumed = false;
    /** True only while a photo picker launched by this instance is open. */
    private boolean photoPickPending = false;

    ScanKitCustomMode(int viewId, BinaryMessenger messenger, @Nullable Map<String, Object> creationParam, @NonNull ActivityPluginBinding binding) {
        mEventChannel = new EventChannel(messenger, "xyz.bczl.scankit/embedded/result/" + viewId);
        mEventChannel.setStreamHandler(new EventChannel.StreamHandler() {
            @Override
            public void onListen(Object arguments, EventChannel.EventSink events) {
                mEvents = events;
            }

            @Override
            public void onCancel(Object arguments) {
                mEvents = null;
            }
        });

        mActivityBinding = binding;
        mActivity = binding.getActivity();
        activityResultListener = this::onActivityResult;
        mActivityBinding.addActivityResultListener(activityResultListener);

        RemoteView.Builder builder = new RemoteView.Builder();
        builder.setContext(mActivity);

        boolean continuouslyScan = false;
        if (creationParam != null) {
            Object boxObj = creationParam.get("boundingBox");
            if (boxObj instanceof List) {
                List<?> list = (List<?>) boxObj;
                if (list.size() >= 4 && list.get(0) instanceof Number && list.get(1) instanceof Number
                        && list.get(2) instanceof Number && list.get(3) instanceof Number) {
                    DisplayMetrics displayMetrics = mActivity.getResources().getDisplayMetrics();
                    float density = displayMetrics.density;
                    int left = (int) (((Number) list.get(0)).doubleValue() * density);
                    int top = (int) (((Number) list.get(1)).doubleValue() * density);
                    int width = (int) (((Number) list.get(2)).doubleValue() * density);
                    int height = (int) (((Number) list.get(3)).doubleValue() * density);
                    builder.setBoundingBox(new Rect(left, top, left + width, top + height));
                }
            }

            Object formatObj = creationParam.get("format");
            if (formatObj instanceof Integer) {
                scanTypes = (int) formatObj;
            }

            Object continuouslyScanObj = creationParam.get("continuouslyScan");
            if (continuouslyScanObj instanceof Boolean) {
                continuouslyScan = (boolean) continuouslyScanObj;
            }
        }

        int[] args = ScanKitUtilities.getArrayFromFlags(scanTypes);
        builder.setFormat(args[0], Arrays.copyOfRange(args, 1, args.length));
        builder.setContinuouslyScan(continuouslyScan);

        remoteView = builder.build();
        remoteView.setOnResultCallback(this);
        remoteView.setOnLightVisibleCallback(this);

        containerView = new FrameLayout(mActivity);
        containerView.addView(remoteView);

        HiddenLifecycleReference reference = (HiddenLifecycleReference) binding.getLifecycle();
        lifecycle = reference.getLifecycle();
        lifecycle.addObserver(this);
    }

    private boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_CODE_PHOTO || !photoPickPending) return false;
        photoPickPending = false;
        if (isDisposed) return true;
        if (resultCode != Activity.RESULT_OK) return true;

        if (mActivity == null || mActivity.isFinishing()) {
            sendError("ACTIVITY_UNAVAILABLE", "Activity is null or finishing");
            return true;
        }
        final Uri uri = data != null ? data.getData() : null;
        if (uri == null) {
            sendRaw(null);
            return true;
        }

        final Context appContext = mActivity.getApplicationContext();
        final int types = scanTypes;
        photoDecodeExecutor.execute(() -> decodePhoto(appContext, uri, types));
        return true;
    }

    /** Runs on {@link #photoDecodeExecutor}. */
    private void decodePhoto(Context context, Uri uri, int types) {
        Bitmap bitmap = null;
        try {
            bitmap = loadBitmap(context.getContentResolver(), uri);
            if (bitmap == null) {
                sendError("IMAGE_DECODE_ERROR", "Unable to decode the selected image");
                return;
            }

            HmsScanAnalyzerOptions.Creator creator = new HmsScanAnalyzerOptions.Creator();
            creator.setPhotoMode(true);
            int[] args = ScanKitUtilities.getArrayFromFlags(types);
            creator.setHmsScanTypes(args[0], Arrays.copyOfRange(args, 1, args.length));

            HmsScan[] hmsScans = ScanUtil.decodeWithBitmap(context, bitmap, creator.create());
            if (hmsScans != null && hmsScans.length > 0 && hmsScans[0] != null
                    && !TextUtils.isEmpty(hmsScans[0].getOriginalValue())) {
                sendEvent(EVENT_SCAN_RESULT, new ScanResult(
                        hmsScans[0].originalValue,
                        ScanKitUtilities.scanTypeToFlags(hmsScans[0].scanType)));
            } else {
                sendRaw(null);
            }
        } catch (Exception | OutOfMemoryError e) {
            Log.e(TAG, "Failed to decode picked photo", e);
            sendError("IMAGE_DECODE_ERROR", e.getMessage());
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    @Nullable
    private static Bitmap loadBitmap(ContentResolver resolver, Uri uri) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.Source source = ImageDecoder.createSource(resolver, uri);
            return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                // Software, mutable bitmap: HMS needs CPU-readable pixels (not HARDWARE).
                decoder.setMutableRequired(true);
                decoder.setTargetSampleSize(computeSampleSize(
                        info.getSize().getWidth(), info.getSize().getHeight()));
            });
        }

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(input, null, options);
        }
        options.inJustDecodeBounds = false;
        options.inSampleSize = computeSampleSize(options.outWidth, options.outHeight);
        try (InputStream input = resolver.openInputStream(uri)) {
            return BitmapFactory.decodeStream(input, null, options);
        }
    }

    /** Smallest power-of-two sample size that brings the longest edge within {@link #MAX_PHOTO_DIMENSION}. */
    static int computeSampleSize(int width, int height) {
        int longest = Math.max(width, height);
        int sampleSize = 1;
        while (longest / sampleSize > MAX_PHOTO_DIMENSION) {
            sampleSize *= 2;
        }
        return sampleSize;
    }

    public void pauseContinuouslyScan() {
        if (!isDisposed && remoteView != null) remoteView.pauseContinuouslyScan();
    }

    public void resumeContinuouslyScan() {
        if (!isDisposed && remoteView != null) remoteView.resumeContinuouslyScan();
    }

    public void switchLight() {
        if (!isDisposed && remoteView != null) remoteView.switchLight();
    }

    public void pickPhoto() {
        if (!isDisposed && mActivity != null) {
            Intent pickIntent = new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
            pickIntent.setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*");
            photoPickPending = true;
            mActivity.startActivityForResult(pickIntent, REQUEST_CODE_PHOTO);
        }
    }

    public Boolean getLightStatus() {
        if (!isDisposed && remoteView != null) {
            return remoteView.getLightStatus();
        }
        return false;
    }

    public void dispose() {
        if (isDisposed) {
            return;
        }
        isDisposed = true;
        Log.d(TAG, "dispose called");

        try {
            if (mActivityBinding != null && activityResultListener != null) {
                mActivityBinding.removeActivityResultListener(activityResultListener);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error removing activity result listener", e);
        } finally {
            activityResultListener = null;
            mActivityBinding = null;
        }
        try {
            if (lifecycle != null) {
                lifecycle.removeObserver(this);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error removing lifecycle observer", e);
        } finally {
            lifecycle = null;
        }
        if (resumeRunnable != null) {
            mainHandler.removeCallbacks(resumeRunnable);
            resumeRunnable = null;
        }
        RemoteView view = remoteView;
        if (view != null) {
            // Stop the camera before detaching its surface, so no frames are delivered
            // to a surface that is already gone.
            try {
                view.pauseContinuouslyScan();
            } catch (Exception e) {
                Log.e(TAG, "Error pausing scanner", e);
            }
            if (isResumed) {
                try {
                    view.onPause();
                } catch (Exception e) {
                    Log.e(TAG, "Error pausing RemoteView", e);
                }
            }
            if (isStarted) {
                try {
                    view.onStop();
                } catch (Exception e) {
                    Log.e(TAG, "Error stopping RemoteView", e);
                }
            }
            try {
                view.onDestroy();
            } catch (Exception e) {
                Log.e(TAG, "Error destroying RemoteView", e);
            }
            try {
                if (containerView != null) containerView.removeAllViews();
            } catch (Exception e) {
                Log.e(TAG, "Error removing scanner view", e);
            }
            lastDisposedTime = System.currentTimeMillis();
        }
        isResumed = false;
        isStarted = false;
        photoPickPending = false;
        remoteView = null;
        containerView = null;
        mActivity = null;
        mEvents = null;
        try {
            mEventChannel.setStreamHandler(null);
        } catch (Exception e) {
            Log.e(TAG, "Error clearing event handler", e);
        }
    }

    @Override
    public void onStateChanged(@NonNull LifecycleOwner source, @NonNull Lifecycle.Event event) {
        if (isDisposed || remoteView == null) return;

        switch (event) {
            case ON_CREATE:
                remoteView.onCreate(new Bundle());
                break;
            case ON_START:
                if (!isStarted) {
                    remoteView.onStart();
                    isStarted = true;
                }
                break;
            case ON_RESUME:
                if (resumeRunnable != null) {
                    mainHandler.removeCallbacks(resumeRunnable);
                }
                resumeRunnable = () -> {
                    if (!isDisposed && remoteView != null && !isResumed) {
                        remoteView.onResume();
                        isResumed = true;
                    }
                    resumeRunnable = null;
                };
                long timeSinceLastDispose = System.currentTimeMillis() - lastDisposedTime;
                if (timeSinceLastDispose < CAMERA_REOPEN_DELAY_MS) {
                    mainHandler.postDelayed(resumeRunnable, CAMERA_REOPEN_DELAY_MS - timeSinceLastDispose);
                } else {
                    mainHandler.post(resumeRunnable);
                }
                break;
            case ON_PAUSE:
                if (resumeRunnable != null) {
                    mainHandler.removeCallbacks(resumeRunnable);
                    resumeRunnable = null;
                }
                if (isResumed) {
                    remoteView.onPause();
                    isResumed = false;
                }
                break;
            case ON_STOP:
                if (isStarted) {
                    remoteView.onStop();
                    isStarted = false;
                }
                break;
            case ON_DESTROY:
                dispose();
                break;
            default:
                break;
        }
    }

    @Override
    public void onVisibleChanged(boolean b) {
        sendEvent(EVENT_LIGHT_VISIBLE, b);
    }

    @Override
    public void onResult(HmsScan[] result) {
        if (result != null && result.length > 0
                && result[0] != null
                && !TextUtils.isEmpty(result[0].getOriginalValue())) {
            sendEvent(
                    EVENT_SCAN_RESULT,
                    new ScanResult(
                            result[0].originalValue,
                            ScanKitUtilities.scanTypeToFlags(result[0].scanType)));
        }
    }

    private void sendEvent(int event, Object result) {
        Map<String, Object> param = new HashMap<>();
        param.put("event", event);
        if (result instanceof ScanResult) {
            param.put("value", ((ScanResult) result).toMap());
        } else {
            param.put("value", result);
        }
        sendRaw(param);
    }

    /** EventSink must be used on the main thread; callers may be on HMS or decode threads. */
    private void sendRaw(@Nullable Object payload) {
        runOnMain(() -> {
            if (!isDisposed && mEvents != null) mEvents.success(payload);
        });
    }

    private void sendError(String code, @Nullable String message) {
        runOnMain(() -> {
            if (!isDisposed && mEvents != null) mEvents.error(code, message, null);
        });
    }

    private void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mainHandler.post(r);
        }
    }

    public View getView() {
        return containerView;
    }
}
