package cn.unipilot.app;

import android.app.Application;
import java.util.concurrent.*;

public class UniPilotApp extends Application {
  public static final ExecutorService WORK = Executors.newFixedThreadPool(3);
  public static final ExecutorService IO = Executors.newSingleThreadExecutor();

  @Override
  public void onCreate() {
    super.onCreate();
    registerActivityLifecycleCallbacks(new UploadReview.Tracker());
    Reminders.createChannel(this);
  }
}
