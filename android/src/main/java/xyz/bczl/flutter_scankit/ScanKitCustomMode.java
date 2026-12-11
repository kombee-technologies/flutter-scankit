package xyz.bczl.flutter_scankit;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.FrameLayout;
import android.util.Log;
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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.embedding.engine.plugins.lifecycle.HiddenLifecycleReference;
import io.flutter.plugin.common.BinaryMessenger;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.PluginRegistry;

@SuppressWarnings("deprecation")
public class ScanKitCustomMode implements LifecycleEventObserver, OnResultCallback, OnLightVisibleCallBack {
    public static final int REQUEST_CODE_PHOTO = 0X1113;
    private static long lastDisposedTime = 0;
    private int scanTypes = 0;
    private RemoteView remoteView;
    private FrameLayout containerView;
    private Lifecycle lifecycle;
    private final EventChannel mEvenChannel;
    private EventChannel.EventSink mEvents;

    private final static int EVENT_SCAN_RESULT = 0;
    private final static int EVENT_LIGHT_VISIBLE = 1;
    private Activity mActivity;
    private ActivityPluginBinding mActivityBinding;
    private PluginRegistry.ActivityResultListener activityResultListener;
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable resumeRunnable = null;
    private volatile boolean isDisposed = false;
    private boolean isStarted = false;
    private boolean isResumed = false;

