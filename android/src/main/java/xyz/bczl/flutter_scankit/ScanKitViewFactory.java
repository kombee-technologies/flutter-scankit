package xyz.bczl.flutter_scankit;

import android.content.Context;
import android.util.Log;
import android.util.LongSparseArray;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;

import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.BinaryMessenger;
import io.flutter.plugin.common.StandardMessageCodec;
import io.flutter.plugin.platform.PlatformView;
import io.flutter.plugin.platform.PlatformViewFactory;

public class ScanKitViewFactory extends PlatformViewFactory {
    /** Supplies the activity binding that is current at view-creation time. */
    interface BindingProvider {
        @Nullable
        ActivityPluginBinding getActivityBinding();
    }

    private final BinaryMessenger messenger;
    private final BindingProvider bindingProvider;
    private final LongSparseArray<ScanKitCustomMode> customModeList;

    public ScanKitViewFactory(LongSparseArray<ScanKitCustomMode> customModeList, @NonNull BinaryMessenger messenger, @NonNull BindingProvider bindingProvider) {
        super(StandardMessageCodec.INSTANCE);
        this.customModeList = customModeList;
        this.messenger = messenger;
        this.bindingProvider = bindingProvider;
    }

    @SuppressWarnings("unchecked")
    @Override
    @NonNull
    public PlatformView create(@NonNull Context context, int viewId, @Nullable Object args) {
        if (!(args instanceof Map)) {
            throw new IllegalArgumentException("ScanKitViewFactory create args error!");
        }
        ActivityPluginBinding binding = bindingProvider.getActivityBinding();
        if (binding == null) {
            // No activity attached (e.g. mid re-creation): show an empty view instead of crashing.
            Log.w("ScanKitViewFactory", "No activity attached; ScanKit view " + viewId + " will be empty");
            final View placeholder = new FrameLayout(context);
            return new PlatformView() {
                @Override
                public View getView() {
                    return placeholder;
                }

                @Override
                public void dispose() {
                }
            };
        }
        ScanKitCustomMode mode = new ScanKitCustomMode(viewId, messenger, (Map<String, Object>) args, binding);
        customModeList.put(viewId, mode);
        return new ScanKitView(context, viewId, customModeList);
    }
}
