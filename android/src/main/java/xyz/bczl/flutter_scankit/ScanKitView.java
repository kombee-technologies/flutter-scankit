package xyz.bczl.flutter_scankit;

import android.content.Context;
import android.util.LongSparseArray;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

import io.flutter.plugin.platform.PlatformView;

public class ScanKitView implements PlatformView {
    private final ScanKitCustomMode mode;
    private final LongSparseArray<ScanKitCustomMode> customModeList;
    private final int viewId;
    /**
     * Captured once: the mode can be disposed (Dart dispose, activity detach, ON_DESTROY) while
     * Flutter still holds this platform view, and getView() must never return null.
     */
    private final View view;

    public ScanKitView(@NonNull Context context, int viewId, LongSparseArray<ScanKitCustomMode> customModeList){
        this.viewId = viewId;
        this.customModeList = customModeList;
        this.mode = customModeList.get(viewId);
        View modeView = mode != null ? mode.getView() : null;
        this.view = modeView != null ? modeView : new FrameLayout(context);
    }

    @Override
    public View getView() {
        return view;
    }

    @Override
    public void dispose() {
        if (mode != null) {
            mode.dispose();
        }
        customModeList.remove(viewId);
    }
}