    @SuppressWarnings("unchecked")
    ScanKitCustomMode(int viewId, BinaryMessenger messenger, @Nullable Map<String, Object> creationParam, ActivityPluginBinding binding) {
        mEvenChannel = new EventChannel(messenger, "xyz.bczl.scankit/embedded/result/" + viewId);
        mEvenChannel.setStreamHandler(new EventChannel.StreamHandler() {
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
        activityResultListener = (int requestCode, int resultCode, Intent data) -> {
            if (isDisposed) return false;
            if (requestCode == REQUEST_CODE_PHOTO && resultCode == Activity.RESULT_OK) {
                if (mEvents == null) return true;
                if (mActivity == null || mActivity.isFinishing()) {
                    mEvents.error("ACTIVITY_UNAVAILABLE", "Activity is null or finishing", null);
                    return true;
                }
                if (data == null || data.getData() == null) {
                    mEvents.success(null);
                    return true;
                }
                try {
                    Bitmap bitmap;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        ImageDecoder.Source source = ImageDecoder.createSource(mActivity.getContentResolver(), data.getData());
                        ImageDecoder.OnHeaderDecodedListener listener = (decoder, info, source1) -> {
                            decoder.setMutableRequired(true);
                            if (info.getSize().getWidth() > 2000 || info.getSize().getHeight() > 2000) {
                                decoder.setTargetSampleSize(2);
                            }
                        };
                        bitmap = ImageDecoder.decodeBitmap(source, listener);
                    } else {
                        java.io.InputStream input = mActivity.getContentResolver().openInputStream(data.getData());
                        android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
                        options.inJustDecodeBounds = true;
                        android.graphics.BitmapFactory.decodeStream(input, null, options);
                        if (input != null) input.close();

                        int width = options.outWidth;
                        int height = options.outHeight;
                        int sampleSize = 1;
                        if (width > 2000 || height > 2000) {
                            sampleSize = 2;
                        }

                        input = mActivity.getContentResolver().openInputStream(data.getData());
                        options.inJustDecodeBounds = false;
                        options.inSampleSize = sampleSize;
                        bitmap = android.graphics.BitmapFactory.decodeStream(input, null, options);
                        if (input != null) input.close();
                    }
                    HmsScanAnalyzerOptions.Creator creator = new HmsScanAnalyzerOptions.Creator();
                    creator.setPhotoMode(true);

                    int[] args = ScanKitUtilities.getArrayFromFlags(scanTypes);
                    int var1 = args[0];
                    int[] var2 = Arrays.copyOfRange(args, 1, args.length);
                    creator.setHmsScanTypes(var1, var2);

                    HmsScan[] hmsScans = ScanUtil.decodeWithBitmap(mActivity, bitmap, creator.create());
                    if (hmsScans != null && hmsScans.length > 0 && hmsScans[0] != null && !TextUtils.isEmpty(hmsScans[0].getOriginalValue())) {
                        sendEvent(EVENT_SCAN_RESULT, new ScanResult(hmsScans[0].originalValue, ScanKitUtilities.scanTypeToFlags(hmsScans[0].scanType)));
                    } else {
                        mEvents.success(null);
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                    mEvents.error("IMAGE_DECODE_ERROR", e.getMessage(), null);
                }
                return true;
            }
            return false;
        };
        mActivityBinding.addActivityResultListener(activityResultListener);

        mActivity = binding.getActivity();

        RemoteView.Builder builder = new RemoteView.Builder();
        builder.setContext(mActivity);

        scanTypes = 0;
        boolean continuouslyScan = false;
        if (creationParam != null) {
            if (creationParam.get("boundingBox") instanceof ArrayList) {
                ArrayList<Integer> list = (ArrayList<Integer>) creationParam.get("boundingBox");
                if (list != null && list.size() >= 4) {
                    DisplayMetrics displayMetrics = new DisplayMetrics();
                    mActivity.getWindowManager().getDefaultDisplay().getMetrics(displayMetrics);
                    float density = displayMetrics.density;
                    int left = (int) (list.get(0) * density);
                    int top = (int) (list.get(1) * density);
                    int width = (int) (list.get(2) * density);
                    int height = (int) (list.get(3) * density);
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
        int var1 = args[0];
        int[] var2 = Arrays.copyOfRange(args, 1, args.length);
        builder.setFormat(var1, var2);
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
        Log.d("ScanKitCustomMode", "ScanKitCustomMode dispose called");

        try {
            if (mActivityBinding != null && activityResultListener != null) {
                mActivityBinding.removeActivityResultListener(activityResultListener);
            }
        } catch (Exception e) {
            Log.e("ScanKitCustomMode", "Error removing activity result listener", e);
        } finally {
            activityResultListener = null;
            mActivityBinding = null;
        }
        try {
            if (lifecycle != null) {
                lifecycle.removeObserver(this);
            }
        } catch (Exception e) {
            Log.e("ScanKitCustomMode", "Error removing lifecycle observer", e);
        } finally {
            lifecycle = null;
        }
        if (resumeRunnable != null) {
            mainHandler.removeCallbacks(resumeRunnable);
            resumeRunnable = null;
        }
        RemoteView view = remoteView;
        if (view != null) {
            try {
                view.pauseContinuouslyScan();
            } catch (Exception e) {
                Log.e("ScanKitCustomMode", "Error pausing scanner", e);
            }
            try {
                if (containerView != null) containerView.removeAllViews();
            } catch (Exception e) {
                Log.e("ScanKitCustomMode", "Error removing scanner view", e);
            }
            if (isResumed) {
                try {
                    view.onPause();
                } catch (Exception e) {
                    Log.e("ScanKitCustomMode", "Error pausing RemoteView", e);
                }
            }
            if (isStarted) {
                try {
                    view.onStop();
                } catch (Exception e) {
                    Log.e("ScanKitCustomMode", "Error stopping RemoteView", e);
                }
            }
            try {
                view.onDestroy();
            } catch (Exception e) {
                Log.e("ScanKitCustomMode", "Error destroying RemoteView", e);
            }
            lastDisposedTime = System.currentTimeMillis();
        }
        isResumed = false;
        isStarted = false;
        remoteView = null;
        containerView = null;
        mActivity = null;
        mEvents = null;
        try {
            mEvenChannel.setStreamHandler(null);
        } catch (Exception e) {
            Log.e("ScanKitCustomMode", "Error clearing event handler", e);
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
                resumeRunnable = new Runnable() {
                    @Override
                    public void run() {
                        if (!isDisposed && remoteView != null && !isResumed) {
                            remoteView.onResume();
                            isResumed = true;
                        }
                        resumeRunnable = null;
                    }
                };
                long timeSinceLastDispose = System.currentTimeMillis() - lastDisposedTime;
                if (timeSinceLastDispose < 600) {
                    long delay = 600 - timeSinceLastDispose;
                    mainHandler.postDelayed(resumeRunnable, delay);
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
        }
    }

    @Override
    public void onVisibleChanged(boolean b) {
        if (isDisposed) return;
        sendEvent(EVENT_LIGHT_VISIBLE, b);
    }

    @Override
    public void onResult(HmsScan[] result) {
        if (isDisposed) return;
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
        if (mEvents != null) {
            Map<String, Object> param = new HashMap<>();
            param.put("event", event);

            if (result instanceof ScanResult) {
                param.put("value", ((ScanResult) result).toMap());
            } else {
                param.put("value", result);
            }
            mEvents.success(param);
        }
    }

    public View getView() {
        return containerView;
    }
}
