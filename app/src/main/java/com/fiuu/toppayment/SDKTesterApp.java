package com.fiuu.toppayment;

import android.app.Application;

import com.fiuu.tapsdk.TapSDK;

public class SDKTesterApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        // Registered here, not in an Activity, so reversals that finish in the background are
        // still reported when the payment screen is closed.
        TapSDK.setReversalListener(FasstapManager.getInstance().getReversalListener());
    }
}
