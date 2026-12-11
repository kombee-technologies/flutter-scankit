package xyz.bczl.flutter_scankit;

import android.app.Activity;
import android.util.LongSparseArray;

import androidx.annotation.NonNull;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.embedding.engine.plugins.activity.ActivityAware;
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;

/**
 * FlutterScankitPlugin
 */
public class FlutterScanKitPlugin implements FlutterPlugin, ScanKitAPI.ScanKitApi, ActivityAware {
    /// The MethodChannel that will the communication between Flutter and native Android
    ///
    /// This local reference serves to register the plugin with the Flutter Engine and unregister it
    /// when the Flutter Engine is detached from the Activity
    private FlutterPluginBinding mPluginBinding;
    private ActivityPluginBinding mBinding;
    private Activity mActivity;

    private final AtomicLong defaultModeId = new AtomicLong(0);

    private final LongSparseArray<ScanKitDefaultMode> defaultModeList = new LongSparseArray<>();
    private final LongSparseArray<ScanKitCustomMode> customModeList = new LongSparseArray<>();

    @Override
    public void onAttachedToEngine(@NonNull FlutterPluginBinding binding) {
        ScanKitAPI.ScanKitApi.setup(binding.getBinaryMessenger(), this);
        mPluginBinding = binding;
        // Registered once per engine. The factory asks for the *current* activity binding at
        // view-creation time, so views created after activity re-creation get the live activity.
        binding.getPlatformViewRegistry().registerViewFactory(
                "ScanKitWidgetType",
                new ScanKitViewFactory(customModeList, binding.getBinaryMessenger(), () -> mBinding));
    }

    @Override
    public void onDetachedFromEngine(@NonNull FlutterPluginBinding binding) {
        ScanKitAPI.ScanKitApi.setup(binding.getBinaryMessenger(), null);
        disposeAllCustomModes();
        for (int i = 0; i < defaultModeList.size(); i++) {
            defaultModeList.valueAt(i).dispose();
        }
        defaultModeList.clear();
        mPluginBinding = null;
    }

    @Override
    public void onAttachedToActivity(@NonNull ActivityPluginBinding binding) {
        mBinding = binding;
        mActivity = binding.getActivity();
        for (int i = 0; i < defaultModeList.size(); i++) {
            defaultModeList.valueAt(i).attach(binding);
        }
    }

    @Override
    public void onDetachedFromActivityForConfigChanges() {
        detachFromActivity();
    }

    @Override
    public void onReattachedToActivityForConfigChanges(@NonNull ActivityPluginBinding binding) {
        onAttachedToActivity(binding);
    }

    @Override
    public void onDetachedFromActivity() {
        detachFromActivity();
    }

    private void detachFromActivity() {
        // Custom-mode views are bound to the departing activity's camera and lifecycle.
        disposeAllCustomModes();
        // Default modes survive (Dart keeps their ids) but must release the old activity.
        for (int i = 0; i < defaultModeList.size(); i++) {
            defaultModeList.valueAt(i).detach();
        }
        mBinding = null;
        mActivity = null;
    }

    private void disposeAllCustomModes() {
        for (int i = 0; i < customModeList.size(); i++) {
            customModeList.valueAt(i).dispose();
        }
        customModeList.clear();
    }

    @NonNull
    @Override
    public Long createDefaultMode() {
        if (mPluginBinding == null) {
            throw new ScanKitAPI.FlutterError("102", "createDefaultMode: plugin is not attached to an engine", null);
        }
        long val = defaultModeId.incrementAndGet();
        defaultModeList.put(
                val,
                new ScanKitDefaultMode(
                        (int) val,
                        mBinding,
                        mPluginBinding.getBinaryMessenger()));
        return val;
    }

    @Override
    public void disposeDefaultMode(@NonNull Long id) {
        ScanKitDefaultMode mode = defaultModeList.get(id);
        if (mode != null) {
            defaultModeList.remove(id);
            mode.dispose();
        }
    }

    @Override
    public void disposeCustomizedMode(@NonNull Long cusId) {
        ScanKitCustomMode mode = customModeList.get(cusId);
        if (mode != null) {
            customModeList.remove(cusId);
            mode.dispose();
        }
    }

    @NonNull
    @Override
    public Long startScan(@NonNull Long defaultId, @NonNull Long type, @NonNull Map<String, Object> options) {
        ScanKitDefaultMode mode = defaultModeList.get(defaultId);
        if (mode != null) return ((long) mode.startScan(type, options));

        throw new ScanKitAPI.FlutterError("100", "ScanKitDefaultMode does not exist, " +
                "please check if it was initialized successfully!", null);
    }

    @Override
    public void pauseContinuouslyScan(@NonNull Long cusId) {
        ScanKitCustomMode mode = customModeList.get(cusId);
        if (mode != null) {
            mode.pauseContinuouslyScan();
        }
    }

    @Override
    public void resumeContinuouslyScan(@NonNull Long cusId) {
        ScanKitCustomMode mode = customModeList.get(cusId);
        if (mode != null) {
            mode.resumeContinuouslyScan();
        }
    }

    @Override
    public void switchLight(@NonNull Long cusId) {
        ScanKitCustomMode mode = customModeList.get(cusId);
        if (mode != null) {
            mode.switchLight();
        }
    }

    @Override
    public void pickPhoto(@NonNull Long cusId) {
        ScanKitCustomMode mode = customModeList.get(cusId);
        if (mode != null) {
            mode.pickPhoto();
        }
    }

    @NonNull
    @Override
    public Boolean getLightStatus(@NonNull Long cusId) {
        ScanKitCustomMode mode = customModeList.get(cusId);
        if (mode != null) {
            return mode.getLightStatus();
        }
        return false;
    }

    @NonNull
    @Override
    public Map<String, Object> decodeYUV(@NonNull byte[] yuv,
                                         @NonNull Long width, @NonNull Long height,
                                         @NonNull Map<String, Object> options) {
        if (mActivity == null) {
            throw new ScanKitAPI.FlutterError("102", "decode: Activity is null!", "");
        }
        return ScanKitBitmapMode.decode(mActivity, yuv, width, height,options);
    }

    @NonNull
    @Override
    public Map<String, Object> decode(@NonNull byte[] bytes, @NonNull Long width, @NonNull Long height, @NonNull Map<String, Object> options) {
        throw new ScanKitAPI.FlutterError("notImplemented", "[decode] Method not implemented!", "");
    }

    @NonNull
    @Override
    public Map<String, Object> decodeBitmap(@NonNull byte[] data, @NonNull Map<String, Object> options) {
        if (mActivity == null) {
            throw new ScanKitAPI.FlutterError("102", "decode: Activity is null!", "");
        }
        return ScanKitBitmapMode.decodeBitmap(mActivity, data,options);
    }

    @NonNull
    @Override
    public byte[] encode(@NonNull String content, @NonNull Long width, @NonNull Long height, @NonNull Map<String, Object> options) {
        return ScanKitBitmapMode.encode(content,width,height,options);
    }
}
