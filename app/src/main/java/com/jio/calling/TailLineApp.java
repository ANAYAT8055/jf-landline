package com.jio.calling;

import android.app.Application;
import com.google.android.material.color.DynamicColors;

public class TailLineApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        DynamicColors.applyToActivitiesIfAvailable(this);
    }
}
