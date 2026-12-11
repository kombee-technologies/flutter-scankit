package xyz.bczl.flutter_scankit;

import android.app.Activity;
import android.content.Intent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.huawei.hms.hmsscankit.ScanUtil;
import com.huawei.hms.ml.scan.HmsScan;
import com.huawei.hms.ml.scan.HmsScanAnalyzerOptions;

import java.util.Arrays;
import java.util.Map;

import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.BinaryMessenger;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.PluginRegistry;

@SuppressWarnings("deprecation")
public class ScanKitDefaultMode {
    private Activity mActivity;
    private ActivityPluginBinding mBinding;
    private final int id;
    private final EventChannel mResultChannel;
    private EventChannel.EventSink mEvents;
    private final PluginRegistry.ActivityResultListener resultListener = this::onActivityResult;

    ScanKitDefaultMode(int id, @Nullable ActivityPluginBinding binding, BinaryMessenger binaryMessenger){
        this.id = id;

        mResultChannel = new EventChannel(binaryMessenger, "xyz.bczl.scankit/result/"+id);
        mResultChannel.setStreamHandler(new EventChannel.StreamHandler() {
            @Override
            public void onListen(Object arguments, EventChannel.EventSink events) {
                mEvents = events;
            }

            @Override
            public void onCancel(Object arguments) {
                mEvents = null;
            }
        });

        if (binding != null) attach(binding);
    }

    /** Binds to the current activity; called again after the activity is re-created. */
    void attach(@NonNull ActivityPluginBinding binding) {
        detach();
        mBinding = binding;
        mActivity = binding.getActivity();
        binding.addActivityResultListener(resultListener);
    }

    /** Releases the activity so it is not leaked across re-creation. */
    void detach() {
        if (mBinding != null) {
            mBinding.removeActivityResultListener(resultListener);
        }
        mBinding = null;
        mActivity = null;
    }

    private boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != id) return false;
        if (resultCode != Activity.RESULT_OK || data == null) {
            setResult(null);
            return true;
        }

        int errorCode = data.getIntExtra(ScanUtil.RESULT_CODE, ScanUtil.SUCCESS);
        if (errorCode == ScanUtil.SUCCESS) {
            HmsScan obj = data.getParcelableExtra(ScanUtil.RESULT);
            if (obj != null) {
                setResult(new ScanResult(obj.originalValue, obj.scanType));
            } else {
                setError("101", "[onActivityResult]: scan_result is null");
            }
        } else {
            setError("" + errorCode, "[onActivityResult]:scan error");
        }
        return true;
    }

    public int startScan(@NonNull Long type, @NonNull Map<String, Object> options) {
        if(mActivity == null){
            throw new ScanKitAPI.FlutterError("100","Activity is null",null);
        }

        int[] args = ScanKitUtilities.getArrayFromFlags(type.intValue());
        int var1 = args[0];
        int[] var2 = Arrays.copyOfRange(args, 1, args.length);
        Object errorCheck = options.get("errorCheck");
        Object photoMode = options.get("photoMode");
        Object viewType = options.get("viewType");

        HmsScanAnalyzerOptions.Creator creator = new HmsScanAnalyzerOptions.Creator();
        creator.setHmsScanTypes(var1,var2);
        if(errorCheck != null){
            creator.setErrorCheck((Boolean) errorCheck);
        }
        if(photoMode != null){
            creator.setPhotoMode((Boolean) photoMode);
        }
        if(viewType != null){
            creator.setViewType((Integer) viewType);
        }
        return ScanUtil.startScan(mActivity, id, creator.create());
    }

    void setResult(ScanResult result){
        if(mEvents != null){
            if(result != null){
                mEvents.success(result.toMap());
            }else {
                mEvents.success(null);
            }
        }
    }

    void setError(String code, String msg){
        if(mEvents != null){
            mEvents.error(code,msg, null);
        }
    }

    void dispose(){
        detach();
//        mResultChannel.setStreamHandler(null);
    }
}

